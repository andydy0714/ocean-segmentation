package com.ocean.segmentation;

import android.content.Context;

/**
 * Android Java 外殼的設定常數與薄代理。
 * 設定讀寫透過 SettingsGateway 委派 Python ocean_app.settings；
 * 容量與 50MP 規則的單一來源在 Python ocean_app.storage，不在此重複定義。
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

    // 設定代理工具類別建構子（禁止實例化）。
    private CaptureConfig() {
    }

    // 建立對應目前 Context 的設定 Gateway。
    private static SettingsGateway settings(Context context) {
        return new SettingsGateway(context);
    }

    // 讀取拍照間隔（委派 Python 設定）。
    public static long getIntervalMs(Context context) {
        return settings(context).getIntervalMs();
    }

    // 儲存拍照間隔（委派 Python 設定）。
    public static void setIntervalMs(Context context, long ms) {
        settings(context).setIntervalMs(ms);
    }

    // 讀取解鎖電機後延遲開始拍照時間（armed=true 即開始計時）。
    public static long getTakeoffAutoStartDelayMs(Context context) {
        return settings(context).getTakeoffAutoStartDelayMs();
    }

    // 儲存解鎖電機後延遲開始拍照時間。
    public static void setTakeoffAutoStartDelayMs(Context context, long ms) {
        settings(context).setTakeoffAutoStartDelayMs(ms);
    }

    // 讀取橫向照片方向設定（90 或 270 度）。
    public static int getUserRotation(Context context) {
        return settings(context).getUserRotation();
    }

    // 儲存橫向照片方向設定。
    public static void setUserRotation(Context context, int rotation) {
        settings(context).setUserRotation(rotation);
    }

    // 讀取目前是否正在相機拍照。
    public static boolean isRunning(Context context) {
        return settings(context).isRunning();
    }

    // 儲存相機拍照執行狀態。
    public static void setRunning(Context context, boolean running) {
        settings(context).setRunning(running);
    }

    // 讀取是否由使用者手動停止。
    public static boolean isStoppedByUser(Context context) {
        return settings(context).isStoppedByUser();
    }

    // 儲存使用者手動停止旗標。
    public static void setStoppedByUser(Context context, boolean stopped) {
        settings(context).setStoppedByUser(stopped);
    }

    // 讀取已成功拍攝的照片張數。
    public static long getCaptureCount(Context context) {
        return settings(context).getCaptureCount();
    }

    // 儲存已成功拍攝的照片張數。
    public static void setCaptureCount(Context context, long count) {
        settings(context).setCaptureCount(count);
    }

    // 讀取最後一次拍照錯誤訊息。
    public static String getLastError(Context context) {
        return settings(context).getLastError();
    }

    // 儲存最後一次拍照錯誤訊息。
    public static void setLastError(Context context, String error) {
        settings(context).setLastError(error);
    }

    // 讀取 TCP client 飛控主機位址。
    public static String getFcTcpHost(Context context) {
        return settings(context).getFcTcpHost();
    }

    // 讀取 TCP client 飛控埠。
    public static int getFcTcpPort(Context context) {
        return settings(context).getFcTcpPort();
    }

    // 讀取 USB serial baud rate。
    public static int getFcSerialBaud(Context context) {
        return settings(context).getFcSerialBaud();
    }
}
