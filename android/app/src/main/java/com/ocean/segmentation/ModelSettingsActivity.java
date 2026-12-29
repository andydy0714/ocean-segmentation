package com.ocean.segmentation;

import android.app.Activity;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 模型設定子頁面：調整純海分類器門檻與 YOLO OBB 五類別置信度門檻。
 * 設定值由 Python ocean_app.settings 讀寫與驗證；輸入無效或超出 0～1 時不接受並恢復原值。
 */
public class ModelSettingsActivity extends Activity {

    // 單一門檻欄位的綁定資訊
    private static class ThresholdBinding {
        EditText edit;
        String className; // null 表示純海分類器 gate 門檻
        String label;
        String hint;
        boolean reverting;
    }

    private final List<ThresholdBinding> bindings = new ArrayList<>();
    private TextView statusView;

    // 建立模型設定頁：分類模型門檻、辨識模型門檻（五類別）。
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
        title.setText("模型設定");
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

        // 分類模型門檻（純海篩選分類器）
        addSectionTitle(root, "分類模型門檻");
        addHint(root, "純海分類器（ocean_gate_224）的「有物件」機率門檻："
                + "低於此值視為純海、不跑完整 YOLO 推論。允許 0～1，預設 0.01；"
                + "輸入超出範圍或格式錯誤會不接受並恢復原值。");
        addThresholdRow(root, "分類器門檻", null);

        View divider1 = new View(this);
        divider1.setBackgroundColor(0xFFE0E0E0);
        root.addView(divider1, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 2));

        // 辨識模型門檻（YOLO OBB 五類別）
        addSectionTitle(root, "辨識模型門檻");
        addHint(root, "YOLO OBB 各類別置信度門檻：分數低於門檻的框會被過濾。"
                + "允許 0～1；預設 fish/boat/bird/other = 0.5、net = 0.35；"
                + "輸入超出範圍或格式錯誤會不接受並恢復原值。");
        addThresholdRow(root, "魚（fish）", "fish");
        addThresholdRow(root, "船（boat）", "boat");
        addThresholdRow(root, "鳥（bird）", "bird");
        addThresholdRow(root, "漁網（net）", "net");
        addThresholdRow(root, "其他（other）", "other");

        statusView = new TextView(this);
        statusView.setTextSize(13);
        statusView.setTextColor(0xFF666666);
        statusView.setPadding(0, 16, 0, 20);
        root.addView(statusView);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(0xFFFFFFFF);
        scroll.addView(root);
        setContentView(scroll);
        UiUtil.applySystemBarPadding(root, 24);
    }

    // 離開頁面時提交所有欄位目前的有效輸入。
    @Override
    protected void onPause() {
        for (ThresholdBinding binding : bindings) {
            commitThreshold(binding, false);
        }
        super.onPause();
    }

    // 建立區段標題文字。
    private void addSectionTitle(LinearLayout root, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(17);
        tv.setTextColor(0xFF222222);
        tv.setPadding(0, 24, 0, 6);
        root.addView(tv);
    }

    // 建立說明小字。
    private void addHint(LinearLayout root, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTextColor(0xFF666666);
        tv.setLineSpacing(0f, 1.2f);
        tv.setPadding(0, 0, 0, 12);
        root.addView(tv);
    }

    // 建立一行「名稱 + 數值輸入欄」並套用驗證/回原值邏輯。
    private void addThresholdRow(LinearLayout root, String labelText, String className) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 10, 0, 10);

        TextView label = new TextView(this);
        label.setText(labelText);
        label.setTextSize(16);
        label.setTextColor(0xFF222222);
        row.addView(label, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final EditText edit = new EditText(this);
        edit.setSingleLine(true);
        edit.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8)});
        edit.setTextSize(16);
        edit.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        // 不覆寫 EditText 預設 padding，讓數字維持在底線上方（與 IP/port 輸入欄一致）
        int widthPx = Math.round(110 * getResources().getDisplayMetrics().density);
        row.addView(edit, new LinearLayout.LayoutParams(
                widthPx, ViewGroup.LayoutParams.WRAP_CONTENT));

        final ThresholdBinding binding = new ThresholdBinding();
        binding.edit = edit;
        binding.className = className;
        binding.label = labelText;
        binding.hint = className == null ? "0.01" : ("net".equals(className) ? "0.35" : "0.5");
        edit.setHint(binding.hint);

        String initial = className == null
                ? AppPreferences.getGateThresholdText(this)
                : AppPreferences.getClassThresholdText(this, className);
        binding.reverting = true;
        edit.setText(initial);
        edit.setSelection(edit.getText().length());
        binding.reverting = false;

        // 即時檢查：若已能解析成數字且超出 0～1，立刻不接受並恢復原值
        edit.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (binding.reverting) return;
                String text = s.toString().trim();
                if (text.isEmpty()) return;
                try {
                    float v = Float.parseFloat(text);
                    if (Float.isNaN(v) || Float.isInfinite(v) || v < 0f || v > 1f) {
                        revertThreshold(binding, "數值需介於 0～1，已恢復原值", true);
                    }
                } catch (NumberFormatException ignored) {
                    // 允許暫時輸入中的格式，離開欄位/Done 時再統一驗證
                }
            }
        });
        edit.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            // 欄位失焦時驗證並儲存；無效則恢復舊值。
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                if (!hasFocus) {
                    commitThreshold(binding, true);
                }
            }
        });
        edit.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            // 按下鍵盤 Done/Enter 時驗證、儲存並收起焦點。
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_DONE
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        && event.getAction() == KeyEvent.ACTION_DOWN)) {
                    commitThreshold(binding, true);
                    edit.clearFocus();
                    return true;
                }
                return false;
            }
        });

        bindings.add(binding);
        root.addView(row);
    }

    // 驗證目前欄位輸入並儲存；失敗時恢復上一個已儲存值。
    private void commitThreshold(ThresholdBinding binding, boolean showMessage) {
        if (binding.reverting) return;
        String raw = binding.edit.getText().toString().trim();
        String normalized = binding.className == null
                ? AppPreferences.setGateThresholdText(this, raw)
                : AppPreferences.setClassThresholdText(this, binding.className, raw);
        if (normalized == null || normalized.isEmpty()) {
            revertThreshold(binding, "格式錯誤或超出範圍（0～1），已恢復原值", showMessage);
            return;
        }
        binding.reverting = true;
        binding.edit.setText(normalized);
        binding.edit.setSelection(binding.edit.getText().length());
        binding.reverting = false;
        if (binding.className != null) {
            // 設定頁改完立即套用到 JNI 的 OBB 五類別門檻
            OceanDetector.refreshClassThresholds(this);
        }
        if (showMessage && statusView != null) {
            statusView.setTextColor(0xFF2E7D32);
            statusView.setText(binding.label + " 已儲存：" + normalized);
        }
    }

    // 將欄位恢復為目前儲存值，並顯示錯誤提示。
    private void revertThreshold(ThresholdBinding binding, String reason, boolean showMessage) {
        binding.reverting = true;
        String current = binding.className == null
                ? AppPreferences.getGateThresholdText(this)
                : AppPreferences.getClassThresholdText(this, binding.className);
        binding.edit.setText(current);
        binding.edit.setSelection(binding.edit.getText().length());
        binding.reverting = false;
        if (showMessage && statusView != null) {
            statusView.setTextColor(0xFFD32F2F);
            statusView.setText(reason + "：" + current);
        }
    }
}
