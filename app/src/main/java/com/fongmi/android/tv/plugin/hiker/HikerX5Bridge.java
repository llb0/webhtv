package com.fongmi.android.tv.plugin.hiker;

import android.text.TextUtils;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import com.fongmi.hiker.compat.HikerEnv;
import com.fongmi.hiker.compat.HikerFiles;
import com.fongmi.hiker.constants.UAEnum;
import com.fongmi.hiker.engine.HikerEngine;
import com.fongmi.hiker.service.parser.JSEngine;

import com.github.catvod.crawler.SpiderDebug;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 内嵌网页块（{@code x5_webview_single} 等）里那份 html 用的本体桥接对象。
 *
 * <p>海阔 8.83 本体里这两个名字是<b>同一个对象</b>：{@code JsBridgeHolder} 用
 * {@code addJavascriptInterface(getVideoInterface(), "fy_bridge_app")} 注册一次，
 * {@code assets/theme.js} 再写 {@code window.fba = fy_bridge_app;} 起个别名。所以宿主这边同样
 * 用同一个实例注册两次 {@code fba} / {@code fy_bridge_app} —— 网页里混着调这两个名字时必须落到同一份
 * 变量表、同一个结果表，否则 {@code fba.getVar} 写进去的东西 {@code fy_bridge_app.getVar} 读不到。
 *
 * <p>方法面按 {@code com.example.hikerview.ui.browser.VideoInterface}（本体 60 余个
 * {@code @JavascriptInterface}）对齐，语义取自 {@code JsBridgeHolder} 里对应实现：
 * <ul>
 *   <li>{@code getInternalJs()}：本体返回 {@code assets/theme.js + adTouch.js} 原文（见
 *       {@code JsPluginHelper.getInternalJs}）。网页里那句 {@code eval(fy_bridge_app.getInternalJs())}
 *       是「把本体那套 request / requestAsync / $$$ / GM_* 胶水灌进页面」的唯一入口，
 *       它失败页面就退化到调试态（SlideX 就是这么进 eruda 黑块的）。这里照原文下发。</li>
 *   <li>{@code fetch / fetchAsync / getResultByKey}：本体走 {@code JSEngine.getInstance().request(...)}，
 *       支持 http 与 {@code hiker://files} 本地文件；异步版把结果存进 {@code requestAsyncMap}，
 *       再由页面执行 {@code callback(key, fy_bridge_app.getResultByKey(key))}。</li>
 *   <li>{@code open(json)}：本体把 json 解析成 {@code DetailPage}，{@code PageParser.isPageUrl} 为真走子页面，
 *       否则用 json 里带的 {@code findRule/preRule/pages/col_type/group} 现场建一条临时规则开原生详情页。
 *       网页自己拼好详情规则交给宿主——这里照办（见 {@link HikerPageSession#openWithDetailRule}）。</li>
 *   <li>{@code parseLazyRule(str)}：本体 {@code JsBridgeHolder#parseLazy}：只认 {@code @lazyRule=.js:}，
 *       其余原样返回；同步。{@code parseLazyRuleAsync} 把结果当 {@code input} 交回调。</li>
 *   <li>{@code getItem/setItem/removeItem/listItems}：本体是 {@code BigTextDO} 的
 *       「段名 → JSON 对象」存储（段名 {@code js@<section>}），这里用 SharedPreferences 同等实现。</li>
 *   <li>广告拦截 / 图标收藏 / 双击复制拦截 / 菜单命令这类<b>纯浏览器外壳特性</b>：与「页面能不能渲染、
 *       能不能点、能不能切」无关（本体它们是给浏览器的广告过滤条、收藏夹、菜单用的），
 *       这里给中性默认值并留痕，不改页面行为。</li>
 * </ul>
 *
 * <p>诊断一律走 {@code SpiderDebug}（app 内可导出），不打 {@code console.log}。
 */
public class HikerX5Bridge {

    private static final String TAG = "hiker";

    /** 本体 {@code requestAsyncMap}：{@code fetchAsync} 写、{@code getResultByKey} 读（每个网页块自己一份）。 */
    private final Map<String, String> results = new ConcurrentHashMap<>();

    private final WebView web;
    private final HikerPageSession session;
    private final HikerViewBridge.Host host;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    /** 内部 JS 只读一次（theme.js + adTouch.js 约 58KB），与本体「每次调 JSManager 读文件」等价但更省。 */
    private volatile String internalJs;
    /** 视图已释放：之后再进来的网页调用一律按空操作，别去碰已 destroy 的 WebView。 */
    private volatile boolean destroyed;

    public HikerX5Bridge(WebView web, HikerPageSession session, HikerViewBridge.Host host) {
        this.web = web;
        this.session = session;
        this.host = host;
    }

    public void destroy() {
        destroyed = true;
        worker.shutdownNow();
        results.clear();
    }

    // ---------------------------------------------------------------- 内部 JS

    /**
     * 本体 {@code getInternalJs}：{@code theme.js} 原文 + {@code adTouch.js} 原文，直接串接下发。
     *
     * <p>页面拿到后自己 {@code eval}。所以这里必须是<b>本体那两个文件的原件</b>：theme.js 定义了
     * {@code request / requestAsync / fba / setCode / getRequestHeaders / $$$（Hikerurl 原型）}，
     * adTouch.js 定义了油猴那套 {@code GM_*} 适配。缺任何一个，页面里 {@code request(...)} 就是 undefined，
     * 拼出来的列表拿不到数据 —— 这正是网页块空白、以及 SlideX 那种组件进调试黑块的原因。
     */
    @JavascriptInterface
    public String getInternalJs() {
        String cached = internalJs;
        if (cached != null) return cached;
        String theme = HikerEnv.assetString("hiker-x5/theme.js");
        String adTouch = HikerEnv.assetString("hiker-x5/adTouch.js");
        if (TextUtils.isEmpty(theme)) {
            SpiderDebug.log(TAG, "x5 getInternalJs 读不到 theme.js，页面 request/$$$ 将不可用");
        }
        if (TextUtils.isEmpty(adTouch)) {
            SpiderDebug.log(TAG, "x5 getInternalJs 读不到 adTouch.js，油猴 GM_* 适配不可用");
        }
        String js = (theme == null ? "" : theme) + (adTouch == null ? "" : adTouch);
        internalJs = js;
        SpiderDebug.log(TAG, "x5 getInternalJs 下发内部 JS theme=%d adTouch=%d total=%d",
                theme == null ? 0 : theme.length(), adTouch == null ? 0 : adTouch.length(), js.length());
        return js;
    }

    // ---------------------------------------------------------------- 网络（fetch / request）

    @JavascriptInterface
    public String fetch(String url) {
        return fetch(url, null);
    }

    /**
     * 同步取数据。本体 {@code JsBridgeHolder#fetch}：{@code hiker://jsfile/*} 取脚本文件、
     * {@code hiker://files/*} 取本地文件（含内置 bindDataToHtml.js / vConsole.js）、其余按
     * {@code request(url, options)} 走网络（支持 headers / method / body）。
     */
    @JavascriptInterface
    public String fetch(String url, String param) {
        if (TextUtils.isEmpty(url)) return "";
        String text;
        long start = System.currentTimeMillis();
        try {
            if (url.startsWith("hiker://files/")) {
                text = HikerFiles.read(url);
            } else if (url.startsWith("hiker://jsfile/")) {
                // 本体的「我的 JS」目录（hiker://jsfile/<name>）：宿主没有那套脚本库，
                // 只有随包 assets 里那一份，读不到就按空串（与本体取不到文件时一致）。
                text = HikerEnv.assetString("js/" + url.substring("hiker://jsfile/".length()), true);
            } else if (url.startsWith("file://") || url.startsWith("/")) {
                text = HikerFiles.read(url);
            } else {
                Object options = TextUtils.isEmpty(param) || "null".equals(param)
                        ? null : com.alibaba.fastjson.JSON.parseObject(param);
                text = JSEngine.getInstance().request(url, options, "");
            }
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "x5 fetch 失败 url=%s err=%s", brief(url), HikerPageSession.describe(e));
            return "";
        }
        SpiderDebug.log(TAG, "x5 fetch %s %dms len=%d", brief(url), System.currentTimeMillis() - start,
                text == null ? 0 : text.length());
        return text == null ? "" : text;
    }

    @JavascriptInterface
    public void fetchAsync(String url, String key, String callback) {
        fetchAsync(url, null, key, callback);
    }

    /**
     * 异步取数据。本体在后台线程 {@code fetch} 后把结果放进 {@code requestAsyncMap}，
     * 再回主线程执行 {@code (function() { <callback>('<key>', fy_bridge_app.getResultByKey('<key>')) })()}。
     */
    @JavascriptInterface
    public void fetchAsync(String url, String param, String key, String callback) {
        if (TextUtils.isEmpty(url) || TextUtils.isEmpty(callback)) {
            SpiderDebug.log(TAG, "x5 fetchAsync 参数不全 url=%s callback=%s", brief(url), callback);
            return;
        }
        String resultKey = TextUtils.isEmpty(key) ? url : key;
        worker.execute(() -> {
            String result;
            try {
                result = fetch(url, param);
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "x5 fetchAsync 执行失败 url=%s err=%s", brief(url), HikerPageSession.describe(e));
                result = "";
            }
            results.put(resultKey, result);
            String script = "(function() { " + callback + "('" + escape(resultKey)
                    + "', fy_bridge_app.getResultByKey('" + escape(resultKey) + "')); })();";
            SpiderDebug.log(TAG, "x5 fetchAsync 回填 key=%s len=%d", brief(resultKey), result.length());
            eval(script);
        });
    }

    /** 本体 {@code getResultByKey}：异步取数结果，取一次即删（本体同样在取出后清理）。 */
    @JavascriptInterface
    public String getResultByKey(String key) {
        if (TextUtils.isEmpty(key)) return "";
        String value = results.remove(key);
        return value == null ? "" : value;
    }

    // ---------------------------------------------------------------- 文件

    /** 本体 {@code writeFile} 是 void：返回值只进诊断日志，别让规则拿到与本体不同的真假值。 */
    @JavascriptInterface
    public void writeFile(String path, String content) {
        if (TextUtils.isEmpty(path)) return;
        boolean ok = HikerFiles.write(path, content == null ? "" : content);
        SpiderDebug.log(TAG, "x5 writeFile %s ok=%s len=%d", brief(path), ok,
                content == null ? 0 : content.length());
    }

    // ---------------------------------------------------------------- 变量

    @JavascriptInterface
    public String getVar(String name) {
        String value = JSEngine.getInstance().pageVarText(name);
        SpiderDebug.log(TAG, "x5 getVar %s len=%d", name, value == null ? 0 : value.length());
        return value == null ? "" : value;
    }

    @JavascriptInterface
    public void putVar(String name, String value) {
        JSEngine.getInstance().setPageVarText(name, value);
        SpiderDebug.log(TAG, "x5 putVar %s len=%d", name, value == null ? 0 : value.length());
    }

    @JavascriptInterface
    public void clearVar(String name) {
        SpiderDebug.log(TAG, "x5 clearVar %s", name);
        try {
            JSEngine.getInstance().clearVar(name);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "x5 clearVar 失败 name=%s err=%s", name, HikerPageSession.describe(e));
        }
    }

    // ---------------------------------------------------------------- 段式存储（本体 BigTextDO）

    @JavascriptInterface
    public String getItem(String section, String key) {
        return items(section).optString(key, null);
    }

    @JavascriptInterface
    public void setItem(String section, String key, String value) {
        if (TextUtils.isEmpty(section) || TextUtils.isEmpty(key)) return;
        JSONObject object = items(section);
        try {
            object.put(key, value == null ? "" : value);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "x5 setItem 写入失败 section=%s key=%s err=%s", section, key,
                    HikerPageSession.describe(e));
            return;
        }
        saveItems(section, object);
    }

    @JavascriptInterface
    public void removeItem(String section, String key) {
        if (TextUtils.isEmpty(section)) return;
        JSONObject object = items(section);
        if (object.remove(key) == null) return;
        saveItems(section, object);
    }

    @JavascriptInterface
    public String listItems(String section) {
        JSONArray array = new JSONArray();
        Iterator<String> keys = items(section).keys();
        while (keys.hasNext()) array.put(keys.next());
        return array.toString();
    }

    /** 本体把每个段名存成一条 {@code js@<section>} 的 JSON 记录，这里同样存成一条 JSON 串。 */
    private JSONObject items(String section) {
        String raw = prefs().getString("js@" + section, null);
        if (TextUtils.isEmpty(raw)) return new JSONObject();
        try {
            return new JSONObject(raw);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "x5 段式存储解析失败 section=%s，按空表重建 err=%s", section,
                    HikerPageSession.describe(e));
            return new JSONObject();
        }
    }

    private void saveItems(String section, JSONObject object) {
        prefs().edit().putString("js@" + section, object.toString()).apply();
        SpiderDebug.log(TAG, "x5 段式存储写入 section=%s keys=%d", section, object.length());
    }

    private android.content.SharedPreferences prefs() {
        return HikerEnv.app().getSharedPreferences("hiker_x5_items", android.content.Context.MODE_PRIVATE);
    }

    // ---------------------------------------------------------------- 懒规则

    /**
     * 本体 {@code JsBridgeHolder#parseLazy(str, myUrl)}：不含 {@code @lazyRule=} 或不是
     * {@code @lazyRule=.js:} 的一律原样返回；是的话以「{@code MY_URL=当前页地址} + 脚本体」
     * 求值，输入是本页地址（即 {@code split[0]}）。
     */
    @JavascriptInterface
    public String parseLazyRule(String url) {
        if (TextUtils.isEmpty(url) || !url.contains("@lazyRule=")) return url;
        String[] split = url.split("@lazyRule=");
        if (split.length < 2 || !split[1].startsWith(".js:")) return url;
        String js = split[1].replaceFirst("^\\.js:", "");
        try {
            String base = split[0];
            // 本体是 parseLazy(str, wrapper.getMyUrl())：脚本的 input 是 split[0]，
            // 而 MY_URL 是这一层的真实页地址（脚本里常拿 MY_URL 拼站内地址）。
            String myUrl = session == null ? "" : session.currentUrl();
            String result = HikerEngine.lazyRule(js, base, session == null ? null : session.currentRule(), myUrl);
            SpiderDebug.log(TAG, "x5 parseLazyRule base=%s ret=%s", brief(base), brief(result));
            return result == null ? "" : result;
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "x5 parseLazyRule 执行失败 url=%s err=%s", brief(url),
                    HikerPageSession.describe(e));
            return "";
        }
    }

    /** 本体 {@code parseLazyRuleAsync}：暗地里跑同一条解析，把结果当 {@code input} 交给回调。 */
    @JavascriptInterface
    public void parseLazyRuleAsync(String url, String callback) {
        if (TextUtils.isEmpty(callback)) {
            SpiderDebug.log(TAG, "x5 parseLazyRuleAsync 没给回调，忽略 url=%s", brief(url));
            return;
        }
        worker.execute(() -> {
            String result = parseLazyRule(url);
            String script = "(function() { var input = " + JSONObject.quote(result) + "; " + callback + " })();";
            SpiderDebug.log(TAG, "x5 parseLazyRuleAsync 回填 len=%d", result.length());
            eval(script);
        });
    }

    // ---------------------------------------------------------------- 打开

    /**
     * 网页块里点一张图：{@code fy_bridge_app.open(JSON.stringify({rule,title,url,findRule,preRule,pages,extra}))}。
     *
     * <p>本体（{@code JsBridgeHolder.lambda$open$13}）：{@code PageParser.isPageUrl(url)} 走子页面，
     * 否则拿 json 里带的 {@code findRule/preRule/pages/col_type/group} 现场建临时规则开原生详情页。
     * 网页自己拼好的详情规则必须用上——丢掉它就只能按站点配置猜规则，猜不着就是「没有页面内容」。
     */
    @JavascriptInterface
    public void open(String json) {
        if (TextUtils.isEmpty(json)) {
            SpiderDebug.log(TAG, "x5 open 收到空参数，忽略");
            return;
        }
        String url = "";
        String title = "";
        String findRule = "";
        String preRule = "";
        String pages = "";
        String colType = "";
        String group = "";
        String ruleName = "";
        String extra = "";
        JSONObject object = null;
        try {
            object = new JSONObject(json);
            url = object.optString("url");
            title = object.optString("title");
            findRule = object.optString("findRule");
            preRule = object.optString("preRule");
            pages = object.optString("pages");
            colType = object.optString("col_type", object.optString("colType"));
            group = object.optString("group");
            ruleName = object.optString("rule");
            JSONObject extraObject = object.optJSONObject("extra");
            extra = extraObject == null ? "" : extraObject.toString();
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "x5 open 参数不是 JSON，忽略 err=%s", HikerPageSession.describe(e));
            return;
        }
        if (TextUtils.isEmpty(url)) {
            SpiderDebug.log(TAG, "x5 open 没给地址，忽略 title=%s", title);
            return;
        }
        SpiderDebug.log(TAG, "x5 open title=%s url=%s findRuleLen=%d preRuleLen=%d pagesLen=%d col=%s",
                title, brief(url), findRule.length(), preRule.length(), pages.length(), colType);
        final String url0 = url;
        final String title0 = TextUtils.isEmpty(title) ? ruleName : title;
        final String findRule0 = findRule;
        final String preRule0 = preRule;
        final String pages0 = pages;
        final String colType0 = colType;
        final String group0 = group;
        final String extra0 = extra;
        final String ruleName0 = ruleName;
        busy(true);
        worker.execute(() -> {
            JSONObject result;
            try {
                if (session == null) {
                    result = error("源已失效，请返回重进");
                } else if (!TextUtils.isEmpty(findRule0)) {
                    // 网页把详情规则一起送来了：直接按它开详情（本体 new ArticleListRule 的等价物）。
                    result = session.openWithDetailRule(url0, title0, extra0, findRule0, preRule0, pages0,
                            colType0, group0, ruleName0);
                } else {
                    // 没带规则：按地址本身走会话同一条分发（子页面/详情/播放判据都在那边）。
                    result = session.openFromWebBlock(url0, title0);
                }
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "x5 open 分发失败 url=%s err=%s", brief(url0), HikerPageSession.describe(e));
                result = error("这条地址打不开：" + e.getMessage());
            }
            deliver(result);
        });
    }

    /** 本体 {@code toDetailPage(title,url,group,colType,detailFindRule,preRule)}：等价于带 findRule 的 open。 */
    @JavascriptInterface
    public void toDetailPage(String title, String url, String group, String colType, String detailFindRule,
                             String preRule) {
        if (TextUtils.isEmpty(url)) {
            SpiderDebug.log(TAG, "x5 toDetailPage 没给地址，忽略 title=%s", title);
            return;
        }
        SpiderDebug.log(TAG, "x5 toDetailPage title=%s url=%s findRuleLen=%d", title, brief(url),
                detailFindRule == null ? 0 : detailFindRule.length());
        final String url0 = url;
        final String title0 = title;
        final String findRule0 = detailFindRule;
        final String preRule0 = preRule;
        final String colType0 = colType;
        final String group0 = group;
        busy(true);
        worker.execute(() -> {
            JSONObject result;
            try {
                result = session == null ? error("源已失效，请返回重进")
                        : TextUtils.isEmpty(findRule0)
                        ? session.openFromWebBlock(url0, title0)
                        : session.openWithDetailRule(url0, title0, "", findRule0, preRule0, "", colType0, group0, title0);
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "x5 toDetailPage 分发失败 url=%s err=%s", brief(url0),
                        HikerPageSession.describe(e));
                result = error("这条地址打不开：" + e.getMessage());
            }
            deliver(result);
        });
    }

    /** 本体 {@code newPage}：另开一个页面；宿主交内置浏览器。 */
    @JavascriptInterface
    public void newPage(String title, String url) {
        SpiderDebug.log(TAG, "x5 newPage title=%s url=%s", title, brief(url));
        if (TextUtils.isEmpty(url)) return;
        if (host != null) {
            host.onExternal(url);
            return;
        }
        eval("window.HikerView && window.HikerView.openExternal ? window.HikerView.openExternal("
                + JSONObject.quote(url) + ") : 0");
    }

    @JavascriptInterface
    public void back() {
        SpiderDebug.log(TAG, "x5 back");
        eval("window.HikerView && window.HikerView.hostBack ? window.HikerView.hostBack() : 0");
    }

    /** 本体另有 {@code back(boolean)}：参数是「是否跳过历史」，宿主退栈只有一种，同样处理。 */
    @JavascriptInterface
    public void back(boolean ignoreHistory) {
        SpiderDebug.log(TAG, "x5 back ignoreHistory=%s", ignoreHistory);
        eval("window.HikerView && window.HikerView.hostBack ? window.HikerView.hostBack() : 0");
    }

    /**
     * 本体 {@code finishParse(title, url, rule)}：x5 网页嗅探出真实播放地址后交宿主收口。
     * 宿主没有「网页内嗅探」那一层（嗅探在原生播放链路上做），这里留痕并说明没接。
     */
    @JavascriptInterface
    public void finishParse(String title, String url, String rule) {
        SpiderDebug.log(TAG, "x5 finishParse 宿主无网页嗅探层，忽略 title=%s url=%s ruleLen=%d", title, brief(url),
                rule == null ? 0 : rule.length());
    }

    // ---------------------------------------------------------------- 刷新与状态

    /** 轮播里「换一张就重算这一页」：与列表里 refreshPage 同义。 */
    @JavascriptInterface
    public void refreshPage(boolean reload) {
        SpiderDebug.log(TAG, "x5 refreshPage reload=%s", reload);
        eval("window.HikerView && window.HikerView.refresh ? window.HikerView.refresh() : 0");
    }

    /** 轮播按实际图片算出块高后回报 {@code "list&&292"}：页面只重定这一块的高度。 */
    @JavascriptInterface
    public void refreshX5Desc(String desc) {
        SpiderDebug.log(TAG, "x5 refreshX5Desc %s", desc);
        eval("window.HikerView && window.HikerView.x5Resize ? window.HikerView.x5Resize("
                + JSONObject.quote(desc == null ? "" : desc) + ") : 0");
    }

    @JavascriptInterface
    public void showLoading(String text) {
        SpiderDebug.log(TAG, "x5 showLoading %s", text);
        busy(true);
    }

    @JavascriptInterface
    public void hideLoading() {
        SpiderDebug.log(TAG, "x5 hideLoading");
        busy(false);
    }

    // ---------------------------------------------------------------- 环境

    /** 本体 {@code isPc}：当前 UA 是不是「PC 桌面」那一档。theme.js 在 eval 阶段就会调它。 */
    @JavascriptInterface
    public String isPc() {
        boolean pc = false;
        try {
            WebView view = web;
            String ua = view == null ? null : view.getSettings().getUserAgentString();
            pc = UAEnum.PC.getContent().equals(ua);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "x5 isPc 取 UA 失败 err=%s", HikerPageSession.describe(e));
        }
        return String.valueOf(pc);
    }

    @JavascriptInterface
    public String getUa() {
        try {
            WebView view = web;
            String ua = view == null ? null : view.getSettings().getUserAgentString();
            return ua == null ? "" : ua;
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "x5 getUa 失败 err=%s", HikerPageSession.describe(e));
            return "";
        }
    }

    /**
     * 本体 {@code getCookie}：只允许取当前页同域的 cookie（跨域返回 {@code error:...}）。
     * 网页块是 {@code file://} 或 {@code data:} 文档，页地址取自会话当前层。
     */
    @JavascriptInterface
    public String getCookie(String url) {
        try {
            String page = session == null ? "" : session.currentUrl();
            String target = TextUtils.isEmpty(url) ? page : url;
            if (TextUtils.isEmpty(target)) return "";
            if (!TextUtils.isEmpty(page) && !sameDomain(page, target)) {
                return "error:cannot get cookie from another domain";
            }
            String cookie = CookieManager.getInstance().getCookie(target);
            SpiderDebug.log(TAG, "x5 getCookie %s len=%d", brief(target), cookie == null ? 0 : cookie.length());
            return cookie == null ? "" : cookie;
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "x5 getCookie 失败 url=%s err=%s", brief(url), HikerPageSession.describe(e));
            return "error:" + e.getMessage();
        }
    }

    /** 本体 {@code getUrls}：本窗口嗅探到的视频地址；宿主没有嗅探层，按空列表。 */
    @JavascriptInterface
    public String getUrls() {
        SpiderDebug.log(TAG, "x5 getUrls（宿主无嗅探层，按空列表）");
        return "[]";
    }

    /** 本体 {@code getRequestHeaders0}：当前页的请求头；宿主不另存请求头，按空表。 */
    @JavascriptInterface
    public String getRequestHeaders0() {
        SpiderDebug.log(TAG, "x5 getRequestHeaders0（宿主不另存请求头，按空表）");
        return "{}";
    }

    @JavascriptInterface
    public String parseDomForHtml(String html, String rule) {
        try {
            return JSEngine.getInstance().parseDomForHtml(html, rule);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "x5 parseDomForHtml 失败 err=%s", HikerPageSession.describe(e));
            return "";
        }
    }

    @JavascriptInterface
    public String parseDomForArray(String html, String rule) {
        try {
            return JSEngine.getInstance().parseDomForArray(html, rule);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "x5 parseDomForArray 失败 err=%s", HikerPageSession.describe(e));
            return "[]";
        }
    }

    @JavascriptInterface
    public String base64Encode(String text) {
        try {
            return JSEngine.getInstance().base64Encode(text);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "x5 base64Encode 失败 err=%s", HikerPageSession.describe(e));
            return "";
        }
    }

    @JavascriptInterface
    public String base64Decode(String text) {
        try {
            return JSEngine.getInstance().base64Decode(text);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "x5 base64Decode 失败 err=%s", HikerPageSession.describe(e));
            return "";
        }
    }

    @JavascriptInterface
    public String md5(String text) {
        try {
            return JSEngine.getInstance().md5(text);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "x5 md5 失败 err=%s", HikerPageSession.describe(e));
            return "";
        }
    }

    @JavascriptInterface
    public void copy(String text) {
        try {
            android.content.ClipboardManager manager = (android.content.ClipboardManager)
                    HikerEnv.app().getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            manager.setPrimaryClip(android.content.ClipData.newPlainText("", text == null ? "" : text));
            SpiderDebug.log(TAG, "x5 copy len=%d", text == null ? 0 : text.length());
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "x5 copy 失败 err=%s", HikerPageSession.describe(e));
        }
    }

    @JavascriptInterface
    public void toast(String text) {
        if (TextUtils.isEmpty(text)) return;
        SpiderDebug.log(TAG, "x5 toast %s", text);
        if (host != null) host.onToast(text);
    }

    @JavascriptInterface
    public void log(String message) {
        if (TextUtils.isEmpty(message)) return;
        SpiderDebug.log(TAG, "x5 log %s", message.length() > 2000 ? message.substring(0, 2000) : message);
    }

    // ---------------------------------------------------------------- 浏览器外壳特性（中性默认）

    /*
     * 下面这些在本体属于「浏览器外壳」：广告拦截条、网站图标收藏、referer 策略、双击/长按复制拦截、
     * 页面菜单命令、m3u8 广告标记。它们不影响页面能不能渲染、能不能点、能不能切，宿主也没有那一层 UI，
     * 所以按本体「未开启该功能时」的默认值返回，并留痕，不假装实现。
     */

    /** 本体：返回 "1" 表示这个域名禁止复制。宿主不禁用复制，一律 "0"。 */
    @JavascriptInterface
    public String blockCopy(String url) {
        return "0";
    }

    /** 本体 {@code storeFaviconUrl(icon)}：把网站图标记到收藏夹，宿主没有收藏夹，只留痕。 */
    @JavascriptInterface
    public void storeFaviconUrl(String icon) {
        SpiderDebug.log(TAG, "x5 storeFaviconUrl 无收藏夹，忽略 icon=%s", brief(icon));
    }

    @JavascriptInterface
    public void storeRefererPolicy(String url) {
        SpiderDebug.log(TAG, "x5 storeRefererPolicy 无 referer 策略层，忽略 url=%s", brief(url));
    }

    @JavascriptInterface
    public void setCode(String code) {
        SpiderDebug.log(TAG, "x5 setCode 无脚本库，忽略 len=%d", code == null ? 0 : code.length());
    }

    /**
     * 本体 {@code blockUrl(from, to)}：同二级域名或参数为空时返回空串（不拦），
     * 否则按「域名拦截」设置返回 {@code "yes"}（拦）/ {@code "ask"}（问用户）。
     * 宿主没有域名拦截设置，一律返回空串＝不拦，对应本体「该域名没配拦截」的行为。
     */
    @JavascriptInterface
    public String blockUrl(String from, String to) {
        return "";
    }

    @JavascriptInterface
    public void setImgUrls(String json) {
        SpiderDebug.log(TAG, "x5 setImgUrls 无图片嗅探层，忽略 len=%d", json == null ? 0 : json.length());
    }

    /** 本体 {@code setImgHref(json)}：图片嗅探结果回填，宿主没有嗅探层，只留痕。 */
    @JavascriptInterface
    public void setImgHref(String json) {
        SpiderDebug.log(TAG, "x5 setImgHref 无图片嗅探层，忽略 len=%d", json == null ? 0 : json.length());
    }

    @JavascriptInterface
    public void setAdBlock(String html, String rule) {
        SpiderDebug.log(TAG, "x5 setAdBlock 无广告拦截层，忽略 html=%d rule=%d",
                html == null ? 0 : html.length(), rule == null ? 0 : rule.length());
    }

    @JavascriptInterface
    public void saveAdBlockRule(String rule) {
        SpiderDebug.log(TAG, "x5 saveAdBlockRule 无广告拦截层，忽略 len=%d", rule == null ? 0 : rule.length());
    }

    @JavascriptInterface
    public void importRule(String json) {
        SpiderDebug.log(TAG, "x5 importRule 无规则导入通道，忽略 len=%d", json == null ? 0 : json.length());
    }

    @JavascriptInterface
    public void registerMenuCommand(String id, String name, String code) {
        SpiderDebug.log(TAG, "x5 registerMenuCommand 无页面菜单，忽略 id=%s name=%s", id, name);
    }

    @JavascriptInterface
    public void unregisterMenuCommand(String id, String name) {
        SpiderDebug.log(TAG, "x5 unregisterMenuCommand 无页面菜单，忽略 id=%s", id);
    }

    @JavascriptInterface
    public String getNetworkRecords() {
        SpiderDebug.log(TAG, "x5 getNetworkRecords 无网络记录层，按空列表");
        return "[]";
    }

    // ---------------------------------------------------------------- 内部

    /**
     * 结果落回页面或宿主。
     *
     * <p>播放包 / 正文 / 退出这几种是宿主的动作（页面只认「摆位」用的 state，拿到播放地址也不会播），
     * 其余（整页 state、toast、error、external）交给页面同一套渲染。
     */
    private void deliver(JSONObject result) {
        JSONObject object = result == null ? new JSONObject() : result;
        if (host != null && object.optBoolean("ok") && object.optBoolean("read")) {
            host.onRead(object);
            busy(false);
            return;
        }
        String vod = object.optString("vod");
        if (host != null && object.optBoolean("ok") && !TextUtils.isEmpty(vod)) {
            host.onPlayVod(vod, object.optString("name"), object.optString("pic"),
                    object.optString("episodeUrl", object.optString("episode")));
            busy(false);
            return;
        }
        String url = object.optString("url");
        if (host != null && object.optBoolean("ok") && !TextUtils.isEmpty(url)) {
            host.onPlay(url, object.optJSONObject("header"), object.optString("name"));
            busy(false);
            return;
        }
        eval("window.HikerView && window.HikerView.applyState ? window.HikerView.applyState(" + object + ") : 0");
    }

    /** 页面转圈：与规则自己那次重算共用同一套居中 loading（见 HikerView.hostBusy）。 */
    private void busy(boolean on) {
        eval("window.HikerView && window.HikerView.hostBusy ? window.HikerView.hostBusy(" + on + ") : 0");
    }

    private void eval(String script) {
        WebView view = web;
        if (view == null || destroyed) return;
        view.post(() -> {
            try {
                view.evaluateJavascript(script, null);
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "x5 页面脚本执行失败 err=%s", HikerPageSession.describe(e));
            }
        });
    }

    private static boolean sameDomain(String a, String b) {
        String hostA = hostOf(a);
        String hostB = hostOf(b);
        return !TextUtils.isEmpty(hostA) && hostA.equals(hostB);
    }

    private static String hostOf(String url) {
        try {
            java.net.URI uri = java.net.URI.create(url);
            return uri.getHost() == null ? "" : uri.getHost();
        } catch (Throwable e) {
            return "";
        }
    }

    private static String escape(String text) {
        return text == null ? "" : text.replace("\\", "\\\\").replace("'", "\\'");
    }

    private static JSONObject error(String message) {
        JSONObject object = new JSONObject();
        try {
            object.put("error", message == null ? "" : message);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "x5 错误字段写入失败 msg=%s err=%s", message, HikerPageSession.describe(e));
        }
        return object;
    }

    private static String brief(String text) {
        if (text == null) return "";
        return text.length() > 160 ? text.substring(0, 160) + "…(" + text.length() + ")" : text;
    }
}
