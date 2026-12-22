"""OceanSeg Python 容量管理模組。

規則與原本 Java StorageManager 相同：
- 本服務拍的照片總容量 > 180GB 或手機剩餘空間 < 5GB 時，在拍照前刪除照片
- 只刪本服務記錄的照片，排除最新 3 張與 30 秒內修改的檔案，隨機挑一張刪除
- 每張新照片記錄到 captured_files，最多嘗試 30 次刪除
- 拍照後把 EXIF Orientation 正規化為橫向
"""

import os
import random
import struct
import time

from java import jclass

from ocean_app import settings

MAX_MEDIA_BYTES = 180 * 1024 * 1024 * 1024
MIN_FREE_BYTES = 5 * 1024 * 1024 * 1024
MIN_50MP_PIXELS = 40000000
MAX_50MP_PIXELS = 60000000
MAX_DELETE_ATTEMPTS = 30


def log(context, message):
    """寫入 SessionLog 或 logcat，記錄容量管理事件。"""
    try:
        jclass("com.ocean.segmentation.SessionLog").log(context, str(message))
    except Exception:
        try:
            jclass("android.util.Log").i("OceanSegPy", str(message))
        except Exception:
            pass


def has_all_files_permission(context):
    """檢查 Android 是否已授予「所有檔案存取權」。"""
    try:
        return bool(jclass("android.os.Environment").isExternalStorageManager())
    except Exception:
        try:
            return True
        except Exception:
            return False


def camera_dir():
    """取得 Samsung 原廠相機輸出目錄（DCIM/Camera）。"""
    try:
        Environment = jclass("android.os.Environment")
        dcim = Environment.getExternalStoragePublicDirectory("DCIM")
        return os.path.join(str(dcim.getAbsolutePath()), "Camera")
    except Exception:
        return "/storage/emulated/0/DCIM/Camera"


def free_bytes():
    """取得手機內部儲存空間目前剩餘位元組。"""
    try:
        Environment = jclass("android.os.Environment")
        stat = jclass("android.os.StatFs")(str(Environment.getExternalStorageDirectory().getAbsolutePath()))
        return int(stat.getAvailableBytes())
    except Exception:
        return 0


def _read_dng_size(path):
    """解析 DNG/TIFF 標頭取得 [width, height]；失敗回傳 [0, 0]。"""
    try:
        with open(str(path), "rb") as f:
            header = f.read(8)
            if len(header) < 8 or header[:2] not in (b"II", b"MM"):
                return [0, 0]
            endian = "<" if header[:2] == b"II" else ">"
            if struct.unpack(endian + "H", header[2:4])[0] != 42:
                return [0, 0]
            ifd_off = struct.unpack(endian + "I", header[4:8])[0]
            f.seek(ifd_off)
            count_bytes = f.read(2)
            if len(count_bytes) < 2:
                return [0, 0]
            count = struct.unpack(endian + "H", count_bytes)[0]
            entries = f.read(count * 12)
            width = height = 0
            for i in range(count):
                off = i * 12
                if off + 12 > len(entries):
                    break
                tag, typ, cnt = struct.unpack(endian + "HHI", entries[off:off + 8])
                if tag not in (256, 257):
                    continue
                raw = entries[off + 8:off + 12]
                if typ == 3:  # SHORT
                    val = struct.unpack(endian + "H", raw[:2])[0]
                elif typ == 4:  # LONG
                    val = struct.unpack(endian + "I", raw)[0]
                else:
                    continue
                if tag == 256:
                    width = int(val)
                else:
                    height = int(val)
            return [width, height]
    except Exception:
        return [0, 0]


def read_size(path):
    """讀圖片標頭取得 [width, height]（JPEG 用 BitmapFactory、DNG 解析 TIFF）。"""
    if str(path).lower().endswith(".dng"):
        return _read_dng_size(path)
    try:
        Options = jclass("android.graphics.BitmapFactory$Options")
        opts = Options()
        opts.inJustDecodeBounds = True
        jclass("android.graphics.BitmapFactory").decodeFile(str(path), opts)
        result = [int(opts.outWidth), int(opts.outHeight)]
        if result[0] > 0 and result[1] > 0:
            return result
    except Exception:
        pass
    return _read_dng_size(path)


def is_50mp(width, height):
    """依寬高乘積判斷是否符合 50MP 範圍（40M~60M 像素）。"""
    pixels = int(width) * int(height)
    return MIN_50MP_PIXELS <= pixels <= MAX_50MP_PIXELS


def register_captured(context, path):
    """把拍好的照片加入 Python 管理清單。"""
    try:
        files = settings.get_captured_files(context)
        path = str(path)
        if path not in files:
            files.append(path)
            settings.set_captured_files(context, files)
    except Exception:
        pass


def _choose_random_victim(files):
    """從舊照片中排除最新 3 張與 30 秒內檔案後隨機挑一張刪除。"""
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
        # RAW(DNG) 多半是 50MP 專業模式格式，不改動原始檔的 EXIF 避免破壞 RAW
        if str(path).lower().endswith(".dng"):
            log(context, "skip EXIF normalize for DNG path=%s" % path)
            return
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
