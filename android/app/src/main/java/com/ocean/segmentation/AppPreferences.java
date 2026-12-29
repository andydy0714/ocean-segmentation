package com.ocean.segmentation;

import android.content.Context;

/**
 * App 設定 Java 薄 facade。
 * 原本 ocean_seg_prefs 的實際讀寫、預設值與模型門檻驗證都已移到 Python
 * `ocean_app/settings.py`（與 upload.py 共用同一份設定來源）；本類別只保留
 * 既有公開方法供 Activity/Service/RecognitionPipeline 呼叫。
 */
public final class AppPreferences {

    // 預設上傳伺服器位址（radio 實測：PC Ethernet 10.223.0.10，port 8000）
    public static final String DEFAULT_UPLOAD_SERVER = "10.223.0.10:8000";
    public static final String KEY_CAPTURE_INTERVAL = "capture_interval_sec";
    public static final String KEY_CAPTURE_WIDTH = "capture_width";
    public static final String KEY_CAPTURE_HEIGHT = "capture_height";
    public static final String KEY_CAPTURE_SHUTTER_NS = "capture_shutter_ns";
    public static final int DEFAULT_CAPTURE_INTERVAL = 5;
    // 預設快門 1/2000 秒（500000 ns），適合無人機高速移動拍照
    public static final long DEFAULT_CAPTURE_SHUTTER_NS = 500000L;

    // 工具類別建構子（禁止實例化）。
    private AppPreferences() {
    }

    // 自動辨識開關（預設開啟）：關閉時不跑模型，只在預覽區顯示原圖。
    public static boolean isAutoRecognize(Context context) {
        return PyBridge.appPrefBool(context, "is_auto_recognize", true);
    }

    // 儲存是否啟用自動辨識。
    public static void setAutoRecognize(Context context, boolean enabled) {
        PyBridge.appPrefSet("set_auto_recognize", context, enabled);
    }

    // 自動儲存開關（預設開啟）。
    public static boolean isAutoSave(Context context) {
        return PyBridge.appPrefBool(context, "is_auto_save", true);
    }

    // 儲存辨識結果是否自動儲存。
    public static void setAutoSave(Context context, boolean enabled) {
        PyBridge.appPrefSet("set_auto_save", context, enabled);
    }

    // 自動上傳開關（預設關閉）：開啟後三個辨識入口的新結果圖會嘗試上傳到地面站。
    public static boolean isAutoUpload(Context context) {
        return PyBridge.appPrefBool(context, "is_auto_upload", false);
    }

    // 儲存是否啟用自動上傳。
    public static void setAutoUpload(Context context, boolean enabled) {
        PyBridge.appPrefSet("set_auto_upload", context, enabled);
    }

    // 取得上傳伺服器位址（格式 IP:port），未設定時回傳預設值。
    public static String getUploadServer(Context context) {
        return PyBridge.appPrefString(context, "get_upload_server", DEFAULT_UPLOAD_SERVER);
    }

    // 儲存上傳伺服器位址（格式 IP:port）。
    public static void setUploadServer(Context context, String server) {
        PyBridge.appPrefSet("set_upload_server", context, server);
    }

    // 自動拍照原圖儲存開關（預設開啟）。
    public static boolean isAutoCaptureSave(Context context) {
        return PyBridge.appPrefBool(context, "is_auto_capture_save", true);
    }

    // 儲存自動拍照照片是否自動儲存。
    public static void setAutoCaptureSave(Context context, boolean enabled) {
        PyBridge.appPrefSet("set_auto_capture_save", context, enabled);
    }

    // 自動拍照間隔（秒）。
    public static int getCaptureInterval(Context context) {
        return PyBridge.appPrefInt(context, "get_capture_interval", DEFAULT_CAPTURE_INTERVAL);
    }

    // 儲存 Camera2 自動拍照間隔（秒）。
    public static void setCaptureInterval(Context context, int seconds) {
        PyBridge.appPrefSet("set_capture_interval", context, seconds);
    }

    // 自動拍照解析度（0 表示尚未指定，使用相機預設）。
    public static int getCaptureWidth(Context context) {
        return PyBridge.appPrefInt(context, "get_capture_width", 0);
    }

    // 讀取目前設定的自動拍照高度。
    public static int getCaptureHeight(Context context) {
        return PyBridge.appPrefInt(context, "get_capture_height", 0);
    }

    // 儲存自動拍照的目標寬高尺寸。
    public static void setCaptureSize(Context context, int width, int height) {
        PyBridge.appPrefSet("set_capture_size", context, width, height);
    }

    // 自動拍照快門時間（ns；0 表示自動快門）。
    public static long getCaptureShutterNs(Context context) {
        return PyBridge.appPrefLong(context, "get_capture_shutter_ns",
                DEFAULT_CAPTURE_SHUTTER_NS);
    }

    // 儲存自動拍照快門速度（奈秒）。
    public static void setCaptureShutterNs(Context context, long ns) {
        PyBridge.appPrefSet("set_capture_shutter_ns", context, ns);
    }

    // 分類器（純海篩選）門檻顯示字串（預設 0.01）。
    public static String getGateThresholdText(Context context) {
        String text = PyBridge.modelGetGateThresholdText(context);
        return (text == null || text.isEmpty()) ? "0.01" : text;
    }

    // 分類器（純海篩選）門檻 float。
    public static float getGateThreshold(Context context) {
        try {
            return Float.parseFloat(getGateThresholdText(context));
        } catch (Exception e) {
            return 0.01f;
        }
    }

    // 驗證並儲存分類器門檻；成功回傳格式化字串，無效回傳空字串。
    public static String setGateThresholdText(Context context, String raw) {
        return PyBridge.modelSetGateThresholdText(context, raw);
    }

    // 取得指定類別 OBB 偵測門檻顯示字串。
    public static String getClassThresholdText(Context context, String className) {
        String text = PyBridge.modelGetClassThresholdText(context, className);
        if (text == null || text.isEmpty()) {
            if ("net".equals(className)) return "0.35";
            return "0.5";
        }
        return text;
    }

    // 驗證並儲存指定類別門檻；成功回傳格式化字串，無效回傳空字串。
    public static String setClassThresholdText(Context context, String className, String raw) {
        return PyBridge.modelSetClassThresholdText(context, className, raw);
    }

    // 取得五個 OBB 類別門檻（fish, boat, bird, net, other）。
    public static float[] getClassThresholds(Context context) {
        return PyBridge.modelGetClassThresholds(context);
    }
}
