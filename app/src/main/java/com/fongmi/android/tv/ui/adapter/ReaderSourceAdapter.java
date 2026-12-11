package com.fongmi.android.tv.ui.adapter;

import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.databinding.ItemReaderSourceBinding;
import com.fongmi.android.tv.reader.source.LegadoSource;

import java.util.ArrayList;
import java.util.List;

public class ReaderSourceAdapter extends RecyclerView.Adapter<ReaderSourceAdapter.Holder> {

    public interface OnClickListener {
        void onItemClick(LegadoSource source);

        void onToggleClick(LegadoSource source);

        void onDeleteClick(LegadoSource source);
    }

    private final List<LegadoSource> items = new ArrayList<>();
    private final OnClickListener listener;

    public ReaderSourceAdapter(OnClickListener listener) {
        this.listener = listener;
    }

    public void setItems(List<LegadoSource> sources) {
        items.clear();
        if (sources != null) items.addAll(sources);
        notifyDataSetChanged();
    }

    public int size() {
        return items.size();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(ItemReaderSourceBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        LegadoSource source = items.get(position);
        holder.binding.name.setText(TextUtils.isEmpty(source.name) ? "未命名书源" : source.name);
        StringBuilder meta = new StringBuilder();
        if (!TextUtils.isEmpty(source.group)) meta.append(source.group).append("  ·  ");
        if (!TextUtils.isEmpty(source.url)) meta.append(source.url);
        holder.binding.meta.setText(meta.toString());
        holder.binding.getRoot().setAlpha(source.enabled ? 1f : 0.5f);
        holder.binding.toggle.setText(source.enabled ? "停用" : "启用");
        holder.binding.getRoot().setOnClickListener(v -> {
            if (listener != null) listener.onItemClick(source);
        });
        holder.binding.toggle.setOnClickListener(v -> {
            if (listener != null) listener.onToggleClick(source);
        });
        holder.binding.delete.setOnClickListener(v -> {
            if (listener != null) listener.onDeleteClick(source);
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class Holder extends RecyclerView.ViewHolder {
        final ItemReaderSourceBinding binding;

        Holder(ItemReaderSourceBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
