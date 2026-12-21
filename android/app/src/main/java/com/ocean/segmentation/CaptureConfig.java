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
    public static final long PENDING_PHOTO_TIMEOUT_MS = 20000L;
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

    private CaptureConfig() {
    }

    public static long getIntervalMs(Context context) {
        return PyBridge.getIntervalMs(context);
    }

    public static void setIntervalMs(Context context, long ms) {
        PyBridge.setIntervalMs(context, ms);
    }

    public static long getTakeoffAutoStartDelayMs(Context context) {
        return PyBridge.getTakeoffAutoStartDelayMs(context);
    }

    public static void setTakeoffAutoStartDelayMs(Context context, long ms) {
        PyBridge.setTakeoffAutoStartDelayMs(context, ms);
    }

    public static int getUserRotation(Context context) {
        return PyBridge.getUserRotation(context);
    }

    public static void setUserRotation(Context context, int rotation) {
        PyBridge.setUserRotation(context, rotation);
    }

    public static boolean isRunning(Context context) {
        return PyBridge.isRunning(context);
    }

    public static void setRunning(Context context, boolean running) {
        PyBridge.setRunning(context, running);
    }

    public static boolean isStoppedByUser(Context context) {
        return PyBridge.isStoppedByUser(context);
    }

    public static void setStoppedByUser(Context context, boolean stopped) {
        PyBridge.setStoppedByUser(context, stopped);
    }

    public static long getCaptureCount(Context context) {
        return PyBridge.getCaptureCount(context);
    }

    public static void setCaptureCount(Context context, long count) {
        PyBridge.setCaptureCount(context, count);
    }

    public static String getLastError(Context context) {
        return PyBridge.getLastError(context);
    }

    public static void setLastError(Context context, String error) {
        PyBridge.setLastError(context, error);
    }
}
