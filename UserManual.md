# 操作手冊（OceanSeg / YOLO-OBB / 原廠相機 50MP 自動拍照）

> 終端機若看不到 `(.venv)`，先執行 `.\.venv\Scripts\Activate.ps1`。
> 本手冊依目前版本（Java + Chaquopy Python + NCNN、原廠相機自動化、MAVLink 飛控整合）編寫。

---

## 一、資料夾與檔案

| 路徑 | 說明 |
|---|---|
| `pipeline\data\videos\` | 原始影片 |
| `pipeline\data\frames_5sec\` | 抽出的影格（jpg） |
| `pipeline\data\annotations\` | LabelMe / X-AnyLabeling JSON |
| `pipeline\data\labels_5sec_obb\` | YOLO-OBB 標籤（txt） |
| `pipeline\data\Inference_5sec\` | 要推論的影格 |
| `pipeline\data\yolo_obb_dataset\` | 訓練用 images/labels + data.yaml |
| `pipeline\data\val_5sec.txt` | train/val 切分清單 |
| `pipeline\models\obb\best.pt` | YOLO-OBB正式權重 |
| `pipeline\models\classifier\` | 純海分類器權重（MobileNetV3-Small）與評估結果 |
| `pipeline\src\` | 抽幀、轉標籤、檢查、訓練、推論、分類器程式 |
| `android\` | Android App 專案（NCNN、Java + JNI + C++ + Chaquopy Python） |
| `ground_station\` | 地面站、模擬飛控、Docker SITL 測試腳本 |

> `pipeline\data`、`pipeline\models`、`pipeline\outputs*`、`pipeline\legacy` 被 `.gitignore` 排除，只留本機。

---

## 二、影像資料與 YOLO-OBB 訓練流程

### 第 1 步：抽幀

```powershell
python pipeline\src\extract_frames.py --input pipeline\data\videos --out pipeline\data\frames_5sec --fps 0.2 --dedup 8
```

- `--fps 0.2` 約每 5 秒一張。
- `--dedup` 越大越嚴格，留下的影格越少。

#### 補抽純海影格（給分類器用）

```powershell
python pipeline\src\extract_pure_ocean.py --all
```

或指定單一影片區段：

```powershell
python pipeline\src\extract_pure_ocean.py --video pipeline\data\videos\某影片.mp4 --start 45.0 --end 51.5 --interval 0.25
```

抽完要重跑第 3 步 `labelme_to_obb.py`，讓純海圖也產生空標籤 txt。

### 第 2 步：標註

用 X-AnyLabeling 開啟 `pipeline\data\frames_5sec`，在物件上點一下讓 SAM 畫輪廓，存成同名 `.json`。

只標這五類：

| 標籤 | 類別 |
|---|---|
| `fish` | 魚 |
| `boat` | 船 |
| `bird` | 鳥 |
| `net` | 漁網 |
| `other` | 其他非海洋物件 |

- `ocean`、`sky` 是背景，不用標。
- 不確定 → `ignore`。
- 標籤名稱必須完全使用上表，其他名稱會被忽略。
- 把 `.json` 放到 `pipeline\data\annotations\`。

### 第 3 步：JSON → YOLO-OBB 標籤

```powershell
python pipeline\src\labelme_to_obb.py
```

- 讀 `pipeline\data\annotations\`，圖片尺寸讀 `pipeline\data\frames_5sec\`，輸出到 `pipeline\data\labels_5sec_obb\`。
- 多邊形使用 `minAreaRect` 轉成 4 個角點。
- `ocean` / `sky` / `ignore` 會跳過；未知標籤會警告。
- 純海圖（`shapes=[]`）輸出空標籤檔，代表 ocean。

OBB 標籤每行 9 個數字：

```text
3 0.10 0.20 0.80 0.22 0.79 0.24 0.09 0.22
```

`3` 是 class（net），後面是四個角點 x,y（0～1）。

### 第 4 步：檢查標籤

```powershell
python pipeline\src\check_data.py
```

確認：
- 缺少標籤檔 = 0
- 無效標籤行 = 0（每行 9 欄、座標 0～1、四點有面積）
- 每個類別的旋轉框數不是 0

### 第 5 步：建立 OBB 資料集

```powershell
python pipeline\src\prepare_dataset.py
```

- 依 `pipeline\data\val_5sec.txt` 切 train / val。
- 用硬連結建立 `pipeline\data\yolo_obb_dataset\images\{train,val}`。
- 複製標籤到 `pipeline\data\yolo_obb_dataset\labels\{train,val}`。
- 產生 `data.yaml`。

### 第 6 步：訓練

```powershell
python pipeline\src\train.py
```

常用參數：

```powershell
python pipeline\src\train.py --epochs 50 --imgsz 1280 --batch 4
python pipeline\src\train.py --epochs 100 --imgsz 1280 --batch 4
```

- 預設用 `pipeline\models\obb\yolo11n-obb.pt` 當基礎權重。
- 訓練輸出在 `pipeline\models\obb\runs\train`。
- 結束後最佳權重會複製到 `pipeline\models\obb\best.pt`。
- 測試時加 `--no-copy`，避免覆蓋正式權重。

目前 100 epochs 結果：mAP50 約 0.65；boat 0.880、fish 0.529、net 0.540。
net 仍比舊軸對齊模型難學，建議增加 net 樣本、加 `--class-thr net=0.35`，或改用 YOLO11s-OBB。

### 第 7 步：推論

```powershell
# 單張
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --image pipeline\data\frames_5sec\clip01_001.jpg --out pipeline\outputs

# 整個資料夾
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --dir pipeline\data\Inference_5sec --out pipeline\outputs

python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --dir pipeline\data\frames_5sec --out pipeline\outputs_all
```

net 容易低於 0.5，可單獨放寬：

```powershell
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --dir pipeline\data\Inference_5sec --out pipeline\outputs --conf 0.5 --class-thr net=0.35
```

只看特定類別：

```powershell
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --dir pipeline\data\Inference_5sec --out pipeline\outputs --classes fish,boat,net
```

速度優先（只存 JSON，不畫圖）：

```powershell
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --dir pipeline\data\Inference_5sec --out pipeline\outputs --json-only
```

需要無損 overlay PNG 時再加 `--save-png`；預設只存 JPG（品質 95）。

快速篩選**預設開啟**：1/8 解碼 + 480 判斷 + conf 0.01。純海洋圖片會直接跳過完整推論。

```powershell
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --dir pipeline\data\Inference_5sec --out pipeline\outputs --class-thr net=0.35 --prefilter
```

- 沒有物件 → 跳過完整 1280 推論，**不寫任何檔案（連 JSON 都沒有）**。
- 有物件 → 才讀原圖跑完整推論。
- `--out` 資料夾不會自動清除舊檔，重跑前請先刪除或換新資料夾。
- 實測 45 張驗證：0 張有物件卻被跳過；篩選約 28～32 ms/張。
- 想全部走完整推論：加 `--no-prefilter`。
- `--prefilter-reduce` 只支援 1/2、1/4、1/8。

**輸出**：
- `*_overlay.jpg`：旋轉框 + 類別色圓角標籤 + 黑色文字
- `*.json`：每個物件的 `polygon`（四點）、外接矩形、類別、分數、`infer_seconds`

`infer_seconds` 是從讀圖、推論、畫框到輸出圖片的總時間（不含模型載入與熱機）。
不給 `--out` 就只印結果，不建立任何資料夾。

#### 推論評估（Precision）

預設會讀 `pipeline\data\annotations\` 裡同檔名的 LabelMe JSON 當答案，在最後印出框 Precision：

- 真值框：LabelMe 多邊形轉成 `minAreaRect` 最小外接旋轉框，忽略 ocean / sky / ignore。
- 命中條件：最終畫出的預測框中心點落在任何一個真值旋轉框內（不限一對一、不看類別）。
- 評估會受 `--conf`、`--class-thr`、`--iou` 與快速篩選影響。
- `--annotations` 預設 `pipeline\data\annotations`；給 `""` 可關閉評估。
- `--iou` 預設 0.5，使用旋轉四邊形實際重疊 IoU。

---

## 三、純海分類器（MobileNetV3-Small）

Android 端第一道篩選：先判斷整張圖是不是純海，有物件才送 YOLO-OBB 畫框。

### 訓練

```powershell
python pipeline\src\train_ocean_classifier.py --deploy --epochs 30 --lr 0.0002
```

- 資料：`pipeline\data\frames_5sec` + `pipeline\data\labels_5sec_obb`（空標籤 = 純海 ocean，有框 = object）。
- 前處理：整張圖等比縮到 224 長邊、灰 114 padding 成 224×224、ImageNet 正規化。
- 訓練時做顏色/亮度/對比/gamma/翻轉/模擬水面陽光反射等增強。
- `--deploy`：把所有已知純海時間窗都納入訓練（每個時間窗抽 25% 當 val）；不加則依 `OCEAN_WINDOWS` 保留未見過時間窗做 test。
- 輸出：`pipeline\models\classifier\mobilenetv3_small_ocean.pt`、`metrics.json`。

### 匯出成 NCNN 並放進 Android

```powershell
python pipeline\src\export_ocean_classifier.py --copy-to-android
```

輸出 `ocean_gate_224/model.ncnn.param` / `model.ncnn.bin`（FP16）並複製到 `android\app\src\main\assets\ocean_gate_224\`。

---

## 四、Android App 部署與操作

### 架構
- 套件：`com.ocean.segmentation`，App 名稱 OceanSeg。
- 方案 A：
  - Java 外殼：Activity/View、權限、無障礙服務 Android API、WakeLock、USB Host、通知、JNI。
  - Python 核心（Chaquopy 17.2.0 / Python 3.12）：`mavlink_codec`、`command_handler`、`mavlink_stream`、`mavlink_server`、`flight_controller`、`storage`、`settings`、`log`；Java 透過 `SettingsGateway`、`MavlinkGateway`、`PhotoStorageGateway` 呼叫。
  - Android 元件：推論/EXIF/畫框拆成 `OceanDetector`、`ImageExifUtils`、`OverlayRenderer`；Service 外殼拆出 `ScreenWakeController`、`OverlayController`、`CaptureNotificationController`、`FcTransportCoordinator`、`ProModeController`；Java-only 設定在 `AppPreferences`。
  - C++ NCNN JNI：由 `OceanDetector` 包裝 `nativeInit`、`nativeGate`、`nativeDetect`。
- NCNN 模型：
  - `assets\ocean_gate_224\`：MobileNetV3-Small 純海分類器（FP16，約 3MB，CPU）。
  - `assets\full_1280\`：YOLO11n-OBB 完整模型（1280 輸入，支援 Vulkan 時跑 GPU）。
- 已移除啟動 GPU 暖機，第一次實際推論時才建立 Vulkan pipeline。

### 建置與安裝

```powershell
cd android
.\gradlew.bat assembleDebug
```

APK（通用 APK，內嵌 Chaquopy Python runtime，含 arm64-v8a 與 x86_64）：

```text
android\app\build\outputs\apk\debug\app-debug.apk
```

```powershell
adb install -r android\app\build\outputs\apk\debug\app-debug.apk
```

需求：Android Studio（JBR）、SDK platform 37、build-tools、NDK `28.2.13676358`、CMake `3.22.1`；SDK 路徑寫在 `android\local.properties`。

### 推論流程（App 內）
1. 解碼小圖（長邊約 224）→ 分類器算出「有物件」機率。
2. 機率低於「設定 → 模型設定 → 分類模型門檻」（預設 0.01）→ 視為純海，直接顯示 0 個物件，不跑 OBB。
3. 機率 ≥ 分類模型門檻 → 以長邊 1920 解碼（50MP 8160×6120 → `inSampleSize=4` → **2040×1530**）跑 YOLO-OBB、畫旋轉框；各類別再套用「辨識模型門檻」（預設 fish/boat/bird/other=0.5、net=0.35）。模型輸入仍固定 letterbox 到 1280×1280，模型本身不變。
4. 畫框完成後 JSON 不保存並清除舊檔，只保留結果 JPEG 與 `.timing`。若開啟「啟用自動上傳」，新結果圖會自動嘗試上傳到地面站。

### 第一次使用要手動開啟的權限
1. **無障礙服務**：設定 → 協助工具 → 已安裝的應用程式 → OceanSeg → 開啟。
2. **所有檔案存取權**：設定 → 應用程式 → OceanSeg → 所有檔案存取權 → 允許。
3. **顯示在其他應用程式上層**：背景由飛控/MAVLink 觸發開原廠相機時需要（透明 1×1 overlay BALS 豁免）。
4. **區域網路權限**（Android 17）：Wi-Fi 連 Docker SITL 或區網地面站時需要；開啟 App 會請求，也要允許。
5. **通知權限**（建議）：顯示「自動拍照中」與錯誤通知。
6. **相機權限**：Camera2「自動拍照」需要。

> 首次安裝必須手動設定上述權限；之後重開機解鎖後，Android 會自動重新綁定已開啟的無障礙服務，不必手動開 App 畫面。若 App 被系統 force-stop，需重新開一次 App 或重開無障礙服務。

### 主畫面功能
- 右上：`預覽區圖庫`（`prev_image`）、`Camera2圖庫`（`auto_capture_image`）、`辨識結果`（`seg_image`）、`設定`。
- 主預覽：ViewPager2 左右滑動切換 `prev_image` 歷史圖，直接雙指縮放、拖曳、雙擊放大/還原；上方狀態列顯示每張圖的篩選/解碼/推論/畫框耗時與物件數。
- 底部：`選擇圖片`、`Camera2拍照`、`相機拍照`。
- 上傳時會附帶照片拍攝時間與經緯度（HTTP headers `X-Photo-Time`、`X-Photo-Time-Ms`、`X-Photo-Lat`、`X-Photo-Lon`）；優先讀 EXIF GPS，沒有時使用手機最近定位。地面站伺服器 log 會顯示 `time=... lat=... lon=...`。開 App 時會請求位置權限；拒絕仍可拍照上傳，經緯度顯示 `-`。

### 「選擇圖片」
- 開啟 Samsung 相簿或系統文件選擇器。
- 「自動辨識」開啟：跑 EXIF 縮圖/224 篩選 → 長邊 1920 完整推論（50MP 畫框約 2040×1530）→ 畫旋轉框 → 存 `prev_image` 歷史；有物件且「自動辨識儲存」開啟時另存 `seg_image`。JSON 畫框後自動清除不佔空間；若開啟「啟用自動上傳」會嘗試把新結果圖傳到地面站。
- 「自動辨識」關閉：不推論，直接存縮圖到 `prev_image` 預覽。

### 「自動拍照」（Camera2 背景拍照）
- 按一下開始，再按一下停止。
- 設定 → 自動拍照設定：
  - 自動拍照儲存開關
  - 拍照間隔：1/2/3/5/10/30/60 秒
  - 拍照畫素：12MP / 50MP / 200MP（只列出實際支援的 JPEG 尺寸）
  - 拍照快門：自動 / 1/1000 / 1/2000 / 1/4000 / 1/8000 秒
- 輸出原圖存 App 專屬 `auto_capture_image`（超過 150GB 自動刪最舊）。
- 拍到的 JPEG 與「選擇圖片」共用同一辨識／儲存流程：開啟自動辨識才推論，長邊 1920 解碼（50MP → 約 2040×1530）畫框，JSON 不保存；開啟「啟用自動上傳」時新結果圖會嘗試上傳到地面站。

### 「相機拍照」（Samsung 原廠相機 50MP 自動化）
> S24 Ultra 標準 Camera2 API 通常只能拿約 12.5MP；真 50MP 需靠 Samsung 原廠相機專業模式。

按「相機拍照」：
1. 首次權限不足會顯示權限提示（無障礙服務、所有檔案存取權）。
2. 權限齊全後開啟 Samsung 原廠相機。
3. App 自動等待 UI 穩定（700ms）→ 點「更多」→ 等 800ms → 點「專業」→ 等 1200ms 驗證專業模式（ISO/EV/快門/白平衡/手動對焦/測光等控制項）。
   - 進入專業模式後會先確認是後置鏡頭與主廣角 1x 鏡頭（前置或非 1x 會自動切換）；再檢查解析度，若因相機重啟退回 12MP（Samsung 標籤 `BACK_CAMERA_PRO_PICTURE_SIZE_NORMAL`），會自動點一下解析度按鈕切換到 50MP（`HIGH`），確認後才開始按快門。
4. 依「設定 → 相機拍照設定 → 拍照間隔」（1/2/3/5/10/30/60 秒）按快門。
5. 點擊後以點擊時間 ±3 秒的候選檔名找新照片（`.jpg`、`.jpeg`、`.dng`），檔案大小 >300KB 且連續兩次穩定才算寫入完成。
6. 驗證 50MP（40M～60M 像素，例如 8160×6120）；非 50MP 會刪除並重新進專業模式，連續 3 次失敗才停止並顯示錯誤通知。
7. 成功後：
   - JPEG：EXIF 方向正規化為橫向。
   - DNG（專業模式 RAW）：支援解析 TIFF 寬高、判定 50MP，不改寫 EXIF。
   - 登記到容量管理清單與累計拍照張數。
   - 若「自動辨識」開啟：背景執行緒接續跑分類器＋完整推論＋畫框，儲存邏輯與「選擇圖片／自動拍照」相同（存 `prev_image`，有物件且開啟自動儲存再存 `seg_image`，不存 JSON）。DNG 會先擷取檔案內嵌 JPEG 預覽再辨識；若無可用預覽則只在 log 記錄並跳過辨識，原 DNG 不受影響。
   - 若「啟用自動上傳」也開啟：本次新辨識結果圖會嘗試 POST 到設定的地面站電腦位址（預設 port 8000，見下方自動上傳說明）。

#### 容量管理
- 本服務追蹤的照片總量 > **190GiB** 或手機剩餘空間 < **5GiB** 時，每次快門前：
  - 排除最新 3 張與 30 秒內修改的檔案
  - 從較舊照片中隨機刪除一張
  - 最多嘗試 30 次
- 只管理本服務追蹤的照片；手動拍或未被配對到的照片不計入。
- App 內其他容量：`seg_image` 超過 50GB 刪最舊；`auto_capture_image` 超過 150GB 刪最舊；`prev_image` 最多 50 張。

### 「啟用自動上傳」（地面站電腦接收）
- 位置：設定 → 自動辨識設定 →「啟用自動上傳」開關（預設關閉）。
- 開啟後，「選擇圖片」、「自動拍照」、「相機拍照」三個入口只要產生新的辨識結果圖，就會在背景嘗試上傳到設定的伺服器位址 `http://<IP:port>/upload?name=<檔名>`（預設 `10.223.0.10:8000`）；只傳辨識結果圖片，不上傳 JSON、`.timing` 或原始 DNG。上傳佇列本身不限制格式（jpg/png/dng 等皆可，伺服器單檔上限 512MB）。
- 同頁下方可修改上傳伺服器位址：分成 **IP** 與 **port** 兩欄輸入，中間冒號固定；按「儲存位址」驗證並儲存，兩欄都留空恢復預設；按「測試連線」會先儲存再送 `GET /health` 確認連線。
- 電腦端需手動啟動接收伺服器（存到 `ground_station/uploads/`）：
  ```powershell
  python ground_station\photo_upload_server.py
  # 改用其他 port，App 設定也要填相同 port
  python ground_station\photo_upload_server.py --port 9000
  ```
  健康檢查：`http://<IP:port>/health` 回傳 `OK`。
- 伺服器日誌直接看執行腳本的 PowerShell 視窗（每行有時間戳，例如 `[GET] /health ... -> 200 OK`、`[UPLOAD OK] saved=... elapsed_ms=...`）；App 端日誌在 `Android/data/com.ocean.segmentation/files/capture_log.txt`，或用 `adb logcat -s OceanSegUpload` 查看（含 `upload OK ... elapsed_ms=...`、`health test ...`）。手機端 `elapsed_ms` 是端到端總上傳時間，伺服器端 `elapsed_ms` 是接收檔案時間。
- 手機與電腦經 Doodle Labs radio 連線時：手機 USB Ethernet 靜態 IP `10.223.0.150/16`、gateway `10.223.0.1`，PC Ethernet `10.223.0.10/16`；兩者同在 `10.223.0.0/16` 網段才能直接通訊，手機需關閉 Wi-Fi/行動數據，Android 17 允許「區域網路」權限。App 上傳失敗會重試 3 次並記錄於 `capture_log.txt`（`upload OK` / `upload failed` / `upload GIVE UP`）。
- 沒有 radio 時：手機與 PC 連同一個 Wi-Fi，把上傳伺服器改成 PC 的 Wi-Fi IP:8000（或在 USB adb 下用 `adb reverse tcp:8000 tcp:8000`、位址暫填 `127.0.0.1:8000`）即可完整測試 `/health` 與上傳；測完記得改回 `10.223.0.10:8000`。

#### 停止
- 主頁按「停止相機拍照」，或由飛控/MAVLink/通知停止。
- 停相機時先按 Back 正常離開原廠相機（約 600ms 讓專業模式參數存檔），再 `killBackgroundProcesses` 關閉背景相機，不使用 force-stop，避免重置專業模式設定。
- 從最近工作划掉 App：只停止拍照，不關閉服務與 MAVLink，之後仍可待命接收飛控/地面站命令。

### 設定頁
> 儲存位置：兩個 SharedPreferences（`ocean_seg_prefs` 與 `auto_capture_50mp_prefs`）統一由 Python `settings.py` 讀寫與驗證；Java `AppPreferences` 只是薄 facade；結果檔名／清理／容量裁切由 Python `result_store.py` 管理，Java `ResultStore` 只保留 Bitmap JPEG 寫檔；畫框後不保存 JSON。
- **模型設定（第一個）**：
  - 分類模型門檻：純海分類器機率門檻（預設 0.01，範圍 0～1）。
  - 辨識模型門檻：魚 0.5、船 0.5、鳥 0.5、漁網 0.35、其他 0.5（範圍 0～1）。
  - 輸入超出範圍／格式錯誤不接受並恢復原本儲存值；有效輸入失焦、按 Done 或離開頁面時儲存並立即套用。
- **自動辨識設定**：自動辨識開關、自動辨識儲存開關、啟用自動上傳開關、上傳伺服器 IP/port。
- **自動拍照設定**：Camera2 自動拍照的儲存/間隔/畫素/快門。
- **相機拍照設定**：
  - 拍照間隔：1/2/3/5/10/30/60 秒
  - 解鎖電機之後多久開始拍照：1 秒、10 秒、1 分鐘、5 分鐘、10 分鐘、20 分鐘、30 分鐘
  - 說明：飛控 `armed=true` 就開始計時，不要求高度達 1m；實際飛過（高度曾達 1m）後降到 <=0.5m 或上鎖持續 1 秒會停止。

---

## 五、飛控與 MAVLink 整合

### 飛控觸發邏輯
- `armed=true`（解鎖電機）即視為任務開始並開始計時；支援只在地面解鎖不飛的測試。
- 延遲時間到 → 自動開始原廠相機拍照。
- `armed=false` 上鎖持續 1 秒 → 停止拍照。
- 實際飛過（高度曾 >=1m）後高度 <=0.5m 持續 1 秒 → 停止拍照。
- 遙測（心跳/MAVLink）超過 5 秒沒收到 → 若正在拍照會自動停止。
- 落地時仍 armed：需先 disarm 才接受下一趟任務（避免地面誤判新起飛）。
- 手動停止後同一趟飛行不會被自動重開，要重新解鎖才開始新任務。

### 螢幕常亮與 watchdog
- **收到飛控心跳就常亮**：飛控心跳在線或拍照中時，App 持有 `SCREEN_BRIGHT_WAKE_LOCK`（15 秒 timeout 每 500ms 刷新），不等到快門前才亮屏。
- 沒有心跳且停止拍照後會自動釋放 WakeLock。
- 飛控 watchdog：已解鎖且延遲已到，但拍照沒有在跑（且非手動停止）→ 每 3 秒檢查並強制啟動拍照；拍照狀態機停滯 >4 秒會自動重新排程。
- 背景/飛控觸發開相機前會等螢幕進入互動狀態再開相機。

### 飛控連線方式

#### 1. USB OTG serial（真飛控）
- App 使用 `usb-serial-for-android 3.9.0`，支援原生 USB CDC 與 FTDI/CP2102/CH340 USB-to-UART。
- 第一次插上要按允許 USB 權限。
- USB-to-UART 接飛控 TELEM：TX↔RX、RX↔TX、GND↔GND；3.3V 邏輯，通常不接 VCC。
- 預設 baud 57600（SharedPreferences `fc_serial_baud`）；飛控參數 `SERIALx_PROTOCOL=2`、`SERIALx_BAUD` 要一致（TELEM 常見 57600，USB CDC 常見 115200）。
- 若要同時充電，需支援 OTG+充電的 Hub，或改用無線充電；不要用普通被動 Y 分線器。

#### 2. TCP client 接 SITL / 網路飛控 / USB_DEV radio
- 在 App 私有目錄 `files/fc_tcp.txt` 寫入 `電腦IP:5762`，或設定 prefs `fc_tcp_host` / `fc_tcp_port`（目前無設定 UI）。
- 手機模擬器未設定時預設連 `10.0.2.2:5760`。
- 手機用 USB-C 接 Doodle Labs BRK400 USB_DEV（USB Ethernet）時也是走這條 TCP 路徑；USB_DEV 不是 USB serial，不會出現 USB serial 權限視窗。但飛控 MAVLink 必須由 PC／companion computer／序列轉 IP gateway 提供 TCP endpoint（例如 `10.223.0.10:5762`）；radio 本身不會把飛控序列資料自動轉成 TCP。沒有 radio 時可用同 Wi-Fi 區網或 Docker SITL 測試。
- Android 17 仍需允許「區域網路」權限。
- 寫完 `fc_tcp.txt` 要重啟無障礙服務才會重新讀取。

#### 3. 手機 TCP server（電腦直接連手機）
- 手機監聽 `0.0.0.0:5760`；可用 `adb forward tcp:5760 tcp:5760` 或區網連線；經 radio 時 PC 可連手機 USB Ethernet IP `10.223.0.150:5760`。
- System ID 1、Component ID 100（camera）。
- 命令：
  - 開始：`MAV_CMD_IMAGE_START_CAPTURE (2000)`
  - 停止：`MAV_CMD_IMAGE_STOP_CAPTURE (2001)`
  - 查狀態：自訂 `31000`
- 狀態：`STATUSTEXT` 回 `CAP RUN=.. PRO=.. CAM=.. N=.. ERR=..`

### 目前限制：地面站 → 飛控 → 手機
- 目前已重構：USB/TCP 的 `StreamMavlinkParser` 與 `MavlinkServer` 共用 `CommandHandler`，兩條路徑都可以解析 `COMMAND_LONG` 並回 `COMMAND_ACK` / `STATUSTEXT`。
- 尚未完成：
  - 手機定期送 HEARTBEAT（camera component）給飛控
  - 飛控韌體是否把地面站命令轉發到手機所接 TELEM/USB 埠（可能需要 FC Lua/router 設定）
  - 地面站腳本改連飛控並指定 target component
- 因此目前：
  - 電腦直接連手機 TCP 5760 可控制 start/stop/status。
  - 飛控解鎖自動觸發拍照已可用。
  - 飛控若把拍照命令寫入 USB/TCP stream，手機 App 也會執行並回 ACK/STATUSTEXT。
- 另外，手動按「相機拍照」後，若飛控解鎖再上鎖/落地，或手動開始時飛控心跳在線而後中斷 5 秒，飛控的停止事件也會停掉手動拍照（尚未區分 manual/FC 來源）。

---

## 六、地面站與 Docker SITL 測試

### 直接控制手機（adb forward）
```powershell
adb forward tcp:5760 tcp:5760
.venv\Scripts\python.exe ground_station\ground_station_camera_control.py start
.venv\Scripts\python.exe ground_station\ground_station_camera_control.py status
.venv\Scripts\python.exe ground_station\ground_station_camera_control.py stop
```

### 簡單模擬飛控
```powershell
adb forward tcp:5760 tcp:5760
.venv\Scripts\python.exe ground_station\simulated_flight_controller.py
```

### Docker SITL 一鍵測試（不需 adb forward）
手機與電腦同 Wi-Fi，Docker SITL 容器（預設 `allswell_embedded_interview-sitl-1`）已啟動且 5760/5762 映射到 0.0.0.0：

```powershell
.venv\Scripts\python.exe ground_station\docker_sitl_flight_test.py
.venv\Scripts\python.exe ground_station\docker_sitl_flight_test.py --arm-only
.venv\Scripts\python.exe ground_station\docker_sitl_flight_test.py --no-reset --pc-ip 192.168.68.60 --hold 20
```

腳本會自動：
1. 重啟 Docker SITL（可用 `--no-reset` 跳過）。
2. 透過 adb 設定手機 `files/fc_tcp.txt` = `電腦IP:5762`、授權區域網路/overlay、重啟無障礙服務。
3. 等待 EKF → GUIDED → 解鎖 → 起飛到 `--alt`（預設 3m）→ 保持（自動依手機延遲 +20 秒）→ RTL → 上鎖。
4. 即時印出手機 `capture_log.txt`，測試後移除 `fc_tcp.txt` 並還原無障礙設定。

---

## 七、除錯與常見問題

### 看 log
```powershell
adb logcat -s AutoCapture50MP OceanSegPy OceanSeg
adb shell tail -n 200 /sdcard/Android/data/com.ocean.segmentation/files/capture_log.txt
```

常見 log：
```text
MAVLink TCP listening on 5760 (Python)
USB serial: no supported device / connected vid=... pid=... baud=...
FC TCP client connected 192.168.68.60:5762
screen wake lock ON (FC heartbeat or capturing)
FC armed/takeoff detected armed=True alt=... autoStartDelayMs=...
FC takeoff delay elapsed -> auto start capture
pro mode: clicked 更多 / 專業 / verified -> ready
click #1 expected=YYYYMMDD_HHMMSS pending=1
capture OK #1 path=... dims=8160x6120
FC landed/disarmed -> stop capture
WATCHDOG: FC capture expected but not running -> force start
```

### 常見問題
- **更新 APK 後相機拍照沒反應/不自動操作**：到 設定 → 協助工具 → OceanSeg → 關閉再開啟。
- **背景由飛控觸發但相機沒開**：允許「顯示在其他應用程式上層」。
- **Wi-Fi 連 SITL timeout**：確認 Android 17 區域網路權限、手機與電腦同 Wi-Fi、電腦防火牆允許 5762、IP 正確。
- **USB serial 沒裝置**：確認資料線、Type-C OTG/Host 模式、飛控 USB CDC 或 USB-UART 接線 TX/RX 交叉、GND 共地、3.3V 邏輯、USB 權限已允許。
- **相機拍到非 50MP**：確認專業模式解析度為 50MP；若專業模式開啟 RAW，Samsung 會輸出 DNG（App 支援 DNG）；要 JPG 可在相機設定關閉 RAW（若可用）。
- **1 秒 RAW 50MP 掉張/容量**：單張 DNG 約 130～200MB，相機處理可能需數秒；1 秒間隔會讓相機排隊，部分點擊被忽略或延遲；15 分鐘 900 張約 135～180GB，發熱與相機緩衝是主要瓶頸。要穩定建議 2～5 秒間隔或改用 JPG。
- **照片很快被刪**：App 容量政策為追蹤照片 >190GiB 或剩餘 <5GiB 時，排除最新 3 張與 30 秒內檔案後隨機刪舊照片；請預留足夠空間。
- **DNG 方向**：DNG 不改寫 EXIF；JPEG 會做橫向正規化。
