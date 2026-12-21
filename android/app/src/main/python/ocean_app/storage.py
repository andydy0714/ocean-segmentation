"""OceanSeg Python 容量管理模組。

規則與原本 Java StorageManager 相同：
- 本服務拍的照片總容量 > 180GB 或手機剩餘空間 < 5GB 時，在拍照前刪除照片
- 只刪本服務記錄的照片，排除最新 3 張與 30 秒內修改的檔案，隨機挑一張刪除
- 每張新照片記錄到 captured_files，最多嘗試 30 次刪除
- 拍照後把 EXIF Orientation 正規化為橫向
"""

import os
import random
import time

from java import jclass

from ocean_app import settings

MAX_MEDIA_BYTES = 180 * 1024 * 1024 * 1024
MIN_FREE_BYTES = 5 * 1024 * 1024 * 1024
MIN_50MP_PIXELS = 40000000
MAX_50MP_PIXELS = 60000000
MAX_DELETE_ATTEMPTS = 30


def log(context, message):
    try:
        jclass("com.ocean.segmentation.SessionLog").log(context, str(message))
    except Exception:
        try:
            jclass("android.util.Log").i("OceanSegPy", str(message))
        except Exception:
            pass


def has_all_files_permission(context):
    try:
        return bool(jclass("android.os.Environment").isExternalStorageManager())
    except Exception:
        try:
            return True
        except Exception:
            return False


def camera_dir():
    try:
        Environment = jclass("android.os.Environment")
        dcim = Environment.getExternalStoragePublicDirectory("DCIM")
        return os.path.join(str(dcim.getAbsolutePath()), "Camera")
    except Exception:
        return "/storage/emulated/0/DCIM/Camera"


def free_bytes():
    try:
        Environment = jclass("android.os.Environment")
        stat = jclass("android.os.StatFs")(str(Environment.getExternalStorageDirectory().getAbsolutePath()))
        return int(stat.getAvailableBytes())
    except Exception:
        return 0


def read_size(path):
    """讀 JPEG 標頭取得 [width, height]（不整張解碼）。"""
    try:
        Options = jclass("android.graphics.BitmapFactory$Options")
        opts = Options()
        opts.inJustDecodeBounds = True
        jclass("android.graphics.BitmapFactory").decodeFile(str(path), opts)
        return [int(opts.outWidth), int(opts.outHeight)]
    except Exception:
        return [0, 0]


def is_50mp(width, height):
    pixels = int(width) * int(height)
    return MIN_50MP_PIXELS <= pixels <= MAX_50MP_PIXELS


def register_captured(context, path):
    try:
        files = settings.get_captured_files(context)
        path = str(path)
        if path not in files:
            files.append(path)
            settings.set_captured_files(context, files)
    except Exception:
        pass


def _choose_random_victim(files):
    if len(files) <= 3:
        return None
    entries = []
    for path in files:
        try:
            entries.append((os.path.getmtime(path), path))
        except Exception:
            pass
    entries.sort(reverse=True)
    now = time.time()
    eligible = [p for mtime, p in entries[3:] if now - mtime >= 30.0]
    if not eligible:
        return None
    return random.choice(eligible)


def prepare_for_capture(context):
    """拍照前容量檢查；成功回傳空字串，失敗回傳錯誤字串。"""
    if not has_all_files_permission(context):
        return "缺少「所有檔案存取權」權限"
    tracked = settings.get_captured_files(context)
    changed = False
    try:
        for _ in range(MAX_DELETE_ATTEMPTS):
            existing = [p for p in tracked if os.path.isfile(p)]
            if len(existing) != len(tracked):
                tracked = existing
                changed = True
            total = 0
            for p in existing:
                try:
                    total += os.path.getsize(p)
                except Exception:
                    pass
            free = free_bytes()
            if free >= MIN_FREE_BYTES and total <= MAX_MEDIA_BYTES:
                if changed:
                    settings.set_captured_files(context, tracked)
                return ""
            victim = _choose_random_victim(existing)
            if victim is None:
                if changed:
                    settings.set_captured_files(context, tracked)
                return ("儲存空間不足且沒有可刪除的舊照片（free=%dMB, managed=%dMB）"
                        % (free // (1024 * 1024), total // (1024 * 1024)))
            size = 0
            try:
                size = os.path.getsize(victim)
                os.remove(victim)
                deleted = True
            except Exception:
                deleted = False
            log(context, "storage delete %s %s size=%d"
                % ("OK" if deleted else "FAIL", victim, size))
            if deleted:
                tracked.remove(victim)
                changed = True
        if changed:
            settings.set_captured_files(context, tracked)
        return "容量不足，嘗試刪除舊照片後仍無法釋放足夠空間"
    except Exception as e:
        return "容量檢查失敗：" + str(e)


def normalize_landscape_exif(context, path, target_rotation):
    """Samsung 原廠相機可能寫入直向 EXIF Orientation，依實際像素改成橫向。"""
    try:
        width, height = read_size(path)
        if width <= 0 or height <= 0:
            return
        ExifInterface = jclass("android.media.ExifInterface")
        exif = ExifInterface(str(path))
        # TAG_ORIENTATION = "Orientation"；1=normal, 3=180, 6=90 CW, 8=270 CW
        old = int(exif.getAttributeInt("Orientation", 1))
        if width > height:
            desired = 3 if int(target_rotation) == 3 else 1
        else:
            desired = 8 if int(target_rotation) == 3 else 6
        if old != desired:
            exif.setAttribute("Orientation", str(desired))
            exif.saveAttributes()
            try:
                jclass("android.media.MediaScannerConnection").scanFile(
                    context, [str(path)], ["image/jpeg"], None)
            except Exception:
                pass
            log(context, "normalize EXIF orientation %d -> %d dims=%dx%d path=%s"
                % (old, desired, width, height, path))
    except Exception as e:
        log(context, "normalizeLandscapeExif failed: %s" % e)
