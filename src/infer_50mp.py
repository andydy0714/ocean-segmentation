"""5000 萬畫素影像的兩階段推論（桌機驗證版）。

用法：
    python src/infer_50mp.py --checkpoint models/run/best.pt --dir data/stills --out outputs

原理：
    階段 A：整張縮圖粗篩，找出疑似非海面的候選區域
    階段 B：只在候選區域用原生解析度切貼片細分
    後處理：連通元件 → 物件框 + 分數
"""
import argparse
import json
import sys
import time
from pathlib import Path

import cv2
import numpy as np
import torch
from PIL import Image
from torchvision.models.segmentation import deeplabv3_mobilenet_v3_large
from torchvision.transforms import functional as TF

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

from config import IMAGENET_MEAN, IMAGENET_STD

IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".bmp", ".tif", ".tiff"}


def load_model(ckpt_path, device):
    ckpt = torch.load(ckpt_path, map_location="cpu", weights_only=False)
    model = deeplabv3_mobilenet_v3_large(weights=None, aux_loss=True)
    in_ch = model.classifier[-1].in_channels
    model.classifier[-1] = torch.nn.Conv2d(in_ch, 2, kernel_size=1)
    in_ch_aux = model.aux_classifier[-1].in_channels
    model.aux_classifier[-1] = torch.nn.Conv2d(in_ch_aux, 2, kernel_size=1)
    model.load_state_dict(ckpt["model"])
    model.to(device).eval()
    return model


def to_tensor(pil, device):
    arr = np.asarray(pil, dtype=np.float32) / 255.0
    x = torch.from_numpy(arr).permute(2, 0, 1)
    x = TF.normalize(x, IMAGENET_MEAN, IMAGENET_STD)
    return x.unsqueeze(0).to(device)


@torch.inference_mode()
def predict_prob(model, pil, device):
    logits = model(to_tensor(pil, device))["out"]
    return torch.sigmoid(logits[:, 1])[0].cpu().numpy()


def merge_boxes(boxes, overlap_thresh=0.3):
    if not boxes:
        return []
    boxes = sorted(boxes, key=lambda b: (b[2] - b[0]) * (b[3] - b[1]), reverse=True)
    kept = []
    for b in boxes:
        bx1, by1, bx2, by2 = b
        merged = False
        for i, k in enumerate(kept):
            kx1, ky1, kx2, ky2 = k
            ix1, iy1 = max(bx1, kx1), max(by1, ky1)
            ix2, iy2 = min(bx2, kx2), min(by2, ky2)
            if ix2 > ix1 and iy2 > iy1:
                inter = (ix2 - ix1) * (iy2 - iy1)
                area_b = (bx2 - bx1) * (by2 - by1)
                if inter / area_b > overlap_thresh:
                    kept[i] = (min(bx1, kx1), min(by1, ky1), max(bx2, kx2), max(by2, ky2))
                    merged = True
                    break
        if not merged:
            kept.append(b)
    return kept


@torch.inference_mode()
def coarse_boxes(model, pil, device, long_side, threshold, min_area, margin):
    W, H = pil.size
    scale = long_side / max(W, H)
    sw, sh = max(1, round(W * scale)), max(1, round(H * scale))
    small = pil.resize((sw, sh), Image.BILINEAR)
    prob = predict_prob(model, small, device)

    m = (prob > threshold).astype(np.uint8)
    n, _, stats, _ = cv2.connectedComponentsWithStats(m, 8)
    sx, sy = W / sw, H / sh
    boxes = []
    for i in range(1, n):
        if stats[i, cv2.CC_STAT_AREA] < min_area:
            continue
        x, y = stats[i, cv2.CC_STAT_LEFT], stats[i, cv2.CC_STAT_TOP]
        w, h = stats[i, cv2.CC_STAT_WIDTH], stats[i, cv2.CC_STAT_HEIGHT]
        x1 = max(0, int(x * sx) - margin)
        y1 = max(0, int(y * sy) - margin)
        x2 = min(W, int((x + w) * sx) + margin)
        y2 = min(H, int((y + h) * sy) + margin)
        boxes.append((x1, y1, x2, y2))
    return merge_boxes(boxes), prob


def tile_positions(length, tile, stride):
    if length <= tile:
        return [0]
    pos = list(range(0, length - tile + 1, stride))
    if pos[-1] != length - tile:
        pos.append(length - tile)
    return pos


@torch.inference_mode()
def fine_mask_for_box(model, img_np, box, device, tile, overlap, threshold):
    x1, y1, x2, y2 = box
    crop = img_np[y1:y2, x1:x2]
    h, w = crop.shape[:2]
    stride = max(1, tile - overlap)

    pad_h, pad_w = max(0, tile - h), max(0, tile - w)
    if pad_h or pad_w:
        crop = cv2.copyMakeBorder(crop, 0, pad_h, 0, pad_w, cv2.BORDER_REFLECT_101)
    H2, W2 = crop.shape[:2]

    acc = np.zeros((H2, W2), np.float32)
    cnt = np.zeros((H2, W2), np.float32)

    for ty in tile_positions(H2, tile, stride):
        for tx in tile_positions(W2, tile, stride):
            patch = crop[ty:ty + tile, tx:tx + tile]
            prob = predict_prob(model, Image.fromarray(patch), device)
            acc[ty:ty + tile, tx:tx + tile] += prob
            cnt[ty:ty + tile, tx:tx + tile] += 1

    prob = acc / np.maximum(cnt, 1)
    return (prob > threshold).astype(np.uint8)[:h, :w]


def find_objects(mask, coarse_prob, scale_xy, min_area):
    n, labels, stats, _ = cv2.connectedComponentsWithStats(mask, 8)
    objects = []
    for i in range(1, n):
        area = int(stats[i, cv2.CC_STAT_AREA])
        if area < min_area:
            continue
        x, y = int(stats[i, cv2.CC_STAT_LEFT]), int(stats[i, cv2.CC_STAT_TOP])
        w, h = int(stats[i, cv2.CC_STAT_WIDTH]), int(stats[i, cv2.CC_STAT_HEIGHT])

        sx, sy = scale_xy
        cx1, cy1 = int(x * sx), int(y * sy)
        cx2 = min(coarse_prob.shape[1], max(cx1 + 1, int((x + w) * sx)))
        cy2 = min(coarse_prob.shape[0], max(cy1 + 1, int((y + h) * sy)))
        score = float(coarse_prob[cy1:cy2, cx1:cx2].mean()) if cy2 > cy1 else 0.0

        objects.append({
            "box": [x, y, x + w, y + h],
            "area": area,
            "score": round(score, 4),
        })
    objects.sort(key=lambda o: o["area"], reverse=True)
    return objects


def process_image(model, path, device, args):
    t0 = time.time()
    pil = Image.open(path).convert("RGB")
    W, H = pil.size
    img_np = np.asarray(pil)

    boxes, coarse_prob = coarse_boxes(
        model, pil, device, args.coarse_long, args.coarse_thr, args.coarse_area, args.margin
    )

    mask = np.zeros((H, W), np.uint8)
    for box in boxes:
        m = fine_mask_for_box(model, img_np, box, device, args.tile, args.overlap, args.fine_thr)
        x1, y1, x2, y2 = box
        mask[y1:y2, x1:x2] = np.maximum(mask[y1:y2, x1:x2], m)

    scale_xy = (coarse_prob.shape[1] / W, coarse_prob.shape[0] / H)
    objects = find_objects(mask, coarse_prob, scale_xy, args.min_area)

    dt = time.time() - t0
    print(f"{path.name}: {W}x{H}, 候選框 {len(boxes)} 個, 物件 {len(objects)} 個, {dt:.2f}s")
    return mask, objects, img_np, dt


def save_outputs(path, mask, objects, out_dir, img_np, dt):
    out_dir.mkdir(parents=True, exist_ok=True)
    stem = path.stem

    cv2.imwrite(str(out_dir / f"{stem}_mask.png"), mask * 255)

    overlay = cv2.cvtColor(img_np, cv2.COLOR_RGB2BGR).copy()
    overlay[mask > 0] = (
        0.5 * overlay[mask > 0] + 0.5 * np.array([0, 0, 255])
    ).astype(np.uint8)
    for obj in objects:
        x1, y1, x2, y2 = obj["box"]
        cv2.rectangle(overlay, (x1, y1), (x2, y2), (0, 255, 0),
                      max(2, min(x2 - x1, y2 - y1) // 100))
        cv2.putText(overlay, f"{obj['score']:.2f}", (x1, max(12, y1 - 6)),
                    cv2.FONT_HERSHEY_SIMPLEX, 0.6, (0, 255, 0), 2, cv2.LINE_AA)
    cv2.imwrite(str(out_dir / f"{stem}_overlay.jpg"), overlay,
                [cv2.IMWRITE_JPEG_QUALITY, 90])

    with open(out_dir / f"{stem}.json", "w", encoding="utf-8") as f:
        json.dump({
            "image": path.name,
            "width": int(mask.shape[1]),
            "height": int(mask.shape[0]),
            "objects": objects,
            "infer_seconds": round(dt, 3),
        }, f, ensure_ascii=False, indent=2)


def iter_images(path):
    p = Path(path)
    if p.is_file():
        return [p]
    return sorted(x for x in p.rglob("*") if x.suffix.lower() in IMAGE_EXTS)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--checkpoint", required=True)
    ap.add_argument("--image", help="單張影像")
    ap.add_argument("--dir", help="影像資料夾")
    ap.add_argument("--out", default="outputs")
    ap.add_argument("--tile", type=int, default=512)
    ap.add_argument("--overlap", type=int, default=64)
    ap.add_argument("--coarse-long", type=int, default=1600)
    ap.add_argument("--coarse-thr", type=float, default=0.3)
    ap.add_argument("--fine-thr", type=float, default=0.5)
    ap.add_argument("--coarse-area", type=int, default=30)
    ap.add_argument("--min-area", type=int, default=100)
    ap.add_argument("--margin", type=int, default=128)
    args = ap.parse_args()

    if not args.image and not args.dir:
        ap.error("請提供 --image 或 --dir")

    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    model = load_model(args.checkpoint, device)
    print(f"裝置：{device}")

    images = iter_images(args.image or args.dir)
    if not images:
        print("找不到影像")
        return

    out_dir = Path(args.out)
    total = 0.0
    for p in images:
        mask, objects, img_np, dt = process_image(model, p, device, args)
        save_outputs(p, mask, objects, out_dir, img_np, dt)
        total += dt

    print(f"共 {len(images)} 張，總計 {total:.2f}s（平均 {total / len(images):.2f}s/張）")
    print(f"輸出：{out_dir}")


if __name__ == "__main__":
    main()
