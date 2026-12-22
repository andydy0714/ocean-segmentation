package com.ocean.segmentation;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 開機廣播接收器：手機重開機後記錄開機事件。
 * 無障礙服務本身由 Android 系統在解鎖後自動重新綁定，這裡不主動開啟主畫面，
 * 只確保服務程序與 MAVLink/USB 待命路徑會被系統喚起。
 */
public class BootReceiver extends BroadcastReceiver {

    // 收到開機完成廣播時記錄 log；不啟動 UI，交由系統綁定無障礙服務
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }
        SessionLog.log(context, "BOOT_COMPLETED received -> waiting for system accessibility bind");
    }
}
