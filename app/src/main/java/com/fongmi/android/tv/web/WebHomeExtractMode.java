package com.fongmi.android.tv.web;

import android.text.TextUtils;

import com.github.catvod.utils.Prefers;

/**
 * 网址站「网页 / 原生列表」两态的记忆（按站点记，不搞全局开关）。
 *
 * <p>三种状态：
 * <ul>
 *   <li>{@code want}：用户希望这个站用原生列表（默认 true，即抽取优先）；</li>
 *   <li>{@code failed}：这个站最近一次抽取没成，进站直接留在网页，不再白等那 10 秒。
 *   这条记忆跟着抽取脚本的版本走 —— 脚本升级后旧结论不再作数，自动重试一次；</li>
 *   <li>用户手动切到网页，就是把 {@code want} 置 false —— 切回来还是网页，不回首页。</li>
 * </ul>
 */
public final class WebHomeExtractMode {

    private WebHomeExtractMode() {
    }

    private static String wantKey(String siteKey) {
        return "webhome_extract_want_" + (siteKey == null ? "" : siteKey);
    }

    private static String failedKey(String siteKey) {
        return "webhome_extract_failed_" + (siteKey == null ? "" : siteKey);
    }

    /** 这个站是否该先尝试抽成原生列表。 */
    public static boolean wantNative(String siteKey) {
        if (TextUtils.isEmpty(siteKey)) return false;
        if (failed(siteKey)) return false;
        return Prefers.getBoolean(wantKey(siteKey), true);
    }

    public static void setWantNative(String siteKey, boolean value) {
        if (TextUtils.isEmpty(siteKey)) return;
        Prefers.put(wantKey(siteKey), value);
        if (value) setFailed(siteKey, false);
    }

    /** 失败记忆里存的是「哪个版本的抽取脚本抽不成」，版本变了就当作没失败过。 */
    public static boolean failed(String siteKey) {
        if (TextUtils.isEmpty(siteKey)) return false;
        String at = Prefers.getString(failedKey(siteKey), "");
        return !TextUtils.isEmpty(at) && TextUtils.equals(at, WebHomeExtractSession.version());
    }

    public static void setFailed(String siteKey, boolean value) {
        if (TextUtils.isEmpty(siteKey)) return;
        Prefers.put(failedKey(siteKey), value ? WebHomeExtractSession.version() : "");
    }

    /** 抽取成功：清掉「失败」记忆，用户下次进站仍按 {@code want} 走。 */
    public static void markUsable(String siteKey) {
        setFailed(siteKey, false);
    }

    /** 抽取失败：记下来，免得每次进站都等一遍预算。 */
    public static void markFailed(String siteKey) {
        setFailed(siteKey, true);
    }

    /** 调试/排查用：清空这个站的两态记忆。 */
    public static void reset(String siteKey) {
        if (TextUtils.isEmpty(siteKey)) return;
        Prefers.put(wantKey(siteKey), true);
        Prefers.put(failedKey(siteKey), false);
    }
}
