"""共用設定：YOLO-OBB 旋轉框偵測的類別與資料路徑。

主線是 YOLO11-OBB（旋轉框），適合長條狀的漁網。
ocean 與 sky 視為背景。
"""
from pathlib import Path

# 專案根目錄與資料路徑
ROOT = Path(__file__).resolve().parent.parent

DATA_DIR = ROOT / "data"
VIDEOS_DIR = DATA_DIR / "videos"
FRAMES_DIR = DATA_DIR / "frames"
FRAMES_5SEC_DIR = DATA_DIR / "frames_5sec"
LABELS_5SEC_DIR = DATA_DIR / "labels_5sec_obb"
ANNOTATIONS_DIR = DATA_DIR / "annotations"
INFERENCE_5SEC_DIR = DATA_DIR / "Inference_5sec"
VAL_LIST = DATA_DIR / "val_5sec.txt"
YOLO_DATASET_DIR = DATA_DIR / "yolo_obb_dataset"

# 模型權重與推論輸出位置
MODELS_DIR = ROOT / "models"
OBB_WEIGHTS_DIR = MODELS_DIR / "obb"
OUTPUTS_DIR = ROOT / "outputs"

# ============================================================
# 類別定義（索引就是 YOLO txt 裡的 class id）
# ============================================================
CLASS_DEFS = [
    ("fish", (212, 255, 212), ["fish"]),   # #D4FFD4 淺綠
    ("boat", (212, 255, 255), ["boat"]),   # #FFFFD4 淺黃
    ("bird", (0, 200, 0), ["bird"]),       # 綠色
    ("net", (212, 212, 255), ["net"]),     # #FFD4D4 淺紅
    ("other", (0, 200, 0), ["other"]),     # 綠色
]

# 由上面定義展開成模型使用的類別名稱、顏色與數量
CLASS_NAMES = [item[0] for item in CLASS_DEFS]
CLASS_COLORS = [item[1] for item in CLASS_DEFS]
NUM_CLASSES = len(CLASS_NAMES)

# 標註名稱 → class id；不分大小寫
LABEL_TO_CLASS = {}
for _idx, (_name, _color, _aliases) in enumerate(CLASS_DEFS):
    for _alias in _aliases:
        LABEL_TO_CLASS[_alias.strip().lower()] = _idx

# 不產生框的背景類別與忽略類別
BACKGROUND_LABELS = {"ocean", "sky"}
IGNORE_LABELS = {"ignore"}

# 推論預設值（權重、輸入尺寸、基本信心門檻）
DEFAULT_WEIGHTS = OBB_WEIGHTS_DIR / "best.pt"
DEFAULT_IMGSZ = 1280
DEFAULT_CONF = 0.5
