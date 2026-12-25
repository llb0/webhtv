package com.fongmi.android.tv.plugin.hiker;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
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
import com.fongmi.hiker.engine.HikerImageHeaders;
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
    /** 图片的真实 Content-Type：交给 WebView 时按它回，别拿 URL 后缀猜。 */
    private final LruCache<String, String> imageMimes = new LruCache<String, String>(2048);

    private WebView web;
    private TextView hint;
    /** 页面容器：系统深浅色变化时要把它的底色一起换掉，否则回弹/未绘制区域会露旧色。 */
    private View root;
    private HikerPageSession session;
    private HikerViewBridge bridge;
    private String siteKey;
    private String ruleUa = "";
    /** 图集/正文自带的请求头（规则给的 Referer/Cookie）：页面里的图片要按它去取，否则多半 403。 */
    private volatile Map<String, String> mediaHeaders = new LinkedHashMap<>();
    private int delivered;
    /** 焦点注入日志只打前几次：一直打会把日志刷满，注入本身每次都要做。 */
    private int focusInjected;
    /** 最近一次应用到页面的深浅色：回到前台时拿它和系统当前值比，变了才重设。 */
    private boolean appliedNight;

    /**
     * 系统深色/浅色切换：不重建 WebView，只把窗口底色、容器底色和页面里的 CSS 变量一起换掉。
     *
     * <p>清单里这个 Activity 声明了 {@code uiMode}，回调会送到这里而不是重建。重建会丢掉脚本状态、
     * 当前所在页面和滚动位置（用户只是在系统里切一下外观，不该被弹回首页）。海阔视界本体切外观时
     * 也是就地换色，不重开页面。
     */
    @Override
    public void onConfigurationChanged(@androidx.annotation.NonNull android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean night = isNightMode();
        appliedNight = night;
        int color = Color.parseColor(night ? "#121212" : "#FFFFFF");
        applyWindowTheme();
        if (root != null) root.setBackgroundColor(color);
        if (web != null) web.setBackgroundColor(color);
        if (web != null) {
            // 只切 class，不调 start()：start() 会重新 bind 并 open()，等于把用户弹回首页。
            String script = "window.HikerView && window.HikerView.setTheme && window.HikerView.setTheme("
                    + JSONObject.quote(night ? "dark" : "light") + ")";
            web.evaluateJavascript(script, null);
        }
        SpiderDebug.log(TAG, "hikerView 系统深浅色切换 night=%s", String.valueOf(night));
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        siteKey = getIntent().getStringExtra(EXTRA_KEY);
        String api = getIntent().getStringExtra(EXTRA_API);
        String name = getIntent().getStringExtra(EXTRA_NAME);
        setTitle(TextUtils.isEmpty(name) ? getString(com.fongmi.android.tv.R.string.hiker_view_title) : name);
        session = HikerPageSession.attach(siteKey, api);
        // 登记给 HikerViewEntry：同一个源已经有活着的海阔视图时，再来一次 open 只把它提到前台。
        // 不登记的话「首页自动进 + 视图设置里手动进」会各开一份，返回要按两次才退得出去。
        HikerViewEntry.register(siteKey, this);
        ruleUa = ruleUa();
        appliedNight = isNightMode();
        setContentView(build());
        // 必须在 setContentView 之后：system bar 的外观挂在 decorView 上，
        // 先设 insets 外观、再 setContentView，decor 重建会把外观丢掉（浅色模式下就是白底白图标）。
        applyWindowTheme();
        setupWeb();
        // Android 13 起，清单里开了 enableOnBackInvokedCallback 的 Activity 走 OnBackInvokedDispatcher，
        // 系统的返回手势/返回键不再调 onBackPressed。只写在 onBackPressed 里的话，这台机器上
        // 「逐层退回上一页」等于不存在——返回手势直接把整个视图关掉。
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::backStep);
        }
    }

    /**
     * 不再把 Activity 的 uiMode 固定成 NIGHT_NO。
     *
     * <p>之前为了让 WebView「不觉得需要暗化」而强行把 uiMode 改成白天，方向是反的：
     * WebView 的强制深色恰恰是「应用是浅色 + 系统是深色」时才启动，把它骗成白天等于
     * 亲手满足了它的触发条件。日志里 {@code night=true} 但页面 {@code prefers-color-scheme}
     * 报 {@code dark:0} 就是这个矛盾的现场。
     *
     * <p>现在让 Activity 跟随系统：深色系统下 WebView 的 prefers 是 dark，页面又声明
     * {@code color-scheme: dark}，内核不会再替我们反色；浅色系统下页面切到
     * {@code html.theme-light} 与 {@code color-scheme: light}，两边语义一致。
     * 真正关暗化的开关由主题的 {@code android:forceDarkAllowed=false} 承担。
     */

    /** 当前是不是宿主外观的深色模式：海阔视界自己跟随它，海阔视图也要跟着走。 */
    private boolean isNightMode() {
        try {
            // 先看 Activity 自己的配置：AppCompat 已把「外观设置」落到这里，用户看到的就是它。
            // 以前先读 Application，两者不一致时（外观设置与系统不同的机型/场景）会得出相反结论，
            // 页面按深色画、内核却当浅色页去反色，表现就是简介展开后文字发黑。
            Configuration configuration = getResources().getConfiguration();
            return (configuration.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "hikerView 读取深色模式失败，按深色处理 err=%s", HikerPageSession.describe(e));
            return true;
        }
    }

    /**
     * 给 WebView 用的 context：uiMode 强制成与 {@link #isNightMode()} 一致。
     *
     * <p>这样 WebView 看到的 {@code prefers-color-scheme} 与页面自己的深浅配色是同一个结论，
     * 不会出现「页面深色、内核以为浅色」而触发自动暗化。
     */
    private Context webViewContext() {
        try {
            Configuration configuration = new Configuration(getResources().getConfiguration());
            int mode = isNightMode() ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
            configuration.uiMode = (configuration.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | mode;
            // 用 Application 派生：WebView 会长期持有这个 context，拿 Activity 派生会连 Activity 一起泄漏。
            return getApplicationContext().createConfigurationContext(configuration);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "hikerView 创建 WebView context 失败，退回 Activity context err=%s",
                    HikerPageSession.describe(e));
            return this;
        }
    }

    /**
     * 窗口与状态栏跟着深色/浅色走，别让两者打架。
     *
     * <p>海阔视界本身跟随系统深色/浅色，页面底色也必须跟着变（浅色系统上刷深色页面，
     * 状态栏、滚动条、手势区都会对不上）。这里按同一套判断给窗口底色，并把系统栏图标的明暗
     * 调到与底色相反：深底配浅色图标、浅底配深色图标。
     */
    private void applyWindowTheme() {
        try {
            android.view.Window window = getWindow();
            boolean night = isNightMode();
            int barColor = Color.parseColor(night ? "#121212" : "#FFFFFF");
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
            window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(barColor));
            window.setStatusBarColor(barColor);
            window.setNavigationBarColor(barColor);
            boolean lightIcons = night;
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                android.view.WindowInsetsController controller = window.getInsetsController();
                if (controller != null) {
                    // APPEARANCE_LIGHT_* = 深色图标（配浅底）；深色底必须把它清掉。
                    int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    controller.setSystemBarsAppearance(lightIcons ? 0 : mask, mask);
                }
            } else {
                int flags = window.getDecorView().getSystemUiVisibility();
                if (lightIcons) {
                    flags &= ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                        flags &= ~(View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
                    }
                } else {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                        flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                    }
                }
                window.getDecorView().setSystemUiVisibility(flags);
            }
            SpiderDebug.log(TAG, "hikerView 窗口跟随主题 night=%s status=%s",
                    String.valueOf(night), night ? "#121212" : "#FFFFFF");
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "hikerView 窗口主题设置失败 err=%s", HikerPageSession.describe(e));
        }
    }

    private View build() {
        FrameLayout root = new FrameLayout(this);
        this.root = root;
        // 容器底色跟着主题：页面还没画出来、或者表层滚动回弹时露的是它，写死深色在浅色模式下会闪黑。
        root.setBackgroundColor(Color.parseColor(isNightMode() ? "#121212" : "#FFFFFF"));
        // 用「uiMode 与宿主判断一致」的 context 建 WebView。
        // WebView 的 prefers-color-scheme 取的是构造它那个 context 的 Configuration：拿 Activity 的
        // 直接建时，Activity 被 AppCompat 按外观设置改写过，可能与 isNightMode() 的判断相反
        // （日志里 night=true 而页面 dark:0 就是这个现场）。反过来之后内核会把它当成「浅色页放在深色系统里」，
        // 正好命中自动暗化的条件，文字被翻一遍色——这就是简介展开后变黑、而网页端正常的原因。
        web = new WebView(webViewContext());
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

    /**
     * 再显式关一次 WebView 的强制深色（双保险）。
     *
     * <p>targetSdk 28 上 Framework 这两个开关系统不认，真正压住暗化的是主题的
     * {@code android:forceDarkAllowed=false} 与页面声明的 {@code color-scheme}。
     * 这里仍然调用，是因为 {@code androidx.webkit} 在支持的 WebView 版本上会走
     * Compatibility 通道，比直接调 Framework 的 {@code WebSettings} 覆盖得更全。
     */
    @SuppressWarnings("deprecation")
    private void applyNoForceDark(WebSettings settings) {
        try {
            if (androidx.webkit.WebViewFeature.isFeatureSupported(
                    androidx.webkit.WebViewFeature.ALGORITHMIC_DARKENING)) {
                androidx.webkit.WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, false);
            } else if (androidx.webkit.WebViewFeature.isFeatureSupported(
                    androidx.webkit.WebViewFeature.FORCE_DARK)) {
                androidx.webkit.WebSettingsCompat.setForceDark(settings,
                        androidx.webkit.WebSettingsCompat.FORCE_DARK_OFF);
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                settings.setForceDark(WebSettings.FORCE_DARK_OFF);
            }
            // 第三层：View 级的强制深色开关。系统的「强制深色」最终是落到 View 上做颜色变换的，
            // View.setForceDarkAllowed(false) 是 API 29 起就有的通道，不受应用 targetSdk 影响，
            // 前面几层（WebSettings / Activity 配置 / 页面 color-scheme）任何一个失效它仍管用。
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q && web != null) {
                web.setForceDarkAllowed(false);
            }
        } catch (Throwable e) {
            SpiderDebug.log("HikerView", "关闭 WebView 强制深色失败：%s", e.toString());
        }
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
        applyNoForceDark(settings);
        if (!TextUtils.isEmpty(ruleUa)) settings.setUserAgentString(ruleUa);
        web.setBackgroundColor(Color.parseColor(isNightMode() ? "#121212" : "#FFFFFF"));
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
                // 深色/浅色与宿主保持一致：页面里的 CSS 变量整套切换，不是只改个背景色。
                String script = "window.HikerView && window.HikerView.start({tv:" + tv
                        + ",ua:" + JSONObject.quote(ruleUa)
                        + ",theme:" + JSONObject.quote(isNightMode() ? "dark" : "light") + "})";
                view.evaluateJavascript(script, null);
                probeTheme(view);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, android.webkit.WebResourceError error) {
                if (request == null || !request.isForMainFrame()) return;
                // 电视上 WebView 是系统自带的旧内核（Android 8 常见 Chromium 60 左右），
                // 页面资源加载失败时表现为「整屏空白、一条数据都没有」，不记日志就无从判断。
                SpiderDebug.log(TAG, "hikerView 页面加载失败 code=%d desc=%s url=%s",
                        String.valueOf(error == null ? -1 : error.getErrorCode()),
                        error == null ? "" : String.valueOf(error.getDescription()),
                        request.getUrl() == null ? "" : request.getUrl().toString());
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                SpiderDebug.log(TAG, "hikerView 页面加载失败(旧回调) code=%d desc=%s url=%s", errorCode, description, failingUrl);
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
            // 主框架是 assets 里的页面本体，放行。
            if (request.isForMainFrame()) return null;
            String url = request.getUrl() == null ? "" : request.getUrl().toString();
            if (!url.startsWith("http")) return null;
            // 页面里走 http 的子资源只有站点图片（脚本与样式都在 assets 本地）。
            // 不能再死盯 Accept 含 image/：部分 WebView 不把 Accept 透到这个回调里，
            // accept 为 null 就整批放行给 WebView 自己请求，没有 Referer，防盗链站点一律空白。
            String accept = request.getRequestHeaders() == null ? null : request.getRequestHeaders().get("Accept");
            if (accept != null && !accept.isEmpty() && !accept.contains("image/") && !accept.contains("*/*")) return null;
            byte[] data = images.get(url);
            String mime = imageMimes.get(url);
            if (data == null) {
                String[] type = new String[1];
                data = fetch(url, type);
                if (data == null || data.length == 0) return null;
                mime = type[0] == null ? "" : type[0];
                // 拿回来的不是图片就交回 WebView：宁可让它自己再发一次，也不要喂错 MIME。
                if (!mime.startsWith("image/")) {
                    SpiderDebug.log(TAG, "hikerView 图片拦截跳过非图片 mime=%s url=%s", mime, url);
                    return null;
                }
                images.put(url, data);
                imageMimes.put(url, mime);
            }
            WebResourceResponse response = new WebResourceResponse(
                    TextUtils.isEmpty(mime) ? mimeOf(url) : mime, null, new ByteArrayInputStream(data));
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Cache-Control", "max-age=86400");
            response.setResponseHeaders(headers);
            return response;
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "hikerView 图片拦截失败 err=%s", e.toString());
            return null;
        }
    }

    /**
     * 代取图片：补规则 UA 与 Referer。
     *
     * <p>Referer 按海阔 {@code GlideUtil.getGlideUrl} 的语义来：规则在图片地址后缀里写
     * {@code @Referer=<值>} 就发这个值，写成 {@code @Referer=}（空）就<b>不发 Referer 头</b>。
     * 以前这里按图片自身 host 自造一个 Referer，把「明确要求空 Referer」的站点（岛那类图床）
     * 全挡了——它们只放行无 Referer 的请求。
     *
     * @param mimeOut 出参，回填服务端给的 Content-Type（已去掉 charset 后缀、转小写）
     */
    private byte[] fetch(String url, String[] mimeOut) {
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
        if (TextUtils.isEmpty(mediaHeaders.get("Referer"))) {
            String referer = HikerImageHeaders.referer(url);
            if (!TextUtils.isEmpty(referer)) builder.header("Referer", referer);
        }
        Request request = builder.build();
        try (Response response = HTTP.newCall(request).execute()) {
            if (mimeOut != null && mimeOut.length > 0) {
                String type = response.header("Content-Type", "");
                int semi = type.indexOf(';');
                if (semi > 0) type = type.substring(0, semi);
                mimeOut[0] = type.trim().toLowerCase();
            }
            ResponseBody body = response.body();
            return body == null ? null : body.bytes();
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "hikerView 图片取不到 url=%s err=%s", url, e.toString());
            return null;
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
            SpiderDebug.log(TAG, "hikerView 取规则 UA 失败 site=%s err=%s", siteKey, HikerPageSession.describe(e));
            return "";
        }
    }

    // ------------------------------------------------------------------ 焦点注入

    /**
     * 遥控方向键的兜底注入。
     *
     * <p>页面里的焦点导航（assets/hiker-view/focus.js）只在 WebView 自己持有 Android 焦点时才收得到按键。
     * 有的盒子上焦点会停在 Activity 根布局（WebView 加载完、或者从播放页回来之后），
     * 这时按方向键整页毫无反应，看着像「页面卡死」。这里在 Activity 层截一道：
     * 方向/确定键到达而 WebView 没焦点时，先把焦点注入 WebView，再让它自己处理。
     */
    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if (event.getAction() == android.view.KeyEvent.ACTION_DOWN && web != null && !web.hasFocus()) {
            switch (event.getKeyCode()) {
                case android.view.KeyEvent.KEYCODE_DPAD_UP:
                case android.view.KeyEvent.KEYCODE_DPAD_DOWN:
                case android.view.KeyEvent.KEYCODE_DPAD_LEFT:
                case android.view.KeyEvent.KEYCODE_DPAD_RIGHT:
                case android.view.KeyEvent.KEYCODE_DPAD_CENTER:
                case android.view.KeyEvent.KEYCODE_ENTER:
                    if (focusInjected++ < 3) {
                        SpiderDebug.log(TAG, "hikerView 焦点注入 WebView keyCode=%d", event.getKeyCode());
                    }
                    web.requestFocus();
                    break;
                default:
                    break;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    // ------------------------------------------------------------------ 返回

    @Override
    public void onBackPressed() {
        // 低于 Android 13 走这条；13 及以上由 onCreate 里注册的 OnBackInvokedCallback 调 backStep()。
        backStep();
    }

    /**
     * 返回动作：先问页面有没有开着的浮层（线路「请选择」弹层、图集、正文），有就让页面自己收起，
     * 这一次返回到此为止；页面说没有浮层，才退页面栈。
     *
     * <p>海阔本体里弹层是 Dialog，返回键先被 Dialog 吃掉；海阔视图把弹层画在网页里，
     * 宿主若直接退栈，就成了「点›弹出对话框后按返回，对话框还在、下面的页面先退了一层」。
     */
    private void backStep() {
        if (web != null) {
            try {
                web.evaluateJavascript(
                        "(window.HikerView&&window.HikerView.backOverlay)?(window.HikerView.backOverlay()?'1':'0'):'0'",
                        value -> {
                            if (value != null && value.contains("1")) {
                                SpiderDebug.log(TAG, "hikerView 返回：已先收起页面浮层");
                                return;
                            }
                            stepBack();
                        });
                return;
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "hikerView 返回时询问浮层失败 err=%s", HikerPageSession.describe(e));
            }
        }
        stepBack();
    }

    /**
     * 配色自证：把「页面自己算出来的颜色」和「内核的暗色偏好」记进日志。
     *
     * <p>「深色模式下简介/线路/选集变黑」这件事，只有两种可能：页面里的颜色本来就算错了，
     * 或者页面颜色是对的、被系统自动暗化又翻了一次。这两种在日志上完全不同：
     * 前者 {@code richFg} 就是深色值，后者 {@code richFg} 是浅色值但屏幕上看着是黑的。
     * 一次日志就能定性，不用再一版一版试。
     */
    private void probeTheme(WebView view) {
        try {
            String js = "(function(){var b=getComputedStyle(document.body);"
                    + "var r=document.querySelector('.rich');"
                    + "var t=document.querySelector('.txt')||document.querySelector('.celltext');"
                    + "var cell=document.querySelector('.cell');"
                    + "var font=document.querySelector('.rich font,.rich span');"
                    + "var root=getComputedStyle(document.documentElement);"
                    + "return JSON.stringify({cls:document.documentElement.className,"
                    + "bg:b.backgroundColor,fg:b.color,"
                    + "richFg:r?getComputedStyle(r).color:'-',"
                    + "txtFg:t?getComputedStyle(t).color:'-',"
                    + "cellFg:cell?getComputedStyle(cell).color:'-',"
                    + "fontFg:font?getComputedStyle(font).color:'-',"
                    + "varFg:root.getPropertyValue('--fg').trim(),"
                    + "varCellFg:root.getPropertyValue('--cell-fg').trim(),"
                    + "sheets:document.styleSheets.length,"
                    + "dark:window.matchMedia('(prefers-color-scheme: dark)').matches?1:0,"
                    + "ua:navigator.userAgent});})()";
            view.evaluateJavascript(js, value -> SpiderDebug.log(TAG, "hikerView 配色自证 night=%s %s",
                    String.valueOf(isNightMode()), value));
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "hikerView 配色自证失败 err=%s", HikerPageSession.describe(e));
        }
    }

    /**
     * 把整棵视图树的强制深色关掉。
     *
     * <p>为什么需要这么多次：targetSdk=28 的应用默认「允许系统强制深色」，
     * 深色模式下系统会逐元素反色，WebView 里的白字被翻成黑字（CSS 里的颜色其实没变，
     * 配色自证日志里 richFg 一直是 rgb(245,245,245) 就是证据）。
     * 主题属性 android:forceDarkAllowed=false 是官方开关，但个别 ROM 只认 View 级设置，
     * 所以这里对 Activity 内容树逐个 View 再设一遍。
     */
    private void disableForceDarkOnTree(android.view.View view) {
        if (view == null) return;
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            try {
                view.setForceDarkAllowed(false);
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "关闭 View 强制深色失败 cls=%s err=%s",
                        view.getClass().getSimpleName(), e.toString());
            }
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) disableForceDarkOnTree(group.getChildAt(i));
        }
    }

    /** 返回动作本体：让页面栈退一层，栈空了才退出视图。手势返回与返回键共用这一份。 */
    private void stepBack() {
        if (session == null) {
            finish();
            return;
        }
        worker.execute(() -> {
            JSONObject result;
            try {
                result = session.back();
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "hikerView 返回上一页失败 err=%s", HikerPageSession.describe(e));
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
    protected void onResume() {
        super.onResume();
        // 用户可能在系统设置里切了深浅色、或从播放器回来时宿主重设过系统栏：
        // 每次回到前台都按当前配置重新对齐一次，别让状态栏图标和底色打架。
        applyWindowTheme();
        // 主题属性 theme.forceDarkAllowed 在个别 ROM 上会被忽略，这里再对整棵视图树关一次。
        disableForceDarkOnTree(root);
        // 系统在后台切了深浅色时 onConfigurationChanged 不一定会送到这个已暂停的页面，
        // 回到前台时按真实配置补一次，保证「切了系统深色 → 回到海阔视图」立刻跟着变。
        boolean night = isNightMode();
        if (web != null && night != appliedNight) {
            appliedNight = night;
            int color = Color.parseColor(night ? "#121212" : "#FFFFFF");
            if (root != null) root.setBackgroundColor(color);
            web.setBackgroundColor(color);
            web.evaluateJavascript("window.HikerView && window.HikerView.setTheme("
                    + JSONObject.quote(night ? "dark" : "light") + ")", null);
            SpiderDebug.log(TAG, "hikerView 回到前台按系统深浅重设页面主题 night=%s", String.valueOf(night));
        }
    }

    /**
     * 已经在栈里的海阔视图被再次打开（{@link HikerViewEntry#open} 带 REORDER_TO_FRONT/SINGLE_TOP）。
     *
     * <p>同一个源：什么都不做，页面栈和滚动位置都不该因为一次重复的「进海阔视图」被重置——
     * 以前这里没有实现，二次 open 会直接新建一份，于是首页被叠成两层，返回要按两次。
     * 换了源：旧会话连同页面栈一起丢掉，按新源重建。
     */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent == null) return;
        String key = intent.getStringExtra(EXTRA_KEY);
        setIntent(intent);
        if (TextUtils.isEmpty(key) || TextUtils.equals(key, siteKey)) {
            SpiderDebug.log(TAG, "hikerView 重复打开同一源，保持当前页面 site=%s", siteKey);
            return;
        }
        SpiderDebug.log(TAG, "hikerView 切换源 %s -> %s，按新源重建", siteKey, key);
        HikerPageSession.release(siteKey);
        recreate();
    }

    @Override
    protected void onDestroy() {
        HikerViewEntry.unregister(siteKey, this);
        if (web != null) {
            web.removeJavascriptInterface("hikerHost");
            web.stopLoading();
            web.destroy();
        }
        // 只有用户真的离开（finish）才丢会话：播放器把 Activity 顶到后台时被系统回收的情况，
        // isFinishing() 是 false，会话要留着，重建后靠它恢复页面栈（返回才能逐级退回）。
        if (isFinishing()) HikerPageSession.release(siteKey);
        bridge = null;
        worker.shutdownNow();
        super.onDestroy();
    }

}
