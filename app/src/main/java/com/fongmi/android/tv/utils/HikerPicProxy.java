package com.fongmi.android.tv.utils;

import android.text.TextUtils;
import android.webkit.WebResourceResponse;

import com.github.catvod.crawler.SpiderDebug;
import com.fongmi.android.tv.plugin.hiker.HikerImageTranscoder;
import com.fongmi.hiker.engine.HikerEngine;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 规则图片的宿主代取（source set {@code main}，双端共用）。
 *
 * <p>规则站的图集/正文插图在页面里以 {@code <img src="https://…@Referer=…@js=…">} 出现：
 * 地址后缀里既有防盗链要用的请求头，又有「按行打乱再拼回来」的解密脚本。WebView / 浏览器
 * 自己是发不出这些头的，{@code @js=} 更不会被执行；直接把这些长地址塞进 {@code img.src}
 * 的结果就是整屏空白（漫画站点尤其明显——每张都是密文）。
 *
 * <p>所以页面只拿一个短令牌：{@code readerpic://img?t=<token>}，真实地址、请求头、解密脚本
 * 只留在本类的表里，由 WebView 拦截器取图 + 解密后把「能看的字节」还给页面。
 *
 * <p>这条通路原先只写在阅读器（{@code WebReaderActivity}）里，海阔视图的图集浮层又自己写了
 * 一套「原地址直塞 img.src」，同一件事两份实现、其中一份是坏的（图集浮层全黑）。现在两边
 * 都走这里，不再各写一份。
 *
 * <p>令牌只接受本进程登记过的条目，页面脚本无法拿它当「任意地址取回代理」（否则可探测回环
 * 地址、伪造 Referer）。
 */
public final class HikerPicProxy {

    /** 页面里可用的取图 scheme。WebView 的 shouldInterceptRequest 能拦到它。 */
    public static final String SCHEME = "readerpic://";

    private static final String TAG = "HikerPicProxy";

    /** 单张图片读入上限（16MB）：漫画单页远小于此，超过视为异常响应。 */
    private static final long MAX_IMAGE_BYTES = 16L * 1024 * 1024;

    /** 上限只是防长时间运行无限涨：连续无缝翻章时旧章的图还挂在 DOM 上，不能按次清表。 */
    private static final int MAX_TOKENS = 1200;

    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build();

    private static final SecureRandom RANDOM = new SecureRandom();

    /** token → {净地址, 请求头 JSON, 解密脚本}。 */
    private static final Map<String, String[]> TOKENS = new ConcurrentHashMap<>();
    private static final ArrayDeque<String> ORDER = new ArrayDeque<>();

    private HikerPicProxy() {
    }

    /** 这个地址是不是本类发出去的取图令牌。 */
    public static boolean isProxy(String url) {
        return url != null && url.startsWith(SCHEME);
    }

    /**
     * 一条规则图片链接 → 页面能直接用的地址。
     *
     * <p>地址后缀（{@code @Referer=} / {@code @User-Agent=} / {@code @Cookie=} /
     * {@code @headers={…}} / {@code @js=…}）按 hiker 的链接语义拆开：
     * {@code hiker://files/} 转本机绝对路径（拦截器取不了 file://），
     * 干净地址直接给页面（省一次代理），带头/带解密脚本的换成令牌。
     *
     * <p>{@code @js=} 必须留下来：漫画站的每张图都是「按行打乱 + 逐张解密」的，切掉脚本等于
     * 交给页面一张乱序的图（图上一条条错位，或者干脆整张空白）。
     */
    public static String linkOf(String link) {
        if (TextUtils.isEmpty(link)) return "";
        String u = link.trim();
        if (u.isEmpty()) return "";
        if (u.startsWith("//")) u = "https:" + u;
        String js = HikerEngine.jsOfLink(u);
        String clean = HikerEngine.urlOfLink(u);
        Map<String, String> headers = HikerEngine.headersOfLink(u);
        if (clean.isEmpty()) return "";
        if (clean.startsWith("hiker://files/")) {
            // 本机文件不归拦截器管（OkHttp 取不了 file://），直接转成绝对路径给页面
            return HikerEngine.localImageUrl(clean);
        }
        if (js.isEmpty() && headers.isEmpty()) return clean;
        return SCHEME + "img?t=" + register(clean, headers, js);
    }

    /** 登记一条图片地址（含请求头与解密脚本），返回本进程内有效的 token。 */
    private static String register(String url, Map<String, String> headers, String js) {
        byte[] raw = new byte[16];
        RANDOM.nextBytes(raw);
        StringBuilder token = new StringBuilder(32);
        for (byte b : raw) token.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
        String headersJson = "";
        if (headers != null && !headers.isEmpty()) {
            try {
                headersJson = new JSONObject(headers).toString();
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "请求头序列化失败，按无头处理 err=%s", e.toString());
            }
        }
        TOKENS.put(token.toString(), new String[]{url, headersJson, js == null ? "" : js});
        synchronized (ORDER) {
            ORDER.addLast(token.toString());
            while (ORDER.size() > MAX_TOKENS) {
                String oldest = ORDER.pollFirst();
                if (oldest != null) TOKENS.remove(oldest);
            }
        }
        return token.toString();
    }

    /**
     * 拦截 {@code readerpic://} 令牌：用 OkHttp 带上规则给的头取图，需要解密（{@code @js=}）的
     * 再跑一遍规则的解密脚本，最后把「能看的字节」还给 WebView。
     *
     * <p>返回 {@code null} 表示这一张宿主给不了（未登记的 token、取不到、读超限）：调用方应
     * 让这张图自己失败（唯一域名级问题），不要回退到「把密文交给页面」——那只会显示乱码。
     */
    public static WebResourceResponse respond(String proxyUrl) {
        Response resp = null;
        try {
            android.net.Uri u = android.net.Uri.parse(proxyUrl);
            String token = u.getQueryParameter("t");
            if (TextUtils.isEmpty(token)) return null;
            String[] entry = TOKENS.get(token);
            if (entry == null) {
                SpiderDebug.log(TAG, "取图令牌未登记（页面缓存了旧地址或进程重启） token=%s", token);
                return null;
            }
            String realUrl = entry[0];
            if (TextUtils.isEmpty(realUrl)) return null;
            Map<String, String> headers = new HashMap<>();
            if (entry.length > 1 && !TextUtils.isEmpty(entry[1])) {
                try {
                    JSONObject json = new JSONObject(entry[1]);
                    for (java.util.Iterator<String> it = json.keys(); it.hasNext(); ) {
                        String key = it.next();
                        headers.put(key, json.optString(key, ""));
                    }
                } catch (Throwable e) {
                    SpiderDebug.log(TAG, "请求头解析失败，按无头取图 url=%s", brief(realUrl));
                }
            }
            String js = entry.length > 2 && entry[2] != null ? entry[2] : "";
            Request.Builder rb = new Request.Builder().url(realUrl);
            if (!headers.containsKey("User-Agent")) {
                rb.header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36");
            }
            for (Map.Entry<String, String> one : headers.entrySet()) {
                if (one.getKey() == null || one.getValue() == null) continue;
                rb.header(one.getKey(), one.getValue());
            }
            resp = CLIENT.newCall(rb.build()).execute();
            if (!resp.isSuccessful() || resp.body() == null) {
                SpiderDebug.log(TAG, "取图失败 code=%d url=%s", resp.code(), brief(realUrl));
                return null;
            }
            // 限长读取：URL 来自第三方 spider，服务端可能一直吐数据或谎报 Content-Length，
            // 无上限的 bytes() 会把 WebView 的拦截线程 OOM 掉。
            long declared = resp.body().contentLength();
            if (declared > MAX_IMAGE_BYTES) {
                SpiderDebug.log(TAG, "取图超限 declared=%d url=%s", declared, brief(realUrl));
                return null;
            }
            ResponseBody body = resp.body();
            byte[] bytes = readCapped(body.byteStream(), MAX_IMAGE_BYTES);
            if (bytes == null || bytes.length == 0) {
                SpiderDebug.log(TAG, "取图读入为空或超限 url=%s", brief(realUrl));
                return null;
            }
            // 密文跳过取图阶段的格式判定，解完再判（解之前它既不是 PNG 也不是 JPEG）
            if (!js.isEmpty()) {
                byte[] plain = HikerPicDecode.decode(js, bytes, headers, realUrl);
                if (plain != null && plain.length > 0) {
                    SpiderDebug.log(TAG, "图片解密 url=%s len=%d->%d", brief(realUrl), bytes.length, plain.length);
                    bytes = plain;
                } else {
                    // 解不出来就按原字节交给页面（与原阅读器实现一致）：有些站点的 @js= 只是
                    // 「没加密就原样返回」，判成失败会把本来能看的图挡掉。解不开的那张会显示成
                    // 乱码/空白，但这条日志能把「站点改了解密算法」指认出来。
                    SpiderDebug.critical(TAG, "图片解密失败，按原图交给页面 url=%s len=%d", brief(realUrl), bytes.length);
                }
            }
            // Content-Type 可能带 "; charset=..."，WebResourceResponse 只接受纯 mime；
            // 解密后的字节服务端 Content-Type 已经不可信，按字节头定格式。
            String mime = HikerImageTranscoder.sniffMime(bytes);
            if (TextUtils.isEmpty(mime)) {
                mime = resp.header("Content-Type", "image/jpeg");
                int semi = mime == null ? -1 : mime.indexOf(';');
                if (semi > 0) mime = mime.substring(0, semi).trim();
            }
            return new WebResourceResponse(mime, null, new ByteArrayInputStream(bytes));
        } catch (Throwable e) {
            SpiderDebug.critical(TAG, "代取图片失败 url=%s err=%s", brief(proxyUrl), e.toString());
            return null;
        } finally {
            if (resp != null) {
                try {
                    resp.close();
                } catch (Throwable ignore) {
                }
            }
        }
    }

    /** 读取至多 limit 字节；超出返回 null（视为异常内容，不渲染）。 */
    private static byte[] readCapped(InputStream in, long limit) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
            byte[] buf = new byte[8192];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > limit) return null;
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (Throwable e) {
            return null;
        }
    }

    /** 日志里只留地址主干：漫画图地址带超长签名与脚本，整串打出来会把日志冲爆。 */
    private static String brief(String url) {
        if (url == null) return "";
        int cut = url.indexOf("@js=");
        if (cut > 0) url = url.substring(0, cut);
        int query = url.indexOf('?');
        if (query > 0) url = url.substring(0, query);
        return url.length() > 120 ? url.substring(0, 120) + "…" : url;
    }
}
