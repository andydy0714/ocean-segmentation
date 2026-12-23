"""OBB 推理後處理與評估工具：旋轉框 IoU、NMS、真值載入與 Precision 評估。"""
import json
from pathlib import Path

import cv2
import numpy as np

from config import (
    BACKGROUND_LABELS,
    CLASS_NAMES,
    IGNORE_LABELS,
    LABEL_TO_CLASS,
)


# 旋轉框實際重疊 IoU，用於 NMS 後處理
def polygon_iou(poly_a, poly_b):
    """兩個凸四邊形的實際重疊 IoU（旋轉框）。"""
    pa = np.asarray(poly_a, dtype=np.float32).reshape(-1, 2)
    pb = np.asarray(poly_b, dtype=np.float32).reshape(-1, 2)
    area_a = float(abs(cv2.contourArea(pa)))
    area_b = float(abs(cv2.contourArea(pb)))
    if area_a <= 0.0 or area_b <= 0.0:
        return 0.0
    try:
        inter, _ = cv2.intersectConvexConvex(pa, pb)
    except cv2.error:
        return 0.0
    inter = float(inter)
    uni = area_a + area_b - inter
    return inter / uni if uni > 0.0 else 0.0


# 評估用真值框：讀 LabelMe JSON 並轉成最小外接旋轉框
def load_gt_boxes(json_path):
    """讀 LabelMe JSON，轉成真值旋轉框（4x2 角點），忽略 ocean / sky / ignore。"""
    from labelme_to_obb import shape_to_obb

    data = json.loads(Path(json_path).read_text(encoding="utf-8"))
    boxes = []
    for shape in data.get("shapes", []):
        key = str(shape.get("label", "")).strip().lower()
        if key in BACKGROUND_LABELS or key in IGNORE_LABELS:
            continue
        if key not in LABEL_TO_CLASS:
            continue
        box = shape_to_obb(shape)
        if box is None:
            continue
        if abs(cv2.contourArea(box)) < 1:
            continue
        boxes.append(box)
    return boxes


# Precision 評估：每個最終預測框的中心是否落在任何真值框內
def eval_precision(objects, gt_boxes):
    """以最終畫出的框對真值旋轉框評估（不看類別、不限一對一）。

    命中條件：預測框的中心點落在任何一個真值旋轉框內。
    回傳 (tp, fp)。
    """
    tp = 0
    fp = 0
    gt_polys = [np.asarray(gt, dtype=np.float32).reshape(-1, 2)
                for gt in gt_boxes]
    for obj in sorted(objects, key=lambda o: o["score"], reverse=True):
        poly = obj.get("polygon")
        if poly is None:
            x1, y1, x2, y2 = obj["box"]
            poly = [[x1, y1], [x2, y1], [x2, y2], [x1, y2]]
        pts = np.asarray(poly, dtype=np.float32).reshape(-1, 2)
        cx, cy = (float(v) for v in pts.mean(axis=0))
        hit = any(cv2.pointPolygonTest(gt_poly, (cx, cy), False) >= 0
                  for gt_poly in gt_polys)
        if hit:
            tp += 1
        else:
            fp += 1
    return tp, fp


# 後處理 NMS：同類別重疊過高的框只留分數最高者
def nms_objects(objects, iou_thr):
    """所有類別共用：依分數由高到低，同類別重疊超過 iou_thr 的框只留最高分的那個。"""
    kept = []
    for obj in sorted(objects, key=lambda o: o["score"], reverse=True):
        poly = obj.get("polygon")
        suppressed = False
        if poly is not None:
            for k in kept:
                if k["class_id"] != obj["class_id"] or k.get("polygon") is None:
                    continue
                if polygon_iou(poly, k["polygon"]) > iou_thr:
                    suppressed = True
                    break
        if not suppressed:
            kept.append(obj)
    return kept


def parse_classes(text):
    """--classes 的字串（類別名稱，逗號分隔）→ 類別索引集合。"""
    if not text:
        return None
    lookup = {name.lower(): i for i, name in enumerate(CLASS_NAMES)}
    ids = set()
    for raw in text.split(","):
        key = raw.strip().lower()
        if not key:
            continue
        if key not in lookup:
            raise SystemExit(f"未知類別：{raw.strip()}；可用：{', '.join(CLASS_NAMES)}")
        ids.add(lookup[key])
    return ids or None


def parse_class_thr(text):
    """--class-thr 的字串（例如 net=0.35,fish=0.65）→ {class_id: threshold}。"""
    if not text:
        return {}
    lookup = {name.lower(): i for i, name in enumerate(CLASS_NAMES)}
    result = {}
    for raw in text.split(","):
        item = raw.strip()
        if not item:
            continue
        if "=" not in item:
            raise SystemExit(f"格式錯誤：{item}，應為 類別=數值，例如 net=0.35")
        name, value = item.split("=", 1)
        key = name.strip().lower()
        if key not in lookup:
            raise SystemExit(f"未知類別：{name.strip()}；可用：{', '.join(CLASS_NAMES)}")
        try:
            thr = float(value)
        except ValueError:
            raise SystemExit(f"門檻不是數字：{item}")
        if not 0.0 <= thr <= 1.0:
            raise SystemExit(f"門檻必須在 0～1：{item}")
        result[lookup[key]] = thr
    return result
