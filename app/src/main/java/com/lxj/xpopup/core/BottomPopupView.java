package com.lxj.xpopup.core;

import android.content.Context;

import com.lxj.xpopup.util.XPopupUtils;

/**
 * 底部弹层基类（本体 {@code com.lxj.xpopup.core.BottomPopupView} 的兼容壳）。
 *
 * <p>规则里的 {@code new JavaAdapter(BottomPopupView, { getImplLayoutId, onCreate … })} 靠它继承，
 * {@code getPopupHeight()} 的默认高度也按本体口径取屏幕高度的比例。
 */
public class BottomPopupView extends BasePopupView {

    /** 弹层高度占屏幕的比例（本体默认 0.75）。 */
    protected float heightRatio = 0.75f;

    public BottomPopupView(Context context) {
        super(context);
    }

    public int getPopupHeight() {
        return (int) (XPopupUtils.getScreenHeight(context) * heightRatio);
    }
}
