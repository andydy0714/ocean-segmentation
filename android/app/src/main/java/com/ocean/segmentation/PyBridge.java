package com.ocean.segmentation;

import android.content.Context;
import android.util.Log;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;

import java.util.List;

/** Java Android 外殼呼叫 Python 核心模組的薄橋接層。 */
public final class PyBridge {

    private static final String TAG = "OceanSegPy";

    private PyBridge() {
    }

    private static PyObject module(String name) {
        return Python.getInstance().getModule(name);
    }

    // ---------- MAVLink / 飛控（ocean_app.mavlink_bridge） ----------

    public static void startMavlink(Context context, MavlinkEvents events) {
        try {
            module("ocean_app.mavlink_bridge")
                    .callAttr("start_server", context.getApplicationContext(), events);
        } catch (Exception e) {
            Log.e(TAG, "startMavlink failed", e);
        }
    }

    public static void stopMavlink() {
        try {
            module("ocean_app.mavlink_bridge").callAttr("stop_server");
        } catch (Exception e) {
            Log.e(TAG, "stopMavlink failed", e);
        }
    }

    public static void publishMavlinkStatus(boolean running, int proStage,
                                            boolean cameraForeground,
                                            long photoCount, boolean hasError) {
        try {
            module("ocean_app.mavlink_bridge").callAttr("publish_status",
                    running, proStage, cameraForeground, photoCount, hasError);
        } catch (Exception e) {
            Log.e(TAG, "publishMavlinkStatus failed", e);
        }
    }

    public static void setCaptureRunning(boolean running) {
        try {
            module("ocean_app.mavlink_bridge").callAttr("set_capture_running", running);
        } catch (Exception e) {
            Log.e(TAG, "setCaptureRunning failed", e);
        }
    }

    // ---------- 真飛控連線（TCP client / USB serial 共用 Python StreamMavlinkParser） ----------

    public static void startFcTcpClient(String host, int port) {
        try {
            module("ocean_app.mavlink_bridge").callAttr("start_fc_tcp_client", host, port);
        } catch (Exception e) {
            Log.e(TAG, "startFcTcpClient failed", e);
        }
    }

    public static void stopFcTcpClient() {
        try {
            module("ocean_app.mavlink_bridge").callAttr("stop_fc_tcp_client");
        } catch (Exception e) {
            Log.e(TAG, "stopFcTcpClient failed", e);
        }
    }

    public static void usbSerialFeedHex(String hex) {
        try {
            module("ocean_app.mavlink_bridge").callAttr("usb_feed_hex", hex);
        } catch (Exception e) {
            Log.e(TAG, "usbSerialFeedHex failed", e);
        }
    }

    public static String usbSerialTakeTxHex() {
        try {
            PyObject obj = module("ocean_app.mavlink_bridge").callAttr("usb_take_tx_hex");
            return obj == null ? "" : obj.toString();
        } catch (Exception e) {
            Log.e(TAG, "usbSerialTakeTxHex failed", e);
            return "";
        }
    }

    // ---------- 設定（ocean_app.settings） ----------

    private static long settingsGetLong(String attr, Context context, long fallback) {
        try {
            return module("ocean_app.settings").callAttr(attr, context).toLong();
        } catch (Exception e) {
            Log.e(TAG, "settings " + attr + " failed", e);
            return fallback;
        }
    }

    private static int settingsGetInt(String attr, Context context, int fallback) {
        try {
            return module("ocean_app.settings").callAttr(attr, context).toInt();
        } catch (Exception e) {
            Log.e(TAG, "settings " + attr + " failed", e);
            return fallback;
        }
    }

    private static boolean settingsGetBool(String attr, Context context, boolean fallback) {
        try {
            return module("ocean_app.settings").callAttr(attr, context).toBoolean();
        } catch (Exception e) {
            Log.e(TAG, "settings " + attr + " failed", e);
            return fallback;
        }
    }

    private static String settingsGetString(String attr, Context context, String fallback) {
        try {
            PyObject obj = module("ocean_app.settings").callAttr(attr, context);
            return obj == null ? fallback : obj.toString();
        } catch (Exception e) {
            Log.e(TAG, "settings " + attr + " failed", e);
            return fallback;
        }
    }

    private static void settingsSet(String attr, Context context, Object... args) {
        try {
            module("ocean_app.settings").callAttr(attr, context, args);
        } catch (Exception e) {
            Log.e(TAG, "settings " + attr + " failed", e);
        }
    }

    public static long getIntervalMs(Context context) {
        return settingsGetLong("get_interval_ms", context, CaptureConfig.DEFAULT_INTERVAL_MS);
    }

    public static void setIntervalMs(Context context, long ms) {
        settingsSet("set_interval_ms", context, ms);
    }

    public static long getTakeoffAutoStartDelayMs(Context context) {
        return settingsGetLong("get_takeoff_delay_ms", context,
                CaptureConfig.DEFAULT_TAKEOFF_AUTO_START_DELAY_MS);
    }

    public static void setTakeoffAutoStartDelayMs(Context context, long ms) {
        settingsSet("set_takeoff_delay_ms", context, ms);
    }

    public static int getUserRotation(Context context) {
        return settingsGetInt("get_user_rotation", context, 1);
    }

    public static void setUserRotation(Context context, int rotation) {
        settingsSet("set_user_rotation", context, rotation);
    }

    public static boolean isRunning(Context context) {
        return settingsGetBool("is_running", context, false);
    }

    public static void setRunning(Context context, boolean running) {
        settingsSet("set_running", context, running);
    }

    public static boolean isStoppedByUser(Context context) {
        return settingsGetBool("is_stopped_by_user", context, false);
    }

    public static void setStoppedByUser(Context context, boolean stopped) {
        settingsSet("set_stopped_by_user", context, stopped);
    }

    public static long getCaptureCount(Context context) {
        return settingsGetLong("get_capture_count", context, 0L);
    }

    public static void setCaptureCount(Context context, long count) {
        settingsSet("set_capture_count", context, count);
    }

    public static String getLastError(Context context) {
        return settingsGetString("get_last_error", context, "");
    }

    public static void setLastError(Context context, String error) {
        settingsSet("set_last_error", context, error == null ? "" : error);
    }

    // ---------- 容量管理（ocean_app.storage） ----------

    public static String storagePrepare(Context context) {
        try {
            PyObject result = module("ocean_app.storage")
                    .callAttr("prepare_for_capture", context);
            if (result == null) return null;
            String text = result.toString();
            return (text == null || text.isEmpty()) ? null : text;
        } catch (Exception e) {
            Log.e(TAG, "storagePrepare failed", e);
            return "Python 容量檢查失敗：" + e.getMessage();
        }
    }

    public static void storageRegister(Context context, String path) {
        try {
            module("ocean_app.storage").callAttr("register_captured", context, path);
        } catch (Exception e) {
            Log.e(TAG, "storageRegister failed", e);
        }
    }

    public static void storageNormalizeExif(Context context, String path, int rotation) {
        try {
            module("ocean_app.storage")
                    .callAttr("normalize_landscape_exif", context, path, rotation);
        } catch (Exception e) {
            Log.e(TAG, "storageNormalizeExif failed", e);
        }
    }

    public static int[] storageReadSize(String path) {
        try {
            PyObject result = module("ocean_app.storage").callAttr("read_size", path);
            if (result == null) return null;
            List<PyObject> list = result.asList();
            if (list == null || list.size() < 2) return null;
            return new int[]{list.get(0).toInt(), list.get(1).toInt()};
        } catch (Exception e) {
            Log.e(TAG, "storageReadSize failed", e);
            return null;
        }
    }

    public static boolean storageIs50Mp(int width, int height) {
        try {
            return module("ocean_app.storage")
                    .callAttr("is_50mp", width, height).toBoolean();
        } catch (Exception e) {
            long pixels = (long) width * (long) height;
            return pixels >= CaptureConfig.MIN_50MP_PIXELS
                    && pixels <= CaptureConfig.MAX_50MP_PIXELS;
        }
    }

    public static String storageCameraDir() {
        try {
            PyObject result = module("ocean_app.storage").callAttr("camera_dir");
            return result == null ? null : result.toString();
        } catch (Exception e) {
            Log.e(TAG, "storageCameraDir failed", e);
            return null;
        }
    }
}
