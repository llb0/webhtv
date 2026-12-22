package com.fongmi.hiker.utils;

import android.text.TextUtils;

import java.util.HashMap;
import java.util.Map;

/**
 * 照搬 hiker 的 HttpParser（只保留阶段1 用到的两个方法：首页地址还原、query 参数解析）。
 *
 * <p>这两个方法是「解析规则」的一部分：`[firstPage=…]`、`fypage@-1@*2@/fyclass` 这些写法
 * 是规则里真实存在的地址运算语法，简化实现会让这一类规则取错首页/页码，所以逐行照抄原实现。
 */
public final class HttpParser {

    private HttpParser() {
    }

    public static String getFirstPageUrl(String url) {
        if (StringUtil.isEmpty(url)) {
            return url;
        }
        try {
            if (url.startsWith("x5Rule://")) {
                return url.split("@")[0].replace("x5Rule://", "");
            } else if (url.startsWith("hiker://empty#http")) {
                url = replaceOnce(url, "hiker://empty#", "");
            } else if (url.startsWith("hiker://empty##http")) {
                url = replaceOnce(url, "hiker://empty##", "");
            }
            int page = 1;
            String[] allUrl = url.split(";");
            String[] urls = allUrl[0].split("\\[firstPage=");
            if (urls.length > 1) {
                return urls[1].split("]")[0];
            } else if (urls[0].contains("fypage@")) {
                //fypage@-1@*2@/fyclass
                String[] strings = urls[0].split("fypage@");
                String[] pages = strings[1].split("@");
                for (int i = 0; i < pages.length - 1; i++) {
                    if (pages[i].startsWith("-")) {
                        page = page - Integer.parseInt(pages[i].replace("-", ""));
                    } else if (pages[i].startsWith("+")) {
                        page = page + Integer.parseInt(pages[i].replace("+", ""));
                    } else if (pages[i].startsWith("*")) {
                        page = page * Integer.parseInt(pages[i].replace("*", ""));
                    } else if (pages[i].startsWith("/")) {
                        page = page / Integer.parseInt(pages[i].replace("/", ""));
                    }
                }
                //前缀 + page + 后缀
                return strings[0] + page + pages[pages.length - 1];
            } else {
                return urls[0].replace("fypage", page + "");
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return url;
    }

    public static Map<String, String> getParamsByUrl(String url) {
        if (StringUtil.isEmpty(url)) {
            return new HashMap<>();
        }
        String[] d = url.split(";");
        Map<String, String> params = new HashMap<>();
        String[] ss = StringUtil.splitUrlByQuestionMark(d[0]);
        String[] sss;
        if (ss.length > 1) {
            sss = ss[1].split("&");
        } else {
            sss = new String[]{};
        }
        for (int i = 0; i < sss.length; i++) {
            if (TextUtils.isEmpty(sss[i])) {
                continue;
            }
            String[] kk = sss[i].split("=");
            if (kk.length >= 2) {
                params.put(kk[0], StringUtil.decodeConflictStr(StringUtil.arrayToString(kk, 1, "=")));
            }
        }
        return params;
    }

    public static String encodeUrl(String str, String code) {
        if (StringUtil.isEmpty(code) || "UTF-8".equals(code.toUpperCase()) || "*".equals(code)) {
            return str;
        }
        try {
            str = java.net.URLEncoder.encode(str, code);
        } catch (Exception e) {
            e.printStackTrace();
        }
        return str;
    }

    public static String encodeUrl(String str) {
        try {
            str = java.net.URLEncoder.encode(str, "UTF-8");
        } catch (Exception e) {
            e.printStackTrace();
        }
        return str;
    }

    public static String decodeUrl(String str, String code) {
        try {
            str = str.replaceAll("%(?![0-9a-fA-F]{2})", "%25");
            str = str.replaceAll("\\+", "%2B");
            str = java.net.URLDecoder.decode(str, code);
        } catch (Exception e) {
            e.printStackTrace();
        }
        return str;
    }

    /** 对应 hiker 用的 commons-lang StringUtils.replaceOnce：只替换第一个字面量出现。 */
    private static String replaceOnce(String text, String search, String replacement) {
        if (text == null || search == null || search.isEmpty()) return text;
        int index = text.indexOf(search);
        if (index < 0) return text;
        return text.substring(0, index) + replacement + text.substring(index + search.length());
    }
}
