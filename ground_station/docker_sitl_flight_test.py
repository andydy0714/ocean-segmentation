#!/usr/bin/env python3
r"""用 Docker 內的 ArduPilot SITL 模擬真實飛控（不需要 adb forward）。

流程：
1. （可選）重啟 Docker SITL 容器，取得乾淨的模擬飛行狀態
2. 透過 adb 在手機 App 私有目錄寫入 files/fc_tcp.txt = 電腦區網IP:5762
   並重新綁定無障礙服務，讓 App 以 TCP client 連上電腦的 Docker SITL
3. 電腦端連 SITL 的 5760 控制端：等待 EKF -> GUIDED -> 解鎖電機 ->（可起飛）-> 等待 -> RTL/上鎖
4. 同步顯示手機 capture_log.txt，最後移除 fc_tcp.txt 避免手機平時一直重連

用法（在專案根目錄執行）：
    .venv\Scripts\python.exe ground_station\docker_sitl_flight_test.py
    .venv\Scripts\python.exe ground_station\docker_sitl_flight_test.py --arm-only --hold 20
    .venv\Scripts\python.exe ground_station\docker_sitl_flight_test.py --no-reset --pc-ip 192.168.68.60

注意：
- 手機需已開啟 OceanSeg 無障礙服務、所有檔案存取權與區域網路權限。
- Docker 容器的 5760/5762 需映射到主機 0.0.0.0（預設 desktop 專案設定即如此）。
- 手機與電腦需在同一個 Wi-Fi 區網。
- 飛控若設定「解鎖電機後延遲 10 分鐘」，請加大 --hold 或等腳本自動依手機設定延長。
"""
from __future__ import annotations

import argparse
import sys

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

from sitl_common import (
    DEFAULT_CONTAINER,
    SITL_CONTROL_PORT,
    SITL_PHONE_PORT,
    detect_local_ip,
    ensure_docker_sitl,
    find_adb,
    validate_ipv4,
)
from sitl_mavlink import (
    connect_sitl,
    hold_and_tail,
    set_armed,
    set_mode,
    takeoff,
    wait_disarmed,
    wait_ekf_ready,
)
from sitl_phone import PhoneController, PhoneLogTailer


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
