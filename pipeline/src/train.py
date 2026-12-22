r"""訓練 YOLO-OBB 旋轉框模型（主線）。

用法：
    python src\train.py
    python src\train.py --epochs 50 --imgsz 1280 --batch 4

預設讀 data\yolo_dataset\data.yaml，輸出到 models\yolo\runs\train，
訓練完會把最佳權重複製到 models\yolo\best.pt。
"""
import argparse
import shutil
import sys
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

from config import (
    CLASS_NAMES,
    OBB_WEIGHTS_DIR,
    YOLO_DATASET_DIR,
)


# 主程式：解析訓練參數、訓練 YOLO-OBB 並複製最佳權重
def main():
    """主程式：解析訓練參數、呼叫 Ultralytics 訓練並複製最佳權重。"""
    # 解析訓練參數
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", default=str(YOLO_DATASET_DIR / "data.yaml"))
    ap.add_argument("--model", default="auto",
                    help="auto = 優先用 models\\obb\\yolo11n-obb.pt，沒有就用 yolo11n-obb.pt")
    ap.add_argument("--epochs", type=int, default=100)
    ap.add_argument("--imgsz", type=int, default=1280)
    ap.add_argument("--batch", type=int, default=4)
    ap.add_argument("--device", default="0")
    ap.add_argument("--workers", type=int, default=2)
    ap.add_argument("--patience", type=int, default=30)
    ap.add_argument("--project", default=str(OBB_WEIGHTS_DIR / "runs"))
    ap.add_argument("--name", default="train")
    ap.add_argument("--resume", action="store_true")
    ap.add_argument("--no-copy", action="store_true",
                    help="測試用：不要把 best/last 複製到 models\\yolo\\best.pt")
    args = ap.parse_args()

    data_path = Path(args.data)
    if not data_path.exists():
        print(f"找不到資料集設定：{data_path}")
        print("請先跑：python src\\prepare_dataset.py")
        return

    from ultralytics import YOLO

    # 選擇基礎權重：優先用本機的 yolo11n-obb.pt
    if args.model == "auto":
        local = OBB_WEIGHTS_DIR / "yolo11n-obb.pt"
        model_path = str(local) if local.exists() else "yolo11n-obb.pt"
    else:
        model_path = args.model

    print(f"資料集：{data_path}")
    print(f"類別：{', '.join(f'{i}={n}' for i, n in enumerate(CLASS_NAMES))}")
    print(f"基礎權重：{model_path}")

    # 開始訓練 YOLO-OBB
    model = YOLO(model_path)
    model.train(
        data=str(data_path),
        epochs=args.epochs,
        imgsz=args.imgsz,
        batch=args.batch,
        device=args.device,
        workers=args.workers,
        patience=args.patience,
        project=args.project,
        name=args.name,
        exist_ok=True,
        resume=args.resume,
    )

    # 把最佳與最後權重複製到 models\obb
    save_dir = Path(model.trainer.save_dir)
    best = save_dir / "weights" / "best.pt"
    last = save_dir / "weights" / "last.pt"
    OBB_WEIGHTS_DIR.mkdir(parents=True, exist_ok=True)

    if best.exists() and not args.no_copy:
        shutil.copy2(best, OBB_WEIGHTS_DIR / "best.pt")
        print(f"\n最佳權重：{OBB_WEIGHTS_DIR / 'best.pt'}")
    if last.exists() and not args.no_copy:
        shutil.copy2(last, OBB_WEIGHTS_DIR / "last.pt")
    print(f"訓練輸出：{save_dir}")


if __name__ == "__main__":
    main()
