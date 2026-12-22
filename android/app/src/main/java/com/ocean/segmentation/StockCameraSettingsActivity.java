package com.ocean.segmentation;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

/** 相機拍照設定子頁面：設定原廠相機 50MP 專業模式自動按快門的間隔。 */
public class StockCameraSettingsActivity extends Activity {

    private static final long[] INTERVAL_VALUES_MS = {
            1000L, 2000L, 3000L, 5000L, 10000L, 30000L, 60000L
    };
    private static final String[] INTERVAL_LABELS = {
            "1 秒", "2 秒", "3 秒", "5 秒", "10 秒", "30 秒", "60 秒"
    };
    // 解鎖電機後延遲多久自動開始拍照（armed 即開始計時，不要求高度）
    private static final long[] TAKEOFF_DELAY_VALUES_MS = {
            1000L, 10000L, 60000L, 300000L, 600000L, 1200000L, 1800000L
    };
    private static final String[] TAKEOFF_DELAY_LABELS = {
            "1 秒", "10 秒", "1 分鐘", "5 分鐘", "10 分鐘", "20 分鐘", "30 分鐘"
    };

    // 建立相機拍照設定頁（拍照間隔與起飛延遲）。
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFFFFFFF);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.addView(UiUtil.makeBackArrow(this));

        TextView title = new TextView(this);
        title.setText("相機拍照設定");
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

        // 拍照間隔選項：1/2/3/5/10/30/60 秒
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 36, 0, 20);
        TextView label = new TextView(this);
        label.setText("拍照間隔");
        label.setTextSize(17);
        label.setTextColor(0xFF222222);
        row.addView(label, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, INTERVAL_LABELS);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        long current = CaptureConfig.getIntervalMs(this);
        int selected = 1;
        for (int i = 0; i < INTERVAL_VALUES_MS.length; i++) {
            if (INTERVAL_VALUES_MS[i] == current) {
                selected = i;
                break;
            }
        }
        spinner.setSelection(selected);
        final boolean[] binding = new boolean[]{true};
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            // 儲存相機拍照間隔設定。
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (!binding[0] && pos >= 0 && pos < INTERVAL_VALUES_MS.length) {
                    CaptureConfig.setIntervalMs(StockCameraSettingsActivity.this,
                            INTERVAL_VALUES_MS[pos]);
                }
            }

            // 維持原相機拍照間隔。
            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        binding[0] = false;
        row.addView(spinner);
        root.addView(row);

        View divider2 = new View(this);
        divider2.setBackgroundColor(0xFFE0E0E0);
        root.addView(divider2, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 2));

        // 解鎖電機之後多久開始拍照（飛控 armed=true 就開始計時，不要求高度）
        LinearLayout takeoffRow = new LinearLayout(this);
        takeoffRow.setOrientation(LinearLayout.HORIZONTAL);
        takeoffRow.setGravity(Gravity.CENTER_VERTICAL);
        takeoffRow.setPadding(0, 36, 0, 20);
        TextView takeoffLabel = new TextView(this);
        takeoffLabel.setText("解鎖電機之後多久開始拍照");
        takeoffLabel.setTextSize(17);
        takeoffLabel.setTextColor(0xFF222222);
        takeoffRow.addView(takeoffLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Spinner takeoffSpinner = new Spinner(this);
        ArrayAdapter<String> takeoffAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, TAKEOFF_DELAY_LABELS);
        takeoffAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        takeoffSpinner.setAdapter(takeoffAdapter);
        long currentTakeoffDelay = CaptureConfig.getTakeoffAutoStartDelayMs(this);
        int takeoffSelected = 0;
        for (int i = 0; i < TAKEOFF_DELAY_VALUES_MS.length; i++) {
            if (TAKEOFF_DELAY_VALUES_MS[i] == currentTakeoffDelay) {
                takeoffSelected = i;
                break;
            }
        }
        takeoffSpinner.setSelection(takeoffSelected);
        final boolean[] takeoffBinding = new boolean[]{true};
        takeoffSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            // 儲存解鎖電機後延遲開始拍照設定。
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (!takeoffBinding[0] && pos >= 0 && pos < TAKEOFF_DELAY_VALUES_MS.length) {
                    CaptureConfig.setTakeoffAutoStartDelayMs(StockCameraSettingsActivity.this,
                            TAKEOFF_DELAY_VALUES_MS[pos]);
                }
            }

            // 維持原解鎖後延遲設定。
            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        takeoffBinding[0] = false;
        takeoffRow.addView(takeoffSpinner);
        root.addView(takeoffRow);

        TextView hint = new TextView(this);
        hint.setText("拍照間隔：用於「相機拍照」：Samsung 原廠相機 50MP 專業模式的定時按快門間隔。"
                + "50MP 處理較慢時，相機忙碌的點擊可能被忽略。\n"
                + "解鎖電機之後多久開始拍照：飛控回報 armed=true（解鎖電機）就開始計時，"
                + "延遲多久後自動開始拍照，不要求高度達 1m。"
                + "實際飛過（高度曾達 1m）後降到 <=0.5m，或上鎖（armed=false）持續 1 秒，會自動停止。");
        hint.setTextSize(13);
        hint.setTextColor(0xFF666666);
        hint.setLineSpacing(0f, 1.2f);
        root.addView(hint);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(0xFFFFFFFF);
        scroll.addView(root);
        setContentView(scroll);
        UiUtil.applySystemBarPadding(root, 24);
    }
}
