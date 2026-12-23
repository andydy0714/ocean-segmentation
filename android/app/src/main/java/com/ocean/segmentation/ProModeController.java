package com.ocean.segmentation;

import android.accessibilityservice.AccessibilityService;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * Samsung 原廠相機專業模式切換狀態機：
 * 依序點「更多」→「專業」→ 驗證 ISO/EV/快門等控制項，並處理失敗重試。
 */
public final class ProModeController {

    // 單次 ensure 的結果：ready 表示可開始拍照；readyDelayMs > 0 表示需等待後再按快門。
    public static final class Result {
        public boolean ready;
        public long readyDelayMs;
        public String fatalMessage;
    }

    // 0=需要點「更多」、1=等待並點「專業」、2=已進入專業模式可拍、3=點完專業待驗證
    private volatile int stage = 0;
    private long stageAt = 0;
    private int retry = 0;

    // 建立專業模式控制器。
    public ProModeController() {
        stageAt = SystemClock.uptimeMillis();
    }

    // 回傳目前專業模式階段（供 MAVLink 狀態回報）。
    public int getStage() {
        return stage;
    }

    // 重設專業模式狀態（開始拍照、重啟相機或拍到非 50MP 時呼叫）。
    public void reset() {
        stage = 0;
        stageAt = SystemClock.uptimeMillis();
        retry = 0;
    }

    // 確認/進入專業模式；回傳結果由呼叫端決定等待或 fatalStop。
    public Result ensure(AccessibilityService service, long now) {
        Result result = new Result();
        if (stage == 2) {
            // 每次拍前確認還在專業模式；若不小心離開（例如切到其他模式）就重新進入
            if (CameraUiHelper.isProModeActive(service)) {
                result.ready = true;
                return result;
            }
            SessionLog.log(service, "pro mode lost, re-enter; labels="
                    + CameraUiHelper.dumpVisibleLabels(service));
            stage = 0;
            stageAt = now;
            retry = 0;
            return result;
        }
        if (stage == 0) {
            if (CameraUiHelper.isProModeActive(service)) {
                stage = 2;
                stageAt = now;
                retry = 0;
                result.readyDelayMs = 800L;
                SessionLog.log(service, "pro mode already active -> ready");
                return result;
            }
            AccessibilityNodeInfo more = CameraUiHelper.findMoreButton(service);
            if (more != null) {
                String desc = CameraUiHelper.describeNode(more);
                if (CameraUiHelper.clickLabeledNode(service, more)) {
                    stage = 1;
                    stageAt = now;
                    SessionLog.log(service, "pro mode: clicked 更多 " + desc);
                    return result;
                }
            }
            // 也許已經在模式列表裡
            AccessibilityNodeInfo pro = CameraUiHelper.findProModeNode(service);
            if (pro != null) {
                String desc = CameraUiHelper.describeNode(pro);
                if (CameraUiHelper.clickLabeledNode(service, pro)) {
                    stage = 3;
                    stageAt = now;
                    SessionLog.log(service, "pro mode: clicked 專業 directly " + desc);
                    return result;
                }
            }
            if (now - stageAt > 3000L) {
                stageAt = now;
                retry++;
                SessionLog.log(service, "pro mode: waiting 更多/專業 retry=" + retry
                        + " labels=" + CameraUiHelper.dumpVisibleLabels(service));
                if (retry > 8) {
                    result.fatalMessage = "找不到「更多」或「專業」按鈕，請確認原廠相機介面";
                }
            }
            return result;
        }
        if (stage == 1) {
            // 點更多後等選單動畫展開（800ms），再點「專業」
            if (now - stageAt < 800L) return result;
            if (CameraUiHelper.isProModeActive(service)) {
                stage = 2;
                stageAt = now;
                retry = 0;
                result.readyDelayMs = 1000L;
                SessionLog.log(service, "pro mode: active after 更多 -> ready");
                return result;
            }
            AccessibilityNodeInfo pro = CameraUiHelper.findProModeNode(service);
            if (pro != null) {
                String desc = CameraUiHelper.describeNode(pro);
                if (CameraUiHelper.clickLabeledNode(service, pro)) {
                    stage = 3;
                    stageAt = now;
                    SessionLog.log(service, "pro mode: clicked 專業 " + desc);
                    return result;
                }
            }
            if (now - stageAt > 3000L) {
                retry++;
                SessionLog.log(service, "pro mode: 專業 not found, retry 更多=" + retry
                        + " labels=" + CameraUiHelper.dumpVisibleLabels(service));
                if (retry > 8) {
                    result.fatalMessage = "找不到「更多」或「專業」按鈕，請確認原廠相機介面";
                }
                stage = 0;
                stageAt = now;
            }
            return result;
        }
        // stage == 3：點完「專業」後驗證確實進入專業模式（有 ISO/快門/白平衡等手動控制項）
        if (stage == 3) {
            // 點「專業」後等相機切換模式與控制項載入（1200ms）再驗證
            if (now - stageAt < 1200L) return result;
            if (CameraUiHelper.isProModeActive(service)) {
                stage = 2;
                stageAt = now;
                retry = 0;
                result.readyDelayMs = 1200L;
                SessionLog.log(service, "pro mode: verified -> ready");
                return result;
            }
            if (now - stageAt > 3000L) {
                retry++;
                SessionLog.log(service, "pro mode: verify failed retry=" + retry
                        + " labels=" + CameraUiHelper.dumpVisibleLabels(service));
                if (retry > 8) {
                    result.fatalMessage = "無法確認已進入專業模式，請確認原廠相機介面";
                }
                stage = 0;
                stageAt = now;
            }
            return result;
        }
        return result;
    }
}
