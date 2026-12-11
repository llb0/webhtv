package com.fongmi.android.tv.reader.source;

import android.text.TextUtils;

import com.fongmi.android.tv.reader.ReaderText;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.Cookie;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** 书源网络层：按源请求头、Cookie、编码取网页。 */
public final class LegadoHttp {

    private static final MediaType TEXT = MediaType.parse("text/plain; charset=utf-8");
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .cookieJar(new MemoryCookieJar())
            .build();

    private LegadoHttp() {
    }

    public static String get(LegadoSource source, String url) throws IOException {
        return fetch(source, url, "GET", null, null);
    }

    public static String post(LegadoSource source, String url, String body, String contentType) throws IOException {
        return fetch(source, url, "POST", body, contentType);
    }

    public static String fetch(LegadoSource source, String url, String method, String body, String contentType) throws IOException {
        if (TextUtils.isEmpty(url)) throw new IllegalArgumentException("书源地址为空");
        Request.Builder builder = new Request.Builder().url(url);
        Map<String, String> headers = headers(source);
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (!TextUtils.isEmpty(entry.getKey()) && entry.getValue() != null) builder.header(entry.getKey(), entry.getValue());
        }
        if (!headers.containsKey("User-Agent") && !headers.containsKey("user-agent")) {
            builder.header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36");
        }
        if ("POST".equalsIgnoreCase(method)) {
            MediaType type = MediaType.parse(TextUtils.isEmpty(contentType) ? "application/x-www-form-urlencoded; charset=utf-8" : contentType);
            builder.post(RequestBody.create(body == null ? "" : body, type == null ? TEXT : type));
        } else {
            builder.get();
        }
        try (Response response = CLIENT.newCall(builder.build()).execute()) {
            ResponseBody responseBody = response.body();
            if (!response.isSuccessful() || responseBody == null) {
                throw new IOException("HTTP " + response.code() + " " + response.message());
            }
            byte[] bytes = responseBody.bytes();
            Charset charset = null;
            MediaType type = responseBody.contentType();
            if (type != null) charset = type.charset(null);
            if (charset != null) return new String(bytes, charset);
            return ReaderText.decode(bytes);
        }
    }

    /** 相对地址按书源地址或当前页面地址转绝对地址。 */
    public static String resolve(String base, String url) {
        if (TextUtils.isEmpty(url)) return "";
        String value = url.trim();
        if (value.startsWith("http://") || value.startsWith("https://")) return value;
        if (value.startsWith("//")) return "https:" + value;
        try {
            HttpUrl baseUrl = HttpUrl.parse(TextUtils.isEmpty(base) ? "" : base);
            if (baseUrl != null) {
                HttpUrl resolved = baseUrl.resolve(value);
                if (resolved != null) return resolved.toString();
            }
        } catch (Throwable ignore) {
        }
        return value;
    }

    public static Map<String, String> headers(LegadoSource source) {
        Map<String, String> out = new HashMap<>();
        if (source == null || TextUtils.isEmpty(source.header)) return out;
        String raw = source.header.trim();
        try {
            JsonElement element = JsonParser.parseString(raw);
            if (element.isJsonObject()) {
                JsonObject object = element.getAsJsonObject();
                for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
                    if (entry.getValue() != null && entry.getValue().isJsonPrimitive()) {
                        out.put(entry.getKey(), entry.getValue().getAsString());
                    }
                }
                return out;
            }
        } catch (Throwable ignore) {
        }
        // 少数源把 header 写成 "Key: value" 多行文本。
        for (String line : raw.split("\\r?\\n")) {
            int colon = line.indexOf(':');
            if (colon > 0) out.put(line.substring(0, colon).trim(), line.substring(colon + 1).trim());
        }
        return out;
    }

    private static final class MemoryCookieJar implements CookieJar {
        private final Map<String, List<Cookie>> cookies = Collections.synchronizedMap(new HashMap<>());

        @Override
        public void saveFromResponse(HttpUrl url, List<Cookie> list) {
            if (url == null || list == null || list.isEmpty()) return;
            cookies.put(url.host(), new ArrayList<>(list));
        }

        @Override
        public List<Cookie> loadForRequest(HttpUrl url) {
            if (url == null) return Collections.emptyList();
            List<Cookie> list = cookies.get(url.host());
            return list == null ? Collections.emptyList() : list;
        }
    }
}
