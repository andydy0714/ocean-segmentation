package com.ocean.segmentation;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 設定頁面：模型設定、自動辨識設定、Camera2拍照設定與相機拍照設定入口。 */
public class SettingsActivity extends Activity {

    // 建立設定首頁，列出自動辨識、Camera2拍照與相機拍照設定入口。
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFFFFFFF);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        // 返回箭頭與頁面標題緊鄰
        topBar.addView(UiUtil.makeBackArrow(this));

        TextView title = new TextView(this);
        title.setText("設定");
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

        // 模型設定（第一個）：分類模型門檻與辨識模型五類別門檻
        root.addView(makeSettingRow("模型設定", ModelSettingsActivity.class));

        View dividerModel = new View(this);
        dividerModel.setBackgroundColor(0xFFE0E0E0);
        root.addView(dividerModel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 2));

        // 自動辨識設定（上）
        root.addView(makeSettingRow("自動辨識設定", AutoRecognizeSettingsActivity.class));

        View divider2 = new View(this);
        divider2.setBackgroundColor(0xFFE0E0E0);
        root.addView(divider2, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 2));

        // Camera2拍照設定
        root.addView(makeSettingRow("Camera2拍照設定", AutoCaptureSettingsActivity.class));

        View divider3 = new View(this);
        divider3.setBackgroundColor(0xFFE0E0E0);
        root.addView(divider3, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 2));

        // 相機拍照設定（原廠相機 50MP 專業模式按快門間隔）
        root.addView(makeSettingRow("相機拍照設定", StockCameraSettingsActivity.class));

        View divider4 = new View(this);
        divider4.setBackgroundColor(0xFFE0E0E0);
        root.addView(divider4, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 2));

        setContentView(root);
        UiUtil.applySystemBarPadding(root, 32);
    }

    // 建立與原本欄位一致的橫向設定列（左文字、右箭頭）
    private View makeSettingRow(String labelText, final Class<?> targetActivity) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 40, 0, 40);
        row.setBackgroundColor(0xFFFFFFFF);

        TextView label = new TextView(this);
        label.setText(labelText);
        label.setTextSize(17);
        label.setTextColor(0xFF222222);
        row.addView(label, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = new TextView(this);
        arrow.setText("›");
        arrow.setTextSize(24);
        arrow.setTextColor(0xFF999999);
        row.addView(arrow);

        row.setOnClickListener(new View.OnClickListener() {
            // 點擊設定項目時開啟對應設定頁。
            @Override
            public void onClick(View v) {
                startActivity(new Intent(SettingsActivity.this, targetActivity));
            }
        });
        return row;
    }
}
