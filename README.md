# ocean-segmentation

海洋場景物件偵測與手機自動拍照整合專案：

- 以 **YOLO11n-OBB（旋轉框）** 辨識海洋畫面中的魚、船、鳥、漁網與其他物件。
- 訓練、資料處理、推論集中在 `pipeline/`。
- Android App 以 NCNN 在手機本機推論，並整合 Samsung 原廠相機 50MP 專業模式自動拍照。
- 透過 MAVLink（USB serial / Wi-Fi TCP / USB_DEV USB Ethernet 經 Doodle Labs radio 的 TCP）與真實飛控或 ArduPilot SITL 模擬飛控整合。
- 地面站與模擬工具放在 `ground_station/`。

---

## 功能總覽

### 影像處理與模型
- 影片抽幀、影格去重、純海影格抽取。
- LabelMe / X-AnyLabeling JSON 轉 YOLO-OBB 標籤。
- 資料集切分、標籤檢查、YOLO-OBB 訓練與推論。
- 純海分類器 MobileNetV3-Small 訓練與 NCNN FP16 匯出。
- 推論快速篩選：先解碼小圖做純海分類，有物件才跑 1280 完整 OBB 推論。

### Android App（`android/`）
- 手動選擇圖片辨識，結果可左右滑動、雙指縮放、拖曳、雙擊放大。
- 設定 → 模型設定（第一個）：可調純海分類器門檻（預設 0.01）與 YOLO OBB 五類別門檻（fish/boat/bird/other=0.5、net=0.35）；輸入超出 0～1 不接受並恢復原值。
- 主頁頂部圖庫：預覽區圖庫（prev_image）、Camera2圖庫（auto_capture_image）、辨識結果（seg_image）、設定。
- Camera2 背景拍照（「Camera2拍照」按鈕）。
- Samsung 原廠相機自動化（「相機拍照」按鈕）：
  - 自動點「更多」→「專業」→ 驗證專業模式 → 定時按快門。
  - 專業模式解析度若因相機重啟退回 12MP（`BACK_CAMERA_PRO_PICTURE_SIZE_NORMAL`），會自動點一下解析度按鈕切回 50MP（`HIGH`）後才按快門。
  - 支援 50MP JPEG 與 RAW(DNG) 拍攝結果；DNG 會擷取內嵌 JPEG 預覽接續辨識。
  - 拍照前容量管理：本服務管理照片 > **190GiB** 或剩餘空間 < **5GiB** 時，隨機刪除舊照片。
  - 拍照後 EXIF 方向正規化（DNG 不任意改寫 EXIF）。
  - 新拍的 50MP 照片預設會背景辨識，結果存入 `prev_image` / `seg_image`（不再保存 JSON）。
- 辨識結果自動上傳（選填）：
  - 設定頁可填上傳伺服器 IP 與 port（預設 `10.223.0.10:8000`），可測試 `GET /health`。
  - 新辨識結果以 Python `ocean_app/upload.py`（HTTP POST `/upload`）送到地面站 `photo_upload_server.py`，背景佇列、失敗重試 3 次，記錄手機端 `elapsed_ms`。
  - 上傳同時附帶照片拍攝時間與經緯度（HTTP `X-Photo-Time` / `X-Photo-Time-Ms` / `X-Photo-Lat` / `X-Photo-Lon`）；優先讀照片 EXIF GPS，沒有時退回手機最近定位，地面站 log 會顯示 `time=... lat=... lon=...`。
  - 位置權限（`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`）於開啟 App 時請求；拒絕仍可拍照上傳，只是經緯度留空。
- 飛控整合：
  - USB Host serial（原生 USB CDC 或 FTDI/CP2102/CH340 USB-to-UART）。
  - TCP client（連 Docker SITL / 網路飛控 / USB_DEV USB Ethernet 經 radio 可達的 TCP MAVLink endpoint）。
  - 接收 `HEARTBEAT`、`GLOBAL_POSITION_INT`，判定解鎖/上鎖/降落。
  - `armed=true` 解鎖電機即開始計時，經過「解鎖電機之後多久開始拍照」設定後自動拍照（可選 1 秒、10 秒、1/5/10/20/30 分鐘）。
  - 實際飛過（高度曾達 1m）後降到 `<=0.5m`，或上鎖 `armed=false` 持續 1 秒，會停止拍照。
  - 飛控 MAVLink 訊息超過 5 秒未收到會停止拍照。
  - 飛控心跳在線或拍照中會持有 WakeLock 保持螢幕常亮。
  - 拍照 watchdog：延遲已到但拍照未啟動時，每 3 秒檢查並強制補啟動。
- 背景待命：
  - 划掉 App 只停止拍照，保留無障礙服務與 MAVLink server。
  - 透明 1×1 懸浮視窗取得 Android BALS 背景開相機豁免。
  - `BootReceiver` 記錄開機事件；無障礙服務由系統於解鎖後自動重新綁定。

### 地面站與模擬（`ground_station/`）
- 電腦透過 adb forward 直接控制手機拍照開始/停止/查狀態。
- 電腦模擬飛控送出 heartbeat/高度。
- `photo_upload_server.py`：接收手機 App 自動上傳的辨識結果圖片（預設 port 8000，可用 `--port` 修改，含時間戳日誌，存到 `uploads/`）。
- Docker ArduPilot SITL 一鍵測試腳本：不需 adb forward，手機透過 Wi-Fi 當 TCP client 連 SITL，完整模擬 EKF → GUIDED → 解鎖 → 起飛 → 盤旋 → RTL → 上鎖，自動驗證手機拍照。

---

## 物件類別

| 索引 | 名稱 | 說明 |
|---|---|---|
| 0 | `fish` | 魚 |
| 1 | `boat` | 船 |
| 2 | `bird` | 鳥 |
| 3 | `net` | 漁網 |
| 4 | `other` | 其他非海洋物件 |

`ocean` 與 `sky` 是背景，不產生框。

## 目前模型與指標

| 項目 | 內容 |
|---|---|
| OBB 模型 | YOLO11n-OBB |
| OBB 權重 | `pipeline/models/obb/best.pt`（約 5.4MB、2.65M 參數） |
| OBB 訓練 | 253 train / 45 val、imgsz 1280、100 epochs |
| OBB 驗證 | mAP50 約 0.65；AP50：fish 0.529 / boat 0.880 / net 0.540 |
| 純海分類器 | MobileNetV3-Small，224×224，NCNN FP16 約 3MB |
| 完整 OBB NCNN | `full_1280`（YOLO11n-OBB 1280×1280） |
| 篩選門檻 | 分類器「有物件」機率 < 0.01 視為純海，不跑完整 OBB |

> `net` 仍是較難學的類別，實務上推論可加 `--class-thr net=0.35` 提高召回；要再更準需要更多 `net` 資料或改用 YOLO11s-OBB。

---

## 專案架構

```
ocean-segmentation/
├─ android/                Android App（Java 外殼 + Chaquopy Python 核心 + JNI NCNN）
│  ├─ app/src/main/java/   Activity/Service/無障礙/USB serial/JNI 橋接
│  ├─ app/src/main/python/ocean_app/
│  │                       MAVLink、飛控判定、容量管理、設定、照片上傳（Python）
│  ├─ app/src/main/cpp/    NCNN 推論 JNI（預處理、OBB 解碼、旋轉框 NMS）
│  └─ app/src/main/assets/ 打包進 APK 的 NCNN 模型
├─ pipeline/               圖片處理、標註、訓練、推論、資料與模型（本機資料不進 Git）
│  ├─ src/                 訓練與推論程式
│  ├─ data/                影片、影格、標註、資料集（gitignore）
│  ├─ models/              權重與分類器模型（gitignore）
│  ├─ outputs_1/           推論結果（gitignore）
│  ├─ outputs_all/         推論結果（gitignore）
│  └─ legacy/              舊版 DeepLab / 軸對齊 YOLO 程式（gitignore）
├─ ground_station/         地面站控制、模擬飛控、Docker SITL 測試腳本
├─ UserManual.md           完整操作手冊
├─ requirements.txt        Python 套件需求
└─ README.md               本文件
```

> `.gitignore` 排除 `pipeline/data`、`pipeline/models`、`pipeline/outputs*`、`pipeline/legacy`、`.venv`、`build` 等本機大檔；GitHub 只保存程式碼與文件，資料與權重請自行備份。

---

## 快速開始

### 1. 準備 Python 環境

```powershell
.venv\Scripts\Activate.ps1
pip install -r requirements.txt
```

若使用地面站或 Docker SITL 腳本，另需：

```powershell
pip install pymavlink
```

### 2. 影像處理與訓練流程（`pipeline/`）

```powershell
# 抽幀
python pipeline\src\extract_frames.py --input pipeline\data\videos --out pipeline\data\frames_5sec --fps 0.2 --dedup 8

# 純海影格（可選）
python pipeline\src\extract_pure_ocean.py --all

# 標註 JSON 轉 YOLO-OBB 標籤
python pipeline\src\labelme_to_obb.py

# 檢查標籤
python pipeline\src\check_data.py

# 建立資料集
python pipeline\src\prepare_dataset.py

# 訓練 YOLO-OBB
python pipeline\src\train.py --epochs 100 --imgsz 1280 --batch 4

# 推論
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --dir pipeline\data\Inference_5sec --out pipeline\outputs --class-thr net=0.35
```

細節、參數與資料夾說明見 [`pipeline/README.md`](pipeline/README.md)，完整操作步驟見 [`UserManual.md`](UserManual.md)。

### 3. Android App 建置與安裝

需求：
- Android Studio（含 JBR）
- Android SDK platform 37、build-tools
- NDK `28.2.13676358`
- CMake `3.22.1`
- 本機 SDK 路徑寫在 `android\local.properties`

```powershell
cd android
.\gradlew.bat assembleDebug
```

通用 APK（arm64-v8a + x86_64，內嵌 Chaquopy Python runtime）：

```text
android\app\build\outputs\apk\debug\app-debug.apk
```

```powershell
adb install -r android\app\build\outputs\apk\debug\app-debug.apk
```

第一次使用「相機拍照」需手動開啟：
- 無障礙服務：OceanSeg `CaptureAccessibilityService`
- 所有檔案存取權
- 顯示在其他應用程式上層（背景開啟原廠相機用）
- Android 17 區域網路權限（Wi-Fi 連 SITL/地面站時）
- 通知權限（顯示拍照狀態與錯誤）

詳細架構、功能與限制見 [`android/README.md`](android/README.md)。

### 4. 地面站與飛控測試

```powershell
# 直接透過 adb forward 控制手機
adb forward tcp:5760 tcp:5760
.venv\Scripts\python.exe ground_station\ground_station_camera_control.py start
.venv\Scripts\python.exe ground_station\ground_station_camera_control.py status
.venv\Scripts\python.exe ground_station\ground_station_camera_control.py stop
```

Docker SITL 一鍵測試（手機與電腦同 Wi-Fi）：

```powershell
.venv\Scripts\python.exe ground_station\docker_sitl_flight_test.py
.venv\Scripts\python.exe ground_station\docker_sitl_flight_test.py --arm-only
```

詳細說明、接線與選項見 [`ground_station/README.md`](ground_station/README.md)。

---

## Android 端技術摘要

- 套件名稱：`com.ocean.segmentation`
- 架構：`arm64-v8a`（實機）＋ `x86_64`（模擬器）
- 方案 A 分層：
  - **Java 外殼**：Activity/View、權限、無障礙服務 API、WakeLock、USB Host、通知、JNI。
  - **Python 核心（Chaquopy 17.2.0 / Python 3.12）**：拆成 `mavlink_codec`、`command_handler`、`mavlink_stream`、`mavlink_server`、`flight_controller`、`storage`、`upload`、`dng_preview`、`result_store`、`settings`、`log` 等模組；`mavlink_bridge.py` 只留相容入口 facade。
- **Android 分層**：Java 透過 `SettingsGateway`、`MavlinkGateway`、`PhotoStorageGateway` 呼叫 Python；`MainActivity` 推論/EXIF/畫框拆成 `OceanDetector`、`ImageExifUtils`、`OverlayRenderer`；三個辨識入口（選擇圖片／自動拍照／相機拍照）共用 `RecognitionPipeline` 儲存與自動上傳，原廠相機背景辨識由 `StockPhotoRecognizer` 處理，DNG 預覽定位在 Python `ocean_app/dng_preview.py`，HTTP 上傳與測試連線在 `ocean_app/upload.py`，結果檔名／清理／裁切在 `ocean_app/result_store.py`，共用設定與模型門檻在 `ocean_app/settings.py`；Java `DngPreviewExtractor`、`PhotoUploadManager`、`ResultStore`、`AppPreferences` 都只是薄 facade；`CaptureAccessibilityService` 外殼拆出 `ScreenWakeController`、`OverlayController`、`CaptureNotificationController`、`FcTransportCoordinator`、`ProModeController`。
  - **C++ NCNN JNI**：透過 `OceanDetector` 包裝 `nativeInit`、`nativeGate`（純海分類器）、`nativeDetect`（OBB 推論、旋轉框 NMS、JSON 輸出）。
- 模型推論流程：
  1. 將圖片縮成 224 做 MobileNetV3-Small 篩選。
  2. 機率 < 0.01 視為純海，不跑完整模型。
  3. 機率 ≥ 0.01 才以長邊 1920 解碼（50MP → 2040×1530）跑 YOLO-OBB，畫旋轉框；模型輸入仍固定 1280×1280，模型本身不變；畫框後 JSON 不保存，可選自動上傳到地面站（預設 `http://10.223.0.10:8000`，可在 App 設定改 IP:port）。
- 啟動不再做 GPU 暖機，第一次實際推論時才建立 Vulkan pipeline。
- 推論設定：OBB 模型使用 Vulkan（裝置支援時），分類器留在 CPU；FP16 依 CPU 支援啟用。

---

## 飛控／相機整合摘要

### 原廠相機 50MP 自動化
1. 開啟 Samsung 原廠相機。
2. 等待相機前景 UI 穩定（700ms）。
3. 點「更多」→ 等 800ms → 點「專業」→ 等 1200ms 驗證專業模式（ISO/EV/快門/白平衡等控制項）；若解析度因相機重啟退回 12MP，會自動點一下解析度按鈕切回 50MP（HIGH）才開始拍照。
4. 依拍照間隔（1/2/3/5/10/30/60 秒）按快門。
5. 用點擊時間 ±3 秒的檔名候選尋找 `.jpg`、`.jpeg` 或 `.dng` 新照片。
6. 驗證 50MP 尺寸（8160×6120 等，40M～60M 像素），非 50MP 會刪除並嘗試重新進入專業模式，連續 3 次失敗才停止並顯示錯誤。
7. 拍照前容量管理：
   - 本服務追蹤的照片總量 > **190GiB** 或剩餘空間 < **5GiB** 時，從舊照片中排除最新 3 張與 30 秒內檔案後隨機刪除，最多嘗試 30 次。
8. 若專業模式開啟 RAW，Samsung 會輸出約 130～200MB 的 DNG；App 支援 DNG 解析寬高並判定 50MP，但不會改寫 DNG 的 EXIF。開啟自動辨識時會擷取 DNG 內嵌 JPEG 預覽接續辨識（找不到預覽則記錄 log 跳過），辨識結果與選圖／自動拍照共用同一儲存與自動上傳流程。
9. 自動上傳（可選）：設定開啟後，三個辨識入口的新結果圖以 HTTP POST 送到 PC 的 `ground_station/photo_upload_server.py`（預設 port 8000，可用 `--port` 修改，存 `uploads/`，單檔上限 512MB）；手機端可在設定以 IP、port 兩欄填寫上傳伺服器位址並按「測試連線」（GET /health）。手機經 Doodle Labs radio 時使用 USB Ethernet `10.223.0.150/16`，PC 為 `10.223.0.10/16`，手機與 PC 同在 `10.223.0.0/16` 網段；沒有 radio 時可改連同 Wi-Fi 區網的 PC IP 做相同上傳測試。

### 飛控狀態機
- 解鎖電機 `armed=true` 即開始計時（不要求高度）。
- 延遲設定：「解鎖電機之後多久開始拍照」，選項 1 秒 / 10 秒 / 1 / 5 / 10 / 20 / 30 分鐘。
- 延遲到後觸發自動開始拍照；`FlightController` 以 0.1 秒週期檢查。
- 實際飛過（高度曾達 1m）後降到 `<=0.5m` 持續 1 秒，或 `armed=false` 持續 1 秒 → 停止拍照並等待下一次解鎖（需先 disarm 才接受新任務）。
- 飛控訊息超過 5 秒未收到 → 若正在拍照會自動停止。
- 飛控心跳在線時 WakeLock 保持螢幕常亮；拍照中也保持常亮。
- Watchdog：飛控已解鎖且延遲已到、但拍照未啟動（且非手動停止），每 3 秒強制補啟動；拍照迴圈停滯超過 4 秒會重新排程。
- 注意：目前手動按「相機拍照」後，若飛控解鎖再上鎖/落地，或手動開始時飛控心跳在線而後斷線 5 秒，飛控的停止事件也會停掉手動拍照（尚未區分 manual/FC 拍照來源）。

### 飛控連線方式
- **USB OTG serial**（真飛控）：
  - 原生 USB CDC：插上後允許 Android USB 權限。
  - 飛控 TELEM UART：需 USB-to-UART（FTDI/CP2102/CH340，3.3V 邏輯），TX↔RX、RX↔TX、GND↔GND，通常不接 VCC。
  - 預設 baud 57600（SharedPreferences `fc_serial_baud`）。
- **TCP client**（Docker SITL / 網路飛控 / USB_DEV radio 路徑）：
  - `files/fc_tcp.txt` 寫入 `電腦IP:5762`，或 prefs `fc_tcp_host` / `fc_tcp_port`（目前無設定 UI，需 adb 或預先寫入；改完重啟無障礙服務）。
  - Android 17 需 `ACCESS_LOCAL_NETWORK` 執行期權限。
  - 手機與電腦同 Wi-Fi，或手機接 Doodle Labs BRK400 USB_DEV（USB Ethernet）經 radio 到 PC；Docker SITL 5760 留給控制端、5762 給手機第二連線。
  - USB_DEV 是 USB 網卡不是 USB serial，因此不會觸發 App 的 USB serial 權限；但飛控 MAVLink 必須由電腦/companion computer/序列轉 IP gateway 提供成 TCP endpoint（radio 本身不解析 MAVLink）。
- **TCP server**（電腦地面站直接控制手機）：
  - 手機監聽 `0.0.0.0:5760`，電腦可用 `adb forward tcp:5760 tcp:5760` 連線；走 radio 時 PC 可連手機 USB Ethernet IP `10.223.0.150:5760`（需同網段與區域網路權限）。
  - 支援 `MAV_CMD_IMAGE_START_CAPTURE (2000)`、`MAV_CMD_IMAGE_STOP_CAPTURE (2001)`、自訂狀態查詢 `31000`，回覆 `STATUSTEXT: CAP RUN=.. PRO=.. CAM=.. N=.. ERR=..`。
  - 手機在 port 5760 收到非相機 `HEARTBEAT` / `GLOBAL_POSITION_INT` 時也會更新 armed/高度與自動拍照判定。

### 目前限制
- **地面站 → 飛控 → 手機** 尚未完整打通：`MavlinkServer` 與 `StreamMavlinkParser` 已共用 `CommandHandler`，USB/TCP 飛控路徑現在也能解析 `COMMAND_LONG`（2000/2001/31000）並回 `COMMAND_ACK` / `STATUSTEXT`；但仍缺手機定期送 HEARTBEAT、飛控端 MAVLink routing/Lua 設定與地面站改連飛控的腳本。
- Samsung 原廠相機 UI 自動化依賴 One UI 的文字/控制項；系統相機 UI 改版可能需要調整 `CameraUiHelper`。
- 真 50MP 只存在 Samsung 原廠相機專業模式；Android 標準 Camera2 API 在 S24 Ultra 上通常只到約 12.5MP。
- 專業模式開啟 RAW 時單張 DNG 約 130～200MB；1 秒 1 張連續 15 分鐘約 135～180GB，容量、相機 RAW 處理速度與發熱都是限制，不保證 900 張全部入庫。
- App 更新 APK 後，Android 可能讓無障礙服務綁定失效；若「相機拍照」有權限但無法自動操作，到無障礙設定關閉再開啟 OceanSeg 無障礙服務一次。
- 背景開啟原廠相機需要「顯示在其他應用程式上層」權限（透明 1×1 overlay 取得 BALS 豁免）。
- 第一次安裝仍需手動授予權限；重開機解鎖後系統會自動重新綁定無障礙服務，不需手動開 App 畫面；若被系統 force-stop 則需要重新開啟 App 或重開無障礙服務。

---

## 文件導覽

- [`android/README.md`](android/README.md)：Android App 詳細架構、功能、權限、飛控整合與除錯
- [`pipeline/README.md`](pipeline/README.md)：圖片處理、標註、訓練、推論與模型匯出詳細說明
- [`ground_station/README.md`](ground_station/README.md)：地面站、模擬飛控、Docker SITL 測試與接線說明
- [`UserManual.md`](UserManual.md)：從抽幀到 Android 部署與飛控操作的完整手冊
- `android/app/src/main/python/ocean_app/`：Python 核心模組（MAVLink codec/stream/server、命令處理、飛控狀態機、容量管理、設定與模型門檻、DNG 預覽定位、結果檔案管理、日誌、HTTP 照片自動上傳）
- `android/app/src/main/java/com/ocean/segmentation/`：Android Java 外殼
- `android/app/src/main/cpp/yolo_obb_jni.cpp`：NCNN JNI 推論與旋轉框 NMS
