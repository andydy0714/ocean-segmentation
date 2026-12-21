package com.ocean.segmentation;

import android.content.Context;
import android.graphics.BitmapFactory;
import android.media.ExifInterface;
import android.media.MediaScannerConnection;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.view.Surface;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/** 原廠相機照片資料夾監控、50MP 尺寸驗證，以及 180GB／剩餘 5GB 的隨機刪除策略。 */
public class StorageManager {

    public static class PhotoInfo {
        public final String path;
        public final long lastModified;
        public final long size;

        public PhotoInfo(String path, long lastModified, long size) {
            this.path = path;
            this.lastModified = lastModified;
            this.size = size;
        }
    }

    public static class PrepResult {
        public final boolean ok;
        public final String message;

        private PrepResult(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }

        static PrepResult success() {
            return new PrepResult(true, "");
        }

        static PrepResult fail(String message) {
            return new PrepResult(false, message);
        }
    }

    private final Context context;
    private final Random random = new Random();
    private long cachedManagedBytes = -1L;
    private long lastFullRecalcAt = 0L;

    public StorageManager(Context context) {
        this.context = context.getApplicationContext();
    }

    public static boolean hasAllFilesPermission(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return true;
    }

    public File getCameraDir() {
        File dcim = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM);
        return new File(dcim, "Camera");
    }

    public long getFreeBytes() {
        try {
            File root = Environment.getExternalStorageDirectory();
            StatFs statFs = new StatFs(root.getAbsolutePath());
            return statFs.getAvailableBytes();
        } catch (Exception e) {
            return 0L;
        }
    }

    // 找相機資料夾內最新的 JPEG（依修改時間），用於判斷是否拍出新照片
    public PhotoInfo findNewestPhoto() {
        File dir = getCameraDir();
        File[] files = dir.listFiles();
        if (files == null) return null;
        PhotoInfo newest = null;
        for (File f : files) {
            if (!f.isFile()) continue;
            String name = f.getName().toLowerCase(Locale.US);
            if (!name.endsWith(".jpg") && !name.endsWith(".jpeg")) continue;
            if (newest == null || f.lastModified() > newest.lastModified
                    || (f.lastModified() == newest.lastModified
                    && f.getName().compareTo(new File(newest.path).getName()) > 0)) {
                newest = new PhotoInfo(f.getAbsolutePath(), f.lastModified(), f.length());
            }
        }
        return newest;
    }

    // 讀 JPEG 標頭取得寬高（不整張解碼），驗證是否為真正 50MP
    public String readDimensions(String path) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, opts);
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;
            return opts.outWidth + "x" + opts.outHeight;
        } catch (Exception e) {
            return null;
        }
    }

    public boolean is50MpDimensions(int width, int height) {
        long pixels = (long) width * (long) height;
        return pixels >= CaptureConfig.MIN_50MP_PIXELS
                && pixels <= CaptureConfig.MAX_50MP_PIXELS;
    }

    public int[] readSize(String path) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, opts);
            return new int[]{opts.outWidth, opts.outHeight};
        } catch (Exception e) {
            return new int[]{0, 0};
        }
    }

    private synchronized long getManagedTotalBytes() {
        long now = System.currentTimeMillis();
        if (cachedManagedBytes < 0 || now - lastFullRecalcAt > 60000L) {
            long total = 0;
            Set<String> set = CaptureConfig.getCapturedFiles(context);
            List<String> invalid = new ArrayList<>();
            for (String path : set) {
                File f = new File(path);
                if (f.isFile()) {
                    total += f.length();
                } else {
                    invalid.add(path);
                }
            }
            if (!invalid.isEmpty()) {
                set.removeAll(invalid);
                CaptureConfig.setCapturedFiles(context, set);
            }
            cachedManagedBytes = total;
            lastFullRecalcAt = now;
        }
        return cachedManagedBytes;
    }

    // 統一照片為橫向顯示：Samsung 原廠相機即使系統鎖橫屏仍可能在 EXIF 寫入直向 Orientation，
    // 這裡依實際像素尺寸把 EXIF Orientation 改成對應的橫向角度（不重新壓縮 JPEG）
    public synchronized void normalizeLandscapeExif(String path, int targetRotation) {
        try {
            int[] wh = readSize(path);
            if (wh[0] <= 0 || wh[1] <= 0) return;
            ExifInterface exif = new ExifInterface(path);
            int oldOrientation = exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            int desired;
            if (wh[0] > wh[1]) {
                // 像素本身已是橫向（例如 8160x6120），只需把 EXIF 改成正常或旋轉 180°
                desired = targetRotation == Surface.ROTATION_270
                        ? ExifInterface.ORIENTATION_ROTATE_180
                        : ExifInterface.ORIENTATION_NORMAL;
            } else {
                // 像素是直向，靠 EXIF 轉 90/270 讓顯示變成橫向
                desired = targetRotation == Surface.ROTATION_270
                        ? ExifInterface.ORIENTATION_ROTATE_270
                        : ExifInterface.ORIENTATION_ROTATE_90;
            }
            if (oldOrientation != desired) {
                exif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(desired));
                exif.saveAttributes();
                MediaScannerConnection.scanFile(context, new String[]{path},
                        new String[]{"image/jpeg"}, null);
                SessionLog.log(context, "normalize EXIF orientation " + oldOrientation
                        + " -> " + desired + " dims=" + wh[0] + "x" + wh[1] + " path=" + path);
            }
        } catch (Exception e) {
            SessionLog.log(context, "normalizeLandscapeExif failed: " + e);
        }
    }

    // 把剛拍好的照片加入可管理清單（之後容量不足時才可能被刪）
    public synchronized void registerCaptured(String path) {
        File f = new File(path);
        if (!f.isFile()) return;
        Set<String> set = CaptureConfig.getCapturedFiles(context);
        if (set.add(path)) {
            CaptureConfig.setCapturedFiles(context, set);
            if (cachedManagedBytes >= 0) {
                cachedManagedBytes += f.length();
            }
        }
    }

    private synchronized void unregisterCaptured(String path, long length) {
        Set<String> set = CaptureConfig.getCapturedFiles(context);
        if (set.remove(path)) {
            CaptureConfig.setCapturedFiles(context, set);
        }
        if (cachedManagedBytes >= 0) {
            cachedManagedBytes = Math.max(0L, cachedManagedBytes - length);
        }
    }

    // 拍照前容量檢查：剩餘 < 5GB 或自家照片總量 > 180GB 時，隨機刪除一張舊照片直到安全
    public synchronized PrepResult prepareForCapture() {
        if (!hasAllFilesPermission(context)) {
            return PrepResult.fail("缺少「所有檔案存取權」權限");
        }
        for (int i = 0; i < CaptureConfig.MAX_DELETE_ATTEMPTS; i++) {
            long free = getFreeBytes();
            long total = getManagedTotalBytes();
            if (free >= CaptureConfig.MIN_FREE_BYTES
                    && total <= CaptureConfig.MAX_MEDIA_BYTES) {
                return PrepResult.success();
            }
            File victim = chooseRandomVictim();
            if (victim == null) {
                return PrepResult.fail("儲存空間不足且沒有可刪除的舊照片"
                        + "（free=" + (free / 1024 / 1024) + "MB, managed="
                        + (total / 1024 / 1024) + "MB）");
            }
            long len = victim.length();
            String path = victim.getAbsolutePath();
            boolean deleted = victim.delete();
            SessionLog.log(context, "storage delete " + (deleted ? "OK " : "FAIL ")
                    + path + " size=" + len);
            if (deleted) {
                unregisterCaptured(path, len);
            }
        }
        return PrepResult.fail("容量不足，嘗試刪除舊照片後仍無法釋放足夠空間");
    }

    // 從自家拍攝清單挑一張隨機舊照片；排除最新 3 張與最近 30 秒內修改的檔案
    private File chooseRandomVictim() {
        Set<String> set = CaptureConfig.getCapturedFiles(context);
        if (set.isEmpty()) return null;
        List<File> candidates = new ArrayList<>();
        for (String path : set) {
            File f = new File(path);
            if (f.isFile()) candidates.add(f);
        }
        if (candidates.size() <= 3) return null;
        Collections.sort(candidates, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        long now = System.currentTimeMillis();
        List<File> eligible = new ArrayList<>();
        for (int i = 3; i < candidates.size(); i++) {
            File f = candidates.get(i);
            if (now - f.lastModified() < 30000L) continue;
            eligible.add(f);
        }
        if (eligible.isEmpty()) return null;
        return eligible.get(random.nextInt(eligible.size()));
    }
}
