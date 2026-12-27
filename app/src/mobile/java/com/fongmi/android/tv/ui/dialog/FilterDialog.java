package com.fongmi.android.tv.ui.dialog;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.bean.Filter;
import com.fongmi.android.tv.databinding.DialogFilterBinding;
import com.fongmi.android.tv.impl.FilterListener;
import com.fongmi.android.tv.ui.adapter.FilterAdapter;

import java.util.List;

public class FilterDialog extends BaseBottomSheetDialog {

    private DialogFilterBinding binding;
    private FilterListener listener;
    private List<Filter> filter;
    /** 二级筛选组名：它前面画一条横线（一级筛选在上、二级在下）。 */
    private String dividerName;

    public static FilterDialog create() {
        return new FilterDialog();
    }

    public FilterDialog filter(List<Filter> filter) {
        return filter(filter, null);
    }

    public FilterDialog filter(List<Filter> filter, String dividerName) {
        this.filter = filter;
        this.dividerName = dividerName;
        return this;
    }

    /**
     * 分类页重算了筛选组（切换一级筛选后本页回来了新的「分类」组）：弹窗开着就按新组重建。
     *
     * <p>重建走的是同一个 {@link #initView()} 路径，不另开一条渲染链路；原来那条
     * 「顶部条 + 弹窗」两条链路的写法已经撤掉了。
     */
    public void refresh(List<Filter> filter, String dividerName) {
        this.filter = filter;
        this.dividerName = dividerName;
        if (binding == null) return;
        binding.recycler.setAdapter(new FilterAdapter(listener, filter, dividerName));
    }

    public void show(Fragment fragment) {
        for (Fragment f : fragment.getChildFragmentManager().getFragments()) if (f instanceof FilterDialog) return;
        show(fragment.getChildFragmentManager(), null);
        this.listener = (FilterListener) fragment;
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return binding = DialogFilterBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        binding.recycler.setHasFixedSize(true);
        binding.recycler.setAdapter(new FilterAdapter(listener, filter, dividerName));
    }

    @Override
    protected boolean transparent() {
        return true;
    }
}
