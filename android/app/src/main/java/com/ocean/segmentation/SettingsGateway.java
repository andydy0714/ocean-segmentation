package com.ocean.segmentation;

import android.content.Context;

/**
 * 設定存取 Gateway：封裝 Java → Python ocean_app.settings 的呼叫細節。
 * 其他 Java 類別透過 CaptureConfig 或此 Gateway 讀寫設定，不直接操作 Python 模組。
 */
public final class SettingsGateway {

    private final Context context;

    // 建立設定 Gateway，保存 Application Context。
    public SettingsGateway(Context context) {
        this.context = context.getApplicationContext();
    }

    // 讀取拍照間隔（毫秒）。
    public long getIntervalMs() {
        return PyBridge.getIntervalMs(context);
    }

    // 儲存拍照間隔（毫秒）。
    public void setIntervalMs(long ms) {
        PyBridge.setIntervalMs(context, ms);
    }

    // 讀取解鎖電機後延遲開始拍照時間（毫秒）。
    public long getTakeoffAutoStartDelayMs() {
        return PyBridge.getTakeoffAutoStartDelayMs(context);
    }

    // 儲存解鎖電機後延遲開始拍照時間（毫秒）。
    public void setTakeoffAutoStartDelayMs(long ms) {
        PyBridge.setTakeoffAutoStartDelayMs(context, ms);
    }

    // 讀取橫向照片方向設定。
    public int getUserRotation() {
        return PyBridge.getUserRotation(context);
    }

    // 儲存橫向照片方向設定。
    public void setUserRotation(int rotation) {
        PyBridge.setUserRotation(context, rotation);
    }

    // 讀取是否正在相機拍照。
    public boolean isRunning() {
        return PyBridge.isRunning(context);
    }

    // 儲存相機拍照執行狀態。
    public void setRunning(boolean running) {
        PyBridge.setRunning(context, running);
    }

    // 讀取是否由使用者手動停止。
    public boolean isStoppedByUser() {
        return PyBridge.isStoppedByUser(context);
    }

    // 儲存使用者手動停止旗標。
    public void setStoppedByUser(boolean stopped) {
        PyBridge.setStoppedByUser(context, stopped);
    }

    // 讀取已成功拍攝的照片張數。
    public long getCaptureCount() {
        return PyBridge.getCaptureCount(context);
    }

    // 儲存已成功拍攝的照片張數。
    public void setCaptureCount(long count) {
        PyBridge.setCaptureCount(context, count);
    }

    // 讀取最後一次拍照錯誤訊息。
    public String getLastError() {
        return PyBridge.getLastError(context);
    }

    // 儲存最後一次拍照錯誤訊息。
    public void setLastError(String error) {
        PyBridge.setLastError(context, error);
    }

    // 讀取 TCP client 飛控主機位址。
    public String getFcTcpHost() {
        return PyBridge.getFcTcpHost(context);
    }

    // 讀取 TCP client 飛控埠。
    public int getFcTcpPort() {
        return PyBridge.getFcTcpPort(context);
    }

    // 讀取 USB serial baud rate。
    public int getFcSerialBaud() {
        return PyBridge.getFcSerialBaud(context);
    }
}
