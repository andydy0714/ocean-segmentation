package com.ocean.segmentation;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/** 設定頁面：目前只有自動儲存開關。 */
public class SettingsActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFFFFFFF);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        Button back = new Button(this);
        back.setText("返回");
        back.setTextSize(13);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        topBar.addView(back);

        TextView title = new TextView(this);
        title.setText("設定");
        title.setTextSize(20);
        title.setTextColor(0xFF222222);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.leftMargin = 24;
        topBar.addView(title, titleLp);
        root.addView(topBar);

        View divider = new View(this);
        divider.setBackgroundColor(0xFFE0E0E0);
        root.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 2));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 40, 0, 40);

        TextView label = new TextView(this);
        label.setText("自動儲存");
        label.setTextSize(17);
        label.setTextColor(0xFF222222);
        row.addView(label, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Switch toggle = new Switch(this);
        toggle.setChecked(ResultStore.isAutoSave(this));
        toggle.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                ResultStore.setAutoSave(SettingsActivity.this, isChecked);
            }
        });
        row.addView(toggle);
        root.addView(row);

        TextView hint = new TextView(this);
        hint.setText("開啟後，每次辨識出物件的結果圖片與對應 JSON 會自動儲存到 App 的 seg_picture 資料夾（可在右上角「辨識結果」查看）。"
                + "這個資料夾不會出現在手機系統相簿。");
        hint.setTextSize(13);
        hint.setTextColor(0xFF666666);
        hint.setLineSpacing(0f, 1.2f);
        root.addView(hint);

        setContentView(root);
        UiUtil.applySystemBarPadding(root, 32);
    }
}
