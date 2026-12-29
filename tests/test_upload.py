# -*- coding: utf-8 -*-
"""Python 上傳模組單元測試（位址驗證、SharedPreferences 讀取、實際 HTTP GET/POST）。"""

import pathlib
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "android" / "app" / "src" / "main" / "python"))

from ocean_app import upload  # noqa: E402


class FakeEditor:
    """模擬 SharedPreferences.Editor。"""

    def __init__(self, prefs):
        self.prefs = prefs

    def putBoolean(self, key, value):
        self.prefs.data[key] = bool(value)
        return self

    def putString(self, key, value):
        self.prefs.data[key] = str(value)
        return self

    def apply(self):
        pass


class FakePrefs:
    """模擬 SharedPreferences。"""

    def __init__(self, data=None):
        self.data = dict(data or {})

    def getBoolean(self, key, default):
        return bool(self.data.get(key, default))

    def getString(self, key, default):
        return str(self.data.get(key, default))

    def edit(self):
        return FakeEditor(self)


class FakeContext:
    """模擬 Android Context 的最小介面。"""

    def __init__(self, prefs):
        self.prefs = prefs

    def getSharedPreferences(self, name, mode):
        return self.prefs

    def getApplicationContext(self):
        return self


class UploadHttpHandler(BaseHTTPRequestHandler):
    """測試用接收伺服器：記錄 GET/POST 內容。"""

    received = []
    server_version = "UploadTest/1.0"

    def log_message(self, fmt, *args):
        pass

    def do_GET(self):
        if self.path == "/health":
            body = b"OK\n"
            self.send_response(200)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        else:
            self.send_response(404)
            self.end_headers()

    def do_POST(self):
        size = int(self.headers.get("Content-Length", "0"))
        body = self.rfile.read(size)
        UploadHttpHandler.received.append((self.path, body, dict(self.headers)))
        reply = b"OK\n"
        self.send_response(200)
        self.send_header("Content-Length", str(len(reply)))
        self.end_headers()
        self.wfile.write(reply)


class UploadTest(unittest.TestCase):
    """上傳模組測試。"""

    def setUp(self):
        UploadHttpHandler.received = []
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), UploadHttpHandler)
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()

    def test_normalize_server_address(self):
        self.assertEqual(upload.normalize_server_address(None), upload.DEFAULT_SERVER)
        self.assertEqual(upload.normalize_server_address(""), upload.DEFAULT_SERVER)
        self.assertEqual(upload.normalize_server_address("  "), upload.DEFAULT_SERVER)
        self.assertEqual(upload.normalize_server_address(" 10.223.0.10:9000 "),
                         "10.223.0.10:9000")
        self.assertEqual(upload.normalize_server_address("http://10.223.0.10:8000/"),
                         "10.223.0.10:8000")
        self.assertEqual(upload.normalize_server_address("10.223.0.10"), "")
        self.assertEqual(upload.normalize_server_address("10.223.0.10:0"), "")
        self.assertEqual(upload.normalize_server_address("10.223.0.10:70000"), "")
        self.assertEqual(upload.normalize_server_address("bad host:8000"), "")
        self.assertEqual(upload.normalize_server_address("10.223.0.10:abc"), "")

    def test_prefs_and_endpoint(self):
        ctx = FakeContext(FakePrefs({}))
        self.assertFalse(upload.is_auto_upload(ctx))
        self.assertEqual(upload.get_server_address(ctx), upload.DEFAULT_SERVER)
        self.assertEqual(upload.get_upload_endpoint(ctx),
                         "http://%s/upload" % upload.DEFAULT_SERVER)
        ctx = FakeContext(FakePrefs({"auto_upload": True, "upload_server": "10.0.0.5:9000"}))
        self.assertTrue(upload.is_auto_upload(ctx))
        self.assertEqual(upload.get_server_address(ctx), "10.0.0.5:9000")
        self.assertEqual(upload.get_upload_endpoint(ctx), "http://10.0.0.5:9000/upload")
        # 儲存值格式錯誤時退回預設
        ctx = FakeContext(FakePrefs({"upload_server": "broken"}))
        self.assertEqual(upload.get_server_address(ctx), upload.DEFAULT_SERVER)

    def test_post_file(self):
        server = "127.0.0.1:%d" % self.port
        with tempfile.NamedTemporaryFile(suffix=".jpg", delete=False) as f:
            f.write(b"fake-jpeg-bytes")
            path = f.name
        try:
            code = upload.post_file(server, path)
        finally:
            import os
            os.unlink(path)
        self.assertEqual(code, 200)
        self.assertEqual(len(UploadHttpHandler.received), 1)
        req_path, body, _headers = UploadHttpHandler.received[0]
        self.assertTrue(req_path.startswith("/upload?name="))
        self.assertTrue(req_path.endswith(".jpg"))
        self.assertEqual(body, b"fake-jpeg-bytes")

    def test_post_file_photo_metadata_headers(self):
        server = "127.0.0.1:%d" % self.port
        with tempfile.NamedTemporaryFile(suffix=".jpg", delete=False) as f:
            f.write(b"fake-jpeg")
            path = f.name
        meta = upload._photo_meta(1798514000000, "22.123456", "114.123456")
        try:
            code = upload.post_file(server, path, meta)
        finally:
            import os
            os.unlink(path)
        self.assertEqual(code, 200)
        headers = UploadHttpHandler.received[0][2]
        self.assertEqual(headers.get("X-Photo-Time-Ms"), "1798514000000")
        self.assertIn("X-Photo-Time", headers)
        self.assertEqual(headers.get("X-Photo-Lat"), "22.123456")
        self.assertEqual(headers.get("X-Photo-Lon"), "114.123456")

    def test_health_ok_and_failure(self):
        result, elapsed = upload._test_connection_to_server("127.0.0.1:%d" % self.port)
        self.assertTrue(result.startswith("連線正常"))
        self.assertIn("HTTP 200", result)
        self.assertGreaterEqual(elapsed, 0)
        # 關閉伺服器後連線應失敗
        self.server.shutdown()
        self.server.server_close()
        result, elapsed = upload._test_connection_to_server("127.0.0.1:%d" % self.port)
        self.assertTrue(result.startswith("連線失敗"))
        self.assertGreaterEqual(elapsed, 0)


if __name__ == "__main__":
    unittest.main()
