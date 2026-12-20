package com.ocean.segmentation;

import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.viewpager2.widget.ViewPager2;

import java.util.ArrayList;

/** 全螢幕查看辨識結果：ViewPager2 左右滑動切換、雙指縮放、拖曳、雙擊放大/還原。 */
public class ViewerActivity extends Activity {

    public static final String EXTRA_PATHS = "paths";
    public static final String EXTRA_INDEX = "index";
    public static final String EXTRA_TITLE = "title";

    private ArrayList<String> paths = new ArrayList<>();
    private int index = 0;
    private ViewPager2 pager;
    private ImagePagerAdapter adapter;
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
        root.setBackgroundColor(Color.WHITE);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        // 返回箭頭與頁面標題緊鄰
        topBar.addView(UiUtil.makeBackArrow(this));

        TextView title = new TextView(this);
        String pageTitle = getIntent().getStringExtra(EXTRA_TITLE);
        title.setText(pageTitle != null ? pageTitle : "辨識結果");
        title.setTextSize(20);
        title.setTextColor(0xFF222222);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.leftMargin = 8;
        topBar.addView(title, titleLp);

        View spacer = new View(this);
        topBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        counter = new TextView(this);
        counter.setTextColor(0xFF666666);
        counter.setTextSize(15);
        counter.setPadding(0, 0, dp(8), 0);
        topBar.addView(counter);

        root.addView(topBar);

        pager = new ViewPager2(this);
        pager.setOrientation(ViewPager2.ORIENTATION_HORIZONTAL);
        pager.setOffscreenPageLimit(1);
        pager.setBackgroundColor(Color.WHITE);
        adapter = new ImagePagerAdapter(this, Color.WHITE);
        adapter.setPaths(paths);
        pager.setAdapter(adapter);
        pager.setCurrentItem(index, false);
        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                index = position;
                updateCounter();
            }
        });
        root.addView(pager, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        UiUtil.applySystemBarPadding(root, 16);
        updateCounter();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void updateCounter() {
        if (paths.isEmpty()) {
            counter.setText("0 / 0");
        } else {
            counter.setText((index + 1) + " / " + paths.size());
        }
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // 螢幕方向改變後重新適配目前頁面
        pager.post(new Runnable() {
            @Override
            public void run() {
                adapter.notifyDataSetChanged();
            }
        });
    }
}
