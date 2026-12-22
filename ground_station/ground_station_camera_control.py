"""電腦端地面站測試：透過 pymavlink 控制手機「相機拍照」開始/停止，並確認手機回報狀態。

使用方式（手機用 USB 連電腦、已開 USB 偵錯）：
  1. adb forward tcp:5760 tcp:5760
  2. 手機上先開啟 OceanSeg，完成無障礙與所有檔案存取權
  3. python ground_station_camera_control.py start
  4. python ground_station_camera_control.py stop

狀態由手機以 STATUSTEXT 回報，格式：
  CAP RUN=1 PRO=2 CAM=1 N=12 ERR=0
  RUN=是否正在拍照、PRO=0/1/2(2已進專業模式)、CAM=相機是否在前景、
  N=累計拍照張數、ERR=是否有錯誤
"""

import sys
import time

from pymavlink import mavutil

PHONE_SYSID = 1
PHONE_COMPID = 100  # MAV_COMP_ID_CAMERA
CMD_IMAGE_START_CAPTURE = 2000
CMD_IMAGE_STOP_CAPTURE = 2001
CMD_REQUEST_CAPTURE_STATUS = 31000


def parse_status(text):
    """解析手機回報的 CAP ... 狀態文字。"""
    if not text or "CAP " not in text:
        return None
    result = {}
    for part in text[text.index("CAP ") + 4:].split():
        if "=" in part:
            key, value = part.split("=", 1)
            try:
                result[key] = int(value)
            except ValueError:
                pass
    return result if "RUN" in result else None


def open_connection():
    """開啟 pymavlink TCP 連線，並讓斷線時立刻丟出 EOFError 而不是無限列印 EOF。"""
    conn = mavutil.mavlink_connection("tcp:127.0.0.1:5760", autoreconnect=False)

    def raise_eof():
        """pymavlink TCP 斷線時立刻拋出 EOFError，避免無限列印 EOF。"""
        raise EOFError("phone closed MAVLink TCP")

    try:
        conn.handle_eof = raise_eof
        conn.handle_disconnect = raise_eof
    except Exception:
        pass
    return conn


def request_status(conn, timeout=3.0):
    """送自訂狀態查詢命令並等待最新的 STATUSTEXT 狀態。"""
    try:
        conn.mav.command_long_send(
            PHONE_SYSID, PHONE_COMPID,
            CMD_REQUEST_CAPTURE_STATUS, 0,
            0, 0, 0, 0, 0, 0, 0
        )
        deadline = time.time() + timeout
        while time.time() < deadline:
            msg = conn.recv_match(type="STATUSTEXT", blocking=True,
                                  timeout=max(0.1, deadline - time.time()))
            if msg is not None:
                status = parse_status(msg.text)
                if status is not None:
                    return status
    except Exception:
        return None
    return None


def send_command_and_ack(conn, command, timeout=3.0):
    """送出 COMMAND_LONG 並等待 COMMAND_ACK，回傳 ACK result（失敗回傳 None）。"""
    try:
        conn.mav.command_long_send(
            PHONE_SYSID, PHONE_COMPID,
            command, 0,
            1, 2, 0, 0, 0, 0, 0
        )
        deadline = time.time() + timeout
        while time.time() < deadline:
            msg = conn.recv_match(type="COMMAND_ACK", blocking=True,
                                  timeout=max(0.1, deadline - time.time()))
            if msg is not None and msg.command == command:
                return msg.result
    except Exception:
        return None
    return None


def wait_status(conn, predicate, timeout, desc):
    """持續查詢狀態直到 predicate 成立，並印出每次狀態。"""
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        status = request_status(conn, timeout=2.0)
        if status is not None:
            last = status
            print("狀態:", status)
            if predicate(status):
                return status
        time.sleep(0.3)
    print("等待狀態逾時:", desc, "最後狀態:", last)
    return None


def connect_phone(attempts=3, per_attempt_timeout=4.0):
    """嘗試連線並等待手機 HEARTBEAT；USB/ADB 剛重連時可能要多試幾次。"""
    for attempt in range(1, attempts + 1):
        conn = None
        try:
            conn = open_connection()
            hb = conn.wait_heartbeat(timeout=per_attempt_timeout)
            if hb is not None:
                return conn, hb
        except Exception as e:
            print("連線第 %d 次失敗: %s" % (attempt, e))
        if conn is not None:
            try:
                conn.close()
            except Exception:
                pass
        print("等待手機 HEARTBEAT 逾時（第 %d/%d 次）" % (attempt, attempts))
        time.sleep(0.5)
    return None, None


def main():
    """地面站主程式：依 start/stop/status 參數連線手機並確認狀態。"""
    if len(sys.argv) < 2 or sys.argv[1] not in ("start", "stop", "status"):
        print("用法: python ground_station_camera_control.py start|stop|status")
        sys.exit(1)
    action = sys.argv[1]

    conn, hb = connect_phone()
    if hb is None:
        print("沒有收到手機 HEARTBEAT：請先確認 `adb devices` 是 device（不是 offline），"
              "重新執行 `adb forward tcp:5760 tcp:5760`，並確認 OceanSeg 無障礙服務已啟用")
        sys.exit(2)
    print("手機已連線: system=%d component=%d type=%d" % (
        hb.get_srcSystem(), hb.get_srcComponent(), hb.type))

    if action == "status":
        status = request_status(conn)
        print("手機狀態:", status)
        return

    if action == "start":
        before = request_status(conn)
        print("開始前狀態:", before)
        before_n = before.get("N", 0) if before else 0

        ack = send_command_and_ack(conn, CMD_IMAGE_START_CAPTURE)
        if ack != 0:
            print("START 命令沒有收到成功 ACK:", ack)
            sys.exit(3)
        print("收到 START ACK(result=0)，等待狀態確認為 RUN=1 PRO=2 CAM=1 ...")
        started = wait_status(
            conn,
            lambda s: s.get("RUN") == 1 and s.get("PRO") == 2 and s.get("CAM") == 1,
            timeout=20.0,
            desc="RUN=1 PRO=2 CAM=1")
        if started is None:
            sys.exit(4)
        if started.get("ERR") == 1:
            print("手機回報錯誤 ERR=1，停止失敗")
            sys.exit(5)

        print("確認已進入專業模式並開始按快門，等待第一張照片計數增加...")
        photographed = wait_status(
            conn,
            lambda s: s.get("N", 0) > before_n,
            timeout=25.0,
            desc="拍照張數 N > %d" % before_n)
        if photographed is None:
            print("狀態已啟動但沒有看到新照片計數，請檢查手機 capture_log.txt")
            sys.exit(6)
        print("確認拍照成功: N %d -> %d" % (before_n, photographed.get("N", 0)))
        print("手機已開始持續定時拍照")
        return

    # stop
    ack = send_command_and_ack(conn, CMD_IMAGE_STOP_CAPTURE)
    if ack != 0:
        print("STOP 命令沒有收到成功 ACK:", ack)
        sys.exit(7)
    print("收到 STOP ACK(result=0)，等待狀態確認為 RUN=0 ...")
    stopped = wait_status(
        conn,
        lambda s: s.get("RUN") == 0,
        timeout=10.0,
        desc="RUN=0")
    if stopped is None:
        sys.exit(8)
    print("確認已停止拍照")


if __name__ == "__main__":
    main()
