package com.ocean.segmentation;

import android.content.Context;

/**
 * MAVLink／飛控 Gateway：統一封裝 Java 端呼叫 Python ocean_app.mavlink_bridge 的介面。
 * 無障礙服務只需要透過此 Gateway 啟動/停止 MAVLink、查詢飛控狀態與收發 USB bytes。
 */
public final class MavlinkGateway implements UsbSerialTransport {

    private final Context context;

    // 建立 MAVLink Gateway，保存 Application Context。
    public MavlinkGateway(Context context) {
        this.context = context.getApplicationContext();
    }

    // 啟動 Python MAVLink TCP server 並綁定拍照開始/停止事件介面。
    public void start(MavlinkEvents events) {
        PyBridge.startMavlink(context, events);
    }

    // 停止 Python MAVLink server。
    public void stop() {
        PyBridge.stopMavlink();
    }

    // 更新要回報給地面站的拍照狀態。
    public void publishStatus(boolean running, int proStage, boolean cameraForeground,
                              long photoCount, boolean hasError) {
        PyBridge.publishMavlinkStatus(running, proStage, cameraForeground,
                photoCount, hasError);
    }

    // 同步拍照執行狀態給 Python 飛控狀態機。
    public void setCaptureRunning(boolean running) {
        PyBridge.setCaptureRunning(running);
    }

    // 查詢飛控心跳/遙測是否仍在線。
    public boolean isHeartbeatActive() {
        return PyBridge.isFcHeartbeatActive();
    }

    // 查詢飛控是否已解鎖且延遲已到、需要 watchdog 確保正在拍照。
    public boolean isCaptureWatchdogNeeded() {
        return PyBridge.isFcCaptureWatchdogNeeded();
    }

    // 啟動 Python TCP client 連線真實飛控或 SITL。
    public void startTcpClient(String host, int port) {
        PyBridge.startFcTcpClient(host, port);
    }

    // 停止 Python TCP client 飛控連線。
    public void stopTcpClient() {
        PyBridge.stopFcTcpClient();
    }

    // 把 USB serial 讀到的 hex 位元組送入 Python MAVLink parser。
    @Override
    public void feedHex(String hex) {
        PyBridge.usbSerialFeedHex(hex);
    }

    // 取出 Python 準備經 USB serial 送出的 hex 封包。
    @Override
    public String takeTxHex() {
        return PyBridge.usbSerialTakeTxHex();
    }
}
