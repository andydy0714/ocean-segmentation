package com.ocean.segmentation;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 從 DNG/TIFF 檔案中擷取內嵌的 JPEG 預覽圖。
 *
 * Android BitmapFactory 無法直接解碼 50MP RAW(DNG)，但 Samsung 專業模式等相機
 * 通常在 IFD0 或 SubIFD 內嵌 8-bit RGB/YCbCr JPEG 預覽圖。此類別只讀 TIFF 標頭與
 * 預覽區段，不解析 RAW CFA 資料；找不到可用 JPEG 預覽時回傳 null，由呼叫端安全跳過。
 */
public final class DngPreviewExtractor {

    private static final long MAX_PREVIEW_BYTES = 64L * 1024 * 1024;
    private static final int MAX_IFDS = 64;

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

    // 單一 IFD 內會用到的數值標籤（數值陣列以 long 儲存）
    private static final class IfdInfo {
        final Map<Integer, long[]> tags = new HashMap<>();
        long nextOffset;

        // 取得標籤第一個值，沒有標籤時回傳 def。
        long first(int tag, long def) {
            long[] v = tags.get(tag);
            return (v != null && v.length > 0) ? v[0] : def;
        }

        // 判斷是否含指定標籤。
        boolean has(int tag) {
            return tags.containsKey(tag);
        }
    }

    // 候選預覽圖資訊
    private static final class Candidate {
        final byte[] jpeg;
        final int width;
        final int height;

        // 建立候選預覽圖。
        Candidate(byte[] jpeg, int width, int height) {
            this.jpeg = jpeg;
            this.width = width;
            this.height = height;
        }
    }

    // TIFF 隨機讀取工具（支援 II/MM 大小端）
    private static final class TiffReader {
        final RandomAccessFile raf;
        final long length;
        final boolean little;

        // 開啟檔案並記錄位元組順序。
        TiffReader(RandomAccessFile raf, boolean little) throws IOException {
            this.raf = raf;
            this.length = raf.length();
            this.little = little;
        }

        // 檢查位置與長度是否在檔案範圍內。
        boolean inRange(long off, long size) {
            return off >= 0 && size >= 0 && off <= length && size <= length - off;
        }

        // 讀取 1 位元組無號整數。
        int u8(long off) throws IOException {
            raf.seek(off);
            return raf.read();
        }

        // 讀取 2 位元組無號整數。
        int u16(long off) throws IOException {
            raf.seek(off);
            int b0 = raf.read();
            int b1 = raf.read();
            if (b0 < 0 || b1 < 0) throw new IOException("EOF");
            return little ? (b0 | (b1 << 8)) : ((b0 << 8) | b1);
        }

        // 讀取 4 位元組無號整數（以 long 回傳避免符號溢位）。
        long u32(long off) throws IOException {
            raf.seek(off);
            long b0 = raf.read();
            long b1 = raf.read();
            long b2 = raf.read();
            long b3 = raf.read();
            if (b0 < 0 || b1 < 0 || b2 < 0 || b3 < 0) throw new IOException("EOF");
            if (little) {
                return b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
            }
            return (b0 << 24) | (b1 << 16) | (b2 << 8) | b3;
        }

        // 讀取 8 位元組整數（僅用於 LONG8 類型偏移）。
        long u64(long off) throws IOException {
            raf.seek(off);
            byte[] b = new byte[8];
            raf.readFully(b);
            long v = 0;
            if (little) {
                for (int i = 7; i >= 0; i--) {
                    v = (v << 8) | (b[i] & 0xFFL);
                }
            } else {
                for (int i = 0; i < 8; i++) {
                    v = (v << 8) | (b[i] & 0xFFL);
                }
            }
            return v;
        }

        // 從指定位置讀取指定長度位元組。
        byte[] readBytes(long off, long size) throws IOException {
            if (!inRange(off, size) || size <= 0 || size > MAX_PREVIEW_BYTES) {
                return null;
            }
            byte[] data = new byte[(int) size];
            raf.seek(off);
            raf.readFully(data);
            return data;
        }
    }

    // 工具類別建構子（禁止實例化）。
    private DngPreviewExtractor() {
    }

    // 依 TIFF 類型取得單一元素位元組數。
    private static int typeSize(int type) {
        switch (type) {
            case 1: case 2: case 6: case 7: return 1;   // BYTE/ASCII/SBYTE/UNDEFINED
            case 3: case 8: return 2;                  // SHORT/SSHORT
            case 4: case 9: case 11: case 13: return 4; // LONG/SLONG/FLOAT/IFD
            case 5: case 10: case 12: return 8;         // RATIONAL/SRATIONAL/DOUBLE
            case 16: case 17: case 18: return 8;        // LONG8/SLONG8/IFD8
            default: return 0;
        }
    }

    // 讀取單一整數值（只處理整數類型，RATIONAL/FLOAT 等回傳 0）。
    private static long readIntegral(TiffReader r, long pos, int type) throws IOException {
        switch (type) {
            case 1: case 6: case 7: return r.u8(pos) & 0xFFL;
            case 3: case 8: return r.u16(pos) & 0xFFFFL;
            case 4: case 9: case 13: return r.u32(pos);
            case 16: case 17: case 18: return r.u64(pos);
            default: return 0;
        }
    }

    // 解析單一 IFD 的所有整數標籤與下一個 IFD 偏移
    private static IfdInfo parseIfd(TiffReader r, long ifdOffset) throws IOException {
        if (!r.inRange(ifdOffset, 2)) return null;
        int count = r.u16(ifdOffset);
        if (count <= 0 || count > 4096) return null;
        long entriesStart = ifdOffset + 2;
        if (!r.inRange(entriesStart, (long) count * 12L)) return null;
        IfdInfo info = new IfdInfo();
        for (int i = 0; i < count; i++) {
            long pos = entriesStart + (long) i * 12L;
            int tag = r.u16(pos);
            int type = r.u16(pos + 2);
            long n = r.u32(pos + 4);
            int size = typeSize(type);
            if (size <= 0 || n <= 0 || n > 4096) continue;
            long total = (long) size * n;
            if (total <= 0 || total > 1024L * 1024L) continue;
            long valuePos = total <= 4 ? pos + 8 : r.u32(pos + 8);
            if (!r.inRange(valuePos, total)) continue;
            long[] values = new long[(int) n];
            for (int k = 0; k < n; k++) {
                values[k] = readIntegral(r, valuePos + (long) k * size, type);
            }
            info.tags.put(tag, values);
        }
        long nextPos = entriesStart + (long) count * 12L;
        if (r.inRange(nextPos, 4)) {
            info.nextOffset = r.u32(nextPos);
        }
        return info;
    }

    // 讀取 JPEGInterchangeFormat 指定區段，確認開頭為 JPEG SOI(FFD8)
    private static byte[] readJpegRange(TiffReader r, long offset, long length) throws IOException {
        if (offset <= 0 || length <= 4 || length > MAX_PREVIEW_BYTES) return null;
        byte[] data = r.readBytes(offset, length);
        if (data == null || data.length < 2) return null;
        if ((data[0] & 0xFF) != 0xFF || (data[1] & 0xFF) != 0xD8) return null;
        return data;
    }

    // 讀取 StripOffsets/StripByteCounts（或 TileOffsets/TileByteCounts）串接為 JPEG 位元組
    private static byte[] readJpegSegments(TiffReader r, IfdInfo info,
                                           int offsetsTag, int countsTag) throws IOException {
        long[] offsets = info.tags.get(offsetsTag);
        long[] counts = info.tags.get(countsTag);
        if (offsets == null || counts == null || offsets.length == 0
                || offsets.length != counts.length) {
            return null;
        }
        long total = 0;
        for (long c : counts) {
            if (c <= 0 || c > MAX_PREVIEW_BYTES) return null;
            total += c;
            if (total > MAX_PREVIEW_BYTES) return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) total);
        byte[] buf = new byte[32 * 1024];
        for (int i = 0; i < offsets.length; i++) {
            long off = offsets[i];
            long remain = counts[i];
            if (!r.inRange(off, remain)) return null;
            r.raf.seek(off);
            while (remain > 0) {
                int want = (int) Math.min(buf.length, remain);
                int n = r.raf.read(buf, 0, want);
                if (n <= 0) return null;
                out.write(buf, 0, n);
                remain -= n;
            }
        }
        byte[] data = out.toByteArray();
        if (data.length < 2) return null;
        if ((data[0] & 0xFF) != 0xFF || (data[1] & 0xFF) != 0xD8) return null;
        return data;
    }

    // 從單一 IFD 嘗試取得 JPEG 預覽候選；RAW CFA 與非 8-bit 資料會被排除
    private static Candidate candidateFromIfd(TiffReader r, IfdInfo info) throws IOException {
        int width = (int) info.first(0x0100, 0);       // ImageWidth
        int height = (int) info.first(0x0101, 0);      // ImageLength
        int bits = (int) info.first(0x0102, 0);        // BitsPerSample
        int compression = (int) info.first(0x0103, 0); // Compression
        int photometric = (int) info.first(0x0106, 0); // PhotometricInterpretation
        int samples = (int) info.first(0x0115, 0);     // SamplesPerPixel
        if (width <= 0 || height <= 0) return null;
        // 排除 RAW CFA(32803) 與 LinearRaw(34892)，以及 16-bit RAW
        if (photometric == 32803 || photometric == 34892) return null;
        if (bits > 8) return null;
        // 預覽應為彩色；若明確標示單通道就不選
        if (samples > 0 && samples < 3) return null;
        boolean hasJpegTag = info.has(0x0201) && info.has(0x0202);
        boolean jpegStrip = compression == 7;
        if (!hasJpegTag && !jpegStrip) return null;
        if (!hasJpegTag && samples == 0 && photometric != 2 && photometric != 6) {
            return null;
        }
        byte[] jpeg = null;
        if (hasJpegTag) {
            jpeg = readJpegRange(r, info.first(0x0201, 0), info.first(0x0202, 0));
        }
        if (jpeg == null && jpegStrip) {
            // JPEG 預覽可能以 strips 或 tiles 存放
            jpeg = readJpegSegments(r, info, 0x0111, 0x0117);
            if (jpeg == null) {
                jpeg = readJpegSegments(r, info, 0x0144, 0x0145);
            }
        }
        if (jpeg == null) return null;
        return new Candidate(jpeg, width, height);
    }

    // 掃描 DNG/TIFF 的 IFD0、SubIFD、Exif IFD 與後續 IFD，挑最大尺寸的 JPEG 預覽
    public static Preview extract(File file) {
        if (file == null || !file.isFile()) return null;
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            if (raf.length() < 16) return null;
            raf.seek(0);
            int b0 = raf.read();
            int b1 = raf.read();
            boolean little;
            if (b0 == 'I' && b1 == 'I') {
                little = true;
            } else if (b0 == 'M' && b1 == 'M') {
                little = false;
            } else {
                return null;
            }
            TiffReader r = new TiffReader(raf, little);
            if (r.u16(2) != 42) return null; // 只支援標準 TIFF（BigTIFF 少見於相機 DNG）
            long ifd0 = r.u32(4);
            if (ifd0 <= 0) return null;

            ArrayDeque<Long> queue = new ArrayDeque<>();
            Set<Long> seen = new HashSet<>();
            queue.add(ifd0);
            Candidate best = null;
            int orientation = 1;
            boolean ifd0Parsed = false;
            while (!queue.isEmpty() && seen.size() < MAX_IFDS) {
                long off = queue.poll();
                if (off <= 0 || !seen.add(off)) continue;
                IfdInfo info = parseIfd(r, off);
                if (info == null) continue;
                if (!ifd0Parsed) {
                    int o = (int) info.first(0x0112, 1); // Orientation
                    if (o >= 1 && o <= 8) orientation = o;
                    ifd0Parsed = true;
                }
                // SubIFDs(0x014A) 與 Exif IFD(0x8769) 都可能含預覽圖
                addIfdOffsets(queue, info, 0x014A);
                addIfdOffsets(queue, info, 0x8769);
                if (info.nextOffset > 0) queue.add(info.nextOffset);
                Candidate c = candidateFromIfd(r, info);
                if (c != null && (best == null
                        || (long) c.width * c.height > (long) best.width * best.height)) {
                    best = c;
                }
            }
            if (best == null) return null;
            return new Preview(best.jpeg, orientation, best.width, best.height);
        } catch (Exception e) {
            return null;
        }
    }

    // 把指定標籤內的多個 IFD 偏移加入待掃描佇列
    private static void addIfdOffsets(ArrayDeque<Long> queue, IfdInfo info, int tag) {
        long[] vals = info.tags.get(tag);
        if (vals == null) return;
        List<Long> list = new ArrayList<>();
        for (long v : vals) {
            if (v > 0) list.add(v);
        }
        for (Long v : list) {
            queue.add(v);
        }
    }
}
