# ground_station：地面站／飛控 pymavlink 通訊

此資料夾專門放電腦端（地面站）與手機、之後與飛控透過 pymavlink 溝通的程式，不再把 MAVLink 測試腳本放在專案根目錄。

## 目前內容

- `ground_station_camera_control.py`：透過 USB ADB forward 的 MAVLink TCP 連線控制手機「相機拍照」開始 / 停止 / 查狀態。
- `simulated_flight_controller.py`：電腦模擬飛控（HEARTBEAT / VFR_HUD / GLOBAL_POSITION_INT），模擬起飛 → 5m 飛行 → 降落，手機在解鎖電機後依延遲設定（預設 10 秒）自動開始拍照、降落或上鎖後停止。

## 使用方式

手機用 USB 連電腦並開啟 USB 偵錯，手機已開啟 OceanSeg 無障礙服務與所有檔案存取權：

```powershell
adb forward tcp:5760 tcp:5760
.\.venv\Scripts\python.exe ground_station\ground_station_camera_control.py start
.\.venv\Scripts\python.exe ground_station\ground_station_camera_control.py status
.\.venv\Scripts\python.exe ground_station\ground_station_camera_control.py stop
```

連線資訊：

- 手機 MAVLink TCP port：`5760`（需先 `adb forward tcp:5760 tcp:5760`，USB 重插後要重跑）
- 手機 system id：`1`，component id：`100`（MAV_COMP_ID_CAMERA）
- 開始：`MAV_CMD_IMAGE_START_CAPTURE (2000)`
- 停止：`MAV_CMD_IMAGE_STOP_CAPTURE (2001)`
- 狀態查詢：自訂 command `31000`，手機以 `STATUSTEXT` 回覆：
  `CAP RUN=1 PRO=2 CAM=1 N=12 ERR=0`

## 之後飛控／地面站功能預計放這裡

- 與飛控連線（USB serial / UART / UDP）
- 地面站指令橋接（地面站 → 飛控 → 手機）
- 飛行狀態讀取（高度、速度、GPS）與條件觸發拍照

核心檔案如下：

Python MAVLink 核心

- android/app/src/main/python/ocean_app/mavlink_bridge.py
  - MAVLink v1/v2 封包解析與編碼
  - MavlinkServer：手機 TCP 5760 server（電腦模擬飛控/地面站用）
  - StreamMavlinkParser：USB serial 與 TCP client 共用的串流解析器
  - 接收 HEARTBEAT、GLOBAL_POSITION_INT、COMMAND_LONG
  - 判斷 armed、相對高度 relative_alt
  - 收到飛控 heartbeat 後送 REQUEST_DATA_STREAM
  - 回 HEARTBEAT、COMMAND_ACK、STATUSTEXT
  - start_fc_tcp_client()：連 SITL / 網路飛控
  - usb_feed_hex() / usb_take_tx_hex()：給 USB serial 的 bytes 進出口
- android/app/src/main/python/ocean_app/flight_controller.py
  - 飛控狀態機：
    - armed=true 解鎖電機 → 開始飛行計時
    - 經過「解鎖電機之後多久開始拍照」設定 → 自動開始拍照（armed 即開始計時，不看高度）
    - armed=false 上鎖，或飛過後高度 ≤ 0.5m → 停止拍照
    - 5 秒沒收到飛控 MAVLink 訊息 → 自動停止拍照
  - 控制 onCaptureStart / onCaptureStop callback
- android/app/src/main/python/ocean_app/settings.py
  - 讀寫拍照間隔、解鎖電機後延遲、設定值，供飛行控制使用

Java Android 外殼 / 傳輸層

- android/app/src/main/java/com/ocean/segmentation/UsbSerialBridge.java
  - USB OTG 接真飛控的 USB CDC / USB-to-UART 轉接器
  - USB 權限請求、開啟序列埠（預設 baud 57600，可用 fc_serial_baud 設定）
  - 讀取 bytes → 轉 hex → 交給 Python usb_feed_hex()
  - Python 要送出的 TX bytes → 透過 USB 寫回飛控
- android/app/src/main/java/com/ocean/segmentation/CaptureAccessibilityService.java
  - 啟動 Python MAVLink server
  - 啟動 UsbSerialBridge
  - 設定 FC TCP client（模擬器自動 10.0.2.2:5760，或 files/fc_tcp.txt / fc_tcp_host prefs）
  - 收到 Python 的 onCaptureStart / onCaptureStop 後控制拍照開始/停止
  - 定期把目前狀態 publish 給 Python MAVLink server
- android/app/src/main/java/com/ocean/segmentation/PyBridge.java
  - Java → Python 的橋接方法：
    - startMavlink / stopMavlink
    - startFcTcpClient / stopFcTcpClient
    - usbSerialFeedHex / usbSerialTakeTxHex
    - publishMavlinkStatus / setCaptureRunning
- android/app/src/main/java/com/ocean/segmentation/MavlinkEvents.java
  - Python 飛控控制器回呼 Java 的介面：onCaptureStart(String reason)、onCaptureStop(String reason)
- android/app/src/main/java/com/ocean/segmentation/CaptureConfig.java
  - 設定常數與 Python settings 的薄代理（拍照間隔、起飛延遲等）

測試 / 模擬工具（不是真飛控主路徑）

- ground_station/ground_station_camera_control.py：電腦用 pymavlink 控制手機 start/stop/status
- ground_station/simulated_flight_controller.py：電腦模擬飛控送 HEARTBEAT/高度
- ground_station/README.md：使用說明與連線方式

實際資料流

真飛控 USB/UART
  → UsbSerialBridge.java（USB Host serial 讀寫）
  → PyBridge.usbSerialFeedHex()
  → ocean_app/mavlink_bridge.py StreamMavlinkParser
  → ocean_app/flight_controller.py 判定 armed / 高度 / 延遲
  → MavlinkEvents.onCaptureStart / onCaptureStop
  → CaptureAccessibilityService 開始 / 停止「相機拍照」

## 不用 adb forward 的 Docker SITL 測試（Android 17 區域網路）

- 手機與電腦連同一個 Wi-Fi；Docker SITL 已將 TCP 5760/5762 映射到主機 0.0.0.0。
- Android 17 需要 `android.permission.ACCESS_LOCAL_NETWORK` 執行期權限（App 首次開啟會要求，已在 Manifest 宣告）。
- 在手機 App 私有目錄放 `files/fc_tcp.txt`，內容為 `電腦區網IP:5762`（5762 給手機當第二連線，5760 留給電腦控制端）。
- 手機 App 會用 TCP client 連上 SITL，收到 HEARTBEAT / GLOBAL_POSITION_INT 後：
  - 心跳在線時保持螢幕常亮（WakeLock）
  - armed 解鎖後依「起飛延遲」設定自動開 Samsung 原廠相機進入專業模式並拍照
  - RTL 著陸（高度 <= 0.5m）或 disarm 後停止拍照
  - 若延遲到了但拍照沒有啟動，watchdog 每 3 秒檢查並強制補啟動

## 一鍵 Docker SITL 測試腳本

在專案根目錄手動執行（會自動啟用/還原手機設定，測試後移除 fc_tcp.txt）：

```powershell
# 完整起飛流程（重啟 Docker SITL、等待 EKF、GUIDED、解鎖、起飛 3m、等待、RTL）
.venv\Scripts\python.exe ground_station\docker_sitl_flight_test.py

# 只解鎖電機不起飛（arm-only 模式）
.venv\Scripts\python.exe ground_station\docker_sitl_flight_test.py --arm-only

# SITL 已是乾淨狀態，不重啟 Docker；指定電腦 IP 與保持秒數
.venv\Scripts\python.exe ground_station\docker_sitl_flight_test.py --no-reset --pc-ip 192.168.68.60 --hold 30
```

選項：`--alt` 起飛高度、`--phone-port` 手機連線埠（預設 5762）、`--device` 指定 adb 裝置、`--skip-phone` 不透過 adb 設定手機、`--keep-phone-config` 測試後保留手機設定。
手機起飛延遲設定會自動讀取並把保持時間延長到「延遲 + 20 秒」。

