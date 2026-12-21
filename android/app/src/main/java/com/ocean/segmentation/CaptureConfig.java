package com.ocean.segmentation;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.Surface;

import java.util.HashSet;
import java.util.Set;

/** App 設定與執行狀態（全部存在 SharedPreferences，重開機/重啟服務後仍可恢復）。 */
public final class CaptureConfig {

    public static final String CAMERA_PKG = "com.sec.android.app.camera";
    public static final String CAMERA_CLASS = "com.sec.android.app.camera.Camera";

    // 預設每 2 秒拍一張（可在 App 內調整）
    public static final long DEFAULT_INTERVAL_MS = 2000L;
    // 單次快門沒等到對應檔案時，多久視為這次點擊被相機忽略
    public static final long PENDING_PHOTO_TIMEOUT_MS = 20000L;
    // 持續這麼久都沒有任何成功照片，才嘗試重新開啟相機
    public static final long NO_SUCCESS_RELAUNCH_MS = 90000L;
    // 起飛後多久自動開始拍照（預設 10 秒，可在「相機拍照設定」調整）
    private static final String KEY_TAKEOFF_AUTO_START_DELAY_MS = "takeoff_auto_start_delay_ms";
    public static final long DEFAULT_TAKEOFF_AUTO_START_DELAY_MS = 10000L;
    // 拍照中若超過這麼久沒收到任何飛控 MAVLink 訊息，視為飛控失聯並自動停止拍照
    public static final long FC_TELEMETRY_TIMEOUT_MS = 5000L;
    // 失敗後固定等 10 秒再重試 / 重開相機，避免一直搶手機
    public static final long RETRY_DELAY_MS = 10000L;
    // 相機不在前景時，需連續 5 秒且超過 5 秒冷卻才重開（太短會搶手機）
    public static final long CAMERA_MISSING_CONFIRM_MS = 5000L;
    public static final long CAMERA_RESTART_COOLDOWN_MS = 5000L;
    // 50MP 拍攝可能比較慢，等待新檔案最多 12 秒
    public static final long CAPTURE_TIMEOUT_MS = 12000L;
    // 拍照資料夾容量上限 180GB
    public static final long MAX_MEDIA_BYTES = 180L * 1024L * 1024L * 1024L;
    // 手機剩餘空間低於 5GB 時先刪舊照片再拍
    public static final long MIN_FREE_BYTES = 5L * 1024L * 1024L * 1024L;
    // 50MP 照片畫素驗證範圍（8160 x 6120 ≈ 49.9MP）
    public static final long MIN_50MP_PIXELS = 40_000_000L;
    public static final long MAX_50MP_PIXELS = 60_000_000L;
    // 最多刪除舊照片的嘗試次數，避免無限迴圈
    public static final int MAX_DELETE_ATTEMPTS = 30;

    private static final String PREFS = "auto_capture_50mp_prefs";
    private static final String KEY_INTERVAL_MS = "interval_ms";
    private static final String KEY_USER_ROTATION = "user_rotation";
    private static final String KEY_RUNNING = "running";
    private static final String KEY_STOPPED_BY_USER = "stopped_by_user";
    private static final String KEY_CAPTURED_FILES = "captured_files";
    private static final String KEY_CAPTURE_COUNT = "capture_count";
    private static final String KEY_LAST_ERROR = "last_error";
    private static final String KEY_ORIG_SAVED = "orig_rotation_saved";
    private static final String KEY_ORIG_ACCEL = "orig_accelerometer_rotation";
    private static final String KEY_ORIG_USER_ROT = "orig_user_rotation";
    private static final String KEY_ORIG_TIMEOUT = "orig_screen_off_timeout";

    private CaptureConfig() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static long getIntervalMs(Context context) {
        return Math.max(200L, prefs(context).getLong(KEY_INTERVAL_MS, DEFAULT_INTERVAL_MS));
    }

    public static void setIntervalMs(Context context, long ms) {
        prefs(context).edit().putLong(KEY_INTERVAL_MS, ms).apply();
    }

    public static long getTakeoffAutoStartDelayMs(Context context) {
        return Math.max(1000L, prefs(context).getLong(KEY_TAKEOFF_AUTO_START_DELAY_MS,
                DEFAULT_TAKEOFF_AUTO_START_DELAY_MS));
    }

    public static void setTakeoffAutoStartDelayMs(Context context, long ms) {
        prefs(context).edit().putLong(KEY_TAKEOFF_AUTO_START_DELAY_MS, ms).apply();
    }

    // 橫向方向：Surface.ROTATION_90 = 1 或 Surface.ROTATION_270 = 3
    public static int getUserRotation(Context context) {
        int value = prefs(context).getInt(KEY_USER_ROTATION, Surface.ROTATION_90);
        if (value != Surface.ROTATION_90 && value != Surface.ROTATION_270) {
            value = Surface.ROTATION_90;
        }
        return value;
    }

    public static void setUserRotation(Context context, int rotation) {
        prefs(context).edit().putInt(KEY_USER_ROTATION, rotation).apply();
    }

    public static boolean isRunning(Context context) {
        return prefs(context).getBoolean(KEY_RUNNING, false);
    }

    public static void setRunning(Context context, boolean running) {
        prefs(context).edit().putBoolean(KEY_RUNNING, running).apply();
    }

    public static boolean isStoppedByUser(Context context) {
        return prefs(context).getBoolean(KEY_STOPPED_BY_USER, false);
    }

    public static void setStoppedByUser(Context context, boolean stopped) {
        prefs(context).edit().putBoolean(KEY_STOPPED_BY_USER, stopped).apply();
    }

    public static long getCaptureCount(Context context) {
        return prefs(context).getLong(KEY_CAPTURE_COUNT, 0L);
    }

    public static void setCaptureCount(Context context, long count) {
        prefs(context).edit().putLong(KEY_CAPTURE_COUNT, count).apply();
    }

    public static Set<String> getCapturedFiles(Context context) {
        Set<String> raw = prefs(context).getStringSet(KEY_CAPTURED_FILES, null);
        return raw != null ? new HashSet<>(raw) : new HashSet<>();
    }

    public static void setCapturedFiles(Context context, Set<String> files) {
        // 必須傳入新的 HashSet，避免 SharedPreferences 直接持有同一物件
        prefs(context).edit().putStringSet(KEY_CAPTURED_FILES, new HashSet<>(files)).apply();
    }

    public static String getLastError(Context context) {
        String value = prefs(context).getString(KEY_LAST_ERROR, "");
        return value != null ? value : "";
    }

    public static void setLastError(Context context, String error) {
        prefs(context).edit().putString(KEY_LAST_ERROR, error != null ? error : "").apply();
    }

    public static boolean hasSavedOriginalRotation(Context context) {
        return prefs(context).getBoolean(KEY_ORIG_SAVED, false);
    }

    public static void saveOriginalRotation(Context context, int accelerometer,
                                            int userRotation, int screenTimeout) {
        prefs(context).edit()
                .putBoolean(KEY_ORIG_SAVED, true)
                .putInt(KEY_ORIG_ACCEL, accelerometer)
                .putInt(KEY_ORIG_USER_ROT, userRotation)
                .putInt(KEY_ORIG_TIMEOUT, screenTimeout)
                .apply();
    }

    public static int getOrigAccelerometer(Context context) {
        return prefs(context).getInt(KEY_ORIG_ACCEL, 1);
    }

    public static int getOrigUserRotation(Context context) {
        return prefs(context).getInt(KEY_ORIG_USER_ROT, 0);
    }

    public static int getOrigScreenTimeout(Context context) {
        return prefs(context).getInt(KEY_ORIG_TIMEOUT, 30000);
    }

    public static void clearOriginalRotation(Context context) {
        prefs(context).edit().putBoolean(KEY_ORIG_SAVED, false).apply();
    }
}
