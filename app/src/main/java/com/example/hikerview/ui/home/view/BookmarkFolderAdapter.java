package com.example.hikerview.ui.home.view;

import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import com.example.hikerview.model.Bookmark;
import com.fongmi.android.tv.plugin.hiker.HikerPopupHost;

import java.util.List;

/**
 * 本体 {@code com.example.hikerview.ui.home.view.BookmarkFolderAdapter} 的兼容壳
 * （source set：app/src/main，电视端 + 手机端共用）。
 *
 * <p>规则侧（hikerPop 的 {@code selectBottomResIcon}）拿它做两件事：
 *
 * <ol>
 *   <li>用 {@code new JavaAdapter(IconAdapter, { onBindViewHolder })} **继承**它，在自己的
 *       onBindViewHolder 里补长按监听，再 {@code super$onBindViewHolder} 回基类绑数据；</li>
 *   <li>把它 {@code setAdapter} 到弹层里的 RecyclerView 上，点击落到构造时传进来的监听器。</li>
 * </ol>
 *
 * <p>所以这里的签名必须与本体一致、且**不能用泛型 VH**：{@code onBindViewHolder(RecyclerView.ViewHolder, int)}
 * 才能让 JavaAdapter 的 super$ 调用对上；宿主的实现是「一列图标 + 一行名字」的格子，
 * 与规则无关的那部分（下载、投屏、多选）在本体是 adapter 自己的事，这里不提供。
 */
public class BookmarkFolderAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    /** 本体同名内部类：规则用 {@code viewHolder instanceof IconAdapter.TitleHolder} 判类型。 */
    public static class TitleHolder extends RecyclerView.ViewHolder {

        /** 单格底板：规则会按 id {@code R.id.item_bg} 找它挂长按。 */
        public final View item_bg;
        public final ImageView icon;
        public final TextView title;

        public TitleHolder(View itemView, View item_bg, ImageView icon, TextView title) {
            super(itemView);
            this.item_bg = item_bg;
            this.icon = icon;
            this.title = title;
        }
    }

    private final Context context;
    /** 本体这里是 {@code List<Bookmark>}，规则改列表（change）时是就地改这个实例，所以只留引用、不复制。 */
    private final List items;
    private final Object listener;
    private int selectedIndex = -1;

    public BookmarkFolderAdapter(Context context, List items, Object listener, boolean grid) {
        this.context = context;
        this.items = items;
        this.listener = listener;
    }

    public void setSelectedIndex(int index) {
        this.selectedIndex = index;
    }

    public int getSelectedIndex() {
        return selectedIndex;
    }

    @Override
    public int getItemCount() {
        return items == null ? 0 : items.size();
    }

    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
        LinearLayout box = new LinearLayout(parent.getContext());
        box.setId(com.example.hikerview.R.id.item_bg);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = dp(parent.getContext(), 8);
        box.setPadding(pad, pad, pad, pad);
        box.setFocusable(true);
        box.setFocusableInTouchMode(false);
        box.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        ImageView icon = new ImageView(parent.getContext());
        icon.setId(com.fongmi.android.tv.R.id.hiker_popup_icon);
        icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(parent.getContext(), 40), dp(parent.getContext(), 40));
        icon.setLayoutParams(iconParams);
        box.addView(icon);

        TextView title = new TextView(parent.getContext());
        title.setId(com.fongmi.android.tv.R.id.hiker_popup_name);
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        title.setGravity(Gravity.CENTER);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        textParams.topMargin = dp(parent.getContext(), 4);
        title.setLayoutParams(textParams);
        box.addView(title);

        TitleHolder holder = new TitleHolder(box, box, icon, title);
        box.setOnClickListener(view -> {
            int position = holder.getAdapterPosition();
            if (position < 0) return;
            // 点击是规则的闭包：宿主不在这里自己处理，交给弹窗线程池（见 HikerPopupHost）。
            HikerPopupHost.runCallback(listener, new Object[]{view, position});
        });
        return holder;
    }

    @Override
    public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
        if (!(holder instanceof TitleHolder)) return;
        TitleHolder cell = (TitleHolder) holder;
        Object raw = items == null || position < 0 || position >= items.size() ? null : items.get(position);
        String name = "";
        String icon = "";
        if (raw instanceof Bookmark) {
            name = ((Bookmark) raw).getTitle();
            icon = ((Bookmark) raw).getIcon();
        } else if (raw instanceof org.mozilla.javascript.Scriptable) {
            // 规则自己拼的图标列表（{title, icon, url} 这种纯 JS 对象）也要能显示出名字和图标：
            // 本体那边列表里装的都是 Bookmark，宿主这边必须同时认 JS 对象，否则格子只剩 [object Object]
            org.mozilla.javascript.Scriptable cell0 = (org.mozilla.javascript.Scriptable) raw;
            name = scriptText(cell0, "title");
            if (TextUtils.isEmpty(name)) name = scriptText(cell0, "name");
            icon = scriptText(cell0, "icon");
        } else if (raw != null) {
            name = String.valueOf(raw);
        }
        cell.title.setText(name);
        boolean picture = !TextUtils.isEmpty(icon) && !icon.startsWith("hiker://");
        cell.icon.setVisibility(picture ? View.VISIBLE : View.GONE);
        if (picture) {
            com.fongmi.android.tv.utils.ImgUtil.load(name, icon, cell.icon, false, 0, 0);
        }
        cell.itemView.setAlpha(position == selectedIndex ? 1f : 0.86f);
        cell.itemView.setTag(position);
    }

    private static int dp(Context context, int value) {
        return com.example.hikerview.utils.DisplayUtil.dpToPx(context, value);
    }

    /** 读 JS 对象上的字符串字段；没有就返回空串（不抛错，绑定过程不能因为一个字段断掉）。 */
    private static String scriptText(org.mozilla.javascript.Scriptable obj, String key) {
        try {
            Object value = org.mozilla.javascript.ScriptableObject.getProperty(obj, key);
            if (value == org.mozilla.javascript.Scriptable.NOT_FOUND
                    || value instanceof org.mozilla.javascript.Undefined || value == null) {
                return "";
            }
            if (value instanceof org.mozilla.javascript.Wrapper) {
                value = ((org.mozilla.javascript.Wrapper) value).unwrap();
            }
            return String.valueOf(value);
        } catch (Throwable e) {
            com.github.catvod.crawler.SpiderDebug.log("hiker",
                    "图标列表读 JS 字段失败 key=%s err=%s", key, String.valueOf(e));
            return "";
        }
    }
}
