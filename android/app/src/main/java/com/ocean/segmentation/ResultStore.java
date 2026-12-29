package com.ocean.segmentation;

import android.content.Context;
import android.graphics.Bitmap;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 辨識結果儲存 Java 薄 facade。
 *
 * 目錄遷移、檔名規則、列表排序、舊 JSON 清理、timing 讀寫、50 張/容量裁切都已移到
 * Python `ocean_app/result_store.py`；本類別只保留 Bitmap.compress(JPEG) 與寫檔等
 * 必須使用 Android API 的部分。
 */
public class ResultStore {

    public static final String DIR_NAME = "seg_image";
    public static final String PREV_DIR_NAME = "prev_image";
    public static final String AUTO_CAPTURE_DIR_NAME = "auto_capture_image";
    private static final int JPEG_QUALITY = 95;

    // 工具類別建構子（禁止實例化）。
    private ResultStore() {
    }

    // 取得 seg_image 資料夾（Python 負責建立與舊 seg_picture 遷移）
    public static File getDir(Context context) {
        return dirFromPython(context, "seg");
    }

    // 取得自動拍照原圖資料夾 auto_capture_image
    public static File getAutoCaptureDir(Context context) {
        return dirFromPython(context, "auto");
    }

    // 取得主頁面歷史查看區 prev_image 資料夾
    public static File getPrevDir(Context context) {
        return dirFromPython(context, "prev");
    }

    // 取得 Python 管理的目錄路徑並轉成 File。
    private static File dirFromPython(Context context, String kind) {
        String path = PyBridge.resultGetDir(context, kind);
        return new File(path == null ? "" : path);
    }

    // 列出指定類型目錄的 JPEG（由 Python 依檔名新到舊排序）。
    private static List<File> listFromPython(Context context, String kind) {
        List<File> result = new ArrayList<>();
        String[] paths = PyBridge.resultListImages(context, kind);
        if (paths != null) {
            for (String path : paths) {
                if (path != null && !path.isEmpty()) {
                    result.add(new File(path));
                }
            }
        }
        return result;
    }

    // 只列出 .jpg 結果圖（JSON 不顯示），新的排前面
    public static List<File> listImages(Context context) {
        return listFromPython(context, "seg");
    }

    // 列出 prev_image 的歷史圖片，新的排前面（最左邊最新）
    public static List<File> listPrevImages(Context context) {
        return listFromPython(context, "prev");
    }

    // 列出 auto_capture_image 的自動拍照原圖，新的排前面
    public static List<File> listAutoCaptureImages(Context context) {
        return listFromPython(context, "auto");
    }

    // 同名 JSON 的路徑（僅用於清理舊版殘留檔案，新流程不再寫入 JSON）
    public static File jsonFor(File image) {
        if (image == null) return null;
        String path = PyBridge.resultJsonFor(image.getAbsolutePath());
        return (path == null || path.isEmpty()) ? null : new File(path);
    }

    // 刪除指定圖片同名的 JSON（畫完框後自動清除，避免佔用手機空間）
    public static void deleteJsonSidecar(File image) {
        if (image == null) return;
        PyBridge.resultDeleteJsonSidecar(image.getAbsolutePath());
    }

    // 清理 seg_image 與 prev_image 內舊版遺留的所有 JSON 檔
    public static void cleanupLegacyJson(Context context) {
        if (context == null) return;
        PyBridge.resultCleanupLegacyJson(context);
    }

    // 同名耗時訊息檔（僅 prev_image 使用，記錄每張預覽圖對應的耗時文字）
    public static File timingFor(File image) {
        if (image == null) return null;
        String path = PyBridge.resultTimingFor(image.getAbsolutePath());
        return (path == null || path.isEmpty()) ? null : new File(path);
    }

    // 寫入某張預覽圖的耗時訊息（Python 檔案 I/O）
    public static void saveTiming(File image, String timing) {
        if (image == null) return;
        PyBridge.resultSaveTiming(image.getAbsolutePath(), timing);
    }

    // 讀取某張預覽圖的耗時訊息，沒有則回傳 null
    public static String readTiming(File image) {
        if (image == null) return null;
        String text = PyBridge.resultReadTiming(image.getAbsolutePath());
        return (text == null || text.isEmpty()) ? null : text;
    }

    // 清空指定資料夾內所有檔案（刪除全部用；autoCapture=true 清 Camera2，false 清 seg）
    public static void clearDir(Context context, boolean autoCapture) {
        PyBridge.resultClearDir(context, autoCapture);
    }

    // 清空指定類型目錄（seg / prev / auto）
    public static void clearKind(Context context, String kind) {
        PyBridge.resultClearKind(context, kind);
    }

    // 同時刪除圖片、舊版同名 JSON 與耗時訊息檔
    public static void deletePair(File image) {
        if (image == null) return;
        PyBridge.resultDeletePair(image.getAbsolutePath());
    }

    // 向 Python 配置新檔名（prefix_yyyyMMdd_HHmmss_SSS[_n].jpg）。
    private static File allocateImage(Context context, String kind, String prefix)
            throws IOException {
        String path = PyBridge.resultAllocatePath(context, kind, prefix);
        if (path == null || path.isEmpty()) {
            throw new IOException("無法配置結果圖路徑");
        }
        return new File(path);
    }

    // 以 Android Bitmap.compress 寫入 JPEG 檔案。
    private static void writeJpeg(File image, Bitmap bitmap) throws IOException {
        try (FileOutputStream out = new FileOutputStream(image)) {
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out);
        }
    }

    // 儲存到 seg_image（自動儲存）：Python 配置路徑，Java 寫 JPEG，Python 清理/裁切
    public static File saveResult(Context context, Bitmap overlay) throws IOException {
        File saved = allocateImage(context, "seg", "seg");
        writeJpeg(saved, overlay);
        PyBridge.resultAfterSegSave(context, saved.getAbsolutePath());
        return saved;
    }

    // 儲存自動拍照原圖 JPEG 到 auto_capture_image（Python 配置路徑與容量裁切）
    public static File saveAutoCapture(Context context, byte[] jpeg) throws IOException {
        File image = allocateImage(context, "auto", "cap");
        try (FileOutputStream out = new FileOutputStream(image)) {
            out.write(jpeg);
        }
        PyBridge.resultAfterAutoCaptureSave(context, image.getAbsolutePath());
        return image;
    }

    // 儲存到 prev_image（主頁歷史）：Python 配置路徑與 50 張上限裁切
    public static File savePrevResult(Context context, Bitmap overlay)
            throws IOException {
        File saved = allocateImage(context, "prev", "prev");
        writeJpeg(saved, overlay);
        PyBridge.resultAfterPrevResultSave(context, saved.getAbsolutePath());
        return saved;
    }

    // 儲存未推論的原圖預覽到 prev_image
    public static File savePrevOriginal(Context context, Bitmap bitmap) throws IOException {
        return savePrevOriginal(context, bitmap, "原圖（未執行自動辨識）");
    }

    // 儲存原圖預覽並寫入指定耗時文字（例如純海篩選耗時）
    public static File savePrevOriginal(Context context, Bitmap bitmap, String timing)
            throws IOException {
        File image = allocateImage(context, "prev", "prev");
        writeJpeg(image, bitmap);
        PyBridge.resultAfterPrevOriginalSave(context, image.getAbsolutePath(), timing);
        return image;
    }
}
