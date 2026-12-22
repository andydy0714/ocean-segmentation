package com.ocean.segmentation;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.ImageView;

/**
 * 可雙指縮放、拖曳平移、雙擊放大/還原的 ImageView。
 */
public class ZoomImageView extends ImageView {

    private final Matrix matrix = new Matrix();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;

    private Bitmap currentBitmap;
    private boolean fitPending = true;
    private float minScale = 1f;
    private float maxScale = 8f;
    private float currentScale = 1f;

    // 建立可縮放圖片檢視並設定縮放/手勢偵測器。
    public ZoomImageView(Context context) {
        super(context);
        setScaleType(ScaleType.MATRIX);
        setAdjustViewBounds(true);

        scaleDetector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    // 雙指縮放時調整圖片縮放比例與位移。
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        float factor = detector.getScaleFactor();
                        float target = clamp(currentScale * factor, minScale, maxScale);
                        factor = target / currentScale;
                        if (factor == 1f) {
                            return true;
                        }
                        if (getParent() != null) {
                            getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        matrix.postScale(factor, factor, detector.getFocusX(), detector.getFocusY());
                        currentScale = target;
                        clampTranslation();
                        invalidate();
                        return true;
                    }
                });

        gestureDetector = new GestureDetector(context,
                new GestureDetector.SimpleOnGestureListener() {
                    // 單指拖曳時平移已放大的圖片。
                    @Override
                    public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
                        // 未放大時不攔截手勢，交給外層 ViewPager2 左右翻頁
                        if (!isZoomed()) {
                            return false;
                        }
                        matrix.postTranslate(-distanceX, -distanceY);
                        clampTranslation();
                        invalidate();
                        return true;
                    }

                    // 雙擊時在原始尺寸與放大倍率間切換。
                    @Override
                    public boolean onDoubleTap(MotionEvent e) {
                        if (currentBitmap == null) {
                            return false;
                        }
                        if (currentScale <= minScale * 1.05f) {
                            float target = Math.min(maxScale, minScale * 2.5f);
                            float factor = target / currentScale;
                            matrix.postScale(factor, factor, e.getX(), e.getY());
                            currentScale = target;
                        } else {
                            fitToView();
                            return true;
                        }
                        clampTranslation();
                        invalidate();
                        return true;
                    }
                });
    }

    // 判斷目前圖片是否處於放大狀態。
    private boolean isZoomed() {
        return currentScale > minScale * 1.01f;
    }

    // 設定顯示的 Bitmap 並重新計算縮放與位置。
    @Override
    public void setImageBitmap(Bitmap bm) {
        super.setImageBitmap(bm);
        currentBitmap = bm;
        fitPending = true;
        // 新 Bitmap 設定後延後重新計算縮放並置中。
        post(new Runnable() {
            // 新 Bitmap 套用後重新計算縮放並置中。
            @Override
            public void run() {
                fitToView();
            }
        });
    }

    // View 尺寸改變時重新計算圖片縮放基準。
    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (fitPending || (currentBitmap != null && currentScale <= minScale * 1.001f)) {
            fitToView();
        }
    }

    // 繪製經過縮放與平移的圖片。
    @Override
    protected void onDraw(Canvas canvas) {
        if (currentBitmap == null) {
            super.onDraw(canvas);
            return;
        }
        canvas.save();
        canvas.concat(matrix);
        canvas.drawBitmap(currentBitmap, 0f, 0f, paint);
        canvas.restore();
    }

    // 處理觸控事件：縮放、拖曳與切換給 ViewPager 手勢。
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (currentBitmap == null) {
            return super.onTouchEvent(event);
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            // 未放大時允許 ViewPager2 攔截左右滑動；已放大時由本 View 自己平移
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(isZoomed());
            }
        } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
        }
        scaleDetector.onTouchEvent(event);
        gestureDetector.onTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(isZoomed());
            }
        }
        return true;
    }

    // 將圖片縮放到符合 View 大小並置中。
    private void fitToView() {
        if (currentBitmap == null) {
            return;
        }
        int viewW = getWidth();
        int viewH = getHeight();
        if (viewW <= 0 || viewH <= 0) {
            return;
        }
        int bmpW = currentBitmap.getWidth();
        int bmpH = currentBitmap.getHeight();

        float fitScale = Math.min((float) viewW / bmpW, (float) viewH / bmpH);
        matrix.reset();
        matrix.setScale(fitScale, fitScale);

        float dx = (viewW - bmpW * fitScale) / 2f;
        float dy = (viewH - bmpH * fitScale) / 2f;
        matrix.postTranslate(dx, dy);

        minScale = fitScale;
        maxScale = fitScale * 8f;
        currentScale = fitScale;
        fitPending = false;
        invalidate();
    }

    // 限制圖片平移範圍避免拖出畫面外。
    private void clampTranslation() {
        if (currentBitmap == null) {
            return;
        }
        int viewW = getWidth();
        int viewH = getHeight();
        if (viewW <= 0 || viewH <= 0) {
            return;
        }
        float[] values = new float[9];
        matrix.getValues(values);
        float scale = values[Matrix.MSCALE_X];
        float scaledW = currentBitmap.getWidth() * scale;
        float scaledH = currentBitmap.getHeight() * scale;

        float tx = values[Matrix.MTRANS_X];
        float ty = values[Matrix.MTRANS_Y];

        if (scaledW <= viewW) {
            tx = (viewW - scaledW) / 2f;
        } else {
            tx = clamp(tx, viewW - scaledW, 0f);
        }
        if (scaledH <= viewH) {
            ty = (viewH - scaledH) / 2f;
        } else {
            ty = clamp(ty, viewH - scaledH, 0f);
        }

        values[Matrix.MTRANS_X] = tx;
        values[Matrix.MTRANS_Y] = ty;
        matrix.setValues(values);
    }

    // 將數值限制在 [min, max] 範圍內。
    private static float clamp(float value, float min, float max) {
        if (value < min) return min;
        if (value > max) return max;
        return value;
    }
}
