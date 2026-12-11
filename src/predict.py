"""多類別影像推論：小圖整張推論，大圖兩階段。

用法：
    # 小圖（長邊 <= --whole-max，預設 640）自動整張推論
    python src/predict.py --checkpoint models/run/best.pt --dir data/frames --out outputs
    # 只看特定類別（逗號分隔，名稱見 src/config.py）
    python src/predict.py --checkpoint models/run/best.pt --dir data/frames \
        --classes fish,boat,bird

原理：
    小圖：整張一次推論，與 train.py --full-image 的尺度完全一致
    大圖：階段 A 粗篩候選區域 → 階段 B 原生解析度切貼片細分
    後處理：每個類別各自做連通元件 → 綠色物件框 + 分數（海洋不出框）

類別清單定義在 src/config.py 的 CLASS_DEFS；權重檔必須用同一份類別訓練。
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

from config import (
    CLASS_COLORS,
    CLASS_NAMES,
    IMAGENET_MEAN,
    IMAGENET_STD,
    NUM_CLASSES,
    OCEAN_INDEX,
)

IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".bmp", ".tif", ".tiff"}


def load_model(ckpt_path, device):
    """載入權重，並確認類別清單跟目前的 config 完全一致。

    類別數或順序不一致時，模型輸出的通道就對不上，與其讓它默默預測錯，
    不如直接停下並印出清楚的錯誤訊息。
    """
    ckpt = torch.load(ckpt_path, map_location="cpu", weights_only=False)
    ckpt_names = ckpt.get("class_names")

    if ckpt_names is None:
        raise SystemExit(
            "這個權重是舊版二元分割模型，沒有類別清單。\n"
            "請用新的 train.py 重新訓練多類別模型。"
        )
    if list(ckpt_names) != list(CLASS_NAMES):
        raise SystemExit(
            "權重類別與目前 config.py 不一致，無法使用：\n"
            f"  權重：{list(ckpt_names)}\n"
            f"  目前：{CLASS_NAMES}\n"
            "請把 config.py 改回訓練時的類別，或重新訓練。"
        )

    num_classes = len(ckpt_names)
    model = deeplabv3_mobilenet_v3_large(weights=None, aux_loss=True)
    # 建立與訓練時相同的分類頭，再載入權重
    in_ch = model.classifier[-1].in_channels
    model.classifier[-1] = torch.nn.Conv2d(in_ch, num_classes, kernel_size=1)
    in_ch_aux = model.aux_classifier[-1].in_channels
    model.aux_classifier[-1] = torch.nn.Conv2d(in_ch_aux, num_classes, kernel_size=1)
    model.load_state_dict(ckpt["model"])
    model.to(device).eval() # eval：關閉 dropout、固定 batch norm
    return model


def to_tensor(pil, device):
    """PIL 影像 → 模型輸入張量（與訓練時完全相同的正規化）。"""
    arr = np.asarray(pil, dtype=np.float32) / 255.0
    x = torch.from_numpy(arr).permute(2, 0, 1) # HWC -> CHW
    x = TF.normalize(x, IMAGENET_MEAN, IMAGENET_STD)
    return x.unsqueeze(0).to(device)


@torch.inference_mode()
def predict_probs(model, pil, device):
    """回傳每個像素屬於各類別的機率，形狀 [C, H, W]。

    第 0 個通道是海洋；1..C-1 是非海洋類別。
    """
    logits = model(to_tensor(pil, device))["out"] # [1, C, H, W]
    probs = torch.softmax(logits, dim=1)[0]       # 對類別維度做 softmax
    return probs.cpu().numpy()


def merge_boxes(boxes, overlap_thresh=0.3):
    """把重疊的候選框合併，避免同一個區域被細分兩次。"""
    if not boxes:
        return []
    # 大框優先，小框若被大框吃掉就不再保留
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
                    kept[i] = (min(bx1, kx1), min(by1, ky1),
                               max(bx2, kx2), max(by2, ky2))
                    merged = True
                    break
        if not merged:
            kept.append(b)
    return kept


@torch.inference_mode()
def coarse_boxes(model, pil, device, long_side, threshold, min_area, margin):
    """階段 A：整張縮圖粗篩。

    只判斷「這個區域有沒有非海洋東西」，不細分是哪一類，
    所以用「1 - 海洋機率」當作非海洋機率。
    """
    W, H = pil.size
    scale = long_side / max(W, H)
    sw, sh = max(1, round(W * scale)), max(1, round(H * scale))
    small = pil.resize((sw, sh), Image.BILINEAR)

    probs = predict_probs(model, small, device)          # [C, sh, sw]
    non_ocean = 1.0 - probs[OCEAN_INDEX]                 # 非海洋機率圖

    m = (non_ocean > threshold).astype(np.uint8)
    n, _, stats, _ = cv2.connectedComponentsWithStats(m, 8)

    sx, sy = W / sw, H / sh # 縮圖座標 → 原圖座標的倍率
    boxes = []
    for i in range(1, n): # 0 是背景
        if stats[i, cv2.CC_STAT_AREA] < min_area:
            continue
        x, y = stats[i, cv2.CC_STAT_LEFT], stats[i, cv2.CC_STAT_TOP]
        w, h = stats[i, cv2.CC_STAT_WIDTH], stats[i, cv2.CC_STAT_HEIGHT]
        # 往外擴 margin，避免物件剛好被切在框的邊界
        x1 = max(0, int(x * sx) - margin)
        y1 = max(0, int(y * sy) - margin)
        x2 = min(W, int((x + w) * sx) + margin)
        y2 = min(H, int((y + h) * sy) + margin)
        boxes.append((x1, y1, x2, y2))
    return merge_boxes(boxes), probs


def tile_positions(length, tile, stride):
    """算出一個長度要從哪些起點切貼片，保證最後一片貼到邊界。"""
    if length <= tile:
        return [0]
    pos = list(range(0, length - tile + 1, stride))
    if pos[-1] != length - tile:
        pos.append(length - tile)
    return pos


@torch.inference_mode()
def fine_mask_for_box(model, img_np, box, device, tile, overlap, threshold):
    """階段 B：在候選框內用原生解析度切貼片，回傳「類別遮罩」。

    每個像素最後只保留一個類別：
      - 先算非海洋機率（1 - 海洋機率）
      - 超過 threshold 才保留
      - 在非海洋類別中取機率最高的那一類
    """
    x1, y1, x2, y2 = box
    crop = img_np[y1:y2, x1:x2]
    h, w = crop.shape[:2]
    stride = max(1, tile - overlap)

    # 框比貼片小時，先補到貼片大小，否則無法切
    pad_h, pad_w = max(0, tile - h), max(0, tile - w)
    if pad_h or pad_w:
        crop = cv2.copyMakeBorder(crop, 0, pad_h, 0, pad_w, cv2.BORDER_REFLECT_101)
    H2, W2 = crop.shape[:2]

    # 累加每個類別的機率，以及每個像素被算過幾次（重疊區要平均）
    acc = np.zeros((NUM_CLASSES, H2, W2), np.float32)
    cnt = np.zeros((H2, W2), np.float32)

    for ty in tile_positions(H2, tile, stride):
        for tx in tile_positions(W2, tile, stride):
            patch = crop[ty:ty + tile, tx:tx + tile]
            prob = predict_probs(model, Image.fromarray(patch), device) # [C, tile, tile]
            acc[:, ty:ty + tile, tx:tx + tile] += prob
            cnt[ty:ty + tile, tx:tx + tile] += 1

    prob = acc / np.maximum(cnt, 1)          # 重疊處取平均
    non_ocean = 1.0 - prob[OCEAN_INDEX]      # 非海洋機率
    cls = prob[1:].argmax(axis=0) + 1        # 非海洋類別中機率最高的索引
    mask = np.where(non_ocean > threshold, cls, OCEAN_INDEX).astype(np.uint8)
    return mask[:h, :w]


def close_mask(mask, kernel_size):
    """逐類別做形態學閉運算，把斷裂的細線接起來（漁網很有效）。

    不能對整張「類別遮罩」直接做閉運算，因為那會把不同類別的數值混在一起。
    這裡只把閉運算補出來的像素，填到目前還是海洋的位置，不會吃掉既有類別。
    """
    if kernel_size <= 0:
        return mask
    kernel = np.ones((int(kernel_size), int(kernel_size)), np.uint8)
    out = mask.copy()
    for c in range(1, NUM_CLASSES):
        cm = (mask == c).astype(np.uint8)
        if not cm.any():
            continue
        cm = cv2.morphologyEx(cm, cv2.MORPH_CLOSE, kernel)
        fill = (cm > 0) & (out == OCEAN_INDEX)
        out[fill] = c
    return out


def find_objects(mask, coarse_probs, scale_xy, min_area, allowed_ids=None):
    """把類別遮罩拆成一個個物件框。

    連通元件是「同一類別、彼此相連」的像素；不同類別即使相鄰，
    也會各自變成不同的框。距離太近的兩個物件仍可能被合併，
    這是語意分割的先天限制。
    """
    objects = []
    C = coarse_probs.shape[0]
    sx, sy = scale_xy

    for c in range(1, C): # 0 是海洋，不需要框
        if allowed_ids is not None and c not in allowed_ids:
            continue
        cm = (mask == c).astype(np.uint8)
        if not cm.any():
            continue

        n, labels, stats, _ = cv2.connectedComponentsWithStats(cm, 8)
        for i in range(1, n):
            area = int(stats[i, cv2.CC_STAT_AREA])
            if area < min_area:
                continue # 太小的色塊視為雜訊

            x = int(stats[i, cv2.CC_STAT_LEFT])
            y = int(stats[i, cv2.CC_STAT_TOP])
            w = int(stats[i, cv2.CC_STAT_WIDTH])
            h = int(stats[i, cv2.CC_STAT_HEIGHT])

            # 分數：粗篩機率圖在該框內的平均（粗篩解析度較低，但足夠排序）
            cx1, cy1 = int(x * sx), int(y * sy)
            cx2 = min(coarse_probs.shape[2], max(cx1 + 1, int((x + w) * sx)))
            cy2 = min(coarse_probs.shape[1], max(cy1 + 1, int((y + h) * sy)))
            score = float(coarse_probs[c, cy1:cy2, cx1:cx2].mean()) if cy2 > cy1 else 0.0

            objects.append({
                "class_id": c,
                "class_name": CLASS_NAMES[c],
                "box": [x, y, x + w, y + h], # x1, y1, x2, y2
                "area": area,
                "score": round(score, 4),
            })

    # 先按類別，再按面積由大到小排序，方便閱讀
    objects.sort(key=lambda o: (o["class_id"], -o["area"]))
    return objects


def whole_image_inference(model, pil, device, min_area, allowed_ids=None, close=0):
    """整張原圖一次推論，適合 300×400 這類小圖。

    與 --full-image 訓練完全一致：不粗篩、不切貼片、不縮放，
    模型看到的就是原始尺寸，因此物件尺度不會對不上。

    流程：
    1. 對整張圖算每個像素的類別機率
    2. 每個像素取機率最高的類別 → 類別遮罩
    3. 可選的閉運算，接合斷裂的細線
    4. 每個類別各自做連通元件 → 物件框；海洋(0)不出框
    """
    probs = predict_probs(model, pil, device)      # [C, H, W]
    mask = probs.argmax(axis=0).astype(np.uint8)   # 每像素分數最高的類別
    mask = close_mask(mask, close)                 # 先接合細線，再找連通元件

    objects = []
    C = probs.shape[0]
    for c in range(1, C): # 0=ocean，不需要框
        if allowed_ids is not None and c not in allowed_ids:
            continue
        cm = (mask == c).astype(np.uint8)
        if not cm.any():
            continue

        n, labels, stats, _ = cv2.connectedComponentsWithStats(cm, 8)
        for i in range(1, n):
            area = int(stats[i, cv2.CC_STAT_AREA])
            if area < min_area:
                continue
            x = int(stats[i, cv2.CC_STAT_LEFT])
            y = int(stats[i, cv2.CC_STAT_TOP])
            w = int(stats[i, cv2.CC_STAT_WIDTH])
            h = int(stats[i, cv2.CC_STAT_HEIGHT])
            # 分數：這個類別在這團像素上的平均機率（比框內平均更精確）
            score = float(probs[c][labels == i].mean())

            objects.append({
                "class_id": c,
                "class_name": CLASS_NAMES[c],
                "box": [x, y, x + w, y + h],
                "area": area,
                "score": round(score, 4),
            })

    objects.sort(key=lambda o: (o["class_id"], -o["area"]))
    return mask, objects, probs


def process_image(model, path, device, args):
    """對一張圖跑完整流程。

    小圖（長邊 <= --whole-max）或加了 --whole-image 時，直接整張推論；
    大圖才走「粗篩 → 貼片細分」的兩階段流程。
    """
    t0 = time.time()
    pil = Image.open(path).convert("RGB")
    W, H = pil.size
    img_np = np.asarray(pil) # RGB numpy

    if args.whole_image or max(W, H) <= args.whole_max:
        # 整張模式：與 --full-image 訓練一致
        mask, objects, probs = whole_image_inference(
            model, pil, device, args.min_area, args.allowed_ids, args.close
        )
        dt = time.time() - t0
        print(f"{path.name}: {W}x{H}, 整張推論, 物件 {len(objects)} 個, {dt:.2f}s")
        return mask, objects, img_np, dt, probs

    # 以下是大圖的兩階段流程
    # 階段 A：找候選區域；coarse_probs 留著算物件分數
    boxes, coarse_probs = coarse_boxes(
        model, pil, device, args.coarse_long, args.coarse_thr,
        args.coarse_area, args.margin
    )

    # 階段 B：每個候選框各自細分，拼回整張類別遮罩
    mask = np.zeros((H, W), np.uint8) # 預設全部是海洋(0)
    for box in boxes:
        m = fine_mask_for_box(
            model, img_np, box, device, args.tile, args.overlap, args.fine_thr
        )
        x1, y1, x2, y2 = box
        region = mask[y1:y2, x1:x2]
        # 只把細分結果中的「非海洋」蓋上去，避免後面的框把前面的偵測洗掉
        np.copyto(region, m, where=(m > OCEAN_INDEX))

    # 可選：把斷裂的細線接起來（例如漁網）
    mask = close_mask(mask, args.close)

    # 把類別遮罩換成物件框
    scale_xy = (coarse_probs.shape[2] / W, coarse_probs.shape[1] / H)
    objects = find_objects(mask, coarse_probs, scale_xy, args.min_area, args.allowed_ids)

    dt = time.time() - t0
    print(f"{path.name}: {W}x{H}, 候選框 {len(boxes)} 個, 物件 {len(objects)} 個, {dt:.2f}s")
    return mask, objects, img_np, dt, coarse_probs


def save_outputs(path, mask, objects, out_dir, img_np, dt, coarse_probs,
                 save_prob=False, fill_mask=False):
    """儲存遮罩、彩色遮罩、疊圖與 JSON。"""
    out_dir.mkdir(parents=True, exist_ok=True)
    stem = path.stem
    H, W = mask.shape

    # 原始類別遮罩：像素值就是類別索引（0..N-1），不是 0/255。
    # 直接打開會很暗，這是正常的；要看顏色請開 *_mask_color.png。
    cv2.imwrite(str(out_dir / f"{stem}_mask.png"), mask)

    # 彩色遮罩：把每個類別索引換成配置的顏色，方便肉眼檢查
    color_mask = np.zeros((H, W, 3), np.uint8)
    for c in range(1, NUM_CLASSES):
        color_mask[mask == c] = CLASS_COLORS[c]
    cv2.imwrite(str(out_dir / f"{stem}_mask_color.png"), color_mask)

    # 非海洋機率圖：越白代表模型越確定有東西
    if save_prob:
        non_ocean = 1.0 - coarse_probs[OCEAN_INDEX]
        cv2.imwrite(str(out_dir / f"{stem}_prob.png"),
                    np.clip(non_ocean * 255, 0, 255).astype(np.uint8))

    # 疊圖：依預測遮罩畫物件輪廓；--fill 另外半透明填色
    overlay = cv2.cvtColor(img_np, cv2.COLOR_RGB2BGR).copy()
    if fill_mask:
        for c in range(1, NUM_CLASSES):
            sel = mask == c
            if sel.any():
                overlay[sel] = (
                    0.5 * overlay[sel] + 0.5 * np.array(CLASS_COLORS[c])
                ).astype(np.uint8)

    for obj in objects:
        # Sky remains in the predicted mask and JSON, but is not outlined on the overlay.
        if obj["class_name"] == "sky":
            continue

        x1, y1, x2, y2 = obj["box"]
        color = (0, 255, 0) # 所有物件統一用綠色輪廓

        # 小圖（例如 300×400）用 1 像素細線，大圖才加粗；LINE_8 比 LINE_AA 銳利
        if max(W, H) <= 1024:
            thickness = 1
        else:
            thickness = max(2, min(x2 - x1, y2 - y1) // 100)
        # 只取該物件類別在其外接區域內的遮罩，輪廓跟隨像素分割形狀。
        component = (mask[y1:y2, x1:x2] == obj["class_id"]).astype(np.uint8)
        contours, _ = cv2.findContours(
            component, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE
        )
        cv2.drawContours(
            overlay, contours, -1, color, thickness, cv2.LINE_8, offset=(x1, y1)
        )

        # 框上方的小字：類別名稱 + 分數，例如 fish 0.92
        label = f"{obj['class_name']} {obj['score']:.2f}"
        text_pos = (x1 + 1, max(12, y1 - 4))
        # 先畫一層黑色細描邊，再畫綠色字，讓文字在亮色海面上也看得清楚
        cv2.putText(overlay, label, text_pos, cv2.FONT_HERSHEY_SIMPLEX,
                    0.5, (0, 0, 0), 2, cv2.LINE_8)
        cv2.putText(overlay, label, text_pos, cv2.FONT_HERSHEY_SIMPLEX,
                    0.5, color, 1, cv2.LINE_8)
    # JPG 給一般瀏覽；PNG 無損，線條與文字最銳利
    cv2.imwrite(str(out_dir / f"{stem}_overlay.jpg"), overlay,
                [cv2.IMWRITE_JPEG_QUALITY, 95])
    cv2.imwrite(str(out_dir / f"{stem}_overlay.png"), overlay)

    # JSON：給其他程式或手機端使用的結構化結果
    with open(out_dir / f"{stem}.json", "w", encoding="utf-8") as f:
        json.dump({
            "image": path.name,
            "width": int(W),
            "height": int(H),
            "class_names": CLASS_NAMES,
            "objects": objects,
            "infer_seconds": round(dt, 3),
        }, f, ensure_ascii=False, indent=2)


def parse_classes(text):
    """把 --classes 的字串（類別名稱，逗號分隔）轉成類別索引集合。"""
    if not text:
        return None
    lookup = {name.lower(): i for i, name in enumerate(CLASS_NAMES)}
    ids = set()
    for raw in text.split(","):
        key = raw.strip().lower()
        if not key:
            continue
        if key not in lookup:
            raise SystemExit(
                f"未知類別：{raw.strip()}\n"
                f"可用名稱：{', '.join(CLASS_NAMES)}"
            )
        ids.add(lookup[key])
    return ids or None


def iter_images(path):
    """接受單一檔案或資料夾，回傳要處理的影像清單。"""
    p = Path(path)
    if p.is_file():
        return [p]
    return sorted(x for x in p.rglob("*") if x.suffix.lower() in IMAGE_EXTS)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--checkpoint", required=True, help="訓練好的 best.pt")
    ap.add_argument("--image", help="單張影像")
    ap.add_argument("--dir", help="影像資料夾")
    ap.add_argument("--out", default="outputs", help="輸出資料夾")
    ap.add_argument("--whole-image", action="store_true",
                    help="不論影像尺寸都整張原尺寸推論")
    ap.add_argument("--whole-max", type=int, default=640,
                    help="長邊不超過此值時整張原尺寸推論（預設 640）")
    ap.add_argument("--tile", type=int, default=512, help="細分貼片邊長")
    ap.add_argument("--overlap", type=int, default=64, help="貼片重疊像素")
    ap.add_argument("--coarse-long", type=int, default=1600, help="粗篩縮圖長邊")
    ap.add_argument("--coarse-thr", type=float, default=0.3, help="粗篩非海洋門檻")
    ap.add_argument("--fine-thr", type=float, default=0.5, help="細分非海洋門檻")
    ap.add_argument("--coarse-area", type=int, default=30, help="粗篩最小面積")
    ap.add_argument("--min-area", type=int, default=100, help="物件最小面積")
    ap.add_argument("--margin", type=int, default=128, help="候選框外擴像素")
    ap.add_argument("--close", type=int, default=0,
                    help="形態學閉運算核大小，用來接合斷裂的細線（漁網）；0 = 關閉")
    ap.add_argument("--save-prob", action="store_true",
                    help="額外儲存非海洋機率圖（*_prob.png）")
    ap.add_argument("--fill", action="store_true",
                    help="在 overlay 上填類別顏色；預設只畫框")
    ap.add_argument("--classes", default=None,
                    help="只輸出這些類別的框，例如 fish,boat,bird")
    args = ap.parse_args()

    if not args.image and not args.dir:
        ap.error("請提供 --image 或 --dir")

    args.allowed_ids = parse_classes(args.classes)

    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    model = load_model(args.checkpoint, device)
    print(f"裝置：{device}")
    print(f"類別：{', '.join(f'{i}={n}' for i, n in enumerate(CLASS_NAMES))}")

    images = iter_images(args.image or args.dir)
    if not images:
        print("找不到影像")
        return

    out_dir = Path(args.out)
    total = 0.0
    for p in images:
        mask, objects, img_np, dt, coarse_probs = process_image(model, p, device, args)
        save_outputs(p, mask, objects, out_dir, img_np, dt, coarse_probs,
                     args.save_prob, args.fill)
        total += dt

    print(f"共 {len(images)} 張，總計 {total:.2f}s（平均 {total / len(images):.2f}s/張）")
    print(f"輸出：{out_dir}")


if __name__ == "__main__":
    main()
