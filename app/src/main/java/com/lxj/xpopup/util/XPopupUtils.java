package com.lxj.xpopup.util;

import android.content.Context;

import com.fongmi.android.tv.App;

/** 本体 {@code XPopupUtils} 的兼容壳：规则只用到屏幕高度（弹层高度按它的比例算）。 */
public final class XPopupUtils {

    private XPopupUtils() {
    }

    public static int getScreenHeight(Context context) {
        Context ctx = context != null ? context : App.get();
        if (ctx == null) return 1920;
        return ctx.getResources().getDisplayMetrics().heightPixels;
    }
}
