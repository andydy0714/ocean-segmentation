"""共用設定與路徑。

這個檔案是整個專案的「單一真相來源」：
- 所有資料夾路徑都定義在這裡，其他程式不要自己拼路徑
- 類別清單定義在這裡，訓練、標註轉換、推論都共用同一份
- 之後要新增類別，通常只需要改這個檔案，再重新標註/訓練

多類別遮罩的編碼規則（很重要）：
    0        = 海洋（背景）
    1 ~ N-1  = 各個非海洋類別，索引就寫進遮罩 PNG 的灰階值
    128      = 忽略（不參與訓練與評估）
"""
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

DATA_DIR = ROOT / "data"
VIDEOS_DIR = DATA_DIR / "videos"
FRAMES_DIR = DATA_DIR / "frames"
STILLS_DIR = DATA_DIR / "stills"
ANNOTATIONS_DIR = DATA_DIR / "annotations"
MASKS_DIR = DATA_DIR / "masks"
MODELS_DIR = ROOT / "models"

# ============================================================
# 類別定義（要擴充類別，主要改這裡）
# ------------------------------------------------------------
# 每一行代表一個類別：(名稱, 顏色(BGR))。
# 索引就是遮罩 PNG 裡的值，順序一旦開始標註就不要再改，否則舊遮罩會全部錯位。
# 標註時的名稱必須完全使用這裡的英文名稱（不分大小寫）。
# 顏色只用於推論結果的視覺化（填色與彩色遮罩），不影響訓練。
# ============================================================
CLASS_DEFS = [
    ("ocean", (0, 0, 0)),         # 0：海洋是背景，不需要標註，也不會被畫框
    ("sky", (230, 200, 150)),     # 1：天空
    ("fish", (0, 200, 255)),      # 2：魚（單獨的魚或魚群都歸這一類）
    ("boat", (0, 255, 0)),        # 3：船
    ("bird", (255, 150, 0)),      # 4：鳥
    ("net", (0, 255, 255)),       # 5：漁網
    ("other", (128, 128, 128)),   # 6：其他非海洋物件，也是未知標籤的預設去處
]

# 從 CLASS_DEFS 自動推導出常用的清單，避免同一份資料寫兩次
CLASS_NAMES = [item[0] for item in CLASS_DEFS]   # 類別名稱，順序就是索引
CLASS_COLORS = [item[1] for item in CLASS_DEFS]  # BGR 顏色
NUM_CLASSES = len(CLASS_NAMES)
OCEAN_INDEX = 0                                  # 索引 0 固定是海洋

# 標註名稱 → 類別索引。轉小寫查表，避免 Fish / fish 被當成不同類別。
LABEL_TO_INDEX = {name.lower(): i for i, name in enumerate(CLASS_NAMES)}

# 忽略標籤：遇到這個名稱，遮罩填 128，訓練時不計算損失
IGNORE_LABELS = ["ignore"]

# 遮罩 PNG 的編碼值
MASK_OCEAN = OCEAN_INDEX
MASK_IGNORE = 128

# 未知標籤的預設類別。轉換時會印出警告，提醒你補進 CLASS_DEFS
UNKNOWN_LABEL_FALLBACK = "other"

# ============================================================
# 影像正規化參數（ImageNet 預訓練模型使用的平均值與標準差）
# 訓練與推論必須用同一組數字，否則模型會看不懂輸入
# ============================================================
IMAGENET_MEAN = (0.485, 0.456, 0.406) #红绿蓝三通道的平均值
IMAGENET_STD = (0.229, 0.224, 0.225) #红绿蓝三通道的标准差
