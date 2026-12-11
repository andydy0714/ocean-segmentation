"""訓練多類別語意分割模型（海洋 + 各種非海洋類別）。

用法（預設讀 data/stills + data/masks,輸出 models/run):
    python src/train.py

調整參數：
    python src/train.py --epochs 80 --batch-size 4 --crop-size 384

類別清單定義在 src/config.py 的 CLASS_DEFS。
遮罩值:0=海洋、1..N-1=類別、128=忽略。
"""
import argparse
import sys
import time
from pathlib import Path

import torch
import torch.nn.functional as F
from PIL import Image
from torch.utils.data import DataLoader
from torchvision.models.segmentation import (
    DeepLabV3_MobileNet_V3_Large_Weights,
    deeplabv3_mobilenet_v3_large,
)

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

from config import (
    CLASS_NAMES,
    MASKS_DIR,
    MODELS_DIR,
    NUM_CLASSES,
    OCEAN_INDEX,
    STILLS_DIR,
)
from dataset import OceanSegDataset, find_pairs, split_pairs


class CrossEntropyDiceLoss(torch.nn.Module):
    """交叉熵 + Dice 的混合損失。

    為什麼要兩個：
    - 交叉熵（CE）逐像素比較「預測類別機率」與正確類別，對每個像素都給梯度。
    - 海面通常佔畫面 90% 以上，只看 CE 的話，模型全猜海洋也能拿到很低損失。
    - Dice 是「預測與答案的重疊比例」，每個類別各自算，小類別（魚、海鳥）
      漏掉時 Dice 會直接變差，迫使模型重視它們。

    忽略像素（遮罩值 128）不計入任何一項。
    """

    def forward(self, logits, target, ignore):
        valid = ~ignore                 # 反轉ignore，True = 這個像素要算損失
        n_valid = valid.sum()           #有效像素數量
        if n_valid == 0:                # 整張都是忽略，回傳 0，避免除以 0
            return logits.sum() * 0.0

        # ---------- 交叉熵 ----------
        ce = F.cross_entropy(logits, target, reduction="none") # 每個像素一個損失
        ce = (ce * valid).sum() / n_valid                       # 只平均有效像素

        # ---------- 多類別 Dice ----------
        probs = torch.softmax(logits, dim=1)                    # [B, C, H, W]
        onehot = F.one_hot(target, NUM_CLASSES)                 # [B, H, W, C]
        onehot = onehot.permute(0, 3, 1, 2).to(probs.dtype)     # [B, C, H, W]
        valid_f = valid.unsqueeze(1).to(probs.dtype)            # [B, 1, H, W]
        probs = probs * valid_f                                 # 忽略的像素歸零
        onehot = onehot * valid_f

        dims = (0, 2, 3)                                        # 對 batch、高、寬加總
        inter = (probs * onehot).sum(dims)                      # 每個類別的交集
        denom = probs.sum(dims) + onehot.sum(dims)              # 每個類別的聯集（近似）
        dice = (2 * inter + 1) / (denom + 1)                    # +1 是平滑項，避免 0/0
        present = onehot.sum(dims) > 0                          # 這批有出現的類別才平均
        dice_loss = 1 - dice[present].mean() if present.any() else logits.sum() * 0.0

        # 兩者各佔一半；你可以調整權重，但建議維持 0.5/0.5 當起點
        return 0.5 * ce + 0.5 * dice_loss


def update_confusion(cm, logits, target, ignore):
    """把這批的預測結果累加進混淆矩陣，用來算每個類別的 IoU。"""
    pred = logits.argmax(dim=1)          # 每個像素分數最高的類別
    valid = ~ignore                      # 忽略像素不計分
    t = target[valid]                    # 真實類別
    p = pred[valid]                      # 預測類別
    if t.numel() == 0:
        return cm
    # 把 (真實, 預測) 壓成一個整數索引，再用 bincount 統計次數
    idx = t * NUM_CLASSES + p
    cm += torch.bincount(idx, minlength=NUM_CLASSES * NUM_CLASSES).reshape(
        NUM_CLASSES, NUM_CLASSES
    )
    return cm


def confusion_to_iou(cm):
    """混淆矩陣 → 每個類別的 IoU；沒出現的類別回傳 NaN。"""
    cm = cm.float()
    inter = torch.diag(cm)                                # 對角線 = 預測正確的像素
    union = cm.sum(0) + cm.sum(1) - inter                 # 聯集 = 預測+真實-交集
    iou = torch.full_like(inter, float("nan"))
    ok = union > 0
    iou[ok] = inter[ok] / union[ok]
    return iou


def format_iou(iou):
    """把每個類別的 IoU 排成一行，NaN 顯示為 -。"""
    parts = []
    for name, value in zip(CLASS_NAMES, iou.detach().cpu().tolist()):
        parts.append(f"{name}={value:.3f}" if value == value else f"{name}=-")
    return " ".join(parts)


def run_epoch(model, loader, criterion, device, optimizer=None, scaler=None, aux_weight=0.4):
    """跑一輪訓練或驗證，回傳 (平均損失, 混淆矩陣)。"""
    training = optimizer is not None
    model.train(training)                 # 訓練模式：開 dropout/BN 更新
    total_loss, n = 0.0, 0
    cm = torch.zeros(NUM_CLASSES, NUM_CLASSES, dtype=torch.int64, device=device)

    for x, y, ign in loader:
        x = x.to(device, non_blocking=True)
        y = y.to(device, non_blocking=True)
        ign = ign.to(device, non_blocking=True)

        with torch.set_grad_enabled(training):
            with torch.amp.autocast("cuda", enabled=(device.type == "cuda")):
                out = model(x)
                logits = out["out"]       # 主輸出：[B, C, H, W]
                loss = criterion(logits, y, ign)
                # 輔助輸出（解析度一半）只在訓練時加權，幫助深層特徵學習
                if training and aux_weight > 0 and "aux" in out:
                    aux = F.interpolate(
                        out["aux"], size=y.shape[-2:], mode="bilinear", align_corners=False
                    )
                    loss = loss + aux_weight * criterion(aux, y, ign)

            if training:
                optimizer.zero_grad(set_to_none=True) # 清掉上一輪梯度
                scaler.scale(loss).backward()          # 反向傳播，算出每個參數的梯度
                scaler.step(optimizer)                 # 依梯度更新參數
                scaler.update()                        # 調整 AMP 的縮放係數

        total_loss += loss.item() * x.size(0)
        n += x.size(0)
        with torch.no_grad():
            cm = update_confusion(cm, logits.detach(), y, ign)

    return total_loss / max(n, 1), cm


def main():
    #解析命令列參數
    #用 argparse 定義所有可從命令列調整的參數。
    #每個 add_argument 定義一個 --參數名,附預設值和說明
    ap = argparse.ArgumentParser()
    ap.add_argument("--images", default=str(STILLS_DIR), help="影像資料夾")
    ap.add_argument("--masks", default=str(MASKS_DIR), help="遮罩資料夾（同名 .png）")
    ap.add_argument("--out", default=str(MODELS_DIR / "run"), help="權重輸出資料夾")
    ap.add_argument("--epochs", type=int, default=60) #訓練輪數
    ap.add_argument("--batch-size", type=int, default=1) #批次大小,每次餵給模型多少張影像才更新一次權重
    ap.add_argument("--crop-size", type=int, default=0, 
                    help="訓練裁切邊長；預設 0 代表整張原圖，不裁切、不縮放")
    ap.add_argument("--full-image", action="store_true",
                    help="整張原圖訓練：不裁切、不縮放（預設已啟用）")
    ap.add_argument("--lr", type=float, default=1e-4) #學習率,每次更新權重時步伐多大
    ap.add_argument("--weight-decay", type=float, default=1e-4) #對權重施加 L2 正則化，抑制權重過大、防止過擬合
    ap.add_argument("--freeze-epochs", type=int, default=5, help="前幾輪凍結骨幹")
    ap.add_argument("--patience", type=int, default=10, help="驗證沒進步幾輪就停")
    ap.add_argument("--val-frac", type=float, default=0.15) #驗證集比例 ,從資料中切出多少比例當作驗證集
    ap.add_argument("--object-prob", type=float, default=0.5,
                    help="裁切時以非海洋物件為中心的機率")
    ap.add_argument("--workers", type=int, default=0,
                    help="Windows 建議 0;熟悉後可調 4 加速") #DataLoader 多行程(進程)數
    ap.add_argument("--no-pretrained", action="store_true") #不用預訓練權重,出現就把對應參數設爲True
    ap.add_argument("--seed", type=int, default=42) #隨機種子

    args = ap.parse_args()#把使用者輸入解析成 args 物件,之後用 args.epochs、args.lr 等存取

    torch.manual_seed(args.seed) #固定 CPU 隨機種子,保證可重現
    torch.cuda.manual_seed_all(args.seed) #固定所有 GPU 的隨機種子
    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    print(f"裝置：{device}")
    if device.type == "cuda":
        print(f"GPU:{torch.cuda.get_device_name(0)}")
    print(f"類別數：{NUM_CLASSES}")
    for i, name in enumerate(CLASS_NAMES):
        print(f"  {i}: {name}")

    pairs, missing = find_pairs(args.images, args.masks)
    if not pairs:
        print(f"找不到成對的影像/遮罩({args.images} / {args.masks})")
        print("請先放資料:或先跑:python src/check_data.py")
        return
    if missing:
        print(f"警告：有 {missing} 張影像找不到對應遮罩，已略過")

    train_pairs, val_pairs = split_pairs(pairs, args.val_frac, args.seed)
    if not val_pairs:
        # 所有檔案前綴都一樣時，分組切分會切不出驗證集；退回逐筆隨機切分
        print("警告：分組切分後驗證集為空，改用逐筆隨機切分。")
        train_pairs, val_pairs = split_pairs(pairs, args.val_frac, args.seed, by_group=False)
    if not train_pairs or not val_pairs:
        print("資料太少，無法切出訓練集與驗證集。")
        return
    print(f"資料：訓練 {len(train_pairs)} 張、驗證 {len(val_pairs)} 張")

    # 整張原圖模式：crop_size=None，資料集不裁切也不縮放。
    # 若圖片尺寸不同，batch size 必須是 1，PyTorch 才能逐張處理。
    crop_size = None if args.full_image or args.crop_size <= 0 else args.crop_size
    if crop_size is None:
        sizes = set() #收集所有圖片尺寸類型
        for img_path, _ in pairs:
            with Image.open(img_path) as im:
                sizes.add(im.size) # PIL 的 size 是 (寬, 高)
        if len(sizes) != 1 and args.batch_size != 1: #每個 batch 算一次梯度、更新一次權重,每個batch中的圖片尺寸要相同
            print("錯誤：整張原圖模式的影像尺寸不一致時，請使用 --batch-size 1。")
            return
        size_text = ", ".join(f"{w}x{h}" for w, h in sorted(sizes)) #把「所有影像的尺寸集合」格式化成一串可讀的文字
        print(f"整張原圖模式：{size_text}（不裁切、不縮放）")

    train_ds = OceanSegDataset(train_pairs, crop_size, True, args.object_prob)
    val_ds = OceanSegDataset(val_pairs, crop_size, False)

    train_loader = DataLoader( #DataLoader是 PyTorch 的「資料批次載入器」,自動幫你傳
        train_ds, batch_size=args.batch_size, shuffle=True,  #參數分別為:Dataset,批次大小,是否打亂,多行程數,鎖頁記憶體,丟最後不足批
        num_workers=args.workers, pin_memory=(device.type == "cuda"),
        drop_last=len(train_ds) > args.batch_size,
        persistent_workers=args.workers > 0, #是否在 epoch 之間「保留 worker 進程」,不重新啟動。
    )
    val_loader = DataLoader(
        val_ds, batch_size=args.batch_size, shuffle=False,
        num_workers=args.workers, pin_memory=(device.type == "cuda"),
        #驗證集不丟不足批
        persistent_workers=args.workers > 0,
    )

    if args.no_pretrained: #不載入預訓練權重,從隨機初始化開始訓練
        model = deeplabv3_mobilenet_v3_large(
            weights=None, num_classes=NUM_CLASSES, aux_loss=True
            #不載入預訓練權重,分類頭直接設成你的類別數
        )
    else:
        model = deeplabv3_mobilenet_v3_large(
            weights=DeepLabV3_MobileNet_V3_Large_Weights.COCO_WITH_VOC_LABELS_V1,
            aux_loss=True,
        )
        # 保留預訓練骨幹，只把分類頭換成我們的類別數
        in_ch = model.classifier[-1].in_channels
        model.classifier[-1] = torch.nn.Conv2d(in_ch, NUM_CLASSES, kernel_size=1)
        if model.aux_classifier is not None:
            in_ch = model.aux_classifier[-1].in_channels
            model.aux_classifier[-1] = torch.nn.Conv2d(in_ch, NUM_CLASSES, kernel_size=1)
    model.to(device)

    criterion = CrossEntropyDiceLoss()
    optimizer = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=args.weight_decay)
    scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, T_max=args.epochs)
    scaler = torch.amp.GradScaler("cuda", enabled=(device.type == "cuda"))

    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)

    best_score, best_epoch, bad_epochs = -1.0, -1, 0
    backbone_frozen = None

    for epoch in range(1, args.epochs + 1):
        # 前幾輪凍結骨幹，只訓練新的分類頭；之後解凍做整體微調
        freeze = epoch <= args.freeze_epochs
        if freeze != backbone_frozen:
            for p in model.backbone.parameters():
                p.requires_grad = not freeze
            backbone_frozen = freeze
            print(f"[epoch {epoch}] 骨幹{'凍結' if freeze else '解凍'}")

        t0 = time.time()
        train_loss, train_cm = run_epoch(
            model, train_loader, criterion, device, optimizer, scaler
        )
        val_loss, val_cm = run_epoch(model, val_loader, criterion, device)
        scheduler.step()
        dt = time.time() - t0

        train_iou = confusion_to_iou(train_cm)
        val_iou = confusion_to_iou(val_cm)
        val_miou_all = torch.nanmean(val_iou).item() if not torch.isnan(val_iou).all() else float("nan")
        # 只看非海洋類別的平均 IoU；這更貼近「物件找得準不準」
        obj_iou = val_iou[OCEAN_INDEX + 1:]
        val_miou_obj = torch.nanmean(obj_iou).item() if not torch.isnan(obj_iou).all() else float("nan")
        # 選模型時優先用物件 mIoU；若沒有物件類別，才退回全類別 mIoU
        score = val_miou_obj if val_miou_obj == val_miou_obj else val_miou_all

        vram = torch.cuda.max_memory_allocated() / 1024**2 if device.type == "cuda" else 0
        print(
            f"epoch {epoch:3d}/{args.epochs} | "
            f"train loss {train_loss:.4f} | val loss {val_loss:.4f} | "
            f"mIoU {val_miou_all:.4f} | obj mIoU {val_miou_obj:.4f} | "
            f"{dt:.1f}s | vram {vram:.0f}MB | lr {scheduler.get_last_lr()[0]:.2e}"
        )
        print(f"           train: {format_iou(train_iou)}")
        print(f"           val  : {format_iou(val_iou)}")

        ckpt = {
            "model": model.state_dict(),
            "arch": "deeplabv3_mobilenet_v3_large",
            "num_classes": NUM_CLASSES,
            "class_names": CLASS_NAMES,
            "crop_size": crop_size,
            "epoch": epoch,
            "val_miou": val_miou_all,
            "val_miou_objects": val_miou_obj,
            "args": vars(args),
        }
        torch.save(ckpt, out_dir / "last.pt")

        if score == score and score > best_score:
            best_score, best_epoch, bad_epochs = score, epoch, 0
            torch.save(ckpt, out_dir / "best.pt")
        else:
            bad_epochs += 1
            if bad_epochs >= args.patience:
                print(f"驗證指標連續 {args.patience} epoch 未進步，提前停止。")
                break

    print(f"完成。最佳分數 {best_score:.4f}（epoch {best_epoch}）")
    print(f"權重：{out_dir / 'best.pt'}")


if __name__ == "__main__":
    main()
