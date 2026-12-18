package com.ocean.segmentation;

import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;

/** 全螢幕查看單張辨識結果：雙指縮放、拖曳、左右滑動切換上一張／下一張。 */
public class ViewerActivity extends Activity {

    public static final String EXTRA_PATHS = "paths";
    public static final String EXTRA_INDEX = "index";

    private ArrayList<String> paths = new ArrayList<>();
    private int index = 0;
    private ZoomImageView imageView;
    private TextView counter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ArrayList<String> extra = getIntent().getStringArrayListExtra(EXTRA_PATHS);
        if (extra != null) {
            paths = extra;
        }
        index = getIntent().getIntExtra(EXTRA_INDEX, 0);
        if (index < 0 || index >= paths.size()) {
            index = 0;
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        Button back = new Button(this);
        back.setText("返回");
        back.setTextSize(13);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        topBar.addView(back);

        counter = new TextView(this);
        counter.setTextColor(Color.WHITE);
        counter.setTextSize(15);
        topBar.addView(counter, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(topBar);

        imageView = new ZoomImageView(this);
        imageView.setBackgroundColor(Color.BLACK);
        imageView.setOnSwipeListener(new ZoomImageView.OnSwipeListener() {
            @Override
            public void onSwipeLeft() {
                if (index < paths.size() - 1) {
                    index++;
                    showCurrent();
                }
            }

            @Override
            public void onSwipeRight() {
                if (index > 0) {
                    index--;
                    showCurrent();
                }
            }
        });
        root.addView(imageView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        UiUtil.applySystemBarPadding(root, 16);
        showCurrent();
    }

    private void showCurrent() {
        if (paths.isEmpty() || index < 0 || index >= paths.size()) {
            counter.setText("0 / 0");
            return;
        }
        File file = new File(paths.get(index));
        Bitmap bitmap = BitmapFactory.decodeFile(file.getAbsolutePath());
        if (bitmap != null) {
            imageView.setImageBitmap(bitmap);
        }
        counter.setText((index + 1) + " / " + paths.size());
        setTitle(file.getName());
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        imageView.post(new Runnable() {
            @Override
            public void run() {
                imageView.resetToFit();
            }
        });
    }
}
