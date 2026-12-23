# pipeline：影像處理、標註、訓練與推論

本資料夾包含從影片抽幀、標註轉換、資料集建立、模型訓練到推論的完整流程，以及本機的資料、模型與輸出。

> `pipeline/data/`、`pipeline/models/`、`pipeline/outputs*`、`pipeline/legacy/` 被 `.gitignore` 排除，只留在本機；GitHub 上只追蹤 `pipeline/src/` 程式碼與這份 README。

---

## 1. 資料夾結構

```text
pipeline/
├─ src/
│  ├─ config.py                  類別、路徑、預設參數
│  ├─ extract_frames.py          影片抽幀與去重
│  ├─ extract_pure_ocean.py      抽取純海區段影格與空 LabelMe JSON
│  ├─ labelme_to_obb.py          LabelMe JSON → YOLO-OBB txt（9 欄）
│  ├─ check_data.py              檢查標籤格式與類別統計
│  ├─ prepare_dataset.py         建立 YOLO 資料集與 data.yaml
│  ├─ train.py                   訓練 YOLO11n-OBB
│  ├─ predict.py                 OBB 推論、畫旋轉框、存 JSON、評估
│  ├─ obb_utils.py               旋轉框 IoU、NMS、真值載入與 Precision 評估工具
│  ├─ train_ocean_classifier.py  訓練 MobileNetV3-Small 純海分類器
│  └─ export_ocean_classifier.py 匯出分類器 NCNN（FP16）並複製到 Android
├─ data/
│  ├─ videos/                    原始影片
│  ├─ frames_5sec/               抽出的影格（jpg）
│  ├─ annotations/               LabelMe / X-AnyLabeling JSON
│  ├─ labels_5sec_obb/           YOLO-OBB 標籤（txt）
│  ├─ Inference_5sec/            要推論的影格
│  ├─ yolo_obb_dataset/          訓練用 images/labels + data.yaml
│  ├─ val_5sec.txt               train/val 切分清單
│  └─ archive/                   舊資料集與壓縮檔
├─ models/
│  ├─ obb/
│  │  ├─ best.pt                 正式 YOLO11n-OBB 權重
│  │  ├─ yolo11n-obb.pt          基礎權重
│  │  └─ runs/                   訓練輸出
│  ├─ classifier/
│  │  ├─ mobilenetv3_small_ocean.pt  純海分類器 checkpoint
│  │  ├─ metrics.json            訓練指標
│  │  └─ ocean_gate_224_ncnn_model/  NCNN FP16 模型
│  ├─ legacy_yolo_detect/        舊軸對齊偵測權重
│  └─ legacy_deeplab/            舊語意分割權重
├─ outputs_1/                    推論結果（本機）
├─ outputs_all/                  推論結果（本機）
└─ legacy/                       舊程式（deeplab / yolo_detect）
```

---

## 2. 環境需求

主要套件見根目錄 `requirements.txt`：
- `ultralytics>=8.4`
- `pyyaml>=6.0`
- `opencv-python>=4.10`
- `numpy>=1.26`
- `pillow>=10.0`
- PyTorch / torchvision（依 CUDA 版本安裝，訓練 YOLO-OBB 與分類器需要）

```powershell
.venv\Scripts\Activate.ps1
pip install -r requirements.txt
```

> 訓練建議在具 CUDA GPU 的環境進行；推論與前處理可在 CPU 執行。

---

## 3. 路徑與設定（`src/config.py`）

`config.py` 以 `ROOT = Path(__file__).resolve().parent.parent` 取得 `pipeline/` 根目錄，其他程式預設路徑都指向這裡：
- `DATA_DIR = ROOT / "data"`
- `MODELS_DIR = ROOT / "models"`
- `OUTPUTS_DIR = ROOT / "outputs"`
- 其他：`VIDEOS_DIR`、`FRAMES_5SEC_DIR`、`LABELS_5SEC_DIR`、`ANNOTATIONS_DIR`、`INFERENCE_5SEC_DIR`、`VAL_LIST`、`YOLO_DATASET_DIR`、`OBB_WEIGHTS_DIR`

類別固定為：

| 索引 | 名稱 |
|---|---|
| 0 | fish |
| 1 | boat |
| 2 | bird |
| 3 | net |
| 4 | other |

`ocean`、`sky` 是背景；`ignore` 不產生標籤。

> 多數腳本可在專案根目錄執行（例如 `python pipeline\src\extract_frames.py`），預設路徑已是 `pipeline/...` 絕對路徑。

---

## 4. 資料流程

```text
pipeline/data/videos/
   │ extract_frames.py（可選擇 --fps 0.2、--dedup 8）
   ▼
pipeline/data/frames_5sec/        原始影格
   ├─ X-AnyLabeling / LabelMe 手動標註 → annotations/*.json
   │
   ├─ extract_pure_ocean.py --all → 純海影格 + 空 JSON（shapes=[]）
   ▼
labelme_to_obb.py
   │ 讀 annotations + frames_5sec 的圖片尺寸
   ▼
pipeline/data/labels_5sec_obb/*.txt
   │
check_data.py（格式與類別統計）
   ▼
prepare_dataset.py（依 val_5sec.txt 切 train/val，硬連結影格，複製標籤，產生 data.yaml）
   ▼
pipeline/data/yolo_obb_dataset/
   │
train.py
   ▼
pipeline/models/obb/runs/train/... → best.pt 複製到 pipeline/models/obb/best.pt
   │
predict.py → outputs_1/、outputs_all/（*_overlay.jpg + *.json）
```

---

## 5. 各程式說明

### `src/extract_frames.py`
從影片或資料夾抽幀，使用平均雜湊（average hash）比對相鄰影格去重。

```powershell
python pipeline\src\extract_frames.py --input pipeline\data\videos --out pipeline\data\frames_5sec --fps 0.2 --dedup 8
```

參數：
- `--input`：影片檔或資料夾（預設 `pipeline/data/videos`）
- `--out`：輸出資料夾（預設 `pipeline/data/frames`）
- `--fps`：每秒抽幾張（0.2 約每 5 秒一張）
- `--dedup`：去重門檻，越大越嚴格、保留影格越少
- `--quality`：JPEG 品質（預設 95）

### `src/extract_pure_ocean.py`
已知純海區段可抽出影格並建立空 LabelMe JSON（`shapes=[]`），供純海分類器訓練與 `labelme_to_obb.py` 產生空標籤。

```powershell
# 預設的多個純海區段全部抽出
python pipeline\src\extract_pure_ocean.py --all

# 指定單一影片區段
python pipeline\src\extract_pure_ocean.py --video pipeline\data\videos\某影片.mp4 --start 45.0 --end 51.5 --interval 0.25
```

抽完後要再跑一次 `labelme_to_obb.py`，讓純海影格產生空的標籤 txt。

### `src/labelme_to_obb.py`
把 LabelMe / X-AnyLabeling JSON 的多邊形轉成 YOLO-OBB 旋轉框。

```powershell
python pipeline\src\labelme_to_obb.py
```

- 預設讀 `pipeline/data/annotations`，圖片尺寸讀 `pipeline/data/frames_5sec`，輸出 `pipeline/data/labels_5sec_obb`。
- 多邊形 → `cv2.minAreaRect` 最小外接旋轉矩形（4 個角點）。
- `ocean`、`sky`、`ignore` 會跳過；未知標籤會警告。
- 純海空 JSON → 輸出空標籤檔，代表沒有物件。

OBB 格式每行 9 個數字：
```text
class x1 y1 x2 y2 x3 y3 x4 y4
```
class 為 0～4，座標為除以圖片寬高後的 0～1。

### `src/check_data.py`
檢查標籤格式、缺少檔案、座標範圍、四點面積與各類別框數。

```powershell
python pipeline\src\check_data.py
```

- `--images`、`--labels`、`--val-list` 可覆寫預設路徑。
- 正常應顯示：缺少標籤 = 0、無效標籤行 = 0、每個類別旋轉框不是 0。

### `src/prepare_dataset.py`
建立 Ultralytics YOLO-OBB 資料集。

```powershell
python pipeline\src\prepare_dataset.py
```

- 依 `pipeline/data/val_5sec.txt` 切 train / val。
- 以硬連結建立 `pipeline/data/yolo_obb_dataset/images/{train,val}`（Windows 需同磁碟）。
- 複製標籤到 `labels/{train,val}`。
- 產生 `data.yaml`（路徑指向 `pipeline/data/yolo_obb_dataset`）。

### `src/train.py`
訓練 YOLO11n-OBB。

```powershell
python pipeline\src\train.py
python pipeline\src\train.py --epochs 50 --imgsz 1280 --batch 4
python pipeline\src\train.py --epochs 100 --imgsz 1280 --batch 4
```

常用參數：
- `--data`：資料集 `data.yaml`
- `--model`：預設 `auto`（使用 `pipeline/models/obb/yolo11n-obb.pt`）
- `--epochs`、`--imgsz`、`--batch`、`--device`、`--workers`、`--patience`
- `--project`、`--name`：預設輸出 `pipeline/models/obb/runs/train`
- `--resume`：續訓
- `--no-copy`：測試時不覆蓋正式 `best.pt`

訓練結束後最佳權重會複製到 `pipeline/models/obb/best.pt`。

### `src/predict.py`
OBB 推論、畫旋轉框、輸出 overlay 與 JSON，並可做框 Precision 評估。

```powershell
# 單張
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --image pipeline\data\frames_5sec\clip01_001.jpg --out pipeline\outputs

# 整個資料夾
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --dir pipeline\data\Inference_5sec --out pipeline\outputs

# 放寬 net 門檻提高召回
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --dir pipeline\data\Inference_5sec --out pipeline\outputs --conf 0.5 --class-thr net=0.35

# 只看特定類別
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --dir pipeline\data\Inference_5sec --out pipeline\outputs --classes fish,boat,net

# 只存 JSON 不畫圖
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --dir pipeline\data\Inference_5sec --out pipeline\outputs --json-only
```

主要參數：
- `--checkpoint`、`--image`、`--dir`、`--out`
- `--imgsz`、`--conf`、`--classes`、`--class-thr`（例如 `net=0.35`）
- `--iou`：NMS IoU（預設 0.5，使用旋轉四邊形實際重疊 IoU）
- `--min-area`、`--max-det`、`--device`
- `--save-png`：額外存無損 PNG overlay；預設存 JPG（品質 95）
- `--json-only`：只存 JSON
- `--prefilter` / `--no-prefilter`：快速篩選預設開啟
- `--prefilter-imgsz`、`--prefilter-conf`、`--prefilter-reduce`（reduce 只支援 1/2、1/4、1/8）
- `--annotations`：真值 JSON 資料夾，預設 `pipeline/data/annotations`，給 `""` 可關閉評估

快速篩選：
- 先 1/8 解碼 + 480 判斷 + conf 0.01；純海直接跳過完整推論。
- 沒有物件 → 不寫任何檔案（不生成 overlay/JSON）。
- 有物件 → 才讀原圖跑 1280 完整推論。
- 輸出：
  - `*_overlay.jpg`：旋轉框、類別色標籤、分數
  - `*.json`：`objects` 陣列（`class_id`、`name`、`score`、`polygon`、外接框、`infer_seconds`）
- 評估：
  - 預設讀 `pipeline/data/annotations` 同檔名 LabelMe JSON 當真值。
  - 真值框 = 多邊形 minAreaRect；命中 = 預測框中心落在任何真值旋轉框內（不看類別）。
  - `infer_seconds` 為讀圖→推論→畫框→輸出的總時間（不含模型載入與熱機）。

### `src/train_ocean_classifier.py`
訓練 MobileNetV3-Small 純海分類器（ocean vs object），供 Android 第一道篩選。

```powershell
python pipeline\src\train_ocean_classifier.py --deploy --epochs 30 --lr 0.0002
```

- 資料：`pipeline/data/frames_5sec` + `pipeline/data/labels_5sec_obb`。
- 空標籤 = 純海 ocean；有框 = object。
- 前處理：等比縮到 224 內、灰色 114 padding 成 224×224、ImageNet mean/std 正規化（需與 Android `preprocess_classifier` 一致）。
- 增強：顏色/亮度/對比/gamma/翻轉/模擬水面陽光反射。
- `--deploy`：把所有已知純海時間窗納入訓練（每個時間窗抽 25% 當 val）；不加則保留未見過時間窗做 test。
- 輸出：`pipeline/models/classifier/mobilenetv3_small_ocean.pt`、`metrics.json`。

### `src/export_ocean_classifier.py`
把分類器 checkpoint 匯出成 NCNN FP16 並可複製到 Android assets。

```powershell
python pipeline\src\export_ocean_classifier.py --copy-to-android
```

- 輸出：`pipeline/models/classifier/ocean_gate_224_ncnn_model/model.ncnn.param`、`model.ncnn.bin`、`metadata.yaml`。
- 加上 `--copy-to-android` 會複製到：
  `../android/app/src/main/assets/ocean_gate_224/`（相對於 `pipeline/` 的上一層 `android/`）。
- metadata 包含 `img_size=224`、`threshold=0.5`、ImageNet mean/std、`pad_value=114` 等。

---

## 6. 目前模型結果與建議

| 項目 | 數值 |
|---|---|
| 模型 | YOLO11n-OBB |
| 參數 | 2.65M |
| 權重 | `pipeline/models/obb/best.pt` 約 5.4MB |
| 訓練 | 253 train / 45 val、imgsz 1280、100 epochs |
| mAP50 | 約 0.65 |
| AP50 | fish 0.529 / boat 0.880 / net 0.540 |

- `net` 仍低於舊軸對齊模型；建議增加 net 樣本、調整 `--class-thr net=0.35`，或改用 YOLO11s-OBB。
- 推論速度：4K 圖約 100～160ms/張（含讀圖與輸出，依 GPU/CPU 而異）。
- 快速篩選空圖約 28～32ms/張。

---

## 7. 常見問題

- **找不到資料**：確認 `pipeline/data/` 內有對應資料夾；`config.py` 的 `ROOT` 是 `pipeline/`。
- **`prepare_dataset.py` 硬連結失敗**：Windows 硬連結只能同磁碟；請確認 `pipeline/data` 與輸出在同一磁碟。
- **`predict.py` 沒產生檔案**：快速篩選下 0 物件不會寫檔；可加 `--no-prefilter` 或檢查 `--out`。
- **分類器匯出後 Android 沒更新**：確認有加 `--copy-to-android`，並重新 build APK。
- **重跑推論舊檔仍在**：`--out` 不會自動清空，請先刪除或改用新資料夾。
- **模型/資料不進 Git**：`pipeline/models`、`pipeline/data` 被 `.gitignore` 忽略；換電腦請自行複製或重新訓練。

相關文件：
- 根目錄 [`README.md`](../README.md)
- [`android/README.md`](../android/README.md)
- [`ground_station/README.md`](../ground_station/README.md)
- [`UserManual.md`](../UserManual.md)
