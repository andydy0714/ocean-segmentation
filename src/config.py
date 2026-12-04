"""共用設定與路徑。"""
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

DATA_DIR = ROOT / "data"
VIDEOS_DIR = DATA_DIR / "videos"
FRAMES_DIR = DATA_DIR / "frames"
STILLS_DIR = DATA_DIR / "stills"
ANNOTATIONS_DIR = DATA_DIR / "annotations"
MASKS_DIR = DATA_DIR / "masks"
MODELS_DIR = ROOT / "models"

# 遮罩 PNG 的編碼值（與標註匯出格式一致）
MASK_OCEAN = 0
MASK_NON_OCEAN = 255
MASK_IGNORE = 128

IMAGENET_MEAN = (0.485, 0.456, 0.406)
IMAGENET_STD = (0.229, 0.224, 0.225)
