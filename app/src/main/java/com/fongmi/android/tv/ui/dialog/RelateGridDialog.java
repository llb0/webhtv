package com.fongmi.android.tv.ui.dialog;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;

import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.ui.adapter.RelateGridAdapter;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.List;

/** 相关作品超出一屏时的「更多」：整份网格显示，点哪一格就走哪一条（folder 进目录，否则开新详情页）。 */
public class RelateGridDialog {

    public interface OnClickListener {

        void onItemClick(Vod item);
    }

    public static void show(Activity activity, List<Vod> items, String currentId, OnClickListener listener) {
        if (activity == null || items == null || items.isEmpty()) return;
        int pad = ResUtil.dp2px(16);
        RecyclerView grid = new RecyclerView(activity);
        grid.setLayoutManager(new GridLayoutManager(activity, 3));
        grid.setClipToPadding(false);
        grid.setPadding(pad, pad, pad, pad);
        grid.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog[] holder = new AlertDialog[1];
        RelateGridAdapter adapter = new RelateGridAdapter(item -> {
            if (holder[0] != null) holder[0].dismiss();
            listener.onItemClick(item);
        });
        adapter.addAll(items, currentId);
        grid.setAdapter(adapter);
        holder[0] = new AlertDialog.Builder(activity)
            .setTitle("相关作品")
            .setView(grid)
            .setNegativeButton(android.R.string.cancel, null)
            .create();
        holder[0].show();
        // 电视端默认焦点落在第一格上，不用先摸方向键找位置。
        grid.post(() -> {
            View first = grid.getChildAt(0);
            if (first != null) first.requestFocus();
            else grid.requestFocus();
        });
    }
}
