# 使用手冊

這份手冊整理目前 `src` 程式已實作的命令。請在專案根目錄 `D:\ocean-segmentation` 開啟 PowerShell 執行。需要 Python 套件時，先啟用專案虛擬環境：

```powershell
.\.venv\Scripts\Activate.ps1
```

任何程式都可以加 `--help` 查看該程式的參數，例如：

```powershell
python src\train.py --help
```

## 資料與類別

| 路徑 | 放置內容 |
|---|---|
| `data\videos` | 原始影片 |
| `data\frames` | 影片抽出的影格；可直接作為訓練影像 |
| `data\stills` | 相機拍攝的靜態照片 |
| `data\annotations` | X-AnyLabeling 產生的 JSON 標註 |
| `data\masks` | JSON 轉出的單通道類別遮罩 PNG |
| `models\run` | 訓練權重 `best.pt`、`last.pt` |
| `outputs` | 推論結果 |

目前類別索引由 `src\config.py` 定義，順序不要任意調整：

| 遮罩值 | 標註名稱 | 意義 |
|---:|---|---|
| 0 | `ocean` | 海洋背景；未標註區域預設也是 0 |
| 1 | `sky` | 天空 |
| 2 | `fish` | 魚或魚群 |
| 3 | `boat` | 船 |
| 4 | `bird` | 鳥 |
| 5 | `net` | 漁網 |
| 6 | `other` | 其他非海洋物件 |
| 128 | `ignore` | 忽略區，不參與訓練 |

選定一張圖片標註時，請把畫面裡所有要訓練的類別都標出來。漏標的像素會被當成 `ocean`。多邊形會把內部整片轉成該類別；魚群不要把魚點之間的海水圈進去。

## 操作步骤

### 1. 抽取影片影格

預設每秒抽一張，跳過相似畫面，輸出到 `data\frames`：

```powershell
python src\extract_frames.py
```

每 5 秒取樣，並提高去重門檻的例子：

```powershell
python src\extract_frames.py --input data\videos --out data\frames_5sec --fps 0.2 --dedup 8
```

只處理一支影片：

```powershell
python src\extract_frames.py --input data\videos\clip01.mp4 --out data\frames_clip01 --fps 0.333 --dedup 8
```

注意：`--fps 0.2` 約為每 5 秒抽一張；`--fps 0.333` 約為每 3 秒抽一張。`--dedup` 數值越大，保留條件越嚴格，留下的影格通常越少。程式只比較畫面相似度，不會判斷影格裡是否有物件。重跑時不會清除輸出資料夾裡舊影格；想要不同抽樣結果時，使用新的輸出資料夾。

### 2. 標註影格

在 X-AnyLabeling 開啟影格資料夾，用 Segment Anything 3(ViT-H) ,輔助產生輪廓或手動畫多邊形,輸入提示詞"boat.line.sky",點擊"發送",發送按鈕右側是模型置信度 ,line標簽後續改爲net,fish因爲模型無法自動推理所以需要手動標注。確認輪廓後按完成並指定 `fish`、`boat` 等類別。按 `Ctrl+S` 儲存；JSON 預設放圖片旁邊。若 JSON 在影格資料夾，後續轉換指令的 `--jsons` 就指定該資料夾。

### 3. JSON 轉遮罩

JSON 放在 `data\annotations` 時：

```powershell
python src\labelme_to_mask.py --jsons data\annotations --images data\frames --out data\masks
```

JSON 和圖片都在 `data\frames` 時：

```powershell
python src\labelme_to_mask.py --jsons data\frames --images data\frames --out data\masks
```

靜態照片標註的 JSON 放在 `data\annotations` 時：

```powershell
python src\labelme_to_mask.py --jsons data\annotations --images data\stills --out data\masks
```

遮罩要和原圖同名（副檔名 `.png`），例如 `clip01_001.jpg` 對應 `clip01_001.png`。多邊形內部會填上標籤索引，`ignore` 會填 128；未知標籤會警告並歸到 `other`。

### 4. 訓練前檢查配對和類別

檢查影片影格及遮罩：

```powershell
python src\check_data.py --images data\frames --masks data\masks
```

檢查靜態照片及遮罩：

```powershell
python src\check_data.py --images data\stills --masks data\masks
```

增加遮罩抽樣檢查數量：

```powershell
python src\check_data.py --images data\frames --masks data\masks --sample 100
```

確認成對數量大於 0、沒有錯誤遮罩值、重要類別確實有標註。`--sample` 是最多抽多少張遮罩來檢查，預設 50。

### 5. 訓練

**3840×2160 影格建議裁切 512×512 訓練**，與大圖推論時的預設貼片邊長一致。RTX 4060 Laptop 8GB 可先試 batch size 2；若 CUDA 記憶體不足改成 1：

```powershell
python src\train.py --images data\frames --masks data\masks --crop-size 512 --batch-size 2
```

```powershell
python src\train.py --images data\frames --masks data\masks --crop-size 512 --batch-size 1
```

約 300×400 的固定小影格可整張、不裁切訓練：

```powershell
python src\train.py --images data\frames --masks data\masks --full-image --batch-size 1
```

訓練完成的最佳權重預設在 `models\run\best.pt`，最後一輪權重是 `models\run\last.pt`。

### 6. 推論

推論單張影像：

```powershell
python src\predict.py --checkpoint models\run\best.pt --image data\frames\clip01_001.jpg --out outputs
```

推論整個資料夾：

```powershell
python src\predict.py --checkpoint models\run\best.pt --dir data\frames --out outputs
```

只推論某些類別的物件清單、輪廓和文字：

```powershell
python src\predict.py --checkpoint models\run\best.pt --dir data\frames --out outputs --classes fish,boat,bird
```

額外儲存非海洋機率圖，並在 overlay 填上半透明類別色：

```powershell
python src\predict.py --checkpoint models\run\best.pt --dir data\frames --out outputs --save-prob --fill
```

推論預設對長邊不超過 640 像素的影像整張處理；更大的影像（例如 3840×2160）會先粗篩候選區域，再用原始解析度貼片細分。**不要對 4K 影像隨意加 `--whole-image`**，這會一次把整張大圖放進模型，可能耗盡記憶體。

