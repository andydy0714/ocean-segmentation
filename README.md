# ocean-segmentation

海洋場景的多類別語意分割專案：對每張影像的像素分類，並把非海洋物件框出來。

支援約 300×400 小影格整張訓練，也支援 3840×2160 影格以 512×512 裁切訓練與貼片推論。完整命令參數及不同情況的操作方式請看 [UserManual.md](UserManual.md)。

## 類別

| 索引 | 名稱 | 說明 |
|---|---|---|
| 0 | `ocean` | 海洋（背景，不出框） |
| 1 | `sky` | 天空 |
| 2 | `fish` | 魚 |
| 3 | `boat` | 船 |
| 4 | `bird` | 鳥 |
| 5 | `net` | 漁網 |
| 6 | `other` | 其他非海洋物件 |

標註時只能使用上表的英文名稱；遮罩值就是類別索引，`128` 代表忽略。

## 資料夾

```
ocean-segmentation/
├─ src/                    程式
│  ├─ config.py            類別、路徑、遮罩編碼
│  ├─ dataset.py           資料集與擴增
│  ├─ train.py             訓練
│  ├─ predict.py           推論（小圖整張、大圖兩階段）
│  ├─ check_data.py        訓練前資料檢查
│  ├─ extract_frames.py    影片抽幀
│  └─ labelme_to_mask.py   標註 JSON → 遮罩 PNG
├─ data/                   影片、影格、照片、標註、遮罩
├─ models/                 訓練權重
├─ outputs/                推論結果
├─ UserManual.md           實際操作流程
```

## 快速開始（資料已備妥時）

```powershell
python src\extract_frames.py
python src\labelme_to_mask.py
python src\check_data.py --images data\frames --masks data\masks
python src\train.py --images data\frames --masks data\masks --crop-size 512 --batch-size 2
python src\predict.py --checkpoint models\run\best.pt --dir data\frames --out outputs
```
