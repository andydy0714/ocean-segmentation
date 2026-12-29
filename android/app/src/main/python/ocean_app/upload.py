"""OceanSeg 辨識結果自動上傳（Python 實作）。

職責：
- 讀取 Java `ocean_seg_prefs` 的 auto_upload / upload_server 設定
- 驗證與正規化上傳伺服器位址（IP:port，預設 10.223.0.10:8000）
- 背景單執行緒佇列，以 HTTP POST 將結果圖片送到地面站 photo_upload_server.py
- 每個檔案最多重試 3 次，記錄手機端端到端 elapsed_ms
- 提供 HTTP GET /health 測試連線（回傳給設定頁顯示）

Java 端只保留薄 facade（PhotoUploadManager）與 PyBridge 轉呼叫；
若在 PC 上單元測試，可直接匯入本模組（不要呼叫需要 Android context 的函式）。
"""

import http.client
import os
import queue
import re
import threading
import time
from datetime import datetime
from urllib.parse import quote

from ocean_app import settings as app_settings
from ocean_app.log import log as _session_log

DEFAULT_SERVER = app_settings.DEFAULT_UPLOAD_SERVER

MAX_ATTEMPTS = 3
RETRY_DELAY_S = 1.5
CONNECT_TIMEOUT_S = 5
READ_TIMEOUT_S = 60
HEALTH_TIMEOUT_S = 5
HOST_RE = re.compile(r"^[A-Za-z0-9.-]+$")
PORT_RE = re.compile(r"^[0-9]{1,5}$")

_upload_queue = queue.Queue()
_worker_lock = threading.Lock()
_worker_thread = None


def _log(context, message):
    """同時寫入 App capture_log.txt 與 logcat tag OceanSegUpload。"""
    if context is not None:
        try:
            _session_log(context, message)
        except Exception:
            pass
    try:
        from java import jclass
        jclass("android.util.Log").i("OceanSegUpload", str(message))
    except Exception:
        pass


def normalize_server_address(value):
    """正規化伺服器位址；空白恢復預設，格式錯誤回傳空字串（對應 Java null）。

    允許格式：IP或主機名稱:port，例如 10.223.0.10:8000。
    也容忍前面多了 http:// / https:// 或結尾斜線。
    """
    if value is None:
        return DEFAULT_SERVER
    s = str(value).strip()
    if s.startswith("http://"):
        s = s[len("http://"):]
    elif s.startswith("https://"):
        s = s[len("https://"):]
    while s.endswith("/"):
        s = s[:-1]
    if not s:
        return DEFAULT_SERVER
    if ":" not in s:
        return ""
    host, port_text = s.rsplit(":", 1)
    if not host or not port_text:
        return ""
    if not HOST_RE.match(host) or not PORT_RE.match(port_text):
        return ""
    try:
        port = int(port_text)
    except ValueError:
        return ""
    if port < 1 or port > 65535:
        return ""
    return "%s:%d" % (host, port)


def is_auto_upload(context):
    """讀取是否啟用自動上傳（委派 ocean_app.settings，預設關閉）。"""
    try:
        return bool(app_settings.is_auto_upload(context))
    except Exception:
        return False


def get_server_address(context):
    """讀取目前設定的上傳伺服器位址；未設定或格式異常時退回預設值。"""
    try:
        stored = app_settings.get_upload_server(context)
        normalized = normalize_server_address(stored)
        return normalized if normalized else DEFAULT_SERVER
    except Exception:
        return DEFAULT_SERVER


def get_base_url(server_address):
    """由 IP:port 組出 http://IP:port 基準 URL。"""
    return "http://" + str(server_address).strip()


def get_upload_endpoint(context):
    """取得目前設定的上傳 URL 前綴（http://host:port/upload）。"""
    return get_base_url(get_server_address(context)) + "/upload"


def _parse_server(server_address):
    """將已正規化的位址拆成 (host, port)。"""
    normalized = normalize_server_address(server_address)
    if not normalized:
        raise ValueError("invalid server address: %s" % server_address)
    host, port_text = normalized.rsplit(":", 1)
    return host, int(port_text)


def _content_type(file_name):
    """依副檔名決定 Content-Type（伺服器不限制格式，僅作標示）。"""
    lower = str(file_name).lower()
    if lower.endswith((".jpg", ".jpeg")):
        return "image/jpeg"
    if lower.endswith(".png"):
        return "image/png"
    if lower.endswith(".webp"):
        return "image/webp"
    if lower.endswith(".dng"):
        return "image/x-adobe-dng"
    if lower.endswith((".heic", ".heif")):
        return "image/heic"
    return "application/octet-stream"


def _clean_header(value, max_len=128):
    """清除 header 值的換行/多餘空白並限制長度，避免 log injection。"""
    if value is None:
        return ""
    text = str(value).replace("\r", " ").replace("\n", " ").strip()
    return text[:max_len]


def _format_capture_time(capture_time_ms):
    """把 epoch ms 轉成含時區 ISO 8601 字串（無法轉換回傳空字串）。"""
    try:
        ms = int(capture_time_ms)
        if ms <= 0:
            return ""
        return datetime.fromtimestamp(ms / 1000.0).astimezone().isoformat(
            timespec="seconds")
    except Exception:
        return ""


def _metadata_headers(meta):
    """由拍照 metadata dict 產生上傳 HTTP headers（時間 + 經緯度）。"""
    if not meta:
        return {}
    headers = {}
    time_ms = meta.get("capture_time_ms", 0)
    if time_ms:
        headers["X-Photo-Time-Ms"] = _clean_header(time_ms, 32)
        iso = _format_capture_time(time_ms)
        if iso:
            headers["X-Photo-Time"] = _clean_header(iso, 64)
    lat = _clean_header(meta.get("latitude", ""), 32)
    lon = _clean_header(meta.get("longitude", ""), 32)
    if lat:
        headers["X-Photo-Lat"] = lat
    if lon:
        headers["X-Photo-Lon"] = lon
    return headers


def _metadata_log(meta):
    """產生附加在 App log 的拍照時間/經緯度文字。"""
    if not meta:
        return ""
    time_text = _format_capture_time(meta.get("capture_time_ms", 0)) or "-"
    lat = _clean_header(meta.get("latitude", ""), 32) or "-"
    lon = _clean_header(meta.get("longitude", ""), 32) or "-"
    return " capture_time=%s lat=%s lon=%s" % (time_text, lat, lon)


def _photo_meta(capture_time_ms=0, latitude="", longitude=""):
    """建立上傳拍照 metadata dict。"""
    try:
        t = int(capture_time_ms)
    except Exception:
        t = 0
    return {
        "capture_time_ms": t if t > 0 else 0,
        "latitude": _clean_header(latitude, 32),
        "longitude": _clean_header(longitude, 32),
    }


def post_file(server_address, file_path, meta=None):
    """以 HTTP POST 串流上傳檔案，回傳 HTTP 狀態碼（純網路函式，可獨立測試）。"""
    host, port = _parse_server(server_address)
    path = str(file_path)
    name = os.path.basename(path)
    size = os.path.getsize(path)
    conn = http.client.HTTPConnection(host, port, timeout=CONNECT_TIMEOUT_S)
    try:
        conn.connect()
        try:
            if conn.sock is not None:
                conn.sock.settimeout(READ_TIMEOUT_S)
        except Exception:
            pass
        conn.putrequest("POST", "/upload?name=" + quote(name, safe=""))
        conn.putheader("Content-Type", _content_type(name))
        conn.putheader("Content-Length", str(size))
        conn.putheader("Connection", "close")
        for key, value in _metadata_headers(meta).items():
            conn.putheader(key, value)
        conn.endheaders()
        with open(path, "rb") as f:
            while True:
                chunk = f.read(64 * 1024)
                if not chunk:
                    break
                conn.send(chunk)
        resp = conn.getresponse()
        code = resp.status
        try:
            resp.read(1024)
        except Exception:
            pass
        return code
    finally:
        try:
            conn.close()
        except Exception:
            pass


def upload_with_retry(context, file_path, meta=None, attempts=MAX_ATTEMPTS,
                      retry_delay=RETRY_DELAY_S):
    """嘗試上傳並重試；elapsed_ms 為手機端從開始連線到讀完回應的端到端時間。"""
    path = str(file_path)
    last_error = ""
    for attempt in range(1, attempts + 1):
        if not os.path.isfile(path):
            _log(context, "upload aborted: file missing name=%s" % os.path.basename(path))
            return
        server = get_server_address(context)
        started = time.monotonic()
        try:
            code = post_file(server, path, meta)
            elapsed_ms = int(round((time.monotonic() - started) * 1000))
            if 200 <= code < 300:
                _log(context, "upload OK name=%s size=%d attempt=%d server=%s elapsed_ms=%d%s"
                     % (os.path.basename(path), os.path.getsize(path), attempt, server,
                        elapsed_ms, _metadata_log(meta)))
                return
            last_error = "HTTP %d" % code
            _log(context, "upload failed name=%s attempt=%d/%d server=%s elapsed_ms=%d error=%s"
                 % (os.path.basename(path), attempt, attempts, server, elapsed_ms, last_error))
        except Exception as e:
            elapsed_ms = int(round((time.monotonic() - started) * 1000))
            last_error = str(e) or e.__class__.__name__
            _log(context, "upload failed name=%s attempt=%d/%d server=%s elapsed_ms=%d error=%s"
                 % (os.path.basename(path), attempt, attempts, server, elapsed_ms, last_error))
        if attempt < attempts:
            try:
                time.sleep(retry_delay)
            except Exception:
                return
    _log(context, "upload GIVE UP name=%s error=%s" % (os.path.basename(path), last_error))


def _worker_loop():
    """背景上傳執行緒：依序處理佇列中的檔案。"""
    while True:
        context, path, meta = _upload_queue.get()
        try:
            upload_with_retry(context, path, meta)
        except Exception as e:
            _log(context, "upload worker error name=%s error=%s"
                 % (os.path.basename(path), e))
        finally:
            _upload_queue.task_done()


def _ensure_worker():
    """延遲啟動單一背景上傳執行緒（daemon）。"""
    global _worker_thread
    with _worker_lock:
        if _worker_thread is None or not _worker_thread.is_alive():
            _worker_thread = threading.Thread(
                target=_worker_loop, name="OceanSegUploadPy", daemon=True)
            _worker_thread.start()


def enqueue(context, file_path, capture_time_ms=0, latitude="", longitude=""):
    """將圖片與拍照時間/經緯度排入背景上傳佇列；成功排入回傳 True。"""
    try:
        path = str(file_path)
        if not os.path.isfile(path) or os.path.getsize(path) <= 0:
            return False
        if not is_auto_upload(context):
            return False
        lower = path.lower()
        # JSON、耗時檔與暫存檔不上傳
        if lower.endswith((".json", ".timing", ".part")):
            return False
        meta = _photo_meta(capture_time_ms, latitude, longitude)
        try:
            app_context = context.getApplicationContext()
        except Exception:
            app_context = context
        _log(app_context, "upload queued name=%s size=%d server=%s%s"
             % (os.path.basename(path), os.path.getsize(path),
                get_server_address(app_context), _metadata_log(meta)))
        _ensure_worker()
        _upload_queue.put((app_context, path, meta))
        return True
    except Exception as e:
        _log(context, "upload enqueue failed: %s" % e)
        return False


def _test_connection_to_server(server):
    """對指定伺服器送 GET /health，回傳 (顯示文字, elapsed_ms)。"""
    health_url = get_base_url(server) + "/health"
    started = time.monotonic()
    conn = None
    try:
        host, port = _parse_server(server)
        conn = http.client.HTTPConnection(host, port, timeout=HEALTH_TIMEOUT_S)
        conn.request("GET", "/health", headers={"Connection": "close"})
        resp = conn.getresponse()
        body = resp.read(1024).decode("utf-8", "replace").strip()
        elapsed_ms = int(round((time.monotonic() - started) * 1000))
        if 200 <= resp.status < 300:
            suffix = (" 回應 " + body) if body else ""
            return ("連線正常（HTTP %d，%dms）：%s%s"
                    % (resp.status, elapsed_ms, health_url, suffix)), elapsed_ms
        return ("伺服器回應異常（HTTP %d）：%s"
                % (resp.status, health_url)), elapsed_ms
    except Exception as e:
        elapsed_ms = int(round((time.monotonic() - started) * 1000))
        msg = str(e) or e.__class__.__name__
        return ("連線失敗：%s（%s）" % (health_url, msg)), elapsed_ms
    finally:
        if conn is not None:
            try:
                conn.close()
            except Exception:
                pass


def test_connection(context):
    """測試目前設定的伺服器是否可連線（同步，呼叫端需在背景執行緒執行）。"""
    server = get_server_address(context)
    result, elapsed_ms = _test_connection_to_server(server)
    _log(context, "health test server=%s elapsed_ms=%d result=%s"
         % (server, elapsed_ms, result))
    return result
