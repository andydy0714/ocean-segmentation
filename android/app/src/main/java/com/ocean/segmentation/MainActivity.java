package com.ocean.segmentation;

import android.Manifest;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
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


import java.io.ByteArrayInputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {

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
        // 清掉舊版本留在 seg_image / prev_image 的 JSON，之後畫框完成也不再寫入 JSON
        ResultStore.cleanupLegacyJson(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        // 頂部右側：辨識結果與設定圖示按鈕
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        View topSpacer = new View(this);
        topBar.addView(topSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

        // 預覽區圖庫（prev_image），放在 Camera2圖庫左邊
        View previewGalleryBtn = makeIconButton("預覽區圖庫", R.drawable.ic_gallery,
                new View.OnClickListener() {
                    // 開啟預覽區圖庫（prev_image）。
                    @Override
                    public void onClick(View v) {
                        if (!capturing) {
                            Intent intent = new Intent(MainActivity.this, GalleryActivity.class);
                            intent.putExtra(GalleryActivity.EXTRA_MODE, GalleryActivity.MODE_PREV);
                            startActivity(intent);
                        }
                    }
                });
        topBar.addView(previewGalleryBtn);

        // Camera2圖庫（Camera2拍照原圖），放在辨識結果左邊
        View captureGalleryBtn = makeIconButton("Camera2圖庫", R.drawable.ic_camera,
                new View.OnClickListener() {
                    // 開啟 Camera2圖庫（Camera2拍照原圖）。
                    @Override
                    public void onClick(View v) {
                        if (!capturing) {
                            Intent intent = new Intent(MainActivity.this, GalleryActivity.class);
                            intent.putExtra(GalleryActivity.EXTRA_MODE, GalleryActivity.MODE_AUTO);
                            startActivity(intent);
                        }
                    }
                });
        LinearLayout.LayoutParams captureLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        captureLp.leftMargin = dp(4);
        topBar.addView(captureGalleryBtn, captureLp);

        View galleryBtn = makeIconButton("辨識結果", R.drawable.ic_gallery,
                new View.OnClickListener() {
                    // 開啟辨識結果圖庫。
                    @Override
                    public void onClick(View v) {
                        if (!capturing) {
                            Intent intent = new Intent(MainActivity.this, GalleryActivity.class);
                            intent.putExtra(GalleryActivity.EXTRA_MODE, GalleryActivity.MODE_SEG);
                            startActivity(intent);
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
        autoLabel.setText("Camera2拍照");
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

        boolean ok = OceanDetector.init(this);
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

        // Android 17 區域網路權限 + 照片 metadata 位置權限（拒絕位置仍可拍照，經緯度留空）
        List<String> neededPermissions = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 37
                && checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK)
                != PackageManager.PERMISSION_GRANTED) {
            neededPermissions.add(Manifest.permission.ACCESS_LOCAL_NETWORK);
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            neededPermissions.add(Manifest.permission.ACCESS_FINE_LOCATION);
            neededPermissions.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        if (!neededPermissions.isEmpty()) {
            requestPermissions(neededPermissions.toArray(new String[0]), REQ_LOCAL_NETWORK);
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

    // 回到主頁時更新相機拍照按鈕與權限對話框狀態，並重新載入背景產生的辨識結果。
    @Override
    protected void onResume() {
        super.onResume();
        updateStockCaptureButton();
        updateStockPermissionDialog();
        reloadHistory(true);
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
            if (!AppPreferences.isAutoRecognize(this)) {
                ImageExifUtils.ExifData exif = ImageExifUtils.readExifData(this, uri);
                Bitmap original = ImageExifUtils.decodeSampled(this, uri, 1600);
                original = ImageExifUtils.applyOrientation(original, exif.orientation);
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
            ImageExifUtils.ExifData exif = ImageExifUtils.readExifData(this, uri);
            long tExif = SystemClock.elapsedRealtime();
            Bitmap gateBitmap = null;
            String gateSource = "exif-thumb";
            if (exif.thumbnail != null && exif.thumbnail.length > 0) {
                Bitmap thumb = ImageExifUtils.decodeThumbnail(exif.thumbnail);
                if (thumb != null) {
                    gateBitmap = ImageExifUtils.applyOrientation(thumb, exif.orientation);
                }
            }
            if (gateBitmap == null) {
                gateSource = "full-decode";
                gateBitmap = ImageExifUtils.decodeSampled(this, uri, 224);
                gateBitmap = ImageExifUtils.applyOrientation(gateBitmap, exif.orientation);
            }
            long tGateDecode = SystemClock.elapsedRealtime();
            float objectProb = OceanDetector.gate(gateBitmap);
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

            float gateThreshold = RecognitionPipeline.getGateOceanThreshold(this);
            if (objectProb >= 0f && objectProb < gateThreshold) {
                String timing = "耗時:篩選共" + (t1 - t0) + "ms(解碼" + (tGateDecode - t0)
                        + "+分類" + (t1 - tGateDecode) + "),全部" + (t1 - t0) + "ms,0個物件";
                status.setText(timing);
                // 純海沒通過篩選也把圖片加入預覽區（不畫框，保留篩選耗時）
                try {
                    Bitmap preview = ImageExifUtils.decodeSampled(this, uri, 1600);
                    preview = ImageExifUtils.applyOrientation(preview, exif.orientation);
                    if (preview != null) {
                        ResultStore.savePrevOriginal(this, preview, timing);
                        reloadHistory(true);
                    }
                } catch (Exception ignoredPreview) {
                }
                return;
            }

            // 解碼長邊 1920：50MP(8160×6120) 會以 inSampleSize=4 解成 2040×1530 畫框，
            // 模型輸入仍由 JNI letterbox 至 1280×1280，模型本身不變
            Bitmap fullBitmap = ImageExifUtils.decodeSampled(
                    this, uri, RecognitionPipeline.FULL_DECODE_TARGET);
            fullBitmap = ImageExifUtils.applyOrientation(fullBitmap, exif.orientation);
            long t2 = SystemClock.elapsedRealtime();
            String json = OceanDetector.detect(fullBitmap);
            long t3 = SystemClock.elapsedRealtime();

            Bitmap overlay = OverlayRenderer.drawOverlay(fullBitmap, json);
            int outW = fullBitmap.getWidth();
            int outH = fullBitmap.getHeight();
            fullBitmap.recycle();
            int count = OverlayRenderer.countObjects(json);
            long t4 = SystemClock.elapsedRealtime();
            Log.i("OceanSeg", "full decode=" + (t2 - t1) + "ms infer=" + (t3 - t2)
                    + "ms draw=" + (t4 - t3) + "ms total=" + (t4 - t0)
                    + "ms objects=" + count + " size=" + outW + "x" + outH);
            String timing = "耗時:篩選共" + (t1 - t0) + "ms(解碼" + (tGateDecode - t0)
                    + "+分類" + (t1 - tGateDecode) + "),推論共" + (t3 - t1)
                    + "ms(解碼" + (t2 - t1) + "ms+推論" + (t3 - t2) + "ms),畫框"
                    + (t4 - t3) + "ms,全部" + (t4 - t0) + "ms," + count + "個物件";
            status.setText(timing);
            PhotoMetadata metadata = PhotoMetadata.fromUri(this, uri);
            saveAndShowResult(overlay, count, timing, metadata);
        } catch (Exception e) {
            status.setText("錯誤：" + e.getMessage());
        }
    }

    // 把辨識結果存進 prev_image（歷史滑動區）並寫入耗時訊息，有開自動儲存再存 seg_image；
    // 共用 RecognitionPipeline：畫框後不保存 JSON，開啟自動上傳時嘗試上傳本次新結果圖與拍照 metadata
    private void saveAndShowResult(Bitmap overlay, int count, String timing,
                                   PhotoMetadata metadata) {
        RecognitionPipeline.SaveOutcome outcome =
                RecognitionPipeline.saveRecognitionResult(this, overlay, count, timing, metadata);
        status.setText(outcome.display);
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
                hintText.setText("需要相機權限才能Camera2拍照");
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
        hintText.setText("Camera2拍照中...（再按一下結束）");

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
                hintText.setText("Camera2拍照錯誤：" + message);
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
        hintText.setText("已停止Camera2拍照");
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
            if (!AppPreferences.isAutoRecognize(this)) {
                Bitmap original = ImageExifUtils.decodeJpegBytes(jpeg, 1600);
                original = ImageExifUtils.applyOrientation(original, orientation);
                if (original == null) return;
                try {
                    ResultStore.savePrevOriginal(this, original);
                } catch (Exception ignored) {
                }
                hintText.setText("Camera2拍照中...（再按一下結束）");
                reloadHistory(true);
                return;
            }
            long tExif = SystemClock.elapsedRealtime();
            Bitmap gateBitmap = ImageExifUtils.decodeJpegBytes(jpeg, 224);
            gateBitmap = ImageExifUtils.applyOrientation(gateBitmap, orientation);
            if (gateBitmap == null) return;
            long tGateDecode = SystemClock.elapsedRealtime();
            float objectProb = OceanDetector.gate(gateBitmap);
            long t1 = SystemClock.elapsedRealtime();
            float gateThreshold = RecognitionPipeline.getGateOceanThreshold(this);
            if (objectProb >= 0f && objectProb < gateThreshold) {
                String timing = "耗時:篩選共" + (t1 - t0) + "ms(解碼" + (tGateDecode - t0)
                        + "+分類" + (t1 - tGateDecode) + "),全部" + (t1 - t0) + "ms,0個物件";
                status.setText(timing);
                hintText.setText("Camera2拍照中...（再按一下結束）");
                // 純海沒通過篩選也把圖片加入預覽區（不畫框，保留篩選耗時）
                try {
                    Bitmap preview = ImageExifUtils.decodeJpegBytes(jpeg, 1600);
                    preview = ImageExifUtils.applyOrientation(preview, orientation);
                    if (preview != null) {
                        ResultStore.savePrevOriginal(this, preview, timing);
                        reloadHistory(true);
                    }
                } catch (Exception ignoredPreview) {
                }
                return;
            }
            // 解碼長邊 1920：50MP 自動拍照 JPEG 畫框輸出約 2040×1530
            Bitmap fullBitmap = ImageExifUtils.decodeJpegBytes(
                    jpeg, RecognitionPipeline.FULL_DECODE_TARGET);
            fullBitmap = ImageExifUtils.applyOrientation(fullBitmap, orientation);
            long t2 = SystemClock.elapsedRealtime();
            String json = OceanDetector.detect(fullBitmap);
            long t3 = SystemClock.elapsedRealtime();
            Bitmap overlay = OverlayRenderer.drawOverlay(fullBitmap, json);
            fullBitmap.recycle();
            int count = OverlayRenderer.countObjects(json);
            long t4 = SystemClock.elapsedRealtime();
            String timing = "耗時:篩選共" + (t1 - t0) + "ms(解碼" + (tGateDecode - t0)
                    + "+分類" + (t1 - tGateDecode) + "),推論共" + (t3 - t1)
                    + "ms(解碼" + (t2 - t1) + "ms+推論" + (t3 - t2) + "ms),畫框"
                    + (t4 - t3) + "ms,全部" + (t4 - t0) + "ms," + count + "個物件";
            status.setText(timing);
            hintText.setText("Camera2拍照中...（再按一下結束）");
            PhotoMetadata metadata = PhotoMetadata.fromJpegBytes(this, jpeg);
            saveAndShowResult(overlay, count, timing, metadata);
        } catch (Exception e) {
            hintText.setText("Camera2拍照辨識錯誤：" + e.getMessage());
        }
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
}
