package com.fongmi.android.tv.plugin.hiker;

import android.text.TextUtils;

import com.fongmi.hiker.engine.HikerEngine;
import com.fongmi.hiker.ui.home.model.ArticleList;
import com.fongmi.hiker.ui.home.model.ArticleListRule;
import com.github.catvod.crawler.Spider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 海阔小程序站点 → catvod Spider 适配（main 源集，双端共用）。
 *
 * <p>主机侧只做「格式翻译」：把 hiker 的 ArticleList 翻成 TVBox 的 {class, list} 结构，
 * 解析本身全部在 hiker-core 里照搬 hiker 的实现完成，不在这里重写规则语义。
 *
 * <p>阶段1 只接首页列表；分类、搜索、详情、播放留空（返回空串），避免半成品误导用户。
 */
public class HikerSpider extends Spider {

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
    }

    @Override
    public String homeContent(boolean filter) throws Exception {
        JSONObject root = new JSONObject();
        JSONArray classes = new JSONArray();
        JSONObject home = new JSONObject();
        home.put("type_id", "home");
        home.put("type_name", "最近更新");
        classes.put(home);
        root.put("class", classes);

        List<ArticleList> items = run(null);
        root.put("list", toVodList(items));
        return root.toString();
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, java.util.HashMap<String, String> extend) throws Exception {
        // 阶段1 不接分类：hiker 的分类依赖 class_url/class_name 组合，需要先生的页面 HTML，留阶段2
        return "";
    }

    @Override
    public String detailContent(List<String> ids) throws Exception {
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

    private List<ArticleList> run(String url) {
        JSONObject raw = HikerSiteStore.rule(siteId);
        if (raw == null || raw.isEmpty()) return new ArrayList<>();
        ArticleListRule rule = com.alibaba.fastjson.JSON.parseObject(raw.toString(), ArticleListRule.class);
        if (rule == null) return new ArrayList<>();
        return HikerEngine.home(rule, url);
    }

    private JSONArray toVodList(List<ArticleList> items) throws Exception {
        JSONArray list = new JSONArray();
        if (items == null) return list;
        for (ArticleList item : items) {
            if (item == null || TextUtils.isEmpty(item.getTitle())) continue;
            JSONObject vod = new JSONObject();
            vod.put("vod_id", item.getUrl());
            vod.put("vod_name", item.getTitle());
            vod.put("vod_pic", item.getPic() == null ? "" : item.getPic());
            String remarks = TextUtils.isEmpty(item.getDesc()) ? item.getType() : item.getDesc();
            vod.put("vod_remarks", remarks == null ? "" : remarks);
            list.put(vod);
        }
        return list;
    }
}
