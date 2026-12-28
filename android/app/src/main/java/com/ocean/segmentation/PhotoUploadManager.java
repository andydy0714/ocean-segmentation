package com.ocean.segmentation;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 辨識結果自動上傳管理：以背景單執行緒排隊，使用 HTTP POST 將圖片送到地面站
 * photo_upload_server.py（固定 http://10.223.0.10:8000/upload?name=<檔名>）。
 *
 * 上傳格式不限制（jpg/png/dng 等皆可），但 JSON、耗時檔與 .part 暫存檔不上傳。
 * 每個檔案最多重試 3 次，結果寫入 logcat 與 capture_log.txt 方便排查。
 */
public final class PhotoUploadManager {

    // 地面站接收位址（由 PC 手動啟動 ground_station/photo_upload_server.py 監聽 8000）
    public static final String UPLOAD_URL = "http://10.223.0.10:8000/upload";
    private static final String TAG = "OceanSegUpload";
    private static final int MAX_ATTEMPTS = 3;
    private static final long RETRY_DELAY_MS = 1500L;
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 60000;

    // 單一背景執行緒依序上傳，避免同時開多條連線佔用 radio 頻寬
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(
            new ThreadFactory() {
                // 建立具名背景執行緒，方便從 logcat 辨識上傳工作。
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "OceanSegUpload");
                    t.setDaemon(true);
                    return t;
                }
            });

    // 工具類別建構子（禁止實例化）。
    private PhotoUploadManager() {
    }

    // 將圖片排入背景上傳佇列；成功排入回傳 true，設定關閉或檔案無效回傳 false
    public static boolean enqueue(Context context, File file) {
        if (context == null || file == null || !file.isFile() || file.length() <= 0) {
            return false;
        }
        if (!AppPreferences.isAutoUpload(context)) {
            return false;
        }
        String lower = file.getName().toLowerCase(Locale.US);
        // JSON 與耗時資訊不上傳
        if (lower.endsWith(".json") || lower.endsWith(".timing") || lower.endsWith(".part")) {
            return false;
        }
        final Context appContext = context.getApplicationContext();
        final File uploadFile = file;
        SessionLog.log(appContext, "upload queued name=" + uploadFile.getName()
                + " size=" + uploadFile.length());
        EXECUTOR.execute(new Runnable() {
            // 在背景執行緒執行上傳與重試。
            @Override
            public void run() {
                uploadWithRetry(appContext, uploadFile);
            }
        });
        return true;
    }

    // 嘗試上傳，失敗時等待後重試；全部失敗則記錄最後錯誤
    private static void uploadWithRetry(Context context, File file) {
        Exception lastError = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            if (!file.isFile()) {
                SessionLog.log(context, "upload aborted: file missing name=" + file.getName());
                return;
            }
            try {
                int code = postFile(file);
                if (code >= 200 && code < 300) {
                    SessionLog.log(context, "upload OK name=" + file.getName()
                            + " size=" + file.length() + " attempt=" + attempt);
                    return;
                }
                lastError = new IOException("HTTP " + code);
            } catch (Exception e) {
                lastError = e;
            }
            SessionLog.log(context, "upload failed name=" + file.getName()
                    + " attempt=" + attempt + "/" + MAX_ATTEMPTS
                    + " error=" + (lastError != null ? lastError.getMessage() : "?"));
            if (attempt < MAX_ATTEMPTS) {
                try {
                    Thread.sleep(RETRY_DELAY_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
        SessionLog.log(context, "upload GIVE UP name=" + file.getName()
                + " error=" + (lastError != null ? lastError.getMessage() : "?"));
    }

    // 實際建立 HTTP POST 連線並串流檔案內容，回傳 HTTP 狀態碼
    private static int postFile(File file) throws IOException {
        HttpURLConnection conn = null;
        try {
            String encodedName = URLEncoder.encode(file.getName(), "UTF-8").replace("+", "%20");
            URL url = new URL(UPLOAD_URL + "?name=" + encodedName);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("Content-Type", contentTypeFor(file.getName()));
            conn.setRequestProperty("Connection", "close");
            // 使用固定長度串流送檔，避免大檔（例如 DNG）一次全部載入記憶體
            conn.setFixedLengthStreamingMode(file.length());
            try (OutputStream out = conn.getOutputStream();
                 FileInputStream in = new FileInputStream(file)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                out.flush();
            }
            int code = conn.getResponseCode();
            InputStream resp = code >= 200 && code < 300
                    ? conn.getInputStream() : conn.getErrorStream();
            if (resp != null) {
                try (InputStream r = resp) {
                    byte[] tmp = new byte[512];
                    while (r.read(tmp) != -1) {
                        // 讀完回應讓連線正常結束
                    }
                }
            }
            return code;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    // 依副檔名決定 Content-Type（伺服器不限制格式，僅用於標示）
    private static String contentTypeFor(String name) {
        String lower = name.toLowerCase(Locale.US);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".dng")) return "image/x-adobe-dng";
        if (lower.endsWith(".heic") || lower.endsWith(".heif")) return "image/heic";
        return "application/octet-stream";
    }
}
