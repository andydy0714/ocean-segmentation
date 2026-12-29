package com.ocean.segmentation;

import android.content.Context;
import android.graphics.Bitmap;

import java.io.File;

/**
 * 辨識結果後處理共用流程：三個入口（選擇圖片、Camera2 自動拍照、原廠相機拍照）
 * 都走同一套儲存與自動上傳邏輯。
 *
 * - prev_image：每次都存畫框結果（供主頁左右滑動查看）
 * - seg_image：自動儲存開啟且偵測到物件時另存一份
 * - JSON：畫框完成後不保存，並清掉舊流程可能殘留的同名 JSON
 * - 自動上傳：開啟時把本次新產生的辨識結果圖片（優先 seg_image，否則 prev_image）
 *   交給 PhotoUploadManager 嘗試上傳到地面站
 */
public final class RecognitionPipeline {

    // 完整辨識／畫框輸出用的解碼長邊。
    // 50MP（8160×6120）以 inSampleSize=4 解碼成 2040×1530；
    // 12MP（4032×3024）為 2016×1512；4K（3840×2160）為 1920×1080。
    // 模型輸入仍由 JNI 固定 letterbox 到 1280×1280，不變更模型。
    public static final int FULL_DECODE_TARGET = 1920;
    // 篩選分類器與預覽解碼長邊（沿用既有行為）
    public static final int GATE_DECODE_TARGET = 224;
    public static final int PREVIEW_DECODE_TARGET = 1600;
    // 分類器「有物件」機率預設門檻（可由設定 → 模型設定調整並存在 Python 設定）
    public static final float DEFAULT_GATE_OCEAN_THRESHOLD = 0.01f;

    // 讀取目前設定的純海分類器門檻（委派 Python ocean_app.settings）。
    public static float getGateOceanThreshold(Context context) {
        return AppPreferences.getGateThreshold(context);
    }

    // 一次儲存/上傳的結果資訊
    public static final class SaveOutcome {
        public File prevFile;
        public File savedFile;
        public File uploadFile;
        public boolean uploadQueued;
        public String display = "";
    }

    // 工具類別建構子（禁止實例化）。
    private RecognitionPipeline() {
    }

    // 儲存畫框結果（不帶拍攝 metadata），必要時自動上傳
    public static SaveOutcome saveRecognitionResult(Context context, Bitmap overlay,
                                                    int count, String timing) {
        return saveRecognitionResult(context, overlay, count, timing, null);
    }

    // 儲存畫框結果，必要時自動上傳（附拍照時間與經緯度 metadata）
    public static SaveOutcome saveRecognitionResult(Context context, Bitmap overlay,
                                                    int count, String timing,
                                                    PhotoMetadata metadata) {
        SaveOutcome outcome = new SaveOutcome();
        File prevFile = null;
        try {
            prevFile = ResultStore.savePrevResult(context, overlay);
        } catch (Exception ignored) {
        }
        File savedFile = null;
        String display = timing != null ? timing : "";
        if (count > 0 && AppPreferences.isAutoSave(context)) {
            try {
                savedFile = ResultStore.saveResult(context, overlay);
                display = display + "，已儲存";
            } catch (Exception saveError) {
                display = display + "，儲存失敗";
            }
        }
        outcome.prevFile = prevFile;
        outcome.savedFile = savedFile;
        // 畫完框後不保留 JSON：新流程不再寫入，若舊版殘留同名 JSON 也立即刪除
        ResultStore.deleteJsonSidecar(prevFile);
        ResultStore.deleteJsonSidecar(savedFile);

        // 一次辨識只上傳一張結果圖：有 seg_image 就傳 seg_image，否則傳 prev_image
        File uploadFile = savedFile != null ? savedFile : prevFile;
        if (uploadFile != null && AppPreferences.isAutoUpload(context)) {
            if (PhotoUploadManager.enqueue(context, uploadFile, metadata)) {
                outcome.uploadQueued = true;
                outcome.uploadFile = uploadFile;
                display = display + "，上傳中";
            } else {
                display = display + "，上傳失敗";
            }
        }
        outcome.display = display;
        if (prevFile != null) {
            ResultStore.saveTiming(prevFile, display);
        }
        return outcome;
    }
}
