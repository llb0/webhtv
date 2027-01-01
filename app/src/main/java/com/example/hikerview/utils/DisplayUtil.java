package com.example.hikerview.utils;

import android.content.Context;
import android.content.res.Resources;

import com.fongmi.android.tv.App;

/**
 * 本体 {@code com.example.hikerview.utils.DisplayUtil} 的最小兼容壳（source set：app/src/main，双端共用）。
 *
 * <p>规则里是 {@code DisplayUtil.dpToPx(getActivityContext(), 16)}，而宿主故意不给规则 Activity
 * （{@code getCurrentActivity()} 返回 null），所以第一个参数经常是 null —— 这里必须按 null 兜到
 * 应用资源上，否则规则在算圆角的第一行就 NPE，整段弹窗代码直接进 catch。
 */
public final class DisplayUtil {

    private DisplayUtil() {
    }

    public static int dpToPx(Context context, int dp) {
        Resources resources = context != null ? context.getResources() : (App.get() == null ? null : App.get().getResources());
        if (resources == null) return dp;
        return (int) (dp * resources.getDisplayMetrics().density + 0.5f);
    }

    public static int dpToPx(float dp) {
        return dpToPx(null, (int) dp);
    }
}
