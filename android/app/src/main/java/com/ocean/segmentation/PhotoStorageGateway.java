package com.ocean.segmentation;

import android.content.Context;

/**
 * 照片容量／儲存 Gateway：封裝 Java 端呼叫 Python ocean_app.storage 的介面。
 * 容量上限與 50MP 規則單一來源在 Python storage.py，Java 不再重複定義常數。
 */
public final class PhotoStorageGateway {

    private final Context context;

    // 建立照片儲存 Gateway，保存 Application Context。
    public PhotoStorageGateway(Context context) {
        this.context = context.getApplicationContext();
    }

    // 檢查是否已授予所有檔案存取權。
    public boolean hasAllFilesPermission() {
        return PyBridge.storageHasAllFilesPermission(context);
    }

    // 拍照前容量檢查，必要時隨機刪除舊照片；成功回傳 null，失敗回傳錯誤字串。
    public String prepareForCapture() {
        return PyBridge.storagePrepare(context);
    }

    // 把拍好的照片路徑登記到 Python 容量管理清單。
    public void registerCaptured(String path) {
        PyBridge.storageRegister(context, path);
    }

    // 要求 Python 正規化照片 EXIF 方向（DNG 會跳過）。
    public void normalizeExif(String path, int rotation) {
        PyBridge.storageNormalizeExif(context, path, rotation);
    }

    // 透過 Python 讀取圖片寬高，回傳 [width, height]。
    public int[] readSize(String path) {
        return PyBridge.storageReadSize(path);
    }

    // 透過 Python 判斷寬高是否符合 50MP 範圍。
    public boolean is50Mp(int width, int height) {
        return PyBridge.storageIs50Mp(width, height);
    }

    // 取得 Python 回傳的相機照片目錄路徑。
    public String cameraDir() {
        return PyBridge.storageCameraDir();
    }
}
