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


if __name__ == "__main__":
    unittest.main()
