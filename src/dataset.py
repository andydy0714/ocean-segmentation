"""資料集：讀取影像與多類別遮罩，提供訓練用的裁切與擴增。"""
import random
from pathlib import Path

import numpy as np
import torch
from PIL import Image
from torch.utils.data import Dataset
from torchvision.transforms import functional as F

from config import IMAGENET_MEAN, IMAGENET_STD, MASK_IGNORE, NUM_CLASSES, OCEAN_INDEX

IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".bmp", ".tif", ".tiff"}


def find_pairs(images_dir, masks_dir):
    """回傳 (影像路徑, 遮罩路徑) 配對清單；遮罩與影像同名、副檔名 .png。"""
    images_dir = Path(images_dir) #把傳進來的路徑轉成 Path 物件，這樣後面能用 / 拼路徑。
    masks_dir = Path(masks_dir)
    pairs, missing = [], 0
    for p in sorted(images_dir.rglob("*")):
        #rglob("*") 會遞迴掃描 images_dir 下所有檔案（包括子資料夾),sorted 讓順序固定，方便重現結果
        if p.suffix.lower() not in IMAGE_EXTS: #取副檔名並轉小寫 .JPG->.jpg
            continue
        m = masks_dir / (p.stem + ".png") #拼出對應的遮罩路徑。規則是「遮罩和影像同名，但副檔名固定為 .png」
        if m.exists(): #遮罩存在就加入配對；不存在就 missing += 1 計數。
            pairs.append((p, m))
        else:
            missing += 1
    return pairs, missing #回傳


def group_key(stem: str) -> str:
    """用檔名前綴當場景分組，避免同一段影片同時出現在訓練與驗證集。"""
    return stem.split("_")[0] if "_" in stem else stem #picture_1.jpg -> picture


def split_pairs(pairs, val_frac=0.15, seed=42, by_group=True):
    #驗證集佔15%, seed=42固定隨機種子，每次切分結果一樣，方便重現。by_group=True：預設按場景分組切分。
    """依場景切分資料"""
    rng = random.Random(seed) #建立獨立的隨機數產生器物件
    if by_group:
        groups = {}
        """
        groups = {
        "scene01": [(img,msk), (img,msk), ...],
        "scene02": [...],
        }
        """
        for pair in pairs:  #逐個pair處理
            groups.setdefault(group_key(pair[0].stem), []).append(pair)
            #key 不存在 → 先建立空 list [] 放進去,再回傳它,存在就回傳list
        keys = list(groups) #取group的場景清單,鍵
        rng.shuffle(keys) #隨機打亂順序
        n_val = max(1, int(round(len(keys) * val_frac))) if len(keys) > 1 else 0
        #計算驗證集要拿的場景
        val_keys = set(keys[:n_val]) #取前n_val個場景當驗證集,轉set加快查詢速度
        train = [] #要訓練的pair
        for k in keys:                    # 每個場景
            if k not in val_keys:         # 不是驗證場景
                for p in groups[k]:       # 該場景每個 pair
                    train.append(p)       # 收進 train
        val = [] #驗證集pair
        for k in val_keys:          # 只遍歷驗證場景
            for p in groups[k]:     # 每個 pair
                val.append(p)
    else: #逐筆隨機切分,不考慮場景
        shuffled = pairs[:]
        rng.shuffle(shuffled)
        n_val = max(1, int(round(len(shuffled) * val_frac))) #算驗證的pair數量
        val = shuffled[:n_val] #前n_val對用來驗證
        train = shuffled[n_val:] #其他用來訓練
    return train, val #回傳pair路徑形式


class OceanSegDataset(Dataset): #多類別語意分割資料集（海洋 + 各種非海洋類別）
    """遮罩 PNG 的值：0=海洋、1..N-1=類別索引、128=忽略。

    這個類別只負責「把一張大圖與它的遮罩，轉成模型要吃的張量」：
    1. 隨機裁一塊 crop_size×crop_size（訓練）或從正中裁（驗證）
    2. 把遮罩的灰階值直接當成類別索引
    3. 做翻轉、亮度對比等擴增
    真正的損失計算在 train.py，這裡不處理 ignore 的加權。
    """

    def __init__(self, pairs, crop_size=512, training=True, object_sample_prob=0.5):
        # pairs：find_pairs() 回傳的 (影像路徑, 遮罩路徑) 清單
        # crop_size：模型一次看到的正方形邊長；設成 None 代表「整張原圖」，
        #            不裁切、不縮放（所有圖片必須同尺寸，否則無法組成 batch）
        # training：True 才做隨機裁切與擴增；驗證時固定中心裁切
        # object_sample_prob：有多少機率「以物件為中心」裁切，避免整張都是海
        self.pairs = pairs
        self.crop_size = crop_size
        self.training = training
        self.object_sample_prob = object_sample_prob

    def __len__(self):
        # DataLoader 會用這個長度決定一個 epoch 有幾個樣本
        return len(self.pairs)

    def _crop(self, img, mask):
        """把影像與遮罩用「完全相同的座標」裁成 crop_size×crop_size。

        crop_size 設成 None 時，直接回傳整張原圖，完全不裁切、不縮放。
        """
        if self.crop_size is None:
            return img, mask

        W, H = img.size
        c = self.crop_size

        # 圖比裁切框小的話，先等比例放大，否則後面的 random.randint(0, W-c) 會出錯
        if W < c or H < c:
            scale = max(c / W, c / H)
            img = img.resize((int(round(W * scale)), int(round(H * scale))), Image.BILINEAR),
            #等比例放大圖片, Image.BILINEAR雙線性插值，適合彩色圖，放大後較平滑
            mask = mask.resize(img.size, Image.NEAREST) # 遮罩用最近鄰，避免產生不存在的類別值,
            W, H = img.size

        if self.training:
            if random.random() < self.object_sample_prob: #0.5概率
                # 在縮小的遮罩上取樣，避免對 5000 萬畫素遮罩做全解析度掃描。
                # 這裡把「任何非海洋、且不是忽略」的像素都當成物件中心。
                small = np.asarray(
                    mask.resize((max(1, W // 8), max(1, H // 8)), Image.NEAREST) 
                    #把遮罩高寬縮小8倍
                    #np.asarray(mask) 把 PIL 影像轉成 NumPy 的 ndarray(多維陣列)
                )
                ys, xs = np.nonzero((small > OCEAN_INDEX) & (small != MASK_IGNORE)) #記錄不是ocean或ignore標簽的像素的布林陣列的坐標
                if len(ys) > 0:
                    i = random.randrange(len(ys)) # 隨機挑一個前景像素
                    cy, cx = int(ys[i]) * 8, int(xs[i]) * 8 # 還原回原圖座標
                    jitter = c // 4  #設定抖動幅度
                    # 以物件為中心，再左右上下抖動一點，避免每次裁到完全一樣的位置
                    x0 = int(np.clip(cx - c // 2 + random.randint(-jitter, jitter), 0, W - c))
                    y0 = int(np.clip(cy - c // 2 + random.randint(-jitter, jitter), 0, H - c))
                else:
                    # 這張遮罩完全沒有非海洋像素，退回純隨機裁切
                    x0 = random.randint(0, W - c)
                    y0 = random.randint(0, H - c)
            else: #沒隨機到也是純隨機裁切
                x0 = random.randint(0, W - c)
                y0 = random.randint(0, H - c)
        else:
            # 驗證/測試固定從正中央裁，讓每次評估的位置一致、分數可比較
            x0 = (W - c) // 2
            y0 = (H - c) // 2

        #裁切一張圖片
        img = img.crop((x0, y0, x0 + c, y0 + c))
        mask = mask.crop((x0, y0, x0 + c, y0 + c)) # 遮罩用同一組 x0/y0，答案才不會跟影像錯位
        return img, mask

    def __getitem__(self, idx): #回傳三個東西：影像張量、答案標籤、忽略遮罩
        img_path, mask_path = self.pairs[idx]
        img = Image.open(img_path).convert("RGB") # 統一轉成三通道 RGB
        mask = Image.open(mask_path).convert("L") # 遮罩是單通道灰階，值就是類別索引
        img, mask = self._crop(img, mask)

        m = np.asarray(mask)

        # 檢查，直接報錯，避免把舊資料當成「忽略」而默默訓練壞掉。
        if m.size > 0 and int(m.max()) > MASK_IGNORE:
            raise ValueError(
                f"遮罩 {mask_path.name} 含有 {int(m.max())}，超出多類別範圍。"
                f"請確認是用 labelme_to_mask.py 產生的遮罩（0..{NUM_CLASSES - 1}，忽略=128）。"
            )

        ignore = (m == MASK_IGNORE) # True 的像素不參與損失,NumPy 的「逐元素比較」,會產生一個和 m 同形狀的布林陣列;
        label = m.astype(np.int64) # 直接用灰階值當類別索引,PyTorch CrossEntropyLoss 強制要求 int64
        label[ignore] = OCEAN_INDEX # 忽略像素先填 0，避免索引越界；損失會用 ignore 排除

        if self.training:
            # 水平翻轉：影像、標籤、忽略遮罩要同步翻，否則答案會左右顛倒
            if random.random() < 0.5: # 50% 機率
                img = F.hflip(img) # 影像左右翻
                label = label[:, ::-1].copy() # label 左右翻
                ignore = ignore[:, ::-1].copy() # ignore 左右翻
            # 垂直翻轉：空拍/俯視畫面通常合理，比例設低一點
            if random.random() < 0.2:
                img = F.vflip(img)
                label = label[::-1, :].copy()
                ignore = ignore[::-1, :].copy()

        x = F.to_tensor(img) # PIL(H,W,3) -> Tensor(3,H,W)，數值縮到 0~1
        if self.training:
            # 顏色擾動：模擬不同光線、相機白平衡
            x = F.adjust_brightness(x, random.uniform(0.7, 1.3)) #調亮度
            x = F.adjust_contrast(x, random.uniform(0.7, 1.3))  #調對比
            x = F.adjust_saturation(x, random.uniform(0.7, 1.3)) #調飽和度
            # 偶爾模糊：模擬失焦、鏡頭水氣
            if random.random() < 0.3:
                x = F.gaussian_blur(x, kernel_size=3, sigma=random.uniform(0.3, 1.5))
        x = F.normalize(x, IMAGENET_MEAN, IMAGENET_STD) # 與預訓練模型相同的正規化

        # 回傳：影像、類別標籤、忽略遮罩。train.py 的損失函數會用到這三個
        return x, torch.from_numpy(label), torch.from_numpy(ignore)
