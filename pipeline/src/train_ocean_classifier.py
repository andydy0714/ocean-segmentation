"""訓練純海／有物件二元分類器（MobileNetV3-Small）。

資料：data/frames_5sec 的圖片 + data/labels_5sec_obb 的標籤
  - 標籤檔為空（0 個框）→ ocean (0)
  - 標籤檔有框          → object (1)

切分（避免同一段連續畫面同時出現在訓練與測試）：
  - test：整支 D3_20260404153411_0012_D 影片
  - 其餘影片：部分時間區段給 val，其餘 train

輸出：
  - models/classifier/mobilenetv3_small_ocean.pt
  - models/classifier/metrics.json
"""
import argparse
import json
import sys
from pathlib import Path

import numpy as np
from PIL import Image

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parent.parent
DATA_DIR = ROOT / "data"
FRAMES_DIR = DATA_DIR / "frames_5sec"
LABELS_DIR = DATA_DIR / "labels_5sec_obb"
MODELS_DIR = ROOT / "models" / "classifier"

IMG_SIZE = 224
TEST_VIDEO = "D3_20260404153411_0012_D"
VAL_VIDEO = "D3_20260411030155_0001_D"

# 以「整段純海時間窗」分配到 train / val / test，避免同一小段幾乎相同的畫面
# 同時出現在訓練與測試。
OCEAN_WINDOWS = {
    "train": [
        ("D3_20260411030155_0001_D", 45000, 51500),
        ("D3_20260404153411_0012_D", 43000, 43600),
        ("D3_20260404152852_0010_D", 75700, 76500),
        ("D3_20260404153411_0012_D", 80000, 80800),
    ],
    "val": [
        ("D3_20260411030155_0001_D", 201000, 203500),
    ],
    "test": [
        ("D3_20260411030155_0001_D", 1033000, 1036000),
    ],
}


# 依影片與時間窗，決定某張純海影格應分到 train / val / test
def ocean_split_for(sample):
    """依約定比例將檔案清單切成訓練集與驗證集。"""
    for split, windows in OCEAN_WINDOWS.items():
        for video, start_ms, end_ms in windows:
            if sample["video"] == video and start_ms <= sample["ms"] <= end_ms:
                return split
    return None


# 讀取 YOLO 標籤檔：空檔代表純海，有內容代表有物件
def is_object_label(label_path):
    """判斷標籤檔是否含有任何物件框（空標籤視為純海）。"""
    if not label_path.exists():
        return None
    return bool(label_path.read_text(encoding="utf-8").strip())


# 前處理：整張圖等比縮放並補灰邊成正方形（Android 端使用相同做法）
def letterbox_image(path):
    """整張圖等比縮到 224 長邊，灰色 padding 成 224×224。"""
    img = Image.open(path).convert("RGB")
    w, h = img.size
    scale = IMG_SIZE / max(w, h)
    nw = max(1, int(round(w * scale)))
    nh = max(1, int(round(h * scale)))
    img = img.resize((nw, nh), Image.BILINEAR)
    canvas = Image.new("RGB", (IMG_SIZE, IMG_SIZE), (114, 114, 114))
    canvas.paste(img, ((IMG_SIZE - nw) // 2, (IMG_SIZE - nh) // 2))
    return np.asarray(canvas, dtype=np.uint8)


# 從檔名剖析影片名稱與毫秒時間（例如 xxx_00045000 → xxx, 45000）
def parse_stem(stem):
    """從檔名解析分組與影格編號，供切分時避免資料洩漏。"""
    video, ms_text = stem.rsplit("_", 1)
    try:
        ms = int(ms_text)
    except ValueError:
        ms = 0
    return video, ms


ALL_OCEAN_WINDOWS = [
    ("D3_20260404153411_0012_D", 43000, 43600),
    ("D3_20260404153411_0012_D", 80000, 80800),
    ("D3_20260404152852_0010_D", 75700, 76500),
    ("D3_20260411030155_0001_D", 45000, 51500),
    ("D3_20260411030155_0001_D", 201000, 203500),
    ("D3_20260411030155_0001_D", 1033000, 1036000),
]


# 建立資料清單與 train/val/test 切分
def build_split(deploy=False):
    """建立分類器訓練所需的 train/val 樣本清單。"""
    samples = []
    for label_path in sorted(LABELS_DIR.glob("*.txt")):
        stem = label_path.stem
        img_path = FRAMES_DIR / (stem + ".jpg")
        if not img_path.exists():
            continue
        is_obj = is_object_label(label_path)
        if is_obj is None:
            continue
        samples.append({
            "stem": stem,
            "video": parse_stem(stem)[0],
            "ms": parse_stem(stem)[1],
            "path": img_path,
            "label": 1 if is_obj else 0,
        })

    # 以影片＋時間窗切分
    train, val, test = [], [], []
    val_objects_by_video = []
    if deploy:
        # 部署模式：所有已知純海時間窗都拿來訓練，每個時間窗間隔抽 25% 當 val
        ocean_windows = []
        for video, start_ms, end_ms in ALL_OCEAN_WINDOWS:
            g = sorted([s for s in samples
                        if s["label"] == 0 and s["video"] == video
                        and start_ms <= s["ms"] <= end_ms],
                       key=lambda s: s["ms"])
            ocean_windows.append(g)
        for g in ocean_windows:
            for i, s in enumerate(g):
                if i % 4 == 3:
                    val.append(s)
                else:
                    train.append(s)

    for s in samples:
        if s["label"] == 0 and deploy:
            continue
        if s["label"] == 0:
            split = ocean_split_for(s)
            if split == "train":
                train.append(s)
            elif split == "val":
                val.append(s)
            elif split == "test":
                test.append(s)
            else:
                print(f"[警告] 純海幀不在任何時間窗，略過：{s['stem']}")
        elif s["video"] == TEST_VIDEO:
            test.append(s)
        elif s["video"] == VAL_VIDEO:
            val_objects_by_video.append(s)
        else:
            train.append(s)

    # video3 的物件幀：最後 20% 給 val
    if val_objects_by_video:
        val_objects_by_video.sort(key=lambda s: s["ms"])
        n_cut = int(len(val_objects_by_video) * 0.8)
        for i, s in enumerate(val_objects_by_video):
            (val if i >= n_cut else train).append(s)

    for name, items in (("train", train), ("val", val), ("test", test)):
        n_ocean = sum(1 for s in items if s["label"] == 0)
        print(f"{name}: {len(items)} 張（ocean {n_ocean}，object {len(items) - n_ocean}）"
              f"  videos={sorted(set(s['video'] for s in items))}")
    return train, val, test


# 主程式：建立資料切分、訓練分類器、選最佳 epoch 並輸出權重與指標
def main():
    """主程式：訓練 MobileNetV3-Small 純海分類器、評估並儲存 checkpoint。"""
    # 解析訓練參數與裝置
    ap = argparse.ArgumentParser()
    ap.add_argument("--epochs", type=int, default=30)
    ap.add_argument("--batch-size", type=int, default=16)
    ap.add_argument("--lr", type=float, default=3e-4)
    ap.add_argument("--out", default=str(MODELS_DIR))
    ap.add_argument("--deploy", action="store_true",
                    help="部署模式：所有已確認純海時間窗都納入訓練（每個時間窗抽 25%% 當 val）")
    args = ap.parse_args()

    import torch
    import torch.nn as nn
    from torch.utils.data import Dataset, DataLoader, WeightedRandomSampler
    from torchvision.models import mobilenet_v3_small, MobileNet_V3_Small_Weights

    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)

    train, val, test = build_split(deploy=args.deploy)

    # 先把所有圖片解碼並縮成 224×224 放記憶體，之後每個 epoch 不必重複解 4K JPEG
    print("預先解碼並縮放圖片...")
    all_items = train + val + test
    arrays = {}
    for s in all_items:
        arrays[s["stem"]] = letterbox_image(s["path"])

    # ImageNet 正規化參數（訓練與 Android 推論需一致）
    mean = torch.tensor([0.485, 0.456, 0.406]).view(3, 1, 1)
    std = torch.tensor([0.229, 0.224, 0.225]).view(3, 1, 1)

    # Dataset：回傳正規化後的 tensor；訓練時隨機做顏色/光線/翻轉增強
    class OceanDataset(Dataset):
        """純海/物件二分類資料集，回傳影像與二元標籤。"""
        # 初始化資料集與是否啟用增強
        def __init__(self, items, augment=False):
            """初始化資料集樣本清單、影像大小與前處理。"""
            self.items = items
            self.augment = augment

        # 回傳資料集樣本數
        def __len__(self):
            """回傳資料集樣本數量。"""
            return len(self.items)

        # 取出單張圖片：解碼、增強、正規化並回傳 (tensor, label)
        def __getitem__(self, idx):
            """載入指定索引的圖片並回傳正規化張量與標籤。"""
            s = self.items[idx]
            arr = arrays[s["stem"]]
            t = torch.from_numpy(arr.copy()).permute(2, 0, 1).float() / 255.0
            if self.augment:
                if torch.rand(1).item() < 0.5:
                    t = torch.flip(t, dims=[2])
                if torch.rand(1).item() < 0.3:
                    t = torch.flip(t, dims=[1])
                # 亮度 / 對比
                if torch.rand(1).item() < 0.8:
                    t = t * (0.6 + 1.0 * torch.rand(1).item())
                if torch.rand(1).item() < 0.6:
                    m = t.mean()
                    t = (t - m) * (0.6 + 0.8 * torch.rand(1).item()) + m
                # 飽和度
                if torch.rand(1).item() < 0.7:
                    gray = t.mean(dim=0, keepdim=True)
                    t = gray + (t - gray) * (0.4 + 1.2 * torch.rand(1).item())
                # gamma
                if torch.rand(1).item() < 0.6:
                    t = t.clamp(0.0, 1.0) ** (0.7 + 0.8 * torch.rand(1).item())
                t = t.clamp(0.0, 1.0)
                # 模擬水面陽光反射／亮帶
                if torch.rand(1).item() < 0.5:
                    yy = torch.linspace(-1.0, 1.0, IMG_SIZE).view(IMG_SIZE, 1)
                    xx = torch.linspace(-1.0, 1.0, IMG_SIZE).view(1, IMG_SIZE)
                    cx = -1.2 + 2.4 * torch.rand(1).item()
                    cy = -1.2 + 2.4 * torch.rand(1).item()
                    sx = 0.25 + 0.6 * torch.rand(1).item()
                    sy = 0.15 + 0.4 * torch.rand(1).item()
                    blob = torch.exp(-(((xx - cx) / sx) ** 2 + ((yy - cy) / sy) ** 2) / 2.0)
                    strength = 0.15 + 0.55 * torch.rand(1).item()
                    t = torch.clamp(t + blob.unsqueeze(0) * strength, 0.0, 1.0)
                # 輕微雜訊
                if torch.rand(1).item() < 0.3:
                    t = torch.clamp(t + torch.randn_like(t) * 0.02, 0.0, 1.0)
            t = (t - mean) / std
            return t, torch.tensor(s["label"], dtype=torch.float32)

    train_ds = OceanDataset(train, augment=True)
    val_ds = OceanDataset(val)
    test_ds = OceanDataset(test)

    # 以加權抽樣平衡純海/有物件兩個類別
    counts = [sum(1 for s in train if s["label"] == c) for c in (0, 1)]
    weights = [1.0 / max(1, counts[s["label"]]) for s in train]
    sampler = WeightedRandomSampler(weights, num_samples=len(train), replacement=True)
    train_loader = DataLoader(train_ds, batch_size=args.batch_size, sampler=sampler)
    val_loader = DataLoader(val_ds, batch_size=32, shuffle=False)
    test_loader = DataLoader(test_ds, batch_size=32, shuffle=False)

    # 載入 ImageNet 預訓練 MobileNetV3-Small，把分類頭改成單一 logit
    model = mobilenet_v3_small(weights=MobileNet_V3_Small_Weights.IMAGENET1K_V1)
    in_features = model.classifier[-1].in_features
    model.classifier[-1] = nn.Linear(in_features, 1)
    model.to(device)

    # 優化器與學習率排程；損失用二元交叉熵（輸出 sigmoid 後為有物件機率）
    optimizer = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=1e-4)
    scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, T_max=args.epochs)
    criterion = nn.BCEWithLogitsLoss()

    # 在指定 DataLoader 上推論，回傳 sigmoid 機率與真實標籤
    def predict_probs(loader):
        """對資料集批次推論並回傳每張圖片的物件機率。"""
        model.eval()
        probs, labels = [], []
        with torch.no_grad():
            for x, y in loader:
                x = x.to(device)
                logits = model(x).squeeze(1)
                probs.extend(torch.sigmoid(logits).cpu().numpy().tolist())
                labels.extend(y.numpy().tolist())
        return np.array(probs), np.array(labels, dtype=int)

    # 計算 ROC AUC（所有有物件機率大於純海機率的比例）
    def roc_auc(probs, labels):
        """計算二元分類的 ROC AUC 指標。"""
        pos = probs[labels == 1]
        neg = probs[labels == 0]
        if len(pos) == 0 or len(neg) == 0:
            return 0.0
        greater = (pos[:, None] > neg[None, :]).mean()
        ties = (pos[:, None] == neg[None, :]).mean()
        return float(greater + 0.5 * ties)

    # 依指定門檻計算混淆矩陣與純海／有物件召回率
    def metrics_at(probs, labels, threshold):
        """在指定門檻下計算準確率、召回率等分類指標。"""
        # p_obj >= threshold => object；< threshold => ocean
        pred_obj = probs >= threshold
        true_obj = labels == 1
        tp = int(np.sum(pred_obj & true_obj))
        fn = int(np.sum((~pred_obj) & true_obj))
        tn = int(np.sum((~pred_obj) & (~true_obj)))
        fp = int(np.sum(pred_obj & (~true_obj)))
        ocean_recall = tn / max(1, tn + fp)
        object_recall = tp / max(1, tp + fn)
        acc = (tp + tn) / max(1, len(labels))
        return {
            "threshold": float(threshold),
            "ocean_recall": ocean_recall,
            "object_recall": object_recall,
            "accuracy": acc,
            "tp": tp, "fn": fn, "tn": tn, "fp": fp,
        }

    # 門檻選擇：在不漏掉有物件圖片（object recall 達標）下，讓純海召回率最高
    def choose_threshold(probs, labels, min_object_recall=0.99):
        """依驗證集結果選擇符合需求的最佳分類門檻。"""
        # 在 object_recall 達標下，選 ocean_recall 最高的門檻
        best = None
        for thr in np.linspace(0.01, 0.99, 99):
            m = metrics_at(probs, labels, thr)
            if m["object_recall"] >= min_object_recall:
                key = (m["ocean_recall"], -thr)
                if best is None or key > best[0]:
                    best = (key, m)
        if best is not None:
            return best[1]
        # 沒有達標就退回平衡準確率最佳
        best_m = max(
            (metrics_at(probs, labels, thr) for thr in np.linspace(0.01, 0.99, 99)),
            key=lambda m: m["ocean_recall"] + m["object_recall"],
        )
        return best_m

    # 訓練迴圈：每個 epoch 用 val AUC 挑選最佳權重（AUC 不受門檻影響）
    best_score = (-1.0, -1e9)
    best_state = None
    best_epoch = 0
    history = []
    for epoch in range(1, args.epochs + 1):
        model.train()
        total_loss = 0.0
        n_seen = 0
        for x, y in train_loader:
            x, y = x.to(device), y.to(device)
            optimizer.zero_grad()
            logits = model(x).squeeze(1)
            loss = criterion(logits, y)
            loss.backward()
            optimizer.step()
            total_loss += float(loss.item()) * len(y)
            n_seen += len(y)
        scheduler.step()

        val_probs, val_labels = predict_probs(val_loader)
        auc = roc_auc(val_probs, val_labels)
        m = choose_threshold(val_probs, val_labels)
        val_loss = float(-np.mean(
            val_labels * np.log(np.clip(val_probs, 1e-7, 1.0)) +
            (1 - val_labels) * np.log(np.clip(1.0 - val_probs, 1e-7, 1.0))))
        print(f"epoch {epoch:02d} loss={total_loss / max(1, n_seen):.4f} "
              f"val_auc={auc:.4f} val_loss={val_loss:.4f} "
              f"ocean_recall={m['ocean_recall']:.3f} "
              f"object_recall={m['object_recall']:.3f} "
              f"thr={m['threshold']:.2f}")
        history.append({
            "epoch": epoch,
            "loss": total_loss / max(1, n_seen),
            "val_auc": auc,
            "val_loss": val_loss,
            "val": m,
        })
        if (auc, -val_loss) >= best_score:
            best_score = (auc, -val_loss)
            best_epoch = epoch
            best_state = {k: v.detach().cpu().clone() for k, v in model.state_dict().items()}

    # 載入最佳權重，輸出 val/test 指標與機率分布
    model.load_state_dict(best_state)
    val_probs, val_labels = predict_probs(val_loader)
    val_m = choose_threshold(val_probs, val_labels)
    thr = val_m["threshold"]
    test_probs, test_labels = predict_probs(test_loader)
    test_m = metrics_at(test_probs, test_labels, thr)
    val_ocean_probs = [round(float(p), 4) for p in val_probs[val_labels == 0]]
    val_object_probs = [round(float(p), 4) for p in val_probs[val_labels == 1]]

    # 儲存 PyTorch 權重（含前處理參數與門檻）和評估結果 JSON
    model_path = out_dir / "mobilenetv3_small_ocean.pt"
    torch.save({
        "state_dict": best_state,
        "img_size": IMG_SIZE,
        "threshold": thr,
        "mean": [0.485, 0.456, 0.406],
        "std": [0.229, 0.224, 0.225],
        "pad_value": 114,
    }, model_path)

    result = {
        "best_epoch": best_epoch,
        "threshold": thr,
        "val": val_m,
        "val_ocean_probs": val_ocean_probs,
        "val_object_probs_min": min(val_object_probs) if val_object_probs else None,
        "test": test_m,
        "test_ocean_probs": [round(float(p), 4) for p in test_probs[test_labels == 0]],
        "test_object_probs": [round(float(p), 4) for p in test_probs[test_labels == 1]],
        "history": history,
        "model": str(model_path),
    }
    (out_dir / "metrics.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    print("\n最佳 epoch:", best_epoch)
    print("val:", val_m)
    print("val ocean probs:", result["val_ocean_probs"])
    print("val object probs min:", result["val_object_probs_min"])
    print("test:", test_m)
    print("test ocean probs:", result["test_ocean_probs"])
    print("test object probs min/median:", min(result["test_object_probs"]),
          float(np.median(result["test_object_probs"])))
    print("模型:", model_path)


if __name__ == "__main__":
    main()
