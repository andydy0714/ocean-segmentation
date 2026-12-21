"""OceanSeg Python 入口（Chaquopy）。"""


def on_app_start(activity):
    from java import jclass

    log = jclass("android.util.Log")
    log.i("OceanSegPy", "Python runtime started in OceanApp")
    return "ok"
