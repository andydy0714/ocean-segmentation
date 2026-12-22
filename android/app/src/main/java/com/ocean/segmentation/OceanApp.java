package com.ocean.segmentation;

import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import java.lang.ref.WeakReference;

/**
 * 追蹤 App 前後台狀態：App 從背景回到前景時，自動切回主頁面 MainActivity。
 */
public class OceanApp extends Application implements Application.ActivityLifecycleCallbacks {

    private int startedCount = 0;
    private boolean wentBackground = false;
    private WeakReference<Activity> currentActivity = new WeakReference<>(null);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    // Application 建立時啟動 Chaquopy Python runtime 並註冊 Activity 生命週期回呼。
    @Override
    public void onCreate() {
        super.onCreate();
        if (!Python.isStarted()) {
            Python.start(new AndroidPlatform(this));
            try {
                Python.getInstance().getModule("ocean_app.main").callAttr("on_app_start", this);
            } catch (Exception e) {
                android.util.Log.e("OceanSegPy", "Python start failed", e);
            }
        }
        registerActivityLifecycleCallbacks(this);
    }

    // 有 Activity 進入前景：若是從背景回來，且目前頁面不是主頁就切回主頁
    @Override
    public void onActivityStarted(Activity activity) {
        if (startedCount == 0 && wentBackground) {
            wentBackground = false;
            mainHandler.postDelayed(new Runnable() {
                // 回到主執行緒後把前景狀態同步給 MainActivity。
                @Override
                public void run() {
                    Activity top = currentActivity.get();
                    if (top != null && !(top instanceof MainActivity) && !top.isFinishing()) {
                        Intent intent = new Intent(OceanApp.this, MainActivity.class);
                        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                                | Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(intent);
                    }
                }
            }, 80);
        }
        startedCount++;
    }

    // 有任何 Activity 回到前景時更新全域狀態。
    @Override
    public void onActivityResumed(Activity activity) {
        currentActivity = new WeakReference<>(activity);
    }

    // 所有 Activity 都進入背景時標記 wentBackground
    @Override
    public void onActivityStopped(Activity activity) {
        startedCount--;
        if (startedCount <= 0) {
            startedCount = 0;
            wentBackground = true;
        }
    }

    @Override public void onActivityCreated(Activity a, Bundle b) {}
    @Override public void onActivityPaused(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
    @Override public void onActivityDestroyed(Activity a) {}
}
