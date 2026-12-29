package com.ocean.segmentation;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Camera2拍照設定子頁面：調整拍照間隔與拍照畫素。 */
public class AutoCaptureSettingsActivity extends Activity {

    private static final int[] INTERVAL_VALUES = {1, 5, 10, 30, 60, 300, 600};
    private static final String[] INTERVAL_LABELS = {"1 秒", "5 秒", "10 秒", "30 秒",
            "1 分鐘", "5 分鐘", "10 分鐘"};

    private static final int[] TARGET_MP = {12, 50, 200};
    // 快門選項（ns；0 表示自動快門）
    private static final long[] SHUTTER_VALUES_NS = {0L, 1000000L, 500000L, 250000L, 125000L};
    private static final String[] SHUTTER_LABELS = {"自動", "1/1000 秒", "1/2000 秒",
            "1/4000 秒", "1/8000 秒"};

    private Spinner sizeSpinner;
    private List<Size> sizes = new ArrayList<>();

    // 建立Camera2拍照設定頁（儲存開關、間隔、畫素、快門）。
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFFFFFFF);

        // 頂部：返回箭頭 + 頁面標題緊鄰
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.addView(UiUtil.makeBackArrow(this));
        TextView title = new TextView(this);
        title.setText("Camera2拍照設定");
        title.setTextSize(20);
        title.setTextColor(0xFF222222);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.leftMargin = 8;
        topBar.addView(title, titleLp);
        root.addView(topBar);

        View divider = new View(this);
        divider.setBackgroundColor(0xFFE0E0E0);
        root.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 2));

        // Camera2拍照儲存：開啟後原始拍照 JPEG 存入 auto_capture_image
        LinearLayout saveRow = new LinearLayout(this);
        saveRow.setOrientation(LinearLayout.HORIZONTAL);
        saveRow.setGravity(Gravity.CENTER_VERTICAL);
        saveRow.setPadding(0, 28, 0, 12);
        TextView saveLabel = new TextView(this);
        saveLabel.setText("Camera2拍照儲存");
        saveLabel.setTextSize(17);
        saveLabel.setTextColor(0xFF222222);
        saveRow.addView(saveLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch saveToggle = new Switch(this);
        saveToggle.setChecked(AppPreferences.isAutoCaptureSave(this));
        saveToggle.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            // 切換Camera2拍照是否儲存照片。
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                AppPreferences.setAutoCaptureSave(AutoCaptureSettingsActivity.this, isChecked);
            }
        });
        saveRow.addView(saveToggle);
        root.addView(saveRow);

        TextView saveHint = new TextView(this);
        saveHint.setText("開啟後，Camera2拍照的原始 JPEG 會存到 App 的 auto_capture_image 資料夾"
                + "（主頁「Camera2圖庫」可查看；超過 150GB 會自動刪除最舊原圖）。");
        saveHint.setTextSize(13);
        saveHint.setTextColor(0xFF666666);
        saveHint.setLineSpacing(0f, 1.2f);
        saveHint.setPadding(0, 0, 0, 20);
        root.addView(saveHint);

        View dividerSave = new View(this);
        dividerSave.setBackgroundColor(0xFFE0E0E0);
        root.addView(dividerSave, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 2));

        // 拍照間隔選項
        LinearLayout intervalRow = new LinearLayout(this);
        intervalRow.setOrientation(LinearLayout.HORIZONTAL);
        intervalRow.setGravity(Gravity.CENTER_VERTICAL);
        intervalRow.setPadding(0, 28, 0, 28);
        TextView intervalLabel = new TextView(this);
        intervalLabel.setText("拍照間隔");
        intervalLabel.setTextSize(17);
        intervalLabel.setTextColor(0xFF222222);
        intervalRow.addView(intervalLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Spinner intervalSpinner = new Spinner(this);
        ArrayAdapter<String> intervalAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, INTERVAL_LABELS);
        intervalAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        intervalSpinner.setAdapter(intervalAdapter);
        int currentInterval = AppPreferences.getCaptureInterval(this);
        int selectedIdx = 0;
        for (int i = 0; i < INTERVAL_VALUES.length; i++) {
            if (INTERVAL_VALUES[i] == currentInterval) selectedIdx = i;
        }
        intervalSpinner.setSelection(selectedIdx);
        intervalSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            // 儲存拍照間隔設定。
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                AppPreferences.setCaptureInterval(AutoCaptureSettingsActivity.this,
                        INTERVAL_VALUES[pos]);
            }

            // 維持原拍照間隔。
            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        intervalRow.addView(intervalSpinner);
        root.addView(intervalRow);

        View divider2 = new View(this);
        divider2.setBackgroundColor(0xFFE0E0E0);
        root.addView(divider2, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 2));

        // 拍照畫素選項（依相機支援的 JPEG 尺寸動態填入）
        LinearLayout sizeRow = new LinearLayout(this);
        sizeRow.setOrientation(LinearLayout.HORIZONTAL);
        sizeRow.setGravity(Gravity.CENTER_VERTICAL);
        sizeRow.setPadding(0, 28, 0, 28);
        TextView sizeLabel = new TextView(this);
        sizeLabel.setText("拍照畫素");
        sizeLabel.setTextSize(17);
        sizeLabel.setTextColor(0xFF222222);
        sizeRow.addView(sizeLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sizeSpinner = new Spinner(this);
        sizeRow.addView(sizeSpinner);
        root.addView(sizeRow);

        View divider3 = new View(this);
        divider3.setBackgroundColor(0xFFE0E0E0);
        root.addView(divider3, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 2));

        // 拍照快門選項（高速移動拍照用；預設 1/2000 秒）
        LinearLayout shutterRow = new LinearLayout(this);
        shutterRow.setOrientation(LinearLayout.HORIZONTAL);
        shutterRow.setGravity(Gravity.CENTER_VERTICAL);
        shutterRow.setPadding(0, 28, 0, 28);
        TextView shutterLabel = new TextView(this);
        shutterLabel.setText("拍照快門");
        shutterLabel.setTextSize(17);
        shutterLabel.setTextColor(0xFF222222);
        shutterRow.addView(shutterLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Spinner shutterSpinner = new Spinner(this);
        ArrayAdapter<String> shutterAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, SHUTTER_LABELS);
        shutterAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        shutterSpinner.setAdapter(shutterAdapter);
        long currentShutter = AppPreferences.getCaptureShutterNs(this);
        int shutterIdx = 2;
        for (int i = 0; i < SHUTTER_VALUES_NS.length; i++) {
            if (SHUTTER_VALUES_NS[i] == currentShutter) {
                shutterIdx = i;
                break;
            }
        }
        shutterSpinner.setSelection(shutterIdx);
        shutterSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            // 儲存拍照快門速度設定。
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                AppPreferences.setCaptureShutterNs(AutoCaptureSettingsActivity.this,
                        SHUTTER_VALUES_NS[pos]);
            }

            // 維持原快門速度。
            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        shutterRow.addView(shutterSpinner);
        root.addView(shutterRow);

        // 外層加 ScrollView，避免橫屏小高度時內容被裁切
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(0xFFFFFFFF);
        scroll.addView(root);
        setContentView(scroll);
        UiUtil.applySystemBarPadding(root, 24);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && checkSelfPermission(Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 3);
        } else {
            loadSizes();
        }
    }

    // 相機權限允許後重新載入可用的拍照尺寸清單。
    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 3) {
            loadSizes();
        }
    }

    // 讀取相機支援的 JPEG 尺寸，只保留 12MP / 50MP / 200MP 三個選項（各取最接近的支援尺寸）
    private void loadSizes() {
        List<Size> all = AutoCaptureManager.getSupportedJpegSizes(this);
        sizes = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (int mp : TARGET_MP) {
            Size best = null;
            long bestDiff = Long.MAX_VALUE;
            long target = (long) mp * 1000000L;
            double minPixels = target * 0.75;
            double maxPixels = target * 1.25;
            for (Size s : all) {
                long pixels = (long) s.getWidth() * s.getHeight();
                // 只接受真正接近該畫素的尺寸，不再把 12MP 尺寸硬標成 50MP
                if (pixels < minPixels || pixels > maxPixels) continue;
                long diff = Math.abs(pixels - target);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    best = s;
                }
            }
            if (best != null) {
                boolean dup = false;
                for (Size e : sizes) {
                    if (e.getWidth() == best.getWidth() && e.getHeight() == best.getHeight()) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) {
                    sizes.add(best);
                    double actualMp = best.getWidth() * (double) best.getHeight() / 1000000.0;
                    String mpText = actualMp >= 10
                            ? String.format(Locale.US, "%.0fMP", actualMp)
                            : String.format(Locale.US, "%.1fMP", actualMp);
                    labels.add(mpText + " (" + best.getWidth() + "×" + best.getHeight() + ")");
                }
            }
        }
        if (labels.isEmpty()) {
            labels.add("使用相機預設");
            sizeSpinner.setAdapter(new ArrayAdapter<>(
                    this, android.R.layout.simple_spinner_item, labels));
            return;
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sizeSpinner.setAdapter(adapter);
        int wantW = AppPreferences.getCaptureWidth(this);
        int wantH = AppPreferences.getCaptureHeight(this);
        int selected = 0;
        boolean matched = false;
        for (int i = 0; i < sizes.size(); i++) {
            if (sizes.get(i).getWidth() == wantW && sizes.get(i).getHeight() == wantH) {
                selected = i;
                matched = true;
            }
        }
        if (!matched) {
            // 沒有設定過，或舊設定不在三個選項內：預設選 12MP（最接近者）
            long bestDiff = Long.MAX_VALUE;
            long target = 12L * 1000 * 1000;
            for (int i = 0; i < sizes.size(); i++) {
                long diff = Math.abs((long) sizes.get(i).getWidth()
                        * sizes.get(i).getHeight() - target);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    selected = i;
                }
            }
            AppPreferences.setCaptureSize(this, sizes.get(selected).getWidth(),
                    sizes.get(selected).getHeight());
        }
        sizeSpinner.setSelection(selected);
        sizeSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            // 儲存拍照畫素尺寸設定。
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (pos >= 0 && pos < sizes.size()) {
                    AppPreferences.setCaptureSize(AutoCaptureSettingsActivity.this,
                            sizes.get(pos).getWidth(), sizes.get(pos).getHeight());
                }
            }

            // 維持原拍照尺寸。
            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }
}
