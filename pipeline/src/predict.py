"""YOLO-OBB 推論：旋轉框、圓角標籤、JSON。

常用參數：
    --conf 0.5                     全部類別的基本門檻
    --class-thr net=0.35           類別專屬門檻
    --classes fish,boat,net        只輸出這些類別
    --imgsz 1280                   推論輸入尺寸
    --json-only                    只存 JSON，不畫圖
"""
import argparse
import json
import sys
import time
from pathlib import Path

import cv2
import numpy as np

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

from config import (
    ANNOTATIONS_DIR,
    BACKGROUND_LABELS,
    CLASS_COLORS,
    CLASS_NAMES,
    DEFAULT_CONF,
    DEFAULT_IMGSZ,
    DEFAULT_WEIGHTS,
    IGNORE_LABELS,
    LABEL_TO_CLASS,
    OUTPUTS_DIR,
)

# 支援的影像副檔名
IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".bmp", ".tif", ".tiff"}

# 旋轉框實際重疊 IoU，用於 NMS 後處理
def polygon_iou(poly_a, poly_b):
    """兩個凸四邊形的實際重疊 IoU（旋轉框）。"""
    pa = np.asarray(poly_a, dtype=np.float32).reshape(-1, 2)
    pb = np.asarray(poly_b, dtype=np.float32).reshape(-1, 2)
    area_a = float(abs(cv2.contourArea(pa)))
    area_b = float(abs(cv2.contourArea(pb)))
    if area_a <= 0.0 or area_b <= 0.0:
        return 0.0
    try:
        inter, _ = cv2.intersectConvexConvex(pa, pb)
    except cv2.error:
        return 0.0
    inter = float(inter)
    uni = area_a + area_b - inter
    return inter / uni if uni > 0.0 else 0.0


# 評估用真值框：讀 LabelMe JSON 並轉成最小外接旋轉框
def load_gt_boxes(json_path):
    """讀 LabelMe JSON，轉成真值旋轉框（4x2 角點），忽略 ocean / sky / ignore。"""
    from labelme_to_obb import shape_to_obb

    data = json.loads(Path(json_path).read_text(encoding="utf-8"))
    boxes = []
    for shape in data.get("shapes", []):
        key = str(shape.get("label", "")).strip().lower()
        if key in BACKGROUND_LABELS or key in IGNORE_LABELS:
            continue
        if key not in LABEL_TO_CLASS:
            continue
        box = shape_to_obb(shape)
        if box is None:
            continue
        if abs(cv2.contourArea(box)) < 1:
            continue
        boxes.append(box)
    return boxes


# Precision 評估：每個最終預測框的中心是否落在任何真值框內
def eval_precision(objects, gt_boxes):
    """以最終畫出的框對真值旋轉框評估（不看類別、不限一對一）。

    命中條件：預測框的中心點落在任何一個真值旋轉框內。
    回傳 (tp, fp)。
    """
    tp = 0
    fp = 0
    gt_polys = [np.asarray(gt, dtype=np.float32).reshape(-1, 2)
                for gt in gt_boxes]
    for obj in sorted(objects, key=lambda o: o["score"], reverse=True):
        poly = obj.get("polygon")
        if poly is None:
            x1, y1, x2, y2 = obj["box"]
            poly = [[x1, y1], [x2, y1], [x2, y2], [x1, y2]]
        pts = np.asarray(poly, dtype=np.float32).reshape(-1, 2)
        cx, cy = (float(v) for v in pts.mean(axis=0))
        hit = any(cv2.pointPolygonTest(gt_poly, (cx, cy), False) >= 0
                  for gt_poly in gt_polys)
        if hit:
            tp += 1
        else:
            fp += 1
    return tp, fp


# 後處理 NMS：同類別重疊過高的框只留分數最高者
def nms_objects(objects, iou_thr):
    """所有類別共用：依分數由高到低，同類別重疊超過 iou_thr 的框只留最高分的那個。"""
    kept = []
    for obj in sorted(objects, key=lambda o: o["score"], reverse=True):
        poly = obj.get("polygon")
        suppressed = False
        if poly is not None:
            for k in kept:
                if k["class_id"] != obj["class_id"] or k.get("polygon") is None:
                    continue
                if polygon_iou(poly, k["polygon"]) > iou_thr:
                    suppressed = True
                    break
        if not suppressed:
            kept.append(obj)
    return kept


def parse_classes(text):
    """--classes 的字串（類別名稱，逗號分隔）→ 類別索引集合。"""
    if not text:
        return None
    lookup = {name.lower(): i for i, name in enumerate(CLASS_NAMES)}
    ids = set()
    for raw in text.split(","):
        key = raw.strip().lower()
        if not key:
            continue
        if key not in lookup:
            raise SystemExit(f"未知類別：{raw.strip()}；可用：{', '.join(CLASS_NAMES)}")
        ids.add(lookup[key])
    return ids or None


def parse_class_thr(text):
    """--class-thr 的字串（例如 net=0.35,fish=0.65）→ {class_id: threshold}。"""
    if not text:
        return {}
    lookup = {name.lower(): i for i, name in enumerate(CLASS_NAMES)}
    result = {}
    for raw in text.split(","):
        item = raw.strip()
        if not item:
            continue
        if "=" not in item:
            raise SystemExit(f"格式錯誤：{item}，應為 類別=數值，例如 net=0.35")
        name, value = item.split("=", 1)
        key = name.strip().lower()
        if key not in lookup:
            raise SystemExit(f"未知類別：{name.strip()}；可用：{', '.join(CLASS_NAMES)}")
        try:
            thr = float(value)
        except ValueError:
            raise SystemExit(f"門檻不是數字：{item}")
        if not 0.0 <= thr <= 1.0:
            raise SystemExit(f"門檻必須在 0～1：{item}")
        result[lookup[key]] = thr
    return result


def rounded_rect(image, pt1, pt2, color, radius, thickness=-1):
    """畫圓角矩形（實心或外框）。"""
    x1, y1 = int(pt1[0]), int(pt1[1])
    x2, y2 = int(pt2[0]), int(pt2[1])
    r = max(0, min(int(radius), (x2 - x1) // 2, (y2 - y1) // 2))
    if r == 0:
        cv2.rectangle(image, (x1, y1), (x2, y2), color, thickness)
        return

    if thickness < 0:
        cv2.rectangle(image, (x1 + r, y1), (x2 - r, y2), color, -1)
        cv2.rectangle(image, (x1, y1 + r), (x2, y2 - r), color, -1)
        for cx, cy in ((x1 + r, y1 + r), (x2 - r, y1 + r),
                       (x1 + r, y2 - r), (x2 - r, y2 - r)):
            cv2.circle(image, (cx, cy), r, color, -1)
    else:
        cv2.rectangle(image, (x1 + r, y1), (x2 - r, y2), color, thickness)
        cv2.rectangle(image, (x1, y1 + r), (x2, y2 - r), color, thickness)
        for cx, cy in ((x1 + r, y1 + r), (x2 - r, y1 + r),
                       (x1 + r, y2 - r), (x2 - r, y2 - r)):
            cv2.circle(image, (cx, cy), r, color, thickness)


def draw_label(image, x_top, y_top, label, color):
    """在 (x_top, y_top) 上方畫類別色圓角標籤與黑色文字。"""
    H, W = image.shape[:2]
    scale = max(1.0, min(W, H) / 1000.0)
    font_scale = 0.5 * scale
    text_thickness = max(1, int(round(scale)))

    (tw, th), _ = cv2.getTextSize(label, cv2.FONT_HERSHEY_SIMPLEX,
                                  font_scale, text_thickness)
    pad = max(3, int(round(scale * 3)))
    gap = max(2, int(round(scale * 4)))
    label_w = tw + 2 * pad
    label_h = th + 2 * pad

    lx1 = int(x_top)
    ly2 = int(y_top - gap)
    ly1 = ly2 - label_h
    if ly1 < 0:
        ly1 = int(y_top + gap)
        ly2 = ly1 + label_h

    lx1 = max(0, min(lx1, W - label_w))
    lx2 = lx1 + label_w
    ly2 = min(H - 1, ly2)
    ly1 = max(0, ly2 - label_h)

    radius = max(2, label_h // 4)
    rounded_rect(image, (lx1, ly1), (lx2, ly2), color, radius, -1)
    cv2.putText(image, label, (lx1 + pad, ly1 + pad + th),
                cv2.FONT_HERSHEY_SIMPLEX, font_scale, (0, 0, 0),
                text_thickness, cv2.LINE_8)


def draw_polygon(image, polygon, label, color):
    """畫旋轉框多邊形與標籤。"""
    H, W = image.shape[:2]
    scale = max(1.0, min(W, H) / 1000.0)
    thickness = max(1, int(round(scale * 1.2)))

    pts = np.asarray(polygon, dtype=np.float32).reshape(-1, 2)
    cv2.polylines(image, [pts.astype(np.int32).reshape(-1, 1, 2)], True,
                  color, thickness, cv2.LINE_8)
    draw_label(image, float(pts[:, 0].min()), float(pts[:, 1].min()), label, color)


def draw_box(image, box, label, color):
    """備用：若載入的是軸對齊偵測模型，仍可畫一般矩形。"""
    x1, y1, x2, y2 = (int(v) for v in box)
    H, W = image.shape[:2]
    scale = max(1.0, min(W, H) / 1000.0)
    thickness = max(1, int(round(scale * 1.2)))
    cv2.rectangle(image, (x1, y1), (x2, y2), color, thickness, cv2.LINE_8)
    draw_label(image, x1, y1, label, color)


def process_image(model, path, args):
    """單張推論：讀圖 → YOLO-OBB → 過濾 → 畫旋轉框 → 存檔。

    JSON 只記錄一個用時 infer_seconds：
    從讀圖、推論、畫框到輸出圖片的總時間（不含模型載入與熱機）。
    """
    t_start = time.perf_counter()
    prefiltered = False

    # 快速篩選：大部分純海洋圖片不需要完整 1280 推論
    if args.prefilter:
        reduce_flag = {
            1: cv2.IMREAD_COLOR,
            2: cv2.IMREAD_REDUCED_COLOR_2,
            4: cv2.IMREAD_REDUCED_COLOR_4,
            8: cv2.IMREAD_REDUCED_COLOR_8,
        }.get(args.prefilter_reduce, cv2.IMREAD_REDUCED_COLOR_4)
        small = cv2.imread(str(path), reduce_flag)
        if small is not None:
            sh, sw = small.shape[:2]
            # 只有大圖才值得先篩選；小圖直接走完整流程
            if max(sw, sh) * args.prefilter_reduce > 1024:
                screen = model.predict(
                    source=small,
                    imgsz=args.prefilter_imgsz,
                    conf=args.prefilter_conf,
                    iou=args.iou,
                    device=args.device,
                    max_det=1,
                    classes=sorted(args.allowed_ids) if args.allowed_ids else None,
                    verbose=False,
                )[0]
                obb = getattr(screen, "obb", None)
                boxes = getattr(screen, "boxes", None)
                found = (len(obb) if obb is not None else 0) + \
                        (len(boxes) if boxes is not None else 0)

                # 快速篩選沒抓到任何物件：視為純海，直接跳過完整推論
                if found == 0:
                    # 0 物件：直接跳過，不寫任何檔案
                    return 0, time.perf_counter() - t_start, True, []

    img = cv2.imread(str(path))
    if img is None:
        print(f"  [跳過] 讀不到：{path.name}")
        return 0, 0.0, False, None
    H, W = img.shape[:2]

    # 完整推論：YOLO-OBB 偵測旋轉框
    results = model.predict(
        source=img,
        imgsz=args.imgsz,
        conf=args.base_conf,
        iou=args.iou,
        device=args.device,
        max_det=args.max_det,
        classes=sorted(args.allowed_ids) if args.allowed_ids else None,
        verbose=False,
    )
    r = results[0]
    objects = []

    # 整理 OBB 結果：套用類別門檻、最小面積，再做旋轉框 NMS
    obb = getattr(r, "obb", None)
    if obb is not None and len(obb) > 0:
        polygons = obb.xyxyxyxy.cpu().numpy()      # [N, 4, 2]
        confs = obb.conf.cpu().numpy()
        clss = obb.cls.cpu().numpy().astype(int)

        for polygon, score, cls in zip(polygons, confs, clss):
            if args.allowed_ids and cls not in args.allowed_ids:
                continue
            threshold = args.class_thr.get(cls, args.conf)
            if float(score) < threshold:
                continue

            pts = np.asarray(polygon, dtype=np.float32).reshape(4, 2)
            area = int(abs(cv2.contourArea(pts)))
            if area < args.min_area:
                continue

            x1, y1 = pts.min(axis=0)
            x2, y2 = pts.max(axis=0)
            objects.append({
                "class_id": int(cls),
                "class_name": CLASS_NAMES[cls],
                "box": [round(float(x1), 1), round(float(y1), 1),
                        round(float(x2), 1), round(float(y2), 1)],
                "polygon": pts.round(1).tolist(),
                "area": area,
                "score": round(float(score), 4),
            })
        objects = nms_objects(objects, args.iou)
    else:
        # 備援：若載入的是舊的軸對齊偵測權重，改用一般矩形整理
        boxes = getattr(r, "boxes", None)
        if boxes is not None and len(boxes) > 0:
            xyxy = boxes.xyxy.cpu().numpy()
            confs = boxes.conf.cpu().numpy()
            clss = boxes.cls.cpu().numpy().astype(int)
            for box, score, cls in zip(xyxy, confs, clss):
                if args.allowed_ids and cls not in args.allowed_ids:
                    continue
                threshold = args.class_thr.get(cls, args.conf)
                if float(score) < threshold:
                    continue
                x1, y1, x2, y2 = (float(v) for v in box)
                area = int((x2 - x1) * (y2 - y1))
                if area < args.min_area:
                    continue
                objects.append({
                    "class_id": int(cls),
                    "class_name": CLASS_NAMES[cls],
                    "box": [round(x1, 1), round(y1, 1), round(x2, 1), round(y2, 1)],
                    "polygon": None,
                    "area": area,
                    "score": round(float(score), 4),
                })

    stem = path.stem

    # 畫框與輸出：只有指定 --out 且真的有物件時才寫圖/JSON
    if args.out is not None and not args.json_only and objects:
        overlay = img.copy()
        for obj in objects:
            color = CLASS_COLORS[obj["class_id"]]
            label = f"{obj['class_name']} {obj['score']:.2f}"
            if obj["polygon"] is not None:
                draw_polygon(overlay, obj["polygon"], label, color)
            else:
                draw_box(overlay, obj["box"], label, color)

        cv2.imwrite(str(args.out / f"{stem}_overlay.jpg"), overlay,
                    [cv2.IMWRITE_JPEG_QUALITY, 95])
        if args.save_png:
            cv2.imwrite(str(args.out / f"{stem}_overlay.png"), overlay)

    elapsed = time.perf_counter() - t_start

    # 輸出 JSON（記錄圖片尺寸、物件框、總耗時）
    if args.out is not None and objects:
        with open(args.out / f"{stem}.json", "w", encoding="utf-8") as f:
            json.dump({
                "image": path.name,
                "width": int(W),
                "height": int(H),
                "class_names": CLASS_NAMES,
                "objects": objects,
                # 從讀圖到輸出圖片的總時間
                "infer_seconds": round(elapsed, 4),
                "prefiltered": False,
            }, f, ensure_ascii=False, indent=2)

    return len(objects), elapsed, prefiltered, objects


# 把 --image 或 --dir 轉成要推論的圖片清單（遞迴搜尋影像檔）
def iter_images(path):
    """展開單張影像或資料夾內所有支援的圖片路徑。"""
    p = Path(path)
    if p.is_file():
        return [p]
    return sorted(x for x in p.rglob("*") if x.suffix.lower() in IMAGE_EXTS)


# 主程式：載入模型、逐張推論、輸出結果並彙整 Precision 評估
def main():
    """主程式：載入模型對圖片執行 OBB 推論、畫框並輸出結果與評估。"""
    # 解析命令列參數（推論門檻、篩選設定、輸出與評估選項）
    ap = argparse.ArgumentParser()
    ap.add_argument("--checkpoint", default=str(DEFAULT_WEIGHTS))
    ap.add_argument("--image", help="單張影像")
    ap.add_argument("--dir", help="影像資料夾")
    ap.add_argument("--out", default=None,
                    help="輸出資料夾；不給就只印結果，不建立任何資料夾")
    ap.add_argument("--imgsz", type=int, default=DEFAULT_IMGSZ)
    ap.add_argument("--conf", type=float, default=DEFAULT_CONF,
                    help="全部類別的基本置信度門檻")
    ap.add_argument("--iou", type=float, default=0.5,
                    help="NMS IoU 門檻（所有類別共用；重疊超過此值的同類別框只留最高分）")
    ap.add_argument("--min-area", type=int, default=0, help="旋轉框最小面積")
    ap.add_argument("--max-det", type=int, default=300, help="每張最多幾個框")
    ap.add_argument("--device", default="0", help="0 = GPU，cpu = CPU")
    ap.add_argument("--classes", default=None,
                    help="只輸出這些類別，例如 fish,boat,net")
    ap.add_argument("--class-thr", default=None,
                    help="類別專屬門檻，例如 net=0.35,fish=0.65")
    ap.add_argument("--save-png", action="store_true",
                    help="額外儲存無損 PNG overlay（較慢、檔案大）")
    ap.add_argument("--json-only", action="store_true",
                    help="只存 JSON，不畫框、不存圖片（最快）")
    ap.add_argument("--prefilter", dest="prefilter", action="store_true", default=True,
                    help="開啟快速篩選（預設開啟）")
    ap.add_argument("--no-prefilter", dest="prefilter", action="store_false",
                    help="關閉快速篩選，全部走完整推論")
    ap.add_argument("--prefilter-imgsz", type=int, default=480,
                    help="快速篩選的輸入尺寸（預設480）")
    ap.add_argument("--prefilter-conf", type=float, default=0.01,
                    help="快速篩選的置信度門檻；越低越不容易漏檢")
    ap.add_argument("--prefilter-reduce", type=int, default=8,
                    choices=[1, 2, 4, 8],
                    help="縮圖解碼倍率：1/2、1/4、1/8（預設 8；不支援 1/12）")
    ap.add_argument("--annotations", default=str(ANNOTATIONS_DIR),
                    help="LabelMe JSON 資料夾；用來算最終畫出框的 Precision（給空字串則不算）")
    args = ap.parse_args()

    if not args.image and not args.dir:
        ap.error("請提供 --image 或 --dir")

    ckpt = Path(args.checkpoint)
    if not ckpt.exists():
        raise SystemExit(f"找不到權重：{ckpt}")

    args.allowed_ids = parse_classes(args.classes)
    args.class_thr = parse_class_thr(args.class_thr)
    args.out = Path(args.out) if args.out else None
    if args.out is not None:
        args.out.mkdir(parents=True, exist_ok=True)

    # 載入 YOLO 模型
    from ultralytics import YOLO
    model = YOLO(str(ckpt))

    # 熱機：把 CUDA / predictor 的初始化排除在單張計時之外
    model.predict(source=np.zeros((384, 640, 3), dtype=np.uint8),
                  imgsz=args.imgsz, device=args.device, verbose=False)
    if args.prefilter:
        model.predict(source=np.zeros((270, 480, 3), dtype=np.uint8),
                      imgsz=args.prefilter_imgsz, device=args.device, verbose=False)

    print(f"權重：{ckpt}")
    print(f"類別：{', '.join(f'{i}={n}' for i, n in enumerate(CLASS_NAMES))}")
    if args.class_thr:
        print("類別門檻：" + ", ".join(
            f"{CLASS_NAMES[c]}={v}" for c, v in sorted(args.class_thr.items())
        ))

    images = iter_images(args.image or args.dir)
    if not images:
        print("找不到影像")
        return

    args.base_conf = min([args.conf] + list(args.class_thr.values()))

    # 建立 LabelMe JSON 索引（用檔名 stem 對應圖片），供 Precision 評估
    gt_index = {}
    if args.annotations:
        ann_dir = Path(args.annotations)
        if ann_dir.is_dir():
            for jf in ann_dir.rglob("*.json"):
                gt_index[jf.stem] = jf
        else:
            print(f"找不到標註資料夾：{ann_dir}")

    total_boxes = 0
    total_time = 0.0
    gate_count = 0
    gate_time = 0.0
    full_count = 0
    full_time = 0.0
    tp_total = 0
    fp_total = 0
    eval_images = 0
    n = len(images)
    # 逐張影像推論，並累計耗時、物件數與評估結果
    for idx, p in enumerate(images, 1):
        count, dt, prefiltered, objects = process_image(model, p, args)
        total_boxes += count
        total_time += dt
        if prefiltered:
            gate_count += 1
            gate_time += dt
        else:
            full_count += 1
            full_time += dt

        # 有對應標註時，比對最終畫出的框計算 TP/FP
        if objects is not None and p.stem in gt_index:
            gt_boxes = load_gt_boxes(gt_index[p.stem])
            tp, fp = eval_precision(objects, gt_boxes)
            tp_total += tp
            fp_total += fp
            eval_images += 1

        suffix = "（快速篩選）" if prefiltered else ""
        print(f"[{idx}/{n}] {p.name}: {count} 個物件, {dt * 1000:.0f} ms{suffix}")

    # 輸出整體時間統計
    print(f"\n共 {n} 張，{total_boxes} 個物件，總計 {total_time:.2f}s"
          f"（平均 {total_time / n * 1000:.1f} ms/張）")
    if gate_count:
        print(f"  快速篩選（0 物件）：{gate_count} 張，平均 "
              f"{gate_time / gate_count * 1000:.1f} ms/張")
    if full_count:
        print(f"  完整推論（含篩選）：{full_count} 張，平均 "
              f"{full_time / full_count * 1000:.1f} ms/張")
    if args.out is not None:
        print(f"輸出：{args.out}")
    else:
        print("未指定 --out，沒有寫入任何檔案。")

    # 輸出 Precision 評估結果與本次使用的門檻
    if eval_images > 0:
        print("\n框 Precision（預測框中心落在真值框內算命中、不看類別，"
              "以最終畫出的框為準）：")
        if tp_total + fp_total > 0:
            print(f"  Precision = {tp_total} / ({tp_total} + {fp_total}) = "
                  f"{tp_total / (tp_total + fp_total):.4f}"
                  f"（TP={tp_total}，FP={fp_total}，已評估 {eval_images} 張有標註的圖）")
        else:
            print(f"  無預測框，無法計算（已評估 {eval_images} 張有標註的圖）")
        thr_text = ", ".join(f"{CLASS_NAMES[c]}={v:g}"
                             for c, v in sorted(args.class_thr.items()))
        print(f"  （已套用 conf={args.conf:g}、iou={args.iou:g}"
              + (f"、class-thr={thr_text}" if thr_text else "")
              + "）")
    elif args.annotations:
        print("\n框 Precision：無可比對的標註 JSON（略過）。")


if __name__ == "__main__":
    main()
