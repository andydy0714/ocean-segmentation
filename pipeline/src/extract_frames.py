"""從影片抽幀並去重。

用法（預設讀 data/videos、寫 data/frames）：
    python src/extract_frames.py

指定其他路徑：
    python src/extract_frames.py --input 某資料夾 --out 另一個資料夾 --fps 1

為什麼要去重：
    影片每秒幾十張，很多影格幾乎一樣。全部留下來只會浪費硬碟，
    標註時也會一直看到重複畫面。這支程式用「平均雜湊」比對相鄰影格，
    太像的就跳過，只留下畫面有變化的張數。
"""
import argparse
import sys
from pathlib import Path

import cv2
import numpy as np

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

# 專案資料夾（pipeline/），讓預設路徑不依賴目前工作目錄
ROOT = Path(__file__).resolve().parent.parent
DATA_DIR = ROOT / "data"

# 認得的影片副檔名；不是這個清單裡的檔案會被忽略
VIDEO_EXTS = {".mp4", ".mov", ".avi", ".mkv", ".m4v", ".mpg", ".mpeg"}


def ahash(frame, size=16):
    """計算平均雜湊（average hash），用來快速判斷兩張影格像不像。

    做法：轉灰階 → 縮成 16×16 → 每個像素跟整張平均比較。
    比平均亮記 1，否則記 0，最後得到 16×16=256 個 bit。
    兩張畫面構圖一樣時，這 256 個 bit 會幾乎相同。
    """
    gray = cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY) # 顏色不重要，只看明暗結構
    small = cv2.resize(gray, (size, size), interpolation=cv2.INTER_AREA) # 縮小以消除細節
    return (small > small.mean()).astype(np.uint8) # 比平均亮 = 1


def hamming(a, b):
    """漢明距離：兩個雜湊有幾個 bit 不一樣。越小代表兩張圖越像。"""
    return int(np.count_nonzero(a != b))


def iter_videos(path):
    """接受單一影片檔或資料夾，回傳要處理的影片清單。"""
    path = Path(path)
    if path.is_file(): # 直接給一支影片
        return [path]
    # 給資料夾：遞迴找出所有副檔名符合的影片
    return sorted(p for p in path.rglob("*") if p.suffix.lower() in VIDEO_EXTS)


def extract_from_video(video, out_dir, fps, dedup, quality):
    """處理一支影片，回傳實際保留了幾張影格。"""
    cap = cv2.VideoCapture(str(video))
    if not cap.isOpened():
        print(f"  [失敗] 無法開啟：{video}")
        return 0

    # 影片本身的 fps；讀不到時假設 30，避免除以 0
    video_fps = cap.get(cv2.CAP_PROP_FPS) or 30.0

    # 只解碼需要取出的影格，並用平均雜湊和上一張保留畫面比對去重

    # 目標是每秒抽 fps 張，換算成「每幾幀取一張」
    step = max(1, int(round(video_fps / fps)))
    out_dir.mkdir(parents=True, exist_ok=True) # 輸出資料夾不存在就建立

    idx, kept, last_hash = 0, 0, None
    while True:
        # grab() 只解碼必要的部分，比 read() 快；
        # 真正要用的影格才 retrieve() 取出完整畫面
        if not cap.grab():
            break
        if idx % step == 0:
            ok, frame = cap.retrieve()
            if not ok:
                break
            h = ahash(frame)
            # 第一張一定留；之後只有「跟上一張保留的畫面差夠多」才留
            if last_hash is None or hamming(h, last_hash) > dedup:
                # 用「影片名_毫秒數」命名，之後訓練時會用影片名當場景分組
                ms = idx / video_fps * 1000.0
                out_name = f"{video.stem}_{int(ms):08d}.jpg"
                cv2.imwrite(str(out_dir / out_name), frame,
                            [cv2.IMWRITE_JPEG_QUALITY, quality])
                kept += 1
                last_hash = h # 只跟「最後保留的那張」比，避免慢慢漂移
        idx += 1
    cap.release()

    print(f"  {video.name}：讀到 {idx} 幀（{video_fps:.1f} fps）→ 保留 {kept} 張")
    return kept


# 主程式：掃描影片資料夾並逐支影片抽幀
def main():
    """主程式：解析參數並從影片或資料夾抽幀、去重後輸出 JPEG。"""
    # 解析影片來源、輸出資料夾、抽幀頻率與去重門檻
    ap = argparse.ArgumentParser()
    ap.add_argument("--input", default=str(DATA_DIR / "videos"), help="影片檔或資料夾")
    ap.add_argument("--out", default=str(DATA_DIR / "frames"), help="輸出影格資料夾")
    ap.add_argument("--fps", type=float, default=1.0, help="每秒抽幾張")
    ap.add_argument("--dedup", type=int, default=3,
                    help="去重門檻，越大越嚴格、保留影格越少")
    ap.add_argument("--quality", type=int, default=95, help="JPEG 品質")
    args = ap.parse_args()

    videos = iter_videos(args.input)
    if not videos:
        print(f"找不到影片：{args.input}")
        return

    # 逐支影片抽幀並累計輸出張數
    print(f"共 {len(videos)} 段影片")
    total = 0
    for v in videos:
        # 每支影片各自去重，不會把上一支的畫面拿來比
        total += extract_from_video(v, Path(args.out), args.fps, args.dedup, args.quality)

    print(f"完成，共輸出 {total} 張影格到 {args.out}")


if __name__ == "__main__":
    main()
