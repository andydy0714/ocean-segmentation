"""訓練海洋 / 非海洋二元語義分割模型。

用法（預設讀 data/stills + data/masks，輸出 models/run）：
    python src/train.py

調整參數：
    python src/train.py --epochs 80 --batch-size 4 --crop-size 384
"""
import argparse
import sys
import time
from pathlib import Path

import torch
import torch.nn.functional as F
from torch.utils.data import DataLoader
from torchvision.models.segmentation import (
    DeepLabV3_MobileNet_V3_Large_Weights,
    deeplabv3_mobilenet_v3_large,
)

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

from config import MASKS_DIR, MODELS_DIR, STILLS_DIR
from dataset import OceanSegDataset, find_pairs, split_pairs


class BCEDiceLoss(torch.nn.Module):
    """BCE + Dice，忽略 ignore 像素；Dice 可防止模型全猜海洋。"""

    def forward(self, logits, target, ignore):
        valid = ~ignore
        n = valid.sum()
        if n == 0:
            return logits.sum() * 0.0

        bce = F.binary_cross_entropy_with_logits(
            logits[:, 1], target.float(), reduction="none"
        )
        bce = (bce * valid).sum() / n

        prob = torch.sigmoid(logits[:, 1]) * valid
        tgt = target.float() * valid
        inter = (prob * tgt).sum()
        denom = prob.sum() + tgt.sum()
        dice = 1.0 - (2.0 * inter + 1.0) / (denom + 1.0)

        return 0.5 * bce + 0.5 * dice


def update_iou(inter, union, logits, target, ignore):
    pred = logits.argmax(1) == 1
    valid = ~ignore
    p = pred & valid
    t = (target == 1) & valid
    inter += (p & t).sum().item()
    union += (p | t).sum().item()
    return inter, union


def run_epoch(model, loader, criterion, device, optimizer=None, scaler=None, aux_weight=0.4):
    training = optimizer is not None
    model.train(training)
    total_loss, n = 0.0, 0
    inter, union = 0.0, 0.0

    for x, y, ign in loader:
        x = x.to(device, non_blocking=True)
        y = y.to(device, non_blocking=True)
        ign = ign.to(device, non_blocking=True)

        with torch.set_grad_enabled(training):
            with torch.amp.autocast("cuda", enabled=(device.type == "cuda")):
                out = model(x)
                logits = out["out"]
                loss = criterion(logits, y, ign)
                if training and aux_weight > 0 and "aux" in out:
                    aux = F.interpolate(
                        out["aux"], size=y.shape[-2:], mode="bilinear", align_corners=False
                    )
                    loss = loss + aux_weight * criterion(aux, y, ign)

            if training:
                optimizer.zero_grad(set_to_none=True)
                scaler.scale(loss).backward()
                scaler.step(optimizer)
                scaler.update()

        total_loss += loss.item() * x.size(0)
        n += x.size(0)
        with torch.no_grad():
            inter, union = update_iou(inter, union, logits.detach(), y, ign)

    iou = inter / union if union > 0 else float("nan")
    return total_loss / max(n, 1), iou


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--images", default=str(STILLS_DIR))
    ap.add_argument("--masks", default=str(MASKS_DIR))
    ap.add_argument("--out", default=str(MODELS_DIR / "run"))
    ap.add_argument("--epochs", type=int, default=60)
    ap.add_argument("--batch-size", type=int, default=8)
    ap.add_argument("--crop-size", type=int, default=512)
    ap.add_argument("--lr", type=float, default=1e-4)
    ap.add_argument("--weight-decay", type=float, default=1e-4)
    ap.add_argument("--freeze-epochs", type=int, default=5)
    ap.add_argument("--patience", type=int, default=10)
    ap.add_argument("--val-frac", type=float, default=0.15)
    ap.add_argument("--object-prob", type=float, default=0.5)
    ap.add_argument("--workers", type=int, default=0,
                    help="Windows 建議 0；熟悉後可調 4 加速")
    ap.add_argument("--no-pretrained", action="store_true")
    ap.add_argument("--seed", type=int, default=42)
    args = ap.parse_args()

    torch.manual_seed(args.seed)
    torch.cuda.manual_seed_all(args.seed)
    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    print(f"裝置：{device}")
    if device.type == "cuda":
        print(f"GPU：{torch.cuda.get_device_name(0)}")

    pairs, missing = find_pairs(args.images, args.masks)
    if not pairs:
        print(f"找不到成對的影像/遮罩（{args.images} / {args.masks}）")
        print("請先放資料，或先跑：python src/check_data.py")
        return
    if missing:
        print(f"警告：有 {missing} 張影像找不到對應遮罩，已略過")

    train_pairs, val_pairs = split_pairs(pairs, args.val_frac, args.seed)
    print(f"資料：訓練 {len(train_pairs)} 張、驗證 {len(val_pairs)} 張")

    train_ds = OceanSegDataset(train_pairs, args.crop_size, True, args.object_prob)
    val_ds = OceanSegDataset(val_pairs, args.crop_size, False)

    train_loader = DataLoader(
        train_ds, batch_size=args.batch_size, shuffle=True,
        num_workers=args.workers, pin_memory=(device.type == "cuda"),
        drop_last=len(train_ds) > args.batch_size,
        persistent_workers=args.workers > 0,
    )
    val_loader = DataLoader(
        val_ds, batch_size=args.batch_size, shuffle=False,
        num_workers=args.workers, pin_memory=(device.type == "cuda"),
        persistent_workers=args.workers > 0,
    )

    if args.no_pretrained:
        model = deeplabv3_mobilenet_v3_large(weights=None, num_classes=2, aux_loss=True)
    else:
        model = deeplabv3_mobilenet_v3_large(
            weights=DeepLabV3_MobileNet_V3_Large_Weights.COCO_WITH_VOC_LABELS_V1,
            aux_loss=True,
        )
        # 保留預訓練骨幹，只換分類頭為 2 類
        in_ch = model.classifier[-1].in_channels
        model.classifier[-1] = torch.nn.Conv2d(in_ch, 2, kernel_size=1)
        if model.aux_classifier is not None:
            in_ch = model.aux_classifier[-1].in_channels
            model.aux_classifier[-1] = torch.nn.Conv2d(in_ch, 2, kernel_size=1)
    model.to(device)

    criterion = BCEDiceLoss()
    optimizer = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=args.weight_decay)
    scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, T_max=args.epochs)
    scaler = torch.amp.GradScaler("cuda", enabled=(device.type == "cuda"))

    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)

    best_iou, best_epoch, bad_epochs = -1.0, -1, 0
    backbone_frozen = None

    for epoch in range(1, args.epochs + 1):
        freeze = epoch <= args.freeze_epochs
        if freeze != backbone_frozen:
            for p in model.backbone.parameters():
                p.requires_grad = not freeze
            backbone_frozen = freeze
            print(f"[epoch {epoch}] 骨幹{'凍結' if freeze else '解凍'}")

        t0 = time.time()
        train_loss, train_iou = run_epoch(
            model, train_loader, criterion, device, optimizer, scaler
        )
        val_loss, val_iou = run_epoch(model, val_loader, criterion, device)
        scheduler.step()
        dt = time.time() - t0

        vram = torch.cuda.max_memory_allocated() / 1024**2 if device.type == "cuda" else 0
        print(
            f"epoch {epoch:3d}/{args.epochs} | "
            f"train loss {train_loss:.4f} iou {train_iou:.4f} | "
            f"val loss {val_loss:.4f} iou {val_iou:.4f} | "
            f"{dt:.1f}s | vram {vram:.0f}MB | lr {scheduler.get_last_lr()[0]:.2e}"
        )

        ckpt = {
            "model": model.state_dict(),
            "arch": "deeplabv3_mobilenet_v3_large",
            "num_classes": 2,
            "crop_size": args.crop_size,
            "epoch": epoch,
            "val_iou": val_iou,
            "args": vars(args),
        }
        torch.save(ckpt, out_dir / "last.pt")

        if val_iou == val_iou and val_iou > best_iou:
            best_iou, best_epoch, bad_epochs = val_iou, epoch, 0
            torch.save(ckpt, out_dir / "best.pt")
        else:
            bad_epochs += 1
            if bad_epochs >= args.patience:
                print(f"驗證指標連續 {args.patience} epoch 未進步，提前停止。")
                break

    print(f"完成。最佳驗證 IoU {best_iou:.4f}（epoch {best_epoch}）")
    print(f"權重：{out_dir / 'best.pt'}")


if __name__ == "__main__":
    main()
