package com.ocean.segmentation;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

/**
 * 圖片解碼與 EXIF 工具：從 Uri 解析 APP1 EXIF/縮圖、套用 Orientation、
 * 以 inSampleSize 解碼指定長邊，以及由記憶體 JPEG 解碼。
 */
public final class ImageExifUtils {

    // EXIF 解析結果（方向、內嵌縮圖與耗時）。
    public static class ExifData {
        public int orientation = ExifInterface.ORIENTATION_NORMAL;
        public byte[] thumbnail;
        public long openMs = 0;
        public long readMs = 0;
    }

    // 工具類別建構子（禁止實例化）。
    private ImageExifUtils() {
    }

    // 從位元組陣列讀取 16 位元整數（可選大小端）。
    private static int readU16(byte[] b, int off, boolean little) {
        int b0 = b[off] & 0xFF;
        int b1 = b[off + 1] & 0xFF;
        return little ? (b0 | (b1 << 8)) : ((b0 << 8) | b1);
    }

    // 從位元組陣列讀取 32 位元整數（可選大小端）。
    private static int readU32(byte[] b, int off, boolean little) {
        long b0 = b[off] & 0xFFL;
        long b1 = b[off + 1] & 0xFFL;
        long b2 = b[off + 2] & 0xFFL;
        long b3 = b[off + 3] & 0xFFL;
        long v = little ? (b0 | (b1 << 8) | (b2 << 16) | (b3 << 24))
                : ((b0 << 24) | (b1 << 16) | (b2 << 8) | b3);
        return v > Integer.MAX_VALUE ? -1 : (int) v;
    }

    private static class ParsedIfd {
        int orientation = 1;
        int thumbRel = -1;
        int thumbLen = 0;
        int nextRel = 0;
    }

    // 從 TIFF 區段解析單一 IFD 的 tag（只需要 Orientation 與 IFD1 縮圖位置/長度）
    private static ParsedIfd parseIfd(byte[] buf, int tiffStart, int tiffEnd,
                                      int ifdAbs, boolean little) {
        ParsedIfd r = new ParsedIfd();
        if (ifdAbs < tiffStart || ifdAbs + 2 > tiffEnd) return r;
        int count = readU16(buf, ifdAbs, little);
        int pos = ifdAbs + 2;
        for (int k = 0; k < count; k++, pos += 12) {
            if (pos + 12 > tiffEnd) break;
            int tag = readU16(buf, pos, little);
            int type = readU16(buf, pos + 2, little);
            int valPos = pos + 8;
            if (tag == 0x0112 && type == 3) {
                r.orientation = readU16(buf, valPos, little);
            } else if (tag == 0x0201 && type == 4) {
                r.thumbRel = readU32(buf, valPos, little);
            } else if (tag == 0x0202 && type == 4) {
                r.thumbLen = readU32(buf, valPos, little);
            }
        }
        int nextPos = ifdAbs + 2 + count * 12;
        if (nextPos + 4 <= tiffEnd) {
            r.nextRel = readU32(buf, nextPos, little);
        }
        return r;
    }

    // 解析 APP1 Exif 裡面的 TIFF 結構：IFD0 取 Orientation，IFD1 取縮圖 bytes
    private static void parseExifTiff(byte[] buf, int tiffStart, int tiffEnd, ExifData data) {
        if (tiffStart + 8 > tiffEnd) return;
        boolean little;
        if (buf[tiffStart] == 'I' && buf[tiffStart + 1] == 'I') {
            little = true;
        } else if (buf[tiffStart] == 'M' && buf[tiffStart + 1] == 'M') {
            little = false;
        } else {
            return;
        }
        if (readU16(buf, tiffStart + 2, little) != 42) return;
        int rel0 = readU32(buf, tiffStart + 4, little);
        if (rel0 <= 0) return;

        ParsedIfd ifd0 = parseIfd(buf, tiffStart, tiffEnd, tiffStart + rel0, little);
        if (ifd0.orientation >= 1 && ifd0.orientation <= 8) {
            data.orientation = ifd0.orientation;
        }
        if (ifd0.nextRel > 0) {
            ParsedIfd ifd1 = parseIfd(buf, tiffStart, tiffEnd, tiffStart + ifd0.nextRel, little);
            if (ifd1.thumbRel >= 0 && ifd1.thumbLen > 4) {
                long ts = (long) tiffStart + ifd1.thumbRel;
                long te = ts + ifd1.thumbLen;
                if (ts >= tiffStart && te <= tiffEnd
                        && (buf[(int) ts] & 0xFF) == 0xFF
                        && (buf[(int) ts + 1] & 0xFF) == 0xD8) {
                    data.thumbnail = Arrays.copyOfRange(buf, (int) ts, (int) te);
                }
            }
        }
    }

    // 解內嵌縮圖：先讀尺寸，用 inSampleSize 直接把 512px 縮圖解成約 256px，
    // 後續由 JNI 縮到 224 的成本會小很多（不需要在 Java 再做一次 createScaledBitmap）
    public static Bitmap decodeThumbnail(byte[] thumbBytes) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(thumbBytes, 0, thumbBytes.length, bounds);
        int longSide = Math.max(bounds.outWidth, bounds.outHeight);
        int sample = 1;
        if (longSide > 0) {
            sample = Math.max(1, longSide / 256);
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap bmp = BitmapFactory.decodeByteArray(thumbBytes, 0, thumbBytes.length, opts);
        if (bmp == null) return null;
        // 直接縮成約 224 長邊，讓 JNI preprocess 幾乎不用再 resize
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int longNow = Math.max(w, h);
        if (longNow > 232) {
            float scale = 224f / longNow;
            int tw = Math.max(1, Math.round(w * scale));
            int th = Math.max(1, Math.round(h * scale));
            try {
                Bitmap scaled = Bitmap.createScaledBitmap(bmp, tw, th, true);
                if (scaled != bmp) {
                    bmp.recycle();
                    bmp = scaled;
                }
            } catch (Exception ignored) {
            }
        }
        return bmp;
    }

    // 從輸入串流完整讀取指定長度的位元組。
    private static boolean readFully(InputStream in, byte[] buf, int len) throws IOException {
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) return false;
            off += n;
        }
        return true;
    }

    // 從輸入串流跳過指定長度的位元組。
    private static boolean skipFully(InputStream in, int len, byte[] tmp) throws IOException {
        while (len > 0) {
            int want = Math.min(len, tmp.length);
            int n = in.read(tmp, 0, want);
            if (n < 0) return false;
            len -= n;
        }
        return true;
    }

    // 手動串流解析 JPEG 檔頭：只讀到 APP1 Exif 或 SOS，不讀整張圖
    public static ExifData readExifData(Context context, Uri uri) {
        ExifData data = new ExifData();
        long tStart = SystemClock.elapsedRealtime();
        InputStream rawIn = null;
        try {
            ParcelFileDescriptor pfd = context.getContentResolver()
                    .openFileDescriptor(uri, "r");
            if (pfd == null) {
                data.openMs = SystemClock.elapsedRealtime() - tStart;
                return data;
            }
            rawIn = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
            data.openMs = SystemClock.elapsedRealtime() - tStart;
            long tRead = SystemClock.elapsedRealtime();
            try (InputStream in = new BufferedInputStream(rawIn, 16 * 1024)) {
                int b0 = in.read();
                int b1 = in.read();
                if (b0 != 0xFF || b1 != 0xD8) return data;
                byte[] lenBuf = new byte[2];
                byte[] skipBuf = new byte[4096];
                while (true) {
                    int c = in.read();
                    if (c < 0) break;
                    if (c != 0xFF) continue;
                    int marker;
                    do {
                        marker = in.read();
                    } while (marker == 0xFF);
                    if (marker < 0) break;
                    if (marker == 0xD9 || marker == 0xDA) break;  // EOI / SOS
                    if (marker == 0xD8 || marker == 0x01
                            || (marker >= 0xD0 && marker <= 0xD7)) {
                        continue;
                    }
                    if (!readFully(in, lenBuf, 2)) break;
                    int len = ((lenBuf[0] & 0xFF) << 8) | (lenBuf[1] & 0xFF);
                    if (len < 2) break;
                    int payloadLen = len - 2;
                    if (marker == 0xE1 && payloadLen >= 6) {
                        byte[] payload = new byte[payloadLen];
                        if (!readFully(in, payload, payloadLen)) break;
                        if (payload[0] == 'E' && payload[1] == 'x'
                                && payload[2] == 'i' && payload[3] == 'f'
                                && payload[4] == 0 && payload[5] == 0) {
                            parseExifTiff(payload, 6, payloadLen, data);
                            break;
                        }
                    } else if (!skipFully(in, payloadLen, skipBuf)) {
                        break;
                    }
                }
            }
            data.readMs = SystemClock.elapsedRealtime() - tRead;
        } catch (Exception ignored) {
            // 非 JPEG 或解析失敗：維持預設 orientation、thumbnail = null
            if (rawIn != null) {
                try {
                    rawIn.close();
                } catch (IOException ignoredClose) {
                }
            }
        }
        return data;
    }

    // 依 EXIF Orientation 旋轉/翻轉 bitmap，讓後續分類、畫框與顯示方向正確
    public static Bitmap applyOrientation(Bitmap src, int orientation) {
        if (src == null || orientation == ExifInterface.ORIENTATION_NORMAL
                || orientation == ExifInterface.ORIENTATION_UNDEFINED) {
            return src;
        }
        Matrix m = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                m.setScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_ROTATE_180:
                m.setRotate(180);
                break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                m.setRotate(180);
                m.postScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_TRANSPOSE:
                m.setRotate(90);
                m.postScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_ROTATE_90:
                m.setRotate(90);
                break;
            case ExifInterface.ORIENTATION_TRANSVERSE:
                m.setRotate(-90);
                m.postScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_ROTATE_270:
                m.setRotate(-90);
                break;
            default:
                return src;
        }
        try {
            Bitmap out = Bitmap.createBitmap(
                    src, 0, 0, src.getWidth(), src.getHeight(), m, true);
            if (out != src) {
                src.recycle();
            }
            return out;
        } catch (Exception e) {
            return src;
        }
    }

    // 一次把圖片檔案讀進記憶體，後續讀尺寸與解碼都直接用同一份 bytes
    private static byte[] readImageBytes(Context context, Uri uri) throws IOException {
        // 優先直接用檔案描述符讀取（通常比 ContentResolver 串流包裝快）
        ParcelFileDescriptor pfd = null;
        try {
            pfd = context.getContentResolver().openFileDescriptor(uri, "r");
            if (pfd != null) {
                long statSize = pfd.getStatSize();
                try (FileInputStream in = new FileInputStream(pfd.getFileDescriptor())) {
                    if (statSize > 0 && statSize <= 64L * 1024 * 1024) {
                        byte[] data = new byte[(int) statSize];
                        int off = 0;
                        while (off < data.length) {
                            int n = in.read(data, off, data.length - off);
                            if (n < 0) break;
                            off += n;
                        }
                        if (off == data.length) {
                            return data;
                        }
                        // 實際長度與 statSize 不同：把剩下的讀完
                        ByteArrayOutputStream out = new ByteArrayOutputStream(
                                Math.max(4096, off + 64 * 1024));
                        out.write(data, 0, off);
                        byte[] buf = new byte[64 * 1024];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            out.write(buf, 0, n);
                        }
                        return out.toByteArray();
                    }
                    // 不知道檔案大小：預留常見 JPEG 大小，減少擴容複製
                    ByteArrayOutputStream out = new ByteArrayOutputStream(4 * 1024 * 1024);
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        out.write(buf, 0, n);
                    }
                    return out.toByteArray();
                }
            }
        } catch (Exception ignored) {
            // 某些 DocumentProvider 不支援 openFileDescriptor，改用下面串流方式
        } finally {
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (IOException ignored) {
                }
            }
        }

        // 備援：一般 ContentResolver 串流讀取
        try (InputStream in = context.getContentResolver().openInputStream(uri);
             ByteArrayOutputStream out = new ByteArrayOutputStream(4 * 1024 * 1024)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    // 解碼並直接縮到長邊接近 targetLongSide（用整數 inSampleSize 減少解碼像素）
    public static Bitmap decodeSampled(Context context, Uri uri, int targetLongSide)
            throws IOException {
        // 只開一次 PFD：讀完尺寸後 lseek 回開頭再解圖（省掉第二次 provider 開檔）
        try (ParcelFileDescriptor pfd = context.getContentResolver()
                .openFileDescriptor(uri, "r")) {
            if (pfd != null) {
                FileDescriptor fd = pfd.getFileDescriptor();
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeFileDescriptor(fd, null, bounds);
                int longSide = Math.max(bounds.outWidth, bounds.outHeight);
                if (longSide > 0) {
                    int sample = Math.max(1, longSide / targetLongSide);
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = sample;
                    opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                    Os.lseek(fd, 0, OsConstants.SEEK_SET);
                    Bitmap bitmap = BitmapFactory.decodeFileDescriptor(fd, null, opts);
                    if (bitmap != null) return bitmap;
                }
            }
        } catch (Exception ignored) {
            // 某些 provider 的 fd 不支援重複讀取，退回下面重新開 fd 的流程
        }

        // 優先直接用檔案描述符讓 BitmapFactory 讀取（省掉把 3MB JPEG 複製進 Java byte[]）
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (ParcelFileDescriptor pfd = context.getContentResolver()
                    .openFileDescriptor(uri, "r")) {
                if (pfd != null) {
                    BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(), null, bounds);
                }
            }
            int longSide = Math.max(bounds.outWidth, bounds.outHeight);
            if (longSide > 0) {
                int sample = Math.max(1, longSide / targetLongSide);
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = sample;
                opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                try (ParcelFileDescriptor pfd = context.getContentResolver()
                        .openFileDescriptor(uri, "r")) {
                    if (pfd != null) {
                        Bitmap bitmap = BitmapFactory.decodeFileDescriptor(
                                pfd.getFileDescriptor(), null, opts);
                        if (bitmap != null) {
                            return bitmap;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // 某些 DocumentProvider 的 fd 不支援直接解碼，改用記憶體 bytes
        }

        // 備援：讀入記憶體 bytes 後再解碼
        byte[] data = readImageBytes(context, uri);
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        int longSide = Math.max(bounds.outWidth, bounds.outHeight);
        int sample = Math.max(1, longSide / targetLongSide);

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
    }

    // 由記憶體 JPEG bytes 解出指定長邊大小的 Bitmap
    public static Bitmap decodeJpegBytes(byte[] data, int targetLongSide) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        int longSide = Math.max(bounds.outWidth, bounds.outHeight);
        int sample = Math.max(1, longSide / targetLongSide);
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
    }

    // 由檔案路徑解出指定長邊大小的 Bitmap（原廠相機 JPEG 等可直接解碼格式使用）
    // 邏輯與 decodeJpegBytes 相同：先讀 bounds 再用整數 inSampleSize 解碼，
    // 50MP(8160×6120) 指定長邊 1920 時 inSampleSize=4，得到 2040×1530。
    public static Bitmap decodeSampledFile(File file, int targetLongSide) {
        if (file == null || !file.isFile()) return null;
        String path = file.getAbsolutePath();
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, bounds);
        int longSide = Math.max(bounds.outWidth, bounds.outHeight);
        if (longSide <= 0) return null;
        int sample = Math.max(1, longSide / targetLongSide);
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeFile(path, opts);
    }
}
