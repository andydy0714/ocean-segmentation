package com.ocean.segmentation;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/** 自動辨識設定子頁面：自動辨識、自動辨識儲存與自動上傳開關。 */
public class AutoRecognizeSettingsActivity extends Activity {

    // 建立自動辨識設定頁（自動辨識、自動儲存與自動上傳開關）。
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFFFFFFF);

        // 頂部：返回箭頭 + 頁面標題
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.addView(UiUtil.makeBackArrow(this));

        TextView title = new TextView(this);
        title.setText("自動辨識設定");
        title.setTextSize(20);
        title.setTextColor(0xFF222222);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.leftMargin = 8;
        topBar.addView(title, titleLp);
        root.addView(topBar);

        View dividerTop = new View(this);
        dividerTop.setBackgroundColor(0xFFE0E0E0);
        root.addView(dividerTop, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 2));

        // 自動辨識開關（最上方）：關閉時不推論，只在預覽區顯示原圖
        root.addView(makeSwitchRow("自動辨識", AppPreferences.isAutoRecognize(this),
                new CompoundButton.OnCheckedChangeListener() {
                    // 切換是否啟用自動辨識。
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        AppPreferences.setAutoRecognize(AutoRecognizeSettingsActivity.this, isChecked);
                    }
                }));
        root.addView(makeHint("開啟後，選擇的圖片、自動拍照與相機拍照的照片都會進入推論流程，"
                + "預覽區只新增畫框後的結果圖片；關閉時不執行推論，預覽區改為新增選擇圖片"
                + "與自動拍照的原圖（不畫框）。"));

        View divider1 = new View(this);
        divider1.setBackgroundColor(0xFFE0E0E0);
        root.addView(divider1, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 2));

        // 自動辨識儲存開關
        root.addView(makeSwitchRow("自動辨識儲存", AppPreferences.isAutoSave(this),
                new CompoundButton.OnCheckedChangeListener() {
                    // 切換辨識後是否自動儲存結果。
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        AppPreferences.setAutoSave(AutoRecognizeSettingsActivity.this, isChecked);
                    }
                }));
        root.addView(makeHint("開啟後，每次辨識出物件的結果圖片會自動儲存到 App 的"
                + " seg_image 資料夾（可在主頁右上角「辨識結果」查看）；畫框完成後 JSON 會自動"
                + "清除，不佔用手機空間。這個資料夾不會出現在手機系統相簿；超過 50GB 會自動"
                + "刪除最舊的結果。"));

        View divider2 = new View(this);
        divider2.setBackgroundColor(0xFFE0E0E0);
        root.addView(divider2, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 2));

        // 自動上傳開關：開啟後三個辨識入口的新結果圖都嘗試 POST 到地面站 PC:8000
        root.addView(makeSwitchRow("啟用自動上傳", AppPreferences.isAutoUpload(this),
                new CompoundButton.OnCheckedChangeListener() {
                    // 切換辨識結果是否自動上傳到地面站。
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        AppPreferences.setAutoUpload(AutoRecognizeSettingsActivity.this, isChecked);
                    }
                }));
        root.addView(makeHint("開啟後，「選擇圖片」、「自動拍照」、「相機拍照」三個入口只要產生新的"
                + "辨識結果圖，就會在背景嘗試上傳到地面站電腦的 "
                + PhotoUploadManager.UPLOAD_URL + "（需在電腦手動啟動 "
                + "ground_station/photo_upload_server.py 監聽 8000 port，檔案存到 "
                + "ground_station/uploads）。只上傳辨識後的結果圖片，不上傳 JSON；上傳失敗會"
                + "自動重試 3 次並記錄於 capture_log.txt。"));

        // 外層加 ScrollView，避免橫屏小高度時內容被裁切
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(0xFFFFFFFF);
        scroll.addView(root);
        setContentView(scroll);
        UiUtil.applySystemBarPadding(root, 24);
    }

    // 建立左右排列的開關列（左文字、右 Switch）
    private View makeSwitchRow(String labelText, boolean checked,
                               CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 28, 0, 12);

        TextView label = new TextView(this);
        label.setText(labelText);
        label.setTextSize(17);
        label.setTextColor(0xFF222222);
        row.addView(label, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch toggle = new Switch(this);
        toggle.setChecked(checked);
        toggle.setOnCheckedChangeListener(listener);
        row.addView(toggle);
        return row;
    }

    // 建立欄位下方說明小字
    private View makeHint(String text) {
        TextView hint = new TextView(this);
        hint.setText(text);
        hint.setTextSize(13);
        hint.setTextColor(0xFF666666);
        hint.setLineSpacing(0f, 1.2f);
        hint.setPadding(0, 0, 0, 20);
        return hint;
    }
}
