package com.ocean.segmentation;

import android.content.Context;
import android.graphics.Bitmap;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 辨識結果的儲存位置與設定（App 專屬外部資料夾，不會出現在系統相簿）。
 */
public class ResultStore {

    public static final String DIR_NAME = "seg_picture";
    private static final String PREFS = "ocean_seg_prefs";
    private static final String KEY_AUTO_SAVE = "auto_save";

    public static boolean isAutoSave(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_SAVE, false);
    }

    public static void setAutoSave(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTO_SAVE, enabled).apply();
    }

    public static File getDir(Context context) {
        File base = context.getExternalFilesDir(null);
        if (base == null) {
            base = context.getFilesDir();
        }
        File dir = new File(base, DIR_NAME);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    /** 只列出 .jpg 結果圖（JSON 不顯示），新的排前面。 */
    public static List<File> listImages(Context context) {
        File dir = getDir(context);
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
            @Override
            public int compare(File a, File b) {
                return b.getName().compareTo(a.getName());
            }
        });
        return result;
    }

    public static File jsonFor(File image) {
        String name = image.getName();
        int dot = name.lastIndexOf('.');
        String stem = dot >= 0 ? name.substring(0, dot) : name;
        return new File(image.getParentFile(), stem + ".json");
    }

    public static void deletePair(File image) {
        //noinspection ResultOfMethodCallIgnored
        image.delete();
        File json = jsonFor(image);
        if (json.exists()) {
            //noinspection ResultOfMethodCallIgnored
            json.delete();
        }
    }

    /** 儲存結果圖（JPEG）與同名的 JSON，回傳圖片檔。 */
    public static File saveResult(Context context, Bitmap overlay, String json) throws IOException {
        File dir = getDir(context);
        String time = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
        String stem = "seg_" + time;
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
}
