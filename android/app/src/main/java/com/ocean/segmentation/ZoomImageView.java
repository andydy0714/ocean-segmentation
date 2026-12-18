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

    /** 未放大時左右滑動切換上一張／下一張的 callback。 */
    public interface OnSwipeListener {
        void onSwipeLeft();
        void onSwipeRight();
    }

    private OnSwipeListener swipeListener;
    private boolean swipeTracking = false;
    private float downX = 0f;
    private float downY = 0f;

    private final Matrix matrix = new Matrix();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;

    private Bitmap currentBitmap;
    private boolean fitPending = true;
    private float minScale = 1f;
    private float maxScale = 8f;
    private float currentScale = 1f;

    public ZoomImageView(Context context) {
        super(context);
        setScaleType(ScaleType.MATRIX);
        setAdjustViewBounds(true);

        scaleDetector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        float factor = detector.getScaleFactor();
                        float target = clamp(currentScale * factor, minScale, maxScale);
                        factor = target / currentScale;
                        if (factor == 1f) {
                            return true;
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
                    @Override
                    public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
                        matrix.postTranslate(-distanceX, -distanceY);
                        clampTranslation();
                        invalidate();
                        return true;
                    }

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

    public void setOnSwipeListener(OnSwipeListener listener) {
        swipeListener = listener;
    }

    /** 重新完整適配到目前畫面大小（例如螢幕旋轉後）。 */
    public void resetToFit() {
        fitPending = true;
        if (getWidth() > 0 && getHeight() > 0) {
            fitToView();
        } else {
            post(new Runnable() {
                @Override
                public void run() {
                    fitToView();
                }
            });
        }
    }

    @Override
    public void setImageBitmap(Bitmap bm) {
        super.setImageBitmap(bm);
        currentBitmap = bm;
        fitPending = true;
        post(new Runnable() {
            @Override
            public void run() {
                fitToView();
            }
        });
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (fitPending || (currentBitmap != null && currentScale <= minScale * 1.001f)) {
            fitToView();
        }
    }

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

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (currentBitmap == null) {
            return super.onTouchEvent(event);
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            swipeTracking = event.getPointerCount() == 1;
            downX = event.getX();
            downY = event.getY();
        } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
            swipeTracking = false;
        }
        scaleDetector.onTouchEvent(event);
        gestureDetector.onTouchEvent(event);
        if (action == MotionEvent.ACTION_UP) {
            if (swipeTracking && swipeListener != null
                    && currentScale <= minScale * 1.05f) {
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;
                float threshold = getResources().getDisplayMetrics().density * 60f;
                if (Math.abs(dx) > threshold && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                    if (dx < 0) {
                        swipeListener.onSwipeLeft();
                    } else {
                        swipeListener.onSwipeRight();
                    }
                }
            }
            swipeTracking = false;
        } else if (action == MotionEvent.ACTION_CANCEL) {
            swipeTracking = false;
        }
        return true;
    }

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

    private static float clamp(float value, float min, float max) {
        if (value < min) return min;
        if (value > max) return max;
        return value;
    }
}
