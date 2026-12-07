package com.fongmi.android.tv.web;

import android.app.Activity;
import android.text.TextUtils;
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

    private enum Mode { SNIFF, EPISODES, EPISODE }

    /**
     * 同步解析一个剧集：成功返回 {url, headers, format}，失败返回 null。
     * 这是 App WebHome 点某一集时使用的同一条 A/A2 解析链路。
     */
    public static JsonObject resolve(JsonObject payload) {
        return run(payload, Mode.EPISODE);
    }

    /**
     * 网页端“剧集”按钮：只让内置嗅探脚本按它自己的 collectEpisodes/packFromPages
     * 打包剧集，不在这里补任何媒体兜底；真正点某一集时才走 resolve()。
     */
    public static JsonObject resolveEpisodes(JsonObject payload) {
        return run(payload, Mode.EPISODES);
    }

    /**
     * 网页端“嗅探”按钮：只认内置嗅探脚本 items() 里的非广告 m3u8。
     * items() 已经执行了同一套 Java+JS 规则：广告追踪、短时长、体积兜底等；
     * 这里不再用 Java 正则或原生命中另造一套兜底。
     */
    public static JsonObject resolvePage(JsonObject payload) {
        return run(payload, Mode.SNIFF);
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
            final Waiter waiter = new Waiter();
            CompletableFuture<HomeWebController> setup = new CompletableFuture<>();
            App.post(() -> {
                try {
                    WebView webView = new WebView(activity);
                    HomeWebController created = new HomeWebController(activity, webView, waiter);
                    webView.setFocusable(false);
                    webView.setFocusableInTouchMode(false);
                    activity.addContentView(webView, new ViewGroup.LayoutParams(1, 1));
                    if (!created.loadHidden(site, pageUrl)) throw new IllegalStateException("hidden load rejected");
                    setup.complete(created);
                } catch (Throwable e) {
                    setup.completeExceptionally(e);
                }
            });
            controller = setup.get(10, TimeUnit.SECONDS);
            SpiderDebug.log("webhome-inline", "hidden resolve start mode=%s site=%s page=%s", mode, site.getKey(), pageUrl);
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

            if (mode == Mode.EPISODES) {
                JsonObject pack = evaluatePack(controller, "");
                applyPack(result, pack, "", false);
                SpiderDebug.log("webhome-inline", "hidden episodes cost=%sms count=%s",
                        System.currentTimeMillis() - start, episodesCount(result));
                return result;
            }

            if (mode == Mode.SNIFF) {
                // 与 App WebHome 的自动播放同一口径：倒序取当前页最新的一条 m3u8。
                // 轮询只等待内置脚本 items() 自己产出结果，绝不读取原生命中做兜底。
                JsonObject item = awaitM3u8Item(controller, current, 12_000L);
                String media = Json.safeString(item, "url");
                if (TextUtils.isEmpty(media)) {
                    SpiderDebug.log("webhome-inline", "hidden sniff no m3u8 cost=%sms", System.currentTimeMillis() - start);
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
                // 嗅到 m3u8 后立即按内置脚本的 packFromPages 打包剧集；
                // 有当前媒体就把它挂到当前集，其他集只留页面链接。
                JsonObject pack = evaluatePack(controller, media);
                applyPack(result, pack, media, true);
                SpiderDebug.log("webhome-inline", "hidden sniff ok cost=%sms media=%s episodes=%s",
                        System.currentTimeMillis() - start, media, episodesCount(result));
                return result;
            }

            // 只有用户点具体剧集时才走 App 同一条 A/A2 解析；结果同样只认 m3u8。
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

    /** 等内置脚本 items() 产出当前页的 m3u8；整个等待期间只用同一份 JS 结果。 */
    private static JsonObject awaitM3u8Item(HomeWebController controller, String page, long timeout) {
        long deadline = System.currentTimeMillis() + timeout;
        while (System.currentTimeMillis() < deadline) {
            JsonArray items = evaluateItems(controller);
            if (items != null) {
                // App autoPlayFromList 的顺序：倒序，最新嗅到的优先。
                JsonObject other = null;
                for (int i = items.size() - 1; i >= 0; i--) {
                    if (!items.get(i).isJsonObject()) continue;
                    JsonObject item = items.get(i).getAsJsonObject();
                    String url = Json.safeString(item, "url");
                    if (!isM3u8Url(url)) continue;
                    String type = Json.safeString(item, "type");
                    if (!TextUtils.isEmpty(type) && !"video".equals(type) && !"music".equals(type)) continue;
                    String itemPage = Json.safeString(item, "page");
                    if (TextUtils.isEmpty(itemPage) || TextUtils.isEmpty(page) || TextUtils.equals(itemPage, page)) return item;
                    if (other == null) other = item;
                }
                // 页面重定向后 currentPage 可能和 location 不一致；兜底用最新一条 m3u8。
                if (other != null) return other;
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
                    activity.addContentView(webView, new ViewGroup.LayoutParams(1, 1));
                    if (!created.loadHidden(site, pageUrl)) throw new IllegalStateException("hidden load rejected");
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

    private static String first(String... values) {
        for (String value : values) {
            if (value != null && !value.isEmpty()) return value;
        }
        return "";
    }
}
