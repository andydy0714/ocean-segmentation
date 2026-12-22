"""OceanSeg Python 入口（Chaquopy）。"""


def on_app_start(activity):
    """App 啟動時由 Java OceanApp 呼叫，確認 Python runtime 已啟動。"""
    from java import jclass

    log = jclass("android.util.Log")
    log.i("OceanSegPy", "Python runtime started in OceanApp")
    return "ok"
