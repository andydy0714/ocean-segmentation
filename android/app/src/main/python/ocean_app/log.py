"""OceanSeg 共用日誌工具。"""


def log(context, message):
    """寫入 Android SessionLog（失敗時退回 logcat），供 Python 模組共用。"""
    try:
        from java import jclass
        jclass("com.ocean.segmentation.SessionLog").log(context, str(message))
    except Exception:
        try:
            from java import jclass
            jclass("android.util.Log").i("OceanSegPy", str(message))
        except Exception:
            pass
