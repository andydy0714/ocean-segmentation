package com.ocean.segmentation;

import android.accessibilityservice.AccessibilityService;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 核心服務：
 * - 每 intervalMs（預設 2 秒）嘗試點一次原廠相機快門，不等待上一張存檔才排下一次
 * - 每次點擊用「時間戳記檔名」追蹤對應的新照片，避免 Samsung 相機延遲寫檔或舊檔晚到造成誤判
 * - 拍照前檢查容量（180GB / 剩餘 5GB，隨機刪舊照片）
 * - 相機真的離開前景或長時間沒有成功照片時，才在冷卻 10 秒後重開相機
 * - 拍照後把 EXIF Orientation 正規化為橫向
 * - 通知列提供「停止自動拍照」；最近使用程式划掉 App 時停止一切並恢復自動旋轉
 */
public class CaptureAccessibilityService extends AccessibilityService {

    public static final String ACTION_START = "com.ocean.autocapture50mp.ACTION_START";
    public static final String ACTION_STOP = "com.ocean.autocapture50mp.ACTION_STOP";
    private static final String CHANNEL_ID = "capture_status";
    private static final int NOTIF_ONGOING_ID = 1001;
    private static final int NOTIF_ERROR_ID = 1002;
    private static final long LOOP_TICK_MS = 200L;
    private static final long POLL_INTERVAL_MS = 400L;

    private static class PendingCapture {
        long clickTime;
        List<File> candidates;
        String stablePath;
        long stableSize = -1;
        String expectedLabel;
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<PendingCapture> pending = new ArrayList<>();
    private ExecutorService worker;
    private boolean connected = false;
    private volatile boolean running = false;
    private int generation = 0;
    private long nextClickAt = 0;
    private long sessionStartAt = 0;
    private long lastSuccessAt = 0;
    private long lastClickAt = 0;
    private long lastLaunchAttempt = 0;
    private long notCameraSince = 0;
    private long lastRotationCheck = 0;
    private long lastPollAt = 0;
    private boolean pollInFlight = false;
    private int clickSeq = 0;
    private final java.util.HashSet<String> consumedPhotoPaths = new java.util.HashSet<>();
    // 專業模式流程：0=需要點「更多」、1=等待並點「專業」、2=已進入專業模式可拍
    private volatile int proStage = 0;
    private long proStageAt = 0;
    private int proRetry = 0;
    // 供 MAVLink 狀態回報使用
    private volatile boolean cameraForeground = false;
    private int wrongFormatCount = 0;
    private PowerManager.WakeLock screenWakeLock;
    private View overlayView;
    private WindowManager overlayWindowManager;
    private boolean overlayMissingLogged = false;
    private UsbSerialBridge usbSerialBridge;
    // Python MAVLink / 飛控 controller 回呼 Java 外殼
    private final MavlinkEvents mavlinkEvents = new MavlinkEvents() {
        @Override
        public void onCaptureStart(final String reason) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    SessionLog.log(CaptureAccessibilityService.this,
                            "MAVLink/FC start command: " + reason);
                    startCaptureFromTrigger(reason);
                }
            });
        }

        @Override
        public void onCaptureStop(final String reason) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    SessionLog.log(CaptureAccessibilityService.this,
                            "MAVLink/FC stop command: " + reason);
                    stopCapture(reason);
                }
            });
        }
    };
    private final Handler statusHandler = new Handler(Looper.getMainLooper());
    private final Runnable statusPublisher = new Runnable() {
        @Override
        public void run() {
            publishMavlinkStatus();
            ensureOverlayIfPermitted();
            statusHandler.postDelayed(this, 500L);
        }
    };

    // 建立 1x1 透明、不可觸控的懸浮視窗；有可見 window 可取得 Android BALS 背景啟動豁免
    private void ensureOverlayIfPermitted() {
        if (overlayView != null) return;
        try {
            if (!Settings.canDrawOverlays(this)) {
                if (!overlayMissingLogged) {
                    overlayMissingLogged = true;
                    SessionLog.log(this,
                            "overlay permission missing (SYSTEM_ALERT_WINDOW)");
                }
                return;
            }
            if (overlayWindowManager == null) {
                overlayWindowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
            }
            if (overlayWindowManager == null) return;
            View view = new View(this);
            view.setBackgroundColor(0x00000000);
            int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    1, 1, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            overlayWindowManager.addView(view, lp);
            overlayView = view;
            SessionLog.log(this, "transparent overlay added for BALS exemption");
        } catch (Exception e) {
            SessionLog.log(this, "add overlay failed: " + e);
        }
    }

    private void removeOverlay() {
        try {
            if (overlayWindowManager != null && overlayView != null) {
                overlayWindowManager.removeView(overlayView);
                SessionLog.log(this, "transparent overlay removed");
            }
        } catch (Exception ignored) {
        }
        overlayView = null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        worker = Executors.newSingleThreadExecutor();
        createNotificationChannel();
        // 真正 MAVLink server 與飛控狀態判定在 Python ocean_app.mavlink_bridge
        PyBridge.startMavlink(this, mavlinkEvents);
        startFcTransports();
        ensureOverlayIfPermitted();
        statusHandler.postDelayed(statusPublisher, 0L);
    }

    // 真飛控連線：USB Host serial（USB OTG）＋ 可選 TCP client（模擬器/SITL 測試）
    private void startFcTransports() {
        try {
            usbSerialBridge = new UsbSerialBridge(this);
            usbSerialBridge.start();
        } catch (Exception e) {
            SessionLog.log(this, "USB serial bridge start failed: " + e);
        }
        String host = null;
        int port = 5760;
        try {
            // 測試/進階設定：files/fc_tcp.txt 放 host:port 或單行 host（預設 port 5760）
            java.io.File cfgFile = new java.io.File(getFilesDir(), "fc_tcp.txt");
            if (cfgFile.isFile()) {
                String content = new String(java.nio.file.Files.readAllBytes(
                        cfgFile.toPath()), java.nio.charset.StandardCharsets.UTF_8).trim();
                String firstLine = content.split("\\r?\\n")[0].trim();
                if (!firstLine.isEmpty()) {
                    if (firstLine.contains(":")) {
                        String[] parts = firstLine.split(":", 2);
                        host = parts[0];
                        port = Integer.parseInt(parts[1]);
                    } else {
                        host = firstLine;
                    }
                }
            }
            android.content.SharedPreferences prefs = getSharedPreferences(
                    "auto_capture_50mp_prefs", MODE_PRIVATE);
            String h = host != null ? "" : prefs.getString("fc_tcp_host", "");
            if (h != null && !h.trim().isEmpty()) {
                host = h.trim();
                String p = prefs.getString("fc_tcp_port", "");
                if (p != null && !p.trim().isEmpty()) {
                    port = Integer.parseInt(p.trim());
                } else if (host.contains(":")) {
                    String[] parts = host.split(":", 2);
                    host = parts[0];
                    port = Integer.parseInt(parts[1]);
                }
            }
            if (host == null && isEmulator()) {
                // Android 模擬器可透過 10.0.2.2 連到 host 的 SITL TCP 5760
                host = "10.0.2.2";
                port = 5760;
            }
        } catch (Exception e) {
            SessionLog.log(this, "FC TCP config parse failed: " + e);
        }
        if (host != null) {
            SessionLog.log(this, "FC TCP client target=" + host + ":" + port);
            PyBridge.startFcTcpClient(host, port);
        }
    }

    private boolean isEmulator() {
        try {
            return Build.FINGERPRINT.startsWith("generic")
                    || Build.FINGERPRINT.contains("emulator")
                    || Build.MODEL.contains("Emulator")
                    || Build.MODEL.contains("Android SDK")
                    || Build.HARDWARE.contains("goldfish")
                    || Build.HARDWARE.contains("ranchu")
                    || Build.PRODUCT.contains("sdk");
        } catch (Exception e) {
            return false;
        }
    }

    private void startCaptureFromTrigger(String reason) {
        if (running) return;
        if (!StorageManager.hasAllFilesPermission(this)) {
            SessionLog.log(this, reason + " aborted: no all-files permission");
            return;
        }
        wakeScreenForCapture();
        SessionLog.log(this, "START triggered by " + reason);
        startCapture();
        // 嘗試直接開啟原廠相機（若 MainActivity 在前台，背景啟動限制通常允許）
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (running && !CameraUiHelper.isCameraForeground(
                        CaptureAccessibilityService.this)) {
                    lastLaunchAttempt = SystemClock.uptimeMillis();
                    launchCamera();
                }
            }
        }, 600L);
    }

    // 把目前狀態交給 Python MAVLink server 回報地面站
    private void publishMavlinkStatus() {
        String err = CaptureConfig.getLastError(this);
        PyBridge.publishMavlinkStatus(running, proStage, cameraForeground,
                CaptureConfig.getCaptureCount(this), !err.isEmpty());
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        connected = true;
        SessionLog.log(this, "AccessibilityService connected");
        if (CaptureConfig.isRunning(this) && !CaptureConfig.isStoppedByUser(this)) {
            if (!running) {
                running = true;
                generation++;
                resetRuntimeState();
            }
            lastLaunchAttempt = SystemClock.uptimeMillis();
            showOngoingNotification("自動拍照中...");
            scheduleLoop(0);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            stopCapture("手動停止");
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(action)) {
            startCapture();
            return START_NOT_STICKY;
        }
        return START_NOT_STICKY;
    }

    private void resetRuntimeState() {
        pending.clear();
        pollInFlight = false;
        nextClickAt = 0;
        notCameraSince = 0;
        lastPollAt = 0;
        clickSeq = 0;
        consumedPhotoPaths.clear();
        proStage = 0;
        proStageAt = SystemClock.uptimeMillis();
        proRetry = 0;
        cameraForeground = false;
        wrongFormatCount = 0;
        sessionStartAt = SystemClock.uptimeMillis();
        lastSuccessAt = sessionStartAt;
    }

    public void startCapture() {
        if (running) return;
        CaptureConfig.setRunning(this, true);
        CaptureConfig.setStoppedByUser(this, false);
        CaptureConfig.setLastError(this, "");
        running = true;
        generation++;
        resetRuntimeState();
        PyBridge.setCaptureRunning(true);
        publishMavlinkStatus();
        lastLaunchAttempt = SystemClock.uptimeMillis();
        SessionLog.log(this, "START capture loop interval="
                + CaptureConfig.getIntervalMs(this) + "ms");
        showOngoingNotification("自動拍照中...");
        if (connected) {
            scheduleLoop(0);
        }
    }

    public void stopCapture(String reason) {
        boolean wasRunning = running;
        running = false;
        generation++;
        pending.clear();
        pollInFlight = false;
        CaptureConfig.setRunning(this, false);
        CaptureConfig.setStoppedByUser(this, true);
        boolean wasCameraForeground = cameraForeground;
        cameraForeground = false;
        PyBridge.setCaptureRunning(false);
        publishMavlinkStatus();
        releaseScreenWakeLock();
        mainHandler.removeCallbacksAndMessages(null);
        cancelOngoingNotification();
        if (wasRunning) {
            SessionLog.log(this, "STOP capture loop reason=" + reason);
        }
        // stop 時把原廠相機關掉（先用 Back 正常離開讓 Pro 參數存檔，再殺背景程序），
        // 下次 start 才會是全新的相機畫面，且不會重置手動設定好的參數。
        closeCameraAndKillBackground(wasCameraForeground || CameraUiHelper.isCameraForeground(this));
    }

    // 先正常按 Back 離開相機（等待約 600ms 讓 Samsung 儲存 Pro 模式參數），再殺掉背景程序
    private void closeCameraAndKillBackground(boolean cameraIsForeground) {
        if (cameraIsForeground) {
            try {
                performGlobalAction(GLOBAL_ACTION_BACK);
            } catch (Exception ignored) {
            }
        }
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (CameraUiHelper.isCameraForeground(CaptureAccessibilityService.this)) {
                    // 可能相機處在模式選單或子畫面，再按一次 Back
                    try {
                        performGlobalAction(GLOBAL_ACTION_BACK);
                    } catch (Exception ignored) {
                    }
                    mainHandler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            killCameraBackground();
                        }
                    }, 600L);
                } else {
                    killCameraBackground();
                }
            }
        }, 600L);
    }

    private void fatalStop(String reason) {
        SessionLog.log(this, "FATAL STOP: " + reason);
        running = false;
        generation++;
        pending.clear();
        pollInFlight = false;
        CaptureConfig.setRunning(this, false);
        CaptureConfig.setStoppedByUser(this, true);
        CaptureConfig.setLastError(this, reason);
        cameraForeground = false;
        PyBridge.setCaptureRunning(false);
        publishMavlinkStatus();
        releaseScreenWakeLock();
        mainHandler.removeCallbacksAndMessages(null);
        cancelOngoingNotification();
        showErrorNotification(reason);
    }

    // 收到開始拍照命令時若螢幕關閉，用 WakeLock 嘗試點亮螢幕（後續由原廠相機保持螢幕常亮）
    @SuppressWarnings("deprecation")
    private void wakeScreenForCapture() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm == null) return;
            if (!pm.isInteractive()) {
                if (screenWakeLock == null) {
                    screenWakeLock = pm.newWakeLock(
                            PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                                    | PowerManager.ACQUIRE_CAUSES_WAKEUP,
                            "OceanSeg:captureScreen");
                    screenWakeLock.setReferenceCounted(false);
                }
                screenWakeLock.acquire(60000L);
                SessionLog.log(this, "wakeScreenForCapture requested");
            }
        } catch (Exception e) {
            SessionLog.log(this, "wakeScreenForCapture failed: " + e);
        }
    }

    private void releaseScreenWakeLock() {
        try {
            if (screenWakeLock != null && screenWakeLock.isHeld()) {
                screenWakeLock.release();
            }
        } catch (Exception ignored) {
        }
    }

    private void scheduleLoop(long delayMs) {
        if (!running) return;
        final int gen = generation;
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (running && gen == generation) {
                    loopStep();
                }
            }
        }, Math.max(0L, delayMs));
    }

    private void loopStep() {
        if (!running) return;
        if (CaptureConfig.isStoppedByUser(this)) {
            running = false;
            return;
        }
        if (!StorageManager.hasAllFilesPermission(this)) {
            fatalStop("缺少「所有檔案存取權」權限");
            return;
        }
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null && !pm.isInteractive()) {
            scheduleLoop(500L);
            return;
        }
        pollPendingCaptures();

        long now = SystemClock.uptimeMillis();
        AccessibilityNodeInfo root;
        try {
            root = getRootInActiveWindow();
        } catch (Exception e) {
            root = null;
        }
        if (root == null) {
            cameraForeground = false;
            scheduleLoop(LOOP_TICK_MS);
            return;
        }
        String pkg = root.getPackageName() != null ? root.getPackageName().toString() : "";
        if (getPackageName().equals(pkg)) {
            // 使用者在看本 App（例如停止頁），暫停動作不搶相機
            cameraForeground = false;
            notCameraSince = 0;
            scheduleLoop(500L);
            return;
        }
        if (!CaptureConfig.CAMERA_PKG.equals(pkg)) {
            cameraForeground = false;
            if (notCameraSince == 0) notCameraSince = now;
            // 頁面不在相機滿 5 秒才重開；先完全關閉/殺掉原廠相機後台再重新開啟
            if (now - notCameraSince >= CaptureConfig.CAMERA_MISSING_CONFIRM_MS
                    && now - lastLaunchAttempt >= CaptureConfig.CAMERA_RESTART_COOLDOWN_MS) {
                lastLaunchAttempt = now;
                notCameraSince = 0;
                SessionLog.log(this, "camera not foreground pkg=" + pkg
                        + " for 5s, kill and relaunch camera");
                restartCameraFresh(false);
            }
            scheduleLoop(500L);
            return;
        }
        cameraForeground = true;
        notCameraSince = 0;

        // 先依序點「更多」→「專業」，進入專業模式後才開始固定按快門
        if (!ensureProMode()) {
            scheduleLoop(400L);
            return;
        }

        // 超過 90 秒完全沒有成功照片才嘗試重新開啟相機（有 10 秒冷卻）
        if (now - lastSuccessAt > CaptureConfig.NO_SUCCESS_RELAUNCH_MS
                && now - lastLaunchAttempt >= CaptureConfig.RETRY_DELAY_MS) {
            lastLaunchAttempt = now;
            lastSuccessAt = now;
            SessionLog.log(this, "no successful photo for "
                    + CaptureConfig.NO_SUCCESS_RELAUNCH_MS + "ms, restart camera fresh");
            restartCameraFresh(true);
            scheduleLoop(1500L);
            return;
        }

        if (now < nextClickAt) {
            scheduleLoop(Math.min(LOOP_TICK_MS, nextClickAt - now));
            return;
        }

        String storageError = PyBridge.storagePrepare(this);
        if (storageError != null) {
            fatalStop(storageError);
            return;
        }
        AccessibilityNodeInfo shutter = CameraUiHelper.findShutterNode(this);
        if (shutter == null) {
            scheduleLoop(LOOP_TICK_MS);
            return;
        }
        boolean clicked = CameraUiHelper.clickShutterNode(this, shutter);
        if (!clicked) {
            SessionLog.log(this, "shutter click failed");
            scheduleLoop(LOOP_TICK_MS);
            return;
        }
        long wallTime = System.currentTimeMillis();
        PendingCapture pc = createPending(wallTime);
        pending.add(pc);
        lastClickAt = now;
        clickSeq++;
        long interval = CaptureConfig.getIntervalMs(this);
        nextClickAt = now + interval;
        SessionLog.log(this, "click #" + clickSeq + " expected=" + pc.expectedLabel
                + " pending=" + pending.size());
        scheduleLoop(Math.min(LOOP_TICK_MS, interval));
    }

    // 依快門時間建立 Samsung 檔名候選（檔名時間可能與點擊時間差 ±1 秒）
    private PendingCapture createPending(long wallTimeMs) {
        PendingCapture pc = new PendingCapture();
        pc.clickTime = SystemClock.uptimeMillis();
        pc.candidates = new ArrayList<>();
        String camDirPath = PyBridge.storageCameraDir();
        if (camDirPath == null) {
            camDirPath = android.os.Environment.getExternalStoragePublicDirectory(
                    android.os.Environment.DIRECTORY_DCIM).getAbsolutePath() + "/Camera";
        }
        File dir = new File(camDirPath);
        SimpleDateFormat fmt = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US);
        pc.expectedLabel = fmt.format(new Date(wallTimeMs));
        // Samsung 快門/存檔可能比點擊時間晚 1~3 秒，放寬檔名時間戳候選範圍
        for (long offset = -3000L; offset <= 3000L; offset += 1000L) {
            String stem = fmt.format(new Date(wallTimeMs + offset));
            for (String ext : new String[]{".jpg", ".jpeg"}) {
                File f = new File(dir, stem + ext);
                // 排除點擊前已存在的舊檔
                if (!f.exists()) {
                    pc.candidates.add(f);
                }
            }
        }
        return pc;
    }

    // 非同步檢查每次點擊對應的候選檔是否已寫入完成（大小連續兩次相同才算完成）
    private void pollPendingCaptures() {
        long now = SystemClock.uptimeMillis();
        if (now - lastPollAt < POLL_INTERVAL_MS) return;
        lastPollAt = now;
        // 先清除超過 20 秒仍沒出現的點擊紀錄（相機忙時可能忽略該次快門）
        Iterator<PendingCapture> it = pending.iterator();
        while (it.hasNext()) {
            PendingCapture pc = it.next();
            if (now - pc.clickTime > CaptureConfig.PENDING_PHOTO_TIMEOUT_MS) {
                SessionLog.log(this, "pending click expired without photo expected="
                        + pc.expectedLabel);
                it.remove();
            }
        }
        if (pollInFlight || worker == null || pending.isEmpty()) return;
        pollInFlight = true;
        final int gen = generation;
        final List<PendingCapture> snapshot = new ArrayList<>(pending);
        final java.util.HashSet<String> consumedSnapshot =
                new java.util.HashSet<>(consumedPhotoPaths);
        worker.execute(new Runnable() {
            @Override
            public void run() {
                PendingCapture foundPc = null;
                File foundFile = null;
                for (PendingCapture pc : snapshot) {
                    for (File f : pc.candidates) {
                        if (consumedSnapshot.contains(f.getAbsolutePath())) continue;
                        if (f.isFile() && f.length() > 300_000L) {
                            foundPc = pc;
                            foundFile = f;
                            break;
                        }
                    }
                    if (foundPc != null) break;
                }
                final PendingCapture resultPc = foundPc;
                final File resultFile = foundFile;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        pollInFlight = false;
                        if (!running || gen != generation) return;
                        if (resultPc == null || resultFile == null) return;
                        long size = resultFile.length();
                        if (resultFile.getAbsolutePath().equals(resultPc.stablePath)
                                && size == resultPc.stableSize) {
                            pending.remove(resultPc);
                            consumedPhotoPaths.add(resultFile.getAbsolutePath());
                            onPhotoSaved(resultPc, resultFile);
                        } else {
                            resultPc.stablePath = resultFile.getAbsolutePath();
                            resultPc.stableSize = size;
                        }
                    }
                });
            }
        });
    }

    private void onPhotoSaved(PendingCapture pc, File file) {
        String path = file.getAbsolutePath();
        int[] wh = PyBridge.storageReadSize(path);
        if (wh == null) wh = new int[]{0, 0};
        if (!PyBridge.storageIs50Mp(wh[0], wh[1])) {
            // 可能點到其他模式（例如影片）或 50MP 設定跑掉：刪掉這張錯誤照片並重新進專業模式
            wrongFormatCount++;
            SessionLog.log(this, "photo not 50MP dims=" + wh[0] + "x" + wh[1]
                    + " wrongCount=" + wrongFormatCount + " labels="
                    + CameraUiHelper.dumpVisibleLabels(this));
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            if (wrongFormatCount >= 3) {
                fatalStop("連續拍到非 50MP 照片（" + wh[0] + "x" + wh[1]
                        + "），請確認原廠相機專業模式已設為 50MP");
                return;
            }
            proStage = 0;
            proStageAt = SystemClock.uptimeMillis();
            proRetry = 0;
            nextClickAt = SystemClock.uptimeMillis() + 1500L;
            return;
        }
        wrongFormatCount = 0;
        // 修正 Samsung 相機可能寫入的直向 EXIF Orientation，讓照片以橫向顯示
        PyBridge.storageNormalizeExif(this, path, CaptureConfig.getUserRotation(this));
        PyBridge.storageRegister(this, path);
        long now = SystemClock.uptimeMillis();
        lastSuccessAt = now;
        long count = CaptureConfig.getCaptureCount(this) + 1L;
        CaptureConfig.setCaptureCount(this, count);
        SessionLog.log(this, "capture OK #" + count + " path=" + path
                + " size=" + file.length() + " dims=" + wh[0] + "x" + wh[1]
                + " elapsed=" + (now - pc.clickTime) + "ms");
        showOngoingNotification("自動拍照中... 已拍 " + count
                + " 張（" + wh[0] + "x" + wh[1] + "）");
    }

    // 自動切到專業模式：先確認是否已在專業模式，否則點「更多」→「專業」並驗證
    private boolean ensureProMode() {
        long now = SystemClock.uptimeMillis();
        if (proStage == 2) {
            // 每次拍前確認還在專業模式；若不小心離開（例如切到其他模式）就重新進入
            if (CameraUiHelper.isProModeActive(this)) return true;
            SessionLog.log(this, "pro mode lost, re-enter; labels="
                    + CameraUiHelper.dumpVisibleLabels(this));
            proStage = 0;
            proStageAt = now;
            proRetry = 0;
            return false;
        }
        if (proStage == 0) {
            if (CameraUiHelper.isProModeActive(this)) {
                proStage = 2;
                proStageAt = now;
                proRetry = 0;
                nextClickAt = now + 500L;
                SessionLog.log(this, "pro mode already active -> ready");
                return false;
            }
            AccessibilityNodeInfo more = CameraUiHelper.findMoreButton(this);
            if (more != null) {
                String desc = CameraUiHelper.describeNode(more);
                if (CameraUiHelper.clickLabeledNode(this, more)) {
                    proStage = 1;
                    proStageAt = now;
                    SessionLog.log(this, "pro mode: clicked 更多 " + desc);
                    return false;
                }
            }
            // 也許已經在模式列表裡
            AccessibilityNodeInfo pro = CameraUiHelper.findProModeNode(this);
            if (pro != null) {
                String desc = CameraUiHelper.describeNode(pro);
                if (CameraUiHelper.clickLabeledNode(this, pro)) {
                    proStage = 3;
                    proStageAt = now;
                    SessionLog.log(this, "pro mode: clicked 專業 directly " + desc);
                    return false;
                }
            }
            if (now - proStageAt > 3000L) {
                proStageAt = now;
                proRetry++;
                SessionLog.log(this, "pro mode: waiting 更多/專業 retry=" + proRetry
                        + " labels=" + CameraUiHelper.dumpVisibleLabels(this));
                if (proRetry > 8) {
                    fatalStop("找不到「更多」或「專業」按鈕，請確認原廠相機介面");
                }
            }
            return false;
        }
        if (proStage == 1) {
            // 點更多後等選單出現，再點「專業」
            if (now - proStageAt < 500L) return false;
            if (CameraUiHelper.isProModeActive(this)) {
                proStage = 2;
                proStageAt = now;
                proRetry = 0;
                nextClickAt = now + 600L;
                SessionLog.log(this, "pro mode: active after 更多 -> ready");
                return false;
            }
            AccessibilityNodeInfo pro = CameraUiHelper.findProModeNode(this);
            if (pro != null) {
                String desc = CameraUiHelper.describeNode(pro);
                if (CameraUiHelper.clickLabeledNode(this, pro)) {
                    proStage = 3;
                    proStageAt = now;
                    SessionLog.log(this, "pro mode: clicked 專業 " + desc);
                    return false;
                }
            }
            if (now - proStageAt > 2500L) {
                proRetry++;
                SessionLog.log(this, "pro mode: 專業 not found, retry 更多=" + proRetry
                        + " labels=" + CameraUiHelper.dumpVisibleLabels(this));
                if (proRetry > 8) {
                    fatalStop("找不到「更多」或「專業」按鈕，請確認原廠相機介面");
                }
                proStage = 0;
                proStageAt = now;
            }
            return false;
        }
        // proStage == 3：點完「專業」後驗證確實進入專業模式（有 ISO/快門/白平衡等手動控制項）
        if (proStage == 3) {
            if (now - proStageAt < 700L) return false;
            if (CameraUiHelper.isProModeActive(this)) {
                proStage = 2;
                proStageAt = now;
                proRetry = 0;
                nextClickAt = now + 800L;
                SessionLog.log(this, "pro mode: verified -> ready");
                return false;
            }
            if (now - proStageAt > 2500L) {
                proRetry++;
                SessionLog.log(this, "pro mode: verify failed retry=" + proRetry
                        + " labels=" + CameraUiHelper.dumpVisibleLabels(this));
                if (proRetry > 8) {
                    fatalStop("無法確認已進入專業模式，請確認原廠相機介面");
                }
                proStage = 0;
                proStageAt = now;
            }
            return false;
        }
        return false;
    }

    // 關掉相機背景程序再重開（只用 killBackgroundProcesses，不用 force-stop 重置相機設定）
    private void restartCameraFresh(boolean cameraWasForeground) {
        cameraForeground = false;
        proStage = 0;
        proStageAt = SystemClock.uptimeMillis();
        proRetry = 0;
        if (cameraWasForeground) {
            try {
                performGlobalAction(GLOBAL_ACTION_BACK);
            } catch (Exception ignored) {
            }
        }
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!running) return;
                killCameraBackground();
                mainHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (running) launchCamera();
                    }
                }, 500L);
            }
        }, cameraWasForeground ? 600L : 100L);
    }

    // 殺掉相機後台程序（不 force-stop，避免重置使用者手動設定好的 Pro 參數）
    private void killCameraBackground() {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                am.killBackgroundProcesses(CaptureConfig.CAMERA_PKG);
                SessionLog.log(this, "killBackgroundProcesses camera requested");
            }
        } catch (Exception e) {
            SessionLog.log(this, "killBackgroundProcesses failed: " + e);
        }
    }

    private void launchCamera() {
        try {
            // 重新開啟相機後需要重新點「更多」→「專業」
            cameraForeground = false;
            proStage = 0;
            proStageAt = SystemClock.uptimeMillis();
            proRetry = 0;
            Intent launch = getPackageManager().getLaunchIntentForPackage(CaptureConfig.CAMERA_PKG);
            if (launch == null) {
                launch = new Intent();
                launch.setComponent(new ComponentName(
                        CaptureConfig.CAMERA_PKG, CaptureConfig.CAMERA_CLASS));
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(launch);
        } catch (Exception e) {
            SessionLog.log(this, "launchCamera failed: " + e);
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "自動拍照狀態", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("顯示自動拍照狀態與停止按鈕");
            nm.createNotificationChannel(channel);
        }
    }

    private boolean canNotify() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        NotificationManager nm = (NotificationManager)
                getSystemService(Context.NOTIFICATION_SERVICE);
        return nm != null && nm.areNotificationsEnabled();
    }

    private void showOngoingNotification(String text) {
        if (!canNotify()) return;
        try {
            Intent openIntent = new Intent(this, MainActivity.class);
            openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent contentIntent = PendingIntent.getActivity(
                    this, 1, openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Intent stopIntent = new Intent(this, CaptureAccessibilityService.class);
            stopIntent.setAction(ACTION_STOP);
            PendingIntent stopPending = PendingIntent.getService(
                    this, 2, stopIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Notification.Action stopAction = new Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                    "停止自動拍照", stopPending).build();

            Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(this, CHANNEL_ID)
                    : new Notification.Builder(this);
            builder.setSmallIcon(android.R.drawable.ic_menu_camera)
                    .setContentTitle("自動拍照 50MP")
                    .setContentText(text)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(contentIntent)
                    .addAction(stopAction);
            NotificationManager nm = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ONGOING_ID, builder.build());
        } catch (Exception e) {
            SessionLog.log(this, "showOngoingNotification failed: " + e);
        }
    }

    private void showErrorNotification(String message) {
        if (!canNotify()) return;
        try {
            Intent openIntent = new Intent(this, MainActivity.class);
            openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent contentIntent = PendingIntent.getActivity(
                    this, 3, openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(this, CHANNEL_ID)
                    : new Notification.Builder(this);
            builder.setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle("自動拍照已停止")
                    .setContentText(message)
                    .setStyle(new Notification.BigTextStyle().bigText(message))
                    .setAutoCancel(true)
                    .setContentIntent(contentIntent);
            NotificationManager nm = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ERROR_ID, builder.build());
        } catch (Exception ignored) {
        }
    }

    private void cancelOngoingNotification() {
        try {
            NotificationManager nm = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ONGOING_ID);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        SessionLog.log(this, "onTaskRemoved -> stop capture but stay ready for MAVLink/FC");
        // 划掉 App 只停止目前拍照，不關閉服務與 MAVLink server，讓之後 command/飛控仍可再喚起
        stopCapture("task removed (stay ready)");
        // 注意：不要呼叫 stopSelf()，AccessibilityService 保持由系統綁定待命
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        if (running) {
            stopCapture("service destroyed");
        }
        generation++;
        statusHandler.removeCallbacks(statusPublisher);
        mainHandler.removeCallbacksAndMessages(null);
        cancelOngoingNotification();
        if (worker != null) {
            worker.shutdownNow();
            worker = null;
        }
        PyBridge.setCaptureRunning(false);
        PyBridge.stopFcTcpClient();
        PyBridge.stopMavlink();
        if (usbSerialBridge != null) {
            usbSerialBridge.stop();
            usbSerialBridge = null;
        }
        releaseScreenWakeLock();
        removeOverlay();
        connected = false;
        super.onDestroy();
    }
}
