package com.example.hikerview.ui.view;

import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.plugin.hiker.HikerPopupHost;
import com.lxj.xpopup.core.BasePopupView;
import com.lxj.xpopup.util.XPopupUtils;

/**
 * 本体 {@code com.example.hikerview.ui.view.CustomRecyclerViewPopup} 的兼容壳
 * （source set：app/src/main，电视端 + 手机端共用）。
 *
 * <p>本体是「顶部标题 + 可多列文字列表」的普通弹层（asBottomList / 规则自己 asCustom 时用）。
 * 与 {@link CustomCenterRecyclerViewPopup} 行为同形，区别只在没有居中约束、点击后是否关窗由
 * {@code dismissWhenClick} 决定，所以这里单独一份、不共享基类，避免一个改动波到另一条链路。
 */
public class CustomRecyclerViewPopup extends BasePopupView {

    public interface ClickListener {
        void click(Object value, int index);

        void onLongClick(Object value, int index);
    }

    private String title = "请选择";
    private Object options;
    private int columns = 1;
    private int selectedIndex = -1;
    private boolean dismissWhenClick = true;
    private ClickListener clickListener;

    public CustomRecyclerViewPopup(Context context) {
        super(context);
    }

    public CustomRecyclerViewPopup withTitle(String title) {
        this.title = TextUtils.isEmpty(title) ? "请选择" : title;
        return this;
    }

    public CustomRecyclerViewPopup with(Object options, int columns, Object listener) {
        this.options = options;
        if (columns > 0) this.columns = columns;
        if (listener instanceof ClickListener) this.clickListener = (ClickListener) listener;
        return this;
    }

    public CustomRecyclerViewPopup withSelectedIndex(int index) {
        this.selectedIndex = index;
        return this;
    }

    public CustomRecyclerViewPopup dismissWhenClick(boolean dismiss) {
        this.dismissWhenClick = dismiss;
        setAutoDismiss(dismiss);
        return this;
    }

    @Override
    protected View buildContent(Context ui) {
        LinearLayout root = new LinearLayout(ui);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(com.fongmi.android.tv.R.drawable.shape_dialog_glass_panel);
        int pad = com.example.hikerview.utils.DisplayUtil.dpToPx(ui, 12);
        root.setPadding(pad, pad, pad, pad);

        TextView titleView = new TextView(ui);
        titleView.setText(title);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        titleView.setGravity(Gravity.CENTER);
        titleView.setPadding(0, pad, 0, pad);
        root.addView(titleView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        RecyclerView recycler = new RecyclerView(ui);
        recycler.setLayoutManager(new GridLayoutManager(ui, columns));
        recycler.setAdapter(new TextAdapter(ui));
        int height = XPopupUtils.getScreenHeight(ui) / 2;
        root.addView(recycler, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height));
        return root;
    }

    private int size() {
        if (options instanceof Object[]) return ((Object[]) options).length;
        if (options instanceof java.util.List) return ((java.util.List) options).size();
        return 0;
    }

    private String textAt(int index) {
        Object value = null;
        if (options instanceof Object[]) {
            Object[] array = (Object[]) options;
            if (index >= 0 && index < array.length) value = array[index];
        } else if (options instanceof java.util.List) {
            java.util.List list = (java.util.List) options;
            if (index >= 0 && index < list.size()) value = list.get(index);
        }
        return value == null ? "" : String.valueOf(value);
    }

    private class TextAdapter extends RecyclerView.Adapter<SimpleHolder> {

        TextAdapter(Context context) {
        }

        @Override
        public int getItemCount() {
            return size();
        }

        @Override
        public SimpleHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            TextView cell = new TextView(parent.getContext());
            cell.setTextColor(Color.WHITE);
            cell.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            cell.setGravity(Gravity.CENTER);
            cell.setFocusable(true);
            int pad = com.example.hikerview.utils.DisplayUtil.dpToPx(parent.getContext(), 10);
            cell.setPadding(pad, pad, pad, pad);
            cell.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            return new SimpleHolder(cell);
        }

        @Override
        public void onBindViewHolder(SimpleHolder holder, int position) {
            TextView cell = (TextView) holder.itemView;
            cell.setText(textAt(position));
            cell.setAlpha(position == selectedIndex ? 1f : 0.86f);
            cell.setOnClickListener(view -> {
                int index = holder.getAdapterPosition();
                if (index < 0) return;
                ClickListener listener = clickListener;
                Object value = textAt(index);
                if (dismissWhenClick) dismissWith(null);
                HikerPopupHost.runTask(() -> {
                    if (listener != null) listener.click(value, index);
                });
            });
        }
    }

    private static class SimpleHolder extends RecyclerView.ViewHolder {
        SimpleHolder(View itemView) {
            super(itemView);
        }
    }
}
