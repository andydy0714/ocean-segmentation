# -*- coding: utf-8 -*-
"""Python ResultStore 檔案管理單元測試。"""

import os
import pathlib
import shutil
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "android" / "app" / "src" / "main" / "python"))

from ocean_app import result_store  # noqa: E402


class FakeFile:
    """模擬 Java File.getAbsolutePath。"""

    def __init__(self, path):
        self.path = path

    def getAbsolutePath(self):
        return self.path


class FakeContext:
    """模擬 Android Context 的儲存路徑介面。"""

    def __init__(self, base):
        self.base = base

    def getExternalFilesDir(self, kind):
        return FakeFile(self.base)


class ResultStoreTest(unittest.TestCase):
    """ResultStore Python 測試。"""

    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="ocean_result_")
        self.ctx = FakeContext(self.tmp)

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def test_dirs_and_migration(self):
        old = os.path.join(self.tmp, "seg_picture")
        os.makedirs(old)
        with open(os.path.join(old, "old.jpg"), "wb") as f:
            f.write(b"x")
        seg_dir = result_store.get_dir_path(self.ctx, "seg")
        self.assertEqual(seg_dir, os.path.join(self.tmp, "seg_image"))
        self.assertTrue(os.path.isdir(seg_dir))
        self.assertTrue(os.path.isfile(os.path.join(seg_dir, "old.jpg")))
        prev_dir = result_store.get_dir_path(self.ctx, "prev")
        auto_dir = result_store.get_dir_path(self.ctx, "auto")
        self.assertEqual(prev_dir, os.path.join(self.tmp, "prev_image"))
        self.assertEqual(auto_dir, os.path.join(self.tmp, "auto_capture_image"))

    def test_allocate_collision_and_list_sort(self):
        orig = result_store._timestamp_stem
        try:
            result_store._timestamp_stem = lambda: "20261229_111244_542"
            p1 = result_store.allocate_image_path(self.ctx, "seg", "seg")
            with open(p1, "wb") as f:
                f.write(b"a")
            p2 = result_store.allocate_image_path(self.ctx, "seg", "seg")
            with open(p2, "wb") as f:
                f.write(b"b")
            p3 = result_store.allocate_image_path(self.ctx, "seg", "seg")
            with open(p3, "wb") as f:
                f.write(b"d")
        finally:
            result_store._timestamp_stem = orig
        self.assertTrue(p1.endswith("seg_20261229_111244_542.jpg"))
        self.assertTrue(p2.endswith("seg_20261229_111244_542_1.jpg"))
        self.assertTrue(p3.endswith("seg_20261229_111244_542_2.jpg"))
        with open(os.path.join(self.tmp, "seg_image", "seg_20261229_111244_500.jpg"), "wb") as f:
            f.write(b"c")
        names = [os.path.basename(p) for p in result_store.list_images(self.ctx, "seg")]
        self.assertEqual(names, [
            "seg_20261229_111244_542_2.jpg",
            "seg_20261229_111244_542_1.jpg",
            "seg_20261229_111244_542.jpg",
            "seg_20261229_111244_500.jpg",
        ])

    def test_timing_json_cleanup_and_delete_pair(self):
        dir_path = result_store.get_dir_path(self.ctx, "prev")
        img = os.path.join(dir_path, "prev_x.jpg")
        json_path = os.path.join(dir_path, "prev_x.json")
        for p in (img, json_path):
            with open(p, "wb") as f:
                f.write(b"x")
        result_store.save_timing(img, "耗時:123ms")
        self.assertEqual(result_store.read_timing_or_empty(img), "耗時:123ms")
        result_store.delete_json_sidecar(img)
        self.assertFalse(os.path.exists(json_path))
        # cleanup_legacy_json 清掉殘留 JSON
        with open(json_path, "wb") as f:
            f.write(b"{}")
        result_store.cleanup_legacy_json(self.ctx)
        self.assertFalse(os.path.exists(json_path))
        result_store.delete_pair(img)
        self.assertFalse(os.path.exists(img))
        self.assertFalse(os.path.exists(os.path.join(dir_path, "prev_x.timing")))
        self.assertEqual(result_store.read_timing_or_empty(img), "")

    def test_prune_prev_count(self):
        dir_path = result_store.get_dir_path(self.ctx, "prev")
        for i in range(55):
            name = "prev_%03d.jpg" % i
            with open(os.path.join(dir_path, name), "wb") as f:
                f.write(b"x")
            with open(os.path.join(dir_path, "prev_%03d.timing" % i), "w") as f:
                f.write("t")
        result_store.prune_prev_count(dir_path)
        images = [os.path.basename(p) for p in result_store.list_images_in_dir(dir_path)]
        self.assertEqual(len(images), 50)
        self.assertEqual(images[0], "prev_054.jpg")
        self.assertEqual(images[-1], "prev_005.jpg")
        self.assertFalse(os.path.exists(os.path.join(dir_path, "prev_004.timing")))

    def test_prune_dir_by_size(self):
        dir_path = result_store.get_dir_path(self.ctx, "auto")
        for i in range(5):
            with open(os.path.join(dir_path, "cap_%d.jpg" % i), "wb") as f:
                f.write(b"x" * 100)
        result_store.prune_dir_by_size(dir_path, 250)
        images = [os.path.basename(p) for p in result_store.list_images_in_dir(dir_path)]
        self.assertEqual(images, ["cap_4.jpg", "cap_3.jpg"])
        self.assertTrue(os.path.isfile(os.path.join(self.tmp, "auto_capture_image", "cap_2.jpg")) is False)

    def test_after_saves_and_clear(self):
        prev_path = result_store.allocate_image_path(self.ctx, "prev", "prev")
        with open(prev_path, "wb") as f:
            f.write(b"img")
        result_store.after_prev_original_save(self.ctx, prev_path, "原圖")
        self.assertEqual(result_store.read_timing_or_empty(prev_path), "原圖")
        seg_path = result_store.allocate_image_path(self.ctx, "seg", "seg")
        with open(seg_path, "wb") as f:
            f.write(b"img")
        result_store.after_seg_save(self.ctx, seg_path)
        auto_path = result_store.allocate_image_path(self.ctx, "auto", "cap")
        with open(auto_path, "wb") as f:
            f.write(b"img")
        result_store.after_auto_capture_save(self.ctx, auto_path)
        result_store.clear_dir(self.ctx, True)
        self.assertEqual(result_store.list_images(self.ctx, "auto"), [])


if __name__ == "__main__":
    unittest.main()
