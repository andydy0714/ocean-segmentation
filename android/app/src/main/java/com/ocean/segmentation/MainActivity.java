package com.ocean.segmentation;

import android.Manifest;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.viewpager2.widget.ViewPager2;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    static {
        System.loadLibrary("yolo_obb_jni");
    }

    private static native boolean nativeInit(AssetManager mgr);
    private static native float nativeGate(Bitmap bitmap);
    private static native String nativeDetect(Bitmap bitmap);

    // 分類器輸出的「有物件」機率低於此值就視為純海
    private static final float GATE_OCEAN_THRESHOLD = 0.01f;
    private static final int REQ_CAMERA = 2;
    private static final int REQ_LOCAL_NETWORK = 3;

    private TextView status;
    private ViewPager2 previewPager;
    private ImagePagerAdapter previewAdapter;
    private LinearLayout topBar;
    private Button pickButton;
    private FrameLayout autoButton;
    private Button stockCaptureButton;
    private TextView autoLabel;
    private View autoPause;
    private ProgressBar autoProgress;
    private TextView hintText;
    private AlertDialog stockPermissionDialog;
    private TextView stockAccStatusView;
    private TextView stockFilesStatusView;

    // 主頁歷史圖片（prev_image），新的在最左邊
    private final List<File> history = new ArrayList<>();

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private PhotoStorageGateway photoStorage;
    private AutoCaptureManager captureManager;
    private boolean capturing = false;

    // 建立主畫面：標題列、預覽滑動區、底部按鈕區與事件監聽。
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        photoStorage = new PhotoStorageGateway(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        // 頂部右側：辨識結果與設定圖示按鈕
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        View topSpacer = new View(this);
        topBar.addView(topSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

        // 拍照圖庫（自動拍照原圖），放在辨識結果左邊
        View captureGalleryBtn = makeIconButton("拍照圖庫", R.drawable.ic_camera,
                new View.OnClickListener() {
                    // 開啟拍照圖庫（自動拍照原圖）。
                    @Override
                    public void onClick(View v) {
                        if (!capturing) {
                            Intent intent = new Intent(MainActivity.this, GalleryActivity.class);
                            intent.putExtra(GalleryActivity.EXTRA_AUTO_CAPTURE, true);
                            startActivity(intent);
                        }
                    }
                });
        topBar.addView(captureGalleryBtn);

        View galleryBtn = makeIconButton("辨識結果", R.drawable.ic_gallery,
                new View.OnClickListener() {
                    // 開啟辨識結果圖庫。
                    @Override
                    public void onClick(View v) {
                        if (!capturing) {
                            startActivity(new Intent(MainActivity.this, GalleryActivity.class));
                        }
                    }
                });
        LinearLayout.LayoutParams galleryLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        galleryLp.leftMargin = dp(4);
        topBar.addView(galleryBtn, galleryLp);

        View settingsBtn = makeIconButton("設定", R.drawable.ic_settings,
                new View.OnClickListener() {
                    // 開啟設定頁。
                    @Override
                    public void onClick(View v) {
                        if (!capturing) {
                            startActivity(new Intent(MainActivity.this, SettingsActivity.class));
                        }
                    }
                });
        LinearLayout.LayoutParams settingsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        settingsLp.leftMargin = dp(4);
        topBar.addView(settingsBtn, settingsLp);

        status = new TextView(this);
        status.setTextSize(13);
        status.setText("載入模型中...");
        status.setPadding(0, dp(4), 0, dp(4));

        // 主預覽區：ViewPager2 左右滑動切換歷史圖片，每頁可直接縮放、拖曳
        previewPager = new ViewPager2(this);
        previewPager.setOrientation(ViewPager2.ORIENTATION_HORIZONTAL);
        previewPager.setOffscreenPageLimit(1);
        previewPager.setBackgroundColor(0xFFF5F5F5);
        previewAdapter = new ImagePagerAdapter(this, 0xFFF5F5F5);
        previewPager.setAdapter(previewAdapter);
        // 左右滑動切換圖片時，上方耗時訊息同步換成該張圖片對應的耗時
        previewPager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            // 滑動預覽頁時同步更新上方耗時文字。
            @Override
            public void onPageSelected(int position) {
                updateTimingForPosition(position);
            }
        });

        // 底部白色按鈕框：上方置中顯示流程提示小字，下方為選擇圖片與自動拍照按鈕
        LinearLayout bottomWrap = new LinearLayout(this);
        bottomWrap.setOrientation(LinearLayout.VERTICAL);
        bottomWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        bottomWrap.setBackgroundColor(Color.WHITE);
        bottomWrap.setPadding(0, dp(6), 0, dp(10));

        hintText = new TextView(this);
        hintText.setTextSize(12);
        hintText.setTextColor(0xFF888888);
        hintText.setGravity(Gravity.CENTER);
        hintText.setPadding(dp(12), 0, dp(12), dp(4));
        bottomWrap.addView(hintText, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout bottomRow = new LinearLayout(this);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setGravity(Gravity.CENTER);

        // 兩個按鈕共用相同的白底圆角外框樣式與寬高
        android.graphics.drawable.GradientDrawable pillBg =
                new android.graphics.drawable.GradientDrawable();
        pillBg.setColor(0xFFFFFFFF);
        pillBg.setCornerRadius(dp(22));
        pillBg.setStroke(Math.max(1, dp(1)), 0xFFDDDDDD);

        pickButton = new Button(this);
        pickButton.setText("選擇圖片");
        pickButton.setTextSize(14);
        pickButton.setTextColor(0xFF222222);
        pickButton.setAllCaps(false);
        pickButton.setBackground(pillBg);
        pickButton.setPadding(dp(16), 0, dp(16), 0);
        pickButton.setMinWidth(0);
        pickButton.setMinimumWidth(0);
        pickButton.setMinHeight(0);
        pickButton.setMinimumHeight(0);
        pickButton.setHapticFeedbackEnabled(true);
        pickButton.setStateListAnimator(null);
        pickButton.setElevation(0f);
        pickButton.setTranslationZ(0f);
        bottomRow.addView(pickButton, new LinearLayout.LayoutParams(dp(112), dp(44)));

        autoButton = new FrameLayout(this);
        autoButton.setBackground(pillBg.getConstantState() != null
                ? pillBg.getConstantState().newDrawable().mutate() : pillBg);
        autoButton.setClickable(true);
        autoButton.setFocusable(true);
        autoButton.setHapticFeedbackEnabled(true);
        autoButton.setStateListAnimator(null);
        autoButton.setElevation(0f);
        autoButton.setTranslationZ(0f);
        autoLabel = new TextView(this);
        autoLabel.setText("自動拍照");
        autoLabel.setTextSize(14);
        autoLabel.setTextColor(0xFF222222);
        autoLabel.setGravity(Gravity.CENTER);
        autoButton.addView(autoLabel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        autoProgress = new ProgressBar(this, null, android.R.attr.progressBarStyle);
        autoProgress.setIndeterminate(true);
        FrameLayout.LayoutParams progLp = new FrameLayout.LayoutParams(dp(32), dp(32),
                Gravity.CENTER);
        autoButton.addView(autoProgress, progLp);
        autoProgress.setVisibility(View.GONE);
        autoPause = new PauseIconView(this, 0xFF009688);
        FrameLayout.LayoutParams pauseLp = new FrameLayout.LayoutParams(dp(18), dp(18),
                Gravity.CENTER);
        autoButton.addView(autoPause, pauseLp);
        autoPause.setVisibility(View.GONE);
        LinearLayout.LayoutParams autoLp = new LinearLayout.LayoutParams(dp(112), dp(44));
        autoLp.leftMargin = dp(6);
        bottomRow.addView(autoButton, autoLp);

        // 相機拍照按鈕（右邊）：操作 Samsung 原廠相機 50MP「更多」→「專業」後定時按快門
        stockCaptureButton = new Button(this);
        stockCaptureButton.setText("相機拍照");
        stockCaptureButton.setTextSize(14);
        stockCaptureButton.setTextColor(0xFF222222);
        stockCaptureButton.setAllCaps(false);
        stockCaptureButton.setBackground(pillBg.getConstantState() != null
                ? pillBg.getConstantState().newDrawable().mutate() : pillBg);
        stockCaptureButton.setPadding(dp(8), 0, dp(8), 0);
        stockCaptureButton.setMinWidth(0);
        stockCaptureButton.setMinimumWidth(0);
        stockCaptureButton.setMinHeight(0);
        stockCaptureButton.setMinimumHeight(0);
        stockCaptureButton.setHapticFeedbackEnabled(true);
        stockCaptureButton.setStateListAnimator(null);
        stockCaptureButton.setElevation(0f);
        stockCaptureButton.setTranslationZ(0f);
        LinearLayout.LayoutParams stockLp = new LinearLayout.LayoutParams(dp(112), dp(44));
        stockLp.leftMargin = dp(6);
        bottomRow.addView(stockCaptureButton, stockLp);
        bottomWrap.addView(bottomRow);

        FrameLayout imageContainer = new FrameLayout(this);
        imageContainer.addView(previewPager, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(topBar);
        root.addView(status);
        root.addView(imageContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(bottomWrap);
        setContentView(root);
        UiUtil.applySystemBarPadding(root, 24);

        boolean ok = nativeInit(getAssets());
        status.setText(ok ? "模型已載入" : "模型載入失敗");
        hintText.setText(ok ? "預覽區可雙指縮放，左右滑動可切換歷史結果" : "模型載入失敗");

        // 選擇圖片：使用 Samsung 相簿（MediaStore）
        pickButton.setOnClickListener(new View.OnClickListener() {
            // 選擇圖片按鈕：停止相機拍照並開啟選圖器。
            @Override
            public void onClick(View v) {
                lightHaptic(v);
                if (CaptureConfig.isRunning(MainActivity.this)) stopStockCapture();
                if (capturing) return;
                openImagePicker();
            }
        });

        // 自動拍照按鈕：按一下開始，再按一下結束
        autoButton.setOnClickListener(new View.OnClickListener() {
            // 自動拍照按鈕：切換開始/停止。
            @Override
            public void onClick(View v) {
                lightHaptic(v);
                if (CaptureConfig.isRunning(MainActivity.this)) stopStockCapture();
                if (capturing) {
                    stopAutoCapture();
                } else {
                    startAutoCaptureWithPermission();
                }
            }
        });

        // 相機拍照按鈕：權限不足先顯示權限頁；權限齊全按一下開始、再按一下停止
        stockCaptureButton.setOnClickListener(new View.OnClickListener() {
            // 相機拍照按鈕：權限不足顯示提示，否則切換開始/停止。
            @Override
            public void onClick(View v) {
                lightHaptic(v);
                if (CaptureConfig.isRunning(MainActivity.this)) {
                    stopStockCapture();
                    return;
                }
                if (!hasStockCapturePermissions()) {
                    showStockPermissionDialog();
                    return;
                }
                startStockCapture();
            }
        });

        reloadHistory(true);

        // Android 17 起連線到區域網路（SITL/地面站）需要 ACCESS_LOCAL_NETWORK 執行期權限
        if (Build.VERSION.SDK_INT >= 37
                && checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_LOCAL_NETWORK},
                    REQ_LOCAL_NETWORK);
        }
    }

    // 開啟圖片選擇器：優先用 Samsung 相簿（MediaStore），沒有才退回文件選擇器
    private void openImagePicker() {
        Intent pick = new Intent(Intent.ACTION_PICK,
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
        pick.setType("image/*");
        pick.setPackage("com.sec.android.gallery3d");
        if (pick.resolveActivity(getPackageManager()) == null) {
            pick.setPackage(null);
        }
        if (pick.resolveActivity(getPackageManager()) != null) {
            startActivityForResult(pick, 1);
        } else {
            Intent fallback = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            fallback.addCategory(Intent.CATEGORY_OPENABLE);
            fallback.setType("image/*");
            startActivityForResult(fallback, 1);
        }
    }

    // 將 dp 單位轉換為目前螢幕密度的像素值。
    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // 按鈕輕震動回饋（使用較輕的 CLOCK_TICK）
    private void lightHaptic(View v) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
        }
    }

    // 右上角圖示＋文字按鈕
    private View makeIconButton(String label, int iconRes, View.OnClickListener listener) {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        column.setPadding(dp(8), dp(2), dp(8), dp(2));

        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        int size = dp(26);
        column.addView(icon, new LinearLayout.LayoutParams(size, size));

        TextView text = new TextView(this);
        text.setText(label);
        text.setTextSize(11);
        text.setTextColor(0xFF333333);
        text.setGravity(Gravity.CENTER);
        column.addView(text, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        column.setOnClickListener(listener);
        column.setContentDescription(label);
        return column;
    }

    // 螢幕設定變更時更新版面狀態。
    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
    }

    // 回到主頁時更新相機拍照按鈕與權限對話框狀態。
    @Override
    protected void onResume() {
        super.onResume();
        updateStockCaptureButton();
        updateStockPermissionDialog();
    }

    // ---------- 相機拍照（原廠相機 50MP 專業模式自動化） ----------

    // 檢查 CaptureAccessibilityService 是否已在系統無障礙設定啟用。
    private boolean isStockAccessibilityEnabled() {
        try {
            AccessibilityManager am = (AccessibilityManager)
                    getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am == null) return false;
            List<AccessibilityServiceInfo> list = am.getEnabledAccessibilityServiceList(
                    AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
            if (list == null) return false;
            String pkg = getPackageName();
            for (AccessibilityServiceInfo info : list) {
                if (info.getResolveInfo() != null && info.getResolveInfo().serviceInfo != null) {
                    if (pkg.equals(info.getResolveInfo().serviceInfo.packageName)
                            && info.getResolveInfo().serviceInfo.name.endsWith(
                            ".CaptureAccessibilityService")) {
                        return true;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    // 檢查相機拍照所需兩項權限（無障礙服務與所有檔案存取權）。
    private boolean hasStockCapturePermissions() {
        return isStockAccessibilityEnabled() && photoStorage.hasAllFilesPermission();
    }

    // 依執行狀態更新相機拍照按鈕文字（相機拍照/停止相機拍照）。
    private void updateStockCaptureButton() {
        if (stockCaptureButton == null) return;
        boolean running = CaptureConfig.isRunning(this);
        stockCaptureButton.setText(running ? "停止相機拍照" : "相機拍照");
    }

    // 顯示相機拍照權限提示對話框與兩個快捷設定按鈕。
    private void showStockPermissionDialog() {
        if (stockPermissionDialog != null && stockPermissionDialog.isShowing()) {
            updateStockPermissionDialog();
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        box.setPadding(pad, pad, pad, pad);

        stockAccStatusView = new TextView(this);
        stockAccStatusView.setTextSize(15);
        stockAccStatusView.setTextColor(0xFF222222);
        box.addView(stockAccStatusView);

        Button accBtn = new Button(this);
        accBtn.setText("開啟無障礙服務設定");
        accBtn.setAllCaps(false);
        accBtn.setOnClickListener(new View.OnClickListener() {
            // 開啟系統無障礙服務設定。
            @Override
            public void onClick(View v) {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            }
        });
        box.addView(accBtn);

        stockFilesStatusView = new TextView(this);
        stockFilesStatusView.setTextSize(15);
        stockFilesStatusView.setTextColor(0xFF222222);
        stockFilesStatusView.setPadding(0, dp(16), 0, 0);
        box.addView(stockFilesStatusView);

        Button filesBtn = new Button(this);
        filesBtn.setText("開啟所有檔案存取權設定");
        filesBtn.setAllCaps(false);
        filesBtn.setOnClickListener(new View.OnClickListener() {
            // 開啟本 App 的所有檔案存取權設定。
            @Override
            public void onClick(View v) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    try {
                        startActivity(new Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + getPackageName())));
                    } catch (Exception e) {
                        startActivity(new Intent(
                                Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                    }
                }
            }
        });
        box.addView(filesBtn);

        TextView tip = new TextView(this);
        tip.setText("只需要以上兩項權限；都開啟後再按一次「相機拍照」。");
        tip.setTextSize(13);
        tip.setTextColor(0xFF666666);
        tip.setPadding(0, dp(16), 0, 0);
        box.addView(tip);

        refreshStockPermissionStatus();
        stockPermissionDialog = new AlertDialog.Builder(this)
                .setTitle("相機拍照需要權限")
                .setView(box)
                .setPositiveButton("關閉", null)
                .create();
        stockPermissionDialog.show();
    }

    // 重新整理權限對話框中兩項權限的勾叉狀態。
    private void refreshStockPermissionStatus() {
        if (stockAccStatusView == null || stockFilesStatusView == null) return;
        boolean acc = isStockAccessibilityEnabled();
        boolean files = photoStorage.hasAllFilesPermission();
        stockAccStatusView.setText("無障礙服務：" + (acc ? "✅ 已開啟" : "❌ 未開啟"));
        stockFilesStatusView.setText("所有檔案存取權：" + (files ? "✅ 已開啟" : "❌ 未開啟"));
    }

    // 權限對話框顯示期間重新檢查，權限齊全時自動關閉。
    private void updateStockPermissionDialog() {
        if (stockPermissionDialog == null || !stockPermissionDialog.isShowing()) return;
        refreshStockPermissionStatus();
        if (hasStockCapturePermissions()) {
            stockPermissionDialog.dismiss();
            stockPermissionDialog = null;
            hintText.setText("權限已完成，請按「相機拍照」開始");
        }
    }

    // 啟動無障礙服務的相機拍照動作並開啟 Samsung 原廠相機。
    private void startStockCapture() {
        CaptureAccessibilityService service = CaptureAccessibilityService.getInstance();
        if (service != null) {
            // 服務已在執行時直接同步呼叫，避免 startService 非同步造成按鈕狀態落後
            service.startCapture();
        } else {
            Intent svc = new Intent(this, CaptureAccessibilityService.class);
            svc.setAction(CaptureAccessibilityService.ACTION_START);
            startService(svc);
        }
        if (!launchSamsungCamera()) {
            hintText.setText("無法開啟 Samsung 原廠相機");
            stopStockCapture();
            return;
        }
        hintText.setText("相機拍照中...（返回此頁再按一次可停止）");
        updateStockCaptureButton();
        // 若服務尚未連線，稍後再刷新一次按鈕狀態
        mainHandler.postDelayed(this::updateStockCaptureButton, 300L);
    }

    // 傳送停止指令給無障礙服務並更新按鈕與提示文字。
    private void stopStockCapture() {
        CaptureAccessibilityService service = CaptureAccessibilityService.getInstance();
        if (service != null) {
            // 服務已在執行時直接同步停止並立即關閉相機，不留下任何延遲工作
            service.stopCapture("手動停止");
        } else {
            Intent svc = new Intent(this, CaptureAccessibilityService.class);
            svc.setAction(CaptureAccessibilityService.ACTION_STOP);
            startService(svc);
        }
        hintText.setText("已停止相機拍照");
        updateStockCaptureButton();
        // 若透過 startService 通知既有服務，稍後再同步一次按鈕文字
        mainHandler.postDelayed(this::updateStockCaptureButton, 300L);
    }

    // 開啟 Samsung 原廠相機，失敗時記錄錯誤。
    private boolean launchSamsungCamera() {
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage(CaptureConfig.CAMERA_PKG);
            if (launch == null) {
                launch = new Intent();
                launch.setComponent(new android.content.ComponentName(
                        CaptureConfig.CAMERA_PKG, CaptureConfig.CAMERA_CLASS));
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(launch);
            return true;
        } catch (Exception e) {
            SessionLog.log(this, "launchSamsungCamera failed: " + e);
            return false;
        }
    }

    // 主頁離開前景時停止前景自動拍照並釋放相機。
    @Override
    protected void onStop() {
        super.onStop();
        // 離開前景時停止自動拍照並釋放相機
        if (capturing) {
            stopAutoCapture();
        }
    }

    // 釋放自動拍照管理器與主執行緒回呼。
    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (captureManager != null) {
            captureManager.stop();
            captureManager = null;
        }
        mainHandler.removeCallbacksAndMessages(null);
    }

    // 手動選圖後的辨識流程
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != 1 || resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        try {
            // 自動辨識關閉：不進推論流程，直接把選擇的原圖（縮成預覽尺寸）加入預覽區
            if (!ResultStore.isAutoRecognize(this)) {
                ExifData exif = readExifData(uri);
                Bitmap original = decodeSampled(uri, 1600);
                original = applyOrientation(original, exif.orientation);
                if (original == null) {
                    status.setText("無法解碼圖片");
                    return;
                }
                try {
                    ResultStore.savePrevOriginal(this, original);
                } catch (Exception saveError) {
                    status.setText("儲存原圖失敗：" + saveError.getMessage());
                    return;
                }
                reloadHistory(true);
                return;
            }
            long t0 = SystemClock.elapsedRealtime();
            ExifData exif = readExifData(uri);
            long tExif = SystemClock.elapsedRealtime();
            Bitmap gateBitmap = null;
            String gateSource = "exif-thumb";
            if (exif.thumbnail != null && exif.thumbnail.length > 0) {
                Bitmap thumb = decodeThumbnail(exif.thumbnail);
                if (thumb != null) {
                    gateBitmap = applyOrientation(thumb, exif.orientation);
                }
            }
            if (gateBitmap == null) {
                gateSource = "full-decode";
                gateBitmap = decodeSampled(uri, 224);
                gateBitmap = applyOrientation(gateBitmap, exif.orientation);
            }
            long tGateDecode = SystemClock.elapsedRealtime();
            float objectProb = nativeGate(gateBitmap);
            long t1 = SystemClock.elapsedRealtime();
            String rawAuth = uri.getAuthority();
            String authShort = rawAuth == null ? "?"
                    : (rawAuth.contains("media") ? "media"
                    : (rawAuth.contains("externalstorage") ? "ext" : rawAuth));
            Log.i("OceanSeg", "gate auth=" + authShort + " source=" + gateSource
                    + " exif=" + (tExif - t0)
                    + "ms(open=" + exif.openMs + ",read=" + exif.readMs + ") decode="
                    + (tGateDecode - tExif) + "ms classify=" + (t1 - tGateDecode)
                    + "ms p=" + objectProb);

            if (objectProb >= 0f && objectProb < GATE_OCEAN_THRESHOLD) {
                String timing = "耗時:篩選共" + (t1 - t0) + "ms(解碼" + (tGateDecode - t0)
                        + "+分類" + (t1 - tGateDecode) + "),全部" + (t1 - t0) + "ms,0個物件";
                status.setText(timing);
                // 純海沒通過篩選也把圖片加入預覽區（不畫框，保留篩選耗時）
                try {
                    Bitmap preview = decodeSampled(uri, 1600);
                    preview = applyOrientation(preview, exif.orientation);
                    if (preview != null) {
                        ResultStore.savePrevOriginal(this, preview, timing);
                        reloadHistory(true);
                    }
                } catch (Exception ignoredPreview) {
                }
                return;
            }

            Bitmap fullBitmap = decodeSampled(uri, 1280);
            fullBitmap = applyOrientation(fullBitmap, exif.orientation);
            long t2 = SystemClock.elapsedRealtime();
            String json = nativeDetect(fullBitmap);
            long t3 = SystemClock.elapsedRealtime();

            Bitmap overlay = drawOverlay(fullBitmap, json);
            int count = countObjects(json);
            long t4 = SystemClock.elapsedRealtime();
            Log.i("OceanSeg", "full decode=" + (t2 - t1) + "ms infer=" + (t3 - t2)
                    + "ms draw=" + (t4 - t3) + "ms total=" + (t4 - t0)
                    + "ms objects=" + count);
            String timing = "耗時:篩選共" + (t1 - t0) + "ms(解碼" + (tGateDecode - t0)
                    + "+分類" + (t1 - tGateDecode) + "),推論共" + (t3 - t1)
                    + "ms(解碼" + (t2 - t1) + "ms+推論" + (t3 - t2) + "ms),畫框"
                    + (t4 - t3) + "ms,全部" + (t4 - t0) + "ms," + count + "個物件";
            status.setText(timing);
            saveAndShowResult(overlay, json, count, timing);
        } catch (Exception e) {
            status.setText("錯誤：" + e.getMessage());
        }
    }

    // 把辨識結果存進 prev_image（歷史滑動區）並寫入耗時訊息，有開自動儲存再存 seg_image
    private void saveAndShowResult(Bitmap overlay, String json, int count, String timing) {
        File prevFile = null;
        try {
            prevFile = ResultStore.savePrevResult(this, overlay, json);
        } catch (Exception ignored) {
        }
        String display = timing;
        if (count > 0 && ResultStore.isAutoSave(this)) {
            try {
                ResultStore.saveResult(this, overlay, json);
                display = timing + "，已儲存";
            } catch (Exception saveError) {
                display = timing + "，儲存失敗";
            }
        }
        status.setText(display);
        if (prevFile != null) {
            ResultStore.saveTiming(prevFile, display);
        }
        reloadHistory(true);
    }

    // 依目前頁面位置更新上方耗時文字（滑動時同步對應）
    private void updateTimingForPosition(int position) {
        if (status == null) return;
        if (position >= 0 && position < history.size()) {
            String timing = ResultStore.readTiming(history.get(position));
            status.setText(timing != null ? timing : "無耗時資訊");
        }
    }

    // 自動拍照權限與啟動流程
    private void startAutoCaptureWithPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && checkSelfPermission(Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
            return;
        }
        beginAutoCapture();
    }

    // 處理相機權限請求結果：允許後開始自動拍照，拒絕則顯示提示。
    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAMERA) {
            if (grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                beginAutoCapture();
            } else {
                hintText.setText("需要相機權限才能自動拍照");
            }
        } else if (requestCode == REQ_LOCAL_NETWORK) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            SessionLog.log(this, "ACCESS_LOCAL_NETWORK granted=" + granted);
        }
    }

    // 開始 Camera2 自動拍照並更新按鈕與進度顯示。
    private void beginAutoCapture() {
        if (capturing) return;
        capturing = true;
        topBar.setAlpha(0.3f);
        topBar.setEnabled(false);
        for (int i = 0; i < topBar.getChildCount(); i++) {
            topBar.getChildAt(i).setEnabled(false);
        }
        pickButton.setEnabled(false);
        pickButton.setAlpha(0.3f);
        stockCaptureButton.setEnabled(false);
        stockCaptureButton.setAlpha(0.3f);
        autoLabel.setVisibility(View.GONE);
        autoPause.setVisibility(View.VISIBLE);
        autoProgress.setVisibility(View.VISIBLE);
        hintText.setText("自動拍照中...（再按一下結束）");

        captureManager = new AutoCaptureManager(this, new AutoCaptureManager.Callback() {
            // 收到自動拍照的 JPEG 後進行辨識流程。
            @Override
            public void onPhoto(byte[] jpeg) {
                processCapturedJpeg(jpeg);
            }

            // 自動拍照發生錯誤時停止拍照並顯示訊息。
            @Override
            public void onError(String message) {
                stopAutoCapture();
                hintText.setText("自動拍照錯誤：" + message);
            }
        });
        captureManager.start();
    }

    // 停止自動拍照並恢復按鈕狀態
    private void stopAutoCapture() {
        mainHandler.removeCallbacksAndMessages(null);
        if (captureManager != null) {
            captureManager.stop();
            captureManager = null;
        }
        if (!capturing) return;
        capturing = false;
        topBar.setAlpha(1f);
        topBar.setEnabled(true);
        for (int i = 0; i < topBar.getChildCount(); i++) {
            topBar.getChildAt(i).setEnabled(true);
        }
        pickButton.setEnabled(true);
        pickButton.setAlpha(1f);
        stockCaptureButton.setEnabled(true);
        stockCaptureButton.setAlpha(1f);
        autoLabel.setVisibility(View.VISIBLE);
        autoPause.setVisibility(View.GONE);
        autoProgress.setVisibility(View.GONE);
        hintText.setText("已停止自動拍照");
    }

    // 相機拍到的 JPEG bytes：走篩選→完整推論→畫框→存入 prev_image
    private void processCapturedJpeg(byte[] jpeg) {
        if (!capturing) return;
        try {
            long t0 = SystemClock.elapsedRealtime();
            int orientation = ExifInterface.ORIENTATION_NORMAL;
            try (ByteArrayInputStream bais = new ByteArrayInputStream(jpeg)) {
                ExifInterface exif = new ExifInterface(bais);
                orientation = exif.getAttributeInt(
                        ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            } catch (Exception ignored) {
            }
            // 自動辨識關閉：不推論，直接把自動拍照原圖（縮成預覽尺寸）加入預覽區
            if (!ResultStore.isAutoRecognize(this)) {
                Bitmap original = decodeJpegBytes(jpeg, 1600);
                original = applyOrientation(original, orientation);
                if (original == null) return;
                try {
                    ResultStore.savePrevOriginal(this, original);
                } catch (Exception ignored) {
                }
                hintText.setText("自動拍照中...（再按一下結束）");
                reloadHistory(true);
                return;
            }
            long tExif = SystemClock.elapsedRealtime();
            Bitmap gateBitmap = decodeJpegBytes(jpeg, 224);
            gateBitmap = applyOrientation(gateBitmap, orientation);
            if (gateBitmap == null) return;
            long tGateDecode = SystemClock.elapsedRealtime();
            float objectProb = nativeGate(gateBitmap);
            long t1 = SystemClock.elapsedRealtime();
            if (objectProb >= 0f && objectProb < GATE_OCEAN_THRESHOLD) {
                String timing = "耗時:篩選共" + (t1 - t0) + "ms(解碼" + (tGateDecode - t0)
                        + "+分類" + (t1 - tGateDecode) + "),全部" + (t1 - t0) + "ms,0個物件";
                status.setText(timing);
                hintText.setText("自動拍照中...（再按一下結束）");
                // 純海沒通過篩選也把圖片加入預覽區（不畫框，保留篩選耗時）
                try {
                    Bitmap preview = decodeJpegBytes(jpeg, 1600);
                    preview = applyOrientation(preview, orientation);
                    if (preview != null) {
                        ResultStore.savePrevOriginal(this, preview, timing);
                        reloadHistory(true);
                    }
                } catch (Exception ignoredPreview) {
                }
                return;
            }
            Bitmap fullBitmap = decodeJpegBytes(jpeg, 1280);
            fullBitmap = applyOrientation(fullBitmap, orientation);
            long t2 = SystemClock.elapsedRealtime();
            String json = nativeDetect(fullBitmap);
            long t3 = SystemClock.elapsedRealtime();
            Bitmap overlay = drawOverlay(fullBitmap, json);
            int count = countObjects(json);
            long t4 = SystemClock.elapsedRealtime();
            String timing = "耗時:篩選共" + (t1 - t0) + "ms(解碼" + (tGateDecode - t0)
                    + "+分類" + (t1 - tGateDecode) + "),推論共" + (t3 - t1)
                    + "ms(解碼" + (t2 - t1) + "ms+推論" + (t3 - t2) + "ms),畫框"
                    + (t4 - t3) + "ms,全部" + (t4 - t0) + "ms," + count + "個物件";
            status.setText(timing);
            hintText.setText("自動拍照中...（再按一下結束）");
            saveAndShowResult(overlay, json, count, timing);
        } catch (Exception e) {
            hintText.setText("自動拍照辨識錯誤：" + e.getMessage());
        }
    }

    // 由記憶體 JPEG bytes 解出指定長邊大小的 Bitmap
    private Bitmap decodeJpegBytes(byte[] data, int targetLongSide) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        int longSide = Math.max(bounds.outWidth, bounds.outHeight);
        int sample = Math.max(1, longSide / targetLongSide);
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
    }

    // 重新載入 prev_image 歷史清單；showNewest = true 顯示最新一張
    private void reloadHistory(boolean showNewest) {
        history.clear();
        history.addAll(ResultStore.listPrevImages(this));
        List<String> paths = new ArrayList<>();
        for (File f : history) paths.add(f.getAbsolutePath());
        previewAdapter.setPaths(paths);
        previewAdapter.notifyDataSetChanged();
        if (history.isEmpty()) return;
        if (showNewest) {
            previewPager.setCurrentItem(0, false);
        }
        int pos = previewPager.getCurrentItem();
        if (pos < 0 || pos >= history.size()) pos = 0;
        updateTimingForPosition(pos);
    }

    // 自動拍照狀態圖示：兩條細直杠（顏色與預設進度圈一致）
    private static class PauseIconView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        // 建立暫停圖示檢視。
        PauseIconView(Context context, int color) {
            super(context);
            paint.setColor(color);
            paint.setStyle(Paint.Style.FILL);
        }

        // 繪製兩條垂直的暫停圖示線條。
        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float barW = Math.max(2f, w * 0.14f);
            float barH = h * 0.6f;
            float gap = w * 0.22f;
            float left = (w - (barW * 2f + gap)) / 2f;
            float top = (h - barH) / 2f;
            float radius = barW / 2f;
            canvas.drawRoundRect(new RectF(left, top, left + barW, top + barH),
                    radius, radius, paint);
            float secondLeft = left + barW + gap;
            canvas.drawRoundRect(new RectF(secondLeft, top, secondLeft + barW, top + barH),
                    radius, radius, paint);
        }
    }

    // 解析偵測結果 JSON 計算物件數量。
    private int countObjects(String json) {
        try {
            JSONArray objects = new JSONObject(json).optJSONArray("objects");
            return objects == null ? 0 : objects.length();
        } catch (Exception e) {
            return 0;
        }
    }

    // 依物件類別名稱回傳對應的標框顏色。
    private int colorFor(String name) {
        switch (name) {
            case "fish": return Color.parseColor("#D4FFD4");
            case "boat": return Color.parseColor("#FFFFD4");
            case "net":  return Color.parseColor("#FFD4D4");
            default:     return Color.parseColor("#00FF00");
        }
    }

    // 在圖片上繪製旋轉物件框與類別標籤。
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

    private static class ExifData {
        int orientation = ExifInterface.ORIENTATION_NORMAL;
        byte[] thumbnail;
        long openMs = 0;
        long readMs = 0;
    }

    // 從位元組陣列讀取 16 位元整數（可選大小端）。
    private static int readU16(byte[] b, int off, boolean little) {
        int b0 = b[off] & 0xFF;
        int b1 = b[off + 1] & 0xFF;
        return little ? (b0 | (b1 << 8)) : ((b0 << 8) | b1);
    }

    // 從位元組陣列讀取 32 位元整數（可選大小端）。
    private static int readU32(byte[] b, int off, boolean little) {
        long b0 = b[off] & 0xFFL;
        long b1 = b[off + 1] & 0xFFL;
        long b2 = b[off + 2] & 0xFFL;
        long b3 = b[off + 3] & 0xFFL;
        long v = little ? (b0 | (b1 << 8) | (b2 << 16) | (b3 << 24))
                : ((b0 << 24) | (b1 << 16) | (b2 << 8) | b3);
        return v > Integer.MAX_VALUE ? -1 : (int) v;
    }

    private static class ParsedIfd {
        int orientation = 1;
        int thumbRel = -1;
        int thumbLen = 0;
        int nextRel = 0;
    }

    // 從 TIFF 區段解析單一 IFD 的 tag（只需要 Orientation 與 IFD1 縮圖位置/長度）
    private ParsedIfd parseIfd(byte[] buf, int tiffStart, int tiffEnd,
                               int ifdAbs, boolean little) {
        ParsedIfd r = new ParsedIfd();
        if (ifdAbs < tiffStart || ifdAbs + 2 > tiffEnd) return r;
        int count = readU16(buf, ifdAbs, little);
        int pos = ifdAbs + 2;
        for (int k = 0; k < count; k++, pos += 12) {
            if (pos + 12 > tiffEnd) break;
            int tag = readU16(buf, pos, little);
            int type = readU16(buf, pos + 2, little);
            int valPos = pos + 8;
            if (tag == 0x0112 && type == 3) {
                r.orientation = readU16(buf, valPos, little);
            } else if (tag == 0x0201 && type == 4) {
                r.thumbRel = readU32(buf, valPos, little);
            } else if (tag == 0x0202 && type == 4) {
                r.thumbLen = readU32(buf, valPos, little);
            }
        }
        int nextPos = ifdAbs + 2 + count * 12;
        if (nextPos + 4 <= tiffEnd) {
            r.nextRel = readU32(buf, nextPos, little);
        }
        return r;
    }

    // 解析 APP1 Exif 裡面的 TIFF 結構：IFD0 取 Orientation，IFD1 取縮圖 bytes
    private void parseExifTiff(byte[] buf, int tiffStart, int tiffEnd, ExifData data) {
        if (tiffStart + 8 > tiffEnd) return;
        boolean little;
        if (buf[tiffStart] == 'I' && buf[tiffStart + 1] == 'I') {
            little = true;
        } else if (buf[tiffStart] == 'M' && buf[tiffStart + 1] == 'M') {
            little = false;
        } else {
            return;
        }
        if (readU16(buf, tiffStart + 2, little) != 42) return;
        int rel0 = readU32(buf, tiffStart + 4, little);
        if (rel0 <= 0) return;

        ParsedIfd ifd0 = parseIfd(buf, tiffStart, tiffEnd, tiffStart + rel0, little);
        if (ifd0.orientation >= 1 && ifd0.orientation <= 8) {
            data.orientation = ifd0.orientation;
        }
        if (ifd0.nextRel > 0) {
            ParsedIfd ifd1 = parseIfd(buf, tiffStart, tiffEnd, tiffStart + ifd0.nextRel, little);
            if (ifd1.thumbRel >= 0 && ifd1.thumbLen > 4) {
                long ts = (long) tiffStart + ifd1.thumbRel;
                long te = ts + ifd1.thumbLen;
                if (ts >= tiffStart && te <= tiffEnd
                        && (buf[(int) ts] & 0xFF) == 0xFF
                        && (buf[(int) ts + 1] & 0xFF) == 0xD8) {
                    data.thumbnail = Arrays.copyOfRange(buf, (int) ts, (int) te);
                }
            }
        }
    }

    // 解內嵌縮圖：先讀尺寸，用 inSampleSize 直接把 512px 縮圖解成約 256px，
    // 後續由 JNI 縮到 224 的成本會小很多（不需要在 Java 再做一次 createScaledBitmap）
    private Bitmap decodeThumbnail(byte[] thumbBytes) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(thumbBytes, 0, thumbBytes.length, bounds);
        int longSide = Math.max(bounds.outWidth, bounds.outHeight);
        int sample = 1;
        if (longSide > 0) {
            sample = Math.max(1, longSide / 256);
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap bmp = BitmapFactory.decodeByteArray(thumbBytes, 0, thumbBytes.length, opts);
        if (bmp == null) return null;
        // 直接縮成約 224 長邊，讓 JNI preprocess 幾乎不用再 resize
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int longNow = Math.max(w, h);
        if (longNow > 232) {
            float scale = 224f / longNow;
            int tw = Math.max(1, Math.round(w * scale));
            int th = Math.max(1, Math.round(h * scale));
            try {
                Bitmap scaled = Bitmap.createScaledBitmap(bmp, tw, th, true);
                if (scaled != bmp) {
                    bmp.recycle();
                    bmp = scaled;
                }
            } catch (Exception ignored) {
            }
        }
        return bmp;
    }

    // 從輸入串流完整讀取指定長度的位元組。
    private static boolean readFully(InputStream in, byte[] buf, int len) throws IOException {
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) return false;
            off += n;
        }
        return true;
    }

    // 從輸入串流跳過指定長度的位元組。
    private static boolean skipFully(InputStream in, int len, byte[] tmp) throws IOException {
        while (len > 0) {
            int want = Math.min(len, tmp.length);
            int n = in.read(tmp, 0, want);
            if (n < 0) return false;
            len -= n;
        }
        return true;
    }

    // 手動串流解析 JPEG 檔頭：只讀到 APP1 Exif 或 SOS，不讀整張圖
    private ExifData readExifData(Uri uri) {
        ExifData data = new ExifData();
        long tStart = SystemClock.elapsedRealtime();
        InputStream rawIn = null;
        try {
            ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "r");
            if (pfd == null) {
                data.openMs = SystemClock.elapsedRealtime() - tStart;
                return data;
            }
            rawIn = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
            data.openMs = SystemClock.elapsedRealtime() - tStart;
            long tRead = SystemClock.elapsedRealtime();
            try (InputStream in = new BufferedInputStream(rawIn, 16 * 1024)) {
                int b0 = in.read();
                int b1 = in.read();
                if (b0 != 0xFF || b1 != 0xD8) return data;
                byte[] lenBuf = new byte[2];
                byte[] skipBuf = new byte[4096];
                while (true) {
                    int c = in.read();
                    if (c < 0) break;
                    if (c != 0xFF) continue;
                    int marker;
                    do {
                        marker = in.read();
                    } while (marker == 0xFF);
                    if (marker < 0) break;
                    if (marker == 0xD9 || marker == 0xDA) break;  // EOI / SOS
                    if (marker == 0xD8 || marker == 0x01
                            || (marker >= 0xD0 && marker <= 0xD7)) {
                        continue;
                    }
                    if (!readFully(in, lenBuf, 2)) break;
                    int len = ((lenBuf[0] & 0xFF) << 8) | (lenBuf[1] & 0xFF);
                    if (len < 2) break;
                    int payloadLen = len - 2;
                    if (marker == 0xE1 && payloadLen >= 6) {
                        byte[] payload = new byte[payloadLen];
                        if (!readFully(in, payload, payloadLen)) break;
                        if (payload[0] == 'E' && payload[1] == 'x'
                                && payload[2] == 'i' && payload[3] == 'f'
                                && payload[4] == 0 && payload[5] == 0) {
                            parseExifTiff(payload, 6, payloadLen, data);
                            break;
                        }
                    } else if (!skipFully(in, payloadLen, skipBuf)) {
                        break;
                    }
                }
            }
            data.readMs = SystemClock.elapsedRealtime() - tRead;
        } catch (Exception ignored) {
            // 非 JPEG 或解析失敗：維持預設 orientation、thumbnail = null
            if (rawIn != null) {
                try {
                    rawIn.close();
                } catch (IOException ignoredClose) {
                }
            }
        }
        return data;
    }

    // 依 EXIF Orientation 旋轉/翻轉 bitmap，讓後續分類、畫框與顯示方向正確
    private Bitmap applyOrientation(Bitmap src, int orientation) {
        if (src == null || orientation == ExifInterface.ORIENTATION_NORMAL
                || orientation == ExifInterface.ORIENTATION_UNDEFINED) {
            return src;
        }
        Matrix m = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                m.setScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_ROTATE_180:
                m.setRotate(180);
                break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                m.setRotate(180);
                m.postScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_TRANSPOSE:
                m.setRotate(90);
                m.postScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_ROTATE_90:
                m.setRotate(90);
                break;
            case ExifInterface.ORIENTATION_TRANSVERSE:
                m.setRotate(-90);
                m.postScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_ROTATE_270:
                m.setRotate(-90);
                break;
            default:
                return src;
        }
        try {
            Bitmap out = Bitmap.createBitmap(
                    src, 0, 0, src.getWidth(), src.getHeight(), m, true);
            if (out != src) {
                src.recycle();
            }
            return out;
        } catch (Exception e) {
            return src;
        }
    }

    // 一次把圖片檔案讀進記憶體，後續讀尺寸與解碼都直接用同一份 bytes
    private byte[] readImageBytes(Uri uri) throws IOException {
        // 優先直接用檔案描述符讀取（通常比 ContentResolver 串流包裝快）
        ParcelFileDescriptor pfd = null;
        try {
            pfd = getContentResolver().openFileDescriptor(uri, "r");
            if (pfd != null) {
                long statSize = pfd.getStatSize();
                try (FileInputStream in = new FileInputStream(pfd.getFileDescriptor())) {
                    if (statSize > 0 && statSize <= 64L * 1024 * 1024) {
                        byte[] data = new byte[(int) statSize];
                        int off = 0;
                        while (off < data.length) {
                            int n = in.read(data, off, data.length - off);
                            if (n < 0) break;
                            off += n;
                        }
                        if (off == data.length) {
                            return data;
                        }
                        // 實際長度與 statSize 不同：把剩下的讀完
                        ByteArrayOutputStream out = new ByteArrayOutputStream(
                                Math.max(4096, off + 64 * 1024));
                        out.write(data, 0, off);
                        byte[] buf = new byte[64 * 1024];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            out.write(buf, 0, n);
                        }
                        return out.toByteArray();
                    }
                    // 不知道檔案大小：預留常見 JPEG 大小，減少擴容複製
                    ByteArrayOutputStream out = new ByteArrayOutputStream(4 * 1024 * 1024);
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        out.write(buf, 0, n);
                    }
                    return out.toByteArray();
                }
            }
        } catch (Exception ignored) {
            // 某些 DocumentProvider 不支援 openFileDescriptor，改用下面串流方式
        } finally {
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (IOException ignored) {
                }
            }
        }

        // 備援：一般 ContentResolver 串流讀取
        try (InputStream in = getContentResolver().openInputStream(uri);
             ByteArrayOutputStream out = new ByteArrayOutputStream(4 * 1024 * 1024)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    // 解碼並直接縮到長邊接近 targetLongSide（用整數 inSampleSize 減少解碼像素）
    private Bitmap decodeSampled(Uri uri, int targetLongSide) throws IOException {
        // 只開一次 PFD：讀完尺寸後 lseek 回開頭再解圖（省掉第二次 provider 開檔）
        try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "r")) {
            if (pfd != null) {
                FileDescriptor fd = pfd.getFileDescriptor();
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeFileDescriptor(fd, null, bounds);
                int longSide = Math.max(bounds.outWidth, bounds.outHeight);
                if (longSide > 0) {
                    int sample = Math.max(1, longSide / targetLongSide);
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = sample;
                    opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                    Os.lseek(fd, 0, OsConstants.SEEK_SET);
                    Bitmap bitmap = BitmapFactory.decodeFileDescriptor(fd, null, opts);
                    if (bitmap != null) return bitmap;
                }
            }
        } catch (Exception ignored) {
            // 某些 provider 的 fd 不支援重複讀取，退回下面重新開 fd 的流程
        }

        // 優先直接用檔案描述符讓 BitmapFactory 讀取（省掉把 3MB JPEG 複製進 Java byte[]）
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "r")) {
                if (pfd != null) {
                    BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(), null, bounds);
                }
            }
            int longSide = Math.max(bounds.outWidth, bounds.outHeight);
            if (longSide > 0) {
                int sample = Math.max(1, longSide / targetLongSide);
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = sample;
                opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "r")) {
                    if (pfd != null) {
                        Bitmap bitmap = BitmapFactory.decodeFileDescriptor(
                                pfd.getFileDescriptor(), null, opts);
                        if (bitmap != null) {
                            return bitmap;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // 某些 DocumentProvider 的 fd 不支援直接解碼，改用記憶體 bytes
        }

        // 備援：讀入記憶體 bytes 後再解碼
        byte[] data = readImageBytes(uri);
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        int longSide = Math.max(bounds.outWidth, bounds.outHeight);
        int sample = Math.max(1, longSide / targetLongSide);

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        return bitmap;
    }
}
