package com.fongmi.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.bean.Filter;
import com.fongmi.android.tv.databinding.AdapterFilterBinding;
import com.fongmi.android.tv.impl.FilterListener;

import java.util.List;

public class FilterAdapter extends RecyclerView.Adapter<FilterAdapter.ViewHolder> {

    private final FilterListener listener;
    private final List<Filter> mItems;
    /** 二级筛选那一组的组名（「分类」）：它前面画一条横线，把两级分开；null 时不画。 */
    private final String dividerName;

    public FilterAdapter(FilterListener listener, List<Filter> items) {
        this(listener, items, null);
    }

    public FilterAdapter(FilterListener listener, List<Filter> items, String dividerName) {
        this.listener = listener;
        this.mItems = items;
        this.dividerName = dividerName;
    }

    @Override
    public int getItemCount() {
        return mItems.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterFilterBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Filter item = mItems.get(position);
        // 只有二级那一组前面有横线，且它必须不是第一行（第一行上方没有一级筛选可分）。
        boolean divider = position > 0 && dividerName != null && dividerName.equals(item.getName());
        holder.binding.divider.setVisibility(divider ? View.VISIBLE : View.GONE);
        holder.binding.recycler.setHasFixedSize(true);
        holder.binding.recycler.setItemAnimator(null);
        holder.binding.recycler.setAdapter(new ValueAdapter(listener, item));
    }

    public class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterFilterBinding binding;

        ViewHolder(@NonNull AdapterFilterBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}