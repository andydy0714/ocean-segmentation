package com.ocean.segmentation;

import android.content.Context;
import android.os.Build;
import android.os.Environment;

/** Android 權限檢查外殼；實際容量管理策略已移到 Python ocean_app.storage。 */
public final class StorageManager {

    // 工具類別建構子（禁止實例化）。
    private StorageManager() {
    }

    // 檢查 Android 11 以上是否已授予所有檔案存取權。
    public static boolean hasAllFilesPermission(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return true;
    }
}
