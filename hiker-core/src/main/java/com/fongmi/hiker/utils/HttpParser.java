package com.fongmi.hiker.utils;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** 只保留 JSEngine.getParam 需要的 query 解析。 */
public final class HttpParser {

    private HttpParser() {
    }

    public static Map<String, String> getParamsByUrl(String url) {
        Map<String, String> result = new HashMap<>();
        if (url == null) return result;
        int index = url.indexOf('?');
        if (index < 0 || index + 1 >= url.length()) return result;
        String query = url.substring(index + 1);
        int hash = query.indexOf('#');
        if (hash >= 0) query = query.substring(0, hash);
        for (String pair : query.split("&")) {
            int split = pair.indexOf('=');
            if (split <= 0) continue;
            try {
                String key = URLDecoder.decode(pair.substring(0, split), StandardCharsets.UTF_8.name());
                String value = URLDecoder.decode(pair.substring(split + 1), StandardCharsets.UTF_8.name());
                result.put(key, value);
            } catch (Exception ignored) {
            }
        }
        return result;
    }

    /** 照搬 hiker：把 hiker://empty#http…、x5Rule:// 这类包装地址还原成真正的第一页地址。 */
    public static String getFirstPageUrl(String url) {
        if (url == null || url.isEmpty()) return url;
        try {
            if (url.startsWith("x5Rule://")) {
                return url.split("@")[0].replace("x5Rule://", "");
            } else if (url.startsWith("hiker://empty#http")) {
                url = url.replaceFirst("hiker://empty#", "");
            } else if (url.startsWith("hiker://empty##http")) {
                url = url.replaceFirst("hiker://empty##", "");
            }
            String[] allUrl = url.split(";");
            String[] urls = allUrl[0].split("\\[firstPage=");
            if (urls.length > 1) {
                String realUrl = urls[1].split("]")[0];
                if (!realUrl.isEmpty()) return realUrl;
            }
            return allUrl[0];
        } catch (Throwable e) {
            return url;
        }
    }
}
