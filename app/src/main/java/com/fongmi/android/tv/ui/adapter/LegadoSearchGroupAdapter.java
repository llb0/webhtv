package com.fongmi.android.tv.ui.adapter;

import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.databinding.ItemLegadoGroupBinding;
import com.fongmi.android.tv.reader.source.LegadoSearchSession;

import java.util.ArrayList;
import java.util.List;

/** 搜索结果按「书名 + 作者」聚合，角标是来源数，和 Legado 搜索列表一致。 */
public class LegadoSearchGroupAdapter extends RecyclerView.Adapter<LegadoSearchGroupAdapter.Holder> {

    public interface OnClickListener {
        void onGroupClick(LegadoSearchSession.Group group);
    }

    private final List<LegadoSearchSession.Group> items = new ArrayList<>();
    private final OnClickListener listener;

    public LegadoSearchGroupAdapter(OnClickListener listener) {
        this.listener = listener;
    }

    public void setItems(List<LegadoSearchSession.Group> list) {
        items.clear();
        if (list != null) items.addAll(list);
        notifyDataSetChanged();
    }

    public int size() {
        return items.size();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(ItemLegadoGroupBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        LegadoSearchSession.Group group = items.get(position);
        holder.binding.name.setText(TextUtils.isEmpty(group.name) ? "未命名" : group.name);
        String author = TextUtils.isEmpty(group.author) ? "作者未知" : group.author;
        holder.binding.meta.setText(author + "  ·  " + group.sourceCount() + " 个书源");
        holder.binding.count.setText(String.valueOf(group.sourceCount()));
        holder.binding.count.setVisibility(View.VISIBLE);
        holder.binding.getRoot().setOnClickListener(v -> {
            if (listener != null) listener.onGroupClick(group);
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class Holder extends RecyclerView.ViewHolder {
        final ItemLegadoGroupBinding binding;

        Holder(ItemLegadoGroupBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
