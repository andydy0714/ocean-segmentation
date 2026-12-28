package com.ocean.segmentation;

import android.content.Context;
import android.graphics.Bitmap;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 辨識結果儲存位置（App 專屬外部資料夾，不會出現在系統相簿）。
 * - seg_image：自動儲存開關開啟時保存的結果
 * - prev_image：主頁面左右滑動查看的歷史結果（最多 50 張）
 * - 畫框完成後不再保存 JSON，只保留結果圖片與 timing 文字檔
 */
public class ResultStore {

    // 設定讀寫已移至 AppPreferences，本類別只負責圖片/timing 檔案儲存與裁切。

    public static final String DIR_NAME = "seg_image";
    public static final String PREV_DIR_NAME = "prev_image";
    public static final String AUTO_CAPTURE_DIR_NAME = "auto_capture_image";
    private static final String OLD_DIR_NAME = "seg_picture";
    private static final int MAX_PREV_IMAGES = 50;
    // seg_image 總容量上限：超過 50GB 就從最舊的開始刪（圖片與舊版 JSON 一起刪）
    private static final long MAX_SEG_BYTES = 50L * 1024 * 1024 * 1024;
    // auto_capture_image 總容量上限：超過 150GB 就從最舊的原圖開始刪
    private static final long MAX_AUTO_CAPTURE_BYTES = 150L * 1024 * 1024 * 1024;

    // 取得 App 專屬外部儲存根目錄
    private static File baseDir(Context context) {
        File base = context.getExternalFilesDir(null);
        return base != null ? base : context.getFilesDir();
    }

    // 取得 seg_image 資料夾，並把舊版 seg_picture 自動改名遷移
    public static File getDir(Context context) {
        File base = baseDir(context);
        File dir = new File(base, DIR_NAME);
        File old = new File(base, OLD_DIR_NAME);
        if (!dir.exists() && old.exists()) {
            //noinspection ResultOfMethodCallIgnored
            old.renameTo(dir);
        }
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    // 取得自動拍照原圖資料夾 auto_capture_image
    public static File getAutoCaptureDir(Context context) {
        File dir = new File(baseDir(context), AUTO_CAPTURE_DIR_NAME);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    // 取得主頁面歷史查看區 prev_image 資料夾
    public static File getPrevDir(Context context) {
        File dir = new File(baseDir(context), PREV_DIR_NAME);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    // 只列出 .jpg 結果圖（JSON 不顯示），新的排前面
    public static List<File> listImages(Context context) {
        return listImagesIn(getDir(context));
    }

    // 列出 prev_image 的歷史圖片，新的排前面（最左邊最新）
    public static List<File> listPrevImages(Context context) {
        return listImagesIn(getPrevDir(context));
    }

    // 列出 auto_capture_image 的自動拍照原圖，新的排前面
    public static List<File> listAutoCaptureImages(Context context) {
        return listImagesIn(getAutoCaptureDir(context));
    }

    // 列出目錄中的圖片檔並依時間排序。
    private static List<File> listImagesIn(File dir) {
        File[] files = dir.listFiles();
        List<File> result = new ArrayList<>();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.getName().toLowerCase(Locale.US).endsWith(".jpg")) {
                    result.add(f);
                }
            }
        }
        Collections.sort(result, new Comparator<File>() {
            // 依檔案最後修改時間比較（新到舊）。
            @Override
            public int compare(File a, File b) {
                return b.getName().compareTo(a.getName());
            }
        });
        return result;
    }

    // 同名 JSON 的路徑（僅用於清理舊版殘留檔案，新流程不再寫入 JSON）
    public static File jsonFor(File image) {
        if (image == null) return null;
        String name = image.getName();
        int dot = name.lastIndexOf('.');
        String stem = dot >= 0 ? name.substring(0, dot) : name;
        return new File(image.getParentFile(), stem + ".json");
    }

    // 刪除指定圖片同名的 JSON（畫完框後自動清除，避免佔用手機空間）
    public static void deleteJsonSidecar(File image) {
        if (image == null) return;
        File json = jsonFor(image);
        if (json != null && json.exists()) {
            //noinspection ResultOfMethodCallIgnored
            json.delete();
        }
    }

    // 清理 seg_image 與 prev_image 內舊版遺留的所有 JSON 檔
    public static void cleanupLegacyJson(Context context) {
        if (context == null) return;
        cleanupLegacyJsonIn(getDir(context));
        cleanupLegacyJsonIn(getPrevDir(context));
    }

    // 刪除單一資料夾內所有 .json 檔。
    private static void cleanupLegacyJsonIn(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isFile() && f.getName().toLowerCase(Locale.US).endsWith(".json")) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    // 同名耗時訊息檔（僅 prev_image 使用，記錄每張預覽圖對應的耗時文字）
    public static File timingFor(File image) {
        String name = image.getName();
        int dot = name.lastIndexOf('.');
        String stem = dot >= 0 ? name.substring(0, dot) : name;
        return new File(image.getParentFile(), stem + ".timing");
    }

    // 寫入某張預覽圖的耗時訊息
    public static void saveTiming(File image, String timing) {
        if (image == null) return;
        try (FileOutputStream out = new FileOutputStream(timingFor(image))) {
            out.write(timing != null ? timing.getBytes(StandardCharsets.UTF_8) : new byte[0]);
        } catch (Exception ignored) {
        }
    }

    // 讀取某張預覽圖的耗時訊息，沒有則回傳 null
    public static String readTiming(File image) {
        if (image == null) return null;
        File file = timingFor(image);
        if (!file.exists()) return null;
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return out.toString("UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    // 清空指定資料夾內所有檔案（刪除全部用）
    public static void clearDir(Context context, boolean autoCapture) {
        File dir = autoCapture ? getAutoCaptureDir(context) : getDir(context);
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile()) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        }
    }

    // 同時刪除圖片、舊版同名 JSON 與耗時訊息檔
    public static void deletePair(File image) {
        if (image == null) return;
        //noinspection ResultOfMethodCallIgnored
        image.delete();
        File json = jsonFor(image);
        if (json != null && json.exists()) {
            //noinspection ResultOfMethodCallIgnored
            json.delete();
        }
        File timing = timingFor(image);
        if (timing.exists()) {
            //noinspection ResultOfMethodCallIgnored
            timing.delete();
        }
    }

    // 儲存結果圖（JPEG）；畫完框後不寫入 JSON，並確保沒有同名殘留 JSON
    private static File saveToDir(File dir, String prefix, Bitmap overlay)
            throws IOException {
        String time = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
        String stem = prefix + "_" + time;
        File image = new File(dir, stem + ".jpg");
        int n = 1;
        while (image.exists()) {
            image = new File(dir, stem + "_" + n + ".jpg");
            n++;
        }
        try (FileOutputStream out = new FileOutputStream(image)) {
            overlay.compress(Bitmap.CompressFormat.JPEG, 95, out);
        }
        // 畫框後 JSON 自動清除，不留在手機端
        deleteJsonSidecar(image);
        return image;
    }

    // 儲存到 seg_image（自動儲存），並檢查資料夾容量是否超過 50GB
    public static File saveResult(Context context, Bitmap overlay) throws IOException {
        File dir = getDir(context);
        File saved = saveToDir(dir, "seg", overlay);
        pruneDirBySize(dir, MAX_SEG_BYTES);
        return saved;
    }

    // 資料夾總大小超過上限時，從最舊的圖片開始刪除（含同名 JSON）
    private static void pruneDirBySize(File dir, long maxBytes) {
        List<File> images = listImagesIn(dir);
        long total = 0;
        for (File img : images) {
            total += img.length();
            File json = jsonFor(img);
            if (json.exists()) total += json.length();
        }
        if (total <= maxBytes) return;
        // images 已依新→舊排序，從最後面（最舊）開始刪
        for (int i = images.size() - 1; i >= 0 && total > maxBytes; i--) {
            File img = images.get(i);
            File json = jsonFor(img);
            long size = img.length() + (json.exists() ? json.length() : 0);
            deletePair(img);
            total -= size;
        }
    }

    // 儲存自動拍照原圖 JPEG 到 auto_capture_image，並檢查容量是否超過 100GB
    public static File saveAutoCapture(Context context, byte[] jpeg) throws IOException {
        File dir = getAutoCaptureDir(context);
        String time = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
        File image = new File(dir, "cap_" + time + ".jpg");
        int n = 1;
        while (image.exists()) {
            image = new File(dir, "cap_" + time + "_" + n + ".jpg");
            n++;
        }
        try (FileOutputStream out = new FileOutputStream(image)) {
            out.write(jpeg);
        }
        pruneDirBySize(dir, MAX_AUTO_CAPTURE_BYTES);
        return image;
    }

    // 儲存到 prev_image（主頁歷史），超過 50 張就刪掉最舊的圖片與舊版 JSON
    public static File savePrevResult(Context context, Bitmap overlay)
            throws IOException {
        File dir = getPrevDir(context);
        File saved = saveToDir(dir, "prev", overlay);
        prunePrevCount(dir);
        return saved;
    }

    // 儲存未推論的原圖預覽到 prev_image（僅圖片與耗時說明，不產生辨識 JSON）
    public static File savePrevOriginal(Context context, Bitmap bitmap) throws IOException {
        return savePrevOriginal(context, bitmap, "原圖（未執行自動辨識）");
    }

    // 儲存原圖預覽並寫入指定耗時文字（例如純海篩選耗時）
    public static File savePrevOriginal(Context context, Bitmap bitmap, String timing)
            throws IOException {
        File dir = getPrevDir(context);
        String time = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
        File image = new File(dir, "prev_" + time + ".jpg");
        int n = 1;
        while (image.exists()) {
            image = new File(dir, "prev_" + time + "_" + n + ".jpg");
            n++;
        }
        try (FileOutputStream out = new FileOutputStream(image)) {
            bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out);
        }
        saveTiming(image, timing != null ? timing : "無耗時資訊");
        prunePrevCount(dir);
        return image;
    }

    // prev_image 最多保留 50 張
    private static void prunePrevCount(File dir) {
        List<File> images = listImagesIn(dir);
        for (int i = MAX_PREV_IMAGES; i < images.size(); i++) {
            deletePair(images.get(i));
        }
    }
}
