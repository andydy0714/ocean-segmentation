# -*- coding: utf-8 -*-
"""SharedPreferences 包裝層單元測試（以假 context/prefs 模擬 Java 物件）。"""

import pathlib
import sys
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "android" / "app" / "src" / "main" / "python"))

from ocean_app import settings  # noqa: E402


class FakeEditor:
    """模擬 SharedPreferences.Editor 的同步寫入。"""

    def __init__(self, prefs):
        self.prefs = prefs

    def putLong(self, key, value):
        self.prefs.data[key] = int(value)
        return self

    def putInt(self, key, value):
        self.prefs.data[key] = int(value)
        return self

    def putFloat(self, key, value):
        self.prefs.data[key] = float(value)
        return self

    def putBoolean(self, key, value):
        self.prefs.data[key] = bool(value)
        return self

    def putString(self, key, value):
        self.prefs.data[key] = str(value)
        return self

    def putStringSet(self, key, value):
        self.prefs.data[key] = set(value)
        return self

    def apply(self):
        return None


class FakePrefs:
    """模擬 Android SharedPreferences。"""

    def __init__(self):
        self.data = {}

    def edit(self):
        return FakeEditor(self)

    def getLong(self, key, default):
        return self.data.get(key, default)

    def getInt(self, key, default):
        return self.data.get(key, default)

    def getFloat(self, key, default):
        return self.data.get(key, default)

    def getBoolean(self, key, default):
        return self.data.get(key, default)

    def getString(self, key, default):
        return self.data.get(key, default)

    def getStringSet(self, key, default):
        return self.data.get(key, default)


class FakeContext:
    """模擬 Context.getSharedPreferences。"""

    def __init__(self):
        self.prefs = FakePrefs()

    def getSharedPreferences(self, name, mode):
        return self.prefs


class SettingsTest(unittest.TestCase):

    def setUp(self):
        self.ctx = FakeContext()

    def test_defaults_and_roundtrip(self):
        self.assertEqual(settings.get_interval_ms(self.ctx), 2000)
        settings.set_interval_ms(self.ctx, 1000)
        self.assertEqual(settings.get_interval_ms(self.ctx), 1000)
        self.assertEqual(settings.get_takeoff_delay_ms(self.ctx), 10000)
        settings.set_takeoff_delay_ms(self.ctx, 1000)
        self.assertEqual(settings.get_takeoff_delay_ms(self.ctx), 1000)
        self.assertFalse(settings.is_running(self.ctx))
        settings.set_running(self.ctx, True)
        self.assertTrue(settings.is_running(self.ctx))
        self.assertFalse(settings.is_stopped_by_user(self.ctx))
        settings.set_stopped_by_user(self.ctx, True)
        self.assertTrue(settings.is_stopped_by_user(self.ctx))

    def test_fc_defaults_and_values(self):
        self.assertEqual(settings.get_fc_tcp_host(self.ctx), "")
        self.assertEqual(settings.get_fc_tcp_port(self.ctx), 5760)
        self.assertEqual(settings.get_fc_serial_baud(self.ctx), 57600)
        self.ctx.prefs.data[settings.KEY_FC_TCP_HOST] = "192.168.1.10:5762"
        self.ctx.prefs.data[settings.KEY_FC_SERIAL_BAUD] = 115200
        self.assertEqual(settings.get_fc_tcp_host(self.ctx), "192.168.1.10:5762")
        self.assertEqual(settings.get_fc_serial_baud(self.ctx), 115200)
        self.ctx.prefs.data[settings.KEY_FC_TCP_PORT] = "5762"
        self.assertEqual(settings.get_fc_tcp_port(self.ctx), 5762)

    def test_captured_files_roundtrip(self):
        settings.set_captured_files(self.ctx, ["/a.dng", "/b.dng"])
        self.assertEqual(settings.get_captured_files(self.ctx), ["/a.dng", "/b.dng"])

    def test_ocean_prefs_defaults_and_roundtrip(self):
        self.assertTrue(settings.is_auto_recognize(self.ctx))
        self.assertTrue(settings.is_auto_save(self.ctx))
        self.assertFalse(settings.is_auto_upload(self.ctx))
        self.assertEqual(settings.get_upload_server(self.ctx), "10.223.0.10:8000")
        self.assertTrue(settings.is_auto_capture_save(self.ctx))
        self.assertEqual(settings.get_capture_interval(self.ctx), 5)
        self.assertEqual(settings.get_capture_width(self.ctx), 0)
        self.assertEqual(settings.get_capture_height(self.ctx), 0)
        self.assertEqual(settings.get_capture_shutter_ns(self.ctx), 500000)
        settings.set_auto_recognize(self.ctx, False)
        settings.set_auto_save(self.ctx, False)
        settings.set_auto_upload(self.ctx, True)
        settings.set_upload_server(self.ctx, "192.168.1.2:9000")
        settings.set_auto_capture_save(self.ctx, False)
        settings.set_capture_interval(self.ctx, 2)
        settings.set_capture_size(self.ctx, 4000, 3000)
        settings.set_capture_shutter_ns(self.ctx, 125000)
        self.assertFalse(settings.is_auto_recognize(self.ctx))
        self.assertFalse(settings.is_auto_save(self.ctx))
        self.assertTrue(settings.is_auto_upload(self.ctx))
        self.assertEqual(settings.get_upload_server(self.ctx), "192.168.1.2:9000")
        self.assertFalse(settings.is_auto_capture_save(self.ctx))
        self.assertEqual(settings.get_capture_interval(self.ctx), 2)
        self.assertEqual(settings.get_capture_width(self.ctx), 4000)
        self.assertEqual(settings.get_capture_height(self.ctx), 3000)
        self.assertEqual(settings.get_capture_shutter_ns(self.ctx), 125000)

    def test_model_threshold_defaults_and_validation(self):
        self.assertAlmostEqual(settings.get_gate_threshold(self.ctx), 0.01)
        self.assertEqual(settings.get_gate_threshold_text(self.ctx), "0.01")
        self.assertEqual(settings.get_class_thresholds(self.ctx), [0.5, 0.5, 0.5, 0.35, 0.5])
        self.assertEqual(settings.get_class_threshold_text(self.ctx, "net"), "0.35")
        # 合法值可儲存並格式化
        self.assertEqual(settings.set_gate_threshold_text(self.ctx, "0.0200"), "0.02")
        self.assertAlmostEqual(settings.get_gate_threshold(self.ctx), 0.02)
        self.assertEqual(settings.set_class_threshold_text(self.ctx, "fish", "0.65"), "0.65")
        self.assertAlmostEqual(settings.get_class_threshold(self.ctx, "fish"), 0.65)
        self.assertEqual(settings.set_gate_threshold_text(self.ctx, "0"), "0")
        self.assertEqual(settings.set_gate_threshold_text(self.ctx, "1"), "1")
        # 無效/超範圍不可覆蓋原值
        settings.set_gate_threshold_text(self.ctx, "0.02")
        for bad in ("-0.1", "1.01", "abc", "", "nan", "inf"):
            self.assertEqual(settings.set_gate_threshold_text(self.ctx, bad), "")
            self.assertAlmostEqual(settings.get_gate_threshold(self.ctx), 0.02)
        old_net = settings.get_class_threshold(self.ctx, "net")
        for bad in ("-1", "2", "x", ""):
            self.assertEqual(settings.set_class_threshold_text(self.ctx, "net", bad), "")
            self.assertAlmostEqual(settings.get_class_threshold(self.ctx, "net"), old_net)
        self.assertEqual(settings.set_class_threshold_text(self.ctx, "unknown", "0.5"), "")


if __name__ == "__main__":
    unittest.main()
