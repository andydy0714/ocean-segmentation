"""Docker SITL 測試：MAVLink 控制端操作（EKF / 解鎖 / 起飛 / RTL）。"""
from __future__ import annotations

import time

from pymavlink import mavutil

from sitl_common import SITL_CONTROL_PORT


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
