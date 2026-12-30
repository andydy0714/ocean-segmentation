# Android App（OceanSeg）

套件名稱：`com.ocean.segmentation`  
App 名稱：OceanSeg

本專案是海洋物件偵測 App：包含圖片本地 YOLO-OBB 推論、Camera2 自動拍照、Samsung 原廠相機 50MP 專業模式自動化，以及 MAVLink 飛控控制。

---

## 1. 版本與技術棧

| 項目 | 內容 |
|---|---|
| compileSdk / targetSdk | 37 |
| minSdk | 26 |
| Java compatibility | 17 |
| NDK | `28.2.13676358` |
| CMake | `3.22.1` |
| Python runtime | Chaquopy 17.2.0 / Python 3.12 |
| NCNN | CPU + Vulkan（裝置支援時） |
| USB serial | `com.github.mik3y:usb-serial-for-android:3.9.0` |
| UI | Android 原生 View、ViewPager2 1.1.0 |

---

## 2. 整體架構（方案 A）

Android 端分成三層：

```
┌─────────────────────────────────────────────────────────┐
│ Java 外殼（Activity / View / 權限 / Service / JNI）      │
│  MainActivity、CaptureAccessibilityService、             │
│  UsbSerialBridge、CameraUiHelper、Gateways...             │
├─────────────────────────────────────────────────────────┤
│ Python 核心（Chaquopy，ocean_app）                       │
│  flight_controller、mavlink_codec/stream/server、         │
│  command_handler、storage、settings、log                 │
├─────────────────────────────────────────────────────────┤
│ C++ NCNN JNI（yolo_obb_jni.cpp）                         │
│  nativeInit / nativeGate / nativeDetect                 │
└─────────────────────────────────────────────────────────┘
```

- **Java** 只保留 Android 外殼與 Android API：Activity/View、權限、無障礙服務、WakeLock、USB Host、通知、JNI 呼叫。
- **Python** 透過 Chaquopy 執行：
  - MAVLink v1/v2 封包編碼與解析
  - 飛控 armed/高度/延遲/降落/逾時/watchdog 狀態判定
  - 照片容量管理與 EXIF 正規化
  - SharedPreferences 設定讀寫（與 Java UI 共用）
- **C++ NCNN**：
  - 純海分類器 `ocean_gate_224`（MobileNetV3-Small，224×224，CPU）
  - 完整 OBB 模型 `full_1280`（YOLO11n-OBB，1280×1280，Vulkan）
  - 模型推論結果以 JSON 回傳 Java 繪製。

---

## 3. 原始碼結構

```text
android/
├─ app/
│  ├─ build.gradle.kts
│  └─ src/main/
│     ├─ AndroidManifest.xml
│     ├─ assets/ocean_gate_224/    純海分類器 NCNN 模型
│     ├─ assets/full_1280/         OBB 完整模型 NCNN 模型
│     ├─ cpp/
│     │  ├─ CMakeLists.txt
│     │  └─ yolo_obb_jni.cpp       NCNN JNI 推論/預處理/NMS
│     ├─ java/com/ocean/segmentation/
│     │  ├─ MainActivity.java              主畫面、選圖辨識流程、預覽、按鈕
│     │  ├─ OceanDetector.java             JNI NCNN 推論包裝（nativeInit/Gate/Detect）
│     │  ├─ ImageExifUtils.java            EXIF 解析、Orientation、Uri/JPEG/檔案解碼
│     │  ├─ OverlayRenderer.java           旋轉框/類別標籤繪製與物件數解析
│     │  ├─ RecognitionPipeline.java        三個辨識入口共用的儲存/清 JSON/自動上傳流程
│     │  ├─ StockPhotoRecognizer.java      原廠相機新照片的背景辨識流程
│     │  ├─ DngPreviewExtractor.java       DNG 預覽擷取 Java 薄 facade（TIFF 解析在 ocean_app/dng_preview.py）
│     │  ├─ PhotoUploadManager.java        上傳 Java 薄 facade（實際 HTTP 實作見 ocean_app/upload.py）
│     │  ├─ ModelSettingsActivity.java     模型設定：分類器門檻與五類別 OBB 門檻
│     │  ├─ OceanApp.java                  Application 啟動 Python runtime、前後台回呼
│     │  ├─ SettingsActivity.java          設定首頁
│     │  ├─ AutoRecognizeSettingsActivity.java 自動辨識設定
│     │  ├─ AutoCaptureSettingsActivity.java    Camera2 自動拍照設定
│     │  ├─ StockCameraSettingsActivity.java    原廠相機拍照設定
│     │  ├─ GalleryActivity.java           拍照圖庫 / 辨識結果圖庫
│     │  ├─ ViewerActivity.java            圖片檢視
│     │  ├─ ImagePagerAdapter.java         主頁/Viewer 圖片分頁
│     │  ├─ ZoomImageView.java             縮放/拖曳/雙擊
│     │  ├─ ResultStore.java               結果儲存 Java 薄 facade（檔名/清理/裁切在 ocean_app/result_store.py）
│     │  ├─ AppPreferences.java            設定 Java 薄 facade（實際讀寫在 ocean_app/settings.py）
│     │  ├─ ProModeController.java         原廠相機專業模式切換狀態機
│     │  ├─ AutoCaptureManager.java        Camera2 背景自動拍照
│     │  ├─ CaptureAccessibilityService.java 原廠相機自動化與飛控整合核心
│     │  ├─ ScreenWakeController.java      螢幕常亮 WakeLock 與熄屏重亮
│     │  ├─ OverlayController.java         1×1 透明 overlay（BALS 豁免）
│     │  ├─ CaptureNotificationController.java 拍照狀態/錯誤通知
│     │  ├─ FcTransportCoordinator.java    飛控 USB/TCP 傳輸啟動與設定解析
│     │  ├─ CameraUiHelper.java            原廠相機 UI 節點搜尋與點擊
│     │  ├─ UsbSerialBridge.java           USB Host serial 讀寫
│     │  ├─ UsbSerialTransport.java        USB serial 位元組傳輸介面
│     │  ├─ CaptureConfig.java             設定常數與 SettingsGateway 代理
│     │  ├─ SettingsGateway.java           設定 Gateway（封裝 Python settings）
│     │  ├─ MavlinkGateway.java            MAVLink/飛控 Gateway（含 USB transport）
│     │  ├─ PhotoStorageGateway.java       容量管理 Gateway（封裝 Python storage）
│     │  ├─ PyBridge.java                  Java → Python 低階橋接（僅 Gateway 使用）
│     │  ├─ MavlinkEvents.java             飛控開始/停止回呼介面
│     │  ├─ BootReceiver.java              開機廣播記錄
│     │  ├─ SessionLog.java                logcat + capture_log.txt
│     │  └─ UiUtil.java                    系統列 padding / 返回箭頭
│     └─ python/ocean_app/
│        ├─ __init__.py
│        ├─ main.py                 Python 啟動入口
│        ├─ mavlink_bridge.py       MAVLink 入口 facade（保留 Java 呼叫 API）
│        ├─ mavlink_codec.py        MAVLink 常數/CRC/pack_v1/frame parser
│        ├─ command_handler.py      共用 COMMAND_LONG 命令處理
│        ├─ mavlink_stream.py       USB/TCP StreamMavlinkParser
│        ├─ mavlink_server.py       手機 TCP 5760 server
│        ├─ flight_controller.py    飛控狀態機（可注入 clock/settings/logger）
│        ├─ storage.py              容量管理、DNG 尺寸解析、EXIF 正規化（單一來源）
│        ├─ upload.py               辨識結果自動上傳（HTTP POST/GET、佇列重試、位址驗證與日誌）
│        ├─ dng_preview.py           DNG/TIFF IFD/SubIFD 預覽 JPEG 位置與方向解析
│        ├─ result_store.py          結果檔名規則、列表、容量裁切、舊 JSON 清理、timing 讀寫
│        ├─ settings.py             兩個 SharedPreferences（含模型門檻）讀寫、預設值與驗證（單一來源）
│        └─ log.py                  SessionLog/logcat 共用日誌
├─ build.gradle.kts
├─ settings.gradle.kts
└─ gradlew.bat
```

---

## 4. Manifest 權限與元件

### 權限
- `CAMERA`：Camera2「自動拍照」與選圖。
- `MANAGE_EXTERNAL_STORAGE`：原廠相機 50MP 自動拍照、管理 `DCIM/Camera`、容量刪除。
- `INTERNET`：MAVLink TCP server/client 與辨識結果自動上傳（HTTP POST `/upload`、GET `/health`，預設 port 8000，可設定）。
- `ACCESS_LOCAL_NETWORK`：Android 17 連 wi-Fi/區域網路（SITL/地面站/radio）。
- `android:usesCleartextTraffic="true"`：允許 HTTP 明文連到地面站（預設 `http://10.223.0.10:8000`，可在設定修改 IP:port）。
- `KILL_BACKGROUND_PROCESSES`：停止拍照時關閉原廠相機背景程序。
- `POST_NOTIFICATIONS`：Foreground 拍照通知與錯誤通知。
- `WAKE_LOCK`：飛控心跳/拍照中保持螢幕常亮。
- `SYSTEM_ALERT_WINDOW`：1×1 透明懸浮視窗取得 BALS 背景開相機豁免。
- `RECEIVE_BOOT_COMPLETED`：`BootReceiver` 記錄開機事件。

### 元件
- `CaptureAccessibilityService`：`AccessibilityService`，`BIND_ACCESSIBILITY_SERVICE`，由系統管理綁定。
- `BootReceiver`：收到 `BOOT_COMPLETED` 時寫入 `SessionLog`；實際服務由系統在開機解鎖後自動重新綁定無障礙服務。
- Activity：`MainActivity`（launcher，exported），其餘設定/圖庫 Activity 都是非 exported。

---

## 5. 主要功能

### 5.1 手動選圖辨識
流程：
1. 主頁按「選擇圖片」開啟 Samsung 相簿或系統文件選擇器。
2. `onActivityResult()` 讀取 EXIF 與縮圖 / 解碼小圖。
3. 若「自動辨識」關閉：直接儲存縮圖預覽到 `prev_image`，不推論。
4. 若開啟：
   - 先以 EXIF 縮圖或 224 小圖跑 `OceanDetector.gate()` 純海分類（`ImageExifUtils` 處理 EXIF/解碼）。
   - 機率低於 `0.01` 視為純海，只顯示耗時與 0 個物件（仍保留預覽）。
   - 否則以長邊 1920 解碼（50MP 8160×6120 → `inSampleSize=4` → **2040×1530**）跑 `OceanDetector.detect()`，由 `OverlayRenderer` 畫旋轉框、顯示物件數與各階段耗時；模型輸入仍固定 letterbox 到 1280×1280，模型本身不變。
5. 結果存入 `prev_image`（主頁滑動歷史）；若開啟「自動辨識儲存」且偵測到物件，另存 `seg_image`。**畫框完成後 JSON 不保存並清除同名舊檔**。
6. 每張圖的耗時存在對應 `.timing` 檔，左右滑動預覽時上方狀態列同步顯示。
7. 若開啟「啟用自動上傳」，本次新產生的辨識結果圖（優先 `seg_image`，否則 `prev_image`）會經由 `PhotoUploadManager` 薄 facade 交給 Python `ocean_app/upload.py` 背景 POST 到 `http://<設定IP:port>/upload?name=<檔名>`（預設 `10.223.0.10:8000`），失敗重試 3 次；只傳圖片，不傳 JSON/timing。HTTP POST/GET、佇列、位址驗證與日誌都在 Python；每次嘗試上傳都會重新讀取目前設定，改位址後下一個請求立即套用。

儲存上限（`ResultStore`）：
- `seg_image`：超過 50GB 自動刪最舊。
- `auto_capture_image`：超過 150GB 自動刪最舊。
- `prev_image`：最多保留 50 張。

### 5.2 Camera2 自動拍照（「自動拍照」按鈕）
- 使用 `AutoCaptureManager`，背景 Camera2 無預覽自動拍照。
- 啟動時等待 AE/AF 收斂，支援固定焦距無限遠與 OIS；高快門時依 AE 曝光換算 ISO。
- 拍照設定存於 `AppPreferences`，由 `AutoCaptureSettingsActivity` 讀寫：
  - 自動拍照儲存開關
  - 拍照間隔（1/2/3/5/10/30/60 秒）
  - 拍照畫素：只保留實際接近 12MP / 50MP / 200MP 的 JPEG 尺寸（±25%）
  - 拍照快門：自動 / 1/1000 / 1/2000 / 1/4000 / 1/8000 秒
- 拍到的 JPEG 走篩選/完整推論流程，或依「自動辨識」設定只顯示原圖。

### 5.3 Samsung 原廠相機 50MP 自動化（「相機拍照」按鈕）
> S24 Ultra 的標準 Camera2 API 通常只提供約 12.5MP；真正 50MP 需靠 Samsung 原廠相機專業模式。

#### 必要權限
「相機拍照」按鈕需要：
1. **無障礙服務**：OceanSeg `CaptureAccessibilityService`。
2. **所有檔案存取權**。
3. 背景由飛控/MAVLink 觸發時另需：
   - **顯示在其他應用程式上層**（透明 overlay BALS 豁免）
   - **區域網路權限**（Android 17，Wi-Fi 連 SITL/地面站）
4. 通知權限（建議）：顯示「自動拍照中」與錯誤通知。

#### 自動化流程（`CaptureAccessibilityService`）
1. 無障礙服務 `onCreate()`：
   - 啟動 Python MAVLink TCP server（5760）
   - 啟動 `UsbSerialBridge`（USB serial）
   - 讀取 `files/fc_tcp.txt` 或 prefs `fc_tcp_host` / `fc_tcp_port`，必要時啟動 Python TCP client
   - 每 500ms 執行狀態輪詢 `statusPublisher`：
     - 讀取飛控心跳狀態，必要時刷新 WakeLock
     - 執行拍照 watchdog
     - 發布 MAVLink 狀態
     - 確保透明 overlay 存在
2. 按下「相機拍照」：
   - 若服務已存在，直接同步呼叫 `service.startCapture()`，避免 `startService` 非同步造成狀態不同步。
   - 開啟 Samsung 原廠相機（launch intent 或指定 `com.sec.android.app.camera/.Camera`）。
3. 拍照狀態機 `loopStep()` 每 200～500ms 執行：
   - 檢查 `running`、`stopped_by_user`、所有檔案權限、螢幕是否亮。
   - 相機不在前景：
     - 本 App 在前景：暫停等待，不搶相機。
     - 其他 App 在前景超過 5 秒且距上次啟動相機 >=5 秒：殺掉相機背景程序並重開。
   - 相機剛進前景先等 **700ms** UI 穩定。
   - 專業模式流程由 `ProModeController.ensure()` 處理：
     - Stage 0：找「更多」按鈕並點擊；若已在模式列表直接找「專業」。
     - Stage 1：等 **800ms** 後找「專業」並點擊。
     - Stage 3：等 **1200ms** 後驗證專業模式（ISO/EV/快門速度/白平衡/手動對焦/測光等控制項）。
     - Stage 2：已就緒，等 **1200ms** 後才開始按快門。
     - 每階段失敗會重試，最多 8 次後回傳 fatalMessage 讓 Service `fatalStop`。
   - 專業模式就緒後先檢查鏡頭：若是前置鏡頭（出現「切換至後置相機」）會自動切回後置；若主廣角 1x 鏡頭未 selected 也會自動點回 1x，避免拍到 3392×2544 等非 50MP 鏡頭畫面。
   - 接著檢查解析度：若文字為 `BACK_CAMERA_PRO_PICTURE_SIZE_NORMAL`（12MP，常見於相機重啟後），會點一下解析度按鈕切換成 `BACK_CAMERA_PRO_PICTURE_SIZE_HIGH`（50MP），確認 HIGH 前不按快門；連續 3 次仍無法切換才 fatalStop。
   - 超過 90 秒沒有成功照片且距上次重啟 >=10 秒：重啟相機（`restartCameraFresh`）。
   - 到拍照時間：
     - 先透過 `PhotoStorageGateway.prepareForCapture()` 呼叫 Python 容量管理；失敗則 `fatalStop`。
     - 找快門節點（優先常見 view id，再遞迴找拍照/快門標籤），用 `clickShutterNode()` 點擊。
     - 以點擊時間建立 `PendingCapture`，候選檔名為點擊時間 **±3 秒**的 `.jpg` / `.jpeg` / `.dng`。
4. 檔案追蹤 `pollPendingCaptures()`：
   - 每 400ms 在 worker 執行緒檢查候選檔案，大小 >300KB 且連續兩次穩定才視為寫入完成。
   - 點擊後 30 秒（`PENDING_PHOTO_TIMEOUT_MS`）仍未出現候選檔就視為相機忽略該次快門。
   - worker 檢查完切回主執行緒呼叫 `onPhotoSaved()`。
5. `onPhotoSaved()`：
   - `PhotoStorageGateway.readSize()` 讀寬高（Python 解析 DNG TIFF 標頭、JPEG 用 BitmapFactory）。
   - 非 50MP（40M～60M 像素）：刪除此檔、`wrongFormatCount++`；連續 3 次錯誤才 `fatalStop`，否則重新進專業模式。
   - 50MP：透過 `PhotoStorageGateway` 正規化 EXIF（DNG 跳過不改 EXIF）、登記容量清單、`capture_count++`、更新通知與 log `capture OK #N`。
   - 若開啟「自動辨識」，交由獨立背景執行緒 `StockPhotoRecognizer.processFile()` 走與選圖/自動拍照相同的流程（224 分類 → 1920 長邊完整推論 → 畫框 → 存 `prev_image`/`seg_image` → 必要時自動上傳）。DNG 先用 `DngPreviewExtractor` 擷取 IFD0/SubIFD 內嵌 JPEG 預覽再辨識；找不到可用預覽時 log 記錄並跳過（不影響原 DNG 保存）。
6. 停止拍照：
   - 設定 `running=false`、`stopped_by_user=true`、`last_error`、取消通知、移除主執行緒 callback。
   - 先按 Back 離開相機（若相機在前景），等待約 600ms 後 `killBackgroundProcesses("com.sec.android.app.camera")`，不使用 force-stop，避免重置專業模式參數。
   - App 最近工作划掉 `onTaskRemoved()` 只停止拍照，不呼叫 `stopSelf()`，保留服務與 MAVLink 待命。
7. 背景/待命：
   - 透明 1×1 `TYPE_APPLICATION_OVERLAY` view（`FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE | FLAG_LAYOUT_NO_LIMITS`）用於 BALS 背景開相機豁免。
   - `BootReceiver` 記錄開機；無障礙服務由系統在解鎖後自動重新綁定。

#### 容量管理（Python `storage.py`）
- `MAX_MEDIA_BYTES = 190GiB`
- `MIN_FREE_BYTES = 5GiB`
- 拍照前若本服務追蹤的照片總量 >190GiB 或手機剩餘空間 <5GiB：
  - 從追蹤清單中排除最新 3 張與 30 秒內修改的檔案
  - 隨機挑一張刪除
  - 最多嘗試 30 次
- 只管理 `captured_files` 內的照片；使用者手動拍的其他照片不在內。
- 缺點：若相機延遲太久導致照片未被配對到，不會加入追蹤清單，也不會被此規則刪除。

#### DNG 支援
- Samsung 專業模式開啟 RAW 時，照片為 `.dng`（8160×6120，實測約 130～200MB）。
- 終端支援 `.jpg`、`.jpeg`、`.dng` 候選檔。
- `storage.read_size()` 對 DNG 讀取 TIFF IFD 的 ImageWidth/ImageLength。
- DNG 不做 EXIF Orientation 改寫，避免破壞 RAW；JPEG 才做橫向 EXIF 正規化。

#### 螢幕常亮與 watchdog
- `statusPublisher` 每 500ms：
  - 若 Python `fc_heartbeat_active()` 為 true 或 `running` 為 true：
    - 持有 `SCREEN_BRIGHT_WAKE_LOCK | ACQUIRE_CAUSES_WAKEUP`，timeout 15 秒並持續刷新。
    - 收到飛控心跳就立即保持螢幕常亮，不等到按快門。
  - 若沒有飛控心跳且未拍照：釋放 WakeLock。
- `runCaptureWatchdog()`：
  - 飛控已解鎖且延遲已到（Python `fc_capture_watchdog_needed()`），但 `!running` 且非手動停止：每 3 秒呼叫 `startCaptureFromTrigger("watchdog")` 強制補啟動。
  - 拍照中若狀態機超過 4 秒沒有執行：重新 `scheduleLoop(0)`。
  - `scheduleLoop` 的 `loopStep()` 例外會被捕捉並記錄 `loopStep exception`，避免迴圈卡死。
- 飛控觸發開相機時先等螢幕 `isInteractive()`（每 400ms 重試，最多 20 次）再開原廠相機。

### 5.4 MAVLink／飛控整合

#### 飛控狀態機（Python `flight_controller.py`）
| 事件/條件 | 行為 |
|---|---|
| `armed=true`（解鎖電機） | 視為任務開始，開始計時（不看高度；arm-only 也可測試） |
| 延遲時間到（解鎖後） | 觸發 `onCaptureStart("FC takeoff delay")` 自動拍照 |
| 高度曾 >=1m | 設 `has_flown=true`，僅用來允許之後低高度提前判定降落 |
| `armed=false` 持續 1 秒 | 判定降落/上鎖，觸發 `onCaptureStop("FC landed")` |
| 飛過後高度 <=0.5m 持續 1 秒 | 判定降落，停止拍照 |
| 飛控遙測 >5 秒沒收到 | 若正在拍照，觸發停止（`FC telemetry timeout`） |
| 實際飛過後落地但仍 armed | `waiting_disarm=true`，需先 disarm 才接受下一趟任務 |
| 手動停止後同一趟飛行 | `auto_started=true`，不會自動再開始，等重新解鎖 |

- 飛控延遲設定存於 SharedPreferences `takeoff_auto_start_delay_ms`，選項：1 秒 / 10 秒 / 1 / 5 / 10 / 20 / 30 分鐘（預設 10000ms）。
- `FlightController` 以 `MavlinkServer` 的 `_tick_loop()` 每 0.1 秒呼叫 `tick()`。

#### MAVLink 傳輸
1. **TCP server（手機監聽 0.0.0.0:5760）**
   - 供電腦地面站 / 模擬飛控直接連線（可經 `adb forward tcp:5760 tcp:5760`；走 radio 時 PC 連手機 USB Ethernet IP `10.223.0.150:5760`）。
   - 收到非相機 `HEARTBEAT`／`GLOBAL_POSITION_INT` 時也會更新 `FlightController` 的 armed/高度與自動拍照判定。
   - 支援每個 client 一個執行緒，送 `HEARTBEAT`（MAV_TYPE_CAMERA）與 `STATUSTEXT` 狀態。
   - 接收命令：
     - `MAV_CMD_IMAGE_START_CAPTURE (2000)` → ACK + 觸發拍照
     - `MAV_CMD_IMAGE_STOP_CAPTURE (2001)` → ACK + 停止拍照
     - 自訂 `31000` → ACK + 狀態查詢
   - 狀態文字格式：
     ```text
     CAP RUN=0/1 PRO=0..3 CAM=0/1 N=張數 ERR=0/1
     ```
2. **TCP client（連飛控 / SITL / USB_DEV radio 路徑）**
   - 目標來源：App 私有目錄 `files/fc_tcp.txt`（內容 `host:port` 或 `host`），否則 prefs `fc_tcp_host` / `fc_tcp_port`；模擬器若沒設定會自動用 `10.0.2.2:5760`。目前無 UI，需 adb/預寫檔，改完重啟無障礙服務。
   - 使用 `StreamMavlinkParser` 解析 v1/v2 MAVLink。
   - 收到飛控 heartbeat 後送出 `REQUEST_DATA_STREAM`（4Hz）。
   - 解析 `HEARTBEAT`、`GLOBAL_POSITION_INT.relative_alt`（`VFR_HUD` AMSL 忽略）、`COMMAND_LONG`；與 `CommandHandler` 共用，會回 `COMMAND_ACK` / `STATUSTEXT`。目前尚未定期送 HEARTBEAT 給飛控。
   - 手機接 Doodle Labs BRK400 USB_DEV 時走 USB Ethernet → radio → Mesh；只要 PC/companion computer/序列轉 IP gateway 提供 TCP MAVLink endpoint（例如 `10.223.0.10:5762`），即可用同一路徑讀 heartbeat/armed。
   - Android 17 需 `ACCESS_LOCAL_NETWORK` 權限；USB_DEV 是 USB 網卡，不會觸發 USB serial 權限對話框。
3. **USB Host serial（真飛控）**
   - `UsbSerialBridge` 註冊 USB 廣播，使用 `UsbSerialProber.getDefaultProber()` 探測 CDC ACM / FTDI / CP2102 / CH340 等。
   - USB_DEV（USB Ethernet）不會被當成 USB serial，log 會顯示 `USB serial: no supported device`，這是正常現象；走網路請用 TCP client。
   - 第一次接上 USB serial 需允許 USB 權限。
   - baud 由 `SettingsGateway` 讀取 `fc_serial_baud`，預設 `57600`。
   - 讀到 bytes 轉 hex → `MavlinkGateway.feedHex()` → Python `StreamMavlinkParser("usb-serial")`。
   - Python TX bytes 轉 hex → `MavlinkGateway.takeTxHex()` → USB 寫回。
   - `StreamMavlinkParser` 與 `MavlinkServer` 共用 `CommandHandler`，USB/TCP 飛控路徑現在也會處理 `COMMAND_LONG` 並回 `COMMAND_ACK` / `STATUSTEXT`。
   - 飛控接線：TX↔RX、RX↔TX、GND↔GND；USB-to-UART 用 3.3V 邏輯，通常不接 VCC。

#### 目前 GCS → 飛控 → 手機 狀態
- `StreamMavlinkParser` 與 `MavlinkServer` 已共用 `CommandHandler`，可解析 `COMMAND_LONG`（2000/2001/31000）並透過 TX 回 `COMMAND_ACK` / `STATUSTEXT`。
- 尚未完成：
  - 手機以相機 component 身分（如 sysid/comp 100）定期送 HEARTBEAT 給飛控
  - 飛控韌體是否會把地面站命令轉發到手機所接的 TELEM/USB 埠（需 FC routing/Lua 設定確認）
  - 地面站腳本改連飛控並指定 target component
- 詳細缺口見 `ground_station/README.md`。

---

## 6. 設定頁與 UI

### 主頁
- 上方：預覽區圖庫（`prev_image`）、Camera2圖庫（`auto_capture_image`）、辨識結果（`seg_image`）、設定。
- 主預覽：ViewPager2，左右滑動切換 `prev_image` 歷史，可直接縮放/拖曳/雙擊。
- 底部按鈕：選擇圖片、Camera2拍照、相機拍照。
- 上傳 metadata：拍照時間（EXIF DateTimeOriginal / 檔案時間）與經緯度（EXIF GPS，無則手機 last known location）透過 HTTP headers `X-Photo-Time`/`X-Photo-Lat`/`X-Photo-Lon` 一併上傳；Manifest 新增位置權限，開 App 時與區域網路權限一起請求。
- 狀態列：顯示目前圖片耗時/物件數或操作提示。

### 設定儲存分層
- **Python `settings.py`（單一來源）**：同時管理兩個 SharedPreferences：
  - `auto_capture_50mp_prefs`：原廠相機拍照與飛控設定（interval、延遲、running、stopped_by_user、capture_count、last_error、captured_files、fc_tcp_host/port、fc_serial_baud 等），Java 透過 `SettingsGateway` 存取。
  - `ocean_seg_prefs`：auto_recognize、auto_save、auto_upload、upload_server、auto_capture_save、capture_interval_sec、capture_width/height、capture_shutter_ns、gate_threshold、class_threshold_fish/boat/bird/net/other；`AppPreferences.java` 只是呼叫 `PyBridge` 的薄 facade。
- **`ResultStore.java`**：只保留 Bitmap JPEG 寫檔薄 facade；目錄遷移、檔名規則、列表排序、舊 JSON 清理、timing 讀寫與容量裁切在 Python `ocean_app/result_store.py`。
- **`DngPreviewExtractor.java`**：只依 Python `ocean_app/dng_preview.py` 回傳的 offset/length 讀出 JPEG bytes；IFD/SubIFD 解析在 Python。

### 設定 → 模型設定（第一個）
- 分類模型門檻：純海分類器 `ocean_gate_224` 的「有物件」機率門檻，預設 `0.01`；低於此值視為純海、跳過完整推論。
- 辨識模型門檻：YOLO OBB 五類別可信度門檻（fish/boat/bird/other 預設 `0.5`、net 預設 `0.35`），由 JNI `nativeSetClassThresholds` 動態套用。
- 輸入範圍 0～1；非數字、超出範圍或空值不接受並恢復上一個已儲存值；有效輸入失焦／Done 或離開頁面時存入 Python `settings.py`。
- Java 端 `AppPreferences` 與 `OceanDetector` 啟動/設定變更時讀取 Python 設定並套用門檻。

### 設定 → 自動辨識設定
- 自動辨識：開啟/關閉（關閉時三個入口都只存原圖預覽，不跑模型；相機拍照也只保存原圖）。
- 自動辨識儲存：辨識到物件時是否自動存 `seg_image`（不再存 JSON）。
- 啟用自動上傳（預設關）：開啟後三個入口的新辨識結果圖都會嘗試上傳到設定頁的伺服器位址 `http://<IP:port>/upload`（預設 `10.223.0.10:8000`），對應電腦端 `ground_station/photo_upload_server.py`（可用 `--port` 指定 port），檔案存到 `ground_station/uploads/`。上傳佇列與 HTTP 請求由 Python `ocean_app/upload.py` 實作，不限制圖片格式（含 DNG），但略過 `.json`、`.timing`、`.part`。
- 上傳伺服器位址：分成 **IP** 與 **port** 兩個輸入欄，中間冒號固定不可修改；按「儲存位址」驗證（兩欄都留空恢復預設），或按「測試連線」先儲存再送 `GET /health` 確認連線；格式錯誤會顯示紅字且不覆蓋舊設定。

### 設定 → 自動拍照設定（Camera2）
- 自動拍照儲存
- 拍照間隔：1/2/3/5/10/30/60 秒
- 拍照畫素：12MP / 50MP / 200MP（僅列出實際支援的 JPEG 尺寸）
- 拍照快門：自動 / 1/1000 / 1/2000 / 1/4000 / 1/8000 秒

### 設定 → 相機拍照設定（原廠相機 50MP）
- 拍照間隔：1/2/3/5/10/30/60 秒
- 解鎖電機之後多久開始拍照：1 秒 / 10 秒 / 1 / 5 / 10 / 20 / 30 分鐘
- 提示文字說明：armed=true 即開始計時、不要求高度 1m；飛過後高度 <=0.5m 或上鎖 1 秒停止。

---

## 7. 建置與安裝

### 需求
- Android Studio（含 JBR）
- Android SDK platform 37、build-tools
- NDK `28.2.13676358`
- CMake `3.22.1`
- `android/local.properties` 指向本機 SDK

### 建置
```powershell
cd android
.\gradlew.bat assembleDebug
```

APK（通用 APK，含 arm64-v8a 與 x86_64，內嵌 Chaquopy Python runtime）：

```text
android\app\build\outputs\apk\debug\app-debug.apk
```

### 安裝
```powershell
adb install -r android\app\build\outputs\apk\debug\app-debug.apk
```

### 更新 APK 後
Android 可能讓無障礙服務綁定失效，若「相機拍照」無法自動操作，到：
- 設定 → 協助工具 → 已安裝的應用程式 → OceanSeg → 關閉再開啟
- 或開一次 OceanSeg App。

---

## 8. 除錯與日誌

### logcat
```powershell
adb logcat -s AutoCapture50MP OceanSegPy OceanSeg
```

常用 tag：
- `AutoCapture50MP`：無障礙服務、拍照流程、MAVLink、飛控事件、原廠相機背景辨識與上傳
- `OceanSegPy`：Python runtime 與 PyBridge 錯誤
- `OceanSeg`：NCNN 推論、分類器、Camera2
- `OceanSegUpload`：Python 辨識結果自動上傳（`ocean_app/upload.py`，HTTP POST `/upload`、GET `/health`）

### capture_log.txt
無障礙服務/飛控相關 log 會同時寫入：

```text
/sdcard/Android/data/com.ocean.segmentation/files/capture_log.txt
```

讀取：
```powershell
adb shell tail -n 200 /sdcard/Android/data/com.ocean.segmentation/files/capture_log.txt
```

常見 log：
```text
MAVLink TCP listening on 5760 (Python)
USB serial: no supported device
USB serial connected vid=... pid=... baud=...
FC TCP client connected 192.168.68.60:5762
screen wake lock ON (FC heartbeat or capturing)
FC armed/takeoff detected armed=True alt=... autoStartDelayMs=...
FC takeoff delay elapsed -> auto start capture
pro mode: clicked 更多 ...
pro mode: clicked 專業 ...
pro mode: verified -> ready
click #1 expected=YYYYMMDD_HHMMSS pending=1
capture OK #1 path=... dims=8160x6120 elapsed=...ms
stock recognition queued path=...
stock-camera recognition OK path=... gate=... size=2040x1530 objects=... 耗時:...，上傳中 upload=...
upload queued name=seg_...jpg size=... server=10.223.0.10:8000
upload OK name=seg_...jpg size=... attempt=1 server=10.223.0.10:8000 elapsed_ms=...
health test server=10.223.0.10:8000 elapsed_ms=... result=連線正常...
FC landed/disarmed -> stop capture
WATCHDOG: FC capture expected but not running -> force start
```

### 讀取 SharedPreferences（debug 版）
```powershell
adb shell run-as com.ocean.segmentation cat shared_prefs/auto_capture_50mp_prefs.xml
```

常用 key：
- `interval_ms`：拍照間隔
- `takeoff_auto_start_delay_ms`：解鎖後延遲
- `running`、`stopped_by_user`、`capture_count`、`last_error`
- `captured_files_py`：Python 容量管理追蹤清單（JSON）
- `fc_serial_baud`：USB serial baud（預設 57600）
- `fc_tcp_host` / `fc_tcp_port`：TCP client 飛控位址

---

## 9. 已知限制與注意事項

1. **無障礙/原廠相機 UI 依賴性**
   - 透過無障礙節點文字/ID 找「更多」、「專業」、快門；One UI 相機改版可能需更新 `CameraUiHelper`。
   - 點擊使用節點中心座標 gesture，避免點到過大容器或相鄰按鈕。
2. **50MP 只在原廠相機專業模式**
   - 標準 Camera2 API 在 S24 Ultra 通常拿不到真 50MP；Camera2「自動拍照」主要是 12MP 路徑。
   - 專業模式 RAW 開啟時會輸出 DNG（8160×6120，130～200MB/張）；若需要 JPG，可在專業模式設定關閉 RAW（若系統支援）。
   - DNG 辨識依賴檔案內嵌 JPEG 預覽（IFD0/SubIFD）；若該 DNG 沒有可用預覽，會跳過辨識並在 log 註記，但仍保留原 DNG 與容量管理。若需要完整 50MP 畫框輸出，建議專業模式關閉 RAW 使用 50MP JPG，或確認 DNG 預覽尺寸足夠。
3. **自動上傳**
   - 手機需連上可達 PC（預設 `10.223.0.10`）的網路（Wi-Fi 或 USB Ethernet → Doodle Labs radio），PC 需手動執行 `ground_station/photo_upload_server.py`（預設監聽 8000，可用 `--port` 修改，App 設定以 IP、port 兩欄填寫相同位址）；Android 17 需允許「區域網路」權限。
   - 沒有 radio 時可用同一 Wi-Fi 區網：手機 Wi-Fi IP 與 PC 區網 IP 同網段，App 上傳伺服器改成 PC 的 Wi-Fi IP:8000 即可測試完整 GET/POST；若用 USB 連 PC 不想改 Wi-Fi，可用 `adb reverse tcp:8000 tcp:8000`，App 位址暫填 `127.0.0.1:8000`（測完改回 `10.223.0.10:8000`）。
   - 上傳佇列為 App 行程內背景執行緒；若 App 程序被系統殺掉，尚未完成的佇列不會續傳。
   - 自動上傳只傳辨識結果圖片，不上傳 JSON、`.timing` 或原始 DNG（除非日後把 DNG 加入上傳佇列；伺服器已支援任意格式與單檔 512MB）。
4. **1 秒 RAW 50MP 長時間拍攝**
   - 單張 DNG 處理/寫入可能需數秒；相機忙碌時會忽略或排隊點擊，App 不會崩潰但實際張數可能少於點擊數。
   - 1 秒 × 15 分鐘 = 900 張，約 135～180GB；發熱、相機 RAW 緩衝與寫入速度都是瓶頸，不保證全部成功。
   - 延遲太久的 DNG 若超出 ±3 秒候選範圍或 30 秒 pending，可能不會被 App 配對與管理。
5. **190GB 容量規則追蹤範圍**
   - 只計算 App 追蹤清單內的照片；手動拍攝或未配對到的檔案不列入。
   - 規則為 >190GiB 或剩餘 <5GiB 時，排除最新 3 張與 30 秒內檔案後隨機刪舊檔。
6. **手動拍照與飛控停止的衝突**
   - 手動開始「相機拍照」後，如果飛控解鎖再上鎖/落地，飛控的 stop 事件會把目前拍照停掉。
   - 若手動開始時飛控心跳在線，之後心跳中斷超過 5 秒也會停掉。
   - 目前尚未區分 manual/FC 拍照來源；需要時可再加 owner 欄位。
7. **背景啟動限制**
   - 飛控/MAVLink 從背景觸發開相機，需要「顯示在其他應用程式上層」；未開啟時可能被 Android 攔截。
   - 首次安裝/重開機需解鎖；若 App 被 force-stop，需要重開 App 或重開無障礙服務。
8. **GCS → 飛控 → 手機尚未完成**
   - 目前 USB/TCP 飛控 parser 只解析遙測，不處理飛控轉發的 `COMMAND_LONG`；詳見 `ground_station/README.md` 與 root `README.md`。
9. **USB serial baud**
   - 目前沒有 baud UI，預設 57600；若飛控 USB CDC/ TELEM 使用 115200，需要修改 prefs `fc_serial_baud` 或後續加設定頁。

---

## 10. 測試紀錄

- Android emulator（API 37, x86_64）功能測試。
- Galaxy S24 Ultra（Android 17 / One UI 8.5）實機：
  - Samsung 原廠相機「更多」→「專業」→ 驗證 → 50MP DNG 拍照。
  - 停止按鈕即時更新狀態。
  - 螢幕 WakeLock：飛控心跳在線或拍照中保持 Awake（`mHoldingDisplaySuspendBlocker=true`）。
  - Docker SITL（Wi-Fi TCP client）：
    - 解鎖後 10 秒自動開始拍照
    - 背景（桌面 launcher 前景）自動開 Samsung 相機、進專業模式、拍照成功 8160×6120
    - RTL 著陸/上鎖後停止
  - Docker SITL 一鍵腳本已實測完整流程。

相關文件：
- 根目錄 [`README.md`](../README.md)
- [`pipeline/README.md`](../pipeline/README.md)
- [`ground_station/README.md`](../ground_station/README.md)
- [`UserManual.md`](../UserManual.md)
