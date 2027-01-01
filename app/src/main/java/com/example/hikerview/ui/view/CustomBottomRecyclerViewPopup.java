package com.example.hikerview.ui.view;

import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.plugin.hiker.HikerPopupHost;
import com.lxj.xpopup.core.BottomPopupView;
import com.lxj.xpopup.util.XPopupUtils;

/**
 * 本体 {@code com.example.hikerview.ui.view.CustomBottomRecyclerViewPopup} 的兼容壳
 * （source set：app/src/main，电视端 + 手机端共用）。
 *
 * <p>规则的用法是一条链：{@code new CustomBottomRecyclerViewPopup(ctx).withTitle(..).withHeight(..)
 * .dismissWhenClick(..).with(list, 列数, ClickListener).withOnCreateCallback(cb)}，然后由
 * {@code XPopup.Builder.asCustom(它).show()} 弹出；列表和点击其实都在规则自己的 adapter 里
 * （{@code withOnCreateCallback} 里 setAdapter），宿主这里只负责**给一个真正的 RecyclerView**
 * 和一个标题，外加把 onCreate 回调按本体时机调一次。
 *
 * <p>所以它绝不自己画列表：一旦宿主自己出条目，规则那边的点击就落空（它的 click 挂在 adapter 上）。
 */
public class CustomBottomRecyclerViewPopup extends BottomPopupView {

    public interface ClickListener {
        void click(Object value, int index);

        void onLongClick(Object value, int index);
    }

    private String title = "请选择";
    private Object items;
    private int columns = 2;
    private int selectedIndex = -1;
    private Object onCreateCallback;
    private Object menuClickListener;
    private TextView titleView;
    private RecyclerView recycler;
    private int spanCount = 2;

    public CustomBottomRecyclerViewPopup(Context context) {
        super(context);
    }

    public CustomBottomRecyclerViewPopup withTitle(String title) {
        this.title = TextUtils.isEmpty(title) ? "请选择" : title;
        return this;
    }

    public CustomBottomRecyclerViewPopup withHeight(float height) {
        if (height > 0 && height <= 1) this.heightRatio = height;
        return this;
    }

    public CustomBottomRecyclerViewPopup dismissWhenClick(boolean dismiss) {
        setAutoDismiss(dismiss);
        return this;
    }

    /** 参数一律收 Object：规则传的是 JS 数组或 java.util.ArrayList，交给 adapter 自己解释。 */
    public CustomBottomRecyclerViewPopup with(Object items, int columns, Object listener) {
        this.items = items;
        if (columns > 0) {
            this.columns = columns;
            this.spanCount = columns;
        }
        return this;
    }

    public CustomBottomRecyclerViewPopup withSelectedIndex(int index) {
        this.selectedIndex = index;
        return this;
    }

    public CustomBottomRecyclerViewPopup withOnCreateCallback(Object callback) {
        this.onCreateCallback = callback;
        return this;
    }

    public CustomBottomRecyclerViewPopup withMenu(Object listener) {
        this.menuClickListener = listener;
        return this;
    }

    public void changeSpanCount(int count) {
        if (count <= 0) return;
        spanCount = count;
        RecyclerView view = recycler;
        if (view == null) return;
        view.post(() -> {
            RecyclerView.LayoutManager manager = view.getLayoutManager();
            if (manager instanceof GridLayoutManager) ((GridLayoutManager) manager).setSpanCount(count);
        });
    }

    protected int getImplLayoutId() {
        return 0;
    }

    @Override
    protected View buildContent(Context ui) {
        LinearLayout root = new LinearLayout(ui);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(com.fongmi.android.tv.R.drawable.shape_dialog_glass_panel);
        int pad = com.example.hikerview.utils.DisplayUtil.dpToPx(ui, 12);
        root.setPadding(pad, pad, pad, pad);

        titleView = new TextView(ui);
        titleView.setId(com.example.hikerview.R.id.title);
        titleView.setText(title);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        titleView.setGravity(Gravity.CENTER);
        titleView.setPadding(0, pad, 0, pad);
        root.addView(titleView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        recycler = new RecyclerView(ui);
        recycler.setId(com.example.hikerview.R.id.recyclerView);
        recycler.setClipToPadding(false);
        recycler.setLayoutManager(new GridLayoutManager(ui, spanCount));
        int height = (int) (XPopupUtils.getScreenHeight(ui) * heightRatio);
        root.addView(recycler, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height));

        if (menuClickListener instanceof org.mozilla.javascript.Function) {
            // 本体把「菜单」做成标题栏右侧的一个按钮；宿主没有那一栏，规则也很少用，这里只记录。
            com.github.catvod.crawler.SpiderDebug.log("hiker", "规则弹层要了菜单按钮，宿主弹层未画该按钮");
        }
        return root;
    }

    @Override
    protected void onContentReady() {
        if (!(onCreateCallback instanceof org.mozilla.javascript.Function)) return;
        // 本体在 onCreate 里回调，规则正是靠它把 adapter 挂到 recyclerView 上；时机必须在这之前。
        HikerPopupHost.runInline(onCreateCallback, new Object[]{this});
    }
}
