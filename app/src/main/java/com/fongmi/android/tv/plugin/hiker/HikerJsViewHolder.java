package com.fongmi.android.tv.plugin.hiker;

import android.view.View;

import androidx.recyclerview.widget.RecyclerView;

import org.mozilla.javascript.Scriptable;

/**
 * 规则 {@code new JavaAdapter(RecyclerView.ViewHolder, {…})} 的宿主实现
 * （source set：{@code app/src/main}，电视端 + 手机端共用）。
 *
 * <p>{@code RecyclerView.ViewHolder} 是抽象类、但没有任何抽象方法，规则继承它只是为了得到一个
 * 「能包住自己 new 出来的 view 的 holder」。宿主给一个具体子类就够，不涉及覆写；
 * proxy 只留作排查线索，不参与绑定。
 */
public class HikerJsViewHolder extends RecyclerView.ViewHolder {

    private final Scriptable proxy;

    public HikerJsViewHolder(View itemView, Scriptable proxy) {
        super(itemView);
        this.proxy = proxy;
    }

    /** 规则传进来的覆写对象（排查用：这些覆写宿主没有转发生效）。 */
    public Scriptable bridgeProxy() {
        return proxy;
    }
}
