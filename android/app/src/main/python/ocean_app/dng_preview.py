"""OceanSeg DNG/TIFF 預覽圖定位（Python 實作）。

Android BitmapFactory 無法直接解 50MP RAW(DNG)，但 Samsung 專業模式 DNG 會在
IFD0/SubIFD 內嵌 8-bit RGB/YCbCr JPEG 預覽圖。本模組只解析 TIFF 標頭，回傳預覽
JPEG 所在檔案的 offset/length 與方向/尺寸；實際 JPEG bytes 由 Java 依 offset 讀取，
避免把 11MB 預覽資料透過 Chaquopy 複製一份。

回傳格式（flat int list，無可用預覽時回傳空 list）：
    [orientation, width, height, segment_count, offset_0, length_0, ...]
"""

import os
import struct

MAX_PREVIEW_BYTES = 64 * 1024 * 1024
MAX_IFDS = 64

_TYPE_SIZES = {
    1: 1, 2: 1, 3: 2, 4: 4, 5: 8, 6: 1, 7: 1,
    8: 2, 9: 4, 10: 8, 11: 4, 12: 8, 13: 4,
    16: 8, 17: 8, 18: 8,
}


class _TiffReader:
    """TIFF 隨機讀取工具（支援 II/MM 大小端）。"""

    def __init__(self, f, file_size, little):
        self.f = f
        self.length = file_size
        self.little = little
        self.endian = "<" if little else ">"

    def in_range(self, off, size):
        return off >= 0 and size >= 0 and off <= self.length and size <= self.length - off

    def read_bytes(self, off, size):
        if not self.in_range(off, size) or size < 0 or size > MAX_PREVIEW_BYTES:
            return None
        self.f.seek(off)
        data = self.f.read(size)
        return data if len(data) == size else None

    def u16(self, off):
        data = self.read_bytes(off, 2)
        if data is None:
            return None
        return struct.unpack(self.endian + "H", data)[0]

    def u32(self, off):
        data = self.read_bytes(off, 4)
        if data is None:
            return None
        return struct.unpack(self.endian + "I", data)[0]

    def u64(self, off):
        data = self.read_bytes(off, 8)
        if data is None:
            return None
        return struct.unpack(self.endian + "Q", data)[0]


def _read_integral(reader, pos, typ):
    """讀取單一整數標籤值（非整數型別回傳 0）。"""
    try:
        if typ in (1, 6, 7):
            data = reader.read_bytes(pos, 1)
            return data[0] if data else 0
        if typ in (3, 8):
            v = reader.u16(pos)
            return 0 if v is None else v
        if typ in (4, 9, 13):
            v = reader.u32(pos)
            return 0 if v is None else v
        if typ in (16, 17, 18):
            v = reader.u64(pos)
            return 0 if v is None else v
    except Exception:
        return 0
    return 0


def _parse_ifd(reader, ifd_offset):
    """解析單一 IFD 的所有整數標籤與下一個 IFD 偏移。"""
    if not reader.in_range(ifd_offset, 2):
        return None
    count = reader.u16(ifd_offset)
    if count is None or count <= 0 or count > 4096:
        return None
    entries_start = ifd_offset + 2
    if not reader.in_range(entries_start, count * 12):
        return None
    tags = {}
    entry_bytes = reader.read_bytes(entries_start, count * 12)
    if entry_bytes is None:
        return None
    endian = reader.endian
    for i in range(count):
        pos = entries_start + i * 12
        tag, typ, n, val = struct.unpack(endian + "HHII", entry_bytes[i * 12:(i + 1) * 12])
        size = _TYPE_SIZES.get(typ, 0)
        if size <= 0 or n <= 0 or n > 4096:
            continue
        total = size * n
        if total <= 0 or total > 1024 * 1024:
            continue
        value_pos = pos + 8 if total <= 4 else val
        if not reader.in_range(value_pos, total):
            continue
        values = [_read_integral(reader, value_pos + k * size, typ) for k in range(n)]
        tags[tag] = values
    next_offset = 0
    next_pos = entries_start + count * 12
    if reader.in_range(next_pos, 4):
        nxt = reader.u32(next_pos)
        if nxt is not None:
            next_offset = nxt
    return {"tags": tags, "next": next_offset}


def _first(info, tag, default=0):
    vals = info["tags"].get(tag)
    return vals[0] if vals else default


def _check_jpeg_start(reader, offset):
    """確認指定 offset 開頭為 JPEG SOI(FFD8)。"""
    data = reader.read_bytes(offset, 2)
    return data is not None and len(data) == 2 and data[0] == 0xFF and data[1] == 0xD8


def _jpeg_segments_from_ifd(reader, info):
    """回傳 [(offset, length), ...] 候選 JPEG segments；不符則回傳 None。"""
    width = _first(info, 0x0100, 0)
    height = _first(info, 0x0101, 0)
    bits = _first(info, 0x0102, 0)
    compression = _first(info, 0x0103, 0)
    photometric = _first(info, 0x0106, 0)
    samples = _first(info, 0x0115, 0)
    if width <= 0 or height <= 0:
        return None
    # 排除 RAW CFA(32803)、LinearRaw(34892) 與 16-bit RAW
    if photometric in (32803, 34892):
        return None
    if bits > 8:
        return None
    if samples > 0 and samples < 3:
        return None
    has_jpeg_tag = 0x0201 in info["tags"] and 0x0202 in info["tags"]
    jpeg_strip = compression == 7
    if not has_jpeg_tag and not jpeg_strip:
        return None
    if not has_jpeg_tag and samples == 0 and photometric not in (2, 6):
        return None

    segments = None
    if has_jpeg_tag:
        off = _first(info, 0x0201, 0)
        length = _first(info, 0x0202, 0)
        if (off > 0 and length > 4 and length <= MAX_PREVIEW_BYTES
                and reader.in_range(off, length) and _check_jpeg_start(reader, off)):
            segments = [(off, length)]
    if segments is None and jpeg_strip:
        for off_tag, cnt_tag in ((0x0111, 0x0117), (0x0144, 0x0145)):
            offs = info["tags"].get(off_tag)
            cnts = info["tags"].get(cnt_tag)
            if not offs or not cnts or len(offs) != len(cnts):
                continue
            total = 0
            pairs = []
            ok = True
            for off, cnt in zip(offs, cnts):
                if cnt <= 0 or cnt > MAX_PREVIEW_BYTES:
                    ok = False
                    break
                total += cnt
                if total > MAX_PREVIEW_BYTES or not reader.in_range(off, cnt):
                    ok = False
                    break
                pairs.append((off, cnt))
            if ok and pairs and _check_jpeg_start(reader, pairs[0][0]):
                segments = pairs
                break
    if segments is None:
        return None
    return width, height, segments


def extract_preview_info(path):
    """解析 DNG/TIFF，回傳預覽 JPEG 位置與方向；找不到可用預覽回傳 []。"""
    try:
        file_path = str(path)
        if not os.path.isfile(file_path):
            return []
        file_size = os.path.getsize(file_path)
        if file_size < 16:
            return []
        with open(file_path, "rb") as f:
            head = f.read(8)
            if len(head) < 8:
                return []
            if head[:2] == b"II":
                little = True
            elif head[:2] == b"MM":
                little = False
            else:
                return []
            endian = "<" if little else ">"
            magic, ifd0 = struct.unpack(endian + "HI", head[2:8])
            if magic != 42 or ifd0 <= 0:
                return []
            reader = _TiffReader(f, file_size, little)
            queue = [ifd0]
            seen = set()
            best = None
            orientation = 1
            ifd0_parsed = False
            while queue and len(seen) < MAX_IFDS:
                off = queue.pop(0)
                if off <= 0 or off in seen:
                    continue
                seen.add(off)
                info = _parse_ifd(reader, off)
                if info is None:
                    continue
                if not ifd0_parsed:
                    o = _first(info, 0x0112, 1)
                    if 1 <= o <= 8:
                        orientation = o
                    ifd0_parsed = True
                for tag in (0x014A, 0x8769):
                    vals = info["tags"].get(tag)
                    if vals:
                        for v in vals:
                            if v > 0:
                                queue.append(v)
                if info["next"] > 0:
                    queue.append(info["next"])
                cand = _jpeg_segments_from_ifd(reader, info)
                if cand is not None:
                    width, height, segments = cand
                    if best is None or width * height > best[0] * best[1]:
                        best = (width, height, segments)
            if best is None:
                return []
            width, height, segments = best
            result = [int(orientation), int(width), int(height), int(len(segments))]
            for off, length in segments:
                result.extend([int(off), int(length)])
            return result
    except Exception:
        return []
