# ground_station：地面站／飛控 pymavlink 通訊

此資料夾專門放電腦端（地面站）與手機、之後與飛控透過 pymavlink 溝通的程式，不再把 MAVLink 測試腳本放在專案根目錄。

## 目前內容

- `ground_station_camera_control.py`：透過 USB ADB forward 的 MAVLink TCP 連線控制手機「相機拍照」開始 / 停止 / 查狀態。
- `simulated_flight_controller.py`：電腦模擬飛控（HEARTBEAT / VFR_HUD / GLOBAL_POSITION_INT），模擬起飛 → 5m 飛行 → 降落，手機會在起飛後 10 秒自動開始拍照、降落後停止。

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
