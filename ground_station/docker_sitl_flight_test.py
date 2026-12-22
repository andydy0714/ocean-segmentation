#!/usr/bin/env python3
"""用 Docker 內的 ArduPilot SITL 模擬真實飛控（不需要 adb forward）。

流程：
1. （可選）重啟 Docker SITL 容器，取得乾淨的模擬飛行狀態
2. 透過 adb 在手機 App 私有目錄寫入 files/fc_tcp.txt = 電腦區網IP:5762
   並重新綁定無障礙服務，讓 App 以 TCP client 連上電腦的 Docker SITL
3. 電腦端連 SITL 的 5760 控制端：等待 EKF -> GUIDED -> 解鎖電機 ->（可起飛）-> 等待 -> RTL/上鎖
4. 同步顯示手機 capture_log.txt，最後移除 fc_tcp.txt 避免手機平時一直重連

用法（在專案根目錄執行）：
    .venv\\Scripts\\python.exe ground_station\\docker_sitl_flight_test.py
    .venv\\Scripts\\python.exe ground_station\\docker_sitl_flight_test.py --arm-only --hold 20
    .venv\\Scripts\\python.exe ground_station\\docker_sitl_flight_test.py --no-reset --pc-ip 192.168.68.60

注意：
- 手機需已開啟 OceanSeg 無障礙服務、所有檔案存取權與區域網路權限。
- Docker 容器的 5760/5762 需映射到主機 0.0.0.0（預設 desktop 專案設定即如此）。
- 手機與電腦需在同一個 Wi-Fi 區網。
- 飛控若設定「解鎖電機後延遲 10 分鐘」，請加大 --hold 或等腳本自動依手機設定延長。
"""
from __future__ import annotations

import argparse
import ipaddress
import os
import pathlib
import re
import shutil
import socket
import subprocess
import sys
import time

from pymavlink import mavutil

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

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


# ---------------- SITL / MAVLink 控制端 ----------------

def connect_sitl(timeout=45.0):
    """連線 Docker SITL 的 5760 控制埠並等待心跳。"""
    deadline = time.time() + timeout
    last_error = None
    while time.time() < deadline:
        conn = None
        try:
            conn = mavutil.mavlink_connection(
                "tcp:127.0.0.1:%d" % SITL_CONTROL_PORT,
                source_system=255,
                source_component=190,
            )
            hb = conn.wait_heartbeat(timeout=5)
            if hb is not None:
                conn.mav.request_data_stream_send(
                    conn.target_system,
                    conn.target_component,
                    mavutil.mavlink.MAV_DATA_STREAM_ALL,
                    4,
                    1,
                )
                print("[SITL] 已連上 5760，heartbeat type=%d" % hb.type)
                return conn
        except Exception as e:
            last_error = e
        if conn is not None:
            try:
                conn.close()
            except Exception:
                pass
        time.sleep(1.0)
    raise RuntimeError("連不上 Docker SITL 5760：%s" % last_error)


def wait_ekf_ready(conn, timeout=120.0):
    """等待 EKF 融合旗標齊全且無異常，表示可解鎖起飛。"""
    required = (
        mavutil.mavlink.EKF_ATTITUDE
        | mavutil.mavlink.EKF_VELOCITY_HORIZ
        | mavutil.mavlink.EKF_VELOCITY_VERT
        | mavutil.mavlink.EKF_POS_HORIZ_REL
        | mavutil.mavlink.EKF_POS_HORIZ_ABS
        | mavutil.mavlink.EKF_POS_VERT_ABS
        | mavutil.mavlink.EKF_PRED_POS_HORIZ_REL
    )
    error_flags = mavutil.mavlink.EKF_CONST_POS_MODE
    deadline = time.time() + timeout
    print("[SITL] 等待 EKF 收斂（最多 %ds）..." % int(timeout))
    while time.time() < deadline:
        remaining = deadline - time.time()
        msg = conn.recv_match(type="EKF_STATUS_REPORT", blocking=True,
                              timeout=min(2.0, max(0.1, remaining)))
        if msg is not None and (msg.flags & required) == required \
                and (msg.flags & error_flags) == 0:
            print("[SITL] EKF READY")
            return
    raise RuntimeError("等待 EKF 收斂逾時")


def set_mode(conn, mode_name, timeout=15.0):
    """切換 ArduCopter 飛行模式並以 ACK 與 HEARTBEAT 確認。"""
    mode_id = conn.mode_mapping()[mode_name]
    print("[SITL] 切換模式 %s ..." % mode_name)
    conn.mav.command_long_send(
        conn.target_system,
        conn.target_component,
        mavutil.mavlink.MAV_CMD_DO_SET_MODE,
        0,
        mavutil.mavlink.MAV_MODE_FLAG_CUSTOM_MODE_ENABLED,
        mode_id,
        0, 0, 0, 0, 0,
    )
    deadline = time.time() + timeout
    ack = conn.recv_match(
        type="COMMAND_ACK",
        condition="COMMAND_ACK.command == %d" % mavutil.mavlink.MAV_CMD_DO_SET_MODE,
        blocking=True,
        timeout=timeout,
    )
    if ack is None:
        raise RuntimeError("切換模式等待 COMMAND_ACK 逾時")
    if ack.result != mavutil.mavlink.MAV_RESULT_ACCEPTED:
        raise RuntimeError("切換模式被拒絕 result=%s" % ack.result)
    while time.time() < deadline:
        hb = conn.recv_match(type="HEARTBEAT", blocking=True, timeout=1.0)
        if hb is not None and hb.get_srcSystem() == conn.target_system \
                and hb.custom_mode == mode_id:
            print("[SITL] 模式 %s 已生效" % mode_name)
            return
    raise RuntimeError("等待模式 %s 生效逾時" % mode_name)


def set_armed(conn, armed, timeout=30.0):
    """送出解鎖/上鎖命令並確認 COMMAND_ACK 與心跳狀態。"""
    want = 1 if armed else 0
    print("[SITL] %s電機..." % ("解鎖" if armed else "上鎖"))
    conn.mav.command_long_send(
        conn.target_system,
        conn.target_component,
        mavutil.mavlink.MAV_CMD_COMPONENT_ARM_DISARM,
        0,
        want,
        0, 0, 0, 0, 0, 0,
    )
    ack = conn.recv_match(
        type="COMMAND_ACK",
        condition="COMMAND_ACK.command == %d"
        % mavutil.mavlink.MAV_CMD_COMPONENT_ARM_DISARM,
        blocking=True,
        timeout=timeout,
    )
    if ack is None:
        raise RuntimeError("等待電機命令 ACK 逾時")
    if ack.result != mavutil.mavlink.MAV_RESULT_ACCEPTED:
        raise RuntimeError("電機命令被拒絕 result=%s" % ack.result)
    deadline = time.time() + timeout
    while time.time() < deadline:
        hb = conn.recv_match(type="HEARTBEAT", blocking=True, timeout=1.0)
        if hb is None:
            continue
        is_armed = bool(hb.base_mode & mavutil.mavlink.MAV_MODE_FLAG_SAFETY_ARMED)
        if is_armed == bool(armed):
            print("[SITL] %s成功 time=%s" % ("解鎖" if armed else "上鎖",
                                             time.strftime("%H:%M:%S")))
            return
    raise RuntimeError("等待電機狀態切換逾時")


def takeoff(conn, altitude_m, timeout=60.0):
    """送出起飛命令並等待相對高度到達目標 ±0.5m。"""
    print("[SITL] 起飛至 %.1fm ..." % altitude_m)
    conn.mav.command_long_send(
        conn.target_system,
        conn.target_component,
        mavutil.mavlink.MAV_CMD_NAV_TAKEOFF,
        0,
        0, 0, 0, 0, 0, 0,
        altitude_m,
    )
    ack = conn.recv_match(
        type="COMMAND_ACK",
        condition="COMMAND_ACK.command == %d" % mavutil.mavlink.MAV_CMD_NAV_TAKEOFF,
        blocking=True,
        timeout=timeout,
    )
    if ack is None:
        raise RuntimeError("等待起飛 ACK 逾時")
    if ack.result != mavutil.mavlink.MAV_RESULT_ACCEPTED:
        raise RuntimeError("起飛命令被拒絕 result=%s" % ack.result)
    start = time.time()
    last_print = 0.0
    while time.time() - start < timeout:
        pos = conn.recv_match(type="GLOBAL_POSITION_INT", blocking=True, timeout=2.0)
        if pos is None:
            continue
        alt = pos.relative_alt / 1000.0
        now = time.time()
        if now - last_print >= 1.0:
            print("[SITL] 高度 %.2fm" % alt)
            last_print = now
        if abs(alt - altitude_m) <= 0.5:
            print("[SITL] REACHED %.2fm @ %s" % (alt, time.strftime("%H:%M:%S")))
            return
    raise RuntimeError("起飛逾時")


def wait_disarmed(conn, timeout=120.0):
    """等待飛控心跳變為未解鎖（著陸上鎖）。"""
    deadline = time.time() + timeout
    while time.time() < deadline:
        hb = conn.recv_match(type="HEARTBEAT", blocking=True, timeout=2.0)
        if hb is None:
            continue
        if not (hb.base_mode & mavutil.mavlink.MAV_MODE_FLAG_SAFETY_ARMED):
            print("[SITL] 已著陸並上鎖 @ %s" % time.strftime("%H:%M:%S"))
            return
    raise RuntimeError("等待上鎖逾時")


def hold_and_tail(conn, seconds, tailer):
    """等待指定秒數，期間每秒檢查手機 capture_log 新內容。"""
    print("[SITL] 保持狀態 %.1f 秒（期間手機應依延遲開始拍照）..." % seconds)
    end = time.time() + seconds
    next_report = time.time() + 5.0
    while time.time() < end:
        if tailer is not None:
            tailer.poll()
        # 非阻塞更新最後高度，方便觀察
        pos = conn.recv_match(type="GLOBAL_POSITION_INT", blocking=False)
        if pos is not None and time.time() >= next_report:
            print("[SITL] 目前高度 %.2fm" % (pos.relative_alt / 1000.0))
            next_report = time.time() + 5.0
        time.sleep(0.5)
    if tailer is not None:
        tailer.poll()


def main():
    """主程式：解析參數、設定手機、跑完整 SITL 飛行程式並清理手機設定。"""
    ap = argparse.ArgumentParser(
        description="用 Docker SITL 模擬真實飛控並測試手機 OceanSeg 自動拍照")
    ap.add_argument("--container", default=DEFAULT_CONTAINER, help="Docker SITL 容器名稱")
    ap.add_argument("--pc-ip", default=None, help="電腦區網 IP（預設自動偵測）")
    ap.add_argument("--phone-port", type=int, default=SITL_PHONE_PORT,
                    help="手機連線的 SITL 埠（預設 5762，5760 留給控制端）")
    ap.add_argument("--device", default=None, help="adb 裝置序號（多台裝置時指定）")
    ap.add_argument("--no-reset", action="store_true", help="不重啟 Docker 容器（SITL 已在乾淨狀態時用）")
    ap.add_argument("--arm-only", action="store_true", help="只解鎖電機不實際起飛（測試 arm-only 觸發）")
    ap.add_argument("--alt", type=float, default=3.0, help="模擬起飛目標高度（公尺，預設 3m）")
    ap.add_argument("--hold", type=float, default=20.0,
                    help="解鎖/起飛後保持秒數（會自動 >= 手機延遲+20s）")
    ap.add_argument("--ekf-timeout", type=float, default=120.0, help="等待 EKF 收斂秒數")
    ap.add_argument("--skip-phone", action="store_true", help="不透過 adb 設定手機（已手動設定好 fc_tcp.txt）")
    ap.add_argument("--keep-phone-config", action="store_true",
                    help="測試後保留手機 fc_tcp.txt 與無障礙設定")
    args = ap.parse_args()

    pc_ip = validate_ipv4(args.pc_ip) if args.pc_ip else detect_local_ip()
    if not (1 <= args.phone_port <= 65535):
        raise SystemExit("--phone-port 不合法")
    print("=" * 64)
    print("Docker SITL 模擬飛控測試")
    print("電腦區網 IP：%s  手機連線埠：%d  控制埠：%d" % (pc_ip, args.phone_port, SITL_CONTROL_PORT))
    print("模式：%s" % ("只解鎖 arm-only" if args.arm_only else "起飛 %.1fm" % args.alt))
    print("=" * 64)

    conn = None
    phone = None
    try:
        ensure_docker_sitl(args.container, not args.no_reset)
        if not args.skip_phone:
            adb = find_adb()
            phone = PhoneController(adb, args.device, pc_ip, args.phone_port)
            phone.setup()
        else:
            print("[PHONE] 已跳過 adb 設定（請自行確認 App 已連上 %s:%d）"
                  % (pc_ip, args.phone_port))

        conn = connect_sitl()
        if phone is not None and not phone.wait_tcp_connected(timeout=20.0):
            raise RuntimeError("手機 App 未連上 SITL，請檢查 Wi-Fi、區域網路權限與無障礙服務")

        delay_ms = 10000
        if phone is not None:
            delay_ms = phone.read_prefs_delay_ms()
        hold_seconds = max(args.hold, delay_ms / 1000.0 + 20.0)
        print("[SETUP] 手機解鎖電機後延遲設定：%.1f 秒；本次保持 %.1f 秒"
              % (delay_ms / 1000.0, hold_seconds))

        wait_ekf_ready(conn, args.ekf_timeout)
        set_mode(conn, "GUIDED")
        set_armed(conn, True)

        tailer = PhoneLogTailer(phone) if phone is not None else None
        if tailer is not None:
            tailer.prime()

        if args.arm_only:
            hold_and_tail(conn, hold_seconds, tailer)
            set_armed(conn, False)
            wait_disarmed(conn, 30.0)
        else:
            takeoff(conn, args.alt)
            hold_and_tail(conn, hold_seconds, tailer)
            print("[SITL] 送出 RTL 返航...")
            set_mode(conn, "RTL")
            wait_disarmed(conn, 120.0)

        if tailer is not None:
            tailer.poll()
        print("[DONE] SITL 測試流程完成，最終手機狀態：")
        if phone is not None:
            for line in phone.log_tail(15).splitlines():
                print("  " + line)
    except KeyboardInterrupt:
        print("\n[中斷] 使用者中止測試")
        if conn is not None:
            try:
                set_armed(conn, False, timeout=5.0)
            except Exception:
                pass
    except Exception as e:
        print("[ERROR] %s" % e)
        raise
    finally:
        if conn is not None:
            try:
                conn.close()
            except Exception:
                pass
        if phone is not None:
            phone.cleanup(args.keep_phone_config)


if __name__ == "__main__":
    main()
