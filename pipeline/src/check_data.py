r"""檢查 YOLO-OBB 資料集：影像/標籤配對、9 欄格式、類別統計。

用法：
    python src\check_data.py
    python src\check_data.py --images data\frames_5sec --labels data\labels_5sec_obb
"""
import argparse
import sys
from pathlib import Path

import numpy as np

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

from config import (
    CLASS_NAMES,
    FRAMES_5SEC_DIR,
    LABELS_5SEC_DIR,
    NUM_CLASSES,
    VAL_LIST,
)

IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".bmp", ".tif", ".tiff"}


# 主程式：解析參數、檢查所有影像的 OBB 標籤格式並輸出統計
def main():
    """主程式：讀取標籤資料夾並檢查格式與類別統計。"""
    # 解析影像、標籤與驗證清單路徑
    ap = argparse.ArgumentParser()
    ap.add_argument("--images", default=str(FRAMES_5SEC_DIR))
    ap.add_argument("--labels", default=str(LABELS_5SEC_DIR))
    ap.add_argument("--val-list", default=str(VAL_LIST))
    args = ap.parse_args()

    image_dir = Path(args.images)
    label_dir = Path(args.labels)

    images = sorted(p for p in image_dir.glob("*") if p.suffix.lower() in IMAGE_EXTS)
    if not images:
        print(f"找不到影像：{image_dir}")
        return

    # 逐一檢查標籤檔並累計統計
    counts = [0] * NUM_CLASSES
    missing_labels = 0
    empty_labels = 0
    invalid = []
    total_boxes = 0

    for img_path in images:
        label_path = label_dir / f"{img_path.stem}.txt"
        if not label_path.exists():
            missing_labels += 1
            continue

        lines = [line.strip() for line in
                 label_path.read_text(encoding="utf-8").splitlines() if line.strip()]
        if not lines:
            empty_labels += 1
            continue

        # 檢查每行格式：9 欄、數字、類別與座標範圍、面積不為 0
        for line_no, line in enumerate(lines, 1):
            parts = line.split()
            if len(parts) != 9:
                invalid.append(f"{label_path.name}:{line_no} 欄位數不是 9")
                continue

            try:
                cls = int(parts[0])
                coords = np.array([float(v) for v in parts[1:]], dtype=np.float32)
            except ValueError:
                invalid.append(f"{label_path.name}:{line_no} 不是數字")
                continue

            if not 0 <= cls < NUM_CLASSES:
                invalid.append(f"{label_path.name}:{line_no} 類別超出範圍")
                continue
            if not np.all((coords >= 0.0) & (coords <= 1.0)):
                invalid.append(f"{label_path.name}:{line_no} 座標超出 0～1")
                continue

            # 四點要有面積，不能退化成線
            pts = coords.reshape(4, 2)
            area = 0.0
            for i in range(4):
                x1, y1 = pts[i]
                x2, y2 = pts[(i + 1) % 4]
                area += x1 * y2 - x2 * y1
            if abs(area) / 2 < 1e-6:
                invalid.append(f"{label_path.name}:{line_no} 四點面積為 0")
                continue

            counts[cls] += 1
            total_boxes += 1

    # 輸出檢查結果摘要
    print(f"影像：{len(images)} 張")
    print(f"缺少標籤檔：{missing_labels}")
    print(f"空標籤（負樣本）：{empty_labels}")
    print(f"有效旋轉框：{total_boxes}")
    print(f"無效標籤行：{len(invalid)}")

    print("\n類別統計：")
    for i, name in enumerate(CLASS_NAMES):
        print(f"  {i} {name:6s} {counts[i]} 個旋轉框")

    if invalid:
        print("\n前 10 個無效標籤：")
        for item in invalid[:10]:
            print(f"  {item}")

    # 檢查驗證清單中的影像是否存在
    val_list = Path(args.val_list)
    if val_list.exists():
        names = {line.strip() for line in
                 val_list.read_text(encoding="utf-8").splitlines() if line.strip()}
        existing = {p.name for p in images}
        missing = sorted(names - existing)
        print(f"\n驗證清單：{len(names)} 張，缺少 {len(missing)} 張")
        for name in missing[:5]:
            print(f"  [缺] {name}")

    # 依檢查結果給出可否訓練的提示
    if missing_labels or invalid:
        print("\n[警告] 有缺標籤或格式錯誤，請先修正再訓練。")
    else:
        print("\n[通過] OBB 標籤格式正常。")

    print("\n建立 OBB 資料集：")
    print(f"  python src\\prepare_dataset.py --images {args.images} --labels {args.labels}")


if __name__ == "__main__":
    main()
