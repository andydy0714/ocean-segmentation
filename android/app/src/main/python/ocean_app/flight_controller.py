"""OceanSeg Python 飛控狀態判定與自動拍照觸發（純狀態機，不依賴 Android API）。"""

import threading
import time

# 高度 1m 只代表「實際飛過」，之後才能在 <=0.5m 提前判定降落；解鎖拍照計時不看高度
TAKEOFF_ALT_M = 1.0
LANDING_ALT_M = 0.5
LANDING_CONFIRM_SEC = 1.0
TELEMETRY_TIMEOUT_SEC = 5.0


class FlightController:
    """飛控狀態控制器：追蹤 armed/高度並決定自動開始與停止拍照時機。"""

    def __init__(self, sink, delay_ms_provider, logger=None, clock=time.monotonic):
        """初始化飛控狀態、計時器、鎖與注入的設定/日誌/時鐘。"""
        self.sink = sink
        self.delay_ms_provider = delay_ms_provider or (lambda: 10000)
        self.logger = logger
        self._clock = clock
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
        # 實際飛過並落地後若飛控尚未上鎖，需等待 disarm 才視為下一趟任務
        self.waiting_disarm = False

    def _log(self, message):
        """呼叫注入的 logger（沒有設定時忽略）。"""
        if callable(self.logger):
            try:
                self.logger(str(message))
            except Exception:
                pass

    def _delay_ms(self):
        """取得目前「解鎖電機之後多久開始拍照」設定（毫秒）。"""
        try:
            return int(self.delay_ms_provider())
        except Exception:
            return 10000

    def on_telemetry(self, armed, altitude):
        """接收飛控 armed 與高度更新，判斷解鎖起飛、降落與高度里程碑。"""
        now = self._clock()
        try:
            armed = bool(armed)
            altitude = float(altitude)
        except Exception:
            return
        with self.lock:
            self.last_telemetry_at = now
            self.armed = armed
            self.altitude = altitude
            if not armed:
                self.waiting_disarm = False
            if altitude >= TAKEOFF_ALT_M:
                self.has_flown = True
            # 測試/實飛統一：解鎖電機 (armed=true) 就視為飛行任務開始（不強制高度 >=1m），
            # 這樣地面只解鎖電機也能測試自動拍照；真正飛過後降到 <=0.5m 也會停止。
            # 若已實際飛過且落地後仍 armed，必須先 disarm 才接受下一次解鎖任務。
            if not self.airborne and armed and not self.waiting_disarm:
                self.airborne = True
                self.takeoff_at = now
                self.auto_started = False
                self.landing_at = 0.0
                self._log("FC armed/takeoff detected armed=%s alt=%s autoStartDelayMs=%d"
                          % (armed, altitude, self._delay_ms()))
            if self.airborne:
                landed_cond = (not armed) or (self.has_flown and altitude <= LANDING_ALT_M)
                if landed_cond:
                    if self.landing_at == 0.0:
                        self.landing_at = now
                        self._log("FC landing/disarm detected armed=%s alt=%s"
                                  % (armed, altitude))
                else:
                    self.landing_at = 0.0

    def _link_active_locked(self, now):
        """在已持有鎖的情況下判斷飛控遙測（心跳）是否仍在逾時時間內。"""
        return (self.last_telemetry_at > 0.0
                and now - self.last_telemetry_at <= TELEMETRY_TIMEOUT_SEC)

    def heartbeat_active(self):
        """回傳目前是否持續收到飛控 MAVLink 遙測/心跳（用於保持螢幕常亮）。"""
        now = self._clock()
        with self.lock:
            return self._link_active_locked(now)

    def capture_watchdog_needed(self):
        """判斷飛控是否處於「已解鎖且延遲已到、應該在拍照」的狀態。"""
        now = self._clock()
        with self.lock:
            # 飛控連線中斷時不可強制重啟拍照，避免失聯後反覆開相機
            if not self._link_active_locked(now):
                return False
            if not self.airborne or not self.armed:
                return False
            landed_cond = self.has_flown and self.altitude <= LANDING_ALT_M
            if landed_cond:
                return False
            delay_sec = self._delay_ms() / 1000.0
            return (now - self.takeoff_at) >= delay_sec

    def set_running(self, running):
        """同步目前是否正在拍照，決定飛控失聯保護是否生效。"""
        now = self._clock()
        with self.lock:
            self.running = bool(running)
            if self.running:
                self.link_guard = self._link_active_locked(now)
                if self.airborne:
                    # 拍照已啟動（不論由飛控或 watchdog 觸發），本趟不再重複送出開始命令
                    self.auto_started = True
            else:
                self.link_guard = False
                if self.airborne:
                    # 手動停止後，同一趟飛行不要自動再開始；等降落後重新起飛才重新計時
                    self.auto_started = True

    def tick(self):
        """週期檢查起飛延遲、降落確認與遙測逾時，回呼開始/停止拍照。"""
        now = self._clock()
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
                        # 實際飛過且落地時仍 armed（尚未上鎖），需等 disarm 才能開始下一趟
                        self.waiting_disarm = bool(self.has_flown and self.armed)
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
                    delay_sec = self._delay_ms() / 1000.0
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
