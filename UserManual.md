# 操作手冊（YOLO-OBB 主線）

> 終端機要看到最前面有 `(.venv)`。如果沒有，先跑 `.\.venv\Scripts\Activate.ps1`。

---

## 資料夾

| 資料夾 | 放什麼 |
|---|---|
| `pipeline\data\videos\` | 原始影片 |
| `pipeline\data\frames_5sec\` | 抽出的影格（jpg） |
| `pipeline\data\annotations\` | LabelMe / X-AnyLabeling 的 JSON |
| `pipeline\data\labels_5sec_obb\` | 轉出的 YOLO-OBB 標籤（txt） |
| `pipeline\data\Inference_5sec\` | 要推論的影格 |
| `pipeline\data\yolo_obb_dataset\` | 訓練用 images/labels + data.yaml |
| `pipeline\models\obb\best.pt` | YOLO-OBB 正式權重 |
| `pipeline\models\classifier\` | 純海分類器權重（MobileNetV3-Small）與評估結果 |
| `android\` | Android App 專案（NCNN、Java + JNI + C++） |

---

## 第 1 步：抽幀

```powershell
python pipeline\src\extract_frames.py --input pipeline\data\videos --out pipeline\data\frames_5sec --fps 0.2 --dedup 8
```

`--fps 0.2` 約每 5 秒一張；`--dedup` 越大越嚴格，留下的影格越少。

### 補抽純海影格（給分類器用）

已人工確認的純海時間區段可一次抽出並建立空的 LabelMe JSON（`shapes=[]`）：

```powershell
python pipeline\src\extract_pure_ocean.py --all
```

也可以指定單一影片區段：

```powershell
python pipeline\src\extract_pure_ocean.py --video pipeline\data\videos\某影片.mp4 --start 45.0 --end 51.5 --interval 0.25
```

抽完要重跑第 3 步 `labelme_to_obb.py`，讓新增的純海圖也產生空標籤 txt。

---

## 第 2 步：標註

用 X-AnyLabeling 開啟 `pipeline\data\frames_5sec`，在物件上點一下讓 SAM 畫輪廓，存成同名 `.json`。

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

把 `.json` 放到 `pipeline\data\annotations\`。

---

## 第 3 步：JSON → YOLO-OBB 標籤

```powershell
python pipeline\src\labelme_to_obb.py
```

- 讀 `pipeline\data\annotations\`，輸出 `pipeline\data\labels_5sec_obb\`
- 多邊形會用最小外接旋轉矩形轉成 **4 個角點**
- ocean / sky / ignore 會跳過；未知標籤會印出警告
- 純海圖（`shapes=[]`）會輸出空標籤檔，代表沒有物件（分類器的 ocean 類別）

OBB 標籤每行 9 個數字：

```
3 0.10 0.20 0.80 0.22 0.79 0.24 0.09 0.22
```

`3` 是 class（net），後面是四個角點的 x,y（0～1）。

---

## 第 4 步：檢查標籤

```powershell
python pipeline\src\check_data.py
```

確認：

- 缺少標籤檔 = 0
- 無效標籤行 = 0（每行必須 9 欄、座標 0～1、四點有面積）
- 每個類別的旋轉框數不是 0

---

## 第 5 步：建立 OBB 資料集

```powershell
python pipeline\src\prepare_dataset.py
```

- 依 `pipeline\data\val_5sec.txt` 切 train / val
- 用硬連結建立 `pipeline\data\yolo_obb_dataset\images\{train,val}`
- 複製標籤到 `labels\{train,val}`
- 產生 `data.yaml`

---

## 第 6 步：訓練

```powershell
python pipeline\src\train.py
```

常用參數：

```powershell
python pipeline\src\train.py --epochs 50 --imgsz 1280 --batch 4
python pipeline\src\train.py --epochs 100 --imgsz 1280 --batch 4
```

- 預設用 `pipeline\models\obb\yolo11n-obb.pt` 當基礎權重
- 訓練輸出在 `pipeline\models\obb\runs\train`
- 結束後最佳權重會複製到 `pipeline\models\obb\best.pt`
- 測試時加 `--no-copy`，避免覆蓋正式權重

目前 100 epochs 的結果：mAP50 0.65；boat 0.880、fish 0.529、net 0.540。
net 仍比舊的軸對齊偵測模型難學，建議增加 net 樣本或改用 YOLO11s-OBB。

---

## 第 7 步：推論

單張：

```powershell
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --image pipeline\data\frames_5sec\clip01_001.jpg --out pipeline\outputs
```

整個資料夾：

```powershell
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --dir pipeline\data\Inference_5sec --out pipeline\outputs

python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --dir pipeline\data\frames_5sec --out pipeline\outputs_all
```

net 容易低於 0.5，建議單獨放寬：

```powershell
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --dir pipeline\data\Inference_5sec --out pipeline\outputs --conf 0.5 --class-thr net=0.35
```

只看特定類別：

```powershell
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --dir pipeline\data\Inference_5sec --out pipeline\outputs --classes fish,boat,net
```

速度優先（只存 JSON，不畫圖）：

```powershell
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --dir pipeline\data\Inference_5sec --out pipeline\outputs --json-only
```

需要無損 overlay PNG 時再加 `--save-png`；預設只存 JPG（品質 95）。

快速篩選**預設開啟**：1/8 解碼 + 480 判斷 + conf 0.01。純海洋圖片會直接跳過完整推論。

```powershell
python pipeline\src\predict.py --checkpoint pipeline\models\obb\best.pt --dir pipeline\data\Inference_5sec --out pipeline\outputs --class-thr net=0.35 --prefilter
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

### 推論評估（Precision）

預設會讀 `pipeline\data\annotations\` 裡同檔名的 LabelMe JSON 當答案，在最後印出：

```
框 Precision（預測框中心落在真值框內算命中、不看類別，以最終畫出的框為準）：
  Precision = TP / (TP + FP) = ...
```

- 真值框：LabelMe 多邊形轉成 `minAreaRect` 最小外接旋轉框，忽略 ocean / sky / ignore
- 命中條件：最終畫出的預測框中心點落在任何一個真值旋轉框內（不限一對一、不看類別）
- 評估用的是最後畫出來的框，所以會受 `--conf`、`--class-thr`、`--iou`（NMS）與快速篩選影響
- `--annotations`：標註資料夾，預設 `pipeline\data\annotations`；給 `""` 可關閉評估
- `--iou`：NMS IoU 門檻（預設 0.5，所有類別共用，使用旋轉四邊形實際重疊 IoU）

---

## 純海分類器（MobileNetV3-Small）

Android 端已改用分類器做第一道篩選：先判斷整張圖是不是純海，有物件才送 YOLO-OBB 畫框。

### 訓練

```powershell
python pipeline\src\train_ocean_classifier.py --deploy --epochs 30 --lr 0.0002
```

- 資料：`pipeline\data\frames_5sec` + `pipeline\data\labels_5sec_obb`（空標籤 = 純海 ocean，有框 = object）
- 前處理：整張圖等比縮到 224 長邊、灰 114 padding 成 224×224、ImageNet 正規化
- 訓練時做顏色/亮度/對比/gamma/翻轉/模擬水面陽光反射等增強
- `--deploy`：把所有已知純海時間窗都納入訓練（每個時間窗抽 25% 當 val）；不加這個參數則依 `OCEAN_WINDOWS` 保留未見過的時間窗做 test
- 輸出：`pipeline\models\classifier\mobilenetv3_small_ocean.pt`、`metrics.json`

目前純海場景資料仍有限（6 段短時間窗），準確率待之後補更多真實純海影片／照片再加強。

### 匯出成 NCNN 並放進 Android

```powershell
python pipeline\src\export_ocean_classifier.py --copy-to-android
```

輸出 `ocean_gate_224/model.ncnn.param` / `model.ncnn.bin`（FP16）並複製到 `android\app\src\main\assets\ocean_gate_224\`。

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

## 手機部署（Android，NCNN）

Android 專案在 `android\`，套件名稱 `com.ocean.segmentation`，用 NCNN 在手機 CPU 上推論（不是 TFLite）。

### 模型

- `assets\ocean_gate_224\`：MobileNetV3-Small 純海分類器（NCNN FP16，約 3MB）
- `assets\full_1280\`：YOLO11n-OBB 完整推論模型（1280 輸入）
- 舊的 `gate_480` OBB 篩選已移除

推論流程：

1. 解碼小圖（長邊約 224）→ 分類器算出「有物件」機率
2. 機率 < 0.01 → 視為純海，直接顯示 0 個物件，不跑 OBB
3. 機率 ≥ 0.01 → 解 1280 圖跑 YOLO-OBB、畫旋轉框

### 建置與安裝

```powershell
cd android
.\gradlew.bat assembleDebug
```

APK（通用 APK，內嵌 Chaquopy Python runtime，含 arm64-v8a 與 x86_64）：

- `android\app\build\outputs\apk\debug\app-debug.apk`

```powershell
adb install -r android\app\build\outputs\apk\debug\app-debug.apk
```

方案 A 架構：Android Java 保留 Activity/View、權限、Service 宣告、AccessibilityService API 橋接與 NCNN Vulkan JNI；MAVLink/飛控判定/容量管理/設定由 `android\app\src\main\python\ocean_app\` Python 模組實作。

### App 功能與計時

- 底部置中「選擇圖片」選圖推論、「自動拍照」依設定間隔背景拍照（對焦與測光收斂後以高速快門 1/1000s 拍攝）；按一下開始、再按一下結束
- 右上「拍照圖庫」：瀏覽／刪除自動拍照原圖（App 專屬 `auto_capture_image`，超過 100GB 自動刪最舊）
- 右上「辨識結果」：瀏覽已儲存結果（點擊可縮放、左右滑動切換、長按多選刪除圖片與 JSON）
- 右上「設定」內有「自動辨識設定」（自動辨識儲存開關，`seg_image` 超過 50GB 自動刪最舊）與「自動拍照設定」（自動拍照儲存開關、拍照間隔、拍照畫素 12MP / 50MP / 200MP）
- 主頁 ViewPager2 左右滑動可切換 `prev_image` 歷史結果，預覽區可直接雙指縮放；上方狀態列固定顯示每張圖的耗時與物件數
- 支援橫屏；結果圖可雙指縮放、拖曳、雙擊放大／還原
- 啟動 logcat 會印出 CPU/執行緒/FP16 設定與 `gate p_object=...` 分類器機率：`adb logcat -s OceanSeg`

---

## 常見問題

**Q：推論顯示「找不到影像」？**
A：`--dir` 指到空資料夾。影格在 `pipeline\data\frames_5sec` 或 `pipeline\data\Inference_5sec`。

**Q：net 常常漏檢？**
A：先用 `--class-thr net=0.35`；再補 net 樣本、延長訓練或改用 YOLO11s-OBB。

**Q：為什麼不用軸對齊矩形？**
A：長網的軸對齊矩形會框住大量空白；OBB 的旋轉框貼合度好很多。

**Q：想回到舊的軸對齊偵測或語意分割？**
A：舊程式在 `pipeline\legacy\yolo_detect\`、`pipeline\legacy\deeplab\`；權重在 `pipeline\models\legacy_*\`。

**Q：Android 上純海圖沒有被跳過、還是很慢？**
A：分類器目前純海訓練資料只有 6 段短時間窗，遇到沒見過的海面可能仍判成「有物件」而進入 OBB（只會變慢、不會漏框）。可用 `adb logcat -s OceanSeg` 看 `gate p_object` 機率；補更多真實純海資料重新訓練即可改善。
