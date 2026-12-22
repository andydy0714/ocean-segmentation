"""從影片的指定時間區段密集抽出純海面影格，加入 frames_5sec 與空的 LabelMe JSON。

用法：
    python src\\extract_pure_ocean.py --video data\\videos\\xxx.mp4 --start 80.1 --end 80.7 --interval 0.1
    python src\\extract_pure_ocean.py --all          # 抽出目前已確認的純海區段

命名沿用 frames_5sec 的規則：影片名_毫秒數.jpg（毫秒補滿 8 位）。
空的 LabelMe JSON（shapes=[]）代表這張圖是純海、沒有任何要偵測的物件。
"""
import argparse
import json
import sys
from pathlib import Path

import cv2

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parent.parent
DATA_DIR = ROOT / "data"
VIDEOS_DIR = DATA_DIR / "videos"
FRAMES_DIR = DATA_DIR / "frames_5sec"
ANNOTATIONS_DIR = DATA_DIR / "annotations"

# 目前已人工確認的純海區段：(影片檔名, 開始秒, 結束秒, 間隔秒)
DEFAULT_RANGES = [
    ("D3_20260404153411_0012_D.mp4", 43.0, 43.6, 0.1),
    ("D3_20260404153411_0012_D.mp4", 80.1, 80.7, 0.1),
    ("D3_20260404152852_0010_D.mp4", 75.7, 76.5, 0.1),
    ("D3_20260411030155_0001_D.mp4", 45.0, 51.5, 0.25),
    ("D3_20260411030155_0001_D.mp4", 201.0, 203.5, 0.25),
    ("D3_20260411030155_0001_D.mp4", 1033.0, 1036.0, 0.25),
]


# 抽出單一影片指定時間區段的純海影格，同時建立空的 LabelMe JSON
def extract_range(video_path, start, end, interval, frames_dir, ann_dir):
    """從指定影片的起訖秒數區間依間隔抽取純海影格並寫入 LabelMe 空標註。"""
    # 開啟影片並準備依時間區段逐張取樣
    cap = cv2.VideoCapture(str(video_path))
    if not cap.isOpened():
        print(f"[失敗] 無法開啟：{video_path}")
        return 0
    width = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH))
    height = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))

    # 依固定間隔定位到指定毫秒數，存成 frames_5sec 命名格式
    created = 0
    t = start
    while t <= end + 1e-6:
        ms = int(round(t * 1000))
        out_name = f"{video_path.stem}_{ms:08d}.jpg"
        out_img = frames_dir / out_name
        out_json = ann_dir / f"{video_path.stem}_{ms:08d}.json"
        if out_img.exists():
            t += interval
            continue

        cap.set(cv2.CAP_PROP_POS_MSEC, ms)
        ok, frame = cap.read()
        if not ok or frame is None:
            print(f"  [跳過] 讀不到 {t:.2f}s")
            t += interval
            continue

        # 儲存影格並建立空的 LabelMe JSON（代表純海、無物件）
        if not cv2.imwrite(str(out_img), frame,
                           [cv2.IMWRITE_JPEG_QUALITY, 95]):
            print(f"  [失敗] 寫入 {out_img.name}")
            t += interval
            continue

        data = {
            "version": "4.3.4",
            "flags": {},
            "checked": False,
            "shapes": [],
            "imagePath": out_name,
            "imageData": None,
            "imageHeight": height,
            "imageWidth": width,
            "description": "",
        }
        out_json.write_text(json.dumps(data, ensure_ascii=False, indent=2),
                            encoding="utf-8")
        created += 1
        print(f"  + {out_name}")
        t += interval

    cap.release()
    return created


# 主程式：解析命令列參數後執行一或多個純海區段抽幀
def main():
    """主程式：處理單一影片區段或預設的多個純海區段。"""
    # 解析要抽幀的影片區段（或使用預設確認過的純海區段）
    ap = argparse.ArgumentParser()
    ap.add_argument("--video", help="單一影片檔")
    ap.add_argument("--start", type=float, help="開始秒數")
    ap.add_argument("--end", type=float, help="結束秒數")
    ap.add_argument("--interval", type=float, default=0.25, help="抽幀間隔（秒）")
    ap.add_argument("--all", action="store_true", help="抽出預設的純海區段")
    args = ap.parse_args()

    FRAMES_DIR.mkdir(parents=True, exist_ok=True)
    ANNOTATIONS_DIR.mkdir(parents=True, exist_ok=True)

    if args.all:
        ranges = DEFAULT_RANGES
    else:
        if not (args.video and args.start is not None and args.end is not None):
            ap.error("請提供 --video/--start/--end，或使用 --all")
        ranges = [(Path(args.video).name, args.start, args.end, args.interval)]

    total = 0
    for vname, start, end, interval in ranges:
        video_path = VIDEOS_DIR / vname
        print(f"影片：{vname}  區段 {start:.2f}～{end:.2f}s  間隔 {interval:.2f}s")
        total += extract_range(video_path, start, end, interval,
                               FRAMES_DIR, ANNOTATIONS_DIR)
    print(f"完成，新增 {total} 張純海影格到 {FRAMES_DIR}")


if __name__ == "__main__":
    main()
