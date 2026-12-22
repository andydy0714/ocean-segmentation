package com.ocean.segmentation;

import android.content.Context;

/**
 * Android Java 外殼的設定常數與薄代理。
 * 實際設定讀寫邏輯已移到 Python ocean_app.settings（透過 PyBridge 呼叫）。
 */
public final class CaptureConfig {

    public static final String CAMERA_PKG = "com.sec.android.app.camera";
    public static final String CAMERA_CLASS = "com.sec.android.app.camera.Camera";

    public static final long DEFAULT_INTERVAL_MS = 2000L;
    public static final long PENDING_PHOTO_TIMEOUT_MS = 30000L;
    public static final long NO_SUCCESS_RELAUNCH_MS = 90000L;
    public static final long DEFAULT_TAKEOFF_AUTO_START_DELAY_MS = 10000L;
    public static final long FC_TELEMETRY_TIMEOUT_MS = 5000L;
    public static final long RETRY_DELAY_MS = 10000L;
    public static final long CAMERA_MISSING_CONFIRM_MS = 5000L;
    public static final long CAMERA_RESTART_COOLDOWN_MS = 5000L;
    public static final long CAPTURE_TIMEOUT_MS = 12000L;
    public static final long MAX_MEDIA_BYTES = 180L * 1024L * 1024L * 1024L;
    public static final long MIN_FREE_BYTES = 5L * 1024L * 1024L * 1024L;
    public static final long MIN_50MP_PIXELS = 40_000_000L;
    public static final long MAX_50MP_PIXELS = 60_000_000L;
    public static final int MAX_DELETE_ATTEMPTS = 30;

    // 設定代理工具類別建構子（禁止實例化）。
    private CaptureConfig() {
    }

    // 讀取拍照間隔（委派 Python 設定）。
    public static long getIntervalMs(Context context) {
        return PyBridge.getIntervalMs(context);
    }

    // 儲存拍照間隔（委派 Python 設定）。
    public static void setIntervalMs(Context context, long ms) {
        PyBridge.setIntervalMs(context, ms);
    }

    // 讀取解鎖電機後延遲開始拍照時間（armed=true 即開始計時）。
    public static long getTakeoffAutoStartDelayMs(Context context) {
        return PyBridge.getTakeoffAutoStartDelayMs(context);
    }

    // 儲存解鎖電機後延遲開始拍照時間。
    public static void setTakeoffAutoStartDelayMs(Context context, long ms) {
        PyBridge.setTakeoffAutoStartDelayMs(context, ms);
    }

    // 讀取橫向照片方向設定（90 或 270 度）。
    public static int getUserRotation(Context context) {
        return PyBridge.getUserRotation(context);
    }

    // 儲存橫向照片方向設定。
    public static void setUserRotation(Context context, int rotation) {
        PyBridge.setUserRotation(context, rotation);
    }

    // 讀取目前是否正在相機拍照。
    public static boolean isRunning(Context context) {
        return PyBridge.isRunning(context);
    }

    // 儲存相機拍照執行狀態。
    public static void setRunning(Context context, boolean running) {
        PyBridge.setRunning(context, running);
    }

    // 讀取是否由使用者手動停止。
    public static boolean isStoppedByUser(Context context) {
        return PyBridge.isStoppedByUser(context);
    }

    // 儲存使用者手動停止旗標。
    public static void setStoppedByUser(Context context, boolean stopped) {
        PyBridge.setStoppedByUser(context, stopped);
    }

    // 讀取已成功拍攝的照片張數。
    public static long getCaptureCount(Context context) {
        return PyBridge.getCaptureCount(context);
    }

    // 儲存已成功拍攝的照片張數。
    public static void setCaptureCount(Context context, long count) {
        PyBridge.setCaptureCount(context, count);
    }

    // 讀取最後一次拍照錯誤訊息。
    public static String getLastError(Context context) {
        return PyBridge.getLastError(context);
    }

    // 儲存最後一次拍照錯誤訊息。
    public static void setLastError(Context context, String error) {
        PyBridge.setLastError(context, error);
    }
}
