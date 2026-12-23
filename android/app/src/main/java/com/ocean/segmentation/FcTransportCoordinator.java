package com.ocean.segmentation;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 飛控傳輸協調器：啟動 USB Host serial 與可選的 TCP client（SITL/網路飛控）。
 */
public final class FcTransportCoordinator {

    private final Context context;
    private final MavlinkGateway mavlinkGateway;
    private UsbSerialBridge usbSerialBridge;

    // 建立飛控傳輸協調器。
    public FcTransportCoordinator(Context context, MavlinkGateway mavlinkGateway) {
        this.context = context.getApplicationContext();
        this.mavlinkGateway = mavlinkGateway;
    }

    // 啟動 USB serial 與可選的 TCP client（讀取 fc_tcp.txt 或 settings）。
    public void start() {
        try {
            usbSerialBridge = new UsbSerialBridge(
                    context, CaptureConfig.getFcSerialBaud(context), mavlinkGateway);
            usbSerialBridge.start();
        } catch (Exception e) {
            SessionLog.log(context, "USB serial bridge start failed: " + e);
        }
        String host = null;
        int port = 5760;
        try {
            // 測試/進階設定：files/fc_tcp.txt 放 host:port 或單行 host（預設 port 5760）
            File cfgFile = new File(context.getFilesDir(), "fc_tcp.txt");
            if (cfgFile.isFile()) {
                String content = new String(Files.readAllBytes(
                        cfgFile.toPath()), StandardCharsets.UTF_8).trim();
                String firstLine = content.split("\\r?\\n")[0].trim();
                if (!firstLine.isEmpty()) {
                    if (firstLine.contains(":")) {
                        String[] parts = firstLine.split(":", 2);
                        host = parts[0];
                        port = Integer.parseInt(parts[1]);
                    } else {
                        host = firstLine;
                    }
                }
            }
            String h = host != null ? "" : CaptureConfig.getFcTcpHost(context);
            if (h != null && !h.trim().isEmpty()) {
                host = h.trim();
                if (host.contains(":")) {
                    String[] parts = host.split(":", 2);
                    host = parts[0];
                    port = Integer.parseInt(parts[1]);
                } else {
                    port = CaptureConfig.getFcTcpPort(context);
                }
            }
            if (host == null && isEmulator()) {
                // Android 模擬器可透過 10.0.2.2 連到 host 的 SITL TCP 5760
                host = "10.0.2.2";
                port = 5760;
            }
        } catch (Exception e) {
            SessionLog.log(context, "FC TCP config parse failed: " + e);
        }
        if (host != null) {
            SessionLog.log(context, "FC TCP client target=" + host + ":" + port);
            mavlinkGateway.startTcpClient(host, port);
        }
    }

    // 停止 USB serial 傳輸。
    public void stop() {
        if (usbSerialBridge != null) {
            usbSerialBridge.stop();
            usbSerialBridge = null;
        }
    }

    // 判斷目前是否在 Android 模擬器上執行（用於預設 TCP 飛控位址）。
    private boolean isEmulator() {
        try {
            return Build.FINGERPRINT.startsWith("generic")
                    || Build.FINGERPRINT.contains("emulator")
                    || Build.MODEL.contains("Emulator")
                    || Build.MODEL.contains("Android SDK")
                    || Build.HARDWARE.contains("goldfish")
                    || Build.HARDWARE.contains("ranchu")
                    || Build.PRODUCT.contains("sdk");
        } catch (Exception e) {
            return false;
        }
    }
}
