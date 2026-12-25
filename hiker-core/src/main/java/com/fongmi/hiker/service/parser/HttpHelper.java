package com.fongmi.hiker.service.parser;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.fongmi.hiker.compat.HikerLog;
import com.fongmi.hiker.utils.StringUtil;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.Headers;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * hiker 的 JS fetch 后端。
 *
 * <p>原实现基于 okgo，这里换成 webhtv 已在用的 OkHttp，但**选项语义保持原样**：
 * {@code headers/header}、{@code method}（GET/POST/PUT/HEAD）、{@code body}（String 原样 / 对象转 JSON，
 * 非 PUT/GET/HEAD 时自动升级为 POST）、{@code charset}（从 content-type 的 charset= 或 charst= 取）、
 * {@code redirect}、{@code timeout}、{@code toHex}、{@code withHeaders}、{@code onlyHeaders}、
 * {@code withStatusCode}；hiker:// 等私有协议先交给 {@link RuleFetchDelegate}，由它返回内容或 false。
 */
public class HttpHelper {

    public static final ThreadLocal<Map<String, Object>> threadMap = new ThreadLocal<>();

    /**
     * 与 webhtv 自身的网络超时统一（catvod 的 {@code OkHttp.TIMEOUT} 是 30s）。
     * 海阔原实现是 okgo 默认 10s，跨境/弱网源上 10s 常常连不上（api.hclyz.com 就报过
     * 连接 10s 超时），跟着 webhtv 走 30s，规则里显式写了 {@code timeout} 的仍按规则的来。
     */
    private static final long DEFAULT_TIMEOUT_SECONDS = 30;
    private static volatile OkHttpClient redirectClient;
    private static volatile OkHttpClient noRedirectClient;

    public interface HeadersInterceptor {
        /** 返回 false 表示已拦截：不再读 body。 */
        boolean intercept(Map<String, List<String>> headers);
    }

    public interface RuleFetchDelegate {
        Object fetch(String path, boolean toHex);
    }

    public static final class FetchResponse {
        String realUrl;
        Map<String, List<String>> headers;
        int statusCode;
        String error;
        String fetchResult;
    }

    public static String get(String url, Map<String, String> headers) {
        Map<String, Object> options = new HashMap<>();
        options.put("headers", headers);
        return fetch(url, options);
    }

    public static String post(String url, Map<String, String> headers) {
        Map<String, Object> options = new HashMap<>();
        options.put("headers", headers);
        options.put("method", "POST");
        return fetch(url, options);
    }

    @SuppressWarnings("unchecked")
    /**
     * 把链接后缀（方法/编码/头表）并进这次请求的选项里。
     *
     * <p>优先级按海阔的取法：链接里显式写的头（{@code ;{User-Agent@…}}）盖过调用方给的默认头，
     * 但调用方明确给的 {@code method}/{@code body} 不被后缀改写——{@code fetch(url, {method:'POST'})}
     * 是 JS 里主动指定的，语义比地址后缀更强；相反，后缀写 post 时 query 要搬到 body 里。
     */
    private static Map<String, Object> mergeOptions(Map<String, Object> op, com.fongmi.hiker.utils.LinkOptions link) {
        Map<String, Object> merged = op == null ? new HashMap<String, Object>() : new HashMap<String, Object>(op);
        Map<String, String> headers = new LinkedHashMap<>();
        Object existing = merged.containsKey("headers") ? merged.get("headers") : merged.get("header");
        if (existing instanceof Map) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) existing).entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                headers.put(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
            }
        }
        headers.putAll(link.headers);
        if (!headers.isEmpty()) {
            merged.put("headers", headers);
            merged.remove("header");
        }
        if (link.isPost() && !merged.containsKey("body")) {
            merged.put("method", "POST");
            if (!isEmpty(link.body)) merged.put("body", link.body);
        } else if (link.method != null && !merged.containsKey("method")) {
            merged.put("method", link.method);
        }
        if (link.charset != null && !merged.containsKey("charset")) merged.put("charset", link.charset);
        return merged;
    }

    public static String fetch(String url, Map<String, Object> op) {
        return fetch(url, op, null, (path, toHex) -> false);
    }

    @SuppressWarnings("unchecked")
    /**
     * 同一站点两次请求的最小间隔。海阔原实现没有节流，规则一被宿主多线程跑起来就会连发
     * （实测翻页时 30 秒内打了 11 个页面请求，之后就被站点按 IP 断连）；这里给每个 host 兜一个
     * 最小间隔，把突发抹平，代价只是每页多几百毫秒。
     */
    private static final long SITE_MIN_GAP_MS = 400L;
    /** 排队上限：并发请求多时不让某个请求等到天荒地老，超过就按上限等，剩下的靠调用方超时兜。 */
    private static final long MAX_THROTTLE_WAIT_MS = 1500L;
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> LAST_HOST_FETCH = new java.util.concurrent.ConcurrentHashMap<>();

    private static String hostOf(String url) {
        if (isEmpty(url)) return null;
        try {
            String host = java.net.URI.create(url).getHost();
            return host == null ? null : host.toLowerCase();
        } catch (Throwable e) {
            return null;
        }
    }

    private static void throttle(String url) {
        String host = hostOf(url);
        if (host == null) return;
        long wait;
        synchronized (LAST_HOST_FETCH) {
            Long last = LAST_HOST_FETCH.get(host);
            long now = System.currentTimeMillis();
            wait = last == null ? 0 : SITE_MIN_GAP_MS - (now - last);
            if (wait < 0) wait = 0;
            // 先把这个 host 的下一个可发时刻预定下来，睡眠放到锁外面：
            // 并发线程（分类翻页是多线程的）也能排成间隔均匀的队，而不是同时醒来一起打。
            LAST_HOST_FETCH.put(host, now + wait);
        }
        if (wait > MAX_THROTTLE_WAIT_MS) wait = MAX_THROTTLE_WAIT_MS;
        if (wait > 0) {
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public static String fetch(String url, Map<String, Object> op, HeadersInterceptor headersInterceptor, RuleFetchDelegate ruleFetchDelegate) {
        if (isEmpty(url)) return "";
        // 链接后缀：http://x/a?b=1;POST;gbk;{User-Agent@…}
        // 方法、编码、头表都要真的生效，不能当成地址的一部分发出去（见 LinkOptions 说明）。
        com.fongmi.hiker.utils.LinkOptions link = com.fongmi.hiker.utils.LinkOptions.parse(url);
        if (link.hasOptions) {
            url = link.url;
            op = mergeOptions(op, link);
        } else if (url.indexOf('{') < 0) {
            // 没有后缀时也要还原冲突字符：手册的例子就是
            // http://qxkkk.cn/movie.php?m=/fyclass/list.php？？rank=fyyear&page=fypage
            // —— 参数值里要带一个真问号，只能写成全角「？？」。海阔在 HttpParser.get 里统一还原。
            // 带 { … } 的不动：那是头表，头表内部的分号由 getHeaders 自己还原。
            url = com.fongmi.hiker.utils.StringUtil.decodeConflictStr(url);
        }
        throttle(url);
        long start = System.currentTimeMillis();
        try {
            Map<String, String> headerMap = null;
            boolean withHeaders = false;
            boolean withStatusCode = false;
            boolean redirect = true;
            boolean toHex = false;
            boolean onlyHeaders = false;
            boolean followRedirect = true;
            int timeout = -1;
            String charset = null;
            String method = "GET";
            String body = null;

            if (op != null) {
                headerMap = (Map<String, String>) op.get("headers");
                if (headerMap == null) headerMap = (Map<String, String>) op.get("header");
                withHeaders = readBool(op, "withHeaders", false);
                onlyHeaders = readBool(op, "onlyHeaders", false);
                withStatusCode = readBool(op, "withStatusCode", false);
                redirect = readBool(op, "redirect", true);
                toHex = readBool(op, "toHex", false);
                if (op.containsKey("timeout")) {
                    try {
                        timeout = Integer.parseInt(JSON.toJSONString(op.get("timeout")));
                    } catch (Exception ignored) {
                    }
                }
            }
            if (onlyHeaders) withHeaders = true;

            // hiker:// 等私有协议：交给调用方的委托，返回 String 即最终结果
            Object hiker = ruleFetchDelegate == null ? false : ruleFetchDelegate.fetch(url, toHex);
            if (hiker instanceof String) return (String) hiker;

            if (op != null) {
                if (headerMap != null) {
                    String contentType = firstNotEmpty(headerMap.get("content-type"), headerMap.get("Content-Type"), headerMap.get("Content-type"));
                    if (!isEmpty(contentType)) {
                        String[] parts = contentType.split("charset=");
                        if (parts.length > 1) charset = parts[1].trim();
                        else {
                            // hiker 历史拼写错误 charst= 也要认
                            String[] legacy = contentType.split("charst=");
                            if (legacy.length > 1) charset = legacy[1].trim();
                        }
                    }
                    if (headerMap.containsKey("body")) body = headerMap.get("body");
                }
                Object m = op.get("method");
                if (m instanceof String) method = (String) m;
                Object b = op.get("body");
                if (b instanceof String) {
                    body = (String) b;
                } else if (b != null) {
                    if (!"PUT".equalsIgnoreCase(method) && !"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)) method = "POST";
                    body = JSON.toJSONString(b);
                }
            }

            String contentType = headerMap == null ? null : firstNotEmpty(headerMap.get("content-type"), headerMap.get("Content-Type"), headerMap.get("Content-type"));
            if (isEmpty(charset) && op != null) {
                // 链接后缀里的编码段（…;get;gbk;{…}）。content-type 没写 charset 的站点全靠它，
                // 少了这一段 GBK 页面会被当成 UTF-8 解出满屏乱码，DOM 规则再准也取不到东西。
                Object cs = op.get("charset");
                if (cs instanceof String) charset = (String) cs;
            }
            Request.Builder builder = new Request.Builder().url(fixUrl(url));
            Headers.Builder hb = new Headers.Builder();
            if (headerMap != null) {
                for (Map.Entry<String, String> entry : headerMap.entrySet()) {
                    if (entry.getKey() == null || entry.getValue() == null) continue;
                    if ("body".equalsIgnoreCase(entry.getKey())) continue;
                    try {
                        hb.add(entry.getKey(), entry.getValue());
                    } catch (Exception ignored) {
                    }
                }
            }
            builder.headers(hb.build());

            RequestBody requestBody = null;
            if ("HEAD".equalsIgnoreCase(method)) {
                withHeaders = true;
            }
            if ("POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method)) {
                requestBody = buildBody(body, contentType, charset);
            }
            builder.method(method == null ? "GET" : method.toUpperCase(), requestBody);

            OkHttpClient client = client(followRedirect && redirect, timeout);
            Request request = builder.build();
            // 海阔原实现是 10s 超时 + 不重试（okgo retryCount(0)）。实测弱网/跨境源经常第一次
            // 卡在 TCP 连接超时、再点一次就好，所以只对无副作用的 GET 多发一次，POST/PUT 不动。
            boolean retryable = !("POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method));
            int attempts = retryable ? 2 : 1;
            IOException lastError = null;
            for (int attempt = 1; attempt <= attempts; attempt++) {
                try (Response response = client.newCall(request).execute()) {
                    FetchResponse fetchResponse = new FetchResponse();
                    fetchResponse.realUrl = response.request().url().toString();
                    fetchResponse.statusCode = response.code();
                    fetchResponse.headers = response.headers().toMultimap();
                    boolean blocked = false;
                    if (headersInterceptor != null) blocked = !headersInterceptor.intercept(fetchResponse.headers);
                    if (!onlyHeaders && !blocked) {
                        ResponseBody responseBody = response.body();
                        if (responseBody != null) {
                            byte[] bytes = responseBody.bytes();
                            fetchResponse.fetchResult = toHex ? bytesToHex(bytes) : decode(bytes, charset);
                        }
                    }
                    if (withHeaders || withStatusCode) {
                        JSONObject json = new JSONObject();
                        json.put("body", fetchResponse.fetchResult);
                        json.put("headers", fetchResponse.headers);
                        json.put("url", fetchResponse.realUrl);
                        json.put("statusCode", fetchResponse.statusCode);
                        json.put("error", fetchResponse.error);
                        return json.toJSONString();
                    }
                    HikerLog.d("fetch 用时 %dms：%s", System.currentTimeMillis() - start, url);
                    return fetchResponse.fetchResult == null ? "" : fetchResponse.fetchResult;
                } catch (IOException e) {
                    lastError = e;
                    // 页面超时后引擎会中断本线程（runPageJs 计时到了就收手）：这时再重试没有意义，
                    // 只会在中断状态上立刻抛 interrupted，把一次超时变成两条失败噪音。
                    if (Thread.currentThread().isInterrupted()) break;
                    if (attempt < attempts) {
                        HikerLog.w("fetch 连接失败，重试 1 次：%s %s", url, String.valueOf(e.getMessage()));
                        try {
                            Thread.sleep(300);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
            }
            HikerLog.e(lastError, "fetch failed url=%s", url);
            return "";
        } catch (Throwable e) {
            HikerLog.e(e);
            return "";
        }
    }

    private static RequestBody buildBody(String body, String contentType, String charset) {
        Charset cs = safeCharset(charset);
        if (isEmpty(body)) return RequestBody.create(new byte[0], null);
        if (contentType != null && contentType.contains("application/json")) {
            MediaType type = MediaType.parse(contentType);
            return RequestBody.create(body.getBytes(cs == null ? StandardCharsets.UTF_8 : cs), type);
        }
        if ((body.startsWith("{") && body.endsWith("}")) || (body.startsWith("[") && body.endsWith("]"))) {
            return RequestBody.create(body.getBytes(cs == null ? StandardCharsets.UTF_8 : cs), MediaType.parse("application/json;charset=utf-8"));
        }
        // 表单：a=1&b=2
        // 编码按链接后缀/接口给的 charset（GBK 站点的中文参数得用 GBK 转义），没给才用 UTF-8。
        Charset form = cs == null ? StandardCharsets.UTF_8 : cs;
        StringBuilder sb = new StringBuilder();
        for (String form1 : body.split("&")) {
            int split = form1.indexOf('=');
            if (split <= 0) continue;
            if (sb.length() > 0) sb.append('&');
            sb.append(URLEncoder.encode(form1.substring(0, split), form));
            sb.append('=');
            sb.append(URLEncoder.encode(form1.substring(split + 1), form));
        }
        return RequestBody.create(sb.toString().getBytes(form), MediaType.parse("application/x-www-form-urlencoded"));
    }

    private static String decode(byte[] bytes, String charset) {
        Charset cs = safeCharset(charset);
        if (cs == null) return new String(bytes, StandardCharsets.UTF_8);
        return new String(bytes, cs);
    }

    private static Charset safeCharset(String charset) {
        if (isEmpty(charset)) return null;
        try {
            return Charset.forName(charset.trim().replace("\"", ""));
        } catch (Throwable e) {
            return null;
        }
    }

    private static String fixUrl(String url) {
        return url.startsWith("//") ? "http:" + url : url;
    }

    private static boolean readBool(Map<String, Object> op, String key, boolean def) {
        if (!op.containsKey(key)) return def;
        try {
            return (Boolean) op.get(key);
        } catch (Exception e) {
            return def;
        }
    }

    private static String firstNotEmpty(String... values) {
        for (String v : values) if (!isEmpty(v)) return v;
        return null;
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static OkHttpClient client(boolean followRedirect, int timeoutSeconds) {
        long timeout = timeoutSeconds > 0 ? timeoutSeconds : DEFAULT_TIMEOUT_SECONDS;
        if (followRedirect && timeoutSeconds <= 0 && redirectClient != null) return redirectClient;
        OkHttpClient client = new OkHttpClient.Builder()
                // 只用 HTTP/1.1：这类片站大多挂在 Cloudflare 后面，ALPN 协商到 h2 后
                // 服务端常不吐数据帧，客户端只能干等到读超时（实测同一地址
                // --http1.1 约 2.9s 拿到 26431 字节，走 h2 则 30 秒零字节、
                // 报 InterruptedIOException: Http2Stream.waitForIo）。禁用 h2 后
                // 抓取耗时和「海阔视界里 1~2 秒」对齐。
                .protocols(java.util.Collections.singletonList(okhttp3.Protocol.HTTP_1_1))
                .followRedirects(followRedirect)
                .followSslRedirects(followRedirect)
                .connectTimeout(timeout, TimeUnit.SECONDS)
                .readTimeout(timeout, TimeUnit.SECONDS)
                .writeTimeout(timeout, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build();
        if (followRedirect && timeoutSeconds <= 0) redirectClient = client;
        if (!followRedirect) noRedirectClient = client;
        return client;
    }

    public static OkHttpClient getNoRedirectHttpClient() {
        if (noRedirectClient == null) client(false, 0);
        return noRedirectClient;
    }

    public static void addTagForThread(Object tag) {
        Map<String, Object> map = threadMap.get();
        if (map == null) {
            map = new LinkedHashMap<>();
            threadMap.set(map);
        }
        map.put("tag", tag);
    }

    public static Object getTagFromThread() {
        Map<String, Object> map = threadMap.get();
        return map == null ? null : map.get("tag");
    }

    public static void cancelByTag(Object tag) {
        // OkHttp 侧按 call 取消，这里只清线程标记；JS 规则不依赖真正的取消语义
        Map<String, Object> map = threadMap.get();
        if (map != null) map.remove("tag");
    }

    public static Map<String, Object> generatePostOps(Map<String, Object> op) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (op != null) result.putAll(op);
        result.put("method", "POST");
        return result;
    }

    public static String buildParamStr(JSONObject jsonObject) {
        StringBuilder sb = new StringBuilder();
        for (String key : jsonObject.keySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(key).append('=').append(paramValue(jsonObject.get(key)));
        }
        return sb.toString();
    }

    /**
     * 参数值的字符串形态。
     *
     * <p>规则里的数字来自 JS，而 JS 只有一种数字（double），到了 Java 侧就是 {@code 3.0}。
     * 直接 {@code getString} 会拼出 {@code page=3.0}，站点只认 {@code page=3}：
     * 实测某个站点对 {@code page=2.0/3.0} 一律返回**第 1 页**，于是原生列表和网页端都表现为
     * 「翻页内容重复、翻不动」。整数值必须按整数输出，带小数的原样保留。
     */
    private static String paramValue(Object value) {
        if (value == null) return "";
        if (value instanceof Number) {
            double d = ((Number) value).doubleValue();
            if (!Double.isNaN(d) && !Double.isInfinite(d) && d == Math.rint(d)) {
                return String.valueOf((long) d);
            }
            return String.valueOf(d);
        }
        return String.valueOf(value);
    }

    public static String arrayToString(String[] list, int fromIndex, String cha) {
        return arrayToString(list, fromIndex, list.length, cha);
    }

    public static String arrayToString(String[] list, int fromIndex, int endIndex, String cha) {
        if (list == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = fromIndex; i < endIndex && i < list.length; i++) {
            if (sb.length() > 0) sb.append(cha);
            sb.append(list[i]);
        }
        return sb.toString();
    }

    public static boolean isEmpty(Collection<?> collection) {
        return collection == null || collection.isEmpty();
    }

    public static boolean isNotEmpty(Collection<?> collection) {
        return !isEmpty(collection);
    }

    public static boolean isEmpty(CharSequence str) {
        return str == null || str.length() == 0;
    }

    public static List<String> newList(String... values) {
        List<String> list = new ArrayList<>();
        for (String v : values) list.add(v);
        return list;
    }
}
