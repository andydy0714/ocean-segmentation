package com.ocean.segmentation;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

/** ViewPager2 圖片頁面 adapter：每頁都是可直接縮放、拖曳的 ZoomImageView。 */
public class ImagePagerAdapter extends RecyclerView.Adapter<ImagePagerAdapter.Holder> {

    private final Context context;
    private final List<String> paths = new ArrayList<>();
    private final int backgroundColor;

    // 建立圖片分頁轉接器並設定背景色。
    public ImagePagerAdapter(Context context, int backgroundColor) {
        this.context = context;
        this.backgroundColor = backgroundColor;
    }

    // 更新要顯示的圖片路徑清單並重新整理。
    public void setPaths(List<String> newPaths) {
        paths.clear();
        if (newPaths != null) {
            paths.addAll(newPaths);
        }
    }

    static class Holder extends RecyclerView.ViewHolder {
        final ZoomImageView image;

        // 保存單一頁面的縮放圖片檢視物件。
        Holder(ZoomImageView view) {
            super(view);
            image = view;
        }
    }

    // 建立新的圖片頁面 ViewHolder。
    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ZoomImageView view = new ZoomImageView(context);
        view.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        view.setBackgroundColor(backgroundColor);
        return new Holder(view);
    }

    // 將指定位置的圖片檔案解碼後載入頁面。
    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        if (position < 0 || position >= paths.size()) {
            holder.image.setImageBitmap(null);
            return;
        }
        Bitmap bitmap = BitmapFactory.decodeFile(paths.get(position));
        holder.image.setImageBitmap(bitmap);
    }

    // 頁面回收時釋放圖片資源。
    @Override
    public void onViewRecycled(@NonNull Holder holder) {
        super.onViewRecycled(holder);
        holder.image.setImageBitmap(null);
    }

    // 回傳頁面總數。
    @Override
    public int getItemCount() {
        return paths.size();
    }
}
