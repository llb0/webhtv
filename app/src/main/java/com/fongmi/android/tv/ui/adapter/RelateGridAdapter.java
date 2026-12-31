package com.fongmi.android.tv.ui.adapter;

import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.AdapterRelateGridBinding;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.ArrayList;
import java.util.List;

/** 「更多」弹窗里的相关作品网格：一格一张封面 + 名字，各自取自己的 vod_pic/vod_name。 */
public class RelateGridAdapter extends RecyclerView.Adapter<RelateGridAdapter.ViewHolder> {

    public interface OnClickListener {

        void onItemClick(Vod item);
    }

    private final OnClickListener mListener;
    private final List<Vod> mItems;
    private String currentId;

    public RelateGridAdapter(OnClickListener listener) {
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

    @Override
    public int getItemCount() {
        return mItems.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterRelateGridBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Vod item = mItems.get(position);
        holder.binding.text.setText(item.getName());
        ImgUtil.load(item.getName(), item.getPic(), holder.binding.icon, true, ResUtil.dp2px(56), ResUtil.dp2px(74));
        boolean current = !TextUtils.isEmpty(currentId) && currentId.equals(item.getId());
        holder.binding.getRoot().setActivated(current);
        holder.binding.getRoot().setSelected(current);
        holder.binding.getRoot().setOnClickListener(v -> mListener.onItemClick(item));
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterRelateGridBinding binding;

        ViewHolder(@NonNull AdapterRelateGridBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
