package com.ocean.segmentation;

import android.content.Context;

import java.io.File;

/**
 * 辨識結果自動上傳的 Java 薄外殼。
 * 實際 HTTP POST /upload、GET /health、佇列與重試、位址驗證與日誌都已移到
 * Python `ocean_app.upload`；本類別只保留既有公開方法供 Activity/RecognitionPipeline 呼叫。
 */
public final class PhotoUploadManager {

    // 工具類別建構子（禁止實例化）。
    private PhotoUploadManager() {
    }

    // 驗證並正規化伺服器位址；空白恢復預設，格式錯誤回傳 null（Python 回傳空字串）
    public static String normalizeServerAddress(String input) {
        return PyBridge.uploadNormalizeServer(input);
    }

    // 取得目前設定的伺服器位址（IP:port）
    public static String getServerAddress(Context context) {
        return PyBridge.uploadGetServerAddress(context);
    }

    // 由位址組出 http://host:port 基準 URL（不含結尾斜線）
    public static String getBaseUrl(String serverAddress) {
        return "http://" + serverAddress;
    }

    // 取得目前設定下的上傳 URL 前綴（http://host:port/upload）
    public static String getUploadEndpoint(Context context) {
        return PyBridge.uploadGetUploadEndpoint(context);
    }

    // 將圖片交給 Python 背景上傳佇列（不帶拍攝 metadata）；成功排入回傳 true
    public static boolean enqueue(Context context, File file) {
        return enqueue(context, file, null);
    }

    // 將圖片與拍照時間/經緯度交給 Python 背景上傳佇列
    public static boolean enqueue(Context context, File file, PhotoMetadata metadata) {
        if (context == null || file == null) return false;
        long timeMs = metadata != null ? metadata.captureTimeMs : 0L;
        String lat = metadata != null ? metadata.latitudeText() : "";
        String lon = metadata != null ? metadata.longitudeText() : "";
        return PyBridge.uploadEnqueue(context, file.getAbsolutePath(), timeMs, lat, lon);
    }

    // 以 Python HTTP GET /health 測試連線（同步方法，呼叫端需在背景執行緒執行）
    public static String testConnection(Context context) {
        return PyBridge.uploadTestConnection(context);
    }
}
