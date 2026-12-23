package com.fongmi.android.tv.plugin.hiker;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentActivity;

import com.fongmi.android.tv.ui.activity.VideoActivity;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.Sniffer;
import com.github.catvod.crawler.SpiderDebug;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 海阔视图：一个 WebView 完整跑海阔的页面形态，宿主只提供脚本引擎与播放器。
 *
 * <p>为什么不在原生列表里继续拆规则：海阔的每个 {@code col_type} 都是一套独立渲染器
 * （一行三列海报、富文本、连续 push 聚合的 chip 行、x5 网页块……），把它翻译成宿主的
 * 列表/详情等于再实现一遍排版，还必然丢掉规则作者写进去的层级与交互。这里改成一页
 * HTML 按 col_type 摆位，条目本身原样来自规则脚本（{@link HikerPageSession}），
 * 于是「抓取/解析」这件事只剩取数与点击路由，排版归页面。
 */
public class HikerViewActivity extends FragmentActivity implements HikerViewBridge.Host {

    public static final String EXTRA_KEY = "siteKey";
    public static final String EXTRA_API = "api";
    public static final String EXTRA_NAME = "name";

    private static final String TAG = "hiker";
    private static final String PAGE = "file:///android_asset/hiker-view/index.html";
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build();

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LruCache<String, byte[]> images = new LruCache<String, byte[]>(24 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, byte[] value) {
            return value == null ? 0 : value.length;
        }
    };

    private WebView web;
    private TextView hint;
    private HikerPageSession session;
    private HikerViewBridge bridge;
    private String siteKey;
    private String ruleUa = "";
    /** 图集/正文自带的请求头（规则给的 Referer/Cookie）：页面里的图片要按它去取，否则多半 403。 */
    private volatile Map<String, String> mediaHeaders = new LinkedHashMap<>();
    private int delivered;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        siteKey = getIntent().getStringExtra(EXTRA_KEY);
        String api = getIntent().getStringExtra(EXTRA_API);
        String name = getIntent().getStringExtra(EXTRA_NAME);
        setTitle(TextUtils.isEmpty(name) ? getString(com.fongmi.android.tv.R.string.hiker_view_title) : name);
        session = new HikerPageSession(siteKey, api);
        ruleUa = ruleUa();
        setContentView(build());
        setupWeb();
    }

    private View build() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#0F1115"));
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        hint = new TextView(this);
        hint.setText(com.fongmi.android.tv.R.string.hiker_view_loading);
        hint.setTextColor(Color.parseColor("#99FFFFFF"));
        hint.setTextSize(15);
        hint.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER;
        root.addView(hint, lp);
        return root;
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void setupWeb() {
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setLoadsImagesAutomatically(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setTextZoom(100);
        if (!TextUtils.isEmpty(ruleUa)) settings.setUserAgentString(ruleUa);
        web.setBackgroundColor(Color.parseColor("#0F1115"));
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);
        web.setVerticalScrollBarEnabled(false);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        bridge = new HikerViewBridge(web, session, this);
        web.addJavascriptInterface(bridge, "hikerHost");
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage message) {
                SpiderDebug.log(TAG, "hikerView console %s:%d %s",
                        message.sourceId(), message.lineNumber(), message.message());
                return true;
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                if (hint != null) hint.setVisibility(View.GONE);
                // 电视上不给 WebView 焦点，方向键就落不到网页里
                view.requestFocus();
                boolean tv = com.fongmi.android.tv.utils.Util.isLeanback();
                String script = "window.HikerView && window.HikerView.start({tv:" + tv + ",ua:" + JSONObject.quote(ruleUa) + "})";
                view.evaluateJavascript(script, null);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return intercept(request);
            }
        });
        web.loadUrl(PAGE);
    }

    /**
     * 图片走宿主网络层重发一次。
     *
     * <p>规则站的图片大多校验 UA/Referer，WebView 自己的请求头由不得我们改，
     * 但 {@code shouldInterceptRequest} 里可以拿规则 UA 重新请求并把字节流还给 WebView；
     * 顺带做了内存缓存，翻页来回滚动不会重下。只拦图片（Accept 含 image/），别的资源一律放行。
     */
    private WebResourceResponse intercept(WebResourceRequest request) {
        try {
            if (request == null || !"GET".equalsIgnoreCase(request.getMethod())) return null;
            String url = request.getUrl() == null ? "" : request.getUrl().toString();
            if (!url.startsWith("http")) return null;
            String accept = request.getRequestHeaders() == null ? "" : request.getRequestHeaders().get("Accept");
            if (accept == null || !accept.contains("image/")) return null;
            byte[] data = images.get(url);
            if (data == null) {
                data = fetch(url);
                if (data == null || data.length == 0) return null;
                images.put(url, data);
            }
            WebResourceResponse response = new WebResourceResponse(mimeOf(url), "utf-8", new ByteArrayInputStream(data));
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Cache-Control", "max-age=86400");
            response.setResponseHeaders(headers);
            return response;
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "hikerView 图片拦截失败 err=%s", e.toString());
            return null;
        }
    }

    private byte[] fetch(String url) {
        Request.Builder builder = new Request.Builder()
                .url(url)
                .header("User-Agent", TextUtils.isEmpty(ruleUa) ? "Mozilla/5.0" : ruleUa);
        for (Map.Entry<String, String> entry : mediaHeaders.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (TextUtils.isEmpty(key) || TextUtils.isEmpty(value)) continue;
            if ("User-Agent".equalsIgnoreCase(key)) continue;
            builder.header(key, value);
        }
        if (TextUtils.isEmpty(mediaHeaders.get("Referer"))) builder.header("Referer", refererOf(url));
        Request request = builder.build();
        try (Response response = HTTP.newCall(request).execute()) {
            ResponseBody body = response.body();
            return body == null ? null : body.bytes();
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "hikerView 图片取不到 url=%s err=%s", url, e.toString());
            return null;
        }
    }

    private static String refererOf(String url) {
        try {
            Uri uri = Uri.parse(url);
            return uri.getScheme() + "://" + uri.getHost() + "/";
        } catch (Throwable e) {
            return "";
        }
    }

    private static String mimeOf(String url) {
        String lower = url.toLowerCase();
        int ask = lower.indexOf('?');
        if (ask > 0) lower = lower.substring(0, ask);
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".bmp")) return "image/bmp";
        return "image/jpeg";
    }

    /** 规则里写了自己的 UA 就用规则的：取图和页面内请求得跟脚本一致。 */
    private String ruleUa() {
        try {
            JSONObject rule = HikerSiteStore.rule(HikerSpider.siteIdOf(getIntent().getStringExtra(EXTRA_API)));
            if (rule == null) return "";
            JSONObject header = rule.optJSONObject("header");
            String ua = header == null ? "" : header.optString("User-Agent", "");
            if (TextUtils.isEmpty(ua)) ua = rule.optString("ua", "");
            return ua;
        } catch (Throwable e) {
            return "";
        }
    }

    // ------------------------------------------------------------------ 返回

    @Override
    public void onBackPressed() {
        if (session == null) {
            finish();
            return;
        }
        worker.execute(() -> {
            JSONObject result;
            try {
                result = session.back();
            } catch (Throwable e) {
                result = null;
            }
            JSONObject finalResult = result;
            runOnUiThread(() -> {
                if (finalResult == null || finalResult.optBoolean("back")) {
                    finish();
                } else if (bridge != null) {
                    bridge.deliver("host-" + (++delivered), finalResult);
                }
            });
        });
    }

    // ------------------------------------------------------------------ 桥回调

    @Override
    public void onPlay(String url, JSONObject header, String name) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (header != null) {
            for (Iterator<String> it = header.keys(); it.hasNext(); ) {
                String key = it.next();
                headers.put(key, header.optString(key));
            }
        }
        runOnUiThread(() -> {
            try {
                VideoActivity.push(this, Sniffer.pushPayload(url, headers, name), name);
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "hikerView 起播失败 url=%s err=%s", Sniffer.pushUrl(url), e.toString());
                Notify.show(com.fongmi.android.tv.R.string.hiker_view_play_failed);
            }
        });
    }

    @Override
    public void onPlayVod(String vodId, String name, String pic, String episode) {
        // 带整页剧集进播放页：剧集列表由宿主 detailContent 出，自动下一集/选集/换线路/续播
        // 都是原生行为，海阔视图不再自己维护播放队列。
        runOnUiThread(() -> {
            try {
                VideoActivity.startEpisode(this, siteKey, vodId, name, pic, "", episode);
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "hikerView 起播失败 vod=%s episode=%s err=%s", vodId, episode, e.toString());
                Notify.show(com.fongmi.android.tv.R.string.hiker_view_play_failed);
            }
        });
    }

    @Override
    public void onMediaHeaders(JSONObject header) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (header != null) {
            for (Iterator<String> it = header.keys(); it.hasNext(); ) {
                String key = it.next();
                headers.put(key, header.optString(key));
            }
        }
        mediaHeaders = headers;
    }

    @Override
    public void onToast(String text) {
        if (!TextUtils.isEmpty(text)) Notify.show(text);
    }

    @Override
    public void onExternal(String url) {
        if (TextUtils.isEmpty(url)) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Throwable e) {
            Notify.show(com.fongmi.android.tv.R.string.hiker_view_failed);
        }
    }

    @Override
    public void onExit() {
        runOnUiThread(this::finish);
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.removeJavascriptInterface("hikerHost");
            web.stopLoading();
            web.destroy();
        }
        bridge = null;
        worker.shutdownNow();
        super.onDestroy();
    }

}
