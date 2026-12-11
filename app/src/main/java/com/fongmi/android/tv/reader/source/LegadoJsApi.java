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

    public LegadoJsApi(LegadoSource source, Map<String, String> book, String baseUrl) {
        this.source = source;
        this.book = book;
        this.baseUrl = baseUrl;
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

    /** 部分旧书源把取网页写成 java.getString(url)。 */
    public String getString(String url) {
        return ajax(url);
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
