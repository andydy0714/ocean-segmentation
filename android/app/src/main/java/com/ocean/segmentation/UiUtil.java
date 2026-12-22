package com.ocean.segmentation;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.ImageView;
import android.widget.TextView;

/** 共用 UI 小工具。 */
public class UiUtil {

    // 各子頁面共用的返回箭頭（白色背景、簡潔 chevron 圖示）
    public static View makeBackArrow(final Activity activity) {
        ImageView arrow = new ImageView(activity);
        arrow.setImageResource(R.drawable.ic_back);
        arrow.setBackgroundColor(Color.WHITE);
        arrow.setPadding(20, 12, 12, 12);
        arrow.setContentDescription("返回");
        arrow.setOnClickListener(new View.OnClickListener() {
            // 點擊時呼叫傳入的動作回呼。
            @Override
            public void onClick(View v) {
                activity.finish();
            }
        });
        return arrow;
    }

    /** 避開狀態列／導覽列，四邊加上 basePadding + 系統列留白。 */
    public static void applySystemBarPadding(final View v, final int basePadding) {
        v.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            // 套用系統列內距後回傳已處理的 WindowInsets。
            @Override
            public WindowInsets onApplyWindowInsets(View view, WindowInsets insets) {
                int left, top, right, bottom;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                    left = bars.left;
                    top = bars.top;
                    right = bars.right;
                    bottom = bars.bottom;
                } else {
                    left = insets.getSystemWindowInsetLeft();
                    top = insets.getSystemWindowInsetTop();
                    right = insets.getSystemWindowInsetRight();
                    bottom = insets.getSystemWindowInsetBottom();
                }
                view.setPadding(basePadding + left, basePadding + top,
                        basePadding + right, basePadding + bottom);
                return insets;
            }
        });
        v.requestApplyInsets();
    }
}
