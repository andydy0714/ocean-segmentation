package com.ocean.segmentation;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/** 自動辨識設定子頁面：自動辨識、自動辨識儲存、自動上傳開關與上傳伺服器位址。 */
public class AutoRecognizeSettingsActivity extends Activity {

    // 建立自動辨識設定頁（自動辨識、自動儲存、自動上傳與伺服器位址設定）。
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
        root.addView(makeHint("開啟後，選擇的圖片、Camera2拍照與相機拍照的照片都會進入推論流程，"
                + "預覽區只新增畫框後的結果圖片；關閉時不執行推論，預覽區改為新增選擇圖片"
                + "與Camera2拍照的原圖（不畫框）。"));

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
        root.addView(makeHint("開啟後，「選擇圖片」、「Camera2拍照」、「相機拍照」三個入口只要產生新的"
                + "辨識結果圖，就會在背景嘗試上傳到目前設定的地面站地址（需要地面站監聽port）。"
                + "預設 " + AppPreferences.DEFAULT_UPLOAD_SERVER + "；需在電腦手動啟動 "
                + "ground_station/photo_upload_server.py，可用 --port 指定相同 port，檔案存到 "
                + "ground_station/uploads。上傳失敗會自動重試 3 次並記錄於 capture_log.txt。"));

        // 上傳伺服器位址輸入：分成 IP 與 port 兩個欄位，中間冒號固定不可修改
        TextView serverLabel = new TextView(this);
        serverLabel.setText("上傳伺服器位址（IP : port）");
        serverLabel.setTextSize(15);
        serverLabel.setTextColor(0xFF222222);
        serverLabel.setPadding(0, 4, 0, 4);
        root.addView(serverLabel);

        // 從預設值與目前儲存位址拆出 IP / port，填入兩個輸入欄
        String defaultServer = AppPreferences.DEFAULT_UPLOAD_SERVER;
        int defaultSep = defaultServer.lastIndexOf(':');
        String initialHost = defaultSep > 0 ? defaultServer.substring(0, defaultSep) : defaultServer;
        String initialPort = defaultSep > 0 ? defaultServer.substring(defaultSep + 1) : "8000";
        String currentServer = PhotoUploadManager.getServerAddress(this);
        int curSep = currentServer.lastIndexOf(':');
        if (curSep > 0 && curSep < currentServer.length() - 1) {
            initialHost = currentServer.substring(0, curSep);
            initialPort = currentServer.substring(curSep + 1);
        }

        LinearLayout serverRow = new LinearLayout(this);
        serverRow.setOrientation(LinearLayout.HORIZONTAL);
        serverRow.setGravity(Gravity.CENTER_VERTICAL);

        final EditText hostInput = new EditText(this);
        hostInput.setSingleLine(true);
        hostInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        hostInput.setTextSize(16);
        hostInput.setHint("10.223.0.10");
        hostInput.setText(initialHost);
        serverRow.addView(hostInput, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f));

        // 固定冒號分隔符號，避免使用者少打或誤刪
        TextView colonView = new TextView(this);
        colonView.setText(":");
        colonView.setTextSize(20);
        colonView.setTextColor(0xFF222222);
        colonView.setGravity(Gravity.CENTER);
        int colonPad = Math.round(8 * getResources().getDisplayMetrics().density);
        colonView.setPadding(colonPad, 0, colonPad, 0);
        serverRow.addView(colonView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final EditText portInput = new EditText(this);
        portInput.setSingleLine(true);
        portInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        portInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(5)});
        portInput.setTextSize(16);
        portInput.setHint("8000");
        portInput.setText(initialPort);
        serverRow.addView(portInput, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(serverRow);

        final TextView serverStatus = new TextView(this);
        serverStatus.setTextSize(13);
        serverStatus.setTextColor(0xFF2E7D32);
        serverStatus.setPadding(0, 4, 0, 4);
        serverStatus.setText("目前上傳位址：" + PhotoUploadManager.getUploadEndpoint(this) + "?name=<檔名>");

        // 儲存位址與測試連線（GET /health）按鈕列
        LinearLayout serverButtons = new LinearLayout(this);
        serverButtons.setOrientation(LinearLayout.HORIZONTAL);
        serverButtons.setGravity(Gravity.CENTER_VERTICAL);
        Button saveServerBtn = new Button(this);
        saveServerBtn.setText("儲存位址");
        saveServerBtn.setAllCaps(false);
        Button testServerBtn = new Button(this);
        testServerBtn.setText("測試連線");
        testServerBtn.setAllCaps(false);
        LinearLayout.LayoutParams halfLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        serverButtons.addView(saveServerBtn, halfLp);
        serverButtons.addView(testServerBtn, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(serverButtons);
        root.addView(serverStatus);

        saveServerBtn.setOnClickListener(new View.OnClickListener() {
            // 驗證並儲存目前輸入的上傳伺服器位址。
            @Override
            public void onClick(View v) {
                saveServerAddress(hostInput, portInput, serverStatus);
            }
        });
        testServerBtn.setOnClickListener(new View.OnClickListener() {
            // 先驗證儲存位址，再於背景執行緒 GET /health 測試連線。
            @Override
            public void onClick(View v) {
                if (!saveServerAddress(hostInput, portInput, serverStatus)) return;
                testServerBtn.setEnabled(false);
                serverStatus.setTextColor(0xFF666666);
                serverStatus.setText("測試連線中...");
                final Context appContext = getApplicationContext();
                new Thread(new Runnable() {
                    // 背景執行 HTTP GET /health。
                    @Override
                    public void run() {
                        final String result = PhotoUploadManager.testConnection(appContext);
                        runOnUiThread(new Runnable() {
                            // 回到 UI 執行緒顯示測試結果。
                            @Override
                            public void run() {
                                if (isFinishing() || isDestroyed()) return;
                                testServerBtn.setEnabled(true);
                                boolean ok = result.startsWith("連線正常");
                                serverStatus.setTextColor(ok ? 0xFF2E7D32 : 0xFFD32F2F);
                                serverStatus.setText(result);
                            }
                        });
                    }
                }).start();
            }
        });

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

    // 驗證並儲存 IP / port 兩欄；兩欄都留空恢復預設，格式錯誤顯示紅字且不覆蓋舊設定
    private boolean saveServerAddress(EditText hostInput, EditText portInput,
                                      TextView serverStatus) {
        String host = hostInput.getText().toString().trim();
        String port = portInput.getText().toString().trim();
        String combined = (host.isEmpty() && port.isEmpty()) ? "" : (host + ":" + port);
        String normalized = PhotoUploadManager.normalizeServerAddress(combined);
        if (normalized == null) {
            serverStatus.setTextColor(0xFFD32F2F);
            serverStatus.setText("格式錯誤：請分別輸入 IP 與 port（1–65535），例如 "
                    + "10.223.0.10 : 8000（兩欄都留空恢復預設）");
            return false;
        }
        AppPreferences.setUploadServer(this, normalized);
        int sep = normalized.lastIndexOf(':');
        if (sep > 0) {
            hostInput.setText(normalized.substring(0, sep));
            portInput.setText(normalized.substring(sep + 1));
        }
        serverStatus.setTextColor(0xFF2E7D32);
        serverStatus.setText("已儲存，上傳位址："
                + PhotoUploadManager.getBaseUrl(normalized) + "/upload");
        return true;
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
