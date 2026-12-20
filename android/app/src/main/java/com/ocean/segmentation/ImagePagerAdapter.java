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
    private Bitmap tempBitmap;
    private final int backgroundColor;

    public ImagePagerAdapter(Context context, int backgroundColor) {
        this.context = context;
        this.backgroundColor = backgroundColor;
    }

    public void setPaths(List<String> newPaths) {
        paths.clear();
        if (newPaths != null) {
            paths.addAll(newPaths);
        }
    }

    // 暫時顯示在主頁最新頁的 Bitmap（例如純海篩選結果），不寫入歷史檔
    public void setTempBitmap(Bitmap bitmap) {
        tempBitmap = bitmap;
    }

    public int getTempOffset() {
        return tempBitmap != null ? 1 : 0;
    }

    static class Holder extends RecyclerView.ViewHolder {
        final ZoomImageView image;

        Holder(ZoomImageView view) {
            super(view);
            image = view;
        }
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ZoomImageView view = new ZoomImageView(context);
        view.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        view.setBackgroundColor(backgroundColor);
        return new Holder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        int offset = getTempOffset();
        if (offset == 1 && position == 0) {
            holder.image.setImageBitmap(tempBitmap);
            return;
        }
        int fileIndex = position - offset;
        if (fileIndex < 0 || fileIndex >= paths.size()) {
            holder.image.setImageBitmap(null);
            return;
        }
        Bitmap bitmap = BitmapFactory.decodeFile(paths.get(fileIndex));
        holder.image.setImageBitmap(bitmap);
    }

    @Override
    public void onViewRecycled(@NonNull Holder holder) {
        super.onViewRecycled(holder);
        holder.image.setImageBitmap(null);
    }

    @Override
    public int getItemCount() {
        return paths.size() + getTempOffset();
    }
}
