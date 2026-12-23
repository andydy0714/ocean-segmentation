"""OceanSeg Python 設定層：直接讀寫與 Android UI 共用的 SharedPreferences。

本模組是 SharedPreferences 名稱與鍵值的單一來源；Java 端透過 SettingsGateway
呼叫，不再自行硬編碼 prefs 名稱或鍵值，避免兩邊定義漂移。
"""

import json

PREFS_NAME = "auto_capture_50mp_prefs"
KEY_INTERVAL_MS = "interval_ms"
KEY_USER_ROTATION = "user_rotation"
KEY_RUNNING = "running"
KEY_STOPPED_BY_USER = "stopped_by_user"
KEY_CAPTURE_COUNT = "capture_count"
KEY_LAST_ERROR = "last_error"
KEY_TAKEOFF_DELAY_MS = "takeoff_auto_start_delay_ms"
KEY_CAPTURED_FILES_PY = "captured_files_py"
KEY_CAPTURED_FILES_OLD = "captured_files"
KEY_FC_TCP_HOST = "fc_tcp_host"
KEY_FC_TCP_PORT = "fc_tcp_port"
KEY_FC_SERIAL_BAUD = "fc_serial_baud"

DEFAULT_INTERVAL_MS = 2000
DEFAULT_ROTATION = 1  # Surface.ROTATION_90
DEFAULT_TAKEOFF_DELAY_MS = 10000
DEFAULT_FC_TCP_PORT = 5760
DEFAULT_FC_SERIAL_BAUD = 57600


def _prefs(context):
    """取得與 Android UI 共用的 SharedPreferences 物件。"""
    return context.getSharedPreferences(PREFS_NAME, 0)


def get_interval_ms(context):
    """讀取拍照間隔（毫秒，下限 200ms）。"""
    try:
        value = int(_prefs(context).getLong(KEY_INTERVAL_MS, DEFAULT_INTERVAL_MS))
        return max(200, value)
    except Exception:
        return DEFAULT_INTERVAL_MS


def set_interval_ms(context, ms):
    """儲存拍照間隔設定。"""
    _prefs(context).edit().putLong(KEY_INTERVAL_MS, int(ms)).apply()


def get_fc_tcp_host(context):
    """讀取 TCP client 飛控主機位址（空字串表示未設定）。"""
    try:
        value = _prefs(context).getString(KEY_FC_TCP_HOST, "")
        return str(value) if value is not None else ""
    except Exception:
        return ""


def get_fc_tcp_port(context):
    """讀取 TCP client 飛控埠，相容舊版以字串或整數儲存的值。"""
    try:
        prefs = _prefs(context)
        raw = None
        try:
            raw = prefs.getString(KEY_FC_TCP_PORT, None)
        except Exception:
            raw = None
        if raw is not None and str(raw).strip():
            return int(str(raw).strip())
        return int(prefs.getInt(KEY_FC_TCP_PORT, DEFAULT_FC_TCP_PORT))
    except Exception:
        return DEFAULT_FC_TCP_PORT


def get_fc_serial_baud(context):
    """讀取 USB serial baud rate（預設 57600）。"""
    try:
        value = int(_prefs(context).getInt(KEY_FC_SERIAL_BAUD, DEFAULT_FC_SERIAL_BAUD))
        return value if value > 0 else DEFAULT_FC_SERIAL_BAUD
    except Exception:
        return DEFAULT_FC_SERIAL_BAUD


def get_takeoff_delay_ms(context):
    """讀取解鎖電機後延遲多久開始拍照（毫秒，最小 1000ms，armed=true 即開始計時）。"""
    try:
        value = int(_prefs(context).getLong(KEY_TAKEOFF_DELAY_MS, DEFAULT_TAKEOFF_DELAY_MS))
        return max(1000, value)
    except Exception:
        return DEFAULT_TAKEOFF_DELAY_MS


def set_takeoff_delay_ms(context, ms):
    """儲存解鎖電機後延遲開始拍照設定。"""
    _prefs(context).edit().putLong(KEY_TAKEOFF_DELAY_MS, int(ms)).apply()


def get_user_rotation(context):
    """讀取橫屏方向（只接受 90/270 度）。"""
    try:
        value = int(_prefs(context).getInt(KEY_USER_ROTATION, DEFAULT_ROTATION))
        return value if value in (1, 3) else DEFAULT_ROTATION
    except Exception:
        return DEFAULT_ROTATION


def set_user_rotation(context, rotation):
    """儲存橫屏方向設定。"""
    _prefs(context).edit().putInt(KEY_USER_ROTATION, int(rotation)).apply()


def is_running(context):
    """讀取目前是否正在自動拍照。"""
    try:
        return bool(_prefs(context).getBoolean(KEY_RUNNING, False))
    except Exception:
        return False


def set_running(context, running):
    """儲存自動拍照執行狀態。"""
    _prefs(context).edit().putBoolean(KEY_RUNNING, bool(running)).apply()


def is_stopped_by_user(context):
    """讀取是否由使用者手動停止。"""
    try:
        return bool(_prefs(context).getBoolean(KEY_STOPPED_BY_USER, False))
    except Exception:
        return False


def set_stopped_by_user(context, stopped):
    """儲存手動停止旗標。"""
    _prefs(context).edit().putBoolean(KEY_STOPPED_BY_USER, bool(stopped)).apply()


def get_capture_count(context):
    """讀取累計拍照張數。"""
    try:
        return int(_prefs(context).getLong(KEY_CAPTURE_COUNT, 0))
    except Exception:
        return 0


def set_capture_count(context, count):
    """儲存累計拍照張數。"""
    _prefs(context).edit().putLong(KEY_CAPTURE_COUNT, int(count)).apply()


def get_last_error(context):
    """讀取最後一次錯誤訊息（沒有則回傳空字串）。"""
    try:
        value = _prefs(context).getString(KEY_LAST_ERROR, "")
        if value is None:
            return ""
        return value if value is not None else ""
    except Exception:
        return ""


def set_last_error(context, error):
    """儲存最後一次錯誤訊息。"""
    _prefs(context).edit().putString(KEY_LAST_ERROR, str(error or "")).apply()


def get_captured_files(context):
    """回傳本服務拍過的照片路徑清單（JSON 儲存在 prefs，相容舊 Java StringSet）。"""
    prefs = _prefs(context)
    raw = prefs.getString(KEY_CAPTURED_FILES_PY, "")
    if raw:
        try:
            data = json.loads(str(raw))
            if isinstance(data, list):
                return [str(x) for x in data]
        except Exception:
            pass
    # 舊版 Java StorageManager 使用 StringSet，改成 list 後寫回新 key
    result = []
    try:
        old = prefs.getStringSet(KEY_CAPTURED_FILES_OLD, None)
        if old is not None:
            it = old.iterator()
            while it.hasNext():
                result.append(str(it.next()))
    except Exception:
        pass
    if result:
        set_captured_files(context, result)
    return result


def set_captured_files(context, files):
    """以 JSON 儲存本服務管理過的照片路徑清單。"""
    try:
        payload = json.dumps([str(p) for p in files], ensure_ascii=False)
        _prefs(context).edit().putString(KEY_CAPTURED_FILES_PY, payload).apply()
    except Exception:
        pass
