package com.ocean.segmentation;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 同時輸出 logcat 與 App 外部檔案 capture_log.txt，方便事後檢查拍照狀況。 */
public final class SessionLog {

    private static final String TAG = "AutoCapture50MP";
    private static final long MAX_LOG_BYTES = 2L * 1024L * 1024L;

    // 工具類別建構子（禁止實例化）。
    private SessionLog() {
    }

    // 同時輸出到 logcat 與 App 專屬 capture_log.txt（自動裁切過大檔案）。
    public static void log(Context context, String message) {
        Log.i(TAG, message);
        if (context == null) return;
        try {
            File dir = context.getApplicationContext().getExternalFilesDir(null);
            if (dir == null) return;
            if (!dir.exists()) dir.mkdirs();
            File file = new File(dir, "capture_log.txt");
            if (file.exists() && file.length() > MAX_LOG_BYTES) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
            String time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
                    .format(new Date());
            String line = time + " " + message + "\n";
            try (FileOutputStream out = new FileOutputStream(file, true)) {
                out.write(line.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }
}
