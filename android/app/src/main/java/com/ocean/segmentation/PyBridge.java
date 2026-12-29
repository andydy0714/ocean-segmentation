package com.ocean.segmentation;

import android.content.Context;
import android.util.Log;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;

import java.util.List;

/** Java Android 外殼呼叫 Python 核心模組的薄橋接層。 */
public final class PyBridge {

    private static final String TAG = "OceanSegPy";

    // 工具類別建構子（禁止實例化）。
    private PyBridge() {
    }

    // 取得指定的 Python 模組物件（失敗回傳 null）。
    private static PyObject module(String name) {
        return Python.getInstance().getModule(name);
    }

    // ---------- MAVLink / 飛控（ocean_app.mavlink_bridge） ----------

    // 啟動 Python MAVLink TCP server 並綁定拍照開始/停止事件介面。
    public static void startMavlink(Context context, MavlinkEvents events) {
        try {
            module("ocean_app.mavlink_bridge")
                    .callAttr("start_server", context.getApplicationContext(), events);
        } catch (Exception e) {
            Log.e(TAG, "startMavlink failed", e);
        }
    }

    // 停止 Python MAVLink server。
    public static void stopMavlink() {
        try {
            module("ocean_app.mavlink_bridge").callAttr("stop_server");
        } catch (Exception e) {
            Log.e(TAG, "stopMavlink failed", e);
        }
    }

    // 更新 Python MAVLink server 對地面站回報的拍照狀態。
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

    // 同步拍照執行狀態給 Python 飛控狀態機。
    public static void setCaptureRunning(boolean running) {
        try {
            module("ocean_app.mavlink_bridge").callAttr("set_capture_running", running);
        } catch (Exception e) {
            Log.e(TAG, "setCaptureRunning failed", e);
        }
    }

    // 查詢飛控心跳/遙測是否仍在線（Python 回傳 true/false）。
    public static boolean isFcHeartbeatActive() {
        try {
            return module("ocean_app.mavlink_bridge")
                    .callAttr("fc_heartbeat_active").toBoolean();
        } catch (Exception e) {
            Log.e(TAG, "isFcHeartbeatActive failed", e);
            return false;
        }
    }

    // 查詢飛控是否已解鎖且延遲已到、需要 watchdog 確保正在拍照。
    public static boolean isFcCaptureWatchdogNeeded() {
        try {
            return module("ocean_app.mavlink_bridge")
                    .callAttr("fc_capture_watchdog_needed").toBoolean();
        } catch (Exception e) {
            Log.e(TAG, "isFcCaptureWatchdogNeeded failed", e);
            return false;
        }
    }

    // ---------- 真飛控連線（TCP client / USB serial 共用 Python StreamMavlinkParser） ----------

    // 啟動 Python TCP client 連線真實飛控或 SITL。
    public static void startFcTcpClient(String host, int port) {
        try {
            module("ocean_app.mavlink_bridge").callAttr("start_fc_tcp_client", host, port);
        } catch (Exception e) {
            Log.e(TAG, "startFcTcpClient failed", e);
        }
    }

    // 停止 Python TCP client 飛控連線。
    public static void stopFcTcpClient() {
        try {
            module("ocean_app.mavlink_bridge").callAttr("stop_fc_tcp_client");
        } catch (Exception e) {
            Log.e(TAG, "stopFcTcpClient failed", e);
        }
    }

    // 把 USB serial 讀到的 hex 位元組餵給 Python MAVLink parser。
    public static void usbSerialFeedHex(String hex) {
        try {
            module("ocean_app.mavlink_bridge").callAttr("usb_feed_hex", hex);
        } catch (Exception e) {
            Log.e(TAG, "usbSerialFeedHex failed", e);
        }
    }

    // 取出 Python 產生的待送 MAVLink hex 封包供 USB serial 傳送。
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

    // 呼叫 Python settings 的 long 取值方法，失敗時使用預設值。
    private static long settingsGetLong(String attr, Context context, long fallback) {
        try {
            return module("ocean_app.settings").callAttr(attr, context).toLong();
        } catch (Exception e) {
            Log.e(TAG, "settings " + attr + " failed", e);
            return fallback;
        }
    }

    // 呼叫 Python settings 的 int 取值方法，失敗時使用預設值。
    private static int settingsGetInt(String attr, Context context, int fallback) {
        try {
            return module("ocean_app.settings").callAttr(attr, context).toInt();
        } catch (Exception e) {
            Log.e(TAG, "settings " + attr + " failed", e);
            return fallback;
        }
    }

    // 呼叫 Python settings 的 boolean 取值方法，失敗時使用預設值。
    private static boolean settingsGetBool(String attr, Context context, boolean fallback) {
        try {
            return module("ocean_app.settings").callAttr(attr, context).toBoolean();
        } catch (Exception e) {
            Log.e(TAG, "settings " + attr + " failed", e);
            return fallback;
        }
    }

    // 呼叫 Python settings 的字串取值方法，失敗時使用預設值。
    private static String settingsGetString(String attr, Context context, String fallback) {
        try {
            PyObject obj = module("ocean_app.settings").callAttr(attr, context);
            return obj == null ? fallback : obj.toString();
        } catch (Exception e) {
            Log.e(TAG, "settings " + attr + " failed", e);
            return fallback;
        }
    }

    // 呼叫 Python settings 的寫入方法。
    // 注意：必須把 context 與參數攤平在同一個 Object[]，否則 Chaquopy 會把 args 陣列
    // 當成單一參數傳進 Python（bool(list) 恆為 True，導致停止狀態寫入錯誤）。
    private static void settingsSet(String attr, Context context, Object... args) {
        try {
            Object[] callArgs = new Object[args.length + 1];
            callArgs[0] = context;
            System.arraycopy(args, 0, callArgs, 1, args.length);
            module("ocean_app.settings").callAttr(attr, (Object[]) callArgs);
        } catch (Exception e) {
            Log.e(TAG, "settings " + attr + " failed", e);
        }
    }

    // 讀取拍照間隔（毫秒，委派 Python）。
    public static long getIntervalMs(Context context) {
        return settingsGetLong("get_interval_ms", context, CaptureConfig.DEFAULT_INTERVAL_MS);
    }

    // 儲存拍照間隔（毫秒，委派 Python）。
    public static void setIntervalMs(Context context, long ms) {
        settingsSet("set_interval_ms", context, ms);
    }

    // 讀取解鎖電機後延遲開始拍照（毫秒）。
    public static long getTakeoffAutoStartDelayMs(Context context) {
        return settingsGetLong("get_takeoff_delay_ms", context,
                CaptureConfig.DEFAULT_TAKEOFF_AUTO_START_DELAY_MS);
    }

    // 儲存解鎖電機後延遲開始拍照（毫秒）。
    public static void setTakeoffAutoStartDelayMs(Context context, long ms) {
        settingsSet("set_takeoff_delay_ms", context, ms);
    }

    // 讀取 TCP client 飛控主機位址。
    public static String getFcTcpHost(Context context) {
        return settingsGetString("get_fc_tcp_host", context, "");
    }

    // 讀取 TCP client 飛控埠。
    public static int getFcTcpPort(Context context) {
        return settingsGetInt("get_fc_tcp_port", context, 5760);
    }

    // 讀取 USB serial baud rate。
    public static int getFcSerialBaud(Context context) {
        return settingsGetInt("get_fc_serial_baud", context, 57600);
    }

    // 讀取橫向照片方向設定。
    public static int getUserRotation(Context context) {
        return settingsGetInt("get_user_rotation", context, 1);
    }

    // 儲存橫向照片方向設定。
    public static void setUserRotation(Context context, int rotation) {
        settingsSet("set_user_rotation", context, rotation);
    }

    // 讀取是否正在相機拍照。
    public static boolean isRunning(Context context) {
        return settingsGetBool("is_running", context, false);
    }

    // 儲存相機拍照執行狀態。
    public static void setRunning(Context context, boolean running) {
        settingsSet("set_running", context, running);
    }

    // 讀取是否由使用者手動停止。
    public static boolean isStoppedByUser(Context context) {
        return settingsGetBool("is_stopped_by_user", context, false);
    }

    // 儲存使用者手動停止旗標。
    public static void setStoppedByUser(Context context, boolean stopped) {
        settingsSet("set_stopped_by_user", context, stopped);
    }

    // 讀取已拍攝張數。
    public static long getCaptureCount(Context context) {
        return settingsGetLong("get_capture_count", context, 0L);
    }

    // 儲存已拍攝張數。
    public static void setCaptureCount(Context context, long count) {
        settingsSet("set_capture_count", context, count);
    }

    // 讀取最後一次錯誤訊息。
    public static String getLastError(Context context) {
        return settingsGetString("get_last_error", context, "");
    }

    // 儲存最後一次錯誤訊息。
    public static void setLastError(Context context, String error) {
        settingsSet("set_last_error", context, error == null ? "" : error);
    }

    // ---------- 容量管理（ocean_app.storage） ----------

    // 呼叫 Python 容量管理，在拍照前必要時隨機刪除舊照片；成功回傳 null。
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

    // 把拍好的照片路徑登記到 Python 容量管理清單。
    public static void storageRegister(Context context, String path) {
        try {
            module("ocean_app.storage").callAttr("register_captured", context, path);
        } catch (Exception e) {
            Log.e(TAG, "storageRegister failed", e);
        }
    }

    // 要求 Python 正規化照片 EXIF 方向（不重新壓縮 JPEG）。
    public static void storageNormalizeExif(Context context, String path, int rotation) {
        try {
            module("ocean_app.storage")
                    .callAttr("normalize_landscape_exif", context, path, rotation);
        } catch (Exception e) {
            Log.e(TAG, "storageNormalizeExif failed", e);
        }
    }

    // 透過 Python 讀取圖片寬高（回傳 [width, height]）。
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

    // 檢查 Android 是否已授予所有檔案存取權（實作在 Python storage）。
    public static boolean storageHasAllFilesPermission(Context context) {
        try {
            return module("ocean_app.storage")
                    .callAttr("has_all_files_permission", context).toBoolean();
        } catch (Exception e) {
            Log.e(TAG, "storageHasAllFilesPermission failed", e);
            return false;
        }
    }

    // 透過 Python 判斷寬高是否符合 50MP 範圍。
    public static boolean storageIs50Mp(int width, int height) {
        try {
            return module("ocean_app.storage")
                    .callAttr("is_50mp", width, height).toBoolean();
        } catch (Exception e) {
            Log.e(TAG, "storageIs50Mp failed", e);
            return false;
        }
    }

    // 取得 Python 回傳的相機照片目錄路徑。
    public static String storageCameraDir() {
        try {
            PyObject result = module("ocean_app.storage").callAttr("camera_dir");
            return result == null ? null : result.toString();
        } catch (Exception e) {
            Log.e(TAG, "storageCameraDir failed", e);
            return null;
        }
    }

    // ---------- 辨識結果上傳（ocean_app.upload） ----------

    // 呼叫 Python 正規化上傳伺服器位址；格式錯誤回傳 null。
    public static String uploadNormalizeServer(String input) {
        try {
            PyObject result = module("ocean_app.upload")
                    .callAttr("normalize_server_address", input == null ? "" : input);
            if (result == null) return null;
            String value = result.toString();
            return (value == null || value.isEmpty()) ? null : value;
        } catch (Exception e) {
            Log.e(TAG, "uploadNormalizeServer failed", e);
            return null;
        }
    }

    // 取得 Python 目前設定的上傳伺服器位址（IP:port）。
    public static String uploadGetServerAddress(Context context) {
        try {
            PyObject result = module("ocean_app.upload")
                    .callAttr("get_server_address", context);
            String value = result == null ? "" : result.toString();
            return (value == null || value.isEmpty())
                    ? AppPreferences.DEFAULT_UPLOAD_SERVER : value;
        } catch (Exception e) {
            Log.e(TAG, "uploadGetServerAddress failed", e);
            return AppPreferences.DEFAULT_UPLOAD_SERVER;
        }
    }

    // 取得 Python 目前設定下的上傳 URL 前綴。
    public static String uploadGetUploadEndpoint(Context context) {
        try {
            PyObject result = module("ocean_app.upload")
                    .callAttr("get_upload_endpoint", context);
            String value = result == null ? "" : result.toString();
            return (value == null || value.isEmpty())
                    ? "http://" + AppPreferences.DEFAULT_UPLOAD_SERVER + "/upload" : value;
        } catch (Exception e) {
            Log.e(TAG, "uploadGetUploadEndpoint failed", e);
            return "http://" + AppPreferences.DEFAULT_UPLOAD_SERVER + "/upload";
        }
    }

    // 將檔案路徑交給 Python 背景上傳佇列。
    public static boolean uploadEnqueue(Context context, String path) {
        try {
            return module("ocean_app.upload")
                    .callAttr("enqueue", context, path).toBoolean();
        } catch (Exception e) {
            Log.e(TAG, "uploadEnqueue failed", e);
            return false;
        }
    }

    // 呼叫 Python HTTP GET /health 測試連線，回傳結果文字。
    public static String uploadTestConnection(Context context) {
        try {
            PyObject result = module("ocean_app.upload")
                    .callAttr("test_connection", context);
            return result == null ? "連線失敗：Python 無回應" : result.toString();
        } catch (Exception e) {
            Log.e(TAG, "uploadTestConnection failed", e);
            return "連線失敗：Python 執行失敗（" + e.getMessage() + "）";
        }
    }
}
