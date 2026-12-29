#!/usr/bin/env python3
r"""最簡地面站照片接收伺服器：接收手機 HTTP POST 的圖片。

用法：
    python ground_station\photo_upload_server.py
    python ground_station\photo_upload_server.py --port 9000
    curl --data-binary @test.jpg "http://10.223.0.10:8000/upload?name=test.jpg"
"""
import argparse
import os
import time
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

HOST = "0.0.0.0"
PORT = 8000
UPLOAD_DIR = Path(__file__).resolve().parent / "uploads"
# 放大單檔上限以容納 50MP DNG/RAW（約 130–200MB），一般辨識結果 JPEG 約數 MB
MAX_BYTES = 512 * 1024 * 1024


def log(message):
    """輸出帶時間戳的單行日誌到終端機（flush 讓執行中可立即看到）。"""
    ts = datetime.now().strftime("%Y-%m-%d %H:%M:%S.%f")[:-3]
    print("[%s] %s" % (ts, message), flush=True)


def clean_header(value, max_len=128):
    """清理 HTTP header 值，移除換行並限制長度，避免 log injection。"""
    if value is None:
        return ""
    text = str(value).replace("\r", " ").replace("\n", " ").strip()
    return text[:max_len]


class UploadHandler(BaseHTTPRequestHandler):
    # 關閉 BaseHTTPRequestHandler 預設的簡短 stderr 日誌，統一由 log() 輸出
    def log_message(self, fmt, *args):
        pass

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
        path = urlparse(self.path).path
        if path == "/health":
            log("[GET] /health from %s -> 200 OK" % self.client_address[0])
            self.reply(200, "OK\n")
        else:
            log("[GET] %s from %s -> 404 Not Found" % (path, self.client_address[0]))
            self.reply(404, "Not Found\n")

    # 接收圖片：POST /upload?name=test.jpg，先寫 .part 再原子改名
    def do_POST(self):
        started = time.monotonic()
        parsed = urlparse(self.path)
        client = self.client_address[0]
        if parsed.path != "/upload":
            log("[POST] %s from %s -> 404 Not Found" % (parsed.path, client))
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
            log("[POST] /upload rejected from %s name=%s content_length=%d"
                % (client, name, size))
            self.reply(413, "Invalid or too large Content-Length\n")
            return
        # 拍照時間與經緯度由手機放在 HTTP header（X-Photo-Time / X-Photo-Lat / X-Photo-Lon）
        photo_time = clean_header(self.headers.get("X-Photo-Time", ""), 64)
        if not photo_time:
            time_ms = clean_header(self.headers.get("X-Photo-Time-Ms", ""), 32)
            if time_ms:
                photo_time = time_ms + "ms"
        lat = clean_header(self.headers.get("X-Photo-Lat", ""), 32)
        lon = clean_header(self.headers.get("X-Photo-Lon", ""), 32)
        meta_text = " time=%s lat=%s lon=%s" % (photo_time or "-", lat or "-", lon or "-")
        log("[POST] /upload from %s name=%s size=%d bytes%s"
            % (client, name, size, meta_text))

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
            # 電腦端 elapsed_ms：從進入 do_POST 到檔案寫完改名（接收時間，不含 TCP 連線建立）
            elapsed_ms = (time.monotonic() - started) * 1000.0
            log("[UPLOAD OK] saved=%s size=%d bytes from=%s elapsed_ms=%.0f%s"
                % (dst.name, size, client, elapsed_ms, meta_text))
            self.reply(200, "OK %s %d\n" % (dst.name, size))
        except Exception as e:
            elapsed_ms = (time.monotonic() - started) * 1000.0
            log("[UPLOAD FAIL] name=%s from=%s elapsed_ms=%.0f error=%s%s"
                % (name, client, elapsed_ms, e, meta_text))
            try:
                part.unlink()
            except Exception:
                pass
            self.reply(500, "Upload failed: %s\n" % e)


def main():
    global PORT
    parser = argparse.ArgumentParser(description="接收手機 App 自動上傳的辨識結果圖片")
    parser.add_argument("--port", type=int, default=PORT,
                        help="監聽 port（預設 8000，需與 App 設定 → 自動辨識設定 → 上傳伺服器位址一致）")
    args = parser.parse_args()
    if not (1 <= args.port <= 65535):
        parser.error("port 必須介於 1 到 65535")
    PORT = args.port
    log("[SERVER] Listening on http://%s:%d/upload (upload_dir=%s, max_bytes=%d)"
        % (HOST, PORT, UPLOAD_DIR, MAX_BYTES))
    server = ThreadingHTTPServer((HOST, PORT), UploadHandler)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        log("[SERVER] Stopping")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
