package com.ocean.segmentation;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * DNG/TIFF 預覽圖擷取（Java 薄外殼）。
 *
 * TIFF IFD/SubIFD 解析與預覽位置驗證已移到 Python `ocean_app/dng_preview.py`；
 * 本類別只依 Python 回傳的 offset/length 讀出 JPEG bytes，供 BitmapFactory 解碼。
 * 找不到可用 JPEG 預覽時回傳 null，由呼叫端安全跳過。
 */
public final class DngPreviewExtractor {

    private static final long MAX_PREVIEW_BYTES = 64L * 1024 * 1024;

    // 擷取結果：JPEG 位元組、方向與預覽尺寸
    public static final class Preview {
        public final byte[] jpeg;
        public final int orientation;
        public final int width;
        public final int height;

        // 建立預覽結果物件。
        Preview(byte[] jpeg, int orientation, int width, int height) {
            this.jpeg = jpeg;
            this.orientation = orientation;
            this.width = width;
            this.height = height;
        }
    }

    // 工具類別建構子（禁止實例化）。
    private DngPreviewExtractor() {
    }

    // 呼叫 Python 定位預覽 segments，再由 Java 讀出完整 JPEG bytes。
    public static Preview extract(File file) {
        if (file == null || !file.isFile()) return null;
        int[] info = PyBridge.dngPreviewInfo(file.getAbsolutePath());
        if (info == null || info.length < 4) return null;
        int orientation = info[0];
        int width = info[1];
        int height = info[2];
        int segCount = info[3];
        if (segCount <= 0 || info.length < 4 + segCount * 2) return null;
        long total = 0;
        for (int i = 0; i < segCount; i++) {
            long len = info[4 + i * 2 + 1];
            if (len <= 0 || len > MAX_PREVIEW_BYTES) return null;
            total += len;
            if (total > MAX_PREVIEW_BYTES) return null;
        }
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            if (total > file.length()) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) total);
            byte[] buf = new byte[64 * 1024];
            for (int i = 0; i < segCount; i++) {
                long offset = info[4 + i * 2];
                long remain = info[4 + i * 2 + 1];
                if (offset < 0 || offset + remain > file.length()) return null;
                raf.seek(offset);
                while (remain > 0) {
                    int want = (int) Math.min(buf.length, remain);
                    int n = raf.read(buf, 0, want);
                    if (n <= 0) return null;
                    out.write(buf, 0, n);
                    remain -= n;
                }
            }
            byte[] jpeg = out.toByteArray();
            if (jpeg.length < 2 || (jpeg[0] & 0xFF) != 0xFF || (jpeg[1] & 0xFF) != 0xD8) {
                return null;
            }
            return new Preview(jpeg, orientation, width, height);
        } catch (IOException e) {
            return null;
        }
    }
}
