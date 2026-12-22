"""把訓練好的 MobileNetV3-Small 純海分類器匯出成 NCNN（FP16）模型。

輸出：
  models/classifier/ocean_gate_224_ncnn_model/model.ncnn.param
  models/classifier/ocean_gate_224_ncnn_model/model.ncnn.bin

加上 --copy-to-android 會同時複製到
  android/app/src/main/assets/ocean_gate_224/
"""
import argparse
import shutil
import sys
from pathlib import Path

import torch
from torchvision.models import mobilenet_v3_small

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parent.parent
CKPT = ROOT / "models" / "classifier" / "mobilenetv3_small_ocean.pt"
OUT_DIR = ROOT / "models" / "classifier" / "ocean_gate_224_ncnn_model"
# pipeline/ 與 android/ 並列，因此 Android assets 位於 pipeline 的上一層
ANDROID_DIR = ROOT.parent / "android" / "app" / "src" / "main" / "assets" / "ocean_gate_224"


# 主程式：載入分類器 checkpoint、匯出 NCNN，並可選擇複製到 Android assets
def main():
    """主程式：載入分類器 checkpoint、匯出 NCNN，並可選擇複製到 Android assets。"""
    # 解析 checkpoint、輸出位置與是否複製到 Android
    ap = argparse.ArgumentParser()
    ap.add_argument("--checkpoint", default=str(CKPT))
    ap.add_argument("--out", default=str(OUT_DIR))
    ap.add_argument("--copy-to-android", action="store_true")
    args = ap.parse_args()

    # 載入訓練好的 checkpoint 並重建推論模型
    ckpt = torch.load(args.checkpoint, map_location="cpu", weights_only=False)
    img_size = int(ckpt.get("img_size", 224))

    model = mobilenet_v3_small(weights=None)
    in_features = model.classifier[-1].in_features
    model.classifier[-1] = torch.nn.Linear(in_features, 1)
    model.load_state_dict(ckpt["state_dict"])
    model.eval()

    # 用 PNNX/NCNN 匯出成 FP16 模型（輸入 [1,3,224,224]，輸出單一 logit）
    from ultralytics.utils.export.ncnn import torch2ncnn

    out_dir = Path(args.out)
    example = torch.randn(1, 3, img_size, img_size)
    torch2ncnn(
        model,
        example,
        out_dir,
        quantize=16,
        metadata={
            "task": "classify",
            "img_size": img_size,
            "threshold": float(ckpt.get("threshold", 0.5)),
            "mean": [0.485, 0.456, 0.406],
            "std": [0.229, 0.224, 0.225],
            "pad_value": 114,
        },
        device=torch.device("cpu"),
    )
    print("匯出完成：", out_dir)
    for name in ("model.ncnn.param", "model.ncnn.bin"):
        f = out_dir / name
        print(" ", name, f.stat().st_size if f.exists() else "MISSING")

    # 複製模型與 metadata 到 Android assets，供 APK 打包
    if args.copy_to_android:
        ANDROID_DIR.mkdir(parents=True, exist_ok=True)
        for name in ("model.ncnn.param", "model.ncnn.bin", "metadata.yaml"):
            src = out_dir / name
            if src.exists():
                shutil.copy2(src, ANDROID_DIR / name)
        print("已複製到 Android assets：", ANDROID_DIR)


if __name__ == "__main__":
    main()
