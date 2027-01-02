package com.fongmi.hiker.service.parser;

import org.mozilla.javascript.BaseFunction;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.Undefined;

/**
 * 规则与其远程依赖库（x5ui.js 等）直接引用的海阔客户端类。
 *
 * <p>它们在海阔里是 {@code com.example.hikerview.ui.browser.model.UrlDetector}、
 * {@code com.example.hikerview.service.parser.PageParser} 这类**真实存在**的 Java 类，
 * Rhino 的隐式导入让规则写 {@code com.example.hikerview.x.y.UrlDetector.isVideoOrMusic(u)} 就能成立。
 * 宿主没有这些类，包路径下取到的是 NativeJavaPackage —— 取属性拿到 object 而不是函数，
 * 调一次就 setError「无法调用对象…中的属性 isVideoOrMusic」，整页重算被打断（弹窗＋顶部按钮与筛选消失）。
 *
 * <p>这里按海阔源码逐条复刻判断语义（扩展名表、优先级、标签豁免都照抄），
 * 而不是"调用不炸就行"：规则拿到的布尔值会决定「这条地址当媒体播」还是「当网页打开」。
 * 未知方法一律返回 false，避免把「不是媒体」误判成媒体。
 */
public class HikerCompatClass extends ScriptableObject {

    /** 这个脚本对象代表哪个海阔类（决定方法语义）。 */
    private final String cls;

    public HikerCompatClass(String cls) {
        this.cls = cls == null ? "" : cls;
    }

    @Override
    public String getClassName() {
        return cls;
    }

    @Override
    public Object get(String name, Scriptable start) {
        return new Check(cls, name);
    }

    @Override
    public boolean has(String name, Scriptable start) {
        return true;
    }

    private static class Check extends BaseFunction {

        private final String cls;
        private final String method;

        Check(String cls, String method) {
            this.cls = cls;
            this.method = method == null ? "" : method;
        }

        @Override
        public Object call(Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
            String a0 = str(args, 0);
            if ("UrlDetector".equals(cls)) {
                if ("isVideoOrMusic".equals(method)) return Boolean.valueOf(isVideoOrMusic(a0));
                if ("isImage".equals(method)) return Boolean.valueOf(isImage(a0));
                if ("isMusic".equals(method)) return Boolean.valueOf(isMusic(a0));
                if ("clearTag".equals(method)) return clearTag(a0);
                return Boolean.FALSE;
            }
            if ("PageParser".equals(cls)) {
                if ("isPageUrl".equals(method)) return Boolean.valueOf(isPageUrl(a0));
                return Boolean.FALSE;
            }
            return Boolean.FALSE;
        }

        @Override
        public String getFunctionName() {
            return method;
        }
    }

    private static String str(Object[] args, int i) {
        if (args == null || args.length <= i || args[i] == null) return "";
        Object o = args[i];
        if (o instanceof Undefined) return "";
        return String.valueOf(o);
    }

    // ============ UrlDetector（照 com.example.hikerview.ui.browser.model.UrlDetector 复刻） ============

    private static final String[] VIDEOS = {
            ".mp4", ".MP4", ".m3u8", ".flv", ".avi", ".3gp", "mpeg", ".wmv", ".mov", ".MOV",
            "rmvb", ".dat", ".mkv", "qqBFdownload", "mime=video%2F"
    };
    private static final String[] MUSICS = {".mp3", ".wav", ".ogg", ".flac", ".m4a"};
    private static final String[] IMAGES = {
            ".ico", ".png", ".PNG", ".jpg", ".JPG", ".jpeg", ".JPEG", ".gif", ".GIF", ".webp"
    };
    private static final String[] BLOCK_URLS = {".php?url=http", "/?url=http"};
    private static final String[] MAKE_SURE_NOT_VIDEO = {".mp4.jp", ".mp4.png"};
    private static final String[] TAGS = {
            "#ignoreVideo=true#", "#isVideo=true#", "#ignoreImg=true#", "#immersiveTheme#",
            "#noRecordHistory#", "#noHistory#", "#noLoading#", "#isMusic=true#", "#ignoreMusic=true#",
            "#autoPage#", "#pre#", "#noPre#", "#fullTheme#", "#readTheme#", "#gameTheme#",
            "#noRefresh#", "#background#", "#autoCache#", "#cacheOnly#"
    };

    /** 对应 UrlDetector.clearTag：逐个标签只替换第一次（海阔用 replaceOnce）。 */
    static String clearTag(String url) {
        if (url == null || url.isEmpty()) return url == null ? "" : url;
        String out = url;
        if (out.startsWith("x5Play://")) out = out.substring("x5Play://".length());
        for (String tag : TAGS) out = replaceOnce(out, tag, "");
        return out;
    }

    static boolean isVideoOrMusic(String url) {
        if (url == null || url.isEmpty()) return false;
        if (url.contains("ignoreVideo=true") || url.contains("#ignoreMusic=true#")) return false;
        if (url.contains("isVideo=true") || url.contains("isMusic=true")) return true;
        if (url.startsWith("x5Play://")) return true;
        if (url.contains("@rule=") || url.contains("@lazyRule=")) return false;
        if (url.startsWith("rtmp://")) return true;
        if (url.startsWith("rtsp://") || url.contains("video://")) return true;
        String check = needCheckUrl(url);
        for (String rule : MAKE_SURE_NOT_VIDEO) if (check.contains(rule)) return false;
        // 海阔这里还跑一遍用户自定义的嗅探正则（videoRules，存在数据库里）；
        // 宿主没有这张表，跳过——不影响扩展名判定。
        for (String block : BLOCK_URLS) if (check.contains(block)) return false;
        for (String ext : MUSICS) if (check.contains(ext)) return true;
        for (String ext : VIDEOS) if (check.contains(ext)) return true;
        return false;
    }

    static boolean isMusic(String url) {
        if (url == null || url.isEmpty()) return false;
        if (url.contains("@rule=") || url.contains("@lazyRule=") || url.contains("#ignoreMusic=true#")) return false;
        if (url.contains("isMusic=true")) return true;
        String check = removeDom(url);
        for (String ext : MUSICS) if (check.contains(ext)) return true;
        return false;
    }

    static boolean isImage(String url) {
        if (url == null || url.isEmpty()) return false;
        if (url.startsWith("x5Play://")) return false;
        if (url.contains("@rule=") || url.contains("@lazyRule=")) return false;
        String check = removeDom(url);
        if (check.contains("ignoreImg=true")) return false;
        for (String ext : IMAGES) if (check.contains(ext)) return true;
        return false;
    }

    /**
     * 对应 DetectUrlUtil.getNeedCheckUrl：海阔源码里这个类不在本仓，语义按调用处可推：
     * 上面 BLOCK_URLS 判的是 {@code .php?url=http}（带 query），说明它**保留 query**；
     * 各扩展名判断都用 contains，对 query 不敏感。所以这里只做 clearTag，不再裁 query。
     */
    private static String needCheckUrl(String url) {
        return clearTag(url);
    }

    /** 对应 StringUtil.removeDom：去掉协议头与域名，只留路径。 */
    static String removeDom(String url) {
        if (url == null || url.isEmpty()) return url == null ? "" : url;
        try {
            String s = replaceFirst(url, "http://", "");
            s = replaceFirst(s, "https://", "");
            int slash = s.indexOf('/');
            if (slash >= 0) return s.substring(slash + 1);
        } catch (Throwable ignored) {
        }
        return url;
    }

    // ============ PageParser（照 com.example.hikerview.service.parser.PageParser 复刻） ============

    /** {@code isPageUrl(url)}：非空且以 {@code hiker://page/} 开头。 */
    static boolean isPageUrl(String url) {
        return url != null && !url.isEmpty() && url.startsWith("hiker://page/");
    }

    private static String replaceOnce(String s, String target, String replacement) {
        int i = s.indexOf(target);
        if (i < 0) return s;
        return s.substring(0, i) + replacement + s.substring(i + target.length());
    }

    private static String replaceFirst(String s, String target, String replacement) {
        return s.startsWith(target) ? replacement + s.substring(target.length()) : s;
    }
}
