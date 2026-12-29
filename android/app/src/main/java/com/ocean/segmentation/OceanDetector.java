package com.ocean.segmentation;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;

/**
 * NCNN 推論包裝：集中 JNI 宣告與 native library 載入，
 * 讓 Activity 不直接耦合 C++ 符號名稱。
 */
public final class OceanDetector {

    static {
        System.loadLibrary("yolo_obb_jni");
    }

    private static native boolean nativeInit(AssetManager mgr);

    private static native float nativeGate(Bitmap bitmap);

    private static native String nativeDetect(Bitmap bitmap);

    // 動態設定五類別 OBB 門檻（fish/boat/bird/net/other）
    private static native void nativeSetClassThresholds(float[] thresholds);

    // 避免 MainActivity 與背景 CaptureAccessibilityService 重複載入模型
    private static volatile boolean initialized = false;
    // 預設 OBB 類別門檻（須與 ocean_app/settings.py 預設一致）
    private static final float[] DEFAULT_CLASS_THRESHOLDS =
            {0.5f, 0.5f, 0.5f, 0.35f, 0.5f};

    // 工具類別建構子（禁止實例化）。
    private OceanDetector() {
    }

    // 初始化 NCNN 並載入純海分類器與 OBB 完整模型（只載入一次，失敗可重試）。
    public static synchronized boolean init(AssetManager mgr) {
        if (initialized) return true;
        boolean ok = nativeInit(mgr);
        initialized = ok;
        return ok;
    }

    // 初始化模型並套用 Python 設定中的 OBB 類別門檻。
    public static synchronized boolean init(Context context) {
        if (context == null) return false;
        boolean ok = init(context.getAssets());
        if (ok) {
            applyClassThresholds(AppPreferences.getClassThresholds(context));
        }
        return ok;
    }

    // 重新讀取目前設定並套用 OBB 類別門檻（設定頁修改後立即呼叫）。
    public static synchronized void refreshClassThresholds(Context context) {
        if (context == null) return;
        applyClassThresholds(AppPreferences.getClassThresholds(context));
    }

    // 套用五類別門檻；長度或數值範圍不合法時忽略。
    public static synchronized void applyClassThresholds(float[] thresholds) {
        if (thresholds == null || thresholds.length != DEFAULT_CLASS_THRESHOLDS.length) {
            return;
        }
        for (float v : thresholds) {
            if (Float.isNaN(v) || v < 0f || v > 1f) return;
        }
        nativeSetClassThresholds(thresholds);
    }

    // 檢查模型是否已成功初始化。
    public static boolean isInitialized() {
        return initialized;
    }

    // 純海分類器：回傳「有物件」機率（0~1），失敗回傳 -1。
    // synchronized 確保主畫面與原廠相機背景辨識不會同時使用同一組 NCNN Net。
    public static synchronized float gate(Bitmap bitmap) {
        return nativeGate(bitmap);
    }

    // OBB 完整推論：回傳偵測結果 JSON 字串。
    public static synchronized String detect(Bitmap bitmap) {
        return nativeDetect(bitmap);
    }
}
