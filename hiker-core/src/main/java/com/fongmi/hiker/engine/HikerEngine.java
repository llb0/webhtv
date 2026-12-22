package com.fongmi.hiker.engine;

import android.content.Context;
import android.text.TextUtils;

import com.fongmi.hiker.compat.HikerEnv;
import com.fongmi.hiker.compat.HikerLog;
import com.fongmi.hiker.service.parser.HomeParser;
import com.fongmi.hiker.service.parser.JSEngine;
import com.fongmi.hiker.service.parser.HttpHelper;
import com.fongmi.hiker.service.parser.JsEngineBridge;
import com.fongmi.hiker.ui.base.BaseCallback;
import com.fongmi.hiker.ui.home.model.ArticleList;
import com.fongmi.hiker.ui.home.model.ArticleListPageRule;
import com.fongmi.hiker.ui.home.model.ArticleListRule;
import com.fongmi.hiker.utils.StringUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 宿主入口：把一条海阔小程序规则跑成一次结果。
 *
 * <p>阶段1 只接「首页/分类列表」：取页面 → 规则解析（DOM 走 HomeParser，js: 走 JSEngine.parseHome）→ 条目列表。
 * 详情、搜索、播放按同一套方式在阶段2扩展。
 */
public final class HikerEngine {

    private static final long TIMEOUT_SECONDS = 20;

    private HikerEngine() {
    }

    public static void init(Context context) {
        HikerEnv.init(context);
    }

    public static List<ArticleList> home(ArticleListRule rule, String url) {
        List<ArticleList> empty = new ArrayList<>();
        if (rule == null) return empty;
        String target = StringUtil.isNotEmpty(url) ? url : rule.getUrl();
        if (TextUtils.isEmpty(target)) return empty;
        String findRule = rule.getFind_rule();
        // hiker 里「首页由子规则拼出来」的规则（url=hiker://empty##…）根本不需要网络：
        // 它们靠 find_rule 里的 request('hiker://page/xx') 读 pages 表，抓不到 html 也必须继续解析。
        boolean localOnly = target.startsWith("hiker://") && !target.startsWith("hiker://files/");
        String html = localOnly ? "" : fetch(rule, target);
        if (TextUtils.isEmpty(html) && !(StringUtil.isNotEmpty(findRule) && findRule.startsWith("js:"))) return empty;
        HikerLog.d("home html len=%d localOnly=%s url=%s", html.length(), String.valueOf(localOnly), target);
        HikerLog.d("home start id=%s jsRule=%s htmlLen=%d", rule.getTitle(), StringUtil.isEmpty(findRule) ? "" : findRule.substring(0, Math.min(24, findRule.length())), html.length());
        if (StringUtil.isNotEmpty(findRule) && findRule.startsWith("js:")) {
            final CountDownLatch latch = new CountDownLatch(1);
            final List<ArticleList> holder = new ArrayList<>();
            JsEngineBridge.parseHomeCallBack(target, rule.getCol_type(), rule, findRule, html, true, new BaseCallback<ArticleList>() {
                @Override
                public void bindArrayToView(String action, List<ArticleList> data) {
                    if (data != null) holder.addAll(data);
                    latch.countDown();
                }

                @Override
                public void bindObjectToView(String action, Object data) {
                    // onUpdate 单条刷新，首页链路不需要
                }

                @Override
                public void error(String title, String msg, String code, Exception e) {
                    HikerLog.e("首页解析失败 %s：%s %s", title, msg, code);
                    latch.countDown();
                }
            });
            try {
                latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return holder;
        }

        final CountDownLatch latch = new CountDownLatch(1);
        final List<ArticleList> holder = new ArrayList<>();
        HomeParser.findList(target, rule, findRule, html, true, new BaseCallback<ArticleList>() {
            @Override
            public void bindArrayToView(String action, List<ArticleList> data) {
                if (data != null) holder.addAll(data);
                latch.countDown();
            }

            @Override
            public void bindObjectToView(String action, Object data) {
            }

            @Override
            public void error(String title, String msg, String code, Exception e) {
                HikerLog.e("首页解析失败 %s：%s %s", title, msg, code);
                latch.countDown();
            }
        });
        try {
            latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return holder;
    }

    /**
     * 取页面源码。hiker 的 ua 字段是枚举（pc / mobile / auto），不是真 UA 串，
     * 这里按 {@link com.fongmi.hiker.constants.UAEnum} 换成正真的 UA，auto 不带头。
     */
    public static String fetch(ArticleListRule rule, String url) {
        Map<String, Object> op = new HashMap<>();
        String ua = com.fongmi.hiker.constants.UAEnum.getByCode(rule.getUa()).getContent();
        if (StringUtil.isNotEmpty(ua)) {
            Map<String, String> headers = new HashMap<>();
            headers.put("User-Agent", ua);
            op.put("headers", headers);
        }
        long start = System.currentTimeMillis();
        HikerLog.d("fetch start url=%s ua=%s", url, StringUtil.isEmpty(ua) ? "auto" : rule.getUa());
        String html = HttpHelper.fetch(url, op, null, (path, toHex) -> false);
        HikerLog.d("fetch done url=%s len=%d cost=%dms", url, html == null ? 0 : html.length(), System.currentTimeMillis() - start);
        return html;
    }

    /**
     * 取一条规则里的页面表。hiker 存库时把 {@code pages} 解析成 {@code pageList}，
     * 我们是从 rule.json 直接反序列化的，{@code pages} 还是原始 JSON 串，所以这里兜一层。
     */
    private static List<ArticleListPageRule> pageRules(ArticleListRule rule) {
        List<ArticleListPageRule> list = new ArrayList<>();
        if (rule == null) return list;
        List<ArticleListPageRule> parsed = rule.getPageList();
        if (parsed != null && !parsed.isEmpty()) return parsed;
        String pages = rule.getPages();
        if (TextUtils.isEmpty(pages)) return list;
        try {
            list.addAll(com.alibaba.fastjson.JSON.parseArray(pages, ArticleListPageRule.class));
        } catch (Throwable e) {
            HikerLog.e("pages 解析失败：%s", e.getMessage());
        }
        return list;
    }

    /** hiker 的 {@code UrlDetector.clearTag}：页面 path 上的 {@code #xxx#} 这类标签要去掉再比对。 */
    private static String clearPathTag(String path) {
        if (TextUtils.isEmpty(path)) return path;
        return path.replaceAll("#[^#]*#", "").trim();
    }

    /**
     * 照搬 hiker 的 {@code PageParser.getNextPage}：把一个「目录条目」的 url 解析成该页面的规则。
     *
     * <p>hiker 点列表条目时先判断 {@code PageParser.isPageUrl(url)}（{@code hiker://page/}），
     * 命中就把 {@code pages} 表里同 path 的页面规则拎出来，继承父规则的 ua/preRule/pages/title，
     * 带着条目自己的 params（也就是 item 的 extra）开一个新的列表页（FilmListActivity），
     * 所以目录可以一层一层套下去，返回时逐层退回。
     *
     * @param parent 当前层所在的规则
     * @param url    条目 url
     * @param params 条目 extra 的 JSON 串，hiker 里就是 {@code ArticleList.getExtra()}，会成为 MY_PARAMS
     */
    public static ArticleListRule nextPage(ArticleListRule parent, String url, String params) {
        if (parent == null || TextUtils.isEmpty(url) || !url.startsWith("hiker://page/")) return null;
        String extraRuleName = null;
        com.alibaba.fastjson.JSONObject extra = null;
        if (!TextUtils.isEmpty(params) && params.startsWith("{") && params.endsWith("}")) {
            try {
                extra = com.alibaba.fastjson.JSON.parseObject(params);
                if (extra != null && extra.containsKey("rule")) extraRuleName = extra.getString("rule");
            } catch (Throwable ignored) {
            }
        }
        Map<String, String> paramsMap = com.fongmi.hiker.utils.HttpParser.getParamsByUrl(url);
        if (!TextUtils.isEmpty(extraRuleName) && !paramsMap.containsKey("rule")) paramsMap.put("rule", extraRuleName);

        ArticleListRule rule = new ArticleListRule();
        String parentTitle = parent.getTitle();
        ArticleListRule parentRule = parent;
        if (paramsMap.containsKey("rule")) {
            String name = paramsMap.get("rule");
            if (!TextUtils.isEmpty(name)) {
                // hiker 这里会去数据库里按 title 换一条规则（跨小程序跳转）
                ArticleListRule found = RuleLookup.find(name);
                if (found == null) {
                    HikerLog.e("找不到“%s”这个小程序", name);
                    return null;
                }
                parentRule = found;
                parentTitle = name;
            }
        }

        String[] d = url.split(";");
        String[] urls = StringUtil.splitUrlByQuestionMark(d[0]);
        String path = urls[0].replaceFirst("hiker://page/", "");
        path = clearPathTag(path);

        ArticleListPageRule pageRule = null;
        for (ArticleListPageRule item : pageRules(parentRule)) {
            if (path.equals(item.getPath())) {
                pageRule = item;
                break;
            }
        }
        if (pageRule == null) {
            HikerLog.e("找不到“%s”这个页面", path);
            return null;
        }

        rule.setFind_rule(pageRule.getRule());
        rule.setPreRule(parentRule.getPreRule());
        rule.setGroup(parentRule.getGroup());
        rule.setUa(parentRule.getUa());
        rule.setTitle(parentRule.getTitle());
        rule.setLast_chapter_rule(parentRule.getLast_chapter_rule());
        rule.setCol_type(pageRule.getCol_type());
        rule.setPages(parentRule.getPages());
        if (TextUtils.isEmpty(rule.getCol_type()) || "*".equals(rule.getCol_type())) rule.setCol_type(parentRule.getCol_type());
        // hiker：页面规则自己带 url 参数就用它，其次条目 extra 里的 url，最后才用条目 url 本身
        String pageUrl = paramsMap.get("url");
        if (TextUtils.isEmpty(pageUrl) && extra != null) pageUrl = extra.getString("url");
        if (!TextUtils.isEmpty(pageUrl)) rule.setUrl(pageUrl);
        else rule.setUrl(url);
        if (!TextUtils.isEmpty(params) && params.startsWith("{") && params.endsWith("}")) rule.setParams(params);
        HikerLog.d("nextPage path=%s url=%s col_type=%s ruleLen=%d", path, url, rule.getCol_type(),
                rule.getFind_rule() == null ? 0 : rule.getFind_rule().length());
        return rule;
    }

    /**
     * 条目 url 里带 {@code @rule=} 的形态（顺丰这类：{@code hiker://empty##fypage@rule=js:$.require("hiker://page/video")}）。
     * hiker 在 {@code ArticleListFragment.clickItem} 里按 {@code "@rule="} 切开，前半段当页面地址、
     * 后半段当这一层的 find_rule，再开一个新的列表页；这里照同样语义造出那条规则。
     */
    public static ArticleListRule ruleFromItem(ArticleListRule parent, String url, String params) {
        if (parent == null || TextUtils.isEmpty(url)) return null;
        String[] urlRule = url.split("@rule=");
        if (urlRule.length < 2) return null;
        String r = StringUtil.arrayToString(urlRule, 1, "@rule=");
        String nextRule = r.split("==>")[0];
        String colType = parent.getCol_type();
        String[] rules = nextRule.split(";");
        if (rules.length == 6 && !r.startsWith("js:")) {
            colType = rules[5];
            nextRule = StringUtil.arrayToString(rules, 0, 5, ";");
        }
        String s1 = StringUtil.arrayToString(r.split("==>"), 1, "==>");
        nextRule = nextRule + (TextUtils.isEmpty(s1) ? "" : "==>" + s1);
        ArticleListRule rule = new ArticleListRule();
        rule.setUrl(urlRule[0]);
        rule.setFind_rule(nextRule);
        rule.setCol_type(colType);
        rule.setUa(parent.getUa());
        rule.setGroup(parent.getGroup());
        rule.setPreRule(parent.getPreRule());
        rule.setTitle(parent.getTitle());
        rule.setLast_chapter_rule(parent.getLast_chapter_rule());
        rule.setPages(parent.getPages());
        // hiker 的 dealRule 不带 params；顺丰这类规则靠 extra 里的 hostKey/token，缺了必挂，
        // 这里把条目 extra 顶上，等同于 hiker 的 toNextPage 分支（那边是 PageParser.getNextPage 传 extra）
        if (!TextUtils.isEmpty(params)) rule.setParams(params);
        HikerLog.d("ruleFromItem url=%s ruleLen=%d paramsLen=%d", urlRule[0],
                nextRule == null ? 0 : nextRule.length(), params == null ? 0 : params.length());
        return rule;
    }

    /**
     * 条目 url 是普通网页、而规则里配了 {@code detail_find_rule} 的情况（直播盒子这类）。
     *
     * <p>hiker 的 {@code ArticleListFragment.clickItem}：url 既不是 {@code hiker://page/} 也不带
     * {@code @rule=}，但规则有 {@code detail_find_rule} 时，用 detail_find_rule 当这一层的
     * find_rule 再开一层列表页，地址就是条目 url；新页面规则没有 detail_find_rule，
     * 所以只会多出这一层，再点就是播放了。
     */
    public static ArticleListRule ruleFromDetail(ArticleListRule parent, String url, String params) {
        if (parent == null || TextUtils.isEmpty(url) || TextUtils.isEmpty(parent.getDetail_find_rule())) return null;
        ArticleListRule rule = new ArticleListRule();
        rule.setUrl(url);
        rule.setFind_rule(parent.getDetail_find_rule());
        rule.setCol_type(parent.getDetail_col_type());
        rule.setUa(parent.getUa());
        rule.setGroup(parent.getGroup());
        rule.setPreRule(parent.getPreRule());
        rule.setTitle(parent.getTitle());
        rule.setLast_chapter_rule(parent.getLast_chapter_rule());
        rule.setPages(parent.getPages());
        if (!TextUtils.isEmpty(params)) rule.setParams(params);
        HikerLog.d("ruleFromDetail url=%s col_type=%s ruleLen=%d", url, rule.getCol_type(),
                rule.getFind_rule() == null ? 0 : rule.getFind_rule().length());
        return rule;
    }

    /** hiker 的 {@code @lazyRule=}：把规则跑一次，返回的字符串就是真实播放地址。 */
    public static String lazyRule(String js, String url) {
        if (TextUtils.isEmpty(js)) return "";
        String code = js.startsWith("js:") ? js.substring(3) : js;
        try {
            String result = JSEngine.getInstance().evalJS(code, url == null ? "" : url);
            if (TextUtils.isEmpty(result) || "undefined".equalsIgnoreCase(result)) return "";
            return result.trim();
        } catch (Throwable e) {
            HikerLog.e("lazyRule 执行失败：%s", e.getMessage());
            return "";
        }
    }

    /** 条目 url 是不是「目录」：hiker://page/… 或带 @rule= 的复合写法。 */
    public static boolean isDirUrl(String url) {
        if (TextUtils.isEmpty(url)) return false;
        return url.startsWith("hiker://page/") || url.contains("@rule=");
    }

}
