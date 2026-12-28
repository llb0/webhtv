package com.fongmi.android.tv.web;

import android.text.TextUtils;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.loader.BaseLoader;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 网址站的原生数据源：一个网址站 = 一个 {@code csp_XBPQ} 实例（用随包内置的 XBPQ.jar 跑）。
 *
 * <p>为什么 ext 是 {@code 分类url:<网址>} 而不是光秃秃一个网址：{@code XBPQ.init(context, extend)}
 * 对 ext 的判据是「http 开头且不含 {cateId} 就当作规则文件去 GET 回来」，一整页 HTML 既不是
 * {@code {} 开头也不是 key:value，rule 会空掉、整站都取不到东西；写成一行 key:value 才落进 rule。
 * 键用 {@code 分类url}：XBPQ 的分类/分类页入口都走它（{@code getCate() → createCate()} 在看不到
 * 「分类」规则时按它给的地址抓页、抓不到再退回内置模板），分类页地址也从这条模板生成。
 * 规则条数 < 3 时 XBPQ 自己进无规则自适应（自动探搜索地址、播放列表按 stui/myui 等模板识别），
 * 主页url（以及 homeUrl）由它自己从分类url 推出来，这里不用额外再喂。
 *
 * <p>每个站点一个实例：XBPQ 把「当前规则」和变量缓存放实例字段，两个站点共用一个实例会互相顶掉。
 * 站点改了网址（key 不变）时必须换实例，否则旧实例的 homeUrl 还指着老地址。
 *
 * <p>取不到数据一律返回空串，由宿主把网页留在原处 —— 这就是「获取不到数据就自动退回网页」的落点。
 */
public final class XbpqBridge {

    private static final String TAG = "xbpq-bridge";
    private static final String API = "csp_XBPQ";

    /** 站点 key -> 它当前用的 ext：只有 ext 变了才换实例。 */
    private static final Map<String, String> EXT_OF = new ConcurrentHashMap<>();

    private XbpqBridge() {
    }

    /** XBPQ 认的规则串：一行「分类url」，值就是要交给它的那个网址。 */
    public static String extOf(String homeUrl) {
        return "分类url:" + (homeUrl == null ? "" : homeUrl.trim());
    }

    private static Spider spider(String key, String homeUrl) {
        if (TextUtils.isEmpty(key) || TextUtils.isEmpty(homeUrl)) return null;
        String jar = VodConfig.xbpqJarUrl();
        if (TextUtils.isEmpty(jar)) {
            SpiderDebug.log(TAG, "no jar key=%s reason=no-usable-xbpq-jar", key);
            return null;
        }
        String ext = extOf(homeUrl);
        boolean same = ext.equals(EXT_OF.get(key));
        EXT_OF.put(key, ext);
        try {
            // 同 ext 复用实例；换了网址就重建（实例里的 homeUrl 只在 init 里定一次）
            return same ? BaseLoader.get().getSpider(key, API, ext, jar) : BaseLoader.get().recreateSpider("", key, API, ext, jar);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "spider fail key=%s ext=%s err=%s:%s", key, ext, e.getClass().getSimpleName(), String.valueOf(e.getMessage()));
            SpiderDebug.log(TAG, e);
            return null;
        }
    }

    private interface Call {
        String run(Spider spider) throws Exception;
    }

    private static String call(String key, String homeUrl, String action, Call call) {
        long start = System.currentTimeMillis();
        Spider spider = spider(key, homeUrl);
        if (spider == null) return "";
        String json = "";
        String error = "";
        try {
            json = call.run(spider);
        } catch (Throwable e) {
            error = e.getClass().getSimpleName() + ":" + e.getMessage();
        }
        if (json == null) json = "";
        SpiderDebug.log(TAG, "action=%s key=%s bytes=%s cost=%dms%s", action, key, json.length(), System.currentTimeMillis() - start, TextUtils.isEmpty(error) ? "" : " err=" + error);
        // 空结果就是「取不到」，直接交还给网页，不在宿主侧再造一份数据
        return json.trim().equals("null") ? "" : json;
    }

    public static String home(String key, String homeUrl, boolean filter) {
        return call(key, homeUrl, "home", spider -> spider.homeContent(filter));
    }

    public static String category(String key, String homeUrl, String tid, String pg, boolean filter, HashMap<String, String> extend) {
        return call(key, homeUrl, "category", spider -> spider.categoryContent(tid == null ? "" : tid, pg == null ? "" : pg, filter, extend == null ? new HashMap<>() : extend));
    }

    public static String detail(String key, String homeUrl, List<String> ids) {
        return call(key, homeUrl, "detail", spider -> spider.detailContent(ids));
    }

    public static String player(String key, String homeUrl, String flag, String id, List<String> vipFlags) {
        return call(key, homeUrl, "player", spider -> spider.playerContent(flag == null ? "" : flag, id == null ? "" : id, vipFlags));
    }

    public static String search(String key, String homeUrl, String word, boolean quick) {
        return call(key, homeUrl, "search", spider -> spider.searchContent(word == null ? "" : word, quick));
    }

    /**
     * 数据源版本：失败记忆按它记。换了 jar 就不再认为这个站「取不到数据」，自动重试一次。
     * 拿不到 jar 时给一个固定串，好让「没有 jar」这件事本身也能被记住。
     */
    public static String version() {
        String stamp = VodConfig.xbpqJarStamp();
        return TextUtils.isEmpty(stamp) ? "no-jar" : stamp;
    }

    /** 站点被删/被改名后清掉它的 ext 记录，别让下次进站拿到的判断是旧的。 */
    public static void forget(String key) {
        if (!TextUtils.isEmpty(key)) EXT_OF.remove(key);
    }
}
