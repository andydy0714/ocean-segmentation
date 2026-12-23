package com.ocean.segmentation;

import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;
import android.util.Range;
import android.util.Size;
import android.view.Surface;
import android.view.WindowManager;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 以 Camera2 在背景（不開預覽）依指定間隔自動拍照，透過 callback 把 JPEG bytes 交給 MainActivity 辨識。
 */
public class AutoCaptureManager {

    public interface Callback {
        void onPhoto(byte[] jpeg);
        void onError(String message);
    }

    private final Context context;
    private final Callback callback;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private ImageReader imageReader;
    // 虛擬預覽 stream：讓相機持續 3A（對焦/曝光）運作並收斂，避免直接拍造成模糊
    private ImageReader previewReader;
    private Surface previewSurface;
    private boolean afSupported = false;
    private int afMode = CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE;
    private boolean captureTriggered = false;
    // 高速快門：預設 1/2000 秒（500000 ns），可在自動拍照設定調整；依即時 AE 曝光值換算 ISO
    private long targetExposureNs = 500000L;
    private long minExposureNs = 0;
    // 50m 高空垂直拍攝時對焦在無限遠即可保持清晰，優先使用固定無限遠對焦避免海面 AF 拉風箱
    private boolean fixedInfinityFocus = false;
    private boolean oisSupported = false;
    private int minIso = 50;
    private int maxIso = 6400;
    private long lastAeExposureNs = 0;
    private int lastAeIso = 0;
    private final Runnable focusTimeoutRunnable = new Runnable() {
        // 對焦/曝光收斂逾時時觸發錯誤或繼續流程。
        @Override
        public void run() {
            if (running && !captureTriggered) {
                Log.d("OceanSeg", "auto capture focus timeout, capture anyway");
                sendStillCapture();
            }
        }
    };
    // 每次開始自動拍照都會建立新的計時 Runnable，停止時取消，確保重新開始時計時器歸零
    private Runnable nextCaptureRunnable;
    private String cameraId;
    private int sensorOrientation = 90;
    private int intervalMs = 5000;
    private boolean running = false;

    // 建立 Camera2 自動拍照管理器，保存 Context 與回呼。
    public AutoCaptureManager(Context context, Callback callback) {
        this.context = context.getApplicationContext();
        this.callback = callback;
    }

    // 取得所有支援的 JPEG 輸出尺寸（由大到小）
    public static List<Size> getSupportedJpegSizes(Context context) {
        List<Size> result = new ArrayList<>();
        try {
            CameraManager manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
            if (manager == null) return result;
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics chars = manager.getCameraCharacteristics(id);
                Integer facing = chars.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing != CameraCharacteristics.LENS_FACING_BACK) {
                    continue;
                }
                StreamConfigurationMap map = chars.get(
                        CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (map == null) continue;
                Size[] sizes = map.getOutputSizes(ImageFormat.JPEG);
                if (sizes == null) continue;
                // 記錄標準 JPEG 尺寸，以及 Android 12+ 的高畫素感測器尺寸資訊
                StringBuilder sizeLog = new StringBuilder();
                for (Size s : sizes) {
                    if (sizeLog.length() > 0) sizeLog.append(", ");
                    sizeLog.append(s.getWidth()).append("x").append(s.getHeight());
                }
                Log.i("OceanSeg", "camera JPEG sizes: " + sizeLog);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Size[] high = map.getHighResolutionOutputSizes(ImageFormat.JPEG);
                    StringBuilder highLog = new StringBuilder();
                    if (high != null) {
                        for (Size s : high) {
                            if (highLog.length() > 0) highLog.append(", ");
                            highLog.append(s.getWidth()).append("x").append(s.getHeight());
                        }
                    }
                    Log.i("OceanSeg", "camera high-res JPEG sizes: " + highLog);
                }
                for (Size s : sizes) {
                    if (s.getWidth() * (long) s.getHeight() < 2000000L) continue;
                    boolean dup = false;
                    for (Size e : result) {
                        if (e.getWidth() == s.getWidth() && e.getHeight() == s.getHeight()) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) result.add(s);
                }
                break;
            }
        } catch (Exception ignored) {
        }
        Collections.sort(result, new Comparator<Size>() {
            // 依指定邏輯比較兩個物件以排序。
            @Override
            public int compare(Size a, Size b) {
                return Long.compare((long) b.getWidth() * b.getHeight(),
                        (long) a.getWidth() * a.getHeight());
            }
        });
        return result;
    }

    // 從支援尺寸挑選使用者設定的解析度，沒有設定就選最接近 12MP 的
    private Size chooseSize(CameraCharacteristics chars) {
        StreamConfigurationMap map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size[] sizes = map != null ? map.getOutputSizes(ImageFormat.JPEG) : null;
        if (sizes == null || sizes.length == 0) return new Size(4000, 3000);
        int wantW = AppPreferences.getCaptureWidth(context);
        int wantH = AppPreferences.getCaptureHeight(context);
        if (wantW > 0 && wantH > 0) {
            for (Size s : sizes) {
                if (s.getWidth() == wantW && s.getHeight() == wantH) return s;
            }
        }
        Size best = sizes[0];
        long target = 12L * 1000 * 1000;
        long bestDiff = Long.MAX_VALUE;
        for (Size s : sizes) {
            long diff = Math.abs((long) s.getWidth() * s.getHeight() - target);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = s;
            }
        }
        return best;
    }

    // 開始自動拍照：開啟背景相機並立刻拍第一張，之後依間隔重複
    public void start() {
        if (running) return;
        running = true;
        captureTriggered = false;
        // 讀取最新間隔與快門設定，計時器從本次啟動重新計算
        intervalMs = Math.max(1, AppPreferences.getCaptureInterval(context)) * 1000;
        targetExposureNs = AppPreferences.getCaptureShutterNs(context);
        cameraThread = new HandlerThread("AutoCapture");
        cameraThread.start();
        cameraHandler = new Handler(cameraThread.getLooper());
        try {
            CameraManager manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
            if (manager == null) {
                fail("相機不可用");
                return;
            }
            cameraId = null;
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics chars = manager.getCameraCharacteristics(id);
                Integer facing = chars.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    cameraId = id;
                    Integer so = chars.get(CameraCharacteristics.SENSOR_ORIENTATION);
                    if (so != null) sensorOrientation = so;
                    Size size = chooseSize(chars);
                    imageReader = ImageReader.newInstance(
                            size.getWidth(), size.getHeight(), ImageFormat.JPEG, 2);
                    // 判斷對焦能力與支援的 AF 模式
                    int[] afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
                    Float minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
                    boolean hasOff = false;
                    boolean hasContinuous = false;
                    boolean hasAny = false;
                    if (afModes != null) {
                        for (int m : afModes) {
                            if (m == CaptureRequest.CONTROL_AF_MODE_OFF) hasOff = true;
                            if (m == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) {
                                hasContinuous = true;
                            }
                            if (m != CaptureRequest.CONTROL_AF_MODE_OFF) hasAny = true;
                        }
                    }
                    // 可手動對焦的鏡頭：固定對焦無限遠（適合 50m 高空），不再等待 AF 收斂
                    fixedInfinityFocus = hasOff && minFocus != null && minFocus > 0f;
                    if (fixedInfinityFocus) {
                        afSupported = false;
                        afMode = CaptureRequest.CONTROL_AF_MODE_OFF;
                    } else if (afModes != null && afModes.length > 0) {
                        afSupported = hasAny;
                        afMode = hasContinuous
                                ? CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                                : CaptureRequest.CONTROL_AF_MODE_AUTO;
                    }
                    // 光學防手震（OIS）若支援就開啟
                    oisSupported = false;
                    int[] oisModes = chars.get(
                            CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION);
                    if (oisModes != null) {
                        for (int m : oisModes) {
                            if (m == CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON) {
                                oisSupported = true;
                            }
                        }
                    }
                    // 讀取 ISO 與曝光時間範圍，計算高速快門時的 ISO
                    Range<Integer> isoRange = chars.get(
                            CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
                    if (isoRange != null) {
                        minIso = isoRange.getLower();
                        maxIso = isoRange.getUpper();
                    }
                    Range<Long> expRange = chars.get(
                            CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
                    if (expRange != null && expRange.getLower() != null) {
                        minExposureNs = expRange.getLower();
                    }
                    lastAeExposureNs = 0;
                    lastAeIso = 0;
                    // 建立小型 YUV 虛擬預覽 ImageReader
                    Size previewSize = choosePreviewSize(chars);
                    previewReader = ImageReader.newInstance(previewSize.getWidth(),
                            previewSize.getHeight(), ImageFormat.YUV_420_888, 2);
                    previewReader.setOnImageAvailableListener(
                            new ImageReader.OnImageAvailableListener() {
                                // ImageReader 有 JPEG 影像時讀取並呼叫完成回呼。
                                @Override
                                public void onImageAvailable(ImageReader reader) {
                                    Image img = null;
                                    try {
                                        img = reader.acquireLatestImage();
                                    } catch (Exception ignored) {
                                    } finally {
                                        if (img != null) img.close();
                                    }
                                }
                            }, cameraHandler);
                    previewSurface = previewReader.getSurface();
                    imageReader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                        // 啟動相機預覽捕捉影像的 ImageReader 回呼。
                        @Override
                        public void onImageAvailable(ImageReader reader) {
                            Image image = null;
                            try {
                                image = reader.acquireLatestImage();
                                if (image == null) return;
                                ByteBuffer buffer = image.getPlanes()[0].getBuffer();
                                byte[] bytes = new byte[buffer.remaining()];
                                buffer.get(bytes);
                                if (running) {
                                    // 若開啟自動拍照儲存，先在背景執行緒把原始 JPEG 寫入 auto_capture_image
                                    if (AppPreferences.isAutoCaptureSave(context)) {
                                        try {
                                            ResultStore.saveAutoCapture(context, bytes);
                                        } catch (Exception ignored) {
                                        }
                                    }
                                    mainHandler.post(new Runnable() {
                                        // 切回主執行緒處理拍照完成後的狀態。
                                        @Override
                                        public void run() {
                                            callback.onPhoto(bytes);
                                        }
                                    });
                                }
                            } catch (Exception ignored) {
                            } finally {
                                if (image != null) image.close();
                            }
                        }
                    }, cameraHandler);
                    break;
                }
            }
            if (cameraId == null) {
                fail("找不到後鏡頭");
                return;
            }
            manager.openCamera(cameraId, new CameraDevice.StateCallback() {
                // 相機成功開啟後建立預覽與拍照 Session。
                @Override
                public void onOpened(CameraDevice camera) {
                    cameraDevice = camera;
                    startSession();
                }

                // 相機連線中斷時關閉並通知失敗。
                @Override
                public void onDisconnected(CameraDevice camera) {
                    fail("相機連線中斷");
                }

                // 相機發生錯誤時釋放資源並回報錯誤。
                @Override
                public void onError(CameraDevice camera, int error) {
                    fail("相機錯誤 " + error);
                }
            }, cameraHandler);
        } catch (CameraAccessException | SecurityException e) {
            fail("無法開啟相機：" + e.getMessage());
        }
    }

    // 虛擬預覽尺寸：選不大於 1280x720 的最大 YUV 尺寸，沒有則取最小的
    private Size choosePreviewSize(CameraCharacteristics chars) {
        StreamConfigurationMap map = chars.get(
                CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size[] sizes = map != null ? map.getOutputSizes(ImageFormat.YUV_420_888) : null;
        if (sizes == null || sizes.length == 0) {
            return new Size(640, 480);
        }
        Size best = null;
        long bestPixels = -1;
        for (Size s : sizes) {
            long pixels = (long) s.getWidth() * s.getHeight();
            if (s.getWidth() <= 1280 && s.getHeight() <= 720 && pixels > bestPixels) {
                best = s;
                bestPixels = pixels;
            }
        }
        if (best != null) return best;
        best = sizes[0];
        long minPixels = (long) sizes[0].getWidth() * sizes[0].getHeight();
        for (Size s : sizes) {
            long pixels = (long) s.getWidth() * s.getHeight();
            if (pixels < minPixels) {
                minPixels = pixels;
                best = s;
            }
        }
        return best;
    }

    // 建立同時輸出虛擬預覽與 JPEG 的 capture session
    private void startSession() {
        if (!running || cameraDevice == null || imageReader == null) return;
        try {
            List<Surface> surfaces = new ArrayList<>();
            surfaces.add(imageReader.getSurface());
            if (previewSurface != null) {
                surfaces.add(previewSurface);
            }
            cameraDevice.createCaptureSession(surfaces,
                    new CameraCaptureSession.StateCallback() {
                        // CaptureSession 設定完成後開始預覽與拍照。
                        @Override
                        public void onConfigured(CameraCaptureSession session) {
                            captureSession = session;
                            startPreviewAndCapture();
                        }

                        // CaptureSession 設定失敗時回報錯誤。
                        @Override
                        public void onConfigureFailed(CameraCaptureSession session) {
                            fail("相機設定失敗");
                        }
                    }, cameraHandler);
        } catch (Exception e) {
            fail("建立相機會話失敗：" + e.getMessage());
        }
    }

    // 開始／更新重複預覽請求並觸發 AF/AE 收斂，等收斂後才真正拍 still
    private void startPreviewAndCapture() {
        if (!running || captureSession == null || imageReader == null) return;
        if (cameraHandler != null && nextCaptureRunnable != null) {
            cameraHandler.removeCallbacks(nextCaptureRunnable);
        }
        captureTriggered = false;
        try {
            CaptureRequest.Builder builder = cameraDevice.createCaptureRequest(
                    CameraDevice.TEMPLATE_PREVIEW);
            if (previewSurface != null) {
                builder.addTarget(previewSurface);
            }
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            if (oisSupported) {
                builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON);
            }
            if (afSupported) {
                builder.set(CaptureRequest.CONTROL_AF_MODE, afMode);
            } else if (fixedInfinityFocus) {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF);
                builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, 0f);
            }
            // 持續預覽請求（不帶 trigger，讓 3A 持續運作）
            captureSession.setRepeatingRequest(builder.build(),
                    new CameraCaptureSession.CaptureCallback() {
                        // 預覽回呼：記錄 AE 曝光值並在對焦/曝光收斂後觸發拍照。
                        @Override
                        public void onCaptureCompleted(CameraCaptureSession session,
                                                       CaptureRequest request,
                                                       android.hardware.camera2.TotalCaptureResult result) {
                            if (!running || captureTriggered) return;
                            // 記錄目前 AE 收斂的曝光值，拍 still 時換算高速快門 ISO
                            Long exp = result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
                            Integer iso = result.get(CaptureResult.SENSOR_SENSITIVITY);
                            if (exp != null && exp > 0) lastAeExposureNs = exp;
                            if (iso != null && iso > 0) lastAeIso = iso;
                            if (isFocusAndExposureReady(result)) {
                                Log.d("OceanSeg", "auto capture AF/AE ready, shoot");
                                if (cameraHandler != null) {
                                    cameraHandler.removeCallbacks(focusTimeoutRunnable);
                                }
                                sendStillCapture();
                            }
                        }
                    }, cameraHandler);
            // 另外送一次性的 AF/AE 觸發請求，啟動對焦與測光收斂
            CaptureRequest.Builder trigger = cameraDevice.createCaptureRequest(
                    CameraDevice.TEMPLATE_PREVIEW);
            if (previewSurface != null) {
                trigger.addTarget(previewSurface);
            }
            trigger.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            if (oisSupported) {
                trigger.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON);
            }
            if (afSupported) {
                trigger.set(CaptureRequest.CONTROL_AF_MODE, afMode);
                trigger.set(CaptureRequest.CONTROL_AF_TRIGGER,
                        CaptureRequest.CONTROL_AF_TRIGGER_START);
            } else if (fixedInfinityFocus) {
                trigger.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF);
                trigger.set(CaptureRequest.LENS_FOCUS_DISTANCE, 0f);
            }
            trigger.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START);
            captureSession.capture(trigger.build(), null, cameraHandler);
            if (cameraHandler != null) {
                cameraHandler.removeCallbacks(focusTimeoutRunnable);
                cameraHandler.postDelayed(focusTimeoutRunnable, 1800);
            }
        } catch (Exception e) {
            fail("預覽設定失敗：" + e.getMessage());
        }
    }

    // 檢查相機回報的 AF/AE 狀態是否已收斂
    private boolean isFocusAndExposureReady(android.hardware.camera2.TotalCaptureResult result) {
        boolean afOk = !afSupported;
        if (afSupported) {
            Integer af = result.get(CaptureResult.CONTROL_AF_STATE);
            if (af != null) {
                afOk = af == CaptureRequest.CONTROL_AF_STATE_FOCUSED_LOCKED
                        || af == CaptureRequest.CONTROL_AF_STATE_PASSIVE_FOCUSED;
            }
        }
        Integer ae = result.get(CaptureResult.CONTROL_AE_STATE);
        boolean aeOk;
        if (ae == null) {
            aeOk = true;
        } else {
            aeOk = ae == CaptureRequest.CONTROL_AE_STATE_CONVERGED
                    || ae == CaptureRequest.CONTROL_AE_STATE_LOCKED;
        }
        return afOk && aeOk;
    }

    // 送出 JPEG still capture，完成後依間隔安排下一次
    private void sendStillCapture() {
        if (!running || captureTriggered || captureSession == null || imageReader == null) return;
        captureTriggered = true;
        try {
            final CaptureRequest.Builder builder = cameraDevice.createCaptureRequest(
                    CameraDevice.TEMPLATE_STILL_CAPTURE);
            builder.addTarget(imageReader.getSurface());
            builder.set(CaptureRequest.JPEG_ORIENTATION, computeJpegOrientation());
            if (oisSupported) {
                builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON);
            }
            if (targetExposureNs > 0 && lastAeExposureNs > 0 && lastAeIso > 0) {
                // 依 AE 曝光量等價換算：曝光時間縮短幾倍，ISO 就放大幾倍，避免過暗
                long targetNs = Math.max(targetExposureNs, minExposureNs);
                double factor = (double) lastAeExposureNs / (double) targetNs;
                long wantedIso = Math.round(lastAeIso * factor);
                int iso = (int) Math.max(minIso, Math.min(maxIso, wantedIso));
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF);
                builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, targetNs);
                builder.set(CaptureRequest.SENSOR_SENSITIVITY, iso);
                Log.d("OceanSeg", "auto capture shutter=" + targetNs + "ns iso=" + iso
                        + " (ae=" + lastAeExposureNs + "ns iso=" + lastAeIso
                        + " fixedFocus=" + fixedInfinityFocus + " ois=" + oisSupported + ")");
            } else {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            }
            if (afSupported) {
                builder.set(CaptureRequest.CONTROL_AF_MODE, afMode);
            } else if (fixedInfinityFocus) {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF);
                builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, 0f);
            }
            captureSession.capture(builder.build(), new CameraCaptureSession.CaptureCallback() {
                // 拍照請求完成後安排下一張自動拍照。
                @Override
                public void onCaptureCompleted(CameraCaptureSession session,
                                               CaptureRequest request,
                                               android.hardware.camera2.TotalCaptureResult result) {
                    if (running && cameraHandler != null) {
                        if (nextCaptureRunnable != null) {
                            cameraHandler.removeCallbacks(nextCaptureRunnable);
                        }
                        nextCaptureRunnable = new Runnable() {
                            // 安排下一張自動拍照的延遲任務。
                            @Override
                            public void run() {
                                if (running) {
                                    startPreviewAndCapture();
                                }
                            }
                        };
                        cameraHandler.postDelayed(nextCaptureRunnable, intervalMs);
                    }
                }
            }, cameraHandler);
        } catch (Exception e) {
            fail("拍照失敗：" + e.getMessage());
        }
    }

    // 依感測器方向與目前螢幕方向計算 JPEG 旋轉角度，並一律輸出橫向照片（寬 > 高）
    private int computeJpegOrientation() {
        int degrees = 0;
        try {
            WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            int rotation = wm != null ? wm.getDefaultDisplay().getRotation() : Surface.ROTATION_0;
            if (rotation == Surface.ROTATION_90) degrees = 90;
            else if (rotation == Surface.ROTATION_180) degrees = 180;
            else if (rotation == Surface.ROTATION_270) degrees = 270;
        } catch (Exception ignored) {
        }
        int orientation = (sensorOrientation - degrees + 360) % 360;
        // 旋轉 90/270 會讓照片變成直向；改成對應的 0/180 保持橫向
        if (orientation == 90) orientation = 0;
        else if (orientation == 270) orientation = 180;
        return orientation;
    }

    // 停止拍照並關閉所有相機資源
    public void stop() {
        running = false;
        captureTriggered = false;
        if (cameraHandler != null) {
            cameraHandler.removeCallbacksAndMessages(null);
            if (nextCaptureRunnable != null) {
                cameraHandler.removeCallbacks(nextCaptureRunnable);
            }
        }
        nextCaptureRunnable = null;
        try {
            if (captureSession != null) captureSession.close();
        } catch (Exception ignored) {
        }
        captureSession = null;
        try {
            if (cameraDevice != null) cameraDevice.close();
        } catch (Exception ignored) {
        }
        cameraDevice = null;
        if (cameraHandler != null) {
            cameraHandler.removeCallbacks(focusTimeoutRunnable);
        }
        try {
            if (imageReader != null) imageReader.close();
        } catch (Exception ignored) {
        }
        imageReader = null;
        try {
            if (previewReader != null) previewReader.close();
        } catch (Exception ignored) {
        }
        previewReader = null;
        previewSurface = null;
        if (cameraThread != null) {
            cameraThread.quitSafely();
            cameraThread = null;
        }
        cameraHandler = null;
    }

    // 在主執行緒安全地通知錯誤並停止拍照。
    private void fail(final String message) {
        stop();
        mainHandler.post(new Runnable() {
            // 切回主執行緒回報錯誤訊息。
            @Override
            public void run() {
                callback.onError(message);
            }
        });
    }
}
