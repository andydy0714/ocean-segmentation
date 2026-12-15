# 操作手冊（YOLO-OBB 主線）

> 終端機要看到最前面有 `(.venv)`。如果沒有，先跑 `.\.venv\Scripts\Activate.ps1`。

---

## 資料夾

| 資料夾 | 放什麼 |
|---|---|
| `data\videos\` | 原始影片 |
| `data\frames_5sec\` | 抽出的影格（jpg） |
| `data\annotations\` | LabelMe / X-AnyLabeling 的 JSON |
| `data\labels_5sec_obb\` | 轉出的 YOLO-OBB 標籤（txt） |
| `data\Inference_5sec\` | 要推論的影格 |
| `data\yolo_obb_dataset\` | 訓練用 images/labels + data.yaml |
| `models\obb\best.pt` | 正式權重 |

---

## 第 1 步：抽幀

```powershell
python src\extract_frames.py --input data\videos --out data\frames_5sec --fps 0.2 --dedup 8
```

`--fps 0.2` 約每 5 秒一張；`--dedup` 越大越嚴格，留下的影格越少。

---

## 第 2 步：標註

用 X-AnyLabeling 開啟 `data\frames_5sec`，在物件上點一下讓 SAM 畫輪廓，存成同名 `.json`。

**只標這五類**：

| 標籤 | 類別 |
|---|---|
| `fish` | 魚 |
| `boat` | 船 |
| `bird` | 鳥 |
| `net` | 漁網 |
| `other` | 其他非海洋物件 |

- `ocean`、`sky` 是背景，**不用標**
- 不確定 → `ignore`
- 標籤名稱必須完全使用上表；其他名稱會被忽略

把 `.json` 放到 `data\annotations\`。

---

## 第 3 步：JSON → YOLO-OBB 標籤

```powershell
python src\labelme_to_obb.py
```

- 讀 `data\annotations\`，輸出 `data\labels_5sec_obb\`
- 多邊形會用最小外接旋轉矩形轉成 **4 個角點**
- ocean / sky / ignore 會跳過；未知標籤會印出警告

OBB 標籤每行 9 個數字：

```
3 0.10 0.20 0.80 0.22 0.79 0.24 0.09 0.22
```

`3` 是 class（net），後面是四個角點的 x,y（0～1）。

---

## 第 4 步：檢查標籤

```powershell
python src\check_data.py
```

確認：

- 缺少標籤檔 = 0
- 無效標籤行 = 0（每行必須 9 欄、座標 0～1、四點有面積）
- 每個類別的旋轉框數不是 0

---

## 第 5 步：建立 OBB 資料集

```powershell
python src\prepare_dataset.py
```

- 依 `data\val_5sec.txt` 切 train / val
- 用硬連結建立 `data\yolo_obb_dataset\images\{train,val}`
- 複製標籤到 `labels\{train,val}`
- 產生 `data.yaml`

---

## 第 6 步：訓練

```powershell
python src\train.py
```

常用參數：

```powershell
python src\train.py --epochs 50 --imgsz 1280 --batch 4
python src\train.py --epochs 100 --imgsz 1280 --batch 4
```

- 預設用 `models\obb\yolo11n-obb.pt` 當基礎權重
- 訓練輸出在 `models\obb\runs\train`
- 結束後最佳權重會複製到 `models\obb\best.pt`
- 測試時加 `--no-copy`，避免覆蓋正式權重

目前 100 epochs 的結果：mAP50 0.65；boat 0.880、fish 0.529、net 0.540。
net 仍比舊的軸對齊偵測模型難學，建議增加 net 樣本或改用 YOLO11s-OBB。

---

## 第 7 步：推論

單張：

```powershell
python src\predict.py --checkpoint models\obb\best.pt --image data\frames_5sec\clip01_001.jpg --out outputs
```

整個資料夾：

```powershell
python src\predict.py --checkpoint models\obb\best.pt --dir data\Inference_5sec --out outputs

python src\predict.py --checkpoint models\obb\best.pt --dir data\frames_5sec --out outputs_all
```

net 容易低於 0.5，建議單獨放寬：

```powershell
python src\predict.py --checkpoint models\obb\best.pt --dir data\Inference_5sec --out outputs --conf 0.5 --class-thr net=0.35
```

只看特定類別：

```powershell
python src\predict.py --checkpoint models\obb\best.pt --dir data\Inference_5sec --out outputs --classes fish,boat,net
```

速度優先（只存 JSON，不畫圖）：

```powershell
python src\predict.py --checkpoint models\obb\best.pt --dir data\Inference_5sec --out outputs --json-only
```

需要無損 overlay PNG 時再加 `--save-png`；預設只存 JPG（品質 95）。

快速篩選**預設開啟**：1/8 解碼 + 480 判斷 + conf 0.01。純海洋圖片會直接跳過完整推論。

```powershell
python src\predict.py --checkpoint models\obb\best.pt --dir data\Inference_5sec --out outputs --class-thr net=0.35 --prefilter
```

- 沒有物件 → 跳過完整 1280 推論，**不寫任何檔案（連 JSON 都沒有）**
- 有物件 → 才讀原圖跑完整推論
- **0 物件不生成 overlay、也不寫 JSON**；`--out` 資料夾不會自動清除舊檔，重跑前請先刪除或換新資料夾
- 實測 45 張驗證：**0 張有物件卻被跳過**，篩選約 28～32 ms/張
- 螢幕上會標示 `（快速篩選）`
- 想全部走完整推論：加 `--no-prefilter`
- 想更保守：`--prefilter-reduce 4 --prefilter-imgsz 640 --prefilter-conf 0.005`
- `--prefilter-reduce` 只支援 1/2、1/4、1/8；沒有 1/12。`reduce 8 + imgsz 480` 的模型輸入寬度已經是 480，不需要再設 12。

執行結束會分開顯示：

```
快速篩選（0 物件）：X 張，平均 28.0 ms/張
完整推論（含篩選）：Y 張，平均 160.0 ms/張
```

空圖只計入快速篩選的時間，不會把完整推論與存圖算進去。

**輸出**：

- `*_overlay.jpg`：旋轉框 + 類別色圓角標籤 + 黑色文字
- `*.json`：每個物件的 `polygon`（四點）、`box`（外接矩形）、類別、分數、`infer_seconds`

`infer_seconds` 是從讀圖、推論、畫框到輸出圖片的總時間（不含模型載入與熱機）。

> 不給 `--out` 就只印結果，不會建立任何資料夾；需要存檔時再指定 `--out`。

執行時每張顯示用時，最後印總計與平均。

---

## 模型與速度

| 項目 | 數值 |
|---|---|
| 模型 | YOLO11n-OBB |
| 權重 | 約 5.4MB |
| 參數 | 2.65M |
| 4K 推論 | 約 100～160 ms/張（含讀圖與輸出） |
| 驗證 mAP50 | 0.65 |

---

## 手機部署

1. 匯出 TFLite：`yolo export model=models\obb\best.pt format=tflite int8=True`
2. Android 用 TFLite / LiteRT，優先 GPU delegate，退回 NNAPI / CPU
3. 旋轉框輸出是 4 個角點，可直接畫多邊形
4. 實測目標：單張 4K 在 60 秒內（實際上會遠低於）

---

## 常見問題

**Q：推論顯示「找不到影像」？**
A：`--dir` 指到空資料夾。影格在 `data\frames_5sec` 或 `data\Inference_5sec`。

**Q：net 常常漏檢？**
A：先用 `--class-thr net=0.35`；再補 net 樣本、延長訓練或改用 YOLO11s-OBB。

**Q：為什麼不用軸對齊矩形？**
A：長網的軸對齊矩形會框住大量空白；OBB 的旋轉框貼合度好很多。

**Q：想回到舊的軸對齊偵測或語意分割？**
A：舊程式在 `legacy\yolo_detect\`、`legacy\deeplab\`；權重在 `models\legacy_*\`。
