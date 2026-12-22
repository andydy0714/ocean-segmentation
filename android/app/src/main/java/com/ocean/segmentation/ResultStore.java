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
 * 辨識結果儲存位置與 App 設定（App 專屬外部資料夾，不會出現在系統相簿）。
 * - seg_image：自動儲存開關開啟時保存的結果
 * - prev_image：主頁面左右滑動查看的歷史結果（最多 50 張）
 */
public class ResultStore {

    public static final String DIR_NAME = "seg_image";
    public static final String PREV_DIR_NAME = "prev_image";
    public static final String AUTO_CAPTURE_DIR_NAME = "auto_capture_image";
    private static final String OLD_DIR_NAME = "seg_picture";
    private static final int MAX_PREV_IMAGES = 50;
    // seg_image 總容量上限：超過 50GB 就從最舊的開始刪（圖片與 JSON 一起刪）
    private static final long MAX_SEG_BYTES = 50L * 1024 * 1024 * 1024;
    // auto_capture_image 總容量上限：超過 150GB 就從最舊的原圖開始刪
    private static final long MAX_AUTO_CAPTURE_BYTES = 150L * 1024 * 1024 * 1024;

    private static final String PREFS = "ocean_seg_prefs";
    private static final String KEY_AUTO_RECOGNIZE = "auto_recognize";
    private static final String KEY_AUTO_SAVE = "auto_save";
    private static final String KEY_AUTO_CAPTURE_SAVE = "auto_capture_save";
    public static final String KEY_CAPTURE_INTERVAL = "capture_interval_sec";
    public static final String KEY_CAPTURE_WIDTH = "capture_width";
    public static final String KEY_CAPTURE_HEIGHT = "capture_height";
    public static final String KEY_CAPTURE_SHUTTER_NS = "capture_shutter_ns";
    public static final int DEFAULT_CAPTURE_INTERVAL = 5;
    // 預設快門 1/2000 秒（500000 ns），適合無人機高速移動拍照
    public static final long DEFAULT_CAPTURE_SHUTTER_NS = 500000L;

    // 自動辨識開關（預設開啟）：關閉時不跑模型，只在預覽區顯示原圖
    public static boolean isAutoRecognize(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_RECOGNIZE, true);
    }

    // 儲存是否啟用自動辨識。
    public static void setAutoRecognize(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTO_RECOGNIZE, enabled).apply();
    }

    // 自動儲存開關（預設開啟）
    public static boolean isAutoSave(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_SAVE, true);
    }

    // 儲存辨識結果是否自動儲存。
    public static void setAutoSave(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTO_SAVE, enabled).apply();
    }

    // 自動拍照原圖儲存開關（預設開啟）
    public static boolean isAutoCaptureSave(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_CAPTURE_SAVE, true);
    }

    // 儲存自動拍照照片是否自動儲存。
    public static void setAutoCaptureSave(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTO_CAPTURE_SAVE, enabled).apply();
    }

    // 自動拍照間隔（秒）
    public static int getCaptureInterval(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_CAPTURE_INTERVAL, DEFAULT_CAPTURE_INTERVAL);
    }

    // 儲存 Camera2 自動拍照間隔（秒）。
    public static void setCaptureInterval(Context context, int seconds) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(KEY_CAPTURE_INTERVAL, seconds).apply();
    }

    // 自動拍照解析度（0 表示尚未指定，使用相機預設）
    public static int getCaptureWidth(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_CAPTURE_WIDTH, 0);
    }

    // 讀取目前設定的自動拍照高度。
    public static int getCaptureHeight(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_CAPTURE_HEIGHT, 0);
    }

    // 儲存自動拍照的目標寬高尺寸。
    public static void setCaptureSize(Context context, int width, int height) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(KEY_CAPTURE_WIDTH, width)
                .putInt(KEY_CAPTURE_HEIGHT, height).apply();
    }

    // 自動拍照快門時間（ns；0 表示自動快門）
    public static long getCaptureShutterNs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_CAPTURE_SHUTTER_NS, DEFAULT_CAPTURE_SHUTTER_NS);
    }

    // 儲存自動拍照快門速度（奈秒）。
    public static void setCaptureShutterNs(Context context, long ns) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_CAPTURE_SHUTTER_NS, ns).apply();
    }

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

    // 同名 JSON 的路徑
    public static File jsonFor(File image) {
        String name = image.getName();
        int dot = name.lastIndexOf('.');
        String stem = dot >= 0 ? name.substring(0, dot) : name;
        return new File(image.getParentFile(), stem + ".json");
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

    // 同時刪除圖片、同名 JSON 與耗時訊息檔
    public static void deletePair(File image) {
        //noinspection ResultOfMethodCallIgnored
        image.delete();
        File json = jsonFor(image);
        if (json.exists()) {
            //noinspection ResultOfMethodCallIgnored
            json.delete();
        }
        File timing = timingFor(image);
        if (timing.exists()) {
            //noinspection ResultOfMethodCallIgnored
            timing.delete();
        }
    }

    // 儲存一組結果圖（JPEG）與同名 JSON
    private static File saveToDir(File dir, String prefix, Bitmap overlay, String json)
            throws IOException {
        String time = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
        String stem = prefix + "_" + time;
        File image = new File(dir, stem + ".jpg");
        int n = 1;
        while (image.exists()) {
            image = new File(dir, stem + "_" + n + ".jpg");
            n++;
        }
        String finalName = image.getName();
        String finalStem = finalName.substring(0, finalName.length() - 4);
        try (FileOutputStream out = new FileOutputStream(image)) {
            overlay.compress(Bitmap.CompressFormat.JPEG, 95, out);
        }
        File jsonFile = new File(dir, finalStem + ".json");
        try (FileOutputStream jo = new FileOutputStream(jsonFile)) {
            jo.write(json.getBytes(StandardCharsets.UTF_8));
        }
        return image;
    }

    // 儲存到 seg_image（自動儲存），並檢查資料夾容量是否超過 50GB
    public static File saveResult(Context context, Bitmap overlay, String json) throws IOException {
        File dir = getDir(context);
        File saved = saveToDir(dir, "seg", overlay, json);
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

    // 儲存到 prev_image（主頁歷史），超過 50 張就刪掉最舊的圖片與 JSON
    public static File savePrevResult(Context context, Bitmap overlay, String json)
            throws IOException {
        File dir = getPrevDir(context);
        File saved = saveToDir(dir, "prev", overlay, json);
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
