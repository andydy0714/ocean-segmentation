package com.ocean.segmentation;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/**
 * 偵測結果繪製工具：解析 OBB JSON、計算物件數並繪製旋轉框與類別標籤。
 * 與 Activity UI 分離，方便單獨維護與重用。
 */
public final class OverlayRenderer {

    // 工具類別建構子（禁止實例化）。
    private OverlayRenderer() {
    }

    // 解析偵測結果 JSON 計算物件數量。
    public static int countObjects(String json) {
        try {
            JSONArray objects = new JSONObject(json).optJSONArray("objects");
            return objects == null ? 0 : objects.length();
        } catch (Exception e) {
            return 0;
        }
    }

    // 依物件類別名稱回傳對應的標框顏色。
    public static int colorFor(String name) {
        switch (name) {
            case "fish": return Color.parseColor("#D4FFD4");
            case "boat": return Color.parseColor("#FFFFD4");
            case "net":  return Color.parseColor("#FFD4D4");
            default:     return Color.parseColor("#00FF00");
        }
    }

    // 在圖片上繪製旋轉物件框與類別標籤。
    public static Bitmap drawOverlay(Bitmap base, String json) {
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
}
