package com.ocean.segmentation;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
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
 * photo_upload_server.py（預設 http://10.223.0.10:8000/upload?name=<檔名>，
 * 伺服器位址可在 設定 → 自動辨識設定 修改為 IP:port）。
 *
 * 另外提供 GET /health 測試連線，對應設定頁的「測試連線」按鈕。
 * 上傳格式不限制（jpg/png/dng 等皆可），但 JSON、耗時檔與 .part 暫存檔不上傳。
 * 每個檔案最多重試 3 次，結果寫入 logcat 與 capture_log.txt 方便排查。
 */
public final class PhotoUploadManager {

    private static final String TAG = "OceanSegUpload";
    private static final int MAX_ATTEMPTS = 3;
    private static final long RETRY_DELAY_MS = 1500L;
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 60000;
    private static final int HEALTH_TIMEOUT_MS = 5000;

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

    // 同時輸出到 logcat（OceanSegUpload）與 App 的 capture_log.txt，方便查看上傳日誌
    private static void log(Context context, String message) {
        SessionLog.log(context, message);
        Log.i(TAG, message);
    }

    // 將輸入的伺服器位址正規化；空白代表恢復預設，格式錯誤回傳 null。
    // 接受格式：IP或主機名稱:port（例如 10.223.0.10:8000）
    public static String normalizeServerAddress(String input) {
        if (input == null) return AppPreferences.DEFAULT_UPLOAD_SERVER;
        String s = input.trim();
        // 容錯：使用者若貼上含 http:// 或結尾斜線的位址，自動去掉
        if (s.startsWith("http://")) s = s.substring("http://".length());
        if (s.startsWith("https://")) s = s.substring("https://".length());
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (s.isEmpty()) return AppPreferences.DEFAULT_UPLOAD_SERVER;
        int colon = s.lastIndexOf(':');
        if (colon <= 0 || colon == s.length() - 1) return null;
        String host = s.substring(0, colon);
        String portText = s.substring(colon + 1);
        // 只允許英數字、點與連字號的主機/IP，不允許路徑或空白
        if (!host.matches("[A-Za-z0-9.-]+")) return null;
        if (!portText.matches("[0-9]{1,5}")) return null;
        int port;
        try {
            port = Integer.parseInt(portText);
        } catch (NumberFormatException e) {
            return null;
        }
        if (port < 1 || port > 65535) return null;
        return host + ":" + port;
    }

    // 取得目前設定的伺服器位址（若儲存值異常則退回預設）
    public static String getServerAddress(Context context) {
        String stored = AppPreferences.getUploadServer(context);
        String normalized = normalizeServerAddress(stored);
        return normalized != null ? normalized : AppPreferences.DEFAULT_UPLOAD_SERVER;
    }

    // 由位址組出 http://host:port 基準 URL（不含結尾斜線）
    public static String getBaseUrl(String serverAddress) {
        return "http://" + serverAddress;
    }

    // 取得目前設定下的上傳 URL 前綴（http://host:port/upload）
    public static String getUploadEndpoint(Context context) {
        return getBaseUrl(getServerAddress(context)) + "/upload";
    }

    // 取得目前設定下的健康檢查 URL（GET /health）
    public static String getHealthUrl(Context context) {
        return getBaseUrl(getServerAddress(context)) + "/health";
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
        log(appContext, "upload queued name=" + uploadFile.getName()
                + " size=" + uploadFile.length()
                + " server=" + getServerAddress(appContext));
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
    // elapsed_ms 為手機端計時：從開始連線到讀完伺服器回應的端到端時間
    private static void uploadWithRetry(Context context, File file) {
        Exception lastError = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            if (!file.isFile()) {
                log(context, "upload aborted: file missing name=" + file.getName());
                return;
            }
            // 每次嘗試都重新讀取設定，修改伺服器位址後下一個請求立即套用
            String server = getServerAddress(context);
            long startedAt = SystemClock.elapsedRealtime();
            try {
                int code = postFile(context, server, file);
                long elapsedMs = SystemClock.elapsedRealtime() - startedAt;
                if (code >= 200 && code < 300) {
                    log(context, "upload OK name=" + file.getName()
                            + " size=" + file.length() + " attempt=" + attempt
                            + " server=" + server + " elapsed_ms=" + elapsedMs);
                    return;
                }
                lastError = new IOException("HTTP " + code);
                log(context, "upload failed name=" + file.getName()
                        + " attempt=" + attempt + "/" + MAX_ATTEMPTS
                        + " server=" + server + " elapsed_ms=" + elapsedMs
                        + " error=" + lastError.getMessage());
            } catch (Exception e) {
                lastError = e;
                long elapsedMs = SystemClock.elapsedRealtime() - startedAt;
                log(context, "upload failed name=" + file.getName()
                        + " attempt=" + attempt + "/" + MAX_ATTEMPTS
                        + " server=" + server + " elapsed_ms=" + elapsedMs
                        + " error=" + e.getMessage());
            }
            if (attempt < MAX_ATTEMPTS) {
                try {
                    Thread.sleep(RETRY_DELAY_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
        log(context, "upload GIVE UP name=" + file.getName()
                + " error=" + (lastError != null ? lastError.getMessage() : "?"));
    }

    // 實際建立 HTTP POST 連線並串流檔案內容，回傳 HTTP 狀態碼
    private static int postFile(Context context, String server, File file) throws IOException {
        HttpURLConnection conn = null;
        try {
            String encodedName = URLEncoder.encode(file.getName(), "UTF-8").replace("+", "%20");
            URL url = new URL(getBaseUrl(server) + "/upload?name=" + encodedName);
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

    // 以 HTTP GET /health 測試目前設定的伺服器是否可連線（同步方法，請在背景執行緒呼叫）
    public static String testConnection(Context context) {
        String server = getServerAddress(context);
        String healthUrl = getBaseUrl(server) + "/health";
        HttpURLConnection conn = null;
        long startedAt = SystemClock.elapsedRealtime();
        try {
            URL url = new URL(healthUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(HEALTH_TIMEOUT_MS);
            conn.setReadTimeout(HEALTH_TIMEOUT_MS);
            conn.setRequestProperty("Connection", "close");
            int code = conn.getResponseCode();
            InputStream in = code >= 200 && code < 300
                    ? conn.getInputStream() : conn.getErrorStream();
            String body = "";
            if (in != null) {
                try (InputStream r = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[512];
                    int n;
                    int total = 0;
                    while ((n = r.read(buf)) != -1 && total < 1024) {
                        out.write(buf, 0, Math.min(n, 1024 - total));
                        total += n;
                    }
                    body = out.toString("UTF-8").trim();
                }
            }
            long elapsedMs = SystemClock.elapsedRealtime() - startedAt;
            String result;
            if (code >= 200 && code < 300) {
                result = "連線正常（HTTP " + code + "，" + elapsedMs + "ms）：" + healthUrl
                        + (body.isEmpty() ? "" : " 回應 " + body);
            } else {
                result = "伺服器回應異常（HTTP " + code + "）：" + healthUrl;
            }
            log(context, "health test server=" + server + " elapsed_ms=" + elapsedMs
                    + " result=" + result);
            return result;
        } catch (Exception e) {
            long elapsedMs = SystemClock.elapsedRealtime() - startedAt;
            String msg = e.getMessage();
            if (msg == null || msg.isEmpty()) msg = e.getClass().getSimpleName();
            String result = "連線失敗：" + healthUrl + "（" + msg + "）";
            log(context, "health test server=" + server + " elapsed_ms=" + elapsedMs
                    + " failed: " + msg);
            return result;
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
