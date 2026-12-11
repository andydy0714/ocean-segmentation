"""把 LabelMe / X-AnyLabeling 的 JSON 標註轉成多類別遮罩 PNG。

用法（預設讀 data/annotations、寫 data/masks）：
    python src/labelme_to_mask.py

轉換規則：
    1. 讀 JSON 裡每個 shape 的 label
    2. 用 config.LABEL_TO_INDEX 查表，把名稱換成類別索引
    3. 用相同的輪廓，把類別索引畫進遮罩（蓋掉背景 0）
    4. 忽略標籤填 128；未知標籤先歸到「其他」並印出警告

遮罩編碼：0=海洋、1..N-1=類別、128=忽略。
"""
import argparse
import json
import sys
from pathlib import Path

import cv2
import numpy as np

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

from config import (
    CLASS_NAMES,
    IGNORE_LABELS,
    LABEL_TO_INDEX,
    MASK_IGNORE,
    UNKNOWN_LABEL_FALLBACK,
)


def json_to_mask(json_path, out_path, image_dir=None, unknown_labels=None):
    """把單一 JSON 標註畫成遮罩 PNG，回傳這張標註了幾個 shape。

    unknown_labels：外部傳進來的 set，用來收集沒對應到的標籤名稱。
    """
    data = json.loads(Path(json_path).read_text(encoding="utf-8"))
    H = data.get("imageHeight")
    W = data.get("imageWidth")

    # 有些標註檔沒有寫尺寸，這時回頭讀對應影像來取得高寬
    if (H is None or W is None) and image_dir is not None:
        image_path = image_dir / Path(data.get("imagePath", "")).name
        if image_path.exists():
            img = cv2.imread(str(image_path))
            if img is not None:
                H, W = img.shape[:2]
    if H is None or W is None:
        raise ValueError(f"{json_path.name} 缺少影像尺寸，請提供 --images")

    # 遮罩先全部填 0（海洋），之後再用標註的形狀覆蓋
    mask = np.zeros((int(H), int(W)), np.uint8)

    for shape in data.get("shapes", []):
        raw_label = str(shape.get("label", "")).strip()
        key = raw_label.lower() # 統一轉小寫，Fish / fish 才不會被當成兩個標籤

        if key in IGNORE_LABELS:
            value = MASK_IGNORE # 不確定/忽略：不參與訓練
        elif key in LABEL_TO_INDEX:
            value = LABEL_TO_INDEX[key] # 有對應的類別索引
        else:
            # 未知標籤：先歸到「其他」，並記錄下來提醒你補 config
            value = LABEL_TO_INDEX.get(UNKNOWN_LABEL_FALLBACK, 0)
            if unknown_labels is not None:
                unknown_labels.add(raw_label)

        pts = np.array(shape.get("points", []), dtype=np.int32)
        if pts.size == 0:
            continue # 沒有點的多邊形（例如純 mask 格式）先跳過
        stype = shape.get("shape_type", "polygon")

        # 依標註工具支援的形狀，把同一組點畫進遮罩
        if stype == "rectangle" and len(pts) >= 2:
            cv2.rectangle(mask, tuple(pts[0]), tuple(pts[1]), value, -1)
        elif stype == "circle" and len(pts) >= 2:
            r = int(np.linalg.norm(pts[1] - pts[0]))
            cv2.circle(mask, tuple(pts[0]), r, value, -1)
        elif stype == "line" and len(pts) >= 2:
            # 線狀標註（例如漁網）用 3 像素粗細，避免細到看不見
            cv2.line(mask, tuple(pts[0]), tuple(pts[1]), value, 3)
        elif len(pts) >= 3:
            cv2.fillPoly(mask, [pts], value) # 最常見的多邊形
        elif len(pts) == 2:
            cv2.line(mask, tuple(pts[0]), tuple(pts[1]), value, 3)

    # 後面的 shape 會覆蓋前面的 shape；標註時請注意重疊順序
    out_path.parent.mkdir(parents=True, exist_ok=True)
    cv2.imwrite(str(out_path), mask)
    return len(data.get("shapes", []))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--jsons", default="data/annotations", help="JSON 標註資料夾")
    ap.add_argument("--images", default="data/frames", help="對應影像資料夾（取尺寸用）")
    ap.add_argument("--out", default="data/masks", help="輸出遮罩資料夾")
    args = ap.parse_args()

    json_dir = Path(args.jsons)
    image_dir = Path(args.images) if args.images else None
    out_dir = Path(args.out)

    files = sorted(json_dir.rglob("*.json"))
    if not files:
        print(f"找不到 JSON：{json_dir}")
        return

    unknown_labels = set() # 收集所有沒對應到的標籤名稱
    ok, failed = 0, 0
    for jf in files:
        try:
            json_to_mask(jf, out_dir / (jf.stem + ".png"), image_dir, unknown_labels)
            ok += 1
        except Exception as e:
            failed += 1
            print(f"  [失敗] {jf.name}: {e}")

    print(f"完成：成功 {ok} 張、失敗 {failed} 張 → {out_dir}")
    print(f"類別索引：{', '.join(f'{i}={n}' for i, n in enumerate(CLASS_NAMES))}")

    if unknown_labels:
        print("\n警告：以下標籤沒有對應到類別，已歸到「其他」：")
        for name in sorted(unknown_labels):
            print(f"  - {name}")
        print("若這是新類別，請到 src/config.py 的 CLASS_DEFS 新增，再重新轉換。")


if __name__ == "__main__":
    main()
