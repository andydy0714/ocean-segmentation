"""把 LabelMe / X-AnyLabeling 的 JSON 標註轉成二值遮罩 PNG。

用法（預設讀 data/annotations、寫 data/masks）：
    python src/labelme_to_mask.py

遮罩編碼：0 = 海洋、255 = 非海洋、128 = 忽略。
"""
import argparse
import json
import sys
from pathlib import Path

import cv2
import numpy as np

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

IGNORE_LABELS = {"ignore", "uncertain", "忽略", "不確定", "unknown"}
OCEAN_LABELS = {"ocean", "sea", "water", "海洋", "海面", "海水"}


def json_to_mask(json_path, out_path, image_dir=None):
    data = json.loads(Path(json_path).read_text(encoding="utf-8"))
    H = data.get("imageHeight")
    W = data.get("imageWidth")

    if (H is None or W is None) and image_dir is not None:
        image_path = image_dir / Path(data.get("imagePath", "")).name
        if image_path.exists():
            img = cv2.imread(str(image_path))
            if img is not None:
                H, W = img.shape[:2]
    if H is None or W is None:
        raise ValueError(f"{json_path.name} 缺少影像尺寸，請提供 --images")

    mask = np.zeros((int(H), int(W)), np.uint8)

    for shape in data.get("shapes", []):
        label = str(shape.get("label", "")).strip().lower()
        if label in IGNORE_LABELS:
            value = 128
        elif label in OCEAN_LABELS:
            value = 0
        else:
            value = 255

        pts = np.array(shape.get("points", []), dtype=np.int32)
        if pts.size == 0:
            continue
        stype = shape.get("shape_type", "polygon")

        if stype == "rectangle" and len(pts) >= 2:
            cv2.rectangle(mask, tuple(pts[0]), tuple(pts[1]), value, -1)
        elif stype == "circle" and len(pts) >= 2:
            r = int(np.linalg.norm(pts[1] - pts[0]))
            cv2.circle(mask, tuple(pts[0]), r, value, -1)
        elif stype == "line" and len(pts) >= 2:
            cv2.line(mask, tuple(pts[0]), tuple(pts[1]), value, 3)
        elif len(pts) >= 3:
            cv2.fillPoly(mask, [pts], value)
        elif len(pts) == 2:
            cv2.line(mask, tuple(pts[0]), tuple(pts[1]), value, 3)

    out_path.parent.mkdir(parents=True, exist_ok=True)
    cv2.imwrite(str(out_path), mask)
    return len(data.get("shapes", []))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--jsons", default="data/annotations")
    ap.add_argument("--images", default="data/frames")
    ap.add_argument("--out", default="data/masks")
    args = ap.parse_args()

    json_dir = Path(args.jsons)
    image_dir = Path(args.images) if args.images else None
    out_dir = Path(args.out)

    files = sorted(json_dir.rglob("*.json"))
    if not files:
        print(f"找不到 JSON：{json_dir}")
        return

    ok, failed = 0, 0
    for jf in files:
        try:
            json_to_mask(jf, out_dir / (jf.stem + ".png"), image_dir)
            ok += 1
        except Exception as e:
            failed += 1
            print(f"  [失敗] {jf.name}: {e}")

    print(f"完成：成功 {ok} 張、失敗 {failed} 張 → {out_dir}")


if __name__ == "__main__":
    main()
