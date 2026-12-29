# ground_station：地面站、模擬飛控與 Docker SITL 測試

此資料夾放電腦端（地面站 / 模擬飛控）與手機、飛控透過 MAVLink（pymavlink）溝通的程式。

---

## 1. 內容一覽

| 檔案 | 用途 |
|---|---|
| `ground_station_camera_control.py` | 透過 `adb forward tcp:5760 tcp:5760` 連手機 TCP server，直接控制手機「相機拍照」開始/停止/查狀態 |
| `simulated_flight_controller.py` | 透過 TCP 5760 模擬飛控送 MAVLink `HEARTBEAT`、`VFR_HUD`、`GLOBAL_POSITION_INT`，模擬起飛→盤旋→降落→上鎖 |
| `docker_sitl_flight_test.py` | 使用 Docker ArduPilot SITL 完整模擬真實飛控的主程式與 CLI（Wi-Fi TCP client，不需 adb forward） |
| `sitl_common.py` | Docker SITL 測試共用常數、subprocess 與 Docker 容器控制 |
| `sitl_phone.py` | adb 手機設定、無障礙服務重啟與 capture_log 輪詢 |
| `sitl_mavlink.py` | MAVLink 控制端操作（EKF/GUIDED/解鎖/起飛/RTL/上鎖） |
| `photo_upload_server.py` | 接收手機 App 自動上傳的辨識結果圖片（HTTP POST，預設 port 8000，可用 `--port` 修改，存到 `uploads/`） |
| `README.md` | 本文件 |

電腦端依賴：
```powershell
pip install pymavlink
```

---

## 2. MAVLink 協定與資料流

### 手機端身分
- TCP server：手機監聽 `0.0.0.0:5760`
- System ID：`1`，Component ID：`100`（`MAV_COMP_ID_CAMERA`）
- 手機送出 `HEARTBEAT`（`MAV_TYPE_CAMERA=30`）與 `STATUSTEXT` 狀態
- 支援 MAVLink v1/v2 封包解析

### 命令
| 用途 | MAVLink |
|---|---|
| 開始拍照 | `MAV_CMD_IMAGE_START_CAPTURE`（command `2000`） |
| 停止拍照 | `MAV_CMD_IMAGE_STOP_CAPTURE`（command `2001`） |
| 查狀態 | 自訂 command `31000` |
| 回覆結果 | `COMMAND_ACK`（result=0 表示接受） |
| 狀態回報 | `STATUSTEXT`：`CAP RUN=0/1 PRO=0..3 CAM=0/1 N=張數 ERR=0/1` |

`target_component` 接受 `0`（廣播）或 `100`（手機相機）。

### 真飛控路徑（目前）
```text
真飛控 USB / TELEM UART
  → UsbSerialBridge.java（USB Host serial 讀寫）
  → MavlinkGateway.feedHex()
  → ocean_app/mavlink_stream.py StreamMavlinkParser
  → ocean_app/command_handler.py 處理 COMMAND_LONG
  → ocean_app/flight_controller.py 判定 armed / 高度 / 延遲
  → MavlinkEvents.onCaptureStart / onCaptureStop
  → CaptureAccessibilityService 開始 / 停止「相機拍照」
```

飛控規則：
- `armed=true` 解鎖電機即開始計時，不要求高度。
- 經過「解鎖電機之後多久開始拍照」設定（1 秒、10 秒、1/5/10/20/30 分鐘）後自動開始拍照。
- 實際飛過（高度曾達 1m）後降到 `<=0.5m` 持續 1 秒，或 `armed=false` 上鎖持續 1 秒 → 停止拍照。
- 飛控訊息超過 5 秒未收到 → 若正在拍照會停止。
- 飛控心跳在線時手機保持螢幕常亮（WakeLock）。
- 飛控 watchdog：延遲已到但拍照未啟動，每 3 秒強制補啟動（手動停止除外）。

### 目前 GCS → 飛控 → 手機 狀態
- 已重構：`StreamMavlinkParser`（USB/TCP）與 `MavlinkServer` 共用 `CommandHandler`，現在都能解析 `COMMAND_LONG`（2000/2001/31000）並透過各自 TX 佇列回 `COMMAND_ACK` / `STATUSTEXT`。
- 已支援：`HEARTBEAT`、`GLOBAL_POSITION_INT`（相對高度）、`VFR_HUD`（忽略 AMSL）、`COMMAND_LONG`（拍照命令）。
- 網路傳輸：Wi-Fi 或 USB_DEV（USB Ethernet）經 Doodle Labs radio 都是同一條 TCP 路徑；USB_DEV 不是 USB serial，不會使用 App 的 USB serial 權限。沒有 radio 時可改走 Wi-Fi 或 `adb forward` 測試。
- **尚未支援**：
  - 手機定期送 HEARTBEAT（camera component）給飛控，讓飛控穩定辨識相機元件
  - 飛控韌體 routing：確認地面站送到飛控的命令與 ACK/STATUSTEXT 是否會轉發到手機所接的 TELEM/USB 埠（可能需要 FC Lua/router 設定）
  - 地面站腳本改連飛控並指定 target component（目前 `ground_station_camera_control.py` 是直接連手機 TCP 5760）

目前可用的拍照控制路徑：
1. 電腦地面站直接連手機 TCP 5760（adb forward 或區網），用 `ground_station_camera_control.py`。
2. 飛控解鎖自動觸發手機拍照（已實測 SITL）。
3. 飛控若把 `COMMAND_LONG` 寫入 USB/TCP stream，手機 App 現在也會執行並回 ACK/STATUSTEXT。

---

## 3. `ground_station_camera_control.py`：直接控制手機

手機用 USB 連電腦、開啟 USB 偵錯，且手機已開啟 OceanSeg 無障礙服務與所有檔案存取權：

```powershell
adb forward tcp:5760 tcp:5760
.venv\Scripts\python.exe ground_station\ground_station_camera_control.py start
.venv\Scripts\python.exe ground_station\ground_station_camera_control.py status
.venv\Scripts\python.exe ground_station\ground_station_camera_control.py stop
```

行為：
- 連線 `tcp:127.0.0.1:5760`，使用 pymavlink。
- `start`：送 `MAV_CMD_IMAGE_START_CAPTURE`，等 ACK 後等待狀態 `RUN=1 PRO=2 CAM=1` 與拍照張數增加。
- `stop`：送 `MAV_CMD_IMAGE_STOP_CAPTURE`，等待 `RUN=0`。
- `status`：送自訂 command 31000，等 `STATUSTEXT` 回覆。
- 連線有重試與 EOF 處理（避免 pymavlink TCP EOF 無限列印）。

注意：
- `adb forward` 在 USB 重插或 adb 重啟後需重新執行。
- 更新 APK 後若無法連線/操作，到無障礙設定關閉再開啟 OceanSeg 無障礙服務。

---

## 4. `simulated_flight_controller.py`：簡單模擬飛控

模擬飛控透過 `tcp:127.0.0.1:5760` 連手機（手機需 adb forward 或區網）：

```powershell
adb forward tcp:5760 tcp:5760
.venv\Scripts\python.exe ground_station\simulated_flight_controller.py
```

流程（常數可在檔案頂端調整）：
- 地面等待 `GROUND_WAIT`
- 起飛爬升 `TAKEOFF_RAMP` 到 `CRUISE_ALT_M`（5m）
- 盤旋/飛行 `HOVER_SECONDS`
- 下降 `LAND_RAMP` 並上鎖

每個週期送出：
- `HEARTBEAT`（sysid=1, compid=1, type=QUADROTOR, autopilot=ARDUPILOTMEGA, base_mode 含 armed flag）
- `VFR_HUD`
- `GLOBAL_POSITION_INT`（相對高度 `relative_alt`）

適合快速測試手機的解鎖觸發、延遲拍照與降落停止，不需 Docker。

---

## 5. Docker SITL 一鍵測試（不需 adb forward）

`docker_sitl_flight_test.py` 會用 Docker 裡真正的 ArduPilot SITL（Copter 4.5.7 容器）模擬飛控，手機透過 Wi-Fi TCP client 連上 SITL。

### 前置條件
1. 桌面專案的 Docker SITL 容器已存在並可重啟，常見容器名：
   `allswell_embedded_interview-sitl-1`（可用 `--container` 修改）。
2. Docker 容器埠映射到主機 0.0.0.0：
   - `5760/tcp`：地面站/控制端用
   - `5762/tcp`：給手機當第二連線
3. 手機與電腦連同一個 Wi-Fi 區網。
4. 手機已安裝 OceanSeg debug APK、開啟無障礙服務、所有檔案存取權。
5. 電腦可執行 `adb`（已加入 Path 或 `ANDROID_HOME`）；腳本會用 adb 自動：
   - 授予 `ACCESS_LOCAL_NETWORK` 與 `SYSTEM_ALERT_WINDOW` appop
   - 寫入手機 App 私有目錄 `files/fc_tcp.txt` = `電腦區網IP:5762`
   - 重新綁定無障礙服務讓 App 讀取設定
   - 確認手機 logcat 出現 `FC TCP client connected ...`
   - 測試結束移除 `fc_tcp.txt` 並還原原本無障礙設定

### 執行
```powershell
# 完整起飛流程（預設重啟 Docker SITL）
.venv\Scripts\python.exe ground_station\docker_sitl_flight_test.py

# 只解鎖電機不起飛
.venv\Scripts\python.exe ground_station\docker_sitl_flight_test.py --arm-only

# 不重啟 Docker（SITL 已是乾淨狀態）
.venv\Scripts\python.exe ground_station\docker_sitl_flight_test.py --no-reset

# 自訂高度/保持秒數/電腦 IP
.venv\Scripts\python.exe ground_station\docker_sitl_flight_test.py --alt 2 --hold 20 --pc-ip 192.168.68.60
```

### 選項
| 參數 | 說明 |
|---|---|
| `--container` | Docker SITL 容器名稱 |
| `--pc-ip` | 電腦區網 IP（預設自動偵測） |
| `--phone-port` | 手機連線埠（預設 5762） |
| `--device` | adb 裝置序號（多台裝置時指定） |
| `--no-reset` | 不重啟 Docker 容器 |
| `--arm-only` | 只解鎖電機、不起飛 |
| `--alt` | 起飛高度（預設 3m） |
| `--hold` | 解鎖/起飛後保持秒數（會自動延長到手機延遲+20秒） |
| `--ekf-timeout` | 等待 EKF 收斂秒數（預設 120） |
| `--skip-phone` | 不透過 adb 設定手機（自行手動設定 `fc_tcp.txt`） |
| `--keep-phone-config` | 測試後保留手機設定 |

### 完整測試流程
1. 重啟 Docker SITL（可選）。
2. adb 設定手機 `fc_tcp.txt` 並重啟無障礙服務。
3. 電腦連 SITL `tcp:127.0.0.1:5760`。
4. 等待手機出現 `FC TCP client connected <IP>:<port>`。
5. 讀取手機 `takeoff_auto_start_delay_ms`，決定保持時間。
6. 等 EKF READY → 切 GUIDED → 解鎖電機 → 起飛到 `--alt`。
7. 期間每秒印出 SITL 高度與手機 `capture_log.txt` 新 log。
8. 送出 RTL → 等待上鎖/著陸。
9. 移除 `fc_tcp.txt`、還原無障礙設定，印出手機最後 log。

### 實測結果範例
已用 Galaxy S24 Ultra + Docker SITL 驗證：
```text
[PHONE] FC TCP client connected 192.168.68.60:5762
[SITL] EKF READY
[SITL] 模式 GUIDED 已生效
[SITL] 解鎖成功 time=...
[SITL] REACHED ... @ ...
[PHONE] FC takeoff delay elapsed -> auto start capture
[PHONE] START capture loop interval=1000ms / 5000ms
[PHONE] pro mode: clicked 更多 ...
[PHONE] pro mode: clicked 專業 ...
[PHONE] pro mode: verified -> ready
[PHONE] click #1 expected=YYYYMMDD_HHMMSS pending=1
[PHONE] capture OK #... path=...dng size=... dims=8160x6120 elapsed=...ms
[PHONE] FC landed/disarmed -> stop capture
[PHONE] MAVLink/FC stop command: FC landed
[PHONE] STOP capture loop reason=FC landed
```

---

## 6. 真飛控 USB／Type-C 連接建議

### 方式 A：飛控原生 USB CDC（Type-C 對 Type-C）
- 手機需進入 USB Host（OTG）模式；線材需支援資料。
- App 的 `UsbSerialProber.getDefaultProber()` 含 CDC ACM probe，也支援 FTDI、CP2102、CH340。
- 第一次插上需允許 Android USB 權限對話框。
- 飛控若提供原生 USB CDC MAVLink，通常 baud 115200（但 USB CDC 可能忽略 baud）；App 預設 `fc_serial_baud=57600`，必要時改 prefs。
- 插上後看 log：
  ```text
  USB serial permission granted=true
  USB serial connected vid=xxxx pid=xxxx baud=...
  usb-serial FC heartbeat received type=2 armed=False
  ```

### 方式 B：飛控 TELEM UART + USB-to-UART（3.3V）
- 晶片：FTDI、CP2102、CH340 等。
- 接線：
  | 飛控 TELEM | USB-to-UART |
  |---|---|
  | TX | RX |
  | RX | TX |
  | GND | GND |
  | 5V/VCC | 通常不接（避免與手機 USB 5V 衝突） |
- 飛控參數（ArduPilot 範例）：
  - `SERIAL1_PROTOCOL = 2`（MAVLink2）
  - `SERIAL1_BAUD = 57`（57600）或 `115`（115200）
- App 預設 baud 57600；需與飛控一致。
- USB 模組需 3.3V 邏輯，不要使用 RS232 ±12V 版本。

### 方式 C：手機 USB-C 接 Doodle Labs BRK400 USB_DEV（USB Ethernet）+ radio
- 此接法給手機的是 **USB 網卡（Ethernet）**，不是 USB serial；App 的 `UsbSerialBridge` 會顯示 `USB serial: no supported device`，不會跳出 USB serial 權限視窗。
- 圖片上傳：App 以 HTTP 經 radio 送到 PC 的 `photo_upload_server.py`（預設 `10.223.0.10:8000`）。
- MAVLink：只能走 **TCP**，不能走 App 的 USB serial 路徑。飛控 MAVLink 必須先進入 IP 網路，例如：
  - 飛控 TELEM/UART 接 PC，由 MAVProxy / mavlink-router / pymavlink 開 TCP endpoint（例如 `10.223.0.10:5762`），手機 App 用 TCP client 連線；
  - 或 companion computer / serial-to-IP gateway 提供 TCP endpoint；
  - 或 PC 主動連手機 MAVLink server `10.223.0.150:5760` 並轉送 heartbeat/telemetry。
- 手機 App 的 TCP client 位址透過 `files/fc_tcp.txt` 或 prefs `fc_tcp_host/fc_tcp_port` 設定（目前無 UI，改完重啟無障礙服務）。
- 仍需要 Android 17「區域網路」權限（`ACCESS_LOCAL_NETWORK`）、無障礙、所有檔案存取權；radio 本身不會把飛控序列資料自動轉成 MAVLink/TCP。
- USB-C 埠同時被 USB_DEV 使用，不能再同時插 USB OTG serial 飛控（除非用支援的 Hub）。

### 同時充電
- 手機只有一個 USB-C 埠；若要用 Type-C 同時接飛控與充電，需「支援 OTG + 充電」的 Hub/轉接器，且先在地面確認「充電中」與「MAVLink 心跳」同時成立。
- 不建議普通被動 Y 分線器：可能無法進入 OTG、充電與資料衝突、或 5V 互相反灌。
- 充電端建議接獨立 5V 2A～3A BEC / 行動電源 / 充電器，不要從飛控 TELEM 的 5V 小電流腳取電。
- 最簡單、電源風險最低：USB-C 只做 OTG 通訊，手機用無線充電盤充電（S24 Ultra 支援）。

---

## 7. 手機端相關設定

- App 私有檔案：`/data/data/com.ocean.segmentation/files/fc_tcp.txt`
  - 內容 `host:port` 或 `host`
- SharedPreferences：`auto_capture_50mp_prefs`
  - `fc_serial_baud`：USB serial baud（預設 57600）
  - `fc_tcp_host`、`fc_tcp_port`：TCP client 位址（若無 `fc_tcp.txt` 才會讀）
  - `takeoff_auto_start_delay_ms`：解鎖後延遲（1 秒=1000、10 秒=10000、1 分鐘=60000…）
  - `interval_ms`：拍照間隔
- 手動寫入 SITL 設定範例（debug APK）：
  ```powershell
  adb shell "run-as com.ocean.segmentation sh -c 'mkdir -p files; echo 192.168.68.60:5762 > files/fc_tcp.txt'"
  ```
  寫完要重啟無障礙服務才會重新讀取；測試完記得刪除：
  ```powershell
  adb shell "run-as com.ocean.segmentation sh -c 'rm -f files/fc_tcp.txt'"
  ```

---

## 8. 後續待完成（GCS → 飛控 → 手機）

若要由地面站遠端發送拍照命令，經飛控再轉給手機，還缺：
1. 手機定期送 HEARTBEAT（camera component，例如 sysid=1/compid=100）給飛控
2. 手機端 SYSID/COMPID 身分設計與飛控端元件辨識
3. 地面站腳本改連飛控並指定 target component，接收 ACK/STATUSTEXT
4. 飛控韌體 MAVLink routing 確認（ArduPilot 是否自動將指定 component 的命令與 ACK 在 GCS 埠與手機 TELEM 埠間轉發；若沒有需 FC Lua/router 設定）
5. 遠端 START/STOP 與自動延遲/watchdog/手動停止的優先順序定義
（`StreamMavlinkParser` 解析 `COMMAND_LONG`、回 `COMMAND_ACK`/`STATUSTEXT` 與共用 `CommandHandler` 已在本次重構完成。）

---

## 9. 常見問題

| 現象 | 可能原因 / 處理 |
|---|---|
| `adb: command not found` | 將 `D:\Android\Sdk\platform-tools` 加入 Path 並重開終端 |
| `FC TCP client exception: timed out` | 手機未授予 Android 17 `ACCESS_LOCAL_NETWORK`、電腦防火牆阻擋、或 IP/埠錯 |
| `MAVLink Python server failed: Address already in use` | 服務重複啟動或舊程序佔用 5760；重開無障礙服務/重裝 APK |
| 手機沒收到飛控 | 檢查 `takeoff_auto_start_delay_ms`、飛控 `SERIALx_PROTOCOL/BAUD`、USB 權限、`fc_tcp.txt` 是否寫入且重啟服務 |
| 有權限但相機不自動操作 | APK 更新後無障礙服務可能失效，到設定關閉再開啟 OceanSeg 無障礙服務 |
| 背景開相機被攔截 | 允許「顯示在其他應用程式上層」 |
| 拍照沒有成功張數 | 看 `capture_log.txt` 是否有 `shutter click failed`、`pending click expired`、`photo not 50MP`、`FATAL STOP` |

---

## 10. 照片上傳伺服器（`photo_upload_server.py`）

用途：接收手機 App 開啟「設定 → 自動辨識設定 → 啟用自動上傳」後產生的辨識結果圖片。
App 端送出 `POST http://<IP:port>/upload?name=<檔名>`（預設 `10.223.0.10:8000`，可在 App 設定 → 自動辨識設定填寫 `IP:port` 並用 GET `/health` 測試連線），只上傳辨識後圖片，不上傳 JSON。

### 啟動（手動）
```powershell
python ground_station\photo_upload_server.py
# 自訂 port（App 設定要填相同 port，例如 10.223.0.10:9000）
python ground_station\photo_upload_server.py --port 9000
```
- 預設監聽 `0.0.0.0:8000`，可用 `--port` 修改；檔案存到 `ground_station/uploads/`（同名檔會自動加時間戳，先寫 `.part` 再原子改名）。
- 健康檢查：`http://<IP:port>/health` 回傳 `OK`。
- 單檔上限 `MAX_BYTES = 512MB`，可容納 50MP DNG/RAW；格式不限制（App 目前自動上傳的是辨識結果 JPEG）。
- 伺服器會在主控台即時輸出帶時間戳的簡單日誌，直接看執行腳本的 PowerShell 視窗即可：
  ```text
  [2026-12-29 10:00:00.123] [SERVER] Listening on http://0.0.0.0:8000/upload (upload_dir=..., max_bytes=536870912)
  [2026-12-29 10:00:05.456] [GET] /health from 10.223.0.150 -> 200 OK
  [2026-12-29 10:00:10.001] [POST] /upload from 10.223.0.150 name=seg_20261229_100010_001.jpg size=123456 bytes time=2026-12-29T11:12:44+08:00 lat=22.123456 lon=114.123456
  [2026-12-29 10:00:10.501] [UPLOAD OK] saved=seg_20261229_100010_001.jpg size=123456 bytes from=10.223.0.150 elapsed_ms=500 time=2026-12-29T11:12:44+08:00 lat=22.123456 lon=114.123456
  ```
- 拍照時間與經緯度由 App 放在 HTTP headers：`X-Photo-Time`（ISO 8601 含時區）、`X-Photo-Time-Ms`（epoch ms）、`X-Photo-Lat`、`X-Photo-Lon`。伺服器只先顯示在 log（暫定），沒有 header 時顯示 `time=- lat=- lon=-`。
  想把日誌同時存檔可在 PowerShell 用：
  ```powershell
  python ground_station\photo_upload_server.py 2>&1 | Tee-Object -FilePath ground_station\upload_server.log
  ```
- `elapsed_ms` 是**電腦端接收計時**（進入 `do_POST` 到檔案寫完改名，不含 TCP 建立連線時間）；手機端 `capture_log.txt` 的 `elapsed_ms` 是從開始連線到讀完回應的端到端總時間，看「一張圖片上傳總共花多久」以手機端為準。
- 若只在本機測試可用 `curl`：
  ```powershell
  curl -sS http://127.0.0.1:8000/health
  curl -sS -X POST --data-binary "@test.jpg" "http://127.0.0.1:8000/upload?name=test.jpg"
  ```

### 手機與 PC 經 radio 的網路配置（實測模式）
拓撲：手機 USB-C → Doodle Labs BRK400 USB_DEV（USB Ethernet）→ 機載 Mesh Rider RM-1700-22M3 → 無線 Mesh → 地面 RM-1700-22M3 ETH1 → PC 網口。

| 節點 | IP | 備註 |
|---|---|---|
| PC Ethernet | `10.223.0.10/16` | gateway/DNS `10.223.0.1` |
| 手機 USB Ethernet | `10.223.0.150/16` | 關閉 Wi-Fi/行動數據，gateway/DNS `10.223.0.1` |
| 機載 radio | `10.223.62.59` | |
| 地面 radio | `10.223.62.75` | |

- PC 防火牆需允許 TCP 8000 入站；Android 17 手機需允許 App「區域網路」權限。
- 手機 App 的 `seg_image` 位於 `Android/data/com.ocean.segmentation/files/seg_image`，受 scoped storage 限制 Termux 無法直接讀取，因此由 App 自己 POST 上傳；PC 端 MTP 可見該資料夾。
- 上傳結果可從手機 `capture_log.txt` 查看：`upload queued`、`upload OK`、`upload failed`、`upload GIVE UP`。

#### 同網段說明
- 目前遮罩是 `/16`，所以 `10.223.0.10`（PC）、`10.223.0.150`（手機）、`10.223.62.59`（機載 radio）、`10.223.62.75`（地面 radio）全都在同一個子網 `10.223.0.0/16`，手機與 PC 可直接 ARP/連線，不需 gateway routing。
- 兩台 radio 正常組成同一個 Mesh 時，對 Ethernet 而言像 L2 透明橋接；真正要互相通訊的是手機與 PC，兩者需在同網段（或另設路由）。radio 自己的管理 IP 若改成不同網段，資料橋接通常仍可通，但手機就不能直接開 radio 管理頁。
- 若要讓手機與 PC 分屬不同子網，必須另外設定 router/gateway/NAT（或 radio 的路由模式），只改 radio IP 不會自動提供 L3 routing。
- 手機與 PC 要在同網段、Android 17 需「區域網路」權限、PC 防火牆放行 port 8000。

---

## 11. 沒有 radio 時的測試方式

### A. App 本機功能（完全不需要網路）
1. 安裝 APK、開啟無障礙與所有檔案存取權。
2. 「選擇圖片」：測 224 篩選 → 完整推論 → 畫框 → 預覽 → `prev_image` / `seg_image`；確認沒有 `.json`。
3. 「相機拍照」：相機重啟後 12MP 應自動切到 50MP，log 出現 `resolution NORMAL -> clicked to switch 50MP`、`resolution switched to 50MP (HIGH)`、`capture OK ... dims=8160x6120`、`stock-camera recognition OK`。
4. 用 `adb shell tail -n 100 /sdcard/Android/data/com.ocean.segmentation/files/capture_log.txt` 或 PC MTP 看 log；用 MTP 看 `Android/data/com.ocean.segmentation/files/prev_image` 是否有新結果圖。

### B. 上傳功能（用同一 Wi-Fi 區網模擬 radio）
1. 手機與 PC 連同一個 Wi-Fi；手機關閉 USB Ethernet 靜態 IP（避免路由衝突）。
2. PC 查 Wi-Fi IP（`ipconfig`），例如 `192.168.68.60`，啟動：
   ```powershell
   python ground_station\photo_upload_server.py
   ```
   Windows 防火牆允許 TCP 8000（或該 Python 程式）。
3. App 設定 → 自動辨識設定：上傳伺服器 IP/port 改成 `PC Wi-Fi IP` 與 `8000`，按「儲存位址」再按「測試連線」；PC 視窗應出現 `[GET] /health ... -> 200 OK`，App 顯示「連線正常」。
4. 打開「啟用自動上傳」，選一張有物件的圖或使用「相機拍照」；PC 應出現 `[POST] /upload ...`、`[UPLOAD OK] ... elapsed_ms=...`，檔案出現在 `ground_station/uploads/`；手機 `capture_log.txt` 有 `upload OK ... elapsed_ms=...`。
5. 測完可把 App 伺服器改回 `10.223.0.10:8000`。
6. 或用 USB 連 PC 做 adb reverse（不用 Wi-Fi）：PC 先跑 server，執行
   ```powershell
   adb reverse tcp:8000 tcp:8000
   ```
   App 上傳位址暫填 `127.0.0.1:8000` 測試；測完改回 `10.223.0.10:8000` 並可 `adb reverse --remove tcp:8000`。

### C. MAVLink / 飛控（不需要 radio）
- Docker SITL + 手機 Wi-Fi TCP client：
  ```powershell
  .venv\Scripts\python.exe ground_station\docker_sitl_flight_test.py
  ```
- 簡單模擬飛控 + adb forward：
  ```powershell
  adb forward tcp:5760 tcp:5760
  .venv\Scripts\python.exe ground_station\simulated_flight_controller.py
  ```
- 電腦直接控制手機拍照：
  ```powershell
  adb forward tcp:5760 tcp:5760
  .venv\Scripts\python.exe ground_station\ground_station_camera_control.py status
  .venv\Scripts\python.exe ground_station\ground_station_camera_control.py start
  ```
- 執行 Python 單元測試（含上傳、MAVLink、飛控判定、設定）：
  ```powershell
  python -m unittest discover -s tests -v
  ```

---

相關文件：
- 根目錄 [`README.md`](../README.md)
- [`android/README.md`](../android/README.md)
- [`pipeline/README.md`](../pipeline/README.md)
- [`UserManual.md`](../UserManual.md)
