package com.ocean.segmentation;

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

    // 避免 MainActivity 與背景 CaptureAccessibilityService 重複載入模型
    private static volatile boolean initialized = false;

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
