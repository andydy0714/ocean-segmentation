"""電腦模擬飛控：透過 MAVLink 對手機模擬起飛／飛行／降落。

測試流程：
  地面待命 2 秒 → 解鎖起飛爬升到 5m（約 2 秒）→ 飛行 60 秒 → 下降降落 → 上鎖
手機端偵測 armed=true（解鎖電機）就開始計時，經過「解鎖電機之後多久開始拍照」設定
（10 秒或 TAKEOFF_AUTO_START_DELAY_MS）後自動開始「相機拍照」；不看高度。
實際飛過（高度曾達 1m）後降到 <= 0.5m 或上鎖持續 1 秒視為降落，自動停止。

使用方式（手機 USB 連電腦）：
  1. adb forward tcp:5760 tcp:5760
  2. 手機 OceanSeg 保持開啟、無障礙服務與所有檔案存取權已啟用
  3. python ground_station\\simulated_flight_controller.py
"""

import sys
import time

from pymavlink import mavutil

PHONE_SYSID = 1
PHONE_COMPID = 100

# 模擬時長（秒）
GROUND_WAIT = 2.0
TAKEOFF_RAMP = 2.0
CRUISE_ALT_M = 5.0
HOVER_SECONDS = 60.0
LAND_RAMP = 2.0
POST_LAND_WAIT = 2.0
SEND_HZ = 5.0


def send_state(conn, armed, alt_m, throttle):
    """送出 HEARTBEAT、VFR_HUD、GLOBAL_POSITION_INT 讓手機判斷起飛/降落。"""
    base_mode = mavutil.mavlink.MAV_MODE_FLAG_SAFETY_ARMED if armed else 0
    system_status = (mavutil.mavlink.MAV_STATE_ACTIVE if armed
                     else mavutil.mavlink.MAV_STATE_STANDBY)
    conn.mav.heartbeat_send(
        mavutil.mavlink.MAV_TYPE_QUADROTOR,
        mavutil.mavlink.MAV_AUTOPILOT_ARDUPILOTMEGA,
        base_mode,
        0,
        system_status,
        3,
    )
    conn.mav.vfr_hud_send(
        0.0, 0.0, 0, int(throttle), float(alt_m), 0.0
    )
    now_ms = int((time.time() % 1000000) * 1000)
    alt_mm = int(alt_m * 1000)
    conn.mav.global_position_int_send(
        now_ms, 0, 0, alt_mm, alt_mm, 0, 0, 0, 0
    )


def main():
    """模擬飛控主迴圈：依時間軸送出地面、起飛、飛行、降落 MAVLink 狀態。"""
    conn = mavutil.mavlink_connection(
        "tcp:127.0.0.1:5760",
        source_system=1,
        source_component=1,
    )
    print("模擬飛控已連線 TCP 5760 (system=1 component=1)")
    print("流程：地面 %.0fs -> 起飛爬升 %.0fs -> 5m 飛行 %.0fs -> 降落 %.0fs -> 上鎖" % (
        GROUND_WAIT, TAKEOFF_RAMP, HOVER_SECONDS, LAND_RAMP))
    print("手機應在解鎖電機後約 10 秒自動開始拍照，降落或上鎖後自動停止")

    t0 = time.time()
    last_print_phase = ""
    period = 1.0 / SEND_HZ
    while True:
        t = time.time() - t0
        armed = False
        alt = 0.0
        throttle = 0
        phase = ""

        if t < GROUND_WAIT:
            phase = "地面待命"
            armed = False
            alt = 0.0
            throttle = 0
        elif t < GROUND_WAIT + TAKEOFF_RAMP:
            phase = "起飛爬升"
            armed = True
            alt = CRUISE_ALT_M * (t - GROUND_WAIT) / TAKEOFF_RAMP
            throttle = 60
        elif t < GROUND_WAIT + TAKEOFF_RAMP + HOVER_SECONDS:
            phase = "空中飛行"
            armed = True
            alt = CRUISE_ALT_M
            throttle = 50
        elif t < GROUND_WAIT + TAKEOFF_RAMP + HOVER_SECONDS + LAND_RAMP:
            phase = "下降降落"
            armed = True
            ratio = (t - (GROUND_WAIT + TAKEOFF_RAMP + HOVER_SECONDS)) / LAND_RAMP
            alt = CRUISE_ALT_M * max(0.0, 1.0 - ratio)
            throttle = 30
        elif t < (GROUND_WAIT + TAKEOFF_RAMP + HOVER_SECONDS + LAND_RAMP
                  + POST_LAND_WAIT):
            phase = "已降落/上鎖"
            armed = False
            alt = 0.0
            throttle = 0
        else:
            print("模擬飛控流程結束，手機應已停止拍照")
            break

        if phase != last_print_phase:
            print("[%5.1fs] 階段: %s armed=%s alt=%.2fm" % (t, phase, armed, alt))
            last_print_phase = phase

        send_state(conn, armed, alt, throttle)
        time.sleep(period)

    # 關閉前保持地面狀態一下子
    for _ in range(5):
        send_state(conn, False, 0.0, 0)
        time.sleep(0.2)
    print("完成")


if __name__ == "__main__":
    main()
