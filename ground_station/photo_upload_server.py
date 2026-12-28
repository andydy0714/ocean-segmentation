#!/usr/bin/env python3
r"""最簡地面站照片接收伺服器：接收手機 HTTP POST 的圖片。

用法：
    python ground_station\photo_upload_server.py
    curl --data-binary @test.jpg "http://10.223.0.10:8000/upload?name=test.jpg"
"""
import os
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

HOST = "0.0.0.0"
PORT = 8000
UPLOAD_DIR = Path(__file__).resolve().parent / "uploads"
# 放大單檔上限以容納 50MP DNG/RAW（約 130–200MB），一般辨識結果 JPEG 約數 MB
MAX_BYTES = 512 * 1024 * 1024


class UploadHandler(BaseHTTPRequestHandler):
    # 回傳簡短文字回應
    def reply(self, code, text):
        data = text.encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    # 健康檢查：GET /health
    def do_GET(self):
        if urlparse(self.path).path == "/health":
            self.reply(200, "OK\n")
        else:
            self.reply(404, "Not Found\n")

    # 接收圖片：POST /upload?name=test.jpg，先寫 .part 再原子改名
    def do_POST(self):
        parsed = urlparse(self.path)
        if parsed.path != "/upload":
            self.reply(404, "Not Found\n")
            return
        name = os.path.basename(parse_qs(parsed.query).get("name", ["photo.jpg"])[0])
        if not name:
            name = "photo.jpg"
        try:
            size = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            size = 0
        if size <= 0 or size > MAX_BYTES:
            self.reply(413, "Invalid or too large Content-Length\n")
            return

        UPLOAD_DIR.mkdir(parents=True, exist_ok=True)
        dst = UPLOAD_DIR / name
        if dst.exists():
            dst = UPLOAD_DIR / (time.strftime("%Y%m%d_%H%M%S_") + name)
        part = dst.with_name(dst.name + ".part")
        try:
            with open(part, "wb") as f:
                remaining = size
                while remaining > 0:
                    chunk = self.rfile.read(min(65536, remaining))
                    if not chunk:
                        raise IOError("client closed connection")
                    f.write(chunk)
                    remaining -= len(chunk)
            os.replace(part, dst)
            print("收到 %s (%d bytes) 來自 %s" % (dst.name, size, self.client_address[0]), flush=True)
            self.reply(200, "OK %s %d\n" % (dst.name, size))
        except Exception as e:
            try:
                part.unlink()
            except Exception:
                pass
            self.reply(500, "Upload failed: %s\n" % e)


print("Listening on http://%s:%d/upload (儲存到 %s)" % (HOST, PORT, UPLOAD_DIR), flush=True)
ThreadingHTTPServer((HOST, PORT), UploadHandler).serve_forever()
