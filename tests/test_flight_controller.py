# -*- coding: utf-8 -*-
"""FlightController 純狀態機單元測試（不需 Android/Chaquopy）。"""

import pathlib
import sys
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "android" / "app" / "src" / "main" / "python"))

from ocean_app.flight_controller import FlightController  # noqa: E402


class FakeClock:
    """可手動推進的測試時鐘。"""

    def __init__(self):
        self.now = 100.0

    def __call__(self):
        return self.now

    def advance(self, seconds):
        self.now += seconds


class FakeSink:
    """記錄 onCaptureStart/onCaptureStop 事件。"""

    def __init__(self):
        self.events = []

    def onCaptureStart(self, reason):
        self.events.append(("start", reason))

    def onCaptureStop(self, reason):
        self.events.append(("stop", reason))


class FlightControllerTest(unittest.TestCase):

    def setUp(self):
        self.clock = FakeClock()
        self.sink = FakeSink()
        self.logs = []
        self.delay_ms = 200
        self.fc = FlightController(
            self.sink,
            delay_ms_provider=lambda: self.delay_ms,
            logger=self.logs.append,
            clock=self.clock,
        )

    def test_arm_only_starts_after_delay_and_disarm_stops(self):
        self.fc.on_telemetry(True, 0.0)
        self.assertTrue(self.fc.heartbeat_active())
        self.assertFalse(self.fc.capture_watchdog_needed())
        self.clock.advance(0.25)
        self.fc.tick()
        self.assertEqual(self.sink.events, [("start", "FC takeoff delay")])
        self.assertTrue(self.fc.capture_watchdog_needed())
        self.fc.set_running(True)
        self.fc.on_telemetry(False, 0.0)
        self.clock.advance(1.1)
        self.fc.tick()
        self.assertEqual(self.sink.events[-1], ("stop", "FC landed"))
        self.fc.set_running(False)
        self.assertFalse(self.fc.airborne)

    def test_landing_while_armed_requires_disarm_before_rearm(self):
        self.fc.on_telemetry(True, 2.0)
        self.clock.advance(0.25)
        self.fc.tick()
        self.fc.set_running(True)
        self.fc.on_telemetry(True, 0.1)
        self.clock.advance(1.1)
        self.fc.tick()
        self.assertTrue(self.fc.waiting_disarm)
        self.assertFalse(self.fc.airborne)
        # 落地後仍 armed 不應被當成新起飛
        self.fc.on_telemetry(True, 0.05)
        self.clock.advance(0.3)
        self.fc.tick()
        self.assertFalse(self.fc.airborne)
        self.assertFalse(self.fc.capture_watchdog_needed())
        # disarm 後才接受下一趟解鎖
        self.fc.set_running(False)
        self.fc.on_telemetry(False, 0.0)
        self.assertFalse(self.fc.waiting_disarm)
        self.fc.on_telemetry(True, 0.0)
        self.assertTrue(self.fc.airborne)

    def test_telemetry_timeout_stops_running_capture(self):
        self.fc.on_telemetry(True, 0.0)
        self.fc.set_running(True)
        self.assertFalse(self.fc.capture_watchdog_needed() is None)
        self.clock.advance(5.1)
        self.assertFalse(self.fc.heartbeat_active())
        self.fc.tick()
        self.assertEqual(self.sink.events[-1], ("stop", "FC telemetry timeout"))

    def test_manual_stop_prevents_same_flight_auto_restart(self):
        self.fc.on_telemetry(True, 0.0)
        self.fc.set_running(True)
        self.fc.set_running(False)  # 手動停止
        self.clock.advance(0.25)
        self.fc.tick()
        self.assertFalse(any(e[0] == "start" for e in self.sink.events))

    def test_capture_watchdog_needed_only_after_delay_and_fresh_link(self):
        self.fc.on_telemetry(True, 0.0)
        self.assertFalse(self.fc.capture_watchdog_needed())
        self.clock.advance(0.25)
        self.assertTrue(self.fc.capture_watchdog_needed())
        self.clock.advance(5.0)
        self.assertFalse(self.fc.capture_watchdog_needed())


if __name__ == "__main__":
    unittest.main()
