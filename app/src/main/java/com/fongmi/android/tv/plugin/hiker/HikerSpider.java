package com.fongmi.android.tv.plugin.hiker;

import android.text.TextUtils;

import com.fongmi.hiker.engine.HikerEngine;
import com.fongmi.hiker.ui.home.model.ArticleList;
import com.fongmi.hiker.ui.home.model.ArticleListRule;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * 海阔小程序站点 → catvod Spider 适配（main 源集，双端共用）。
 *
 * <p>主机侧只做「格式翻译」：把 hiker 的 ArticleList 翻成 TVBox 的 {class, list} 结构，
 * 解析本身全部在 hiker-core 里照搬 hiker 的实现完成，不在这里重写规则语义。
 *
 * <p>分类语义照 hiker 原样：`class_name` / `class_url` 用 `&` 分隔，
 * 规则 url 里的 `fyclass`、`fypage` 是占位符（hiker 的 MY_URL 语义）。
 * 阶段1：首页 + 分类列表可出图，详情/播放留阶段2。
 */
public class HikerSpider extends Spider {

    private static final String TAG = "hiker";
    private static final String PREFIX = "hiker://site/";

    private final String siteId;

    public HikerSpider(String key, String api) {
        this.siteKey = key;
        this.siteId = api != null && api.startsWith(PREFIX) ? api.substring(PREFIX.length()) : "";
    }

    public static boolean matches(String api) {
        return !TextUtils.isEmpty(api) && api.startsWith(PREFIX);
    }

    @Override
    public void init(android.content.Context context) throws Exception {
        HikerEngine.init(context);
        // 引擎日志接到 app 调试日志（同一条链路），排查时不用再翻 logcat
        com.fongmi.hiker.compat.HikerLog.setSink((level, message) -> {
            if (message == null) return;
            SpiderDebug.log(TAG, "%s %s", level, message);
        });
        HikerSiteStore.installHost(context);
    }

    @Override
    public String homeContent(boolean filter) throws Exception {
        ArticleListRule rule = rule();
        if (rule == null) {
            SpiderDebug.log(TAG, "homeContent abort reason=no-rule id=%s", siteId);
            return "";
        }
        JSONArray classes = classes(rule);
        JSONObject root = new JSONObject();
        root.put("class", classes);
        // 只有「本身就是推荐页」的规则（没配 class_name/class_url）才抓首页视频列表；
        // 分了类的规则首页不硬抓第一个分类第一页——那样既浪费一次请求，也会把分类首页当推荐页展示。
        if (TextUtils.isEmpty(rule.getClass_name())) {
            String url = pageUrl(rule, 0, 1);
            long start = System.currentTimeMillis();
            List<ArticleList> items = run(rule, url);
            SpiderDebug.log(TAG, "homeContent id=%s url=%s classes=%d items=%d cost=%dms",
                    siteId, url, classes.length(), items.size(), System.currentTimeMillis() - start);
            root.put("list", toVodList(items));
        } else {
            SpiderDebug.log(TAG, "homeContent id=%s recommend=none classes=%d（规则分了类，首页列表留空）", siteId, classes.length());
            root.put("list", new JSONArray());
        }
        return root.toString();
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) throws Exception {
        ArticleListRule rule = rule();
        if (rule == null) return "";
        int page = parsePage(pg);
        int index = parseIndex(tid);
        String url = pageUrl(rule, index, page);
        long start = System.currentTimeMillis();
        List<ArticleList> items = run(rule, url);
        JSONArray list = toVodList(items);
        SpiderDebug.log(TAG, "category id=%s tid=%s page=%d url=%s items=%d cost=%dms",
                siteId, tid, page, url, list.length(), System.currentTimeMillis() - start);
        if (list.length() == 0) return "";
        JSONObject root = new JSONObject();
        root.put("page", page);
        // hiker 规则不给总页数：结果非空就允许再翻一页，翻空即止
        root.put("pagecount", page + 1);
        root.put("limit", list.length());
        root.put("total", list.length());
        root.put("list", list);
        return root.toString();
    }

    @Override
    public String detailContent(List<String> ids) throws Exception {
        SpiderDebug.log(TAG, "detailContent skip reason=phase2 id=%s", siteId);
        return "";
    }

    @Override
    public String searchContent(String key, boolean quick) throws Exception {
        return "";
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
        return "";
    }

    private ArticleListRule rule() {
        JSONObject raw = HikerSiteStore.rule(siteId);
        if (raw == null || raw.length() == 0) return null;
        try {
            ArticleListRule parsed = com.alibaba.fastjson.JSON.parseObject(raw.toString(), ArticleListRule.class);
            // 记一次使用时间：$.getLastRules 靠它排序
            HikerSiteStore.touch(siteId);
            return parsed;
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "rule parse fail id=%s msg=%s", siteId, e.getMessage());
            return null;
        }
    }

    /** 分类列表：class_name/class_url 以 & 分隔；都没配时只给一个「首页」。 */
    private JSONArray classes(ArticleListRule rule) throws Exception {
        JSONArray result = new JSONArray();
        String names = rule.getClass_name();
        if (TextUtils.isEmpty(names)) {
            JSONObject home = new JSONObject();
            home.put("type_id", "0");
            home.put("type_name", TextUtils.isEmpty(rule.getTitle()) ? "首页" : rule.getTitle());
            result.put(home);
            return result;
        }
        String[] split = names.split("&");
        for (int i = 0; i < split.length; i++) {
            JSONObject item = new JSONObject();
            item.put("type_id", String.valueOf(i));
            item.put("type_name", split[i]);
            result.put(item);
        }
        return result;
    }

    /** 按 hiker 的 MY_URL 语义拼分类 url：fyclass 换分类，fypage 换页码。 */
    private String pageUrl(ArticleListRule rule, int index, int page) {
        String url = rule.getUrl() == null ? "" : rule.getUrl();
        String classUrl = classOf(rule, index);
        if (url.contains("fyclass")) url = url.replace("fyclass", classUrl);
        if (url.contains("fypage")) url = url.replace("fypage", String.valueOf(page));
        else if (!TextUtils.isEmpty(classUrl) && !url.contains("##")) { /* 分类参数已拼进 url，页码由规则自己处理 */ }
        return url;
    }

    private String classOf(ArticleListRule rule, int index) {
        String urls = rule.getClass_url();
        if (TextUtils.isEmpty(urls)) return "";
        String[] split = urls.split("&");
        return index >= 0 && index < split.length ? split[index] : split[0];
    }

    private int parseIndex(String tid) {
        try {
            return Integer.parseInt(tid);
        } catch (Throwable e) {
            return 0;
        }
    }

    private int parsePage(String pg) {
        try {
            return Math.max(1, Integer.parseInt(pg));
        } catch (Throwable e) {
            return 1;
        }
    }

    private List<ArticleList> run(ArticleListRule rule, String url) {
        SpiderDebug.log(TAG, "run id=%s ua=%s url=%s", siteId, rule.getUa(), url);
        return HikerEngine.home(rule, url);
    }

    private JSONArray toVodList(List<ArticleList> items) throws Exception {
        JSONArray list = new JSONArray();
        if (items == null) return list;
        for (ArticleList item : items) {
            if (item == null || TextUtils.isEmpty(item.getTitle())) continue;
            JSONObject vod = new JSONObject();
            vod.put("vod_id", item.getUrl());
            vod.put("vod_name", stripHtml(item.getTitle()));
            vod.put("vod_pic", item.getPic() == null ? "" : item.getPic());
            String remarks = TextUtils.isEmpty(item.getDesc()) ? "" : stripHtml(item.getDesc());
            vod.put("vod_remarks", remarks);
            list.put(vod);
        }
        return list;
    }

    /** hiker 标题里常带列表高亮标记（''""<strong>…），这里只留纯文本。 */
    private String stripHtml(String text) {
        if (TextUtils.isEmpty(text)) return "";
        return text.replaceAll("<[^>]+>", "").replace("‘‘’’", "").trim();
    }
}
