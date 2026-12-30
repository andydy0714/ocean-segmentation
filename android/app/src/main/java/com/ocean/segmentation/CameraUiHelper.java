package com.ocean.segmentation;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;
import java.util.Locale;

/** 只辨識 Samsung 原廠相機的快門節點，避免用固定座標盲點造成誤觸。 */
public final class CameraUiHelper {

    private static final String[] SHUTTER_IDS = {
            "com.sec.android.app.camera:id/shutter_button",
            "com.sec.android.app.camera:id/shutter",
            "com.sec.android.app.camera:id/capture_button",
            "com.sec.android.app.camera:id/camera_shutter_button",
            "com.sec.android.app.camera:id/shutter_button_layout",
            "com.sec.android.app.camera:id/btn_shutter"
    };

    // 工具類別建構子（禁止實例化）。
    private CameraUiHelper() {
    }

    // 取得 Samsung 原廠相機前景視窗的根節點。
    public static AccessibilityNodeInfo getCameraRoot(AccessibilityService service) {
        try {
            AccessibilityNodeInfo root = service.getRootInActiveWindow();
            if (root == null) return null;
            CharSequence pkg = root.getPackageName();
            if (pkg != null && CaptureConfig.CAMERA_PKG.equals(pkg.toString())) {
                return root;
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    // 判斷目前前景視窗是否為 Samsung 原廠相機。
    public static boolean isCameraForeground(AccessibilityService service) {
        return getCameraRoot(service) != null;
    }

    // 找相機的「更多」按鈕（進入模式選單）
    public static AccessibilityNodeInfo findMoreButton(AccessibilityService service) {
        AccessibilityNodeInfo root = getCameraRoot(service);
        if (root == null) return null;
        int[] visited = new int[]{0};
        return findNodeByLabels(root, 0, visited,
                new String[]{"更多", "more", "更多模式", "more modes"}, null);
    }

    // 找「專業」模式按鈕（排除「專業影片」）
    public static AccessibilityNodeInfo findProModeNode(AccessibilityService service) {
        AccessibilityNodeInfo root = getCameraRoot(service);
        if (root == null) return null;
        int[] visited = new int[]{0};
        return findNodeByLabels(root, 0, visited,
                new String[]{"專業", "专业", "pro", "專業模式", "pro mode"},
                new String[]{"專業影片", "专业影片", "pro video"});
    }

    // 判斷目前是否已在專業模式（專業模式才有的手動控制項）
    public static boolean isProModeActive(AccessibilityService service) {
        AccessibilityNodeInfo root = getCameraRoot(service);
        if (root == null) return false;
        return hasProControl(root, 0, new int[]{0});
    }

    // 尋找「切換至後置相機」按鈕（存在代表目前是前置鏡頭）
    public static AccessibilityNodeInfo findSwitchToRearButton(AccessibilityService service) {
        AccessibilityNodeInfo root = getCameraRoot(service);
        if (root == null) return null;
        return findNodeByLabels(root, 0, new int[]{0},
                new String[]{"切換至後置相機", "切換至後置攝像頭", "switch to rear camera"}, null);
    }

    // 目前是否為前置鏡頭（Samsung 相機切換按鈕顯示「切換至後置相機」）
    public static boolean isFrontCameraActive(AccessibilityService service) {
        return findSwitchToRearButton(service) != null;
    }

    // 尋找主廣角 1x 鏡頭按鈕（content-desc 為「縮放 1」或文字為廣角/1x/W）
    public static AccessibilityNodeInfo findMainWideLensButton(AccessibilityService service) {
        AccessibilityNodeInfo root = getCameraRoot(service);
        if (root == null) return null;
        return findMainWideLensNode(root, 0, new int[]{0});
    }

    // 遞迴尋找主廣角 1x 鏡頭節點。
    private static AccessibilityNodeInfo findMainWideLensNode(AccessibilityNodeInfo node,
                                                              int depth, int[] visited) {
        if (node == null || depth > 30 || visited[0] > 2500) return null;
        visited[0]++;
        String desc = node.getContentDescription() != null
                ? node.getContentDescription().toString().trim() : "";
        String text = node.getText() != null ? node.getText().toString().trim() : "";
        String id = node.getViewIdResourceName() != null
                ? node.getViewIdResourceName().toLowerCase(Locale.US) : "";
        boolean descOneX = desc.equals("縮放 1") || desc.startsWith("縮放 1,")
                || desc.equals("縮放 1.0") || desc.equalsIgnoreCase("zoom 1")
                || desc.toLowerCase(Locale.US).startsWith("zoom 1,");
        boolean textWide = text.equals("廣角") || text.equals("廣角鏡頭")
                || text.equals("1×") || text.equals("1x") || text.equalsIgnoreCase("W");
        boolean zoomNode = id.contains("zoom") || desc.contains("縮放") || desc.contains("zoom");
        if ((descOneX || (textWide && zoomNode)) && isLabelUsable(node)) {
            return node;
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            try {
                AccessibilityNodeInfo found = findMainWideLensNode(
                        node.getChild(i), depth + 1, visited);
                if (found != null) return found;
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    // 節點本身或上層是否為 selected（Samsung 鏡頭按鈕用 selected 標示目前鏡頭）
    public static boolean isNodeSelected(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo cur = node;
        for (int i = 0; i < 3 && cur != null; i++) {
            try {
                if (cur.isSelected()) return true;
                cur = cur.getParent();
            } catch (Exception e) {
                return false;
            }
        }
        return false;
    }

    // 尋找專業模式解析度按鈕（Samsung One UI：
    // text=BACK_CAMERA_PRO_PICTURE_SIZE_HIGH/NORMAL、content-desc=解析度）
    public static AccessibilityNodeInfo findResolutionButton(AccessibilityService service) {
        AccessibilityNodeInfo root = getCameraRoot(service);
        if (root == null) return null;
        return findResolutionNode(root, 0, new int[]{0});
    }

    // 遞迴尋找專業模式解析度按鈕節點。
    private static AccessibilityNodeInfo findResolutionNode(AccessibilityNodeInfo node,
                                                            int depth, int[] visited) {
        if (node == null || depth > 30 || visited[0] > 2500) return null;
        visited[0]++;
        String text = node.getText() != null ? node.getText().toString().trim() : "";
        String desc = node.getContentDescription() != null
                ? node.getContentDescription().toString().trim() : "";
        String id = node.getViewIdResourceName() != null
                ? node.getViewIdResourceName() : "";
        boolean isResolutionNode = text.contains("PICTURE_SIZE_HIGH")
                || text.contains("PICTURE_SIZE_NORMAL")
                || (desc.contains("解析度") && id.contains("quick_setting_button"));
        if (isResolutionNode && isLabelUsable(node)) return node;
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            try {
                AccessibilityNodeInfo child = node.getChild(i);
                AccessibilityNodeInfo found = findResolutionNode(child, depth + 1, visited);
                if (found != null) return found;
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    // 判斷專業模式目前解析度：1=50MP(HIGH)、0=12MP(NORMAL)、-1=無法判斷
    public static int getProResolutionState(AccessibilityService service) {
        AccessibilityNodeInfo node = findResolutionButton(service);
        if (node == null) return -1;
        String text = node.getText() != null ? node.getText().toString() : "";
        if (text.contains("PICTURE_SIZE_HIGH")) return 1;
        if (text.contains("PICTURE_SIZE_NORMAL")) return 0;
        // 後備：掃描子節點是否顯示 50M / 12M 文字
        String labels = collectSubtreeLabels(node, 0, new int[]{0});
        String upper = labels.toUpperCase(Locale.US);
        if (upper.contains("50M") || upper.contains("50MP")) return 1;
        if (upper.contains("12M") || upper.contains("12MP")) return 0;
        return -1;
    }

    // 收集子樹內文字（用於解析度按鈕標籤的後備判斷）。
    private static String collectSubtreeLabels(AccessibilityNodeInfo node, int depth,
                                               int[] visited) {
        if (node == null || depth > 6 || visited[0] > 60) return "";
        visited[0]++;
        StringBuilder sb = new StringBuilder();
        String text = node.getText() != null ? node.getText().toString().trim() : "";
        if (!text.isEmpty()) sb.append(text).append(' ');
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            try {
                sb.append(collectSubtreeLabels(node.getChild(i), depth + 1, visited));
            } catch (Exception ignored) {
            }
        }
        return sb.toString();
    }

    // 遞迴檢查節點樹是否包含專業模式控制項（避免重複節點）。
    private static boolean hasProControl(AccessibilityNodeInfo node, int depth, int[] visited) {
        if (node == null || depth > 30 || visited[0] > 2500) return false;
        visited[0]++;
        String desc = node.getContentDescription() != null
                ? node.getContentDescription().toString().trim().toLowerCase(Locale.US) : "";
        String text = node.getText() != null
                ? node.getText().toString().trim().toLowerCase(Locale.US) : "";
        if (text.equals("ev") || desc.equals("ev")
                || text.equals("pro") || desc.equals("pro")) {
            return true;
        }
        String[] keys = {"iso", "快門速度", "曝光補償", "白平衡", "手動對焦", "手動", "測光",
                "shutter speed", "manual focus", "white balance", "metering", "wb", "mf"};
        for (String key : keys) {
            if (text.equals(key) || desc.equals(key)
                    || text.contains(key) || desc.contains(key)) {
                return true;
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            try {
                AccessibilityNodeInfo child = node.getChild(i);
                if (hasProControl(child, depth + 1, visited)) return true;
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    // 遞迴尋找文字或 contentDescription 符合標籤且不在排除清單中的可用節點。
    private static AccessibilityNodeInfo findNodeByLabels(AccessibilityNodeInfo node,
                                                           int depth, int[] visited,
                                                           String[] labels,
                                                           String[] forbidden) {
        if (node == null || depth > 30 || visited[0] > 2500) return null;
        visited[0]++;
        String desc = node.getContentDescription() != null
                ? node.getContentDescription().toString().trim() : "";
        String text = node.getText() != null
                ? node.getText().toString().trim() : "";
        if (matchesLabel(text, labels, forbidden) || matchesLabel(desc, labels, forbidden)) {
            if (isLabelUsable(node)) return node;
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            try {
                AccessibilityNodeInfo child = node.getChild(i);
                AccessibilityNodeInfo found = findNodeByLabels(
                        child, depth + 1, visited, labels, forbidden);
                if (found != null) return found;
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    // 比對節點文字是否符合目標標籤且不在排除清單中。
    private static boolean matchesLabel(String label, String[] labels, String[] forbidden) {
        if (label == null || label.isEmpty()) return false;
        String lower = label.toLowerCase(Locale.US);
        if (forbidden != null) {
            for (String f : forbidden) {
                if (lower.contains(f.toLowerCase(Locale.US))) return false;
            }
        }
        for (String want : labels) {
            if (lower.equals(want.toLowerCase(Locale.US))) return true;
        }
        return false;
    }

    // 檢查節點是否可見且文字/描述非空，可用於點擊。
    private static boolean isLabelUsable(AccessibilityNodeInfo node) {
        if (node == null || !node.isEnabled()) return false;
        try {
            if (!node.isVisibleToUser()) return false;
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            return r.width() > 0 && r.height() > 0;
        } catch (Exception e) {
            return false;
        }
    }

    // 點模式按鈕時直接用節點本身中心座標，避免點到過大容器或相鄰的「影片」
    public static boolean clickLabeledNode(AccessibilityService service,
                                           AccessibilityNodeInfo node) {
        if (service == null || node == null) return false;
        try {
            if (node.isClickable() && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true;
            }
        } catch (Exception ignored) {
        }
        AccessibilityNodeInfo target = node;
        try {
            Rect r = new Rect();
            target.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0) {
                AccessibilityNodeInfo parent = node.getParent();
                if (parent != null) {
                    target = parent;
                    target.getBoundsInScreen(r);
                }
            }
            if (r.width() <= 0 || r.height() <= 0) return false;
            Path path = new Path();
            path.moveTo(r.exactCenterX(), r.exactCenterY());
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(path, 0, 60);
            GestureDescription gesture = new GestureDescription.Builder()
                    .addStroke(stroke).build();
            return service.dispatchGesture(gesture, null, null);
        } catch (Exception e) {
            return false;
        }
    }

    // 將 AccessibilityNodeInfo 的文字、ID 與座標整理成除錯字串。
    public static String describeNode(AccessibilityNodeInfo node) {
        if (node == null) return "null";
        String text = node.getText() != null ? node.getText().toString() : "";
        String desc = node.getContentDescription() != null
                ? node.getContentDescription().toString() : "";
        String id = node.getViewIdResourceName() != null
                ? node.getViewIdResourceName() : "";
        Rect r = new Rect();
        try {
            node.getBoundsInScreen(r);
        } catch (Exception ignored) {
        }
        return "id=" + id + " text=" + text + " desc=" + desc + " bounds=" + r.toShortString();
    }

    // 失敗時記錄相機畫面可見文字，方便診斷 UI 改版/按鈕名稱
    public static String dumpVisibleLabels(AccessibilityService service) {
        AccessibilityNodeInfo root = getCameraRoot(service);
        if (root == null) return "(camera not foreground)";
        StringBuilder sb = new StringBuilder();
        collectLabels(root, 0, new int[]{0}, sb);
        return sb.toString();
    }

    // 遞迴收集相機畫面中所有可見的文字與 contentDescription 供除錯。
    private static void collectLabels(AccessibilityNodeInfo node, int depth,
                                      int[] visited, StringBuilder sb) {
        if (node == null || depth > 25 || visited[0] > 800 || sb.length() > 900) return;
        visited[0]++;
        String desc = node.getContentDescription() != null
                ? node.getContentDescription().toString().trim() : "";
        String text = node.getText() != null
                ? node.getText().toString().trim() : "";
        if (!desc.isEmpty() || !text.isEmpty()) {
            if (sb.length() > 0) sb.append(" | ");
            sb.append(text);
            if (!desc.isEmpty() && !desc.equals(text)) sb.append("[").append(desc).append("]");
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            try {
                collectLabels(node.getChild(i), depth + 1, visited, sb);
            } catch (Exception ignored) {
            }
        }
    }

    // 尋找相機快門按鈕節點（優先比對常見 view id，再找符合文字者）。
    public static AccessibilityNodeInfo findShutterNode(AccessibilityService service) {
        AccessibilityNodeInfo root = getCameraRoot(service);
        if (root == null) return null;
        // 先嘗試 Samsung 相機常見的 shutter view id
        for (String id : SHUTTER_IDS) {
            try {
                List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(id);
                if (nodes != null) {
                    for (AccessibilityNodeInfo node : nodes) {
                        if (node != null && isUsable(node)) {
                            return node;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        int[] visited = new int[]{0};
        return findShutterRecursive(root, 0, visited);
    }

    // 遞迴尋找符合快門特徵且可點擊的節點。
    private static AccessibilityNodeInfo findShutterRecursive(AccessibilityNodeInfo node,
                                                               int depth, int[] visited) {
        if (node == null || depth > 30 || visited[0] > 2500) return null;
        visited[0]++;
        if (isShutterCandidate(node) && isUsable(node)) {
            return node;
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = null;
            try {
                child = node.getChild(i);
                AccessibilityNodeInfo found = findShutterRecursive(child, depth + 1, visited);
                if (found != null) return found;
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    // 判斷節點是否可能為快門按鈕並排除錄影、相簿等按鈕。
    private static boolean isShutterCandidate(AccessibilityNodeInfo node) {
        String id = node.getViewIdResourceName();
        String desc = node.getContentDescription() != null
                ? node.getContentDescription().toString() : "";
        String text = node.getText() != null ? node.getText().toString() : "";
        String idLow = id != null ? id.toLowerCase(Locale.US) : "";
        String label = (desc + " " + text).trim();
        String labelLow = label.toLowerCase(Locale.US);

        boolean badId = idLow.contains("video") || idLow.contains("record")
                || idLow.contains("gallery") || idLow.contains("thumb")
                || idLow.contains("mode") || idLow.contains("preview")
                || idLow.contains("switch") || idLow.contains("flip")
                || idLow.contains("flash") || idLow.contains("timer")
                || idLow.contains("ratio") || idLow.contains("zoom")
                || idLow.contains("setting");

        if (!idLow.isEmpty() && !badId
                && (idLow.contains("shutter") || idLow.contains("capture_button")
                || idLow.contains("take_picture") || idLow.contains("take_photo"))) {
            return true;
        }

        boolean badLabel = labelLow.contains("錄影") || labelLow.contains("錄像")
                || labelLow.contains("video") || labelLow.contains("record")
                || labelLow.contains("stop") || labelLow.contains("停止")
                || labelLow.contains("模式") || labelLow.contains("mode")
                || labelLow.contains("gallery") || labelLow.contains("相簿")
                || labelLow.contains("縮圖") || labelLow.contains("timer")
                || labelLow.contains("計時") || labelLow.contains("切換")
                || labelLow.contains("switch");
        if (badLabel) return false;

        return labelLow.equals("拍照") || labelLow.equals("拍攝")
                || labelLow.equals("快門") || labelLow.equals("shutter")
                || labelLow.equals("take photo") || labelLow.equals("take picture")
                || labelLow.equals("capture") || labelLow.equals("shoot")
                || labelLow.contains("拍照按鈕") || labelLow.contains("快門按鈕")
                || labelLow.contains("take photo") || labelLow.contains("take picture")
                || labelLow.contains("shutter");
    }

    // 檢查節點是否可見、啟用且位於螢幕內。
    private static boolean isUsable(AccessibilityNodeInfo node) {
        if (node == null) return false;
        if (!node.isEnabled()) return false;
        Rect r = new Rect();
        try {
            node.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0) return false;
        } catch (Exception e) {
            return false;
        }
        return findClickableSelfOrAncestor(node) != null;
    }

    // 往上尋找可點擊的節點，找不到則點擊節點本身位置。
    private static AccessibilityNodeInfo findClickableSelfOrAncestor(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo cur = node;
        for (int i = 0; i < 6 && cur != null; i++) {
            if (cur.isClickable() && cur.isEnabled()) return cur;
            AccessibilityNodeInfo parent;
            try {
                parent = cur.getParent();
            } catch (Exception e) {
                return null;
            }
            cur = parent;
        }
        return null;
    }

    // 點擊已驗證的快門節點；performAction 失敗才退回在該節點中心做手勢點擊
    public static boolean clickShutterNode(AccessibilityService service,
                                           AccessibilityNodeInfo node) {
        if (service == null || node == null) return false;
        try {
            AccessibilityNodeInfo clickable = findClickableSelfOrAncestor(node);
            if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true;
            }
            if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true;
            }
        } catch (Exception ignored) {
        }
        try {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0) return false;
            float cx = r.exactCenterX();
            float cy = r.exactCenterY();
            Path path = new Path();
            path.moveTo(cx, cy);
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(path, 0, 60);
            GestureDescription gesture = new GestureDescription.Builder()
                    .addStroke(stroke).build();
            return service.dispatchGesture(gesture, null, null);
        } catch (Exception e) {
            return false;
        }
    }
}
