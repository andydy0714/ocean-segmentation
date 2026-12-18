package com.ocean.segmentation;

import android.app.Activity;
import android.content.Intent;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Locale;

public class MainActivity extends Activity {

    static {
        System.loadLibrary("yolo_obb_jni");
    }

    private static native boolean nativeInit(AssetManager mgr);
    private static native float nativeGate(Bitmap bitmap);
    private static native String nativeDetect(Bitmap bitmap);

    // 分類器輸出的「有物件」機率低於此值就視為純海（與 models/classifier 訓練結果一致）
    private static final float GATE_OCEAN_THRESHOLD = 0.01f;

    private TextView status;
    private ZoomImageView imageView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(32, 32, 32, 32);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        Button pickButton = new Button(this);
        pickButton.setText("選擇圖片");
        pickButton.setTextSize(12);
        pickButton.setAllCaps(false);
        pickButton.setPadding(24, 0, 24, 0);
        pickButton.setMinWidth(0);
        pickButton.setMinimumWidth(0);
        pickButton.setMinHeight(0);
        pickButton.setMinimumHeight(0);
        topBar.addView(pickButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));

        View spacer = new View(this);
        topBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        View galleryBtn = makeIconButton("辨識結果", R.drawable.ic_gallery,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        startActivity(new Intent(MainActivity.this, GalleryActivity.class));
                    }
                });
        topBar.addView(galleryBtn);

        View settingsBtn = makeIconButton("設定", R.drawable.ic_settings,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        startActivity(new Intent(MainActivity.this, SettingsActivity.class));
                    }
                });
        LinearLayout.LayoutParams settingsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        settingsLp.leftMargin = dp(4);
        topBar.addView(settingsBtn, settingsLp);

        status = new TextView(this);
        status.setTextSize(13);
        status.setText("載入模型中...");
        status.setPadding(0, dp(4), 0, dp(4));

        imageView = new ZoomImageView(this);

        root.addView(topBar);
        root.addView(status);
        root.addView(imageView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f));
        setContentView(root);

        // 直向／橫向都避開狀態列與導覽列，圖片自動填滿剩餘空間
        UiUtil.applySystemBarPadding(root, 32);

        boolean ok = nativeInit(getAssets());
        status.setText(ok ? "模型已載入" : "模型載入失敗");

        pickButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 直接用 Samsung 相簿選圖（回傳本機 MediaStore Uri，避免出現相簿/媒體瀏覽器選擇框）
                Intent pick = new Intent(Intent.ACTION_PICK,
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
                pick.setType("image/*");
                pick.setPackage("com.sec.android.gallery3d");
                if (pick.resolveActivity(getPackageManager()) == null) {
                    // 非 Samsung 手機或沒有 Samsung 相簿：退回一般 ACTION_PICK
                    pick.setPackage(null);
                }
                if (pick.resolveActivity(getPackageManager()) != null) {
                    startActivityForResult(pick, 1);
                } else {
                    Intent fallback = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    fallback.addCategory(Intent.CATEGORY_OPENABLE);
                    fallback.setType("image/*");
                    startActivityForResult(fallback, 1);
                }
            }
        });
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private View makeIconButton(String label, int iconRes, View.OnClickListener listener) {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        column.setPadding(dp(8), dp(2), dp(8), dp(2));

        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        int size = dp(26);
        column.addView(icon, new LinearLayout.LayoutParams(size, size));

        TextView text = new TextView(this);
        text.setText(label);
        text.setTextSize(11);
        text.setTextColor(0xFF333333);
        text.setGravity(Gravity.CENTER);
        column.addView(text, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        column.setOnClickListener(listener);
        column.setContentDescription(label);
        return column;
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // 旋轉後圖片重新完整顯示在可用空間內
        imageView.post(new Runnable() {
            @Override
            public void run() {
                imageView.resetToFit();
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != 1 || resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }

        Uri uri = data.getData();
        try {
            long t0 = SystemClock.elapsedRealtime();
            ExifData exif = readExifData(uri);
            long tExif = SystemClock.elapsedRealtime();
            Bitmap gateBitmap = null;
            String gateSource = "exif-thumb";
            if (exif.thumbnail != null && exif.thumbnail.length > 0) {
                Bitmap thumb = decodeThumbnail(exif.thumbnail);
                if (thumb != null) {
                    gateBitmap = applyOrientation(thumb, exif.orientation);
                }
            }
            if (gateBitmap == null) {
                gateSource = "full-decode";
                gateBitmap = decodeSampled(uri, 224);
                gateBitmap = applyOrientation(gateBitmap, exif.orientation);
            }
            long tGateDecode = SystemClock.elapsedRealtime();
            float objectProb = nativeGate(gateBitmap);
            long t1 = SystemClock.elapsedRealtime();
            String rawAuth = uri.getAuthority();
            String authShort = rawAuth == null ? "?"
                    : (rawAuth.contains("media") ? "media"
                    : (rawAuth.contains("externalstorage") ? "ext" : rawAuth));
            Log.i("OceanSeg", "gate auth=" + authShort + " source=" + gateSource
                    + " exif=" + (tExif - t0)
                    + "ms(open=" + exif.openMs + ",read=" + exif.readMs + ") decode="
                    + (tGateDecode - tExif) + "ms classify=" + (t1 - tGateDecode)
                    + "ms p=" + objectProb);

            if (objectProb >= 0f && objectProb < GATE_OCEAN_THRESHOLD) {
                status.setText("耗時:篩選共" + (t1 - t0) + "ms(解碼" + (tGateDecode - t0)
                        + "+分類" + (t1 - tGateDecode) + "),全部" + (t1 - t0) + "ms,0個物件");
                imageView.setImageBitmap(gateBitmap);
                return;
            }

            Bitmap fullBitmap = decodeSampled(uri, 1280);
            fullBitmap = applyOrientation(fullBitmap, exif.orientation);
            long t2 = SystemClock.elapsedRealtime();
            String json = nativeDetect(fullBitmap);
            long t3 = SystemClock.elapsedRealtime();

            Bitmap overlay = drawOverlay(fullBitmap, json);
            int count = countObjects(json);
            long t4 = SystemClock.elapsedRealtime();
            Log.i("OceanSeg", "full decode=" + (t2 - t1) + "ms infer=" + (t3 - t2)
                    + "ms draw=" + (t4 - t3) + "ms total=" + (t4 - t0)
                    + "ms objects=" + count);
            status.setText("耗時:篩選共" + (t1 - t0) + "ms(解碼" + (tGateDecode - t0)
                    + "+分類" + (t1 - tGateDecode) + "),推論共" + (t3 - t1)
                    + "ms(解碼" + (t2 - t1) + "ms+推論" + (t3 - t2) + "ms),畫框"
                    + (t4 - t3) + "ms,全部" + (t4 - t0) + "ms," + count + "個物件");
            imageView.setImageBitmap(overlay);
            if (count > 0 && ResultStore.isAutoSave(this)) {
                try {
                    ResultStore.saveResult(this, overlay, json);
                    status.append("，已儲存");
                } catch (Exception saveError) {
                    status.append("，儲存失敗");
                }
            }
        } catch (Exception e) {
            status.setText("錯誤：" + e.getMessage());
        }
    }

    private int countObjects(String json) {
        try {
            JSONArray objects = new JSONObject(json).optJSONArray("objects");
            return objects == null ? 0 : objects.length();
        } catch (Exception e) {
            return 0;
        }
    }

    private int colorFor(String name) {
        switch (name) {
            case "fish": return Color.parseColor("#D4FFD4");
            case "boat": return Color.parseColor("#FFFFD4");
            case "net":  return Color.parseColor("#FFD4D4");
            default:     return Color.parseColor("#00FF00");
        }
    }

    private Bitmap drawOverlay(Bitmap base, String json) {
        Bitmap out = base.copy(Bitmap.Config.ARGB_8888, true);
        Canvas canvas = new Canvas(out);

        try {
            JSONArray objects = new JSONObject(json).optJSONArray("objects");
            if (objects == null || objects.length() == 0) {
                return out;
            }

            float scale = Math.max(1.0f, out.getWidth() / 1000.0f);
            float pad = 4.0f * scale;

            Paint polyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            polyPaint.setStyle(Paint.Style.STROKE);
            polyPaint.setStrokeWidth(3.0f * scale);
            polyPaint.setStrokeJoin(Paint.Join.ROUND);

            Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            bgPaint.setStyle(Paint.Style.FILL);

            Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            textPaint.setTextSize(18.0f * scale);
            textPaint.setColor(Color.BLACK);

            for (int i = 0; i < objects.length(); i++) {
                JSONObject obj = objects.getJSONObject(i);
                String name = obj.optString("name", "other");
                int color = colorFor(name);
                JSONArray polygon = obj.optJSONArray("polygon");
                if (polygon == null || polygon.length() < 3) {
                    continue;
                }

                Path path = new Path();
                float minX = Float.MAX_VALUE;
                float minY = Float.MAX_VALUE;
                for (int k = 0; k < polygon.length(); k++) {
                    JSONArray pt = polygon.getJSONArray(k);
                    float x = (float) pt.getDouble(0);
                    float y = (float) pt.getDouble(1);
                    if (k == 0) path.moveTo(x, y); else path.lineTo(x, y);
                    minX = Math.min(minX, x);
                    minY = Math.min(minY, y);
                }
                path.close();

                polyPaint.setColor(color);
                canvas.drawPath(path, polyPaint);

                String label = name + " " + String.format(Locale.US, "%.2f",
                        obj.optDouble("score", 0.0));
                float textWidth = textPaint.measureText(label);
                Paint.FontMetrics fm = textPaint.getFontMetrics();
                float textHeight = fm.descent - fm.ascent;

                float boxW = textWidth + 2 * pad;
                float boxH = textHeight + 2 * pad;
                float lx = Math.max(0, minX);
                if (lx + boxW > out.getWidth()) {
                    lx = Math.max(0, out.getWidth() - boxW);
                }
                float ly = minY - boxH;
                if (ly < 0) ly = minY + 2 * pad;
                if (ly + boxH > out.getHeight()) {
                    ly = Math.max(0, out.getHeight() - boxH);
                }
                float rx = lx + boxW;
                float by = ly + boxH;

                RectF rect = new RectF(lx, ly, rx, by);
                bgPaint.setColor(color);
                canvas.drawRoundRect(rect, pad, pad, bgPaint);
                canvas.drawText(label, lx + pad, ly + pad - fm.ascent, textPaint);
            }
        } catch (Exception ignored) {
            // JSON 解析失敗時仍顯示原圖
        }
        return out;
    }

    private static class ExifData {
        int orientation = ExifInterface.ORIENTATION_NORMAL;
        byte[] thumbnail;
        long openMs = 0;
        long readMs = 0;
    }

    private static int readU16(byte[] b, int off, boolean little) {
        int b0 = b[off] & 0xFF;
        int b1 = b[off + 1] & 0xFF;
        return little ? (b0 | (b1 << 8)) : ((b0 << 8) | b1);
    }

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
    private ParsedIfd parseIfd(byte[] buf, int tiffStart, int tiffEnd,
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
    private void parseExifTiff(byte[] buf, int tiffStart, int tiffEnd, ExifData data) {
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
    private Bitmap decodeThumbnail(byte[] thumbBytes) {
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

    private static boolean readFully(InputStream in, byte[] buf, int len) throws IOException {
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) return false;
            off += n;
        }
        return true;
    }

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
    private ExifData readExifData(Uri uri) {
        ExifData data = new ExifData();
        long tStart = SystemClock.elapsedRealtime();
        InputStream rawIn = null;
        try {
            ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "r");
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
    private Bitmap applyOrientation(Bitmap src, int orientation) {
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
    private byte[] readImageBytes(Uri uri) throws IOException {
        // 優先直接用檔案描述符讀取（通常比 ContentResolver 串流包裝快）
        ParcelFileDescriptor pfd = null;
        try {
            pfd = getContentResolver().openFileDescriptor(uri, "r");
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
        try (InputStream in = getContentResolver().openInputStream(uri);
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
    private Bitmap decodeSampled(Uri uri, int targetLongSide) throws IOException {
        // 只開一次 PFD：讀完尺寸後 lseek 回開頭再解圖（省掉第二次 provider 開檔）
        try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "r")) {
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
            try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "r")) {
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
                try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "r")) {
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
        byte[] data = readImageBytes(uri);
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        int longSide = Math.max(bounds.outWidth, bounds.outHeight);
        int sample = Math.max(1, longSide / targetLongSide);

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        return bitmap;
    }
}
