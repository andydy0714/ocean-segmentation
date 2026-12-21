package com.ocean.segmentation;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.util.Log;

import com.hoho.android.usbserial.driver.UsbSerialDriver;
import com.hoho.android.usbserial.driver.UsbSerialPort;
import com.hoho.android.usbserial.driver.UsbSerialProber;

import java.util.List;

/**
 * Android USB Host serial 外殼（不 root）：
 * - 用 usb-serial-for-android 開啟飛控 USB CDC 或 USB-to-UART 轉接器
 * - 讀到的 bytes 以 hex 交給 Python ocean_app.mavlink_bridge 解析
 * - Python 要送出的 MAVLink（例如 REQUEST_DATA_STREAM）透過 USB 寫回飛控
 */
public class UsbSerialBridge {

    private static final String TAG = "OceanSegUsb";
    private static final String ACTION_USB_PERMISSION =
            "com.ocean.segmentation.USB_SERIAL_PERMISSION";

    private final Context context;
    private final UsbManager usbManager;
    private volatile boolean running = false;
    private Thread readThread;
    private UsbSerialPort activePort;
    private UsbDeviceConnection activeConnection;
    private boolean receiverRegistered = false;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            String action = intent != null ? intent.getAction() : null;
            if (ACTION_USB_PERMISSION.equals(action)) {
                boolean granted = intent.getBooleanExtra(
                        UsbManager.EXTRA_PERMISSION_GRANTED, false);
                SessionLog.log(context, "USB serial permission granted=" + granted);
                if (granted) {
                    tryConnect();
                }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                SessionLog.log(context, "USB device attached");
                tryConnect();
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                SessionLog.log(context, "USB device detached");
                closePort();
            }
        }
    };

    public UsbSerialBridge(Context context) {
        this.context = context.getApplicationContext();
        this.usbManager = (UsbManager) this.context.getSystemService(Context.USB_SERVICE);
    }

    public void start() {
        if (running) return;
        running = true;
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(ACTION_USB_PERMISSION);
            filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
            filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                context.registerReceiver(usbReceiver, filter);
            }
            receiverRegistered = true;
        } catch (Exception e) {
            Log.e(TAG, "registerReceiver failed", e);
        }
        tryConnect();
    }

    public void stop() {
        running = false;
        closePort();
        if (receiverRegistered) {
            try {
                context.unregisterReceiver(usbReceiver);
            } catch (Exception ignored) {
            }
            receiverRegistered = false;
        }
    }

    private int getBaudRate() {
        try {
            SharedPreferences prefs = context.getSharedPreferences(
                    "auto_capture_50mp_prefs", Context.MODE_PRIVATE);
            return prefs.getInt("fc_serial_baud", 57600);
        } catch (Exception e) {
            return 57600;
        }
    }

    private synchronized void tryConnect() {
        if (!running || activePort != null || usbManager == null) return;
        try {
            List<UsbSerialDriver> drivers =
                    UsbSerialProber.getDefaultProber().findAllDrivers(usbManager);
            if (drivers == null || drivers.isEmpty()) {
                SessionLog.log(context, "USB serial: no supported device");
                return;
            }
            UsbSerialDriver driver = drivers.get(0);
            UsbDevice device = driver.getDevice();
            if (!usbManager.hasPermission(device)) {
                Intent permIntent = new Intent(ACTION_USB_PERMISSION);
                permIntent.setPackage(context.getPackageName());
                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    flags |= PendingIntent.FLAG_MUTABLE;
                }
                PendingIntent pi = PendingIntent.getBroadcast(
                        context, 0, permIntent, flags);
                SessionLog.log(context, "USB serial: request permission vid="
                        + Integer.toHexString(device.getVendorId())
                        + " pid=" + Integer.toHexString(device.getProductId()));
                usbManager.requestPermission(device, pi);
                return;
            }
            List<UsbSerialPort> ports = driver.getPorts();
            if (ports == null || ports.isEmpty()) {
                SessionLog.log(context, "USB serial: no port");
                return;
            }
            UsbDeviceConnection connection = usbManager.openDevice(device);
            if (connection == null) {
                SessionLog.log(context, "USB serial: openDevice failed");
                return;
            }
            UsbSerialPort port = ports.get(0);
            int baud = getBaudRate();
            port.open(connection);
            port.setParameters(baud, 8, UsbSerialPort.STOPBITS_1,
                    UsbSerialPort.PARITY_NONE);
            try {
                port.setDTR(true);
                port.setRTS(true);
            } catch (Exception ignored) {
            }
            activeConnection = connection;
            activePort = port;
            SessionLog.log(context, "USB serial connected vid="
                    + Integer.toHexString(device.getVendorId())
                    + " pid=" + Integer.toHexString(device.getProductId())
                    + " baud=" + baud);
            startReadThread();
        } catch (Exception e) {
            SessionLog.log(context, "USB serial connect failed: " + e);
            closePort();
        }
    }

    private void startReadThread() {
        readThread = new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] buf = new byte[4096];
                while (running && activePort != null) {
                    try {
                        int n = activePort.read(buf, 200);
                        if (n > 0) {
                            String hex = bytesToHex(buf, n);
                            PyBridge.usbSerialFeedHex(hex);
                        }
                        String txHex = PyBridge.usbSerialTakeTxHex();
                        if (txHex != null && !txHex.isEmpty()) {
                            byte[] out = hexToBytes(txHex);
                            if (out.length > 0 && activePort != null) {
                                activePort.write(out, 200);
                            }
                        }
                    } catch (Exception e) {
                        if (running) {
                            SessionLog.log(context, "USB serial read error: " + e);
                        }
                        break;
                    }
                }
                closePort();
            }
        }, "UsbSerialBridge");
        readThread.start();
    }

    private synchronized void closePort() {
        UsbSerialPort port = activePort;
        UsbDeviceConnection conn = activeConnection;
        activePort = null;
        activeConnection = null;
        try {
            if (port != null) port.close();
        } catch (Exception ignored) {
        }
        try {
            if (conn != null) conn.close();
        } catch (Exception ignored) {
        }
    }

    private static String bytesToHex(byte[] data, int length) {
        char[] hex = new char[length * 2];
        final char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < length; i++) {
            int v = data[i] & 0xFF;
            hex[i * 2] = digits[v >>> 4];
            hex[i * 2 + 1] = digits[v & 0x0F];
        }
        return new String(hex);
    }

    private static byte[] hexToBytes(String hex) {
        int len = hex.length() / 2;
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
