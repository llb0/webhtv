package com.fongmi.android.tv.server.webplayer;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.http.SslError;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.ConsoleMessage;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.fongmi.android.tv.ui.custom.WebViewPlayer;
import com.github.catvod.crawler.SpiderDebug;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 网页直播页的后台预渲染器。
 *
 * <p>与 /livepage 的 HTTP 抓页不同，这里让页面自己的 JS 在无界面 WebView 里真正跑一遍，
 * 再把渲染后的 DOM 交给 iframe。只做渲染和诊断，不嗅探、不代理媒体地址。</p>
 */
final class WebLivePageRenderer {

    private static final String TAG = "WebLivePageRender";
    private static final long PAGE_FALLBACK_MS = 8_000L;
    private static final long SETTLE_MS = 1_200L;
    private static final long CAPTURE_GRACE_MS = 2_500L;
    private static final AtomicBoolean RUNNING = new AtomicBoolean();

    private WebLivePageRenderer() {
    }

    static final class Result {
        String html = "";
        String url = "";
        String mode = "appctx";
        String error = "";
        int videos;
        int ready = -1;
        int network = -1;
        int width;
        int height;
        String src = "";
    }

    static Result render(Context context, String target, long timeoutMs) {
        Result result = new Result();
        if (context == null || target == null || !target.startsWith("http")) {
            result.error = "参数无效";
            return result;
        }
        if (!RUNNING.compareAndSet(false, true)) {
            result.error = "已有后台渲染在进行";
            return result;
        }
        long start = System.currentTimeMillis();
        CountDownLatch done = new CountDownLatch(1);
        AtomicBoolean settled = new AtomicBoolean();
        AtomicReference<WebView> viewRef = new AtomicReference<>();
        AtomicReference<HeadlessWebViewHost.Host> hostRef = new AtomicReference<>();
        Handler main = new Handler(Looper.getMainLooper());
        final long waitMs = Math.max(5_000L, timeoutMs);
        main.post(() -> {
            try {
                WebView view = new WebView(context.getApplicationContext());
                viewRef.set(view);
                HeadlessWebViewHost.Host host = HeadlessWebViewHost.attach(context, view, true);
                hostRef.set(host);
                result.mode = host.mode;
                configure(view, result, settled, done, main, start, waitMs);
                SpiderDebug.log(TAG, "start mode=%s target=%s", host.mode, shortUrl(target));
                view.loadUrl(target);
                main.postDelayed(() -> capture(view, result, settled, done, "fallback"), PAGE_FALLBACK_MS);
                main.postDelayed(() -> finish(result, settled, done, "timeout"), waitMs);
            } catch (Throwable e) {
                result.error = "创建 WebView 失败: " + e.getMessage();
                SpiderDebug.log(TAG, "create failed: %s", e.toString());
                settled.set(true);
                done.countDown();
            }
        });
        try {
            if (!done.await(waitMs + CAPTURE_GRACE_MS, TimeUnit.MILLISECONDS)) {
                result.error = "后台渲染超时";
                settled.set(true);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            result.error = "后台渲染被中断";
            settled.set(true);
        }
        WebView view = viewRef.get();
        HeadlessWebViewHost.Host host = hostRef.get();
        CountDownLatch cleaned = new CountDownLatch(1);
        if (view != null || host != null) {
            main.post(() -> {
                try { if (host != null) host.detach(); else if (view != null) { view.stopLoading(); view.destroy(); } } catch (Throwable ignored) { }
                cleaned.countDown();
            });
            try { cleaned.await(1_500L, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        } else {
            cleaned.countDown();
        }
        RUNNING.set(false);
        if (result.html == null) result.html = "";
        SpiderDebug.log(TAG, "done mode=%s videos=%s ready=%s bytes=%s cost=%sms error=%s target=%s",
                result.mode, result.videos, result.ready, result.html.length(),
                System.currentTimeMillis() - start, result.error, shortUrl(result.url.isEmpty() ? target : result.url));
        return result;
    }

    @SuppressLint("SetJavaScriptEnabled")
    private static void configure(WebView view, Result result, AtomicBoolean settled, CountDownLatch done,
            Handler main, long start, long waitMs) {
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true);
        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        settings.setUserAgentString(WebViewPlayer.desktopUserAgent());
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        view.setBackgroundColor(0xFF000000);
        view.setFocusable(false);
        view.setFocusableInTouchMode(false);
        view.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage message) {
                if (message != null && message.messageLevel() != null) {
                    SpiderDebug.log(TAG, "console level=%s line=%s msg=%s",
                            message.messageLevel(), message.lineNumber(), shortText(message.message()));
                }
                return true;
            }
        });
        view.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedSslError(WebView webView, SslErrorHandler handler, SslError error) {
                handler.proceed();
            }

            @Override
            public void onPageStarted(WebView webView, String url, Bitmap favicon) {
                if (url == null || !url.startsWith("http")) return;
                SpiderDebug.log(TAG, "page start %s", shortUrl(url));
            }

            @Override
            public void onPageFinished(WebView webView, String url) {
                if (url == null || !url.startsWith("http")) return;
                result.url = url;
                SpiderDebug.log(TAG, "page finished %s", shortUrl(url));
                // 与 App WebViewPlayer 一致：先触发页面里的 video 播放/取消静音，再等它落定抓 DOM。
                try {
                    webView.evaluateJavascript(WebViewPlayer.unmuteVideoScript(), null);
                    SpiderDebug.log(TAG, "inject unmute script");
                } catch (Throwable e) {
                    SpiderDebug.log(TAG, "inject unmute failed: %s", e.getMessage());
                }
                // 页面自己的播放器可能还要等异步请求/解密，落定后再抓一次。
                main.postDelayed(() -> capture(webView, result, settled, done, "finished"), SETTLE_MS);
            }

            @Override
            public void onReceivedError(WebView webView, WebResourceRequest request, WebResourceError error) {
                if (request == null || !request.isForMainFrame()) return;
                SpiderDebug.log(TAG, "main error code=%s url=%s desc=%s",
                        error == null ? -1 : error.getErrorCode(),
                        shortUrl(request.getUrl() == null ? "" : request.getUrl().toString()),
                        error == null ? "" : error.getDescription());
            }

            @Override
            public void onReceivedHttpError(WebView webView, WebResourceRequest request,
                    android.webkit.WebResourceResponse errorResponse) {
                if (request == null || !request.isForMainFrame()) return;
                SpiderDebug.log(TAG, "main http error code=%s url=%s",
                        errorResponse == null ? -1 : errorResponse.getStatusCode(),
                        shortUrl(request.getUrl() == null ? "" : request.getUrl().toString()));
            }
        });
        main.postDelayed(() -> {
            if (done.getCount() > 0) {
                SpiderDebug.log(TAG, "no finished, force capture cost=%sms", System.currentTimeMillis() - start);
                capture(view, result, settled, done, "force");
            }
        }, Math.min(waitMs - 500L, PAGE_FALLBACK_MS + 1_000L));
    }

    private static void capture(WebView view, Result result, AtomicBoolean settled, CountDownLatch done, String why) {
        if (view == null || !settled.compareAndSet(false, true)) return;
        SpiderDebug.log(TAG, "capture why=%s", why);
        try {
            view.evaluateJavascript(PROBE_JS, value -> {
                try {
                    applyProbe(result, value);
                    if (result.html.isEmpty()) result.error = "页面没有可抓取的 DOM";
                } catch (Throwable e) {
                    result.error = "解析 DOM 失败: " + e.getMessage();
                }
                done.countDown();
            });
        } catch (Throwable e) {
            result.error = "抓取 DOM 失败: " + e.getMessage();
            done.countDown();
        }
    }

    private static void finish(Result result, AtomicBoolean settled, CountDownLatch done, String reason) {
        if (!settled.compareAndSet(false, true)) return;
        result.error = reason.equals("timeout") ? "后台渲染超时" : reason;
        done.countDown();
    }

    private static void applyProbe(Result result, String value) {
        if (value == null || "null".equals(value)) return;
        String json = value;
        if (json.startsWith("\"") && json.endsWith("\"")) {
            json = new Gson().fromJson(json, String.class);
        }
        JsonElement element = JsonParser.parseString(json);
        if (element == null || !element.isJsonObject()) return;
        JsonObject object = element.getAsJsonObject();
        if (object.has("html")) result.html = object.get("html").getAsString();
        if (object.has("url")) result.url = object.get("url").getAsString();
        result.videos = intOf(object, "videos");
        result.ready = intOf(object, "ready");
        result.network = intOf(object, "network");
        result.width = intOf(object, "width");
        result.height = intOf(object, "height");
        if (object.has("src")) result.src = object.get("src").getAsString();
        SpiderDebug.log(TAG, "probe videos=%s ready=%s network=%s size=%sx%s src=%s url=%s",
                result.videos, result.ready, result.network, result.width, result.height,
                shortText(result.src), shortUrl(result.url));
    }

    private static int intOf(JsonObject object, String key) {
        try { return object.has(key) ? object.get(key).getAsInt() : -1; } catch (Throwable ignored) { return -1; }
    }

    private static String shortUrl(String url) {
        if (url == null) return "";
        return url.length() <= 120 ? url : url.substring(0, 120) + "...";
    }

    private static String shortText(String text) {
        if (text == null) return "";
        return text.length() <= 180 ? text : text.substring(0, 180) + "...";
    }

    private static final String PROBE_JS = """
(function(){
try{
var v=document.querySelector('video');
var d={url:String(location.href||''),html:document.documentElement?document.documentElement.outerHTML:'',videos:document.querySelectorAll('video').length,ready:v?v.readyState:-1,network:v?v.networkState:-1,width:v?v.videoWidth:0,height:v?v.videoHeight:0,src:v?String(v.currentSrc||v.src||''):''};
return JSON.stringify(d);
}catch(e){return JSON.stringify({url:String(location.href||''),html:'',videos:0,ready:-1,network:-1,width:0,height:0,src:'',error:String(e)});}
})();
""";
}
