package com.ocean.segmentation;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;

import java.util.List;

/**
 * 手機最近定位輔助：照片 EXIF 沒有 GPS 時，作為上傳 metadata 的經緯度備援。
 * 只在已取得位置權限時讀取 last known location；失敗回傳 null，不影響上傳。
 */
public final class LocationHelper {

    // 工具類別建構子（禁止實例化）。
    private LocationHelper() {
    }

    // 取得目前已授權範圍內最新的一筆 last known location（GPS/Network/Passive）。
    public static Location getBestLocation(Context context) {
        if (context == null) return null;
        try {
            boolean fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                    == PackageManager.PERMISSION_GRANTED;
            boolean coarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                    == PackageManager.PERMISSION_GRANTED;
            if (!fine && !coarse) return null;
            LocationManager lm = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return null;
            Location best = null;
            List<String> providers = lm.getProviders(true);
            if (providers != null) {
                for (String provider : providers) {
                    try {
                        Location loc = lm.getLastKnownLocation(provider);
                        if (loc != null && (best == null || loc.getTime() > best.getTime())) {
                            best = loc;
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            return best;
        } catch (Exception e) {
            return null;
        }
    }
}
