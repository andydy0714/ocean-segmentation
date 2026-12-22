r"""把 LabelMe / X-AnyLabeling 的 JSON 多邊形轉成 YOLO-OBB 旋轉框標籤。

用法：
    python src\labelme_to_obb.py

OBB 標籤格式：
    class x1 y1 x2 y2 x3 y3 x4 y4
    四個角點，座標都除以圖片寬高（0～1）。

轉換方式：
    - 多邊形 → cv2.minAreaRect 的最小外接旋轉矩形（4 個角）
    - 矩形 → 直接取四角
    - 圓形 → 外接正方形
    - 線條 → 加最小厚度後取外接矩形

ocean / sky / ignore 會跳過。
"""
import argparse
import json
import sys
from pathlib import Path

import cv2
import numpy as np

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

from config import (
    ANNOTATIONS_DIR,
    BACKGROUND_LABELS,
    CLASS_NAMES,
    FRAMES_5SEC_DIR,
    IGNORE_LABELS,
    LABEL_TO_CLASS,
    LABELS_5SEC_DIR,
)


def fallback_box(pts):
    """退化情況：用軸對齊外接矩形，必要時補最小厚度。"""
    x1, y1 = pts.min(axis=0)
    x2, y2 = pts.max(axis=0)
    if x2 - x1 < 2:
        cx = (x1 + x2) / 2
        x1, x2 = cx - 1, cx + 1
    if y2 - y1 < 2:
        cy = (y1 + y2) / 2
        y1, y2 = cy - 1, cy + 1
    return np.array([[x1, y1], [x2, y1], [x2, y2], [x1, y2]], np.float32)


# 單一 LabelMe shape → 旋轉框四角點（支援多邊形、矩形、圓形、線條）
def shape_to_obb(shape):
    """回傳 4 個角點 (4,2)，或 None。"""
    pts = np.array(shape.get("points", []), dtype=np.float32)
    if pts.size == 0:
        return None
    stype = shape.get("shape_type", "polygon")

    if stype == "circle" and len(pts) >= 2:
        cx, cy = pts[0]
        r = float(np.linalg.norm(pts[1] - pts[0]))
        return np.array([
            [cx - r, cy - r], [cx + r, cy - r],
            [cx + r, cy + r], [cx - r, cy + r],
        ], np.float32)

    if stype == "rectangle" and len(pts) >= 2:
        (x1, y1), (x2, y2) = pts[0], pts[1]
        return np.array([
            [min(x1, x2), min(y1, y2)], [max(x1, x2), min(y1, y2)],
            [max(x1, x2), max(y1, y2)], [min(x1, x2), max(y1, y2)],
        ], np.float32)

    if len(pts) >= 3:
        rect = cv2.minAreaRect(pts)
        w, h = rect[1]
        if w < 1 or h < 1:
            return fallback_box(pts)
        return cv2.boxPoints(rect).astype(np.float32)

    if len(pts) == 2:
        return fallback_box(pts)

    return None


# 主程式：把 annotations 裡所有 LabelMe JSON 轉成 YOLO-OBB txt
def main():
    """主程式：讀取 LabelMe JSON 與影像尺寸並輸出 YOLO-OBB 標籤。"""
    # 解析 JSON、影像與輸出標籤路徑
    ap = argparse.ArgumentParser()
    ap.add_argument("--jsons", default=str(ANNOTATIONS_DIR))
    ap.add_argument("--images", default=str(FRAMES_5SEC_DIR))
    ap.add_argument("--out", default=str(LABELS_5SEC_DIR))
    args = ap.parse_args()

    json_dir = Path(args.jsons)
    image_dir = Path(args.images)
    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)

    files = sorted(json_dir.rglob("*.json"))
    if not files:
        print(f"找不到 JSON：{json_dir}")
        return

    counts = {name: 0 for name in CLASS_NAMES}
    unknown = set()
    skipped = 0
    ok = 0

    for jf in files:
        data = json.loads(jf.read_text(encoding="utf-8"))
        W = data.get("imageWidth")
        H = data.get("imageHeight")
        if W is None or H is None:
            img = cv2.imread(str(image_dir / Path(data.get("imagePath", "")).name))
            if img is None:
                print(f"  [跳過] 缺尺寸：{jf.name}")
                continue
            H, W = img.shape[:2]

        # 轉換每個 shape：背景/忽略類別跳過，其餘轉成 class + 8 個正規化座標
        lines = []
        for shape in data.get("shapes", []):
            raw = str(shape.get("label", "")).strip()
            key = raw.lower()

            if key in BACKGROUND_LABELS or key in IGNORE_LABELS:
                skipped += 1
                continue
            if key not in LABEL_TO_CLASS:
                unknown.add(raw)
                skipped += 1
                continue

            box = shape_to_obb(shape)
            if box is None:
                continue

            box[:, 0] = np.clip(box[:, 0], 0, W - 1)
            box[:, 1] = np.clip(box[:, 1], 0, H - 1)
            if abs(cv2.contourArea(box)) < 1:
                continue

            coords = box / np.array([W, H], dtype=np.float32)
            cls = LABEL_TO_CLASS[key]
            values = " ".join(f"{v:.6f}" for v in coords.reshape(-1))
            lines.append(f"{cls} {values}")
            counts[CLASS_NAMES[cls]] += 1

        # 寫出每張圖的 YOLO-OBB 標籤（空字串代表純海/無物件）
        (out_dir / f"{jf.stem}.txt").write_text("\n".join(lines), encoding="utf-8")
        ok += 1

    # 輸出轉換統計
    print(f"完成：{ok} 個 JSON → {out_dir}")
    for name, count in counts.items():
        print(f"  {name:6s} {count} 個旋轉框")
    print(f"忽略的 shape：{skipped}")
    if unknown:
        print("未知標籤（已忽略）：" + ", ".join(sorted(unknown)))


if __name__ == "__main__":
    main()
