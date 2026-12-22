package com.fongmi.hiker.compat;

import android.text.TextUtils;

import java.util.Map;

/**
 * JS API 里那些必须由宿主出手的动作（弹加载、复制、刷页、条目增删改、WebView 抓取）的桥。
 *
 * <p>hiker 原来靠 EventBus 往界面发事件；本模块没有界面层，所以统一收口成一个可注册的
 * {@link Sink}。宿主不注册时只写调试日志，不抛异常、不阻塞解析——规则里调了也只会"没反应"，
 * 不会把整页解析带崩。
 */
public final class HikerHost {

    /** 宿主需要实现的能力；未实现的方法留空即可。 */
    public interface Sink {
        /** showLoading / hideLoading。show=false 时 text 为 null。 */
        void loading(boolean show, String text);

        /** $.copy(text)：拷到剪贴板。 */
        void copy(String text);

        /**
         * 页面级信息回调：type = {@code title}/{@code pic}/{@code lastChapterRule}。
         * 对应 hiker 的 SetPageTitleEvent / SetPagePicEvent / SetPageLastChapterRuleEvent。
         */
        void pageMeta(String type, String value);

        /**
         * 翻页类交互：action = {@code refresh}（value=true/false）、{@code back}（value=true/false）、
         * {@code refreshWebView}（value=url）、{@code refreshX5Height}（value=desc）。
         */
        void ui(String action, String value);

        /** 用 WebView 取网页最终源码（$.fetchCodeByWebView）；不支持可返回空串。 */
        String fetchByWebView(String url, Map<String, Object> options);
    }

    /** 条目增删改查（$.addItemBefore / $.deleteItem / $._findItem …）的宿主实现。 */
    public interface ItemBridge {
        /** 返回单条条目的 JSON，找不到返回空串。 */
        String findItem(String id);

        /** 返回同类条目数组 JSON，找不到返回 "[]"。 */
        String findItemsByCls(String cls);

        /**
         * 落库。
         *
         * @param action ADD/UPDATE/DELETE
         * @param anchorId 参照条目 id（add 用）
         * @param after true=插到 anchorId 之后
         * @param cls deleteItemByCls 用
         * @param json 条目或条目数组 JSON；delete 时为 null
         */
        void modify(String action, String anchorId, boolean after, String cls, String json);
    }

    /** 规则库访问（hiker 原来走 LitePal；webhtv 的规则存在站点目录里，由宿主提供）。 */
    public interface RuleBridge {
        /** 按标题取规则 JSON（原样字符串），没有返回 null。 */
        String jsonByTitle(String title);

        /** 全部规则的 JSON 字符串列表。 */
        java.util.List<String> allJson();

        /** 回写某条规则的 storage 字段（$.setItem / $.clearItem 用）。 */
        boolean saveStorage(String title, String storage);
    }

    private static volatile Sink sink;
    private static volatile ItemBridge items;
    private static volatile RuleBridge rules;

    private HikerHost() {
    }

    public static void setSink(Sink value) {
        sink = value;
    }

    public static void setItemBridge(ItemBridge bridge) {
        items = bridge;
    }

    public static void setRuleBridge(RuleBridge bridge) {
        rules = bridge;
    }

    public static ItemBridge items() {
        return items;
    }

    public static RuleBridge rules() {
        return rules;
    }

    public static void loading(boolean show, String text) {
        if (sink == null) return log("loading", "show=%s text=%s", show, text);
        sink.loading(show, text);
    }

    public static void copy(String text) {
        if (TextUtils.isEmpty(text)) return;
        if (sink == null) return log("copy", "len=%d", text.length());
        sink.copy(text);
    }

    public static void pageMeta(String type, String value) {
        if (sink == null) return log("pageMeta", "%s=%s", type, value);
        sink.pageMeta(type, value);
    }

    public static void ui(String action, String value) {
        if (sink == null) return log("ui", "%s=%s", action, value);
        sink.ui(action, value);
    }

    public static String fetchByWebView(String url, Map<String, Object> options) {
        if (sink == null) {
            HikerLog.w("fetchCodeByWebView 无宿主实现，返回空：%s", url);
            return "";
        }
        String result = sink.fetchByWebView(url, options);
        return result == null ? "" : result;
    }

    private static void log(String method, String format, Object... args) {
        HikerLog.w("HikerHost.%s 无宿主实现，已忽略：" + format, method, args);
    }
}
