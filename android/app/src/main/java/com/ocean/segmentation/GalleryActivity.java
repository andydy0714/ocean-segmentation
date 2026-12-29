package com.ocean.segmentation;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 圖庫：辨識結果（seg_image）、預覽區（prev_image）、Camera2 拍照原圖（auto_capture_image）。 */
public class GalleryActivity extends Activity {

    // 舊版相容 extra（true=auto_capture_image，false=seg_image）
    public static final String EXTRA_AUTO_CAPTURE = "auto_capture";
    public static final String EXTRA_MODE = "gallery_mode";
    public static final String MODE_SEG = "seg";
    public static final String MODE_PREV = "prev";
    public static final String MODE_AUTO = "auto";

    private String galleryMode = MODE_SEG;
    private String pageTitle = "辨識結果";
    private GridView grid;
    private TextView title;
    private TextView emptyView;
    private Button deleteAllButton;
    private Button deleteButton;
    private ImageAdapter adapter;

    private final List<File> images = new ArrayList<>();
    private final Set<String> selectedPaths = new HashSet<>();
    private boolean selectionMode = false;

    private ExecutorService executor;
    private Handler mainHandler;
    private LruCache<String, Bitmap> thumbCache;
    private int itemSize;

    // 建立相簿頁並依模式（辨識結果 / 預覽區 / Camera2拍照）載入圖片。
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        galleryMode = getIntent().getStringExtra(EXTRA_MODE);
        if (galleryMode == null) {
            galleryMode = getIntent().getBooleanExtra(EXTRA_AUTO_CAPTURE, false)
                    ? MODE_AUTO : MODE_SEG;
        }
        if (MODE_PREV.equals(galleryMode)) {
            pageTitle = "預覽區圖庫";
        } else if (MODE_AUTO.equals(galleryMode)) {
            pageTitle = "Camera2圖庫";
        } else {
            galleryMode = MODE_SEG;
            pageTitle = "辨識結果";
        }

        executor = Executors.newFixedThreadPool(2);
        mainHandler = new Handler(Looper.getMainLooper());
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024 / 8);
        thumbCache = new LruCache<String, Bitmap>(maxKb) {
            // 回傳 Bitmap 佔用的記憶體大小供 LruCache 計算。
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return value.getByteCount() / 1024;
            }
        };
        itemSize = getResources().getDisplayMetrics().widthPixels / 3;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        // 返回箭頭與頁面標題緊鄰
        topBar.addView(UiUtil.makeBackArrow(this));

        title = new TextView(this);
        title.setText(pageTitle);
        title.setTextSize(20);
        title.setTextColor(0xFF222222);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.leftMargin = 8;
        topBar.addView(title, titleLp);

        View spacer = new View(this);
        topBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        // 刪除全部按鈕（選取模式才顯示）
        deleteAllButton = new Button(this);
        deleteAllButton.setText("刪除全部");
        stylePillButton(deleteAllButton);
        deleteAllButton.setVisibility(View.GONE);
        deleteAllButton.setOnClickListener(new View.OnClickListener() {
            // 刪除全部按鈕：確認後清除整個資料夾。
            @Override
            public void onClick(View v) {
                confirmDeleteAll();
            }
        });
        LinearLayout.LayoutParams deleteAllLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        deleteAllLp.leftMargin = dp(8);
        topBar.addView(deleteAllButton, deleteAllLp);

        // 刪除已選取按鈕（選取模式才顯示）
        deleteButton = new Button(this);
        deleteButton.setText("刪除");
        stylePillButton(deleteButton);
        deleteButton.setVisibility(View.GONE);
        deleteButton.setOnClickListener(new View.OnClickListener() {
            // 刪除已選取按鈕：確認後刪除選取照片。
            @Override
            public void onClick(View v) {
                confirmDelete();
            }
        });
        LinearLayout.LayoutParams deleteLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        deleteLp.leftMargin = dp(8);
        topBar.addView(deleteButton, deleteLp);
        root.addView(topBar);

        FrameLayout content = new FrameLayout(this);
        LinearLayout.LayoutParams contentLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(content, contentLp);

        grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setHorizontalSpacing(4);
        grid.setVerticalSpacing(4);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setBackgroundColor(0xFFF2F2F2);
        grid.setPadding(4, 4, 4, 4);
        grid.setClipToPadding(false);
        content.addView(grid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = new TextView(this);
        if (MODE_PREV.equals(galleryMode)) {
            emptyView.setText("尚無預覽區圖片\n開啟右上角「設定」→「自動辨識設定」中的\n「自動辨識」後，畫框或原圖預覽會出現在這裡");
        } else if (MODE_AUTO.equals(galleryMode)) {
            emptyView.setText("尚無 Camera2 拍照原圖\n開啟右上角「設定」→「Camera2拍照設定」中的\n「Camera2拍照儲存」後，原圖會出現在這裡");
        } else {
            emptyView.setText("尚無辨識結果\n開啟右上角「設定」→「自動辨識設定」中的\n「自動辨識儲存」後，辨識後的圖片會出現在這裡");
        }
        emptyView.setTextSize(15);
        emptyView.setTextColor(0xFF888888);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setLineSpacing(0f, 1.3f);
        content.addView(emptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        adapter = new ImageAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            // 點擊項目時開啟對應內容。
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= images.size()) {
                    return;
                }
                String path = images.get(position).getAbsolutePath();
                if (selectionMode) {
                    toggleSelection(path);
                } else {
                    openViewer(position);
                }
            }
        });
        grid.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            // 長按項目時切換選取狀態。
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= images.size()) {
                    return false;
                }
                selectionMode = true;
                toggleSelection(images.get(position).getAbsolutePath());
                return true;
            }
        });

        setContentView(root);
        UiUtil.applySystemBarPadding(root, 16);
        refresh();
    }

    // 回到前景時重新整理圖片列表。
    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    // 處理返回鍵：取消選取或關閉頁面。
    @Override
    public void onBackPressed() {
        if (selectionMode) {
            selectionMode = false;
            selectedPaths.clear();
            updateTopBar();
            adapter.notifyDataSetChanged();
            return;
        }
        super.onBackPressed();
    }

    // 釋放資源並停止背景工作與回呼。
    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (executor != null) {
            executor.shutdownNow();
        }
        if (mainHandler != null) {
            mainHandler.removeCallbacksAndMessages(null);
        }
    }

    // 重新掃描目錄中的圖片並更新縮圖介面。
    private void refresh() {
        images.clear();
        if (MODE_PREV.equals(galleryMode)) {
            images.addAll(ResultStore.listPrevImages(this));
        } else if (MODE_AUTO.equals(galleryMode)) {
            images.addAll(ResultStore.listAutoCaptureImages(this));
        } else {
            images.addAll(ResultStore.listImages(this));
        }
        selectedPaths.clear();
        selectionMode = false;
        adapter.notifyDataSetChanged();
        boolean isEmpty = images.isEmpty();
        emptyView.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        grid.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
        updateTopBar();
    }

    // 將 dp 單位轉換為目前螢幕密度的像素值。
    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // 刪除按鈕樣式：與「選擇圖片」相同的白底圓角外框，但尺寸較小且無陰影
    private void stylePillButton(Button button) {
        android.graphics.drawable.GradientDrawable bg =
                new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xFFFFFFFF);
        bg.setCornerRadius(dp(18));
        bg.setStroke(Math.max(1, dp(1)), 0xFFDDDDDD);
        button.setBackground(bg);
        button.setTextSize(13);
        button.setTextColor(0xFF222222);
        button.setAllCaps(false);
        button.setPadding(dp(14), 0, dp(14), 0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setStateListAnimator(null);
        button.setElevation(0f);
        button.setTranslationZ(0f);
    }

    // 更新標題與選取數量、刪除按鈕顯示狀態。
    private void updateTopBar() {
        if (selectionMode) {
            title.setText("已選 " + selectedPaths.size() + " 張");
            deleteAllButton.setVisibility(View.VISIBLE);
            deleteButton.setVisibility(View.VISIBLE);
            deleteButton.setText("刪除");
        } else {
            title.setText(pageTitle);
            deleteAllButton.setVisibility(View.GONE);
            deleteButton.setVisibility(View.GONE);
        }
    }

    // 切換指定照片的選取狀態。
    private void toggleSelection(String path) {
        if (!selectedPaths.remove(path)) {
            selectedPaths.add(path);
        }
        if (selectionMode && selectedPaths.isEmpty()) {
            selectionMode = false;
        }
        updateTopBar();
        adapter.notifyDataSetChanged();
    }

    // 顯示刪除確認對話框。
    private void confirmDelete() {
        final List<String> toDelete = new ArrayList<>(selectedPaths);
        if (toDelete.isEmpty()) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("刪除")
                .setMessage("確定刪除選取的 " + toDelete.size() + " 張圖片和對應檔案？")
                .setPositiveButton("刪除", new DialogInterface.OnClickListener() {
                    // 確認刪除選取的圖片與對應檔案。
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        for (String path : toDelete) {
                            File f = new File(path);
                            ResultStore.deletePair(f);
                            thumbCache.remove(path);
                        }
                        refresh();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // 確認刪除整個資料夾的全部圖片（與相關檔案）
    private void confirmDeleteAll() {
        if (images.isEmpty()) return;
        String label;
        if (MODE_PREV.equals(galleryMode)) label = "預覽區圖庫";
        else if (MODE_AUTO.equals(galleryMode)) label = "Camera2圖庫";
        else label = "辨識結果";
        String message = "確定刪除「" + label + "」全部 " + images.size() + " 張圖片？";
        new AlertDialog.Builder(this)
                .setTitle("刪除全部")
                .setMessage(message)
                .setPositiveButton("刪除全部", new DialogInterface.OnClickListener() {
                    // 確認刪除目前資料夾全部圖片與相關檔案。
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        ResultStore.clearKind(GalleryActivity.this, galleryMode);
                        thumbCache.evictAll();
                        selectedPaths.clear();
                        selectionMode = false;
                        refresh();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // 開啟圖片檢視器並傳入目前選擇的位置。
    private void openViewer(int position) {
        ArrayList<String> paths = new ArrayList<>();
        for (File f : images) {
            paths.add(f.getAbsolutePath());
        }
        Intent intent = new Intent(this, ViewerActivity.class);
        intent.putStringArrayListExtra(ViewerActivity.EXTRA_PATHS, paths);
        intent.putExtra(ViewerActivity.EXTRA_INDEX, position);
        intent.putExtra(ViewerActivity.EXTRA_TITLE, pageTitle);
        startActivity(intent);
    }

    // 解碼指定圖片的縮圖（降低取樣避免佔用記憶體）。
    private Bitmap decodeThumb(String path) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        int target = Math.max(1, itemSize);
        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= target) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        return BitmapFactory.decodeFile(path, opts);
    }

    private static class Holder {
        ImageView image;
        View shade;
        ImageView check;
    }

    private class ImageAdapter extends BaseAdapter {
        // 回傳相簿圖片總數。
        @Override
        public int getCount() {
            return images.size();
        }

        // 回傳指定位置的圖片路徑。
        @Override
        public Object getItem(int position) {
            return images.get(position);
        }

        // 回傳指定位置的項目 ID。
        @Override
        public long getItemId(int position) {
            return position;
        }

        // 建立或重複使用縮圖項目 View，顯示圖片與選取標記。
        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Holder holder;
            FrameLayout item;
            if (convertView == null) {
                item = new FrameLayout(GalleryActivity.this);
                item.setLayoutParams(new AbsListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, itemSize));

                holder = new Holder();
                holder.image = new ImageView(GalleryActivity.this);
                holder.image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                holder.image.setBackgroundColor(0xFFDDDDDD);
                item.addView(holder.image, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                holder.shade = new View(GalleryActivity.this);
                holder.shade.setBackgroundColor(0x66000000);
                holder.shade.setVisibility(View.GONE);
                item.addView(holder.shade, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                // 選取標記：圖片左上角圓形藍底＋簡約白色勾
                holder.check = new ImageView(GalleryActivity.this);
                holder.check.setImageResource(R.drawable.ic_check_circle);
                holder.check.setVisibility(View.GONE);
                FrameLayout.LayoutParams checkLp = new FrameLayout.LayoutParams(
                        dp(28), dp(28), Gravity.TOP | Gravity.START);
                checkLp.leftMargin = dp(6);
                checkLp.topMargin = dp(6);
                item.addView(holder.check, checkLp);

                item.setTag(holder);
            } else {
                item = (FrameLayout) convertView;
                holder = (Holder) item.getTag();
            }

            final File file = images.get(position);
            final String path = file.getAbsolutePath();
            holder.image.setTag(path);
            Bitmap cached = thumbCache.get(path);
            if (cached != null) {
                holder.image.setImageBitmap(cached);
            } else {
                holder.image.setImageDrawable(null);
                final Holder h = holder;
                executor.execute(new Runnable() {
                    // 在主執行緒更新解碼完成的縮圖。
                    @Override
                    public void run() {
                        final Bitmap bmp = decodeThumb(path);
                        if (bmp != null) {
                            thumbCache.put(path, bmp);
                        }
                        mainHandler.post(new Runnable() {
                            // 在主執行緒標記縮圖載入失敗。
                            @Override
                            public void run() {
                                if (bmp != null && path.equals(h.image.getTag())) {
                                    h.image.setImageBitmap(bmp);
                                }
                            }
                        });
                    }
                });
            }

            boolean isSelected = selectedPaths.contains(path);
            holder.shade.setVisibility(isSelected ? View.VISIBLE : View.GONE);
            holder.check.setVisibility(isSelected ? View.VISIBLE : View.GONE);
            return item;
        }
    }
}
