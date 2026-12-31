package com.fongmi.android.tv.ui.adapter;

import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.AdapterRelateBinding;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * 详情页「相关作品」（季）：一项一张小图标 + 名字，整行画在线路上方。
 *
 * <p>数据只有一个来源——`Vod.getRelates()`，也就是响应里与 `vod_play_from` 同级的
 * `vod_relates`。源不给就 {@link #isEmpty()}，调用方把整行 GONE 掉，详情页与以前一模一样。
 *
 * <p>{@code vod_tag=folder} 的项是二级目录，点了往下一层列表；其余项点了就地换片（同一
 * 详情页重取详情），当前项用 activated 标出来。
 */
public class RelateAdapter extends RecyclerView.Adapter<RelateAdapter.ViewHolder> {

    public interface OnClickListener {

        void onItemClick(Vod item);
    }

    private final OnClickListener mListener;
    private final List<Vod> mItems;
    private String currentId;

    public RelateAdapter(OnClickListener listener) {
        this.mListener = listener;
        this.mItems = new ArrayList<>();
        this.currentId = "";
    }

    public void addAll(List<Vod> items, String currentId) {
        mItems.clear();
        if (items != null) mItems.addAll(items);
        this.currentId = currentId == null ? "" : currentId;
        notifyDataSetChanged();
    }

    public void clear() {
        mItems.clear();
        currentId = "";
        notifyDataSetChanged();
    }

    public boolean isEmpty() {
        return mItems.isEmpty();
    }

    public List<Vod> getItems() {
        return mItems;
    }

    @Override
    public int getItemCount() {
        return mItems.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterRelateBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Vod item = mItems.get(position);
        holder.binding.text.setText(item.getName());
        // 图标是缩小版封面：宽 28dp、高 38dp，按封面比例裁切；地址为空时落文字兜底。
        ImgUtil.load(item.getName(), item.getPic(), holder.binding.icon, true, ResUtil.dp2px(28), ResUtil.dp2px(38));
        boolean current = !TextUtils.isEmpty(currentId) && currentId.equals(item.getId());
        holder.binding.getRoot().setActivated(current);
        holder.binding.getRoot().setSelected(current);
        // 焦点只属于电视：遥控器要走位。触屏端不参与焦点，第一次点击直接就是 onClick
        // （带了 focusableInTouchMode 的项在触摸模式下第一次按下只挪焦点、把这次点击吞掉，要点第二次）。
        boolean tv = com.fongmi.android.tv.utils.Util.isLeanback();
        holder.binding.getRoot().setFocusable(tv);
        holder.binding.getRoot().setFocusableInTouchMode(false);
        holder.binding.getRoot().setOnClickListener(v -> mListener.onItemClick(item));
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterRelateBinding binding;

        ViewHolder(@NonNull AdapterRelateBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
