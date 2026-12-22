"""OceanSeg Python 飛控狀態判定與自動拍照觸發。"""

import threading
import time

from java import jclass

from ocean_app import settings

TAKEOFF_ALT_M = 1.0
LANDING_ALT_M = 0.5
LANDING_CONFIRM_SEC = 1.0
TELEMETRY_TIMEOUT_SEC = 5.0


class FlightController:
    """飛控狀態控制器：追蹤 armed/高度並決定自動開始與停止拍照時機。"""
    def __init__(self, context, sink):
        """初始化飛控狀態、計時器、鎖與回呼物件。"""
        self.context = context
        self.sink = sink
        self.lock = threading.RLock()
        self.armed = False
        self.altitude = 0.0
        self.airborne = False
        self.has_flown = False
        self.auto_started = False
        self.takeoff_at = 0.0
        self.landing_at = 0.0
        self.last_telemetry_at = 0.0
        self.running = False
        self.link_guard = False

    def _log(self, message):
        """同時寫入 Android SessionLog（失敗時退回 logcat）。"""
        try:
            jclass("com.ocean.segmentation.SessionLog").log(self.context, str(message))
        except Exception:
            try:
                jclass("android.util.Log").i("OceanSegPy", str(message))
            except Exception:
                pass

    def on_telemetry(self, armed, altitude):
        """接收飛控 armed 與高度更新，判斷解鎖起飛、降落與高度里程碑。"""
        now = time.monotonic()
        try:
            armed = bool(armed)
            altitude = float(altitude)
        except Exception:
            return
        with self.lock:
            self.last_telemetry_at = now
            self.armed = armed
            self.altitude = altitude
            if altitude >= TAKEOFF_ALT_M:
                self.has_flown = True
            # 測試/實飛統一：解鎖電機 (armed=true) 就視為飛行任務開始（不強制高度 >=1m），
            # 這樣地面只解鎖電機也能測試自動拍照；真正飛過後降到 <=0.5m 也會停止。
            if not self.airborne and armed:
                self.airborne = True
                self.takeoff_at = now
                self.auto_started = False
                self.landing_at = 0.0
                delay_ms = settings.get_takeoff_delay_ms(self.context)
                self._log("FC armed/takeoff detected armed=%s alt=%s autoStartDelayMs=%d"
                          % (armed, altitude, delay_ms))
            if self.airborne:
                landed_cond = (not armed) or (self.has_flown and altitude <= LANDING_ALT_M)
                if landed_cond:
                    if self.landing_at == 0.0:
                        self.landing_at = now
                        self._log("FC landing/disarm detected armed=%s alt=%s"
                                  % (armed, altitude))
                else:
                    self.landing_at = 0.0

    def set_running(self, running):
        """同步目前是否正在拍照，決定飛控失聯保護是否生效。"""
        now = time.monotonic()
        with self.lock:
            self.running = bool(running)
            if self.running:
                self.link_guard = (self.last_telemetry_at > 0.0
                                   and now - self.last_telemetry_at < TELEMETRY_TIMEOUT_SEC)
            else:
                self.link_guard = False
                if self.airborne:
                    # 手動停止後，同一趟飛行不要自動再開始；等降落後重新起飛才重新計時
                    self.auto_started = True

    def tick(self):
        """週期檢查起飛延遲、降落確認與遙測逾時，回呼開始/停止拍照。"""
        now = time.monotonic()
        action = None
        reason = None
        with self.lock:
            if self.airborne:
                landed_cond = (not self.armed) or (self.has_flown
                                                   and self.altitude <= LANDING_ALT_M)
                if landed_cond:
                    if self.landing_at == 0.0:
                        self.landing_at = now
                    if now - self.landing_at >= LANDING_CONFIRM_SEC:
                        self.airborne = False
                        self.has_flown = False
                        self.auto_started = False
                        self.takeoff_at = 0.0
                        self.landing_at = 0.0
                        self._log("FC landed/disarmed -> stop capture")
                        if self.running:
                            action = "stop"
                            reason = "FC landed"
                else:
                    self.landing_at = 0.0
                    delay_sec = settings.get_takeoff_delay_ms(self.context) / 1000.0
                    if not self.auto_started and now - self.takeoff_at >= delay_sec:
                        self.auto_started = True
                        self._log("FC takeoff delay elapsed -> auto start capture")
                        action = "start"
                        reason = "FC takeoff delay"
            if (self.running and self.link_guard and self.last_telemetry_at > 0.0
                    and now - self.last_telemetry_at > TELEMETRY_TIMEOUT_SEC):
                self.link_guard = False
                self._log("FC telemetry timeout (%dms) -> stop capture"
                          % int(TELEMETRY_TIMEOUT_SEC * 1000))
                action = "stop"
                reason = "FC telemetry timeout"

        if action == "start":
            try:
                self.sink.onCaptureStart(reason)
            except Exception as e:
                self._log("onCaptureStart callback failed: %s" % e)
        elif action == "stop":
            try:
                self.sink.onCaptureStop(reason)
            except Exception as e:
                self._log("onCaptureStop callback failed: %s" % e)
