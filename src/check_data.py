"""訓練前檢查資料：配對數量、遮罩類別分布、是否有全黑或舊格式遮罩。

用法：
    python src/check_data.py
    python src/check_data.py --images data/frames --masks data/masks

這支程式不會改任何檔案，只是把手上的資料「體檢」一遍，
避免你花幾小時訓練後才發現遮罩根本是空的或格式錯了。
"""
import argparse
import sys
from pathlib import Path

import cv2
import numpy as np

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

from config import (
    CLASS_NAMES,
    MASK_IGNORE,
    NUM_CLASSES,
    OCEAN_INDEX,
)
from dataset import find_pairs


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--images", default="data/stills", help="影像資料夾")
    ap.add_argument("--masks", default="data/masks", help="遮罩資料夾")
    ap.add_argument("--sample", type=int, default=50, help="最多抽樣幾張遮罩來檢查")
    args = ap.parse_args()

    pairs, missing = find_pairs(args.images, args.masks)
    print(f"影像資料夾：{args.images}")
    print(f"遮罩資料夾：{args.masks}")
    print(f"成對數量：{len(pairs)}")
    print(f"缺少遮罩：{missing}")
    if not pairs:
        print("\n沒有可用的資料。請先完成抽幀、標註、轉遮罩。")
        return

    # 抽樣：資料很多時不需要每張都讀，均勻抽樣即可看出問題
    step = max(1, len(pairs) // args.sample)
    sampled = pairs[::step][:args.sample]

    # 累計每個類別的像素數、忽略像素數、格式錯誤像素數
    class_counts = np.zeros(NUM_CLASSES, np.int64)
    ignore_count = 0
    invalid_count = 0
    total_pixels = 0

    # 每個類別至少出現在幾張遮罩裡（用來看「有沒有標到」）
    images_with_class = np.zeros(NUM_CLASSES, np.int64)
    invalid_files = []

    for img_path, mask_path in sampled:
        mask = cv2.imread(str(mask_path), cv2.IMREAD_GRAYSCALE)
        if mask is None:
            invalid_files.append(f"{mask_path.name}（讀取失敗）")
            continue

        # bincount 統計 0..128 每個值出現幾次；大於 128 的會被視為舊格式錯誤
        counts = np.bincount(mask.ravel(), minlength=MASK_IGNORE + 1)
        class_counts += counts[:NUM_CLASSES]
        ignore_count += int(counts[MASK_IGNORE])
        if len(counts) > MASK_IGNORE + 1:
            invalid_count += int(counts[MASK_IGNORE + 1:].sum())
            invalid_files.append(
                f"{mask_path.name}（最大值 {int(mask.max())}，應在 0..{NUM_CLASSES - 1} 或 128）"
            )

        total_pixels += mask.size
        images_with_class += (counts[:NUM_CLASSES] > 0).astype(np.int64)

    checked = len(sampled)
    print(f"\n抽樣 {checked} 張遮罩：")
    print(f"{'索引':>4}  {'類別':<14}{'像素比例':>10}  {'出現張數':>10}")
    print("-" * 48)
    for i, name in enumerate(CLASS_NAMES):
        ratio = class_counts[i] / max(total_pixels, 1)
        print(f"{i:>4}  {name:<14}{ratio:>9.2%}  "
              f"{images_with_class[i]:>5}/{checked}")

    ignore_ratio = ignore_count / max(total_pixels, 1)
    print("-" * 48)
    print(f"      忽略(128)      {ignore_ratio:>9.2%}")

    # ---------- 以下是把常見錯誤直接指出來 ----------
    print("\n檢查結果：")

    if invalid_count > 0:
        print(f"  [錯誤] 有 {invalid_count} 個像素的值超出類別範圍，可能是舊版二元遮罩（255）。")
        for f in invalid_files[:5]:
            print(f"         - {f}")
        print("         請用新版 labelme_to_mask.py 重新產生遮罩。")

    empty = [CLASS_NAMES[i] for i in range(NUM_CLASSES)
             if class_counts[i] == 0]
    if empty:
        print(f"  [警告] 這些類別在抽樣中完全沒出現：{', '.join(empty)}")
        print("         若它們應該存在，請確認標籤名稱有沒有對應到 config.py。")

    non_ocean_counts = class_counts[OCEAN_INDEX + 1:]
    if non_ocean_counts.sum() == 0:
        print("  [錯誤] 所有非海洋類別都是 0：遮罩可能全黑，或轉換沒有成功。")
    elif ignore_ratio > 0.5:
        print(f"  [警告] 忽略像素佔 {ignore_ratio:.0%}，超過一半。請確認是不是誤標了 ignore。")

    if not invalid_files and non_ocean_counts.sum() > 0:
        print("  [通過] 沒有發現明顯的格式錯誤。")

    print("\n可以開始訓練：")
    print(f"  python src/train.py --images {args.images} --masks {args.masks}")


if __name__ == "__main__":
    main()
