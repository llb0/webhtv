package com.fongmi.android.tv.reader.source;

import android.text.TextUtils;
import android.util.Base64;

import com.fongmi.android.tv.reader.ReaderText;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;

/** 暴露给书源 JS 的最小 API，不开放文件、进程、反射等能力。 */
public class LegadoJsApi {

    private final LegadoSource source;
    private final Map<String, String> book;
    private final String baseUrl;
    private final Object base;
    private final String html;

    public LegadoJsApi(LegadoSource source, Map<String, String> book, String baseUrl) {
        this(source, book, baseUrl, null, "");
    }

    public LegadoJsApi(LegadoSource source, Map<String, String> book, String baseUrl, Object base, String html) {
        this.source = source;
        this.book = book;
        this.baseUrl = baseUrl;
        this.base = base;
        this.html = html == null ? "" : html;
    }

    public String ajax(String url) {
        return ajax(url, null);
    }

    public String ajax(String url, String headers) {
        try {
            String absolute = LegadoHttp.resolve(baseUrl, url);
            LegadoSource copy = source;
            if (!TextUtils.isEmpty(headers)) {
                copy = new LegadoSource();
                copy.url = source == null ? "" : source.url;
                copy.header = headers;
            }
            return LegadoHttp.get(copy, absolute);
        } catch (Throwable e) {
            return "";
        }
    }

    public String base64Encode(String text) {
        if (text == null) return "";
        return Base64.encodeToString(text.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    public String base64Decode(String text) {
        if (text == null) return "";
        try {
            return new String(Base64.decode(text, Base64.NO_WRAP), StandardCharsets.UTF_8);
        } catch (Throwable e) {
            return "";
        }
    }

    public String md5Encode(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte b : digest) out.append(String.format("%02x", b & 0xff));
            return out.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    public String urlEncode(String text) {
        try {
            return URLEncoder.encode(text == null ? "" : text, "UTF-8");
        } catch (Throwable e) {
            return "";
        }
    }

    public String urlDecode(String text) {
        try {
            return URLDecoder.decode(text == null ? "" : text, "UTF-8");
        } catch (Throwable e) {
            return "";
        }
    }

    public String timeFormat(String pattern) {
        try {
            return new SimpleDateFormat(TextUtils.isEmpty(pattern) ? "yyyy-MM-dd HH:mm:ss" : pattern, Locale.getDefault()).format(new Date());
        } catch (Throwable e) {
            return "";
        }
    }

    public String htmlFormat(String html) {
        if (html == null) return "";
        return html.replace("&nbsp;", " ").replace("<br>", "\n").replace("<br/>", "\n").replace("<br />", "\n");
    }

    public static String urlEncodeStatic(String text) {
        try {
            return URLEncoder.encode(text == null ? "" : text, "UTF-8");
        } catch (Throwable e) {
            return "";
        }
    }

    public static String base64Static(String text) {
        if (text == null) return "";
        return Base64.encodeToString(text.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    public String get(String url) {
        return ajax(url);
    }

    /**
     * Legado 的 java.getString(rule) 是在当前 result/html 上执行规则，不是发请求。
     * 书源正文、目录 JS 里大量使用这种写法；照 URL 处理会把整页 HTML 当正文。
     */
    public String getString(String rule) {
        // 兼容少数把 java.getString 当取网页用的源；Legado 标准仍是规则求值。
        String value = rule == null ? "" : rule.trim();
        if (value.startsWith("http://") || value.startsWith("https://")) return ajax(value);
        return getString(rule, null);
    }

    public String getString(String rule, String sourceHtml) {
        try {
            String raw = TextUtils.isEmpty(sourceHtml) ? html : sourceHtml;
            Object baseValue = TextUtils.isEmpty(sourceHtml) ? base : sourceHtml;
            LegadoRule.Context ctx = new LegadoRule.Context(source, raw, baseUrl, book);
            return LegadoRule.string(rule, baseValue, ctx).trim();
        } catch (Throwable e) {
            return "";
        }
    }

    /** Legado 的 java.getElements(rule)：正文/目录 JS 里常用 size()/get(i) 遍历。 */
    public org.jsoup.select.Elements getElements(String rule) {
        org.jsoup.select.Elements out = new org.jsoup.select.Elements();
        try {
            LegadoRule.Context ctx = new LegadoRule.Context(source, html, baseUrl, book);
            java.util.List<Object> nodes = LegadoRule.nodes(rule, base, ctx);
            for (Object node : nodes) {
                if (node instanceof org.jsoup.nodes.Element) {
                    out.add((org.jsoup.nodes.Element) node);
                } else if (node != null) {
                    org.jsoup.nodes.Element parsed = org.jsoup.Jsoup.parse(String.valueOf(node)).body();
                    if (parsed != null) out.add(parsed);
                }
            }
        } catch (Throwable ignore) {
        }
        return out;
    }

    public java.util.List<String> getStringList(String rule) {
        try {
            LegadoRule.Context ctx = new LegadoRule.Context(source, html, baseUrl, book);
            java.util.List<Object> nodes = LegadoRule.nodes(rule, base, ctx);
            java.util.List<String> out = new java.util.ArrayList<>();
            for (Object node : nodes) {
                String text = LegadoRule.string("", node, ctx);
                if (!TextUtils.isEmpty(text)) out.add(text.trim());
            }
            return out;
        } catch (Throwable e) {
            return new java.util.ArrayList<>();
        }
    }

    /** Legado 的 source.getKey()，部分源用它拼请求地址或缓存键。 */
    public String getKey() {
        return source == null ? "" : source.id();
    }

    public String get(String url, String headers) {
        return ajax(url, headers);
    }

    public String post(String url, String body) {
        try {
            return LegadoHttp.post(source, LegadoHttp.resolve(baseUrl, url), body, null);
        } catch (Throwable e) {
            return "";
        }
    }
}
