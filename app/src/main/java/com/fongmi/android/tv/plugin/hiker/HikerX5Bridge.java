package com.fongmi.android.tv.plugin.hiker;

import android.text.TextUtils;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import com.fongmi.hiker.compat.HikerFiles;
import com.fongmi.hiker.service.parser.JSEngine;

import com.github.catvod.crawler.SpiderDebug;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 内嵌网页块（{@code x5_webview_single}）里那份 html 用的 {@code fba} 接口。
 *
 * <p>海阔本体把 x5 块做成「同一个窗口里的一个 WebView」，网页里直接调 {@code fba.*} 就能拿到列表页
 * 写下的变量（{@code putVar}）、打开下一层、回报高度。宿主这边是 HTML 层的一个 {@code <iframe>}，
 * iframe 里没有那套对象，规则带的轮播组件（SlideX 等）一进来就 {@code fba.getVar} 抛空，
 * 整块只剩一个白框。这里把同一份接口按原语义挂上去：
 * <ul>
 *   <li>{@code getVar / putVar}：接 {@code JSEngine} 的页面变量表（与规则脚本里 getVar/putVar 同一张表）；</li>
 *   <li>{@code open(json)}：按 {@code HikerPageSession#openFromWebBlock} 走与点击完全相同的分发；</li>
 *   <li>{@code refreshPage / refreshX5Desc}：转交页面自己的重算与重定高；</li>
 *   <li>{@code request / writeFile}：只认本地文件（{@code hiker://files}、{@code file://}），
 *       轮播用它读自己下载的配置；http 不在这里代取。</li>
 * </ul>
 *
 * <p>与 {@link HikerViewBridge}（页面协议 {@code hikerHost}）是两套对象：那套是宿主自己的渲染层用的，
 * 这套是规则网页块里的脚本用的，名字必须是 {@code fba}（规则源码里写死的就是它）。
 */
public class HikerX5Bridge {

    private static final String TAG = "hiker";

    private final WebView web;
    private final HikerPageSession session;
    private final HikerViewBridge.Host host;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    public HikerX5Bridge(WebView web, HikerPageSession session, HikerViewBridge.Host host) {
        this.web = web;
        this.session = session;
        this.host = host;
    }

    public void destroy() {
        worker.shutdownNow();
    }

    // ---------------------------------------------------------------- 变量

    @JavascriptInterface
    public String getVar(String name) {
        String value = JSEngine.getInstance().pageVarText(name);
        SpiderDebug.log(TAG, "x5 fba.getVar %s len=%d", name, value == null ? 0 : value.length());
        return value == null ? "" : value;
    }

    @JavascriptInterface
    public void putVar(String name, String value) {
        JSEngine.getInstance().setPageVarText(name, value);
        SpiderDebug.log(TAG, "x5 fba.putVar %s len=%d", name, value == null ? 0 : value.length());
    }

    @JavascriptInterface
    public void log(String message) {
        if (TextUtils.isEmpty(message)) return;
        SpiderDebug.log(TAG, "x5 fba.log %s", message.length() > 2000 ? message.substring(0, 2000) : message);
    }

    // ---------------------------------------------------------------- 文件

    /**
     * 读本地文件。规则把配置/缓存落在 {@code hiker://files} 下，轮播用 {@code request(...)} 读回来。
     *
     * <p>http 不代取：这块的语义是「读本地文件」，改成网络请求会把「文件没下载」掩盖成「网速慢」。
     */
    @JavascriptInterface
    public String request(String url) {
        if (TextUtils.isEmpty(url)) return "";
        if (!(url.startsWith("hiker://files/") || url.startsWith("file://") || url.startsWith("/"))) {
            SpiderDebug.log(TAG, "x5 fba.request 只支持本地文件，按空串返回 url=%s", brief(url));
            return "";
        }
        String text = HikerFiles.read(url);
        SpiderDebug.log(TAG, "x5 fba.request %s len=%d", brief(url), text == null ? 0 : text.length());
        return text == null ? "" : text;
    }

    @JavascriptInterface
    public boolean writeFile(String path, String content) {
        if (TextUtils.isEmpty(path)) return false;
        boolean ok = HikerFiles.write(path, content == null ? "" : content);
        SpiderDebug.log(TAG, "x5 fba.writeFile %s ok=%s len=%d", brief(path), ok,
                content == null ? 0 : content.length());
        return ok;
    }

    // ---------------------------------------------------------------- 打开与刷新

    /**
     * 网页块里点一张图：{@code fba.open(JSON.stringify({rule,title,url,extra,…}))}。
     *
     * <p>宿主侧没有「另开一个带规则的窗口」这回事，语义就落在「按这条地址打开」上：
     * 交给会话的同一条分发，详情/二级目录/播放的判据全在那边，页面只负责把结果重绘。
     */
    @JavascriptInterface
    public void open(String json) {
        if (TextUtils.isEmpty(json)) {
            SpiderDebug.log(TAG, "x5 fba.open 收到空参数，忽略");
            return;
        }
        String url;
        String title;
        try {
            JSONObject object = new JSONObject(json);
            url = object.optString("url");
            title = object.optString("title");
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "x5 fba.open 参数不是 JSON，忽略 err=%s", HikerPageSession.describe(e));
            return;
        }
        if (TextUtils.isEmpty(url)) {
            SpiderDebug.log(TAG, "x5 fba.open 没给地址，忽略 title=%s", title);
            return;
        }
        SpiderDebug.log(TAG, "x5 fba.open title=%s url=%s", title, brief(url));
        busy(true);
        worker.execute(() -> {
            JSONObject result;
            try {
                result = session == null ? error("源已失效，请返回重进") : session.openFromWebBlock(url, title);
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "x5 fba.open 分发失败 url=%s err=%s", brief(url), HikerPageSession.describe(e));
                result = error("这条地址打不开：" + e.getMessage());
            }
            deliver(result);
        });
    }

    /** 轮播里「换一张就重算这一页」：与列表里 refreshPage 同义。 */
    @JavascriptInterface
    public void refreshPage(String arg) {
        SpiderDebug.log(TAG, "x5 fba.refreshPage arg=%s", arg);
        eval("window.HikerView && window.HikerView.refresh ? window.HikerView.refresh() : 0");
    }

    /** 轮播按实际图片算出块高后回报 {@code "list&&292"}：页面只重定这一块的高度。 */
    @JavascriptInterface
    public void refreshX5Desc(String desc) {
        SpiderDebug.log(TAG, "x5 fba.refreshX5Desc %s", desc);
        eval("window.HikerView && window.HikerView.x5Resize ? window.HikerView.x5Resize("
                + JSONObject.quote(desc == null ? "" : desc) + ") : 0");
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
        if (view == null) return;
        view.post(() -> view.evaluateJavascript(script, null));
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
