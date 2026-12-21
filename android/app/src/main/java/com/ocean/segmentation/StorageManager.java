package com.ocean.segmentation;

import android.content.Context;
import android.os.Build;
import android.os.Environment;

/** Android 權限檢查外殼；實際容量管理策略已移到 Python ocean_app.storage。 */
public final class StorageManager {

    private StorageManager() {
    }

    public static boolean hasAllFilesPermission(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return true;
    }
}
