package com.ocean.segmentation;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.ExifInterface;
import android.os.SystemClock;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.util.Locale;

/**
 * 原廠相機（相機拍照按鈕）新照片的辨識流程。
 * 背景執行緒呼叫，流程與 MainActivity 的選擇圖片／自動拍照一致：
 * 解碼小圖 → 純海分類器 → 完整 OBB 偵測 → 畫框 → 儲存（不存 JSON）→ 自動上傳。
 *
 * 支援 JPEG/PNG 等 BitmapFactory 可解碼格式；DNG 會先嘗試擷取內嵌 JPEG 預覽圖，
 * 若沒有可用的預覽圖則記錄 log 後跳過辨識（避免整張 RAW 無法解碼）。
 */
public final class StockPhotoRecognizer {

    // 工具類別建構子（禁止實例化）。
    private StockPhotoRecognizer() {
    }

    // 對指定照片檔案執行完整辨識流程；source 用於 log 標示來源
    public static void processFile(Context context, File file, String source) {
        if (context == null || file == null || !file.isFile()) return;
        final String path = file.getAbsolutePath();
        String lower = file.getName().toLowerCase(Locale.US);
        boolean isDng = lower.endsWith(".dng");
        byte[] dngPreviewJpeg = null;
        int orientation = ExifInterface.ORIENTATION_NORMAL;

        long t0 = SystemClock.elapsedRealtime();
        if (isDng) {
            // DNG 無法用 BitmapFactory 直接解碼，先嘗試取 TIFF/SubIFD 內嵌 JPEG 預覽
            DngPreviewExtractor.Preview preview = DngPreviewExtractor.extract(file);
            if (preview == null || preview.jpeg == null || preview.jpeg.length == 0) {
                SessionLog.log(context, source + " recognition skipped: DNG has no decodable"
                        + " JPEG preview path=" + path);
                return;
            }
            dngPreviewJpeg = preview.jpeg;
            orientation = preview.orientation;
            // 預覽 JPEG 本身若有 EXIF Orientation 則優先採用
            try (ByteArrayInputStream bais = new ByteArrayInputStream(dngPreviewJpeg)) {
                ExifInterface exif = new ExifInterface(bais);
                int jpegOri = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_UNDEFINED);
                if (jpegOri >= ExifInterface.ORIENTATION_NORMAL
                        && jpegOri <= ExifInterface.ORIENTATION_ROTATE_270) {
                    orientation = jpegOri;
                }
            } catch (Exception ignored) {
            }
        } else {
            try {
                ExifInterface exif = new ExifInterface(path);
                orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL);
            } catch (Exception ignored) {
            }
        }
        long tExif = SystemClock.elapsedRealtime();

        // 自動辨識關閉：與選擇圖片／自動拍照相同，不推論，只把原圖縮成預覽存入 prev_image
        if (!AppPreferences.isAutoRecognize(context)) {
            Bitmap original = null;
            try {
                original = isDng
                        ? ImageExifUtils.decodeJpegBytes(dngPreviewJpeg,
                        RecognitionPipeline.PREVIEW_DECODE_TARGET)
                        : ImageExifUtils.decodeSampledFile(file,
                        RecognitionPipeline.PREVIEW_DECODE_TARGET);
                original = ImageExifUtils.applyOrientation(original, orientation);
                if (original != null) {
                    ResultStore.savePrevOriginal(context, original);
                    original.recycle();
                }
                SessionLog.log(context, source + " auto recognize off -> saved original preview"
                        + " path=" + path);
            } catch (Exception e) {
                SessionLog.log(context, source + " save original preview failed path=" + path
                        + " error=" + e);
                if (original != null && !original.isRecycled()) original.recycle();
            }
            return;
        }

        Bitmap gateBitmap = null;
        Bitmap fullBitmap = null;
        try {
            // 224 小圖送純海分類器
            gateBitmap = isDng
                    ? ImageExifUtils.decodeJpegBytes(dngPreviewJpeg,
                    RecognitionPipeline.GATE_DECODE_TARGET)
                    : ImageExifUtils.decodeSampledFile(file,
                    RecognitionPipeline.GATE_DECODE_TARGET);
            gateBitmap = ImageExifUtils.applyOrientation(gateBitmap, orientation);
            if (gateBitmap == null) {
                SessionLog.log(context, source + " recognition decode gate failed path=" + path);
                return;
            }
            long tGateDecode = SystemClock.elapsedRealtime();
            float objectProb = OceanDetector.gate(gateBitmap);
            gateBitmap.recycle();
            gateBitmap = null;
            long t1 = SystemClock.elapsedRealtime();
            float gateThreshold = RecognitionPipeline.getGateOceanThreshold(context);

            if (objectProb >= 0f && objectProb < gateThreshold) {
                String timing = "耗時:篩選共" + (t1 - t0) + "ms(解碼" + (tGateDecode - t0)
                        + "+分類" + (t1 - tGateDecode) + "),全部" + (t1 - t0) + "ms,0個物件";
                Bitmap preview = isDng
                        ? ImageExifUtils.decodeJpegBytes(dngPreviewJpeg,
                        RecognitionPipeline.PREVIEW_DECODE_TARGET)
                        : ImageExifUtils.decodeSampledFile(file,
                        RecognitionPipeline.PREVIEW_DECODE_TARGET);
                preview = ImageExifUtils.applyOrientation(preview, orientation);
                if (preview != null) {
                    try {
                        ResultStore.savePrevOriginal(context, preview, timing);
                    } catch (Exception ignored) {
                    }
                    preview.recycle();
                }
                SessionLog.log(context, source + " recognition pure ocean p=" + objectProb
                        + " path=" + path);
                return;
            }

            // 完整辨識與畫框：解碼長邊 1920（50MP → 2040×1530）；模型輸入仍固定 1280
            fullBitmap = isDng
                    ? ImageExifUtils.decodeJpegBytes(dngPreviewJpeg,
                    RecognitionPipeline.FULL_DECODE_TARGET)
                    : ImageExifUtils.decodeSampledFile(file,
                    RecognitionPipeline.FULL_DECODE_TARGET);
            fullBitmap = ImageExifUtils.applyOrientation(fullBitmap, orientation);
            if (fullBitmap == null) {
                SessionLog.log(context, source + " recognition decode full failed path=" + path);
                return;
            }
            long t2 = SystemClock.elapsedRealtime();
            String json = OceanDetector.detect(fullBitmap);
            long t3 = SystemClock.elapsedRealtime();
            Bitmap overlay = OverlayRenderer.drawOverlay(fullBitmap, json);
            int outW = fullBitmap.getWidth();
            int outH = fullBitmap.getHeight();
            fullBitmap.recycle();
            fullBitmap = null;
            int count = OverlayRenderer.countObjects(json);
            long t4 = SystemClock.elapsedRealtime();
            String timing = "耗時:篩選共" + (t1 - t0) + "ms(解碼" + (tGateDecode - t0)
                    + "+分類" + (t1 - tGateDecode) + "),推論共" + (t3 - t1)
                    + "ms(解碼" + (t2 - t1) + "ms+推論" + (t3 - t2) + "ms),畫框"
                    + (t4 - t3) + "ms,全部" + (t4 - t0) + "ms," + count + "個物件";
            PhotoMetadata metadata = PhotoMetadata.fromFile(
                    context, file, isDng ? dngPreviewJpeg : null);
            RecognitionPipeline.SaveOutcome outcome = RecognitionPipeline.saveRecognitionResult(
                    context, overlay, count, timing, metadata);
            overlay.recycle();
            SessionLog.log(context, source + " recognition OK path=" + path
                    + " gate=" + objectProb + " size=" + outW + "x" + outH
                    + " objects=" + count + " " + outcome.display
                    + (outcome.uploadQueued ? " upload=" + outcome.uploadFile : ""));
        } catch (Exception e) {
            SessionLog.log(context, source + " recognition ERROR path=" + path
                    + " error=" + e);
        } finally {
            if (gateBitmap != null && !gateBitmap.isRecycled()) gateBitmap.recycle();
            if (fullBitmap != null && !fullBitmap.isRecycled()) fullBitmap.recycle();
        }
    }
}
