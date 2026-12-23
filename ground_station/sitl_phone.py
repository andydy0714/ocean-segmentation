"""Docker SITL 測試：adb 手機設定、重啟無障礙服務與 log 輪詢。"""
from __future__ import annotations

import os
import pathlib
import re
import shutil
import socket
import subprocess
import time

from sitl_common import (
    ACCESSIBILITY_COMPONENT,
    APP_PKG,
    PHONE_LOG_PATH,
    PREFS_PATH,
    find_adb,
    run,
)


class PhoneController:
    """透過 adb 設定手機 App 的 SITL TCP client 並讀取/清理狀態。"""

    def __init__(self, adb, device, pc_ip, phone_port):
        self.adb = adb
        self.device = device
        self.pc_ip = pc_ip
        self.phone_port = phone_port
        self.orig_accessibility = None
        self.orig_accessibility_enabled = None
        self.configured = False

    def sh(self, args, timeout=20):
        """執行 adb shell 命令並回傳結果。"""
        cmd = [self.adb]
        if self.device:
            cmd += ["-s", self.device]
        cmd += args
        return run(cmd, timeout=timeout)

    def select_device(self):
        """選擇第一個 state=device 的 adb 裝置，找不到就報錯。"""
        result = run([self.adb, "devices"])
        for line in result.stdout.splitlines()[1:]:
            parts = line.split()
            if len(parts) >= 2 and parts[1] == "device":
                self.device = parts[0]
                return
        raise RuntimeError("找不到已連線的 adb 裝置，請確認手機 USB 偵錯已開啟")

    def setup(self):
        """授予權限、寫入 fc_tcp.txt 並重新綁定無障礙服務。"""
        if not self.device:
            self.select_device()
        check = self.sh(["shell", "pm", "path", APP_PKG])
        if check.returncode != 0:
            raise RuntimeError("手機尚未安裝 OceanSeg，請先安裝 app-debug.apk")
        # 區域網路權限（Android 17）與背景開相機的懸浮視窗權限
        self.sh(["shell", "pm", "grant", APP_PKG, "android.permission.ACCESS_LOCAL_NETWORK"])
        self.sh(["shell", "appops", "set", APP_PKG, "SYSTEM_ALERT_WINDOW", "allow"])
        # 寫入 App 私有目錄 files/fc_tcp.txt（主執行緒 startFcTransports 會讀取）
        target = "%s:%d" % (self.pc_ip, self.phone_port)
        write_cmd = (
            "run-as %s sh -c 'mkdir -p files; echo %s > files/fc_tcp.txt'"
            % (APP_PKG, target)
        )
        result = self.sh(["shell", write_cmd])
        if result.returncode != 0:
            raise RuntimeError("寫入 fc_tcp.txt 失敗：%s" % (result.stderr or result.stdout).strip())
        self.orig_accessibility = self.sh(
            ["shell", "settings", "get", "secure", "enabled_accessibility_services"]
        ).stdout.strip()
        self.orig_accessibility_enabled = self.sh(
            ["shell", "settings", "get", "secure", "accessibility_enabled"]
        ).stdout.strip()
        self.configured = True
        self.reload_service()
        print("[PHONE] 已設定 SITL 目標 %s 並重啟無障礙服務" % target)

    def reload_service(self):
        """透過無障礙設定切換，讓 CaptureAccessibilityService 重新 onCreate 讀取設定。"""
        original = self.orig_accessibility or ""
        parts = [p.strip() for p in original.split(":") if p.strip() and p.strip() != "null"]
        if ACCESSIBILITY_COMPONENT not in parts:
            parts.append(ACCESSIBILITY_COMPONENT)
        without_ours = ":".join([p for p in parts if p != ACCESSIBILITY_COMPONENT])
        # 先清空 logcat，方便確認新的 FC TCP client 是否連上
        self.sh(["logcat", "-c"])
        self.sh([
            "shell", "settings", "put", "secure",
            "enabled_accessibility_services", without_ours or "null",
        ])
        time.sleep(0.8)
        self.sh([
            "shell", "settings", "put", "secure",
            "enabled_accessibility_services", ":".join(parts),
        ])
        self.sh(["shell", "settings", "put", "secure", "accessibility_enabled", "1"])
        time.sleep(1.0)

    def wait_tcp_connected(self, timeout=15.0):
        """確認手機 logcat 出現 FC TCP client connected，代表 App 已連上 SITL。"""
        target = "FC TCP client connected %s:%d" % (self.pc_ip, self.phone_port)
        deadline = time.time() + timeout
        last_log = ""
        while time.time() < deadline:
            result = run([self.adb] + (["-s", self.device] if self.device else [])
                         + ["logcat", "-d", "-v", "time", "-s", "AutoCapture50MP"])
            last_log = result.stdout
            if target in last_log:
                print("[PHONE] %s" % target)
                return True
            time.sleep(0.5)
        print("[PHONE] 尚未看到 TCP client 連線，最近 log：")
        for line in last_log.splitlines()[-15:]:
            print("  " + line)
        return False

    def read_prefs_delay_ms(self):
        """讀取 App 的解鎖電機後延遲設定（毫秒），讀不到時回傳預設 10000。"""
        result = self.sh(["shell", "run-as", APP_PKG, "cat", PREFS_PATH])
        match = re.search(r'name="takeoff_auto_start_delay_ms" value="(\d+)"', result.stdout)
        return int(match.group(1)) if match else 10000

    def log_tail(self, lines=200):
        """取得手機 capture_log.txt 最後幾行。"""
        result = self.sh(["shell", "tail", "-n", str(lines), PHONE_LOG_PATH])
        return result.stdout if result.returncode == 0 else ""

    def cleanup(self, keep_config):
        """移除 fc_tcp.txt 並還原原本的無障礙服務設定。"""
        if not self.configured or keep_config:
            return
        try:
            self.sh(["shell", "run-as %s sh -c 'rm -f files/fc_tcp.txt'" % APP_PKG])
            self.sh(["shell", "settings", "put", "secure",
                     "enabled_accessibility_services", "null"])
            time.sleep(0.6)
            original = (self.orig_accessibility or "").strip()
            if original and original != "null":
                self.sh(["shell", "settings", "put", "secure",
                         "enabled_accessibility_services", original])
            if self.orig_accessibility_enabled in ("0", "1"):
                self.sh(["shell", "settings", "put", "secure",
                         "accessibility_enabled", self.orig_accessibility_enabled])
            print("[PHONE] 已移除 fc_tcp.txt 並還原無障礙設定")
        except Exception as e:
            print("[PHONE] cleanup 警告：%s" % e)


class PhoneLogTailer:
    """輪詢手機 capture_log.txt，只印出新增日誌行。"""

    def __init__(self, phone):
        self.phone = phone
        self.last_line = ""

    def prime(self):
        """先讀取目前最後一行，避免重複印出舊 log。"""
        lines = [l for l in self.phone.log_tail(80).splitlines() if l.strip()]
        self.last_line = lines[-1] if lines else ""

    def poll(self):
        """讀取新日誌並以 [PHONE] 前綴印出。"""
        lines = [l for l in self.phone.log_tail(200).splitlines() if l.strip()]
        if not lines:
            return
        start = 0
        if self.last_line:
            for idx in range(len(lines) - 1, -1, -1):
                if lines[idx] == self.last_line:
                    start = idx + 1
                    break
        for line in lines[start:]:
            print("[PHONE] " + line)
        self.last_line = lines[-1]
