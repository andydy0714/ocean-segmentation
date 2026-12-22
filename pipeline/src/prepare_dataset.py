r"""建立 YOLO 標準資料集（images/labels/train,val + data.yaml）。

用法：
    python src\prepare_dataset.py

前提：data\labels_5sec 已經有 YOLO txt（由 labelme_to_yolo.py 產生）。
輸出：
    data\yolo_dataset\images\{train,val}
    data\yolo_dataset\labels\{train,val}
    data\yolo_dataset\data.yaml
"""
import argparse
import os
import shutil
import sys
from pathlib import Path

import yaml

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

from config import (
    CLASS_NAMES,
    FRAMES_5SEC_DIR,
    LABELS_5SEC_DIR,
    NUM_CLASSES,
    VAL_LIST,
    YOLO_DATASET_DIR,
)


# 主程式：建立 train/val 影像與標籤資料夾，並產生 data.yaml
def main():
    """主程式：依 train/val 切分建立 YOLO 資料集目錄與 data.yaml。"""
    # 解析影像、標籤、驗證清單與輸出資料夾
    ap = argparse.ArgumentParser()
    ap.add_argument("--images", default=str(FRAMES_5SEC_DIR))
    ap.add_argument("--labels", default=str(LABELS_5SEC_DIR))
    ap.add_argument("--val-list", default=str(VAL_LIST))
    ap.add_argument("--out", default=str(YOLO_DATASET_DIR))
    args = ap.parse_args()

    image_dir = Path(args.images)
    label_dir = Path(args.labels)
    out = Path(args.out)

    image_paths = sorted(image_dir.glob("*.jpg")) + sorted(image_dir.glob("*.png"))
    if not image_paths:
        print(f"找不到影像：{image_dir}")
        return

    if not label_dir.exists() or not list(label_dir.glob("*.txt")):
        print(f"找不到 YOLO 標籤：{label_dir}")
        print("請先執行：python src\\labelme_to_yolo.py")
        return

    # 讀取驗證集檔名清單
    val_names = set()
    if Path(args.val_list).exists():
        val_names = {
            line.strip()
            for line in Path(args.val_list).read_text(encoding="utf-8").splitlines()
            if line.strip()
        }

    # 清掉舊的 images/labels，避免殘留上一版檔案
    for sub in ("images", "labels"):
        if (out / sub).exists():
            shutil.rmtree(out / sub)
    for split in ("train", "val"):
        (out / "images" / split).mkdir(parents=True, exist_ok=True)
        (out / "labels" / split).mkdir(parents=True, exist_ok=True)

    # 複製標籤與影像，統計各分割的框數
    counts = {name: 0 for name in CLASS_NAMES}
    stats = {"train": 0, "val": 0}
    missing_labels = 0

    for img_path in image_paths:
        split = "val" if img_path.name in val_names else "train"
        stats[split] += 1

        label_src = label_dir / f"{img_path.stem}.txt"
        if label_src.exists():
            text = label_src.read_text(encoding="utf-8")
        else:
            text = ""
            missing_labels += 1

        for line in text.splitlines():
            parts = line.split()
            if len(parts) == 9:
                cls = int(parts[0])
                if 0 <= cls < NUM_CLASSES:
                    counts[CLASS_NAMES[cls]] += 1

        (out / "labels" / split / f"{img_path.stem}.txt").write_text(
            text, encoding="utf-8"
        )

        # 影像用硬連結，不重複佔空間
        dst = out / "images" / split / img_path.name
        if not dst.exists():
            try:
                os.link(img_path, dst)
            except OSError:
                shutil.copy2(img_path, dst)

    # 寫出 Ultralytics 需要的 data.yaml
    data = {
        "path": str(out).replace("\\", "/"),
        "train": "images/train",
        "val": "images/val",
        "names": {i: name for i, name in enumerate(CLASS_NAMES)},
    }
    with open(out / "data.yaml", "w", encoding="utf-8") as f:
        yaml.safe_dump(data, f, allow_unicode=True, sort_keys=False)

    # 輸出建立結果
    print(f"\n完成：train {stats['train']} 張、val {stats['val']} 張")
    if missing_labels:
        print(f"警告：{missing_labels} 張沒有標籤檔，已寫成空標籤（負樣本）。")
    for name, count in counts.items():
        print(f"  {name:6s} {count} 個框")
    print(f"data.yaml：{out / 'data.yaml'}")


if __name__ == "__main__":
    main()
