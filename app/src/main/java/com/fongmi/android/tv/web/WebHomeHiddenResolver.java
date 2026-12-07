package com.fongmi.android.tv.web;

import android.app.Activity;
import android.text.TextUtils;
import android.view.ViewGroup;
import android.webkit.ValueCallback;
import android.webkit.WebView;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.utils.Sniffer;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Json;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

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

    /**
     * 同步解析一个剧集：成功返回 {url, headers, format}，失败返回 null（调用方退回系统嗅探）。
     * 必须在后台线程调用。
     */
    public static JsonObject resolve(JsonObject payload) {
        return run(payload, false);
    }

    /**
     * 同一次隐藏加载里同时拿到解析结果和经过站点脚本处理后的 DOM。
     * 网页端嗅探需要这份 DOM 才能看到多线路 tab，而不是抓原始 HTML 只拿到一条。
     */
    public static JsonObject resolvePage(JsonObject payload) {
        return run(payload, true);
    }

    private static JsonObject run(JsonObject payload, boolean withHtml) {
        synchronized (LOCK) {
            if (running) return null;
            running = true;
        }
        long start = System.currentTimeMillis();
        HomeWebController controller = null;
        try {
            Activity activity = usableActivity();
            String siteKey = Json.safeString(payload, "siteKey");
            // 有站点 key 就用它，没有就退回当前首页源（WebHome 站点）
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
                    // 1x1 挂在播放器 Activity 上：太小看不见，但能正常加载和执行脚本；
                    // 关掉焦点能力，避免抢走播放器遥控器焦点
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
            SpiderDebug.log("webhome-inline", "hidden resolve start site=%s page=%s", site.getKey(), pageUrl);
            // 等页面就绪（bridge 注入 + 站点脚本执行完），否则页面里的解析器还没定义
            if (!waiter.await(15, TimeUnit.SECONDS)) {
                SpiderDebug.log("webhome-inline", "hidden resolve not ready cost=%sms", System.currentTimeMillis() - start);
                return null;
            }
            // loadHidden 先加载站点首页再跳到目标页；首页的 onWebReady 可能先到，
            // 必须确认已经停在目标页，否则解析器会在首页上执行并直接失败。
            awaitTargetPage(controller, pageUrl, site.getHomePage(), 10_000L);
            // 给站点脚本、扩展和页面内的首屏请求留一点时间。
            Thread.sleep(700L);
            JsonObject result = new JsonObject();
            String current = controller.getCurrentUrl();
            if (withHtml) {
                String html = captureHtml(controller);
                if (!TextUtils.isEmpty(html)) result.addProperty("html", html);
                result.addProperty("pageUrl", TextUtils.isEmpty(current) ? pageUrl : current);
                String title = evaluateString(controller, "document.title");
                if (!TextUtils.isEmpty(title)) result.addProperty("title", title);
                String cover = evaluateString(controller, PAGE_COVER_SCRIPT);
                if (!TextUtils.isEmpty(cover)) result.addProperty("cover", cover);
                JsonArray episodes = evaluateEpisodes(controller);
                if (episodes != null && episodes.size() > 0) result.add("episodes", episodes);
            }
            try {
                JsonObject object = controller.resolveEpisode(payload == null ? new JsonObject() : payload.deepCopy());
                if (object != null) {
                    for (Map.Entry<String, com.google.gson.JsonElement> entry : object.entrySet()) {
                        if (!result.has(entry.getKey())) result.add(entry.getKey(), entry.getValue());
                    }
                }
                SpiderDebug.log("webhome-inline", "hidden resolve ok cost=%sms url=%s html=%s",
                        System.currentTimeMillis() - start, Json.safeString(result, "url"),
                        result.has("html") ? result.get("html").getAsString().length() : 0);
            } catch (Throwable e) {
                // DOM 已经拿到就仍然返回：网页端可以先用它展示多线路，媒体地址交给后续 /episode。
                SpiderDebug.log("webhome-inline", "hidden resolve episode failed cost=%sms error=%s",
                        System.currentTimeMillis() - start, e.getMessage());
            }
            // 扩展的 A/A2 解析依赖 net.request，隐藏页首次加载时远端桥可能还没就绪；
            // 但原生 shouldInterceptRequest 已经命中过媒体。这里优先把这份命中带出，
            // 与 App WebHome 播放使用同一份嗅探结果，而不是再让网页端等一次 A1A2。
            if (!isMediaUrl(Json.safeString(result, "url"))) {
                applyNativeMedia(controller, result);
            }
            // 原生条目里通常还带真实片名和封面；即使已有媒体地址也补一次元信息。
            applyNativeItems(controller, result);
            // 没有页面剧集分组时，至少给网页端一条当前线路，避免 /sniff 只有媒体没有选集。
            if ((!result.has("episodes") || !result.get("episodes").isJsonArray()
                    || result.getAsJsonArray("episodes").size() == 0)
                    && isMediaUrl(Json.safeString(result, "url"))) {
                JsonArray episodes = new JsonArray();
                JsonObject ep = new JsonObject();
                String page = first(Json.safeString(result, "pageUrl"), current, pageUrl);
                ep.addProperty("flag", "线路1");
                ep.addProperty("name", "当前线路");
                if (!TextUtils.isEmpty(page)) ep.addProperty("pageUrl", page);
                ep.addProperty("mediaUrl", Json.safeString(result, "url"));
                episodes.add(ep);
                result.add("episodes", episodes);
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

    private static boolean isMediaUrl(String url) {
        return !TextUtils.isEmpty(url) && Sniffer.isVideoFormat(url);
    }

    private static void applyNativeMedia(HomeWebController controller, JsonObject result) {
        HomeWebController.SniffedMedia selected = null;
        for (HomeWebController.SniffedMedia hit : controller.getSniffedMedia()) {
            if (hit == null || TextUtils.isEmpty(hit.url) || !Sniffer.isVideoFormat(hit.url)) continue;
            if (selected == null || (hit.url.contains(".m3u8") && !selected.url.contains(".m3u8"))) selected = hit;
        }
        if (selected == null) return;
        result.addProperty("url", selected.url);
        JsonObject headers = new JsonObject();
        for (Map.Entry<String, String> entry : selected.headers.entrySet()) headers.addProperty(entry.getKey(), entry.getValue());
        if (headers.size() > 0) result.add("headers", headers);
        SpiderDebug.log("webhome-inline", "hidden native media url=%s headers=%s",
                selected.url, selected.headers.keySet());
    }

    private static void applyNativeItems(HomeWebController controller, JsonObject result) {
        String raw = evaluateString(controller,
                "(function(){try{var s=window.__fmWebHomeSniffer;"
                        + "if(!s||typeof s.items!=='function')return '[]';"
                        + "var a=s.items();if(!a)return '[]';"
                        + "if(!Array.isArray(a))a=(a.items&&Array.isArray(a.items))?a.items:[a];"
                        + "return JSON.stringify(a.slice(0,8));}catch(e){return '[]';}})()");
        if (TextUtils.isEmpty(raw)) return;
        try {
            JsonElement parsed = JsonParser.parseString(raw);
            if (!parsed.isJsonArray()) return;
            JsonArray items = parsed.getAsJsonArray();
            for (int i = 0; i < items.size(); i++) {
                if (!items.get(i).isJsonObject()) continue;
                JsonObject item = items.get(i).getAsJsonObject();
                String url = first(Json.safeString(item, "url"), Json.safeString(item, "mediaUrl"));
                if (TextUtils.isEmpty(url) || !Sniffer.isVideoFormat(url)) continue;
                if (!result.has("url") || TextUtils.isEmpty(Json.safeString(result, "url"))) result.addProperty("url", url);
                if (!result.has("headers") && item.has("headers")) result.add("headers", item.get("headers"));
                // 原生 item 的 title/pic 已经是 App 播放时用的片名和封面，优先覆盖页面标题。
                if (!TextUtils.isEmpty(Json.safeString(item, "title"))) {
                    result.addProperty("title", Json.safeString(item, "title"));
                }
                String pic = first(Json.safeString(item, "pic"), Json.safeString(item, "cover"), Json.safeString(item, "image"));
                if (!TextUtils.isEmpty(pic)) result.addProperty("cover", pic);
                break;
            }
        } catch (Throwable e) {
            SpiderDebug.log("webhome-inline", "native items parse failed: %s", e.getMessage());
        }
    }

    /**
     * 直接取内置嗅探扩展自己分好线路的剧集包。
     * 网页端 /sniff 以前只拿 outerHTML 再用 Java 正则按 ul 分组，站点用 tab/div
     * 或 JS 生成线路时只能拿到一条；这里复用扩展的 collectEpisodes/packFromPages，
     * 拿到的是和 App WebHome 点“打包剧集”同一份 flag 分组结果。
     */
    private static JsonArray evaluateEpisodes(HomeWebController controller) {
        if (controller == null) return null;
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<String> raw = new AtomicReference<>("");
        controller.evaluate("(function(){try{var s=window.__fmWebHomeSniffer;"
                + "if(!s||typeof s.epPack!=='function')return 'null';"
                + "return JSON.stringify(s.epPack(''));}catch(e){return 'null';}})()", value -> {
            try {
                raw.set(value == null ? "" : value);
            } finally {
                latch.countDown();
            }
        });
        try {
            if (!latch.await(3, TimeUnit.SECONDS)) return null;
            String value = raw.get();
            if (TextUtils.isEmpty(value) || "null".equals(value)) return null;
            JsonElement parsed = JsonParser.parseString(value);
            if (!parsed.isJsonPrimitive() || !parsed.getAsJsonPrimitive().isString()) return null;
            JsonElement pack = JsonParser.parseString(parsed.getAsString());
            if (pack == null || !pack.isJsonObject()) return null;
            JsonObject object = pack.getAsJsonObject();
            if (!object.has("episodes") || !object.get("episodes").isJsonArray()) return null;
            return object.getAsJsonArray("episodes");
        } catch (Throwable e) {
            SpiderDebug.log("webhome-inline", "evaluate episodes failed: %s", e.getMessage());
            return null;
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
