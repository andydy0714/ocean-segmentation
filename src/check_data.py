"""訓練前檢查資料：配對數量、遮罩是否全黑、非海洋比例。

用法：
    python src/check_data.py
    python src/check_data.py --images data/frames --masks data/masks
"""
import argparse
import sys
from pathlib import Path

import cv2
import numpy as np

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

from config import MASKS_DIR, STILLS_DIR
from dataset import find_pairs


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--images", default=str(STILLS_DIR))
    ap.add_argument("--masks", default=str(MASKS_DIR))
    ap.add_argument("--sample", type=int, default=20, help="抽樣檢查幾張遮罩")
    args = ap.parse_args()

    pairs, missing = find_pairs(args.images, args.masks)
    print(f"影像資料夾：{args.images}")
    print(f"遮罩資料夾：{args.masks}")
    print(f"成對數量：{len(pairs)}")
    print(f"缺少遮罩：{missing}")
    if not pairs:
        print("\n沒有可用的資料。請先完成抽幀、標註、轉遮罩。")
        return

    step = max(1, len(pairs) // args.sample)
    checked = 0
    empty, ratio_sum = 0, 0.0
    for img_path, mask_path in pairs[::step][:args.sample]:
        mask = cv2.imread(str(mask_path), cv2.IMREAD_GRAYSCALE)
        if mask is None:
            print(f"  [讀取失敗] {mask_path}")
            continue
        checked += 1
        values = np.unique(mask)
        non_ocean = float((mask == 255).mean())
        ratio_sum += non_ocean
        if non_ocean == 0:
            empty += 1
        if checked <= 5:
            print(f"  {mask_path.name}: 值={values.tolist()} 非海洋={non_ocean:.1%}")

    print(f"\n抽樣 {checked} 張：")
    print(f"  非海洋平均比例：{ratio_sum / max(checked, 1):.1%}")
    print(f"  完全沒有物件的遮罩：{empty} 張")
    if empty:
        print("  警告：有全黑遮罩，可能是該張沒標到物件，或轉換失敗。")
    if empty > checked * 0.3:
        print("  警告：全黑遮罩超過 30%，請檢查標註與轉換流程。")

    print("\n檢查完成。可以開始訓練：")
    print(f"  python src/train.py --images {args.images} --masks {args.masks}")


if __name__ == "__main__":
    main()
