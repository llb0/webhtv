package com.fongmi.android.tv.web;

import android.text.TextUtils;

import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;
import com.fongmi.android.tv.plugin.hiker.HikerSpider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 网址站 / WebHome 站点的「网页抽取」spider：把在 WebView 里抽出来的页面结构翻译成原生列表数据。
 *
 * <p>它自己不联网、不解析 HTML —— 活都交给 {@link WebHomeExtractSession} 在真实 WebView 上跑，
 * 这里只负责三件事：
 * <ul>
 *   <li>把 {@code items/groups} 映射成宿主的 class/filters/list；</li>
 *   <li>把 {@code detail} 的演员、导演、简介、剧集映射成 vod_play_from / vod_play_url；</li>
 *   <li>抽不出东西时给出「网页播放」退化线路（唯一一集就是这张详情页），交给宿主网页播放，
 *       与海阔源用的是同一条线路名，宿主按这条线路名就知道它不是真数据。</li>
 * </ul>
 *
 * <p>分类与筛选：
 * <ul>
 *   <li>分类栏来自脚本按<b>地址模板</b>聚出来的 {@code cates}（全页收集，不只看一行 chip），
 *       名字对不上的绝不编地址；</li>
 *   <li>筛选<b>进分类页现拉</b>：{@code categoryContent} 把这一页自己抽到的筛选组随响应下发，
 *       宿主 {@code TypeFragment#applyFiltersFromResult} 写回这个分类并就地刷新筛选条 ——
 *       首页没有筛选行的站点也能在分类页拿到；</li>
 *   <li>筛选值落到哪一页：筛选链接与该类地址同一套数字模板时直接按段替换，否则用该类页自己那一行，
 *       再没有就现进类页取一次；</li>
 *   <li>兜底：同一模板下别的类页出现过的值，按段替换补到抽不到这一维的类页上，仍然替换不出来就丢掉。</li>
 * </ul>
 *
 * <p>翻页按抽取脚本给的 {@code nextUrl} 走：地址不在本类里拼，页面怎么翻由页面自己说。
 */
public class WebExtractSpider extends Spider {

    private static final String TAG = "WebExtract";
    /** 网址站/WebHome 站点用这个 api 走抽取；其余 api 形态一概不接。 */
    public static final String API = "webhome://extract";
    /** 分类/筛选的 chip 值前缀：值是 chip 自己的地址（没有地址时是 {@code #文字}）。 */
    private static final String CHIP_URL = "u:";
    private static final String CHIP_TEXT = "t:";
    /** 「全部」类的固定 type_id：就是这一次抽到的那一页，不另编地址。 */
    private static final String ALL_TID = "all";

    private final String key;
    private final String homeUrl;
    /** 每页抽完记下「下一页」：宿主翻页时直接用它，不靠宿主编页号。key 是那一页的真实地址。 */
    private final Map<String, String> nextByUrl = new HashMap<>();
    /** 每个类自己的地址；「全部」用抽到的那一页。 */
    private final Map<String, String> classUrl = new LinkedHashMap<>();
    /** 抽 homeContent 那一页的真实地址：判断「筛选链接」与分类页是不是同一套地址模板。 */
    private String homePage = "";
    /** 首页那次抽取里 chip 地址 -> chip 文字，筛选值只带地址，靠它反查是哪个维度值。 */
    private final Map<String, String> hostChipLabel = new HashMap<>();
    /** 访问过的类页里 chip 文字 -> chip 地址（tid|文字）。切类后筛选要用该类页「自己那一行」。 */
    private final Map<String, String> classChipLabel = new HashMap<>();
    /** 「类 + 筛选」这组选择解析出的当前页地址：翻页从这一页往下走。 */
    private final Map<String, String> currentBySig = new HashMap<>();
    /** 分类名：判「某个 chip 行是不是分类栏自己」用名字集合覆盖算。 */
    private final List<String> classNames = new ArrayList<>();
    /** 分类名 -> tid：分类页上重新猜到的地址要按名字换回同一个类。 */
    private final Map<String, String> tidByName = new LinkedHashMap<>();
    /** chip 地址 -> 抽出它那一页的地址。按数字段替换时基准必须是它自己那一页，不能拿别页当基准。 */
    private final Map<String, String> chipPage = new HashMap<>();
    /**
     * 兜底记忆：同一套地址模板下，某个维度的值长什么样（模板|维度 堆 {@code {n,u,p}}）。
     *
     * <p>进某个分类页抽不到这一维时，用它把「同类模板别的类页里出现过的值」按数字段替换过来 ——
     * 这就是固定值兜底的可验证版：值不是编的，是别页真出现过的链接，只是换了这个类的 id。
     */
    private final Map<String, JSONArray> dimMemory = new HashMap<>();

    public WebExtractSpider(String key, String api) {
        this.key = key;
        this.homeUrl = resolveHomeUrl(api);
    }

    public static boolean matches(String api) {
        return api != null && api.startsWith(API);
    }

    /** api 允许带首页地址：{@code webhome://extract?url=<站点首页>}。 */
    private static String resolveHomeUrl(String api) {
        if (api == null) return "";
        int at = api.indexOf("?url=");
        if (at < 0) return "";
        try {
            return URLDecoder.decode(api.substring(at + 5), "UTF-8");
        } catch (Throwable e) {
            return api.substring(at + 5);
        }
    }

    public static String apiOf(String homeUrl) {
        if (TextUtils.isEmpty(homeUrl)) return API;
        try {
            return API + "?url=" + URLEncoder.encode(homeUrl, "UTF-8");
        } catch (Throwable e) {
            return API;
        }
    }

    private String home() {
        if (!TextUtils.isEmpty(homeUrl)) return homeUrl;
        return WebHomeExtractSession.currentUrl();
    }

    @Override
    public String homeContent(boolean filter) throws Exception {
        JSONObject payload = parse(WebHomeExtractSession.request("list", ""));
        if (payload == null) return "";
        homePage = payload.optString("url");
        hostChipLabel.clear();
        classUrl.clear();
        classChipLabel.clear();
        currentBySig.clear();
        tidByName.clear();

        JSONArray cateItems = payload.optJSONArray("cates");
        classNames.clear();
        for (int i = 0; cateItems != null && i < cateItems.length(); i++) {
            JSONObject cate = cateItems.optJSONObject(i);
            if (cate != null && !TextUtils.isEmpty(cate.optString("name"))) classNames.add(cate.optString("name"));
        }
        // 判「某个 chip 行是不是分类栏自己」按名字集合覆盖算，不按组名（组名常是「分类」）
        if (!classNames.contains("全部")) classNames.add("全部");

        JSONArray classes = new JSONArray();
        addClass(classes, ALL_TID, "全部", TextUtils.isEmpty(homePage) ? homeUrlOf() : homePage);
        for (int i = 0; cateItems != null && i < cateItems.length(); i++) {
            JSONObject cate = cateItems.optJSONObject(i);
            if (cate == null) continue;
            String name = cate.optString("name");
            String url = cate.optString("url");
            if (TextUtils.isEmpty(name) || TextUtils.isEmpty(url)) continue;
            if ("全部".equals(name) || url.equals(homePage)) continue;
            addClass(classes, "c" + classUrl.size(), name, url);
        }
        JSONObject result = new JSONObject();
        result.put("class", classes);

        JSONArray groups = filterGroups(payload, classNames);
        if (groups.length() > 0) {
            JSONObject filters = new JSONObject();
            for (int i = 0; i < classes.length(); i++) {
                filters.put(classes.optJSONObject(i).optString("type_id"), groups);
            }
            result.put("filters", filters);
        }
        result.put("list", listOf(payload));
        return result.toString();
    }

    private void addClass(JSONArray classes, String tid, String name, String url) throws Exception {
        JSONObject clazz = new JSONObject();
        clazz.put("type_id", tid);
        clazz.put("type_name", TextUtils.isEmpty(name) ? "全部" : name);
        classes.put(clazz);
        String value = url == null ? "" : url;
        if (!TextUtils.isEmpty(value)) classUrl.put(tid, value);
        if (!TextUtils.isEmpty(name)) tidByName.put(name, tid);
    }

    /**
     * 筛选组：只用本页能取到的真实 chip。带地址的按地址走（{@code u:}），
     * 页面把筛选做成 JS 切换的按文字走（{@code t:}）。
     *
     * <p>名字集合被分类栏完全覆盖的那一行是分类栏自己，不当筛选，免得同一排出现两次。
     */
    private JSONArray filterGroups(JSONObject payload, List<String> cateNames) throws Exception {
        String page = payload.optString("url");
        JSONArray groups = payload.optJSONArray("groups");
        JSONArray out = new JSONArray();
        for (int i = 0; groups != null && i < groups.length(); i++) {
            JSONObject group = groups.optJSONObject(i);
            if (group == null) continue;
            JSONArray chips = group.optJSONArray("chips");
            if (chips == null || chips.length() < 2) continue;
            if (coveredByCates(chips, cateNames)) continue;
            JSONArray values = new JSONArray();
            JSONObject all = new JSONObject();
            all.put("n", "全部");
            all.put("v", "");
            values.put(all);
            for (int c = 0; c < chips.length(); c++) {
                JSONObject chip = chips.optJSONObject(c);
                if (chip == null) continue;
                String label = chip.optString("text");
                if (TextUtils.isEmpty(label)) continue;
                String href = chip.optString("href");
                JSONObject item = new JSONObject();
                item.put("n", label);
                item.put("v", TextUtils.isEmpty(href) ? CHIP_TEXT + label : CHIP_URL + href);
                values.put(item);
                if (!TextUtils.isEmpty(href)) {
                    hostChipLabel.put(href, label);
                    if (!TextUtils.isEmpty(page)) chipPage.put(href, page);
                }
            }
            if (values.length() <= 1) continue;
            JSONObject one = new JSONObject();
            one.put("key", "c" + out.length());
            one.put("name", TextUtils.isEmpty(group.optString("name")) ? "筛选" : group.optString("name"));
            one.put("value", values);
            out.put(one);
        }
        return out;
    }

    private static boolean coveredByCates(JSONArray chips, List<String> cateNames) {
        int checked = 0;
        for (int i = 0; i < chips.length(); i++) {
            JSONObject chip = chips.optJSONObject(i);
            String label = chip == null ? "" : chip.optString("text");
            if (TextUtils.isEmpty(label)) continue;
            checked++;
            if (!cateNames.contains(label)) return false;
        }
        return checked > 0;
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) throws Exception {
        int page = parseInt(pg);
        String sig = signature(tid, extend);
        if (page > 1) {
            String here = currentBySig.get(sig);
            String next = TextUtils.isEmpty(here) ? "" : nextByUrl.get(here);
            if (TextUtils.isEmpty(next)) return "";
            JSONObject payload = parse(WebHomeExtractSession.request("list", next));
            if (payload == null) return "";
            rememberChips(tid, payload);
            currentBySig.put(sig, TextUtils.isEmpty(payload.optString("url")) ? next : payload.optString("url"));
            return pageResult(payload, tid, page, null);
        }

        String base = classUrl.get(tid);
        if (TextUtils.isEmpty(base)) base = homeUrlOf();
        String target = base;
        String hrefChip = hrefChipOf(extend);
        String textChip = textChipOf(extend);
        if (!TextUtils.isEmpty(hrefChip)) {
            String resolved = chipTarget(tid, base, hrefChip);
            if (!TextUtils.isEmpty(resolved)) target = resolved;
        }
        JSONObject payload;
        if (!TextUtils.isEmpty(textChip)) {
            // 页面把筛选做成 JS 切换：先到这一类页，再按文字点一下，语义与用户手点一致
            if (!TextUtils.isEmpty(target) && !TextUtils.equals(target, homePage)) WebHomeExtractSession.request("list", target);
            payload = parse(WebHomeExtractSession.request("click", textChip));
        } else {
            payload = parse(WebHomeExtractSession.request("list", target));
        }
        if (payload == null) return "";
        rememberChips(tid, payload);
        refreshClassUrls(payload);
        // 这一页自己现抽的筛选：随本次响应下发，宿主把它写回这个分类、当场刷筛选条。
        JSONArray groups = filterGroups(payload, classNames);
        rememberDims(payload);
        JSONArray mounted = bottomGroups(tid, base, groups);
        if (mounted.length() > 0) {
            for (int i = 0; i < mounted.length(); i++) groups.put(mounted.optJSONObject(i));
        }
        currentBySig.put(sig, TextUtils.isEmpty(payload.optString("url")) ? target : payload.optString("url"));
        return pageResult(payload, tid, 1, groups);
    }

    /**
     * 筛选值落到「哪一页」：本页能取到的链接优先，取不到就去类页现取。
     *
     * <p>三步，全部有据可依，不编地址：
     * <ol>
     *   <li>筛选链接与该类地址<b>同一套地址模板</b>：按数字段替换（其余数字段不动，因为那些是分类 id）；</li>
     *   <li>已经访问过这个类：用它自己那一行里同名的那条链接；</li>
     *   <li>都没命中：进这一类页抽一次，拿到它自己的那一行再用 —— 这一步是「按需加载」，
     *       只有真点了筛选才多花一次页面。</li>
     * </ol>
     * 三步都不成就返回空：这一类页照旧打开，只是这一维筛选没生效，绝不猜一个地址出来。
     */
    private String chipTarget(String tid, String base, String chip) {
        String label = hostChipLabel.get(chip);
        String origin = chipPage.get(chip);
        if (!TextUtils.isEmpty(origin)) {
            String patched = patchAll(base, origin, chip);
            if (!TextUtils.isEmpty(patched)) return patched;
        }
        String own = TextUtils.isEmpty(label) ? "" : classChipLabel.get(tid + "|" + label);
        if (!TextUtils.isEmpty(own)) return own;
        if (TextUtils.isEmpty(label)) return "";   // 连这是哪个维度值都不知道，别再白跑一页
        JSONObject page = parse(WebHomeExtractSession.request("list", base));
        if (page == null) return "";
        rememberChips(tid, page);
        own = TextUtils.isEmpty(label) ? "" : classChipLabel.get(tid + "|" + label);
        return TextUtils.isEmpty(own) ? "" : own;
    }

    /**
     * 分类页常比首页「更完整」：首页那排分类链接是不带筛选段的（{@code /vodshow/2.html}），
     * 分类页自己的那一排才带筛选段（{@code /vodshow/2-日本-2024.html}）。进到分类页看到更完整的
     * 分类栏，就按名字把各个类自己的地址换成这一页版本 —— 之后切类、下筛选都在同一个模板里走。
     *
     * <p>只换同一个名字的地址，不新增类、不改已有类的名字：宿主这一排分类是首页那次装配出来的，
     * 这里悄悄换地址不影响它，但筛选替换从此有据可依（模板一致才替换）。
     */
    private void refreshClassUrls(JSONObject payload) throws Exception {
        JSONArray cates = payload == null ? null : payload.optJSONArray("cates");
        if (cates == null || cates.length() < 3) return;
        JSONArray deeper = null;
        for (int i = 0; i < cates.length(); i++) {
            JSONObject cate = cates.optJSONObject(i);
            if (cate == null) continue;
            String name = cate.optString("name");
            String url = cate.optString("url");
            if (TextUtils.isEmpty(name) || TextUtils.isEmpty(url)) continue;
            if ("全部".equals(name)) continue;
            String tid = tidByName.get(name);
            if (TextUtils.isEmpty(tid)) continue;
            String old = classUrl.get(tid);
            if (url.equals(old)) continue;
            // 只接受「同一套模板、但比原来多带了段」的地址：形状不同说明这不是同一个类
            if (!TextUtils.isEmpty(old) && !sameShape(old, url) && shapeOf(url).length() <= shapeOf(old).length()) continue;
            classUrl.put(tid, url);
            SpiderDebug.log(TAG, "分类地址更完整 tid=%s name=%s %s -> %s", tid, name, old, url);
        }
    }

    /**
     * 记住这一页各维度的真实值：别的类页抽不到这一维时，用它按数字段替换兜底（固定值只兜底）。
     */
    private void rememberDims(JSONObject payload) throws Exception {
        String page = payload == null ? "" : payload.optString("url");
        String shape = shapeOf(page);
        if (TextUtils.isEmpty(shape)) return;
        JSONArray groups = payload.optJSONArray("groups");
        for (int i = 0; groups != null && i < groups.length(); i++) {
            JSONObject group = groups.optJSONObject(i);
            if (group == null) continue;
            String dim = TextUtils.isEmpty(group.optString("name")) ? "筛选" : group.optString("name");
            String memKey = shape + "|" + dim;
            JSONArray store = dimMemory.get(memKey);
            if (store == null) {
                store = new JSONArray();
                dimMemory.put(memKey, store);
            }
            JSONArray chips = group.optJSONArray("chips");
            for (int c = 0; chips != null && c < chips.length(); c++) {
                JSONObject chip = chips.optJSONObject(c);
                if (chip == null) continue;
                String label = chip.optString("text");
                String href = chip.optString("href");
                if (TextUtils.isEmpty(label) || TextUtils.isEmpty(href)) continue;
                if (hasValue(store, label)) continue;
                JSONObject item = new JSONObject();
                item.put("n", label);
                item.put("u", href);
                item.put("p", page);
                store.put(item);
                // 同维度记太多没意义：只留最近 40 个不同的值
                if (store.length() > 40) store.remove(0);
            }
        }
    }

    private static boolean hasValue(JSONArray store, String label) {
        for (int i = 0; i < store.length(); i++) {
            JSONObject item = store.optJSONObject(i);
            if (item != null && label.equals(item.optString("n"))) return true;
        }
        return false;
    }

    /**
     * 兜底筛选组：这一页自己抽不到的维度，用「同一套地址模板下别的类页出现过的值」替换过来。
     * 本页能取到的维度一律用本页的，兜底不掺和；替换不出地址的值直接丢，不猜。
     */
    private JSONArray bottomGroups(String tid, String base, JSONArray realGroups) throws Exception {
        JSONArray out = new JSONArray();
        String shape = shapeOf(base);
        if (TextUtils.isEmpty(shape)) return out;
        List<String> covered = new ArrayList<>();
        for (int i = 0; realGroups != null && i < realGroups.length(); i++) {
            JSONObject group = realGroups.optJSONObject(i);
            if (group != null) covered.add(group.optString("name"));
        }
        for (Map.Entry<String, JSONArray> entry : dimMemory.entrySet()) {
            String dimKey = entry.getKey();
            int cut = dimKey.indexOf('|');
            if (cut <= 0 || !dimKey.substring(0, cut).equals(shape)) continue;
            String dim = dimKey.substring(cut + 1);
            if (covered.contains(dim)) continue;
            JSONArray values = new JSONArray();
            JSONObject all = new JSONObject();
            all.put("n", "全部");
            all.put("v", "");
            values.put(all);
            JSONArray store = entry.getValue();
            for (int i = 0; i < store.length(); i++) {
                JSONObject item = store.optJSONObject(i);
                if (item == null) continue;
                // 这一类的地址里没有这一维的段位（换个段也落不下去），就不挂 —— 挂了点上去也没作用
                String patched = patchAll(base, item.optString("p"), item.optString("u"));
                if (TextUtils.isEmpty(patched)) continue;
                String label = item.optString("n");
                JSONObject value = new JSONObject();
                value.put("n", label);
                value.put("v", CHIP_URL + patched);
                values.put(value);
                hostChipLabel.put(patched, label);
                chipPage.put(patched, base);
                classChipLabel.put(tid + "|" + label, patched);
            }
            if (values.length() <= 1) continue;
            JSONObject group = new JSONObject();
            group.put("key", "c" + (90 + out.length()));
            group.put("name", dim);
            group.put("value", values);
            out.put(group);
            SpiderDebug.log(TAG, "兜底筛选 tid=%s 维度=%s 值=%d", tid, dim, values.length() - 1);
        }
        return out;
    }

    /** 记下这一类页里「chip 文字 -> chip 地址」，切类后的筛选就靠它，不用主页那一套地址。 */
    private void rememberChips(String tid, JSONObject payload) {
        JSONArray groups = payload == null ? null : payload.optJSONArray("groups");
        for (int i = 0; groups != null && i < groups.length(); i++) {
            JSONObject group = groups.optJSONObject(i);
            JSONArray chips = group == null ? null : group.optJSONArray("chips");
            for (int c = 0; chips != null && c < chips.length(); c++) {
                JSONObject chip = chips.optJSONObject(c);
                if (chip == null) continue;
                String label = chip.optString("text");
                String href = chip.optString("href");
                if (TextUtils.isEmpty(label) || TextUtils.isEmpty(href)) continue;
                classChipLabel.put(tid + "|" + label, href);
            }
        }
    }

    /** 一页的分类结果：翻页按页面自己给的 nextUrl 走，宿主只记「本页的下一页」。 */
    private String pageResult(JSONObject payload, String tid, int page, JSONArray groups) throws Exception {
        if (payload == null) return "";
        String here = payload.optString("url");
        String next = payload.optString("nextUrl");
        if (!TextUtils.isEmpty(here)) {
            if (TextUtils.isEmpty(next)) nextByUrl.remove(here);
            else nextByUrl.put(here, next);
        }
        JSONObject result = new JSONObject();
        result.put("page", page);
        result.put("pagecount", TextUtils.isEmpty(next) ? page : page + 1);
        result.put("limit", 60);
        result.put("total", payload.optJSONObject("stats") == null ? 0 : payload.optJSONObject("stats").optInt("items"));
        result.put("list", listOf(payload));
        // 分类页第一页里现抽到（或兜底补上）的筛选组：宿主 applyFiltersFromResult 读这里，
        // 把它们写回这个分类并就地刷新筛选条 —— 与海阔「进分类页现拉筛选」是同一条路。
        if (groups != null && groups.length() > 0 && !TextUtils.isEmpty(tid)) {
            JSONObject filters = new JSONObject();
            filters.put(tid, groups);
            result.put("filters", filters);
        }
        return result.toString();
    }

    private String homeUrlOf() {
        String value = home();
        return value == null ? "" : value;
    }

    @Override
    public String detailContent(List<String> ids) throws Exception {
        if (ids == null || ids.isEmpty()) return "";
        String url = ids.get(0);
        if (TextUtils.isEmpty(url)) return "";
        JSONObject payload = parse(WebHomeExtractSession.request("detail", url));
        if (payload == null) return "";
        JSONObject stats = payload.optJSONObject("stats");
        boolean usable = stats != null && stats.optBoolean("usable");
        String name = payload.optString("title");
        if (TextUtils.isEmpty(name)) name = url;
        List<String> lineNames = new ArrayList<>();
        List<String> lineUrls = new ArrayList<>();
        if (usable) {
            JSONArray lines = payload.optJSONArray("groups");
            for (int i = 0; lines != null && i < lines.length(); i++) {
                JSONObject line = lines.optJSONObject(i);
                if (line == null) continue;
                JSONArray episodes = line.optJSONArray("episodes");
                if (episodes == null || episodes.length() == 0) continue;
                List<String> parts = new ArrayList<>();
                for (int e = 0; e < episodes.length(); e++) {
                    JSONObject episode = episodes.optJSONObject(e);
                    if (episode == null) continue;
                    String link = safeLink(episode.optString("link"));
                    if (TextUtils.isEmpty(link)) continue;
                    String epName = TextUtils.isEmpty(episode.optString("name")) ? "第" + (e + 1) + "集" : episode.optString("name");
                    parts.add(epName + "$" + link);
                }
                if (parts.isEmpty()) continue;
                String lineName = line.optString("name");
                lineNames.add(TextUtils.isEmpty(lineName) ? "线路" + (lineNames.size() + 1) : lineName);
                lineUrls.add(TextUtils.join("#", parts));
            }
        }
        if (lineNames.isEmpty()) {
            // 抽不到剧集：这张详情页本身就是唯一一集 —— 起播时由 {@link #playerContent} 把页面导到
            // 这一页、等页面把媒体地址交出来（与海阔源同一条线路名，宿主不缓存这条假线路）。
            lineNames.add(HikerSpider.WEB_FALLBACK_LINE);
            lineUrls.add("正片$" + url);
        }
        JSONObject vod = new JSONObject();
        vod.put("vod_id", url);
        vod.put("vod_name", name);
        vod.put("vod_pic", payload.optString("pic"));
        vod.put("vod_content", payload.optString("desc"));
        vod.put("vod_year", payload.optString("year"));
        vod.put("vod_area", payload.optString("area"));
        vod.put("vod_director", payload.optString("director"));
        vod.put("vod_actor", payload.optString("actor"));
        vod.put("vod_remarks", payload.optString("remark"));
        vod.put("type_name", payload.optString("type"));
        vod.put("vod_play_from", TextUtils.join("$$$", lineNames));
        vod.put("vod_play_url", TextUtils.join("$$$", lineUrls));
        JSONArray list = new JSONArray();
        list.put(vod);
        JSONObject result = new JSONObject();
        result.put("list", list);
        return result.toString();
    }

    /**
     * 起播：剧集地址是网页地址，交给 WebView 打开这一页、等原生嗅探交出媒体直链。
     *
     * <p>这条不写进缓存、也不做二次猜测：20 秒内页面没交出可播地址就返回空，界面按失败处理，
     * 用户可以退回网页自己看 —— 抽错了不该把人堵在一条死路上。
     */
    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
        if (TextUtils.isEmpty(id)) return "";
        String media = WebHomeExtractSession.resolveMedia(id, 20000);
        if (TextUtils.isEmpty(media)) {
            SpiderDebug.log(TAG, "起播没等到媒体 id=%s", id);
            return "";
        }
        JSONObject payload = new JSONObject(media);
        JSONObject result = new JSONObject();
        result.put("parse", 0);
        result.put("url", payload.optString("url"));
        JSONObject header = payload.optJSONObject("header");
        result.put("header", header == null ? new JSONObject() : header);
        return result.toString();
    }

    @Override
    public String searchContent(String key, boolean quick) throws Exception {
        JSONObject payload = parse(WebHomeExtractSession.request("search", ""));
        if (payload == null || TextUtils.isEmpty(payload.optString("url"))) return "";
        JSONObject home;
        if ("post".equalsIgnoreCase(payload.optString("method"))) {
            // POST 表单：照页面自己的表单语义提交（奇优这类 maccms 站用 GET 会被 302 弹回首页）
            JSONObject spec = new JSONObject();
            spec.put("action", payload.optString("url"));
            spec.put("field", payload.optString("field"));
            spec.put("key", key == null ? "" : key);
            home = parse(WebHomeExtractSession.request("submit", spec.toString()));
        } else {
            String template = payload.optString("url");
            if (!template.contains("{wd}")) return "";
            home = parse(WebHomeExtractSession.request("list", template.replace("{wd}", encode(key))));
        }
        if (home == null) return "";
        JSONObject result = new JSONObject();
        result.put("list", listOf(home));
        return result.toString();
    }

    /** 搜索词编码按 URLEncoder：页面 <meta charset> 由 WebView 自己决定，这里不再猜。 */
    private static String encode(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, "UTF-8");
        } catch (Throwable e) {
            return value == null ? "" : value;
        }
    }

    private JSONArray listOf(JSONObject payload) {
        JSONArray list = new JSONArray();
        JSONArray items = payload == null ? null : payload.optJSONArray("items");
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String link = item.optString("link");
            String title = item.optString("title");
            if (TextUtils.isEmpty(link) || TextUtils.isEmpty(title)) continue;
            // org.json 的 put 会抛受检的 JSONException：单条坏掉只丢这一条，不能连累整页。
            try {
                JSONObject vod = new JSONObject();
                vod.put("vod_id", link);
                vod.put("vod_name", title);
                vod.put("vod_pic", item.optString("pic"));
                vod.put("vod_remarks", item.optString("tag"));
                vod.put("type_name", "");
                list.put(vod);
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "list item bad: %s", e.getMessage());
            }
        }
        return list;
    }

    private static JSONObject parse(String json) {
        if (TextUtils.isEmpty(json)) return null;
        try {
            JSONObject object = new JSONObject(json);
            if (object.has("error")) {
                SpiderDebug.log(TAG, "extract error key=%s msg=%s", object.optString("error"));
                return null;
            }
            return object;
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "extract json bad: %s", e.getMessage());
            return null;
        }
    }

    /** 剧集地址要能塞进 vod_play_url 的 {@code #} 分隔：地址里自带的 # 先转义，免得被切碎。 */
    private static String safeLink(String link) {
        if (TextUtils.isEmpty(link)) return "";
        return link.replace("#", "%23");
    }

    /** 宿主给的筛选值里挑「带地址」的那一个；多个维度同时选时只认第一个带地址的（不能拼）。 */
    private static String hrefChipOf(HashMap<String, String> extend) {
        if (extend == null) return "";
        for (Map.Entry<String, String> entry : extend.entrySet()) {
            String value = entry.getValue();
            if (value == null || !value.startsWith(CHIP_URL)) continue;
            String url = value.substring(CHIP_URL.length()).trim();
            if (!TextUtils.isEmpty(url)) return url;
        }
        return "";
    }

    /** 宿主给的筛选值里挑「只能按文字点」的那一个（页面靠 JS 切筛选）。 */
    private static String textChipOf(HashMap<String, String> extend) {
        if (extend == null) return "";
        for (Map.Entry<String, String> entry : extend.entrySet()) {
            String value = entry.getValue();
            if (value == null || !value.startsWith(CHIP_TEXT)) continue;
            String label = value.substring(CHIP_TEXT.length()).trim();
            if (!TextUtils.isEmpty(label)) return label;
        }
        return "";
    }

    /** 「类 + 这一组筛选值」的签名：翻页要按同一组选择往下走，不能和别的选择混页。 */
    private static String signature(String tid, HashMap<String, String> extend) {
        StringBuilder builder = new StringBuilder(tid == null ? "" : tid);
        if (extend != null && !extend.isEmpty()) {
            List<String> keys = new ArrayList<>(extend.keySet());
            java.util.Collections.sort(keys);
            for (String key : keys) builder.append('|').append(key).append('=').append(extend.get(key));
        }
        return builder.toString();
    }

    /** 地址模板：数字段统一成一个占位符。形状相同才说明两页是同一套地址模板，才敢互相替换。 */
    private static String shapeOf(String url) {
        if (TextUtils.isEmpty(url)) return "";
        StringBuilder builder = new StringBuilder();
        boolean prevDigit = false;
        for (int i = 0; i < url.length(); i++) {
            char ch = url.charAt(i);
            boolean digit = ch >= '0' && ch <= '9';
            if (digit) {
                if (!prevDigit) builder.append('\u0001');
            } else {
                builder.append(ch);
            }
            prevDigit = digit;
        }
        return builder.toString();
    }

    private static boolean sameShape(String a, String b) {
        return !TextUtils.isEmpty(a) && !TextUtils.isEmpty(b) && shapeOf(a).equals(shapeOf(b));
    }

    private static List<String> digitsOf(String url) {
        List<String> out = new ArrayList<>();
        if (TextUtils.isEmpty(url)) return out;
        StringBuilder run = new StringBuilder();
        for (int i = 0; i < url.length(); i++) {
            char ch = url.charAt(i);
            if (ch >= '0' && ch <= '9') run.append(ch);
            else if (run.length() > 0) {
                out.add(run.toString());
                run.setLength(0);
            }
        }
        if (run.length() > 0) out.add(run.toString());
        return out;
    }

    /**
     * 严格版按段替换：{@code chip} 相对 {@code origin} 变动的<b>每一段</b>，都必须能在 {@code base} 里替换下去。
     *
     * <p>只要有一段在 base 里本来就不是 origin 的值（那是这一类自己的既有取值，不是这一维的段位），
     * 就整条返回空 —— 因为替换不进去的那一维，点上去等于没生效，宁可不挂。
     */
    private static String patchAll(String base, String origin, String chip) {
        if (!sameShape(base, origin) || !sameShape(origin, chip)) return "";
        List<String> b = digitsOf(base);
        List<String> o = digitsOf(origin);
        List<String> c = digitsOf(chip);
        if (b.size() != o.size() || o.size() != c.size() || b.isEmpty()) return "";
        boolean changed = false;
        for (int i = 0; i < c.size(); i++) {
            if (c.get(i).equals(o.get(i))) continue;
            if (!b.get(i).equals(o.get(i))) return "";
            changed = true;
        }
        if (!changed) return "";
        return patchDigits(base, origin, chip);
    }

    /**
     * 按数字段替换：{@code base} 是这一类自己的地址，{@code origin} 是抽出 {@code chip} 的那一页，
     * {@code chip} 是筛选值自己的地址。三者必须同一套模板。
     *
     * <p>只改「base 与 origin 本来相同」的段 —— 本来不同的段是分类 id，改了就把筛选串成别的类去了。
     */
    private static String patchDigits(String base, String origin, String chip) {
        if (!sameShape(base, origin) || !sameShape(origin, chip)) return "";
        List<String> b = digitsOf(base);
        List<String> o = digitsOf(origin);
        List<String> c = digitsOf(chip);
        if (b.size() != o.size() || o.size() != c.size() || b.isEmpty()) return "";
        Map<Integer, String> delta = new HashMap<>();
        for (int i = 0; i < c.size(); i++) {
            if (!c.get(i).equals(o.get(i))) delta.put(i, c.get(i));
        }
        if (delta.isEmpty()) {
            // 数字段一个都没变，但地址确实不同：说明这一维不是数字段（如「日本」这类文字段），
            // 数字替换表达不了它 —— 返回空，交给上层按名字找真实链接，绝不把「没筛选的地址」当结果。
            return chip.equals(origin) ? base : "";
        }
        StringBuilder out = new StringBuilder();
        boolean prevDigit = false;
        int index = 0;
        for (int i = 0; i < base.length(); i++) {
            char ch = base.charAt(i);
            boolean digit = ch >= '0' && ch <= '9';
            if (digit) {
                if (!prevDigit) {
                    String want = delta.get(index);
                    boolean same = b.get(index).equals(o.get(index));
                    out.append(same && want != null ? want : b.get(index));
                    index++;
                }
            } else {
                out.append(ch);
            }
            prevDigit = digit;
        }
        return out.toString();
    }

    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (Throwable e) {
            return 1;
        }
    }
}
