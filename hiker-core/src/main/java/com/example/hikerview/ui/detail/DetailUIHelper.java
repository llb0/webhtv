package com.example.hikerview.ui.detail;

import com.fongmi.hiker.compat.HikerLog;

/**
 * 规则里 {@code DetailUIHelper.dealUrlSimply(...)} 的宿主落脚点（source set {@code hiker-core}）。
 *
 * <p>多站点母版规则的路由最后一段是这么写的（远程 {@code yd_all.js} 的 {@code simpleRoute}）：
 * <pre>
 * } else if (!DetailUIHelper.dealUrlSimply(getActivityContext(), null, MY_RULE, null, url || "", null, null)
 *         &amp;&amp; UrlDetector.isVideoOrMusic(url)) {
 *     return toPalyPage(url, ...);
 * }
 * </pre>
 * 海阔本体里这个方法的作用是「这条地址要不要由详情页接管」，返回 {@code true} 表示已经接管。
 * webhtv 原先没有这个类，Rhino 把 {@code com.example.hikerview.ui.detail.DetailUIHelper}
 * 当成包名一路往下找，最后拿到的属性不是函数 —— 规则就抛
 * {@code 无法调用对象 [JavaPackage ...DetailUIHelper] 中的属性 dealUrlSimply}，
 * 整个详情页点击链路断在这里。
 *
 * <p>这里声明「宿主不接管」：返回 {@code false}，让规则紧接着的
 * {@code UrlDetector.isVideoOrMusic(url)} / {@code toPalyPage} 分支照常执行。
 * 这是诚实的语义 —— webhtv 的详情页由宿主 {@code HikerPageSession} 自己建，
 * 不经过本体的 {@code ArticleListFragment}，没有「交给详情页」这一步可接管；
 * 谎报 {@code true} 反而会让规则跳过它自己的起播判定。
 *
 * <p>参数用变长形式：规则是按本体 7 参形态调的，4 参形态在本体里也存在，
 * 写死任何一个都会让另一处调用在 Rhino 里匹配不上。
 */
public final class DetailUIHelper {

    private static final String TAG = "DetailUIHelper";

    private DetailUIHelper() {
    }

    /**
     * 宿主不接管这条地址的路由，交回规则自己的分支判断。
     *
     * @return 恒为 {@code false}（未接管）
     */
    public static boolean dealUrlSimply(Object... args) {
        String url = "";
        // 规则固定把地址放在第 5 个参数（下标 4）；取不到就只记参数个数，不要瞎猜位置。
        if (args != null && args.length > 4 && args[4] != null) url = String.valueOf(args[4]);
        // 只投宿主 sink（app「调试日志」可导出），不落 logcat：这一条的价值在事后取证。
        HikerLog.host("INFO", "%s 宿主不接管路由 argc=%d url=%s", TAG, args == null ? 0 : args.length, brief(url));
        return false;
    }

    private static String brief(String url) {
        if (url == null) return "";
        String one = url.length() > 120 ? url.substring(0, 120) + "…" : url;
        return one.replace('\n', ' ');
    }
}
