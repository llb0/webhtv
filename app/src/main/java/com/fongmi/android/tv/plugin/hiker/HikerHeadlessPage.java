package com.fongmi.android.tv.plugin.hiker;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.github.catvod.crawler.SpiderDebug;

import org.json.JSONTokener;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 无头 WebView 取值：加载一个页面，等它把正文渲染出来，再跑一段脚本把结果取回来。
 *
 * <p>对应海阔的 {@code JSEngine.executeWebRule(url, js, {timeout})} 与
 * {@code fetchCodeByWebView(url, {checkJs})}：有些分享页（如 txtpad）正文是页面脚本填进
 * {@code textarea} 的，纯 HTTP 拿到的是空壳，只有在真的 WebView 里跑 JS 才拿得到。
 *
 * <p>WebView 只能在主线程创建与操作，所以这里把创建、加载、销毁都 post 到主线程，
 * 调用线程（云剪贴板的后台执行器）用 {@code CountDownLatch} 等结果，超时按空串返回。
 */
public final class HikerHeadlessPage {

    private static final String TAG = "hiker";
    /** 页面慢的时候别把导入流程一直挂着；海阔 NetCut 的兜底给的也是 10s 量级。 */
    private static final long DEFAULT_TIMEOUT_MS = 15000;

    private HikerHeadlessPage() {
    }

    /**
     * 加载 {@code url} 后执行 {@code script}，返回脚本的结果。
     *
     * @param userAgent 为空则用 WebView 默认 UA
     * @param referer   为空不带 Referer
     * @return 脚本结果（{@code null}/{@code undefined} 按空串算）；超时或异常返回空串
     */
    public static String text(Context context, String url, String script, String userAgent, String referer) {
        return text(context, url, script, userAgent, referer, DEFAULT_TIMEOUT_MS);
    }

    public static String text(Context context, String url, String script, String userAgent, String referer, long timeoutMs) {
        if (context == null || TextUtils.isEmpty(url) || TextUtils.isEmpty(script)) return "";
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<String> holder = new AtomicReference<>("");
        final AtomicReference<WebView> ref = new AtomicReference<>();
        final Handler main = new Handler(Looper.getMainLooper());
        final Context app = context.getApplicationContext() == null ? context : context.getApplicationContext();
        main.post(() -> {
            WebView view = null;
            try {
                view = new WebView(app);
                ref.set(view);
                WebSettings settings = view.getSettings();
                settings.setJavaScriptEnabled(true);
                settings.setDomStorageEnabled(true);
                if (!TextUtils.isEmpty(userAgent)) settings.setUserAgentString(userAgent);
                view.setWebViewClient(new WebViewClient() {
                    private boolean done;

                    @Override
                    public void onPageFinished(WebView webView, String pageUrl) {
                        if (done) return;
                        done = true;
                        // 页面 onPageFinished 之后可能还会异步补数据，这里等一轮消息队列再取值
                        webView.postDelayed(() -> evaluate(webView, script, holder, latch), 300);
                    }
                });
                if (TextUtils.isEmpty(referer)) {
                    view.loadUrl(url);
                } else {
                    Map<String, String> headers = new HashMap<>();
                    headers.put("Referer", referer);
                    view.loadUrl(url, headers);
                }
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "无头页面加载失败 url=%s msg=%s", url, e.toString());
                latch.countDown();
                destroy(view, main);
            }
        });
        try {
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                SpiderDebug.log(TAG, "无头页面超时 url=%s", url);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        // 取到值或超时都要把 WebView 拆掉：它挂在主线程，只能 post 回去。
        // 主线程可能还没执行到创建那一步（超时特别短时），所以拿不到就再排一次从 ref 里取。
        WebView created = ref.get();
        if (created != null) destroy(created, main);
        else main.post(() -> {
            WebView view = ref.get();
            if (view != null) destroy(view, main);
        });
        return holder.get() == null ? "" : holder.get();
    }

    private static void evaluate(WebView view, String script, AtomicReference<String> holder, CountDownLatch latch) {
        // 取值成功与否都只管把值放好并放行等待方；WebView 的销毁统一由 text() 收尾，避免重复 destroy
        try {
            view.evaluateJavascript(script, value -> {
                holder.set(unquote(value));
                latch.countDown();
            });
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "无头页面取值失败 msg=%s", e.toString());
            latch.countDown();
        }
    }

    private static void destroy(WebView view, Handler main) {
        if (view == null) return;
        main.post(() -> {
            try {
                view.stopLoading();
                view.setWebViewClient(null);
                view.destroy();
            } catch (Throwable ignored) {
            }
        });
    }

    /** {@code evaluateJavascript} 的结果是 JSON 编码的字符串：{@code "abc"} / {@code null}。 */
    private static String unquote(String value) {
        if (TextUtils.isEmpty(value) || "null".equals(value) || "undefined".equals(value)) return "";
        try {
            Object parsed = new JSONTokener(value).nextValue();
            return parsed instanceof String ? (String) parsed : String.valueOf(parsed);
        } catch (Throwable e) {
            String text = value.trim();
            if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
                text = text.substring(1, text.length() - 1);
            }
            return text;
        }
    }
}
