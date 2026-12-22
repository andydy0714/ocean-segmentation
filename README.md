# ocean-segmentation

海洋場景的物件偵測專案：用 **YOLO11n-OBB（旋轉框）** 找出魚、船、鳥、漁網等物件，輸出貼合物件的旋轉框與類別分數。

旋轉框特別適合長條狀的漁網，不會像軸對齊矩形那樣框住大量空白。

## 類別

| 索引 | 名稱 | 說明 |
|---|---|---|
| 0 | `fish` | 魚 |
| 1 | `boat` | 船 |
| 2 | `bird` | 鳥 |
| 3 | `net` | 漁網 |
| 4 | `other` | 其他非海洋物件 |

`ocean` 與 `sky` 是背景，不產生框。

## 目前模型

| 項目 | 數值 |
|---|---|
| 模型 | YOLO11n-OBB |
| 權重 | `pipeline\models\obb\best.pt`，約 5.4MB |
| 參數 | 2.65M |
| 訓練 | 253 train / 45 val、imgsz 1280、100 epochs |
| 驗證 mAP50 | 0.65 |
| fish / boat / net AP50 | 0.529 / **0.880** / **0.540** |

> 旋轉框讓 net 的框更貼合；100 epochs 後 net AP50 為 0.540，仍低於舊的軸對齊偵測模型（0.706）。
> 實務上可先加 `--class-thr net=0.35` 提高召回；要再更準需要更多 net 資料或 YOLO11s-OBB。

## 資料夾

```
ocean-segmentation/
├─ pipeline/               圖片處理、標註、訓練與推論流程（程式＋資料＋模型＋輸出）
│  ├─ src/
│  │  ├─ config.py            類別、路徑、預設參數
│  │  ├─ extract_frames.py    影片抽幀
│  │  ├─ labelme_to_obb.py    LabelMe JSON → YOLO-OBB txt（9 欄）
│  │  ├─ prepare_dataset.py   建立 OBB 資料集與 data.yaml
│  │  ├─ check_data.py        OBB 標籤格式與類別統計
│  │  ├─ train.py             訓練 YOLO-OBB
│  │  └─ predict.py           OBB 推論、畫旋轉框、存 JSON
│  ├─ data/
│  │  ├─ videos/              原始影片
│  │  ├─ frames_5sec/         抽出的影格（4K jpg）
│  │  ├─ annotations/         LabelMe JSON
│  │  ├─ labels_5sec_obb/     YOLO-OBB 標籤（txt）
│  │  ├─ Inference_5sec/      推論用影格
│  │  ├─ yolo_obb_dataset/    訓練用 images/labels + data.yaml
│  │  └─ archive/             舊資料集與壓縮檔
│  ├─ models/
│  │  ├─ obb/best.pt          正式 OBB 權重
│  │  ├─ legacy_yolo_detect/  舊軸對齊偵測權重（對照）
│  │  └─ legacy_deeplab/      舊語意分割權重（對照）
│  ├─ outputs_1/、outputs_all/ 推論結果
│  └─ legacy/                 舊程式（deeplab / yolo_detect）
├─ android/                Android App 專案（NCNN，Java + JNI + C++）
├─ ground_station/         地面站控制與模擬飛控腳本
├─ UserManual.md           完整操作流程
```

## 快速開始

```powershell
python pipeline\src\extract_frames.py
python pipeline\src\labelme_to_obb.py
python pipeline\src\check_data.py
python pipeline\src\prepare_dataset.py
python pipeline\src\train.py
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --dir pipeline\data\Inference_5sec --out pipeline\outputs --class-thr net=0.35
```

> 快速篩選**預設開啟**：1/8 解碼 + 480 判斷；沒有物件就跳過，且不寫任何檔案。
> 空圖約 28～32 ms/張；要全部走完整推論時加 `--no-prefilter`。

## Android 端（NCNN）

把訓練好的 `pipeline\models\obb\best.pt` 轉成 NCNN 模型後，以 **Java + JNI + C++** 在手機本機執行，不需要連網或 Python。

- 套件名稱：`com.ocean.segmentation`
- 架構：`arm64-v8a`（實機）＋ `x86_64`（模擬器）
- 模型：`ocean_gate_224`（MobileNetV3-Small 純海分類器，224×224，NCNN FP16 約 3MB）與 `full_1280`（YOLO11n-OBB 完整推論 1280×1280），放在 `android\app\src\main\assets\`
- 推論流程：先解碼小圖跑分類器，有物件機率高於門檻才解 1280 圖跑完整 OBB 推論並畫旋轉框；分類器訓練/匯出程式見 `pipeline\src\train_ocean_classifier.py`、`pipeline\src\export_ocean_classifier.py`

### 需求

- Android Studio（含 JBR）
- Android SDK：platform 37、build-tools
- NDK `28.2.13676358`
- CMake `3.22.1`
- 本機 SDK 路徑寫在 `android\local.properties`

### 建置與安裝

```powershell
cd android
.\gradlew.bat assembleDebug
```

APK 產出位置：
- 通用 APK（含 arm64-v8a + x86_64，內嵌 Chaquopy Python runtime）：`android\app\build\outputs\apk\debug\app-debug.apk`

```powershell
adb install -r android\app\build\outputs\apk\debug\app-debug.apk
```

> 方案 A：Android Java 只保留 Activity/View、權限、AccessibilityService Android API、WakeLock、JNI NCNN 等外殼；
> MAVLink server/parser、飛控起降判定、容量管理、設定讀寫已移至 `android/app/src/main/python/ocean_app/` 的 Python 模組，由 Chaquopy 執行。

### 模擬器測試

1. 在 Android Studio Device Manager 建立 AVD（建議 API 37、x86_64、Google APIs）。
2. 啟動模擬器後安裝上面的 APK。
3. 推一張測試圖到模擬器：`adb push path\to\test.jpg /sdcard/Pictures/`
4. 開啟 App → 點「選擇圖片」→ 選 `test.jpg`。
5. 狀態列會顯示「篩選耗時 X ms，解碼耗時 X ms，推論耗時 X ms，畫框耗時 X ms，全部耗時 X ms，N個物件」，圖片上會疊加旋轉框與類別分數。
6. 結果圖可雙指縮放（1x～8x）、單指拖曳平移、雙擊放大／還原。
7. 右上角「拍照圖庫」可瀏覽自動拍照原圖（`auto_capture_image`），「辨識結果」可瀏覽／刪除已儲存結果（`seg_image`）；「設定」內有「自動辨識設定」與「自動拍照設定」；底部可選擇圖片或自動拍照。

> 模擬器是軟體模擬，速度僅供功能驗證；Galaxy S24 Ultra 實機會明顯更快。
> 模擬器與其系統映像不會被打包進 APK，不影響 APK 大小。

## 文件

- `UserManual.md`：從抽幀、標註、轉 OBB 標籤、訓練到推論的完整步驟
- `程式導讀.md`：七個程式的用途與閱讀順序

> `.gitignore` 排除了 `*.md`、資料、權重與 `pipeline\legacy\`，這些內容只留在本機。

┌───────────────────────┬────────────────┐
│       原始尺寸        │ 完整推論用的圖 │
├───────────────────────┼────────────────┤
│ 3840×2160（4K 16:9）  │ 1920×1080      │
├───────────────────────┼────────────────┤
│ 4032×3024（12MP 4:3） │ 2016×1512      │
├───────────────────────┼────────────────┤
│ 8160×6120（50MP 4:3） │ 2040×1530      │
└───────────────────────┴────────────────┘

- 有物件時：顯示的是上述完整推論尺寸的圖，上面疊加框線。
- 0 個物件時：顯示的是快速篩選用的圖，約 480 長邊（4K 圖為 480×270）。
