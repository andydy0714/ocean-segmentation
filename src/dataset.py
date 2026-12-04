"""資料集：讀取影像與二值遮罩，提供訓練用的裁切與擴增。"""
import random
from pathlib import Path

import numpy as np
import torch
from PIL import Image
from torch.utils.data import Dataset
from torchvision.transforms import functional as F

from config import IMAGENET_MEAN, IMAGENET_STD, MASK_IGNORE, MASK_NON_OCEAN

IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".bmp", ".tif", ".tiff"}


def find_pairs(images_dir, masks_dir):
    """回傳 (影像路徑, 遮罩路徑) 配對清單；遮罩與影像同名、副檔名 .png。"""
    images_dir = Path(images_dir)
    masks_dir = Path(masks_dir)
    pairs, missing = [], 0
    for p in sorted(images_dir.rglob("*")):
        if p.suffix.lower() not in IMAGE_EXTS:
            continue
        m = masks_dir / (p.stem + ".png")
        if m.exists():
            pairs.append((p, m))
        else:
            missing += 1
    return pairs, missing


def group_key(stem: str) -> str:
    """用檔名前綴當場景分組，避免同一段影片同時出現在訓練與驗證集。"""
    return stem.split("_")[0] if "_" in stem else stem


def split_pairs(pairs, val_frac=0.15, seed=42, by_group=True):
    rng = random.Random(seed)
    if by_group:
        groups = {}
        for pair in pairs:
            groups.setdefault(group_key(pair[0].stem), []).append(pair)
        keys = list(groups)
        rng.shuffle(keys)
        n_val = max(1, int(round(len(keys) * val_frac))) if len(keys) > 1 else 0
        val_keys = set(keys[:n_val])
        train = [p for k in keys if k not in val_keys for p in groups[k]]
        val = [p for k in val_keys for p in groups[k]]
    else:
        shuffled = pairs[:]
        rng.shuffle(shuffled)
        n_val = max(1, int(round(len(shuffled) * val_frac)))
        val = shuffled[:n_val]
        train = shuffled[n_val:]
    return train, val


class OceanSegDataset(Dataset):
    """遮罩 PNG 的值：0 = 海洋、255 = 非海洋、128 = 忽略。"""

    def __init__(self, pairs, crop_size=512, training=True, object_sample_prob=0.5):
        self.pairs = pairs
        self.crop_size = crop_size
        self.training = training
        self.object_sample_prob = object_sample_prob

    def __len__(self):
        return len(self.pairs)

    def _crop(self, img, mask):
        W, H = img.size
        c = self.crop_size
        if W < c or H < c:
            scale = max(c / W, c / H)
            img = img.resize((int(round(W * scale)), int(round(H * scale))), Image.BILINEAR)
            mask = mask.resize(img.size, Image.NEAREST)
            W, H = img.size

        if self.training:
            if random.random() < self.object_sample_prob:
                # 在縮小的遮罩上取樣，避免對 5000 萬畫素遮罩做全解析度掃描
                small = np.asarray(
                    mask.resize((max(1, W // 8), max(1, H // 8)), Image.NEAREST)
                )
                ys, xs = np.nonzero(small == MASK_NON_OCEAN)
                if len(ys) > 0:
                    i = random.randrange(len(ys))
                    cy, cx = int(ys[i]) * 8, int(xs[i]) * 8
                    jitter = c // 4
                    x0 = int(np.clip(cx - c // 2 + random.randint(-jitter, jitter), 0, W - c))
                    y0 = int(np.clip(cy - c // 2 + random.randint(-jitter, jitter), 0, H - c))
                else:
                    x0 = random.randint(0, W - c)
                    y0 = random.randint(0, H - c)
            else:
                x0 = random.randint(0, W - c)
                y0 = random.randint(0, H - c)
        else:
            x0 = (W - c) // 2
            y0 = (H - c) // 2

        img = img.crop((x0, y0, x0 + c, y0 + c))
        mask = mask.crop((x0, y0, x0 + c, y0 + c))
        return img, mask

    def __getitem__(self, idx):
        img_path, mask_path = self.pairs[idx]
        img = Image.open(img_path).convert("RGB")
        mask = Image.open(mask_path).convert("L")
        img, mask = self._crop(img, mask)

        m = np.asarray(mask)
        label = (m == MASK_NON_OCEAN).astype(np.int64)
        ignore = m == MASK_IGNORE

        if self.training:
            if random.random() < 0.5:
                img = F.hflip(img)
                label = label[:, ::-1].copy()
                ignore = ignore[:, ::-1].copy()
            if random.random() < 0.2:
                img = F.vflip(img)
                label = label[::-1, :].copy()
                ignore = ignore[::-1, :].copy()

        x = F.to_tensor(img)
        if self.training:
            x = F.adjust_brightness(x, random.uniform(0.7, 1.3))
            x = F.adjust_contrast(x, random.uniform(0.7, 1.3))
            x = F.adjust_saturation(x, random.uniform(0.7, 1.3))
            if random.random() < 0.3:
                x = F.gaussian_blur(x, kernel_size=3, sigma=random.uniform(0.3, 1.5))
        x = F.normalize(x, IMAGENET_MEAN, IMAGENET_STD)

        return x, torch.from_numpy(label), torch.from_numpy(ignore)
