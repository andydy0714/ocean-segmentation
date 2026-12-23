package com.ocean.segmentation;

import android.content.Context;
import android.os.PowerManager;
import android.os.SystemClock;

/**
 * 螢幕 WakeLock 控制器：飛控心跳在線或拍照中保持螢幕常亮，
 * 若螢幕被關閉會重新取得 WakeLock 以觸發 ACQUIRE_CAUSES_WAKEUP。
 */
public final class ScreenWakeController {

    private static final long WAKE_LOCK_TIMEOUT_MS = 15000L;
    private static final long WAKE_RETRY_LOG_INTERVAL_MS = 5000L;

    private final Context context;
    private PowerManager.WakeLock screenWakeLock;
    private boolean wakeLockActive = false;
    private long lastWakeRetryAt = 0;

    // 建立螢幕 WakeLock 控制器。
    public ScreenWakeController(Context context) {
        this.context = context.getApplicationContext();
    }

    // 維持或關閉螢幕常亮 WakeLock：true 表示應保持常亮，false 釋放。
    @SuppressWarnings("deprecation")
    public void update(boolean keepOn) {
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm == null) return;
            long now = SystemClock.uptimeMillis();
            if (keepOn) {
                if (screenWakeLock == null) {
                    screenWakeLock = pm.newWakeLock(
                            PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                                    | PowerManager.ACQUIRE_CAUSES_WAKEUP,
                            "OceanSeg:captureScreen");
                    screenWakeLock.setReferenceCounted(false);
                }
                // 防護層：若拍照中/飛控心跳中螢幕仍被關閉，先釋放再重新 acquire，
                // 讓 ACQUIRE_CAUSES_WAKEUP 能重新點亮螢幕，而不是只更新已持有的鎖
                if (!pm.isInteractive() && screenWakeLock.isHeld()) {
                    screenWakeLock.release();
                    if (now - lastWakeRetryAt >= WAKE_RETRY_LOG_INTERVAL_MS) {
                        lastWakeRetryAt = now;
                        SessionLog.log(context,
                                "WATCHDOG: screen off while active -> reacquire wake lock");
                    }
                }
                // 狀態輪詢每 500ms 會重新 acquire 刷新 timeout，螢幕保持恆亮
                screenWakeLock.acquire(WAKE_LOCK_TIMEOUT_MS);
                if (!wakeLockActive) {
                    wakeLockActive = true;
                    SessionLog.log(context, "screen wake lock ON (FC heartbeat or capturing)");
                }
            } else {
                if (screenWakeLock != null && screenWakeLock.isHeld()) {
                    screenWakeLock.release();
                }
                if (wakeLockActive) {
                    wakeLockActive = false;
                    SessionLog.log(context, "screen wake lock OFF");
                }
            }
        } catch (Exception e) {
            SessionLog.log(context, "updateScreenWake failed: " + e);
        }
    }

    // 強制釋放螢幕 WakeLock（Service 銷毀時使用）。
    public void release() {
        try {
            if (screenWakeLock != null && screenWakeLock.isHeld()) {
                screenWakeLock.release();
            }
            wakeLockActive = false;
        } catch (Exception ignored) {
        }
    }
}
