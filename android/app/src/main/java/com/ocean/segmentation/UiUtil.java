package com.ocean.segmentation;

import android.graphics.Insets;
import android.os.Build;
import android.view.View;
import android.view.WindowInsets;

/** 共用 UI 小工具。 */
public class UiUtil {

    /** 避開狀態列／導覽列，四邊加上 basePadding + 系統列留白。 */
    public static void applySystemBarPadding(final View v, final int basePadding) {
        v.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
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
