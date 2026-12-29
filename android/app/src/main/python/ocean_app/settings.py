"""OceanSeg Python 設定層：直接讀寫與 Android UI 共用的 SharedPreferences。

本模組是 SharedPreferences 名稱與鍵值的單一來源；Java 端透過 SettingsGateway
呼叫，不再自行硬編碼 prefs 名稱或鍵值，避免兩邊定義漂移。
"""

import json
import math

PREFS_NAME = "auto_capture_50mp_prefs"
# App 端 Java UI 共用設定（原 AppPreferences；現統一由本模組讀寫）
OCEAN_PREFS_NAME = "ocean_seg_prefs"
KEY_AUTO_RECOGNIZE = "auto_recognize"
KEY_AUTO_SAVE = "auto_save"
KEY_AUTO_UPLOAD = "auto_upload"
KEY_UPLOAD_SERVER = "upload_server"
KEY_AUTO_CAPTURE_SAVE = "auto_capture_save"
KEY_CAPTURE_INTERVAL_SEC = "capture_interval_sec"
KEY_CAPTURE_WIDTH = "capture_width"
KEY_CAPTURE_HEIGHT = "capture_height"
KEY_CAPTURE_SHUTTER_NS = "capture_shutter_ns"
KEY_GATE_THRESHOLD = "gate_threshold"
CLASS_THRESHOLD_KEY_PREFIX = "class_threshold_"
DEFAULT_UPLOAD_SERVER = "10.223.0.10:8000"
DEFAULT_CAPTURE_INTERVAL_SEC = 5
DEFAULT_CAPTURE_SHUTTER_NS = 500000
DEFAULT_GATE_THRESHOLD = 0.01
MODEL_CLASS_NAMES = ("fish", "boat", "bird", "net", "other")
DEFAULT_CLASS_THRESHOLDS = {
    "fish": 0.5,
    "boat": 0.5,
    "bird": 0.5,
    "net": 0.35,
    "other": 0.5,
}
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


# ---------- ocean_seg_prefs：App 自動辨識 / 上傳 / Camera2 設定（原 AppPreferences） ----------

def _ocean_prefs(context):
    """取得與 Android UI 共用的 ocean_seg_prefs。"""
    return context.getSharedPreferences(OCEAN_PREFS_NAME, 0)


def _ocean_get_bool(context, key, default):
    """讀取 ocean_seg_prefs boolean，失敗回傳預設值。"""
    try:
        return bool(_ocean_prefs(context).getBoolean(key, bool(default)))
    except Exception:
        return bool(default)


def _ocean_set_bool(context, key, value):
    """寫入 ocean_seg_prefs boolean。"""
    try:
        _ocean_prefs(context).edit().putBoolean(key, bool(value)).apply()
    except Exception:
        pass


def _ocean_get_int(context, key, default):
    """讀取 ocean_seg_prefs int，失敗回傳預設值。"""
    try:
        return int(_ocean_prefs(context).getInt(key, int(default)))
    except Exception:
        return int(default)


def _ocean_set_int(context, key, value):
    """寫入 ocean_seg_prefs int。"""
    try:
        _ocean_prefs(context).edit().putInt(key, int(value)).apply()
    except Exception:
        pass


def _ocean_get_long(context, key, default):
    """讀取 ocean_seg_prefs long，失敗回傳預設值。"""
    try:
        return int(_ocean_prefs(context).getLong(key, int(default)))
    except Exception:
        return int(default)


def _ocean_set_long(context, key, value):
    """寫入 ocean_seg_prefs long。"""
    try:
        _ocean_prefs(context).edit().putLong(key, int(value)).apply()
    except Exception:
        pass


def _ocean_get_string(context, key, default):
    """讀取 ocean_seg_prefs 字串，失敗回傳預設值。"""
    try:
        value = _ocean_prefs(context).getString(key, default)
        return default if value is None else str(value)
    except Exception:
        return default


def _ocean_set_string(context, key, value):
    """寫入 ocean_seg_prefs 字串。"""
    try:
        _ocean_prefs(context).edit().putString(key, str(value)).apply()
    except Exception:
        pass


def is_auto_recognize(context):
    """自動辨識開關（預設開啟）。"""
    return _ocean_get_bool(context, KEY_AUTO_RECOGNIZE, True)


def set_auto_recognize(context, enabled):
    """儲存自動辨識開關。"""
    _ocean_set_bool(context, KEY_AUTO_RECOGNIZE, enabled)


def is_auto_save(context):
    """自動儲存辨識結果開關（預設開啟）。"""
    return _ocean_get_bool(context, KEY_AUTO_SAVE, True)


def set_auto_save(context, enabled):
    """儲存自動儲存開關。"""
    _ocean_set_bool(context, KEY_AUTO_SAVE, enabled)


def is_auto_upload(context):
    """自動上傳開關（預設關閉）。"""
    return _ocean_get_bool(context, KEY_AUTO_UPLOAD, False)


def set_auto_upload(context, enabled):
    """儲存自動上傳開關。"""
    _ocean_set_bool(context, KEY_AUTO_UPLOAD, enabled)


def get_upload_server(context):
    """上傳伺服器位址（IP:port，預設 10.223.0.10:8000）。"""
    return _ocean_get_string(context, KEY_UPLOAD_SERVER, DEFAULT_UPLOAD_SERVER)


def set_upload_server(context, server):
    """儲存上傳伺服器位址。"""
    _ocean_set_string(context, KEY_UPLOAD_SERVER, server)


def is_auto_capture_save(context):
    """Camera2 自動拍照原圖儲存開關（預設開啟）。"""
    return _ocean_get_bool(context, KEY_AUTO_CAPTURE_SAVE, True)


def set_auto_capture_save(context, enabled):
    """儲存 Camera2 原圖儲存開關。"""
    _ocean_set_bool(context, KEY_AUTO_CAPTURE_SAVE, enabled)


def get_capture_interval(context):
    """Camera2 自動拍照間隔（秒，預設 5）。"""
    return _ocean_get_int(context, KEY_CAPTURE_INTERVAL_SEC, DEFAULT_CAPTURE_INTERVAL_SEC)


def set_capture_interval(context, seconds):
    """儲存 Camera2 自動拍照間隔。"""
    _ocean_set_int(context, KEY_CAPTURE_INTERVAL_SEC, seconds)


def get_capture_width(context):
    """Camera2 自動拍照寬度（0=相機預設）。"""
    return _ocean_get_int(context, KEY_CAPTURE_WIDTH, 0)


def get_capture_height(context):
    """Camera2 自動拍照高度（0=相機預設）。"""
    return _ocean_get_int(context, KEY_CAPTURE_HEIGHT, 0)


def set_capture_size(context, width, height):
    """儲存 Camera2 自動拍照寬高。"""
    _ocean_set_int(context, KEY_CAPTURE_WIDTH, width)
    _ocean_set_int(context, KEY_CAPTURE_HEIGHT, height)


def get_capture_shutter_ns(context):
    """Camera2 快門時間（ns，預設 1/2000 秒 = 500000ns）。"""
    return _ocean_get_long(context, KEY_CAPTURE_SHUTTER_NS, DEFAULT_CAPTURE_SHUTTER_NS)


def set_capture_shutter_ns(context, ns):
    """儲存 Camera2 快門時間。"""
    _ocean_set_long(context, KEY_CAPTURE_SHUTTER_NS, ns)


# ---------- 模型門檻設定（0.0～1.0） ----------

def _format_threshold(value):
    """將門檻格式化為簡短字串（例如 0.01、0.5、0.35、1）。"""
    try:
        v = float(value)
    except Exception:
        v = 0.0
    if v == 0.0:
        return "0"
    if v == 1.0:
        return "1"
    text = ("%.4f" % v).rstrip("0").rstrip(".")
    return text if text else "0"


def _parse_threshold(value_text):
    """解析門檻字串；非數字、NaN/Inf 或超出 0～1 回傳 None。"""
    try:
        v = float(str(value_text).strip())
    except Exception:
        return None
    if not math.isfinite(v) or v < 0.0 or v > 1.0:
        return None
    return v


def get_gate_threshold(context):
    """取得純海分類器門檻（預設 0.01）；異常值退回預設。"""
    try:
        v = float(_ocean_prefs(context).getFloat(KEY_GATE_THRESHOLD, DEFAULT_GATE_THRESHOLD))
    except Exception:
        return DEFAULT_GATE_THRESHOLD
    if not math.isfinite(v) or v < 0.0 or v > 1.0:
        return DEFAULT_GATE_THRESHOLD
    return v


def get_gate_threshold_text(context):
    """取得分類器門檻的顯示字串。"""
    return _format_threshold(get_gate_threshold(context))


def set_gate_threshold_text(context, value_text):
    """驗證並儲存分類器門檻；成功回傳格式化字串，無效回傳空字串且不改原值。"""
    v = _parse_threshold(value_text)
    if v is None:
        return ""
    try:
        _ocean_prefs(context).edit().putFloat(KEY_GATE_THRESHOLD, float(v)).apply()
    except Exception:
        return ""
    return _format_threshold(v)


def get_class_threshold(context, class_name):
    """取得指定類別的 OBB 偵測門檻（預設 fish/boat/bird/other=0.5, net=0.35）。"""
    if class_name not in DEFAULT_CLASS_THRESHOLDS:
        return 0.5
    default = DEFAULT_CLASS_THRESHOLDS[class_name]
    key = CLASS_THRESHOLD_KEY_PREFIX + class_name
    try:
        v = float(_ocean_prefs(context).getFloat(key, default))
    except Exception:
        return default
    if not math.isfinite(v) or v < 0.0 or v > 1.0:
        return default
    return v


def get_class_thresholds(context):
    """依 MODEL_CLASS_NAMES 順序回傳五個 OBB 類別門檻。"""
    return [get_class_threshold(context, name) for name in MODEL_CLASS_NAMES]


def get_class_threshold_text(context, class_name):
    """取得指定類別門檻的顯示字串。"""
    return _format_threshold(get_class_threshold(context, class_name))


def set_class_threshold_text(context, class_name, value_text):
    """驗證並儲存指定類別門檻；成功回傳格式化字串，無效回傳空字串且不改原值。"""
    if class_name not in DEFAULT_CLASS_THRESHOLDS:
        return ""
    v = _parse_threshold(value_text)
    if v is None:
        return ""
    key = CLASS_THRESHOLD_KEY_PREFIX + class_name
    try:
        _ocean_prefs(context).edit().putFloat(key, float(v)).apply()
    except Exception:
        return ""
    return _format_threshold(v)
