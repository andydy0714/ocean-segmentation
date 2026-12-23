"""Docker SITL 測試共用常數、subprocess 與 Docker 容器控制。"""
from __future__ import annotations

import ipaddress
import os
import pathlib
import shutil
import socket
import subprocess


APP_PKG = "com.ocean.segmentation"
ACCESSIBILITY_COMPONENT = (
    "com.ocean.segmentation/com.ocean.segmentation.CaptureAccessibilityService"
)
DEFAULT_CONTAINER = "allswell_embedded_interview-sitl-1"
SITL_CONTROL_PORT = 5760
SITL_PHONE_PORT = 5762
PHONE_LOG_PATH = "/sdcard/Android/data/com.ocean.segmentation/files/capture_log.txt"
PREFS_PATH = "shared_prefs/auto_capture_50mp_prefs.xml"


def run(cmd, check=False, timeout=None):
    """執行外部命令並回傳 CompletedProcess（文字輸出以 UTF-8 解碼）。"""
    try:
        return subprocess.run(
            cmd,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
            check=check,
        )
    except subprocess.TimeoutExpired as e:
        return subprocess.CompletedProcess(cmd, 124, e.stdout or "", e.stderr or "timeout")


def find_adb():
    """找出 adb 執行檔（PATH、ANDROID_HOME 或常見安裝位置）。"""
    candidates = [shutil.which("adb")]
    for var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        root = os.environ.get(var)
        if root:
            candidates.append(str(pathlib.Path(root) / "platform-tools" / "adb.exe"))
            candidates.append(str(pathlib.Path(root) / "platform-tools" / "adb"))
    local = os.environ.get("LOCALAPPDATA")
    if local:
        candidates.append(str(pathlib.Path(local) / "Android" / "Sdk" / "platform-tools" / "adb.exe"))
    candidates.append(r"D:\Android\Sdk\platform-tools\adb.exe")
    for candidate in candidates:
        if candidate and pathlib.Path(candidate).is_file():
            return str(candidate)
    raise RuntimeError("找不到 adb，請確認已安裝 Android platform-tools 並加入 Path")


def detect_local_ip():
    """取得電腦連外（Wi-Fi）區網 IP，供手機連線使用。"""
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        sock.connect(("8.8.8.8", 80))
        return sock.getsockname()[0]
    except Exception:
        return socket.gethostbyname(socket.gethostname())
    finally:
        sock.close()


def validate_ipv4(value):
    """檢查並回傳合法 IPv4 字串。"""
    return str(ipaddress.IPv4Address(value))


def ensure_docker_sitl(container, reset):
    """確認 Docker 容器存在、可選擇重啟，並檢查 5762 埠映射。"""
    info = run(["docker", "inspect", "-f", "{{.State.Running}}", container])
    if info.returncode != 0:
        raise RuntimeError(
            "找不到 Docker 容器 %s，請先啟動 desktop 專案的 SITL 容器" % container
        )
    running = info.stdout.strip().lower() == "true"
    if reset:
        print("[DOCKER] 重啟容器 %s（重置 SITL 狀態）..." % container)
        result = run(["docker", "restart", container], timeout=60)
        if result.returncode != 0:
            raise RuntimeError("docker restart 失敗：%s" % (result.stderr or result.stdout).strip())
    elif not running:
        print("[DOCKER] 啟動容器 %s ..." % container)
        result = run(["docker", "start", container], timeout=60)
        if result.returncode != 0:
            raise RuntimeError("docker start 失敗：%s" % (result.stderr or result.stdout).strip())
    ports = run(["docker", "port", container, "5762/tcp"])
    print("[DOCKER] 5762/tcp 映射：%s" % (ports.stdout.strip() or "(查不到，仍嘗試執行)"))
