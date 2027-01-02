package com.fongmi.hiker.service.parser;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import com.fongmi.hiker.compat.HikerLog;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 规则脚本里 {@code new Packages.java.net.URL(u).openConnection()} 拿到的连接对象。
 *
 * <p>为什么要有这一层：海阔的规则（如什锦铺的 {@code FQ_hget}）不经过宿主的 {@code fetch/request}，
 * 而是**自己**用 {@code java.net.URL} 建连接。这条路的返回对象是平台内部实现类
 * （桌面 JDK 是 {@code sun.net.www.protocol.https.HttpsURLConnectionImpl}，Android 是
 * {@code com.android.okhttp.internal.huc.HttpsURLConnectionImpl}），Rhino 要靠反射去调它的方法：
 * 实测 rhino 1.7.13 在桌面直接 {@code IllegalAccessException}（模块不导出该包），换 1.8.1 就能跑
 * —— 也就是说「规则能不能取到数据」被宿主 Rhino 版本 + 平台内部类可见性决定，规则无从左右。
 *
 * <p>所以把这条直连交给宿主：本类是一个 **public** 的普通类，只暴露规则实际用到的那几个方法
 * （{@code FQ_hget} 用 setRequestMethod / setRequestProperty / setConnectTimeout / setReadTimeout /
 * getResponseCode / getErrorStream / getInputStream / getHeaderField），内部走
 * {@link HttpHelper}（OkHttp，带宿主的代理、Cookie、日志），不再依赖实现类可见性。
 *
 * <p>行为等价约定：
 * <ul>
 *   <li>响应头与状态码保留原样；gzip 由 OkHttp 自动解压并去掉 {@code Content-Encoding}，
 *       规则里 {@code enc.indexOf('gzip')} 的判断自然不会再解一次；</li>
 *   <li>状态码 ≥ 400 时 {@link #getInputStream()} 抛 {@link IOException}、{@link #getErrorStream()}
 *       给出响应体（与 HttpURLConnection 一致，规则里 "{@code code>=400?getErrorStream():getInputStream()}"
 *       的写法照样成立）；</li>
 *   <li>正文按**原字节**交回（{@link #getInputStream()} 是原始响应体字节流），不按文本解码：规则拿它
 *       {@code java.lang.String(bytes, 'UTF-8')} 解文本照旧成立，而 protobuf 这种二进制响应（河豚的
 *       {@code /api/proto/v5/drama/*}）只有保住字节才解得开 —— 先按文本解码再转回字节，
 *       非法序列会被替换成 U+FFFD，字节永久损坏。规则自己按 {@code java.lang.String(bytes, 'GBK')}
 *       解码的写法也是这条才对：以前交回去的是「已按 charset 解码文本的 UTF-8 字节」，规则再解一次
 *       必然乱码；本体原生的 {@code URL} 交回的就是原始字节，这里与之对齐。</li>
 * </ul>
 */
public class HikerUrlConnection {

    private final String url;

    private String method = "GET";
    private boolean followRedirect = true;
    private int connectTimeout = 20000;
    private int readTimeout = 25000;
    private final Map<String, String> requestHeaders = new LinkedHashMap<>();
    /** 规则 POST 写的字节（{@code getOutputStream().write(byte[])}）：原样作为请求体发出去。 */
    private ByteArrayOutputStream requestBuffer;

    private boolean executed;
    private int statusCode;
    /** 响应体原始字节：规则侧可能当文本读，也可能（protobuf）按字节解，所以不在这里解码。 */
    private byte[] responseBytes = new byte[0];
    private JSONObject responseHeaders;
    private String error = "";

    HikerUrlConnection(String url) {
        this.url = url == null ? "" : url;
    }

    // ------------------------------------------------------------ 请求侧（规则调用的那几个）

    public void setRequestMethod(String value) {
        if (value != null && !value.trim().isEmpty()) method = value.trim().toUpperCase();
    }

    public void setRequestProperty(String key, String value) {
        if (key == null || key.trim().isEmpty() || value == null) return;
        requestHeaders.put(key.trim(), value);
    }

    public void addRequestProperty(String key, String value) {
        setRequestProperty(key, value);
    }

    public void setConnectTimeout(int millis) {
        if (millis > 0) connectTimeout = millis;
    }

    public void setReadTimeout(int millis) {
        if (millis > 0) readTimeout = millis;
    }

    public void setInstanceFollowRedirects(boolean follow) {
        followRedirect = follow;
    }

    public void setDoOutput(boolean doOutput) {
        // 与 HttpURLConnection 一致：允许写请求体时，GET 隐式变 POST（规则里一般已经先 setRequestMethod('POST')）。
        if (doOutput && "GET".equals(method)) method = "POST";
    }

    public void setDoInput(boolean ignored) {
    }

    /**
     * 规则的 POST 写法里紧跟 {@code setDoOutput} 的就是它（{@code J.http} 这类公共脚本写法先量好长度，
     * 再 {@code getOutputStream()} 写出）。JDK 的 {@code HttpURLConnection} 有这个方法是**必须**的：
     * 少了它，Rhino 在 {@code conn.setFixedLengthStreamingMode(len)} 这一步就抛 TypeError，
     * 请求一个字节都发不出去 —— 河豚的 {@code /api/proto/v5/drama/category}（分类）、搜索、详情
     * 全走这条路，表现就是「点分类一律没数据、日志里连一条 POST 都没有」。长度由宿主网络栈按
     * 实际字节重新算（见 {@link #forwardHeaders()} 里扣掉 content-length 的说明），这里只作声明。
     */
    public void setFixedLengthStreamingMode(int length) {
    }

    public void setFixedLengthStreamingMode(long length) {
    }

    public void setChunkedStreamingMode(int chunkLength) {
    }

    /**
     * 规则里的 POST 写法：{@code var out=conn.getOutputStream(); out.write(bytes,0,len); out.flush(); out.close();}
     * 交回一个真正的 ByteArrayOutputStream，字节原样留到 {@link #exec()} 时发出。
     * （不返回匿名子类：Rhino 反射调用要按声明类找方法，非 public 的匿名类容易踩可见性。）
     */
    public ByteArrayOutputStream getOutputStream() {
        if (requestBuffer == null) requestBuffer = new ByteArrayOutputStream();
        return requestBuffer;
    }

    public void connect() {
        exec();
    }

    // ------------------------------------------------------------ 响应侧

    public int getResponseCode() {
        exec();
        return statusCode;
    }

    public String getResponseMessage() {
        exec();
        return error;
    }

    public String getHeaderField(String name) {
        exec();
        return headerValue(name);
    }

    public int getHeaderFieldInt(String name, int def) {
        String value = getHeaderField(name);
        if (value == null) return def;
        try {
            return Integer.parseInt(value.trim());
        } catch (Exception e) {
            return def;
        }
    }

    public long getHeaderFieldLong(String name, long def) {
        String value = getHeaderField(name);
        if (value == null) return def;
        try {
            return Long.parseLong(value.trim());
        } catch (Exception e) {
            return def;
        }
    }

    @SuppressWarnings("rawtypes")
    public Map getHeaderFields() {
        exec();
        Map<String, Object> out = new LinkedHashMap<>();
        if (responseHeaders != null) {
            for (String key : responseHeaders.keySet()) out.put(key, responseHeaders.get(key));
        }
        return out;
    }

    public Map<String, List<String>> getHeaderFieldMap() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        exec();
        if (responseHeaders == null) return out;
        for (String key : responseHeaders.keySet()) {
            out.put(key, toList(responseHeaders.get(key)));
        }
        return out;
    }

    public long getContentLengthLong() {
        return getHeaderFieldLong("Content-Length", -1);
    }

    public int getContentLength() {
        long length = getContentLengthLong();
        return length > Integer.MAX_VALUE ? -1 : (int) length;
    }

    public String getContentType() {
        return getHeaderField("Content-Type");
    }

    public InputStream getInputStream() throws IOException {
        exec();
        if (statusCode >= 400) throw new IOException("HTTP " + statusCode);
        return stream();
    }

    public InputStream getErrorStream() {
        exec();
        if (statusCode < 400) return null;
        return stream();
    }

    public void disconnect() {
        // 宿主网络栈自己回收连接池；留着这个方法是让规则的 finally{ disconnect() } 不报错。
    }

    public String getURL() {
        return url;
    }

    @Override
    public String toString() {
        return url;
    }

    // ------------------------------------------------------------ 内部

    private InputStream stream() {
        return new ByteArrayInputStream(responseBytes);
    }

    /**
     * 转发给宿主网络栈的请求头。两处必须扣掉：
     * <ul>
     *   <li>{@code accept-encoding}：规则显式写了 {@code gzip}（设备注册就是这么写的）。OkHttp 只在
     *       "请求方没指定 Accept-Encoding" 时才做透明 gzip 解压；一旦由规则指定，它会把压缩后的
     *       字节原样交回来，而这里按文本解码，二进制会被毁掉、规则侧再套 GZIPInputStream 也解不开。
     *       所以统一交给 OkHttp 自己协商并解压，规则里 {@code enc.indexOf('gzip')} 自然不成立。</li>
     *   <li>{@code content-length}：请求体由宿主网络栈重新计算长度，规则给的旧值会把请求截断。</li>
     * </ul>
     */
    private Map<String, String> forwardHeaders() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : requestHeaders.entrySet()) {
            String key = entry.getKey();
            if (key == null) continue;
            if ("accept-encoding".equalsIgnoreCase(key)) continue;
            if ("content-length".equalsIgnoreCase(key)) continue;
            out.put(key, entry.getValue());
        }
        return out;
    }

    private void exec() {
        if (executed) return;
        executed = true;
        try {
            Map<String, Object> op = new HashMap<>();
            op.put("withHeaders", true);
            op.put("method", method);
            op.put("redirect", followRedirect);
            // 连接/读取超时在 HttpURLConnection 里是两个数，宿主网络栈只有一个总超时：取较严的那个，
            // 免得规则写的 25 秒读超时被拉成 20 秒连接超时之后的总量。
            op.put("timeout", Math.max(connectTimeout, readTimeout));
            // 响应体按十六进制取回，再由本类还原成字节：HttpHelper 的正文出口只有「按规则头里的 charset
            // 解码成文本」一种，二进制（protobuf）走那条路会被替换字符毁掉（河豚分类接口就是这个形态）。
            op.put("toHex", true);
            Map<String, String> headers = forwardHeaders();
            if (!headers.isEmpty()) op.put("headers", headers);
            // 二进制请求体（设备注册的 gzip+加密包）走字节通道，HttpHelper 里不会当表单重新编码。
            if (requestBuffer != null && requestBuffer.size() > 0) op.put("body", requestBuffer.toByteArray());

            Object raw = HttpHelper.fetchObject(url, op, null, null);
            if (!(raw instanceof String) || ((String) raw).isEmpty()) {
                statusCode = 0;
                error = "空响应";
                HikerLog.w("HikerUrl 请求失败（无响应）%s %s", method, url);
                return;
            }
            JSONObject json = JSON.parseObject((String) raw);
            if (json == null) {
                statusCode = 0;
                error = "响应不是带头的 JSON";
                HikerLog.w("HikerUrl 响应无法解析 %s %s", method, url);
                return;
            }
            statusCode = json.getIntValue("statusCode");
            responseBytes = hexToBytes(json.getString("body"));
            JSONObject responseHeaderJson = json.getJSONObject("headers");
            if (responseHeaderJson != null) responseHeaders = responseHeaderJson;
            String failed = json.getString("error");
            if (failed != null) error = failed;
            HikerLog.d("HikerUrl %s %s -> %d len=%d ylen=%d clen=%d head=%s",
                    method, url, statusCode, responseBytes.length,
                    lengthOf("y"), lengthOf("c"), headOfBody());
            HikerLog.d("HikerUrl 请求头 %s", describeRequestHeaders());
        } catch (Throwable e) {
            statusCode = 0;
            error = String.valueOf(e);
            HikerLog.w("HikerUrl 请求异常 %s %s：%s", method, url, e);
        }
    }

    /** 响应头长度（0 表示这条头没有）：规则靠 {@code y} / {@code c} 解密，缺了就只能看到密文。 */
    private int lengthOf(String name) {
        String value = headerValue(name);
        return value == null ? 0 : value.length();
    }

    /** 响应体开头一小段：用来分辨「加密 JSON」与「服务端直接回错误文案」两种形态（二进制按可读字符打）。 */
    private String headOfBody() {
        String body = new String(responseBytes, StandardCharsets.UTF_8).replaceAll("\\s+", " ");
        return body.length() <= 80 ? body : body.substring(0, 80);
    }

    /** HttpHelper 的 {@code toHex} 出口（小写十六进制）→ 原始字节。数据不是偶数长度时按能解的部分解。 */
    private static byte[] hexToBytes(String hex) {
        if (hex == null || hex.isEmpty()) return new byte[0];
        int len = hex.length() / 2;
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return new byte[0];
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    /** 发出去的头（只记名字与长度）：确认规则写的签名头、{@code y} 之类确实发出去了。 */
    private String describeRequestHeaders() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : requestHeaders.entrySet()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(entry.getKey()).append('(').append(entry.getValue() == null ? 0 : entry.getValue().length()).append(')');
        }
        if (requestBuffer != null && requestBuffer.size() > 0) sb.append(", body(").append(requestBuffer.size()).append(')');
        return sb.toString();
    }

    private String headerValue(String name) {        if (name == null || responseHeaders == null) return null;
        Object value = responseHeaders.get(name);
        if (value == null) {
            // 响应头大小写不敏感：规则里既有 Content-Encoding 也有 content-encoding 的写法。
            for (String key : responseHeaders.keySet()) {
                if (key != null && key.equalsIgnoreCase(name)) {
                    value = responseHeaders.get(key);
                    break;
                }
            }
        }
        if (value == null) return null;
        if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            return array.isEmpty() ? null : String.valueOf(array.get(0));
        }
        if (value instanceof List) {
            List<?> list = (List<?>) value;
            return list.isEmpty() ? null : String.valueOf(list.get(0));
        }
        return String.valueOf(value);
    }

    private static List<String> toList(Object value) {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        if (value instanceof JSONArray) {
            for (Object item : (JSONArray) value) out.add(String.valueOf(item));
        } else if (value instanceof List) {
            for (Object item : (List<?>) value) out.add(String.valueOf(item));
        } else if (value != null) {
            out.add(String.valueOf(value));
        }
        return out;
    }
}
