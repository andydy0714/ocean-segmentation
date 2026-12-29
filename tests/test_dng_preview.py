# -*- coding: utf-8 -*-
"""DNG 預覽定位 Python 模組測試（合成 TIFF 驗證 LE/BE/strip/排除 RAW）。"""

import io
import pathlib
import struct
import sys
import tempfile
import unittest

from PIL import Image

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "android" / "app" / "src" / "main" / "python"))

from ocean_app import dng_preview  # noqa: E402


def make_jpeg():
    """產生一張小 JPEG bytes 供合成 DNG 使用。"""
    im = Image.new("RGB", (64, 48), (200, 30, 30))
    buf = io.BytesIO()
    im.save(buf, format="JPEG", quality=85)
    return buf.getvalue()


def build_dng(endian="<", strips=1, include_preview=True):
    """建立含 IFD0 LinearRaw 與 SubIFD JPEG 預覽的合成 TIFF/DNG。"""
    e = endian
    jpeg = make_jpeg()
    n0, n1 = 6, (8 if strips == 1 else 9)
    ifd0_off = 8
    ifd1_off = ifd0_off + (2 + 12 * n0 + 4)
    extra_off = ifd1_off + (2 + 12 * n1 + 4)
    p = extra_off
    bits_off = p
    p += 6
    p = (p + 3) & ~3
    offs_off = p
    p += 4 * strips
    cnts_off = p
    p += 4 * strips
    p = (p + 3) & ~3
    jpeg_off = p
    if strips == 1:
        offs, cnts = [jpeg_off], [len(jpeg)]
    else:
        half = len(jpeg) // 2
        offs, cnts = [jpeg_off, jpeg_off + half], [half, len(jpeg) - half]
    extra = struct.pack(e + "HHH", 8, 8, 8)
    extra += b"\x00" * (offs_off - (extra_off + len(extra)))
    extra += struct.pack(e + "I" * strips, *offs)
    extra += struct.pack(e + "I" * strips, *cnts)
    extra += b"\x00" * (jpeg_off - (extra_off + len(extra)))
    extra += jpeg

    def ent(tag, typ, count, value):
        if typ == 3 and count == 1:
            return struct.pack(e + "HHIHH", tag, 3, 1, value, 0)
        return struct.pack(e + "HHII", tag, typ, count, value)

    entries0 = [
        ent(0x0100, 4, 1, 8160),
        ent(0x0101, 4, 1, 6120),
        ent(0x0115, 3, 1, 3),
        ent(0x0106, 3, 1, 34892),  # LinearRaw
        ent(0x0112, 3, 1, 6),
        ent(0x014A, 4, 1, ifd1_off),
    ]
    entries1 = [
        ent(0x0100, 4, 1, 64),
        ent(0x0101, 4, 1, 48),
        ent(0x0102, 3, 3, bits_off),
        ent(0x0103, 3, 1, 7 if include_preview else 1),
        ent(0x0106, 3, 1, 6 if include_preview else 1),
        ent(0x0115, 3, 1, 3),
    ]
    if strips == 1:
        entries1 += [
            ent(0x0201, 4, 1, jpeg_off if include_preview else 0),
            ent(0x0202, 4, 1, len(jpeg) if include_preview else 0),
        ]
    else:
        entries1 += [
            ent(0x0111, 4, strips, offs_off),
            ent(0x0117, 4, strips, cnts_off),
            ent(0x0116, 4, 1, 24),
        ]
    header = (b"II" if endian == "<" else b"MM") + struct.pack(e + "HI", 42, ifd0_off)

    def mkifd(entries):
        return struct.pack(e + "H", len(entries)) + b"".join(entries) + struct.pack(e + "I", 0)

    return header + mkifd(entries0) + mkifd(entries1) + extra, jpeg


class DngPreviewTest(unittest.TestCase):
    """合成 DNG 預覽定位測試。"""

    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="ocean_dng_")

    def tearDown(self):
        import shutil
        shutil.rmtree(self.tmp, ignore_errors=True)

    def _write(self, name, data):
        path = pathlib.Path(self.tmp) / name
        path.write_bytes(data)
        return str(path)

    def _verify(self, data, jpeg):
        info = dng_preview.extract_preview_info(self._write("t.dng", data))
        self.assertGreaterEqual(len(info), 4)
        self.assertEqual(info[0], 6)
        self.assertEqual(info[1], 64)
        self.assertEqual(info[2], 48)
        seg_count = info[3]
        self.assertGreaterEqual(seg_count, 1)
        self.assertEqual(len(info), 4 + seg_count * 2)
        # 依 Python 回傳的 segments 組回 bytes，應等於原始 JPEG
        raw = b""
        with open(self._write("t.dng", data), "rb") as f:
            for i in range(seg_count):
                off = info[4 + i * 2]
                length = info[4 + i * 2 + 1]
                f.seek(off)
                raw += f.read(length)
        self.assertEqual(raw, jpeg)

    def test_little_endian(self):
        data, jpeg = build_dng("<")
        self._verify(data, jpeg)

    def test_big_endian(self):
        data, jpeg = build_dng(">")
        self._verify(data, jpeg)

    def test_strip_based(self):
        data, jpeg = build_dng("<", strips=2)
        self._verify(data, jpeg)

    def test_no_preview(self):
        data, _ = build_dng("<", include_preview=False)
        self.assertEqual(dng_preview.extract_preview_info(self._write("n.dng", data)), [])

    def test_invalid_file(self):
        self.assertEqual(dng_preview.extract_preview_info(self._write("x.dng", b"not dng")), [])
        self.assertEqual(dng_preview.extract_preview_info("/nonexistent/xx.dng"), [])


if __name__ == "__main__":
    unittest.main()
