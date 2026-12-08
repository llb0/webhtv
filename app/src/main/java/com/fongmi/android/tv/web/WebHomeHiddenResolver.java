package com.fongmi.android.tv.web;

import android.app.Activity;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.ViewGroup;
import android.webkit.ValueCallback;
import android.webkit.WebView;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Site;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Json;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 无界面的 WebHome 解析实例。
 *
 * 进程重启后，网页里的 __fmWebHomeInlineResolver 随进程消失，之前只能标记 needsParse
 * 交给系统嗅探兜底。其实站点脚本、扩展都还在，缺的只是一个「加载网页的 WebView」：
 * 这里在播放器 Activity 上挂一个 1x1 的隐藏 WebView，复用 HomeWebController 的完整解析链路
 * （A/A2 HTML 抓取 -> 真实加载 -> 停播），拿到的直链和网页里点剧集是同一套结果。
 */
public final class WebHomeHiddenResolver {

    private static final Object LOCK = new Object();
    // 不同剧集页却嗅到同一个地址时，说明拿到的是入口/广告/上一页残留；
    // 此时回退 App 原有的 A/A2 解析做一次纠偏。
    private static volatile String lastEarlyMedia = "";
    private static volatile String lastEarlyPage = "";
    // 只在冷启动链路用，同一时间只允许一个隐藏实例，避免多个 WebView 抢音频焦点
    private static volatile boolean running;

    private static Activity usableActivity() {
        Activity activity = App.activity();
        return activity != null ? activity : App.anyActivity();
    }

    private static final class Waiter implements HomeWebController.Listener {

        private final CountDownLatch latch = new CountDownLatch(1);
        private volatile boolean failed;

        @Override
        public void onWebLoading() {
        }

        @Override
        public void onWebReady() {
            latch.countDown();
        }

        @Override
        public void onWebError() {
            failed = true;
            latch.countDown();
        }

        boolean await(long timeout, TimeUnit unit) {
            try {
                return latch.await(timeout, unit) && !failed;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    private enum Mode { SNIFF, EPISODE, CLICK, PAGE }

    /**
     * App 点某一集时使用的 A/A2 解析链路，必须保持原样，不能被网页端改动影响。
     */
    public static JsonObject resolve(JsonObject payload) {
        return run(payload, Mode.EPISODE);
    }

    /**
     * 网页端点了具体剧集：把该集播放页交给隐藏 WebHome，
     * 用同一套内置嗅探脚本 items() 嗅媒体，不再走 A/A2 解析。
     */
    public static JsonObject resolveClick(JsonObject payload) {
        return run(payload, Mode.CLICK);
    }

    /**
     * 网页端“嗅探”按钮：只认内置嗅探脚本 items() 里的非广告 m3u8。
     * items() 已经执行了同一套 Java+JS 规则：广告追踪、短时长、体积兜底等；
     * 这里不再用 Java 正则或原生命中另造一套兜底。
     */
    public static JsonObject resolvePage(JsonObject payload) {
        return run(payload, Mode.SNIFF);
    }

    /**
     * 网页端代理页抓取失败时，用同一个隐藏 WebHome 渲染目标页并取回 DOM 源码。
     * 只做页面展示，不嗅探媒体、不打包剧集。
     */
    public static JsonObject resolveHtml(JsonObject payload) {
        return run(payload, Mode.PAGE);
    }

    private static JsonObject run(JsonObject payload, Mode mode) {
        synchronized (LOCK) {
            if (running) return null;
            running = true;
        }
        long start = System.currentTimeMillis();
        HomeWebController controller = null;
        try {
            Activity activity = usableActivity();
            String siteKey = Json.safeString(payload, "siteKey");
            Site selected = TextUtils.isEmpty(siteKey) ? VodConfig.get().getHome() : VodConfig.get().getSite(siteKey);
            if (selected == null) selected = VodConfig.get().getHome();
            final Site site = selected;
            String pageUrl = first(Json.safeString(payload, "pageUrl"), Json.safeString(payload, "href"), Json.safeString(payload, "url"));
            if (activity == null || site == null || !site.hasHomePage() || pageUrl.isEmpty()) {
                SpiderDebug.log("webhome-inline", "hidden resolve skip activity=%s site=%s page=%s", activity != null, site == null ? "" : site.getKey(), pageUrl);
                return null;
            }
            final boolean onlyM3u8 = payload == null || !payload.has("onlyM3u8")
                    || payload.get("onlyM3u8").getAsBoolean();
            final Waiter waiter = new Waiter();
            CompletableFuture<HomeWebController> setup = new CompletableFuture<>();
            App.post(() -> {
                try {
                    WebView webView = new WebView(activity);
                    HomeWebController created = new HomeWebController(activity, webView, waiter);
                    webView.setFocusable(false);
                    webView.setFocusableInTouchMode(false);
                    addHiddenWebView(activity, webView);
                    if (!created.loadHidden(site, pageUrl, onlyM3u8)) throw new IllegalStateException("hidden load rejected");
                    setup.complete(created);
                } catch (Throwable e) {
                    setup.completeExceptionally(e);
                }
            });
            controller = setup.get(10, TimeUnit.SECONDS);
            SpiderDebug.log("webhome-inline", "hidden resolve start mode=%s site=%s page=%s", mode, site.getKey(), pageUrl);
            // 只限 m3u8 时不等页面 render 完成：WebView 一开始加载就轮询内置 items()，
            // 嗅到 m3u8 立即返回，网页端不用再等整套 DOM/封面/剧集打包。
            if (onlyM3u8 && (mode == Mode.SNIFF || mode == Mode.CLICK)) {
                JsonObject early = new JsonObject();
                // 隐藏实例先加载站点入口/首页，再跳到目标页；必须先等目标页接管，
                // 否则轮询会拿到首页里那条公共 m3u8，所有剧集都变成同一个地址。
                awaitTargetPage(controller, pageUrl, site.getHomePage(), 8_000L);
                String earlyPage = controller.getCurrentUrl();
                if (TextUtils.isEmpty(earlyPage)) earlyPage = pageUrl;
                early.addProperty("pageUrl", earlyPage);
                JsonObject item = awaitMediaItem(controller, earlyPage, 12_000L);
                String media = Json.safeString(item, "url");
                if (!TextUtils.isEmpty(media) && media.equals(lastEarlyMedia) && !TextUtils.equals(pageUrl, lastEarlyPage)) {
                    try {
                        JsonObject corrected = controller.resolveEpisode(payload == null ? new JsonObject() : payload.deepCopy());
                        String correctedUrl = corrected == null ? "" : Json.safeString(corrected, "url");
                        if (!TextUtils.isEmpty(correctedUrl) && isM3u8Url(correctedUrl)) {
                            SpiderDebug.log("webhome-inline", "hidden early duplicate media -> A/A2 page=%s old=%s new=%s",
                                    shortUrl(pageUrl), shortUrl(media), shortUrl(correctedUrl));
                            item = corrected;
                            media = correctedUrl;
                        }
                    } catch (Throwable e) {
                        SpiderDebug.log("webhome-inline", "hidden early duplicate fallback failed: %s", e.getMessage());
                    }
                }
                if (!TextUtils.isEmpty(media) && isM3u8Url(media)) {
                    lastEarlyMedia = media;
                    lastEarlyPage = pageUrl;
                }
                if (!TextUtils.isEmpty(media) && isM3u8Url(media)) {
                    if (item.has("headers") && item.get("headers").isJsonObject()) early.add("headers", item.get("headers"));
                    early.addProperty("url", media);
                    String itemTitle = Json.safeString(item, "title");
                    if (!TextUtils.isEmpty(itemTitle)) early.addProperty("title", itemTitle);
                }
                SpiderDebug.log("webhome-inline", "hidden early item page=%s url=%s earlyPage=%s",
                        Json.safeString(item, "page"), shortUrl(media), shortUrl(earlyPage));
                if (mode == Mode.SNIFF) early.addProperty("sniffed", true);
                SpiderDebug.log("webhome-inline", "hidden early cost=%sms onlyM3u8=1 media=%s",
                        System.currentTimeMillis() - start, Json.safeString(early, "url"));
                return early;
            }
            if (!waiter.await(15, TimeUnit.SECONDS)) {
                SpiderDebug.log("webhome-inline", "hidden resolve not ready cost=%sms", System.currentTimeMillis() - start);
                return null;
            }
            awaitTargetPage(controller, pageUrl, site.getHomePage(), 10_000L);
            Thread.sleep(700L);
            JsonObject result = new JsonObject();
            String current = controller.getCurrentUrl();
            if (TextUtils.isEmpty(current)) current = pageUrl;
            result.addProperty("pageUrl", current);
            String title = evaluateString(controller, "document.title");
            if (!TextUtils.isEmpty(title)) result.addProperty("title", title);
            String cover = evaluateString(controller, PAGE_COVER_SCRIPT);
            if (!TextUtils.isEmpty(cover)) result.addProperty("cover", cover);

            if (mode == Mode.PAGE) {
                String html = evaluateString(controller, PAGE_HTML_SCRIPT);
                if (!TextUtils.isEmpty(html)) result.addProperty("html", html);
                SpiderDebug.log("webhome-inline", "hidden page cost=%sms bytes=%s page=%s",
                        System.currentTimeMillis() - start, html.length(), Json.safeString(result, "pageUrl"));
                return result;
            }

            if (mode == Mode.SNIFF) {
                // 与 App WebHome 的自动播放同一口径：倒序取当前页最新的一条媒体（优先 m3u8）。
                // 轮询只等待内置脚本 items() 自己产出结果，绝不读取原生命中做兜底。
                JsonObject item = awaitMediaItem(controller, current, 12_000L);
                String media = Json.safeString(item, "url");
                if (TextUtils.isEmpty(media)) {
                    SpiderDebug.log("webhome-inline", "hidden sniff no media cost=%sms", System.currentTimeMillis() - start);
                    result.addProperty("sniffed", true);
                    return result;
                }
                if (item.has("headers") && item.get("headers").isJsonObject()) {
                    result.add("headers", item.get("headers"));
                }
                result.addProperty("url", media);
                String itemTitle = Json.safeString(item, "title");
                if (!TextUtils.isEmpty(itemTitle)) result.addProperty("title", itemTitle);
                String pic = first(Json.safeString(item, "pic"), Json.safeString(item, "cover"), Json.safeString(item, "image"));
                if (!TextUtils.isEmpty(pic)) result.addProperty("cover", pic);
                result.addProperty("sniffed", true);
                // 嗅到媒体后立即按内置脚本的 packFromPages 打包剧集；
                // 有当前媒体就把它挂到当前集，其他集只留页面链接。
                JsonObject pack = evaluatePack(controller, media);
                applyPack(result, pack, media, true);
                SpiderDebug.log("webhome-inline", "hidden sniff ok cost=%sms media=%s episodes=%s",
                        System.currentTimeMillis() - start, media, episodesCount(result));
                return result;
            }

            if (mode == Mode.EPISODE) {
                // App WebHome 原有 A/A2 解析，结果同样只认 m3u8；网页端不再走这条。
                try {
                    JsonObject object = controller.resolveEpisode(payload == null ? new JsonObject() : payload.deepCopy());
                    if (object != null) {
                        for (Map.Entry<String, com.google.gson.JsonElement> entry : object.entrySet()) {
                            result.add(entry.getKey(), entry.getValue());
                        }
                    }
                    String media = Json.safeString(result, "url");
                    if (!isM3u8Url(media)) {
                        result.remove("url");
                        result.remove("headers");
                        result.remove("format");
                    }
                    SpiderDebug.log("webhome-inline", "hidden episode cost=%sms url=%s",
                            System.currentTimeMillis() - start, Json.safeString(result, "url"));
                } catch (Throwable e) {
                    SpiderDebug.log("webhome-inline", "hidden episode failed cost=%sms error=%s",
                            System.currentTimeMillis() - start, e.getMessage());
                }
                return result;
            }

            // 网页端点具体剧集：和 /sniff 一样加载该集播放页，
            // 取内置 scripts items() 里的媒体（优先 m3u8），不再等 A/A2。
            JsonObject item = awaitMediaItem(controller, current, 12_000L);
            String media = Json.safeString(item, "url");
            if (!TextUtils.isEmpty(media)) {
                if (item.has("headers") && item.get("headers").isJsonObject()) result.add("headers", item.get("headers"));
                result.addProperty("url", media);
                String itemTitle = Json.safeString(item, "title");
                if (!TextUtils.isEmpty(itemTitle)) result.addProperty("title", itemTitle);
            }
            SpiderDebug.log("webhome-inline", "hidden click cost=%sms url=%s",
                    System.currentTimeMillis() - start, Json.safeString(result, "url"));
            return result;
        } catch (Throwable e) {
            SpiderDebug.log("webhome-inline", "hidden resolve failed cost=%sms error=%s", System.currentTimeMillis() - start, e.getMessage());
            return null;
        } finally {
            if (controller != null) {
                HomeWebController target = controller;
                App.post(target::destroyHidden);
            }
            running = false;
        }
    }

    /**
     * 内置 items() 里取最新的一条媒体。优先最新 m3u8；页面只有直链/MP4 时也返回，
     * 是否只限 m3u8 由网页端开关决定，后端不再把非 m3u8 直接丢掉。
     */
    private static JsonObject awaitMediaItem(HomeWebController controller, String page, long timeout) {
        long deadline = System.currentTimeMillis() + timeout;
        while (System.currentTimeMillis() < deadline) {
            JsonArray items = evaluateItems(controller);
            if (items != null) {
                JsonObject direct = null;
                // App autoPlayFromList 的顺序：倒序，最新嗅到的优先；m3u8 优先。
                for (int i = items.size() - 1; i >= 0; i--) {
                    if (!items.get(i).isJsonObject()) continue;
                    JsonObject item = items.get(i).getAsJsonObject();
                    String url = Json.safeString(item, "url");
                    if (TextUtils.isEmpty(url) || !(url.startsWith("http://") || url.startsWith("https://"))) continue;
                    String type = Json.safeString(item, "type");
                    if (!TextUtils.isEmpty(type) && !"video".equals(type) && !"music".equals(type)) continue;
                    String itemPage = Json.safeString(item, "page");
                    // 有明确 page 时只接受同一页或未标 page 的条目；不能把入口页/首页
                    // 已经嗅到的 m3u8 当成目标剧集的媒体，否则每一集都会拿到同一个地址。
                    if (!TextUtils.isEmpty(page) && !TextUtils.isEmpty(itemPage) && !TextUtils.equals(itemPage, page)) continue;
                    if (!TextUtils.isEmpty(page) && TextUtils.isEmpty(itemPage)) continue;
                    if (isM3u8Url(url)) return item;
                    if (direct == null) direct = item;
                }
                if (direct != null) return direct;
            }
            try { Thread.sleep(500L); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        return null;
    }

    private static JsonArray evaluateItems(HomeWebController controller) {
        String raw = evaluateRaw(controller, "(function(){try{var s=window.__fmWebHomeSniffer;"
                + "if(!s||typeof s.items!=='function')return '[]';"
                + "var a=s.items();if(!a)return '[]';"
                + "if(!Array.isArray(a))a=(a.items&&Array.isArray(a.items))?a.items:[a];"
                + "return JSON.stringify(a);}catch(e){return '[]';}})()");
        if (TextUtils.isEmpty(raw)) return null;
        try {
            JsonElement parsed = JsonParser.parseString(raw);
            if (parsed.isJsonPrimitive() && parsed.getAsJsonPrimitive().isString()) {
                parsed = JsonParser.parseString(parsed.getAsString());
            }
            return parsed != null && parsed.isJsonArray() ? parsed.getAsJsonArray() : null;
        } catch (Throwable e) {
            SpiderDebug.log("webhome-inline", "evaluate items failed: %s", e.getMessage());
            return null;
        }
    }

    /** 内置脚本自己的剧集打包结果；空媒体时传空串。 */
    private static JsonObject evaluatePack(HomeWebController controller, String mediaUrl) {
        String arg = new JsonPrimitive(mediaUrl == null ? "" : mediaUrl).toString();
        String raw = evaluateRaw(controller, "(function(){try{var s=window.__fmWebHomeSniffer;"
                + "if(!s||typeof s.epPack!=='function')return 'null';"
                + "var p=s.epPack(" + arg + ");return JSON.stringify(p||null);}catch(e){return 'null';}})()");
        if (TextUtils.isEmpty(raw) || "null".equals(raw)) return null;
        try {
            JsonElement parsed = JsonParser.parseString(raw);
            if (parsed.isJsonPrimitive() && parsed.getAsJsonPrimitive().isString()) {
                parsed = JsonParser.parseString(parsed.getAsString());
            }
            return parsed != null && parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (Throwable e) {
            SpiderDebug.log("webhome-inline", "evaluate pack failed: %s", e.getMessage());
            return null;
        }
    }

    private static void applyPack(JsonObject result, JsonObject pack, String media, boolean attachCurrent) {
        if (pack == null) return;
        JsonArray episodes = pack.has("episodes") && pack.get("episodes").isJsonArray()
                ? pack.getAsJsonArray("episodes") : null;
        if (episodes != null && episodes.size() > 0) {
            if (attachCurrent && !TextUtils.isEmpty(media)) {
                for (int i = 0; i < episodes.size(); i++) {
                    if (!episodes.get(i).isJsonObject()) continue;
                    JsonObject ep = episodes.get(i).getAsJsonObject();
                    String pageUrl = Json.safeString(ep, "pageUrl");
                    String current = Json.safeString(result, "pageUrl");
                    if (TextUtils.equals(pageUrl, current) || (TextUtils.isEmpty(pageUrl) && i == 0)) {
                        ep.addProperty("mediaUrl", media);
                        break;
                    }
                }
            }
            result.add("episodes", episodes);
        }
        if (attachCurrent && (!result.has("episodes") || result.getAsJsonArray("episodes").size() == 0)
                && !TextUtils.isEmpty(media)) {
            // 内置脚本分不出剧集时，仅把当前这一条 m3u8 作为当前线路返回。
            JsonArray one = new JsonArray();
            JsonObject ep = new JsonObject();
            ep.addProperty("flag", "线路1");
            ep.addProperty("name", "当前线路");
            ep.addProperty("pageUrl", Json.safeString(result, "pageUrl"));
            ep.addProperty("mediaUrl", media);
            one.add(ep);
            result.add("episodes", one);
        }
    }

    private static int episodesCount(JsonObject result) {
        if (result == null || !result.has("episodes") || !result.get("episodes").isJsonArray()) return 0;
        return result.getAsJsonArray("episodes").size();
    }

    private static boolean isM3u8Url(String url) {
        return !TextUtils.isEmpty(url) && url.matches("(?i).*\\.m3u8([?#].*)?$");
    }

    private static String evaluateRaw(HomeWebController controller, String script) {
        if (controller == null) return "";
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<String> value = new AtomicReference<>("");
        controller.evaluate(script, raw -> {
            try { value.set(raw == null ? "" : raw); } finally { latch.countDown(); }
        });
        try {
            if (!latch.await(3, TimeUnit.SECONDS)) return "";
            return value.get();
        } catch (Throwable e) {
            SpiderDebug.log("webhome-inline", "evaluate raw failed: %s", e.getMessage());
            return "";
        }
    }

    /** 隐藏页渲染完成后的完整 DOM，仅用于代理页抓取失败时的展示兜底。 */
    private static final String PAGE_HTML_SCRIPT = "(function(){try{return document.documentElement?document.documentElement.outerHTML:'';}catch(e){return '';}})()";

    /** 页面封面：优先 og:image，其次 image_src / 海报图。 */
    private static final String PAGE_COVER_SCRIPT = "(function(){try{"
            + "var m=document.querySelector('meta[property=\"og:image\"]')||"
            + "document.querySelector('meta[name=\"og:image\"]')||"
            + "document.querySelector('meta[itemprop=\"image\"]');"
            + "if(m&&(m.content||m.value))return m.content||m.value;"
            + "var l=document.querySelector('link[rel=\"image_src\"]');"
            + "if(l&&l.href)return l.href;"
            + "var i=document.querySelector('img.cover,img.poster');"
            + "if(i)return i.currentSrc||i.src||i.getAttribute('data-src')||'';"
            + "return '';}catch(e){return '';}})()";

    private static String evaluateString(HomeWebController controller, String script) {
        if (controller == null) return "";
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<String> value = new AtomicReference<>("");
        controller.evaluate(script, raw -> {
            try {
                value.set(raw == null ? "" : raw);
            } finally {
                latch.countDown();
            }
        });
        try {
            if (!latch.await(3, TimeUnit.SECONDS)) return "";
            String raw = value.get();
            if (TextUtils.isEmpty(raw) || "null".equals(raw)) return "";
            // evaluateJavascript 返回 JSON 字符串字面量；document.title 等纯字符串需要去引号。
            if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
                return JsonParser.parseString(raw).getAsString();
            }
            return raw;
        } catch (Throwable e) {
            SpiderDebug.log("webhome-inline", "evaluate string failed: %s", e.getMessage());
            return "";
        }
    }

    /** 取当前隐藏 WebView 的 outerHTML；失败或超时返回空串。 */
    private static String captureHtml(HomeWebController controller) {
        if (controller == null) return "";
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<String> html = new AtomicReference<>("");
        controller.evaluate(WebHomeHeadlessCapture.outerHtmlScript(), value -> {
            try {
                if (value == null || value.equals("null")) html.set("");
                else html.set(JsonParser.parseString(value).getAsString());
            } catch (Throwable e) {
                html.set("");
            } finally {
                latch.countDown();
            }
        });
        try {
            if (!latch.await(12, TimeUnit.SECONDS)) return "";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        }
        return html.get();
    }

    public static Page capture(String siteKey) {
        Site site = TextUtils.isEmpty(siteKey) ? VodConfig.get().getHome() : VodConfig.get().getSite(siteKey);
        return capture(site);
    }

    /**
     * 加载 WebHome 首页并在广告过滤扩展执行完后抓取 DOM 源码。
     * 返回的 html 已经过站点脚本和内置过滤脚本处理，适合作为临时页面展示。
     *
     * <p>必须在后台线程调用。返回 null 表示页面加载/抓取失败。
     */
    public static Page capture(Site site) {
        return capture(site, site == null ? null : site.getHomePage());
    }

    public static Page capture(Site site, String targetUrl) {
        synchronized (LOCK) {
            if (running) return null;
            running = true;
        }
        long start = System.currentTimeMillis();
        HomeWebController controller = null;
        try {
            // 抓临时页只用前台 Activity；App 退到后台时 anyActivity 仍可能是 paused 的界面，
            // 挂在 paused Activity 上的 WebView 会跟着冻结，所以后台一律走无窗口抓页。
            Activity activity = App.activity();
            if (site == null || !site.hasHomePage()) {
                SpiderDebug.log("webhome-page", "capture skip site=%s", site == null ? "" : site.getKey());
                return null;
            }
            final String pageUrl = TextUtils.isEmpty(targetUrl) ? site.getHomePage() : targetUrl;
            if (activity == null) {
                SpiderDebug.log("webhome-page", "no activity, use headless site=%s page=%s", site.getKey(), pageUrl);
                return WebHomeHeadlessCapture.capture(site, pageUrl);
            }
            final Waiter waiter = new Waiter();
            CompletableFuture<HomeWebController> setup = new CompletableFuture<>();
            App.post(() -> {
                try {
                    WebView webView = new WebView(activity);
                    HomeWebController created = new HomeWebController(activity, webView, waiter);
                    webView.setFocusable(false);
                    webView.setFocusableInTouchMode(false);
                    addHiddenWebView(activity, webView);
                    if (!created.loadHidden(site, pageUrl, false)) throw new IllegalStateException("hidden load rejected");
                    setup.complete(created);
                } catch (Throwable e) {
                    setup.completeExceptionally(e);
                }
            });
            controller = setup.get(10, TimeUnit.SECONDS);
            if (!waiter.await(20, TimeUnit.SECONDS)) {
                SpiderDebug.log("webhome-page", "capture not ready cost=%sms site=%s url=%s",
                        System.currentTimeMillis() - start, site.getKey(), pageUrl);
                return null;
            }
            // loadHidden 先加载站点首页再跳到目标页；首页的 onWebReady 可能先到，必须等真正目标页再抓。
            awaitTargetPage(controller, pageUrl, site.getHomePage(), 10_000L);
            // 给 document-idle 扩展和页面自己的首屏请求留出时间；再滚到底触发懒加载图片。
            Thread.sleep(900L);
            controller.evaluate(WebHomeHeadlessCapture.scrollScript(), null);
            Thread.sleep(1_200L);
            final CountDownLatch htmlLatch = new CountDownLatch(1);
            final AtomicReference<String> htmlRef = new AtomicReference<>("");
            controller.evaluate(WebHomeHeadlessCapture.outerHtmlScript(),
                    new ValueCallback<String>() {
                        @Override
                        public void onReceiveValue(String value) {
                            try {
                                if (value == null || value.equals("null")) htmlRef.set("");
                                else htmlRef.set(JsonParser.parseString(value).getAsString());
                            } catch (Throwable e) {
                                htmlRef.set("");
                            } finally {
                                htmlLatch.countDown();
                            }
                        }
                    });
            if (!htmlLatch.await(15, TimeUnit.SECONDS)) return null;
            String html = htmlRef.get();
            if (TextUtils.isEmpty(html)) return null;
            String current = controller.getCurrentUrl();
            if (TextUtils.isEmpty(current) || !current.startsWith("http")) current = pageUrl;
            SpiderDebug.log("webhome-page", "capture ok cost=%sms site=%s bytes=%s url=%s",
                    System.currentTimeMillis() - start, site.getKey(), html.length(), current);
            Page page = new Page(html, current);
            String next = WebHomeLanding.nextPage(html, current);
            if (!TextUtils.isEmpty(next) && !next.equals(current)) {
                SpiderDebug.log("webhome-page", "landing resolved from=%s to=%s", current, next);
                Page resolved = WebHomeHeadlessCapture.capture(site, next);
                if (resolved != null) return resolved;
            }
            return page;
        } catch (Throwable e) {
            SpiderDebug.log("webhome-page", "capture failed cost=%sms error=%s", System.currentTimeMillis() - start, e.getMessage());
            return null;
        } finally {
            if (controller != null) {
                HomeWebController target = controller;
                App.post(target::destroyHidden);
            }
            running = false;
        }
    }

    public static final class Page {
        public final String html;
        public final String url;

        Page(String html, String url) {
            this.html = html;
            this.url = url;
        }
    }

    /** 隐藏实例会先加载站点首页再跳目标页；onWebReady 可能来自首页，抓取前确认 WebView 已停在目标页。 */
    private static void awaitTargetPage(HomeWebController controller, String target, String siteHome, long timeoutMs) {
        if (controller == null || TextUtils.isEmpty(target)) return;
        android.net.Uri home = android.net.Uri.parse(target);
        String targetPath = home.getPath() == null ? "" : home.getPath();
        String homePath = "";
        try {
            android.net.Uri site = android.net.Uri.parse(siteHome);
            homePath = site.getPath() == null ? "" : site.getPath();
        } catch (Throwable ignored) {
        }
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            try {
                android.net.Uri current = android.net.Uri.parse(controller.getCurrentUrl());
                String path = current.getPath() == null ? "" : current.getPath();
                if (!TextUtils.isEmpty(path) && path.equals(targetPath)) return;
                // 目标是站点首页时，302 可能落到 /index.html 等不同路径；只要离开原首页路径就认为已到目标。
                if (targetPath.equals(homePath) && !TextUtils.isEmpty(path) && !path.equals(homePath)) return;
            } catch (Throwable ignored) {
            }
            try {
                Thread.sleep(200L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        SpiderDebug.log("webhome-page", "target page wait timeout target=%s current=%s",
                target, controller.getCurrentUrl());
    }

    private static String shortUrl(String url) {
        if (TextUtils.isEmpty(url)) return "";
        return url.length() > 120 ? url.substring(0, 120) + "…" : url;
    }

    /**
     * 隐藏实例不能再用 1x1 窗口：播放器脚本会按 0x0/1x1 视口判断不可播放，
     * 结果是播放页只加载广告 mp4、根本不请求正片 m3u8。这里给它一个正常视口，
     * 再整体移到屏幕外并降低 alpha，既不影响 UI，也让页面按真实尺寸初始化播放器。
     */
    private static void addHiddenWebView(Activity activity, WebView webView) {
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        int width = Math.max(720, dm.widthPixels > 0 ? dm.widthPixels : 720);
        int height = Math.max(960, dm.heightPixels > 0 ? dm.heightPixels : 960);
        activity.addContentView(webView, new ViewGroup.LayoutParams(width, height));
        // addContentView 之后父容器不一定马上 measure；部分播放器在 document-start
        // 就读取 window.innerWidth/Height，父容器延迟布局会让它先看到 0x0。
        // 这里显式给 WebView 一次真实尺寸的 measure/layout，再移出屏幕。
        try {
            int wSpec = android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY);
            int hSpec = android.view.View.MeasureSpec.makeMeasureSpec(height, android.view.View.MeasureSpec.EXACTLY);
            webView.measure(wSpec, hSpec);
            webView.layout(0, 0, width, height);
        } catch (Throwable e) {
            SpiderDebug.log("webhome-inline", "hidden viewport layout failed: %s", e.getMessage());
        }
        // 不用 alpha 隐藏：透明度变化会让部分 WebView 合成器/播放器判定为不可见。
        // 也不要完全移出屏幕：部分 WebView 会按全局可见区域节流合成器。
        // 在右侧只留 1px 可见，页面自身 viewport 仍是完整 width×height。
        webView.setTranslationX(-(width - 1f));
        webView.setTranslationY(0f);
    }

    private static String first(String... values) {
        for (String value : values) {
            if (value != null && !value.isEmpty()) return value;
        }
        return "";
    }
}
