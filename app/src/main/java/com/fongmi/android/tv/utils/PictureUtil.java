package com.fongmi.android.tv.utils;

import android.text.TextUtils;

import com.fongmi.android.tv.bean.Result;
import com.github.catvod.utils.Json;

import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.LazyHeaders;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 图集线路判定（对齐 {@link AudioUtil}）。
 *
 * <p>用途：识别 playerContent 返回的「一张图」结果，把这类线路从视频链路分流到图片浏览器，
 * 避免一条 3 张图的图集被当成「3 集、每集 15 秒」的剧集来播（转圈 / 进度条 / 网速 / 最后一集提示全会串味）。
 *
 * <p>只按内容判定，不看站点名：图集源与视频源常常混在同一个站点里，只有拿到真实地址才分得清。
 */
public class PictureUtil {

    private static final String[] EXTENSIONS = {".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".avif", ".heic", ".heif", ".jfif"};

    private static final String[] HEADER_MARKS = {"@Headers=", "@Cookie=", "@Referer=", "@User-Agent="};

    private PictureUtil() {
    }

    /** playerContent 结果是否是一张图片。 */
    public static boolean isPicture(Result result) {
        if (result == null || result.getUrl().isEmpty()) return false;
        // 需要二次解析或多线路的绝不是一张静态图，交回原链路
        if (result.needParse() || result.getUrl().isMulti()) return false;
        String format = result.getFormat();
        if (!TextUtils.isEmpty(format) && format.toLowerCase(Locale.ROOT).contains("image")) return true;
        return isPictureUrl(result.getUrl().v()) || isPictureUrl(result.getRealUrl());
    }

    /** 地址（可带 @Headers= 之类的内联头）是否指向图片文件。 */
    public static boolean isPictureUrl(String url) {
        String text = stripHeaders(url);
        if (TextUtils.isEmpty(text)) return false;
        String lower = text.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://") && !lower.startsWith("file://")) return false;
        int query = lower.indexOf('?');
        if (query != -1) lower = lower.substring(0, query);
        int fragment = lower.indexOf('#');
        if (fragment != -1) lower = lower.substring(0, fragment);
        for (String extension : EXTENSIONS) if (lower.endsWith(extension)) return true;
        return false;
    }

    /** 去掉 {@code @Headers= / @Cookie= / @Referer= / @User-Agent=} 内联头，只留真正的地址。 */
    public static String stripHeaders(String url) {
        if (TextUtils.isEmpty(url)) return "";
        String text = url.trim();
        int cut = -1;
        for (String mark : HEADER_MARKS) {
            int index = text.indexOf(mark);
            if (index > 0 && (cut < 0 || index < cut)) cut = index;
        }
        return cut > 0 ? text.substring(0, cut) : text;
    }

    /** 用于图片加载/保存的地址：去掉内联头（头信息另由 Result.header 提供）。 */
    public static String pictureUrl(Result result) {
        return result == null ? "" : stripHeaders(result.getUrl().v());
    }

    /**
     * 解析地址里的 {@code @Headers=/@Cookie=/@Referer=/@User-Agent=} 内联头。
     * 图集图片常靠 Referer/UA 才返回真图，加载与保存都要带上，否则拿到的是 403 页面。
     */
    public static Map<String, String> inlineHeaders(String url) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (TextUtils.isEmpty(url)) return headers;
        try {
            if (url.contains("@Headers=")) {
                Map<String, String> map = Json.toMap(Json.parse(value(url, "@Headers=")));
                if (map != null) for (Map.Entry<String, String> entry : map.entrySet()) {
                    if (!TextUtils.isEmpty(entry.getKey()) && entry.getValue() != null) headers.put(entry.getKey(), entry.getValue());
                }
            }
        } catch (Throwable ignored) {
        }
        put(headers, url, "@Cookie=", "Cookie");
        put(headers, url, "@Referer=", "Referer");
        put(headers, url, "@User-Agent=", "User-Agent");
        return headers;
    }

    private static void put(Map<String, String> headers, String url, String mark, String name) {
        String value = value(url, mark);
        if (!TextUtils.isEmpty(value) && !headers.containsKey(name)) headers.put(name, value);
    }

    private static String value(String url, String mark) {
        int start = url.indexOf(mark);
        if (start < 0) return "";
        start += mark.length();
        int end = url.indexOf('@', start);
        return end < 0 ? url.substring(start) : url.substring(start, end);
    }

    /**
     * 交给 Glide 的 model：地址里的内联头 + 调用方给的请求头合并成一个 GlideUrl。
     * 没有头时退回纯字符串，省掉一次 GlideUrl 构造。
     */
    public static Object glideModel(String url, Map<String, String> headers) {
        String clean = stripHeaders(url);
        if (TextUtils.isEmpty(clean)) return "";
        Map<String, String> merged = inlineHeaders(url);
        if (headers != null) for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (TextUtils.isEmpty(entry.getKey()) || entry.getValue() == null) continue;
            merged.put(entry.getKey(), entry.getValue());
        }
        if (merged.isEmpty()) return clean;
        LazyHeaders.Builder builder = new LazyHeaders.Builder();
        for (Map.Entry<String, String> entry : merged.entrySet()) builder.addHeader(entry.getKey(), entry.getValue());
        return new GlideUrl(clean, builder.build());
    }
}
