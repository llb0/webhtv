package com.fongmi.android.tv.plugin.hiker;

import android.text.TextUtils;

import com.fongmi.hiker.engine.HikerEngine;
import com.fongmi.hiker.engine.PlayListParser;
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
    /** 目录条目（还有下一层列表）的 vod_id 前缀，解码后是 {n:标题,u:条目url,p:extra}。 */
    private static final String DIR_ID = "hiker://dir?";
    /** 末层条目（可播放/进详情）的 vod_id 前缀，解码后是 {n:标题,u:地址}。 */
    private static final String VOD_ID = "hiker://vod?";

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
        // 跨小程序跳转（hiker://page/xx?rule=另一个标题）按标题查已导入规则
        com.fongmi.hiker.engine.RuleLookup.setFinder(title -> {
            JSONObject raw = HikerSiteStore.ruleByTitle(title);
            if (raw == null) return null;
            try {
                return com.alibaba.fastjson.JSON.parseObject(raw.toString(), ArticleListRule.class);
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "ruleByTitle parse fail title=%s msg=%s", title, e.getMessage());
                return null;
            }
        });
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
            String url = firstPageUrl(rule);
            long start = System.currentTimeMillis();
            List<ArticleList> items = run(rule, url);
            SpiderDebug.log(TAG, "homeContent id=%s url=%s classes=%d items=%d cost=%dms",
                    siteId, url, classes.length(), items.size(), System.currentTimeMillis() - start);
            root.put("list", toVodList(rule, items, true));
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
        if (tid != null && tid.startsWith(DIR_ID)) {
            return dirContent(rule, tid.substring(DIR_ID.length()));
        }
        int page = parsePage(pg);
        int index = parseIndex(tid);
        String url = classPageUrl(rule, index, page);
        long start = System.currentTimeMillis();
        List<ArticleList> items = run(rule, url);
        JSONArray list = toVodList(rule, items, true);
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

    /**
     * 条目 → 详情。海阔的详情页是一张「播放列表」，不是单个地址：
     * ① 有 {@code detail_find_rule} 的（直播盒子这种平台→主播），先跑那一层，条目即剧集；
     * ② 首集地址本身就是播放列表文本（{@code 剧集名$地址}、多行、{@code $$$} 线路，或
     *    {@code {"names":[],"urls":[]}}），交给 {@link PlayListParser} 拆成线路 + 剧集，
     *    不再整段当地址丢给播放器。
     */
    @Override
    public String detailContent(List<String> ids) throws Exception {
        if (ids == null || ids.isEmpty()) return "";
        String id = ids.get(0);
        JSONObject payload = decode(id);
        String name = payload == null ? "" : payload.optString("n");
        String url = payload == null ? id : payload.optString("u");
        String extra = payload == null ? "" : payload.optString("p");
        String detailRule = payload == null ? "" : payload.optString("r");
        String detailCol = payload == null ? "" : payload.optString("c");
        List<PlayListParser.Line> lines = new ArrayList<>();
        if (!TextUtils.isEmpty(detailRule)) {
            ArticleListRule parent = rule();
            ArticleListRule next = HikerEngine.ruleFromDetail(parent, url, extra);
            if (next == null) {
                // 深层目录里 parent 可能是临时拼出来的规则（没有 detail_find_rule），
                // 用条目自带的那条 detail 规则补一个父规则再还原，别因为缺字段直接丢掉这一层。
                ArticleListRule fake = parent == null ? new ArticleListRule()
                        : com.alibaba.fastjson.JSON.parseObject(com.alibaba.fastjson.JSON.toJSONString(parent), ArticleListRule.class);
                if (fake != null) {
                    fake.setDetail_find_rule(detailRule);
                    next = HikerEngine.ruleFromDetail(fake, url, extra);
                }
            }
            if (next != null) {
                next.setFind_rule(detailRule);
                if (!TextUtils.isEmpty(detailCol)) next.setCol_type(detailCol);
                String pageUrl = firstPageUrl(next);
                long start = System.currentTimeMillis();
                List<ArticleList> items = run(next, pageUrl);
                PlayListParser.Line line = toLine("hiker", items);
                if (line != null) lines.add(line);
                SpiderDebug.log(TAG, "detail sub id=%s url=%s items=%d lines=%d cost=%dms", siteId, pageUrl,
                        items == null ? 0 : items.size(), lines.size(), System.currentTimeMillis() - start);
            }
        }
        if (lines.isEmpty()) lines.addAll(PlayListParser.parse(url));
        SpiderDebug.log(TAG, "detail id=%s name=%s url=%s lines=%s episodes=%s", siteId, name,
                url == null ? "" : url.substring(0, Math.min(96, url.length())), lines.size(), totalEpisodes(lines));
        if (lines.isEmpty()) return "";
        JSONObject vod = new JSONObject();
        vod.put("vod_id", id);
        vod.put("vod_name", name);
        vod.put("vod_remarks", "");
        vod.put("vod_pic", payload == null ? "" : payload.optString("pic"));
        vod.put("vod_content", "");
        vod.put("vod_play_from", TextUtils.join("$$$", lineNames(lines)));
        vod.put("vod_play_url", playUrl(lines));
        JSONObject root = new JSONObject();
        JSONArray list = new JSONArray();
        list.put(vod);
        root.put("list", list);
        return root.toString();
    }

    /** 列表条目 → 一条线路；条目 url 里如果再带播放列表文本（含 $ / 换行 / $$$），继续展开成多集。 */
    private PlayListParser.Line toLine(String lineName, List<ArticleList> items) {
        if (items == null || items.isEmpty()) return null;
        List<PlayListParser.Episode> episodes = new ArrayList<>();
        for (ArticleList item : items) {
            if (item == null) continue;
            String title = stripHtml(item.getTitle());
            String itemUrl = item.getUrl() == null ? "" : item.getUrl().trim();
            if (TextUtils.isEmpty(itemUrl)) continue;
            if (itemUrl.contains("$") || itemUrl.contains("\n") || itemUrl.contains("$$$")
                    || itemUrl.trim().startsWith("{")) {
                List<PlayListParser.Episode> parsed = PlayListParser.episodesOf(itemUrl);
                if (!parsed.isEmpty()) {
                    episodes.addAll(parsed);
                    continue;
                }
            }
            episodes.add(PlayListParser.newEpisode(title, itemUrl));
        }
        if (episodes.isEmpty()) return null;
        return PlayListParser.newLine(TextUtils.isEmpty(lineName) ? "hiker" : lineName, episodes);
    }

    private List<String> lineNames(List<PlayListParser.Line> lines) {
        List<String> names = new ArrayList<>();
        for (PlayListParser.Line line : lines) names.add(line.name);
        return names;
    }

    private String playUrl(List<PlayListParser.Line> lines) {
        List<String> blocks = new ArrayList<>();
        for (PlayListParser.Line line : lines) {
            List<String> rows = new ArrayList<>();
            for (PlayListParser.Episode episode : line.episodes) rows.add(episode.name + "$" + episode.url);
            blocks.add(TextUtils.join("#", rows));
        }
        return TextUtils.join("$$$", blocks);
    }

    private int totalEpisodes(List<PlayListParser.Line> lines) {
        int count = 0;
        for (PlayListParser.Line line : lines) count += line.episodes.size();
        return count;
    }

    @Override
    public String searchContent(String key, boolean quick) throws Exception {
        return "";
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
        String url = id == null ? "" : id.trim();
        if (url.contains("@lazyRule=")) {
            String[] parts = url.split("@lazyRule=");
            String base = parts[0];
            String resolved = com.fongmi.hiker.engine.HikerEngine.lazyRule(parts.length > 1 ? parts[1] : "", base);
            if (TextUtils.isEmpty(resolved)) {
                // 动态解析没给出结果（规则报错/返回 undefined）时不放弃：拿 @lazyRule= 前面的地址走嗅探兜底
                SpiderDebug.log(TAG, "player lazyRule empty, fallback to sniff base=%s", base);
                url = base;
            } else {
                url = resolved;
            }
        }
        // 海阔末层也可能是一整段播放列表文本（剧集名$地址 / 多行 / $$$ 线路 / {"names":[],"urls":[]}）。
        // 这种先按 hiker 的 getPosUrl 取第一条线路的第一集，绝不能把整段当成一个地址丢给播放器。
        if (url.contains("$") || url.trim().startsWith("{")) {
            String picked = PlayListParser.firstUrl(url);
            if (!TextUtils.equals(picked, url)) {
                SpiderDebug.log(TAG, "player pick url lines=%d picked=%s", PlayListParser.parse(url).size(),
                        picked == null ? "" : picked.substring(0, Math.min(96, picked.length())));
                url = picked;
            }
        }
        if (TextUtils.isEmpty(url)) return "";
        // 海阔对末层有三种处理：直链直接播、网页嗅探、调解析。webhtv 里对应 parse=0 / parse=1，
        // 所以这里不再把认不出的地址（含 hiker:// 私有协议）直接丢掉，统一交给播放器去嗅探，
        // 能嗅到就直接进播放，嗅不到至少日志和播放器会给明确失败，而不是静默无响应。
        String playUrl = unwrapHikerUrl(url);
        // hiker 把请求头挂在地址末尾：http://x/a.m3u8;{cookie@k=v&&referer@http://y}
        java.util.Map<String, String> suffixHeaders = com.fongmi.hiker.utils.HttpParser.getHeaders(playUrl);
        String sniffUrl = com.fongmi.hiker.utils.HttpParser.getRealUrlFilterHeaders(playUrl);
        boolean direct = !sniffUrl.startsWith("hiker://") && com.fongmi.android.tv.utils.Sniffer.isVideoFormat(sniffUrl);
        JSONObject header = playHeader();
        if (suffixHeaders != null && !suffixHeaders.isEmpty()) {
            for (java.util.Map.Entry<String, String> entry : suffixHeaders.entrySet()) {
                try {
                    header.put(entry.getKey(), entry.getValue());
                } catch (Throwable e) {
                    SpiderDebug.log(TAG, "header put fail key=%s msg=%s", entry.getKey(), e.getMessage());
                }
            }
        }
        SpiderDebug.log(TAG, "player flag=%s direct=%s headerCount=%d ua=%s url=%s", flag, String.valueOf(direct),
                header.length(), header.optString("User-Agent"), sniffUrl);
        JSONObject root = new JSONObject();
        root.put("parse", direct ? 0 : 1);
        root.put("url", sniffUrl);
        root.put("header", header);
        return root.toString();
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

    /**
     * 首页地址：照搬 hiker 的 {@code HttpParser.getFirstPageUrl}（处理 {@code hiker://empty#http…}、
     * {@code [firstPage=…]}、{@code fypage@-1@*2@/fyclass} 这类写法）。
     */
    private String firstPageUrl(ArticleListRule rule) {
        return com.fongmi.hiker.utils.HttpParser.getFirstPageUrl(rule.getUrl());
    }

    /**
     * 分类地址：照搬 hiker 的 {@code CommonParser.parsePageClassUrl}——把该分类的 url 填进
     * {@code fyclass}/{@code fyAll}，页码填进 {@code fypage}，并保留 {@code ;} 后面的附加段。
     */
    private String classPageUrl(ArticleListRule rule, int index, int page) {
        ArticleListRule copy = com.alibaba.fastjson.JSON.parseObject(com.alibaba.fastjson.JSON.toJSONString(rule), ArticleListRule.class);
        if (copy == null) copy = rule;
        copy.setClass_url(classOf(rule, index));
        return com.fongmi.hiker.service.parser.CommonParser.parsePageClassUrl(rule.getUrl(), page, copy);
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

    private JSONArray toVodList(ArticleListRule rule, List<ArticleList> items, boolean allowDetail) throws Exception {
        JSONArray list = new JSONArray();
        if (items == null) return list;
        for (ArticleList item : items) {
            if (item == null || TextUtils.isEmpty(item.getTitle())) continue;
            String title = stripHtml(item.getTitle());
            String url = item.getUrl() == null ? "" : item.getUrl().trim();
            JSONObject vod = new JSONObject();
            vod.put("vod_name", title);
            vod.put("vod_pic", item.getPic() == null ? "" : item.getPic());
            vod.put("vod_remarks", TextUtils.isEmpty(item.getDesc()) ? "" : stripHtml(item.getDesc()));
            if (com.fongmi.hiker.engine.HikerEngine.isDirUrl(url)) {
                // 目录条目：点开是下一层列表（hiker 的 FilmListActivity / 二级列表），
                // webhtv 里用 vod_tag=folder 走现有的 openFolder 逐层下潜，返回键自然退回上一层。
                vod.put("vod_id", encode(DIR_ID, title, url, item.getExtra(), null, null));
                vod.put("vod_tag", "folder");
            } else if (allowDetail && rule != null && !TextUtils.isEmpty(rule.getDetail_find_rule())) {
                // 直播盒子这类：条目 url 是普通网页，规则用 detail_find_rule 再出一层列表（平台→主播）。
                // 海阔里这一层就是「详情页的剧集列表」，所以这里不再当目录多套一层，直接把
                // detail_find_rule 塞进条目，点开即由 detailContent 展开成剧集。
                vod.put("vod_id", encode(VOD_ID, title, url, item.getExtra(), rule.getDetail_find_rule(), rule.getDetail_col_type(), item.getPic()));
            } else {
                // 地址原样带进详情：可能是 {urls:[…]}（多线路）或含 $ / 换行的播放列表，
                // 统一在 detailContent 里按海阔语义拆，别在这里提前只取第一条。
                vod.put("vod_id", encode(VOD_ID, title, url, null, null, null, item.getPic()));
            }
            list.put(vod);
        }
        return list;
    }

    /**
     * 目录条目被点开（webhtv 的 openFolder 会把条目 id 当 typeId 再调一次 categoryContent）。
     * 这里按 hiker 的两条路径还原出「下一层」的规则，然后照常跑一次列表：
     * ① {@code hiker://page/xx} → PageParser.getNextPage；② 带 {@code @rule=} 的 → clickItem 的拆分逻辑。
     */
    private String dirContent(ArticleListRule parent, String payload) throws Exception {
        JSONObject data = decode(payload);
        if (data == null) return "";
        String url = data.optString("u");
        String params = data.optString("p");
        long start = System.currentTimeMillis();
        String detailRule = data.optString("r");
        String detailCol = data.optString("c");
        ArticleListRule next = null;
        if (!TextUtils.isEmpty(detailRule)) {
            // 直播盒子这类：本条就是 detail_find_rule 那一层
            next = com.fongmi.hiker.engine.HikerEngine.ruleFromDetail(parent, url, params);
            if (next != null) next.setFind_rule(detailRule);
            if (!TextUtils.isEmpty(detailCol)) next.setCol_type(detailCol);
        }
        if (next == null) next = com.fongmi.hiker.engine.HikerEngine.nextPage(parent, url, params);
        if (next == null) next = com.fongmi.hiker.engine.HikerEngine.ruleFromItem(parent, url, params);
        if (next == null) {
            SpiderDebug.log(TAG, "dirContent no-page url=%s", url);
            return "";
        }
        // hiker 的 FilmListActivity 进的是第一页：url 里的 fypage 占位符按第 1 页替换
        String pageUrl = next.getUrl() == null ? "" : next.getUrl().replace("fypage", "1");
        List<ArticleList> items = run(next, pageUrl);
        JSONArray list = toVodList(next, items, false);
        SpiderDebug.log(TAG, "dirContent id=%s url=%s items=%d cost=%dms", siteId, url, list.length(), System.currentTimeMillis() - start);
        if (list.length() == 0) return "";
        JSONObject root = new JSONObject();
        root.put("page", 1);
        root.put("pagecount", 1);
        root.put("limit", list.length());
        root.put("total", list.length());
        root.put("list", list);
        return root.toString();
    }

    /**
     * 播放请求头：hiker 的 ua 是枚举（pc/mobile/auto），换算成真 UA 带给播放器。
     * 这类源（如 api.hclyz.com）对 UA 敏感，缺了容易 403 或直接断开。
     * 目前只带 User-Agent，Referer 是否要按规则 host 补，等实测有需要再加。
     */
    private JSONObject playHeader() {
        JSONObject header = new JSONObject();
        ArticleListRule rule = rule();
        if (rule == null) return header;
        try {
            String ua = com.fongmi.hiker.constants.UAEnum.getByCode(rule.getUa()).getContent();
            if (!TextUtils.isEmpty(ua)) header.put("User-Agent", ua);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "playHeader ua fail msg=%s", e.getMessage());
        }
        return header;
    }

    /**
     * 私有协议里塞着真地址的写法（{@code hiker://empty#noRecordHistory#http://…}、
     * {@code hiker://empty##http://…}）：把 http(s) 那一段挑出来再交给播放器。
     * 挑不出来就原样返回，走嗅探分支。
     */
    private String unwrapHikerUrl(String url) {
        if (TextUtils.isEmpty(url) || !url.startsWith("hiker://")) return url;
        int http = url.indexOf("http://");
        if (http < 0) http = url.indexOf("https://");
        return http >= 0 ? url.substring(http) : url;
    }

    /** 条目 url 本身可能是 {@code {urls:[…]}} 这种对象写法（玉米这类采集源规则），取第一条可用地址。 */
    private String normalizeUrl(String url) {
        if (TextUtils.isEmpty(url) || !url.startsWith("{")) return url;
        try {
            JSONObject json = new JSONObject(url);
            JSONArray urls = json.optJSONArray("urls");
            if (urls != null && urls.length() > 0) return urls.optString(0, url);
            String single = json.optString("url");
            return TextUtils.isEmpty(single) ? url : single;
        } catch (Throwable e) {
            return url;
        }
    }

    private String encode(String prefix, String name, String url, String extra, String findRule, String colType) {
        return encode(prefix, name, url, extra, findRule, colType, "");
    }

    private String encode(String prefix, String name, String url, String extra, String findRule, String colType, String pic) {
        JSONObject json = new JSONObject();
        try {
            json.put("n", name == null ? "" : name);
            json.put("u", url == null ? "" : url);
            if (!TextUtils.isEmpty(extra)) json.put("p", extra);
            if (!TextUtils.isEmpty(findRule)) json.put("r", findRule);
            if (!TextUtils.isEmpty(colType)) json.put("c", colType);
            if (!TextUtils.isEmpty(pic)) json.put("pic", pic);
        } catch (Throwable ignored) {
        }
        String b64 = android.util.Base64.encodeToString(json.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8),
                android.util.Base64.NO_WRAP | android.util.Base64.URL_SAFE | android.util.Base64.NO_PADDING);
        return prefix + b64;
    }

    private JSONObject decode(String id) {
        if (TextUtils.isEmpty(id)) return null;
        String body = id.startsWith(DIR_ID) ? id.substring(DIR_ID.length())
                : id.startsWith(VOD_ID) ? id.substring(VOD_ID.length()) : id;
        try {
            String text = new String(android.util.Base64.decode(body,
                    android.util.Base64.NO_WRAP | android.util.Base64.URL_SAFE | android.util.Base64.NO_PADDING),
                    java.nio.charset.StandardCharsets.UTF_8);
            return new JSONObject(text);
        } catch (Throwable e) {
            return null;
        }
    }

    /** hiker 标题里常带列表高亮标记（''""<strong>…），这里只留纯文本。 */
    private String stripHtml(String text) {
        if (TextUtils.isEmpty(text)) return "";
        return text.replaceAll("<[^>]+>", "").replace("‘‘’’", "").trim();
    }
}
