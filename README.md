# ocean-segmentation

海洋場景的物件偵測專案：用 **YOLO11n-OBB（旋轉框）** 找出魚、船、鳥、漁網等物件，輸出貼合物件的旋轉框與類別分數。

旋轉框特別適合長條狀的漁網，不會像軸對齊矩形那樣框住大量空白。

## 類別

| 索引 | 名稱 | 說明 |
|---|---|---|
| 0 | `fish` | 魚 |
| 1 | `boat` | 船 |
| 2 | `bird` | 鳥 |
| 3 | `net` | 漁網 |
| 4 | `other` | 其他非海洋物件 |

`ocean` 與 `sky` 是背景，不產生框。

## 目前模型

| 項目 | 數值 |
|---|---|
| 模型 | YOLO11n-OBB |
| 權重 | `models\obb\best.pt`，約 5.4MB |
| 參數 | 2.65M |
| 訓練 | 253 train / 45 val、imgsz 1280、100 epochs |
| 驗證 mAP50 | 0.65 |
| fish / boat / net AP50 | 0.529 / **0.880** / **0.540** |

> 旋轉框讓 net 的框更貼合；100 epochs 後 net AP50 為 0.540，仍低於舊的軸對齊偵測模型（0.706）。
> 實務上可先加 `--class-thr net=0.35` 提高召回；要再更準需要更多 net 資料或 YOLO11s-OBB。

## 資料夾

```
ocean-segmentation/
├─ src/
│  ├─ config.py            類別、路徑、預設參數
│  ├─ extract_frames.py    影片抽幀
│  ├─ labelme_to_obb.py    LabelMe JSON → YOLO-OBB txt（9 欄）
│  ├─ prepare_dataset.py   建立 OBB 資料集與 data.yaml
│  ├─ check_data.py        OBB 標籤格式與類別統計
│  ├─ train.py             訓練 YOLO-OBB
│  └─ predict.py           OBB 推論、畫旋轉框、存 JSON
├─ data/
│  ├─ videos/              原始影片
│  ├─ frames_5sec/         抽出的影格（4K jpg）
│  ├─ annotations/         LabelMe JSON
│  ├─ labels_5sec_obb/     YOLO-OBB 標籤（txt）
│  ├─ Inference_5sec/      推論用影格
│  ├─ yolo_obb_dataset/    訓練用 images/labels + data.yaml
│  └─ archive/             舊資料集與壓縮檔
├─ models/
│  ├─ obb/best.pt          正式 OBB 權重
│  ├─ legacy_yolo_detect/  舊軸對齊偵測權重（對照）
│  └─ legacy_deeplab/      舊語意分割權重（對照）
├─ outputs/                推論結果
├─ legacy/                 舊程式（deeplab / yolo_detect）
├─ UserManual.md           完整操作流程
└─ 程式導讀.md             程式閱讀順序
```

## 快速開始

```powershell
python src\extract_frames.py
python src\labelme_to_obb.py
python src\check_data.py
python src\prepare_dataset.py
python src\train.py
python src\predict.py --checkpoint models\obb\best.pt --dir data\Inference_5sec --out outputs --class-thr net=0.35
```

> 快速篩選**預設開啟**：1/8 解碼 + 480 判斷；沒有物件就跳過，且不寫任何檔案。
> 空圖約 28～32 ms/張；要全部走完整推論時加 `--no-prefilter`。

## 文件

- `UserManual.md`：從抽幀、標註、轉 OBB 標籤、訓練到推論的完整步驟
- `程式導讀.md`：七個程式的用途與閱讀順序

> `.gitignore` 排除了 `*.md`、資料、權重與 `legacy\`，這些內容只留在本機。
