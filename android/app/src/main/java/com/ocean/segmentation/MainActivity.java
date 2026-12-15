package com.ocean.segmentation;

import android.app.Activity;
import android.content.Intent;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

public class MainActivity extends Activity {

    static {
        System.loadLibrary("yolo_obb_jni");
    }

    private static native boolean nativeInit(AssetManager mgr);
    private static native int nativeGate(Bitmap bitmap);
    private static native String nativeDetect(Bitmap bitmap);

    private TextView status;
    private ZoomImageView imageView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(32, 32, 32, 32);

        Button pickButton = new Button(this);
        pickButton.setText("選擇圖片");

        status = new TextView(this);
        status.setTextSize(13);
        status.setText("載入模型中...");

        imageView = new ZoomImageView(this);

        root.addView(pickButton);
        root.addView(status);
        root.addView(imageView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f));
        setContentView(root);

        // 直向／橫向都避開狀態列與導覽列，圖片自動填滿剩餘空間
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int left, top, right, bottom;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                    left = bars.left;
                    top = bars.top;
                    right = bars.right;
                    bottom = bars.bottom;
                } else {
                    left = insets.getSystemWindowInsetLeft();
                    top = insets.getSystemWindowInsetTop();
                    right = insets.getSystemWindowInsetRight();
                    bottom = insets.getSystemWindowInsetBottom();
                }
                v.setPadding(32 + left, 32 + top, 32 + right, 32 + bottom);
                return insets;
            }
        });
        root.requestApplyInsets();

        boolean ok = nativeInit(getAssets());
        status.setText(ok ? "模型已載入" : "模型載入失敗");

        pickButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("image/*");
                startActivityForResult(intent, 1);
            }
        });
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
            Bitmap gateBitmap = decodeSampled(uri, 480);
            int gateCount = nativeGate(gateBitmap);
            long t1 = SystemClock.elapsedRealtime();

            if (gateCount <= 0) {
                status.setText("篩選耗時 " + (t1 - t0) + " ms，0個物件");
                imageView.setImageBitmap(gateBitmap);
                return;
            }

            Bitmap fullBitmap = decodeSampled(uri, 1280);
            long t2 = SystemClock.elapsedRealtime();
            String json = nativeDetect(fullBitmap);
            long t3 = SystemClock.elapsedRealtime();

            Bitmap overlay = drawOverlay(fullBitmap, json);
            int count = countObjects(json);
            long t4 = SystemClock.elapsedRealtime();
            status.setText("篩選耗時 " + (t1 - t0) + " ms，解碼耗時 " + (t2 - t1)
                    + " ms，推論耗時 " + (t3 - t2) + " ms，畫框耗時 " + (t4 - t3)
                    + " ms，全部耗時 " + (t4 - t0) + " ms，" + count + "個物件");
            imageView.setImageBitmap(overlay);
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

    private Bitmap decodeSampled(Uri uri, int targetLongSide) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, bounds);
        }

        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= targetLongSide) {
            sample *= 2;
        }

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            return BitmapFactory.decodeStream(in, null, opts);
        }
    }
}
