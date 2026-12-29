package com.ocean.segmentation;

import android.content.Context;

/**
 * App 端 Java-only 設定：自動辨識、自動上傳、Camera2 自動拍照的儲存/間隔/尺寸/快門。
 * 與 ResultStore（檔案儲存）分離，避免設定與檔案 I/O 混在同一個類別。
 */
public final class AppPreferences {

    private static final String PREFS = "ocean_seg_prefs";
    private static final String KEY_AUTO_RECOGNIZE = "auto_recognize";
    private static final String KEY_AUTO_SAVE = "auto_save";
    private static final String KEY_AUTO_UPLOAD = "auto_upload";
    private static final String KEY_UPLOAD_SERVER = "upload_server";
    private static final String KEY_AUTO_CAPTURE_SAVE = "auto_capture_save";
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
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_RECOGNIZE, true);
    }

    // 儲存是否啟用自動辨識。
    public static void setAutoRecognize(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTO_RECOGNIZE, enabled).apply();
    }

    // 自動儲存開關（預設開啟）。
    public static boolean isAutoSave(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_SAVE, true);
    }

    // 儲存辨識結果是否自動儲存。
    public static void setAutoSave(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTO_SAVE, enabled).apply();
    }

    // 自動上傳開關（預設關閉）：開啟後三個辨識入口的新結果圖會嘗試上傳到地面站。
    public static boolean isAutoUpload(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_UPLOAD, false);
    }

    // 儲存是否啟用自動上傳。
    public static void setAutoUpload(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTO_UPLOAD, enabled).apply();
    }

    // 取得上傳伺服器位址（格式 IP:port），未設定時回傳預設值。
    public static String getUploadServer(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_UPLOAD_SERVER, DEFAULT_UPLOAD_SERVER);
    }

    // 儲存上傳伺服器位址（格式 IP:port）。
    public static void setUploadServer(Context context, String server) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_UPLOAD_SERVER, server).apply();
    }

    // 自動拍照原圖儲存開關（預設開啟）。
    public static boolean isAutoCaptureSave(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_CAPTURE_SAVE, true);
    }

    // 儲存自動拍照照片是否自動儲存。
    public static void setAutoCaptureSave(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTO_CAPTURE_SAVE, enabled).apply();
    }

    // 自動拍照間隔（秒）。
    public static int getCaptureInterval(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_CAPTURE_INTERVAL, DEFAULT_CAPTURE_INTERVAL);
    }

    // 儲存 Camera2 自動拍照間隔（秒）。
    public static void setCaptureInterval(Context context, int seconds) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(KEY_CAPTURE_INTERVAL, seconds).apply();
    }

    // 自動拍照解析度（0 表示尚未指定，使用相機預設）。
    public static int getCaptureWidth(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_CAPTURE_WIDTH, 0);
    }

    // 讀取目前設定的自動拍照高度。
    public static int getCaptureHeight(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_CAPTURE_HEIGHT, 0);
    }

    // 儲存自動拍照的目標寬高尺寸。
    public static void setCaptureSize(Context context, int width, int height) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(KEY_CAPTURE_WIDTH, width)
                .putInt(KEY_CAPTURE_HEIGHT, height).apply();
    }

    // 自動拍照快門時間（ns；0 表示自動快門）。
    public static long getCaptureShutterNs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_CAPTURE_SHUTTER_NS, DEFAULT_CAPTURE_SHUTTER_NS);
    }

    // 儲存自動拍照快門速度（奈秒）。
    public static void setCaptureShutterNs(Context context, long ns) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_CAPTURE_SHUTTER_NS, ns).apply();
    }
}
