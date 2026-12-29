"""OceanSeg 辨識結果檔案管理（Python 實作）。

原 Java ResultStore 的檔名、目錄遷移、列表排序、容量裁切、舊 JSON 清理與
timing 讀寫統一移到這裡；Java 只保留：
- 取得 Android Context 的檔案路徑（由本模組透過 context.getExternalFilesDir）
- Bitmap.compress(JPEG) / 寫入 JPEG bytes（Android API）

目錄：
- seg_image：自動儲存（上限 50GB）
- prev_image：主頁預覽歷史（最多 50 張）
- auto_capture_image：Camera2 自動拍照原圖（上限 150GB）
"""

import os
from datetime import datetime

DIR_NAME = "seg_image"
PREV_DIR_NAME = "prev_image"
AUTO_CAPTURE_DIR_NAME = "auto_capture_image"
OLD_DIR_NAME = "seg_picture"
MAX_PREV_IMAGES = 50
MAX_SEG_BYTES = 50 * 1024 * 1024 * 1024
MAX_AUTO_CAPTURE_BYTES = 150 * 1024 * 1024 * 1024
JPEG_QUALITY = 95


def _path_text(java_file):
    """把 Java File 或字串轉成檔案路徑字串。"""
    if java_file is None:
        return ""
    if hasattr(java_file, "getAbsolutePath"):
        try:
            return str(java_file.getAbsolutePath())
        except Exception:
            pass
    return str(java_file)


def _base_dir(context):
    """取得 App 專屬外部儲存根目錄；沒有外部儲存時退回內部 filesDir。"""
    try:
        base = context.getExternalFilesDir(None)
        path = _path_text(base)
        if path:
            return path
        base = context.getExternalFilesDir("")
        path = _path_text(base)
        if path:
            return path
    except Exception:
        pass
    try:
        path = _path_text(context.getFilesDir())
        if path:
            return path
    except Exception:
        pass
    return ""


def _dir_name(kind):
    """kind -> 目錄名稱。"""
    if kind == "prev":
        return PREV_DIR_NAME
    if kind == "auto":
        return AUTO_CAPTURE_DIR_NAME
    return DIR_NAME


def get_dir_path(context, kind="seg"):
    """取得指定類型目錄路徑，必要時建立目錄並遷移舊 seg_picture。"""
    base = _base_dir(context)
    if not base:
        return ""
    if kind == "prev":
        path = os.path.join(base, PREV_DIR_NAME)
    elif kind == "auto":
        path = os.path.join(base, AUTO_CAPTURE_DIR_NAME)
    else:
        path = os.path.join(base, DIR_NAME)
        old = os.path.join(base, OLD_DIR_NAME)
        if not os.path.isdir(path) and os.path.isdir(old):
            try:
                os.rename(old, path)
            except Exception:
                pass
    try:
        os.makedirs(path, exist_ok=True)
    except Exception:
        pass
    return path


def _stem(path):
    """去掉副檔名，取主檔名。"""
    name = os.path.basename(str(path))
    dot = name.rfind(".")
    return name[:dot] if dot >= 0 else name


def json_for(image_path):
    """同名 JSON 路徑（僅清理舊檔用）。"""
    path = str(image_path)
    return os.path.join(os.path.dirname(path), _stem(path) + ".json")


def timing_for(image_path):
    """同名 timing 路徑。"""
    path = str(image_path)
    return os.path.join(os.path.dirname(path), _stem(path) + ".timing")


def list_images_in_dir(dir_path):
    """列出目錄內 .jpg（依檔名新到舊排序），回傳路徑清單。"""
    if not dir_path or not os.path.isdir(dir_path):
        return []
    try:
        names = []
        for name in os.listdir(dir_path):
            lower = name.lower()
            if lower.endswith(".jpg") and os.path.isfile(os.path.join(dir_path, name)):
                names.append(name)
        names.sort(reverse=True)
        return [os.path.join(dir_path, name) for name in names]
    except Exception:
        return []


def list_images(context, kind="seg"):
    """列出指定類型目錄中的圖片路徑（新到舊）。"""
    return list_images_in_dir(get_dir_path(context, kind))


def delete_json_sidecar(image_path):
    """刪除指定圖片同名 .json（畫框後不保留 JSON）。"""
    if not image_path:
        return
    path = json_for(image_path)
    try:
        if os.path.isfile(path):
            os.remove(path)
    except Exception:
        pass


def cleanup_legacy_json(context):
    """清理 seg_image / prev_image 內舊版遺留的所有 .json。"""
    for kind in ("seg", "prev"):
        dir_path = get_dir_path(context, kind)
        if not dir_path or not os.path.isdir(dir_path):
            continue
        try:
            for name in os.listdir(dir_path):
                if name.lower().endswith(".json"):
                    full = os.path.join(dir_path, name)
                    if os.path.isfile(full):
                        os.remove(full)
        except Exception:
            pass


def save_timing(image_path, text):
    """寫入某張預覽圖的 .timing 文字。"""
    if not image_path:
        return
    try:
        with open(timing_for(image_path), "w", encoding="utf-8") as f:
            f.write("" if text is None else str(text))
    except Exception:
        pass


def read_timing_or_empty(image_path):
    """讀取 .timing 文字；不存在或失敗回傳空字串。"""
    if not image_path:
        return ""
    path = timing_for(image_path)
    try:
        with open(path, "r", encoding="utf-8") as f:
            return f.read()
    except Exception:
        return ""


def delete_pair(image_path):
    """同時刪除圖片、同名舊 JSON 與 timing 檔。"""
    if not image_path:
        return
    for path in (str(image_path), json_for(image_path), timing_for(image_path)):
        try:
            if os.path.isfile(path):
                os.remove(path)
        except Exception:
            pass


def clear_kind(context, kind):
    """清空指定類型目錄（seg/prev/auto）所有檔案。"""
    dir_path = get_dir_path(context, kind)
    if not dir_path or not os.path.isdir(dir_path):
        return
    try:
        for name in os.listdir(dir_path):
            full = os.path.join(dir_path, name)
            try:
                if os.path.isfile(full):
                    os.remove(full)
            except Exception:
                pass
    except Exception:
        pass


def clear_dir(context, auto_capture):
    """相容舊介面：清空 seg 或 auto 目錄所有檔案。"""
    clear_kind(context, "auto" if auto_capture else "seg")


def _timestamp_stem():
    """產生 yyyyMMdd_HHmmss_SSS 時間戳字串。"""
    now = datetime.now()
    return now.strftime("%Y%m%d_%H%M%S_") + "%03d" % (now.microsecond // 1000)


def allocate_image_path(context, kind, prefix):
    """在指定目錄配置不重名的 JPEG 路徑（prefix_yyyyMMdd_HHmmss_SSS[_n].jpg）。"""
    dir_path = get_dir_path(context, kind)
    if not dir_path:
        return ""
    stem = "%s_%s" % (prefix, _timestamp_stem())
    path = os.path.join(dir_path, stem + ".jpg")
    n = 1
    while os.path.exists(path):
        path = os.path.join(dir_path, "%s_%d.jpg" % (stem, n))
        n += 1
    return path


def prune_prev_count(dir_path):
    """prev_image 只保留最新 50 張，其餘刪除。"""
    images = list_images_in_dir(dir_path)
    for path in images[MAX_PREV_IMAGES:]:
        delete_pair(path)


def prune_dir_by_size(dir_path, max_bytes):
    """資料夾總大小超過上限時，從最舊圖片開始刪除（含同名 JSON/timing）。"""
    images = list_images_in_dir(dir_path)
    total = 0
    for image in images:
        try:
            total += os.path.getsize(image)
        except Exception:
            pass
        jpath = json_for(image)
        try:
            if os.path.isfile(jpath):
                total += os.path.getsize(jpath)
        except Exception:
            pass
    if total <= max_bytes:
        return
    for image in reversed(images):
        if total <= max_bytes:
            break
        size = 0
        try:
            size += os.path.getsize(image)
        except Exception:
            pass
        jpath = json_for(image)
        try:
            if os.path.isfile(jpath):
                size += os.path.getsize(jpath)
        except Exception:
            pass
        delete_pair(image)
        total -= size


def after_seg_save(context, image_path):
    """seg_image 寫檔後：刪同名 JSON 並檢查 50GB 上限。"""
    delete_json_sidecar(image_path)
    dir_path = get_dir_path(context, "seg")
    prune_dir_by_size(dir_path, MAX_SEG_BYTES)


def after_prev_result_save(context, image_path):
    """prev_image 畫框結果寫檔後：刪同名 JSON 並限制 50 張。"""
    delete_json_sidecar(image_path)
    dir_path = get_dir_path(context, "prev")
    prune_prev_count(dir_path)


def after_prev_original_save(context, image_path, timing):
    """prev_image 原圖預覽寫檔後：寫 timing 並限制 50 張。"""
    if timing is None or str(timing) == "":
        timing = "無耗時資訊"
    save_timing(image_path, timing)
    dir_path = get_dir_path(context, "prev")
    prune_prev_count(dir_path)


def after_auto_capture_save(context, image_path):
    """auto_capture_image 寫檔後：檢查 150GB 上限。"""
    dir_path = get_dir_path(context, "auto")
    prune_dir_by_size(dir_path, MAX_AUTO_CAPTURE_BYTES)
