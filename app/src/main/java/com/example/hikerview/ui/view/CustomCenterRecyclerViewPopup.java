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
 * 本体 {@code com.example.hikerview.ui.view.CustomCenterRecyclerViewPopup} 的兼容壳
 * （source set：app/src/main，电视端 + 手机端共用）。
 *
 * <p>规则用法：{@code new CustomCenterRecyclerViewPopup(ctx).withTitle(t).with(array, 列数, clickListener)}
 * 再 asCustom 弹出。与底部图标弹层不同，这里装的是**纯文字项**，没有 adapter 参与，
 * 所以宿主可以自己把选项画出来，并把点击按本体的签名回调给规则的 ClickListener。
 */
public class CustomCenterRecyclerViewPopup extends BasePopupView {

    public interface ClickListener {
        void click(Object value, int index);

        void onLongClick(Object value, int index);
    }

    private String title = "请选择";
    private Object options;
    private int columns = 1;
    private int selectedIndex = -1;
    private ClickListener clickListener;

    public CustomCenterRecyclerViewPopup(Context context) {
        super(context);
    }

    public CustomCenterRecyclerViewPopup withTitle(String title) {
        this.title = TextUtils.isEmpty(title) ? "请选择" : title;
        return this;
    }

    public CustomCenterRecyclerViewPopup with(Object options, int columns, Object listener) {
        this.options = options;
        if (columns > 0) this.columns = columns;
        if (listener instanceof ClickListener) this.clickListener = (ClickListener) listener;
        return this;
    }

    public CustomCenterRecyclerViewPopup withSelectedIndex(int index) {
        this.selectedIndex = index;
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
        int height = Math.min(XPopupUtils.getScreenHeight(ui) * 3 / 5,
                com.example.hikerview.utils.DisplayUtil.dpToPx(ui, 64) * Math.max(1, size() / Math.max(1, columns) + 1));
        recycler.setAdapter(new TextAdapter(ui));
        root.addView(recycler, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height));
        return root;
    }

    private int size() {
        if (options == null) return 0;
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

    private class TextAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        private final Context context;

        TextAdapter(Context context) {
            this.context = context;
        }

        @Override
        public int getItemCount() {
            return size();
        }

        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            TextView cell = new TextView(parent.getContext());
            cell.setTextColor(Color.WHITE);
            cell.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            cell.setGravity(Gravity.CENTER);
            cell.setFocusable(true);
            int pad = com.example.hikerview.utils.DisplayUtil.dpToPx(parent.getContext(), 10);
            cell.setPadding(pad, pad, pad, pad);
            cell.setBackgroundResource(com.fongmi.android.tv.R.drawable.shape_dialog_glass_panel);
            cell.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            return new SimpleHolder(cell);
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
            TextView cell = (TextView) holder.itemView;
            cell.setText(textAt(position));
            cell.setAlpha(position == selectedIndex ? 1f : 0.86f);
            cell.setOnClickListener(view -> {
                int index = holder.getAdapterPosition();
                if (index < 0) return;
                ClickListener listener = clickListener;
                Object value = textAt(index);
                boolean autoDismiss = isAutoDismiss();
                if (autoDismiss) dismissWith(null);
                // 点击回调走工作线程并保留 refresh 判定；本体就是这样「点完→关窗→规则自己刷新」。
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
