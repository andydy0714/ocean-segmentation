package com.ocean.segmentation;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/**
 * 背景相機 BALS 豁免用的 1×1 透明懸浮視窗控制器。
 */
public final class OverlayController {

    private final Context context;
    private View overlayView;
    private WindowManager overlayWindowManager;
    private boolean overlayMissingLogged = false;

    // 建立懸浮視窗控制器（使用呼叫端 Service Context 以確保 WindowManager token 正確）。
    public OverlayController(Context context) {
        this.context = context;
    }

    // 建立 1x1 透明、不可觸控的懸浮視窗；有可見 window 可取得 Android BALS 背景啟動豁免
    public void ensureIfPermitted() {
        if (overlayView != null) return;
        try {
            if (!Settings.canDrawOverlays(context)) {
                if (!overlayMissingLogged) {
                    overlayMissingLogged = true;
                    SessionLog.log(context,
                            "overlay permission missing (SYSTEM_ALERT_WINDOW)");
                }
                return;
            }
            if (overlayWindowManager == null) {
                overlayWindowManager = (WindowManager) context.getSystemService(
                        Context.WINDOW_SERVICE);
            }
            if (overlayWindowManager == null) return;
            View view = new View(context);
            view.setBackgroundColor(0x00000000);
            int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    1, 1, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            overlayWindowManager.addView(view, lp);
            overlayView = view;
            SessionLog.log(context, "transparent overlay added for BALS exemption");
        } catch (Exception e) {
            SessionLog.log(context, "add overlay failed: " + e);
        }
    }

    // 移除用於 BALS 背景開啟相機豁免的透明懸浮視窗。
    public void remove() {
        try {
            if (overlayWindowManager != null && overlayView != null) {
                overlayWindowManager.removeView(overlayView);
                SessionLog.log(context, "transparent overlay removed");
            }
        } catch (Exception ignored) {
        }
        overlayView = null;
    }
}
