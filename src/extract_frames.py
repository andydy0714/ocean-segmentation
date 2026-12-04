"""從影片抽幀並去重。

用法（預設讀 data/videos、寫 data/frames）：
    python src/extract_frames.py

指定其他路徑：
    python src/extract_frames.py --input 某資料夾 --out 另一個資料夾 --fps 1
"""
import argparse
import sys
from pathlib import Path

import cv2
import numpy as np

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

VIDEO_EXTS = {".mp4", ".mov", ".avi", ".mkv", ".m4v", ".mpg", ".mpeg"}


def ahash(frame, size=16):
    gray = cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY)
    small = cv2.resize(gray, (size, size), interpolation=cv2.INTER_AREA)
    return (small > small.mean()).astype(np.uint8)


def hamming(a, b):
    return int(np.count_nonzero(a != b))


def iter_videos(path):
    path = Path(path)
    if path.is_file():
        return [path]
    return sorted(p for p in path.rglob("*") if p.suffix.lower() in VIDEO_EXTS)


def extract_from_video(video, out_dir, fps, dedup, quality):
    cap = cv2.VideoCapture(str(video))
    if not cap.isOpened():
        print(f"  [失敗] 無法開啟：{video}")
        return 0

    video_fps = cap.get(cv2.CAP_PROP_FPS) or 30.0
    step = max(1, int(round(video_fps / fps)))
    out_dir.mkdir(parents=True, exist_ok=True)

    idx, kept, last_hash = 0, 0, None
    while True:
        if not cap.grab():
            break
        if idx % step == 0:
            ok, frame = cap.retrieve()
            if not ok:
                break
            h = ahash(frame)
            if last_hash is None or hamming(h, last_hash) > dedup:
                ms = idx / video_fps * 1000.0
                cv2.imwrite(str(out_dir / f"{video.stem}_{int(ms):08d}.jpg"), frame,
                            [cv2.IMWRITE_JPEG_QUALITY, quality])
                kept += 1
                last_hash = h
        idx += 1
    cap.release()

    print(f"  {video.name}：讀到 {idx} 幀（{video_fps:.1f} fps）→ 保留 {kept} 張")
    return kept


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--input", default="data/videos")
    ap.add_argument("--out", default="data/frames")
    ap.add_argument("--fps", type=float, default=1.0)
    ap.add_argument("--dedup", type=int, default=3,
                    help="去重門檻，越小越嚴格；畫面變化少可調大")
    ap.add_argument("--quality", type=int, default=95)
    args = ap.parse_args()

    videos = iter_videos(args.input)
    if not videos:
        print(f"找不到影片：{args.input}")
        return

    print(f"共 {len(videos)} 段影片")
    total = 0
    for v in videos:
        total += extract_from_video(v, Path(args.out), args.fps, args.dedup, args.quality)

    print(f"完成，共輸出 {total} 張影格到 {args.out}")


if __name__ == "__main__":
    main()
