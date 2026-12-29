package com.ocean.segmentation;

import android.content.Context;
import android.location.Location;
import android.media.ExifInterface;
import android.net.Uri;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 照片拍攝時間與經緯度 metadata：優先讀 EXIF（DateTimeOriginal 與 GPS tags），
 * 沒有 EXIF GPS 時退回手機最近一次定位（LocationHelper）；皆無則經緯度留空。
 * 上傳時由 Python ocean_app.upload 放在 HTTP headers（X-Photo-*）。
 */
public final class PhotoMetadata {

    public long captureTimeMs;
    public double latitude = Double.NaN;
    public double longitude = Double.NaN;

    // 建立照片 metadata 物件。
    private PhotoMetadata(long captureTimeMs) {
        this.captureTimeMs = captureTimeMs;
    }

    // 是否有有效經緯度。
    public boolean hasLocation() {
        return !Double.isNaN(latitude) && !Double.isNaN(longitude);
    }

    // 經緯度字串（6 位小數，避免科學記號；無定位回傳空字串）。
    public String latitudeText() {
        return hasLocation() ? String.format(Locale.US, "%.6f", latitude) : "";
    }

    // 經度字串（6 位小數）。
    public String longitudeText() {
        return hasLocation() ? String.format(Locale.US, "%.6f", longitude) : "";
    }

    // 從磁碟照片檔取得 metadata；DNG 可傳入已擷取的 JPEG 預覽 bytes 讀 EXIF。
    public static PhotoMetadata fromFile(Context context, File file,
                                         byte[] embeddedPreviewJpeg) {
        long fallback = System.currentTimeMillis();
        if (file != null && file.exists() && file.lastModified() > 0) {
            fallback = file.lastModified();
        }
        PhotoMetadata meta = new PhotoMetadata(fallback);
        try {
            ExifInterface exif;
            if (embeddedPreviewJpeg != null && embeddedPreviewJpeg.length > 0) {
                exif = new ExifInterface(new ByteArrayInputStream(embeddedPreviewJpeg));
            } else if (file != null && file.isFile()) {
                exif = new ExifInterface(file.getAbsolutePath());
            } else {
                exif = null;
            }
            applyExif(exif, meta);
        } catch (Exception ignored) {
        }
        fillLocationFallback(context, meta);
        return meta;
    }

    // 從 Camera2 拍到的 JPEG bytes 取得 metadata（拍攝時間以 EXIF，否則目前時間）。
    public static PhotoMetadata fromJpegBytes(Context context, byte[] jpeg) {
        PhotoMetadata meta = new PhotoMetadata(System.currentTimeMillis());
        try {
            if (jpeg != null && jpeg.length > 0) {
                applyExif(new ExifInterface(new ByteArrayInputStream(jpeg)), meta);
            }
        } catch (Exception ignored) {
        }
        fillLocationFallback(context, meta);
        return meta;
    }

    // 從選圖 Uri 取得 metadata。
    public static PhotoMetadata fromUri(Context context, Uri uri) {
        PhotoMetadata meta = new PhotoMetadata(System.currentTimeMillis());
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in != null) {
                applyExif(new ExifInterface(in), meta);
            }
        } catch (Exception ignored) {
        }
        fillLocationFallback(context, meta);
        return meta;
    }

    // 解析 EXIF 拍攝時間與 GPS 經緯度。
    private static void applyExif(ExifInterface exif, PhotoMetadata meta) {
        if (exif == null) return;
        try {
            String dt = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
            if (dt == null || dt.trim().isEmpty()) {
                dt = exif.getAttribute(ExifInterface.TAG_DATETIME);
            }
            long parsed = parseExifTime(dt);
            if (parsed > 0) {
                meta.captureTimeMs = parsed;
            }
        } catch (Exception ignored) {
        }
        try {
            float[] latlon = new float[2];
            if (exif.getLatLong(latlon)) {
                meta.latitude = latlon[0];
                meta.longitude = latlon[1];
            }
        } catch (Exception ignored) {
        }
    }

    // 解析 EXIF yyyy:MM:dd HH:mm:ss 時間文字（本地時區），失敗回傳 0。
    private static long parseExifTime(String text) {
        if (text == null) return 0;
        String value = text.trim();
        if (value.length() < 19) return 0;
        value = value.substring(0, 19);
        try {
            SimpleDateFormat fmt = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US);
            fmt.setLenient(false);
            fmt.setTimeZone(TimeZone.getDefault());
            Date date = fmt.parse(value);
            return date != null ? date.getTime() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    // 當 EXIF 沒有 GPS 時，嘗試使用手機最近一次定位。
    private static void fillLocationFallback(Context context, PhotoMetadata meta) {
        if (meta.hasLocation()) return;
        try {
            Location location = LocationHelper.getBestLocation(context);
            if (location != null) {
                meta.latitude = location.getLatitude();
                meta.longitude = location.getLongitude();
            }
        } catch (Exception ignored) {
        }
    }
}
