package com.fongmi.android.tv.plugin.hiker;

import android.text.TextUtils;
import android.util.Base64;

import com.github.catvod.crawler.SpiderDebug;
import com.fongmi.hiker.service.parser.CommonParser;

import org.json.JSONObject;

import java.util.concurrent.TimeUnit;

import okhttp3.FormBody;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * 云剪贴板：把一小段文本存到公共剪贴板服务，用一条短口令分享出去。
 *
 * <p>照 hiker 8.83 的 {@code ui/rules/service/*Importer} 实现，不自建服务。海阔里共 10 个，
 * 口令前缀和接口都不一样，这里按服务分派：
 * <ul>
 *   <li>{@code 云6oooole} —— pasteme.tyrantg.com（BailanImporter）：{@code 云6oooole/xxxxxx/<path>}，
 *       把 {@code /xxxxxx/} 换成 {@code /api/getContent/} 后 GET，JSON 的 {@code data} 是原文；
 *       上传 POST {@code /api/create}，{@code data.path} 拼回口令。</li>
 *   <li>{@code 云2oooole} —— netcut.cn（NetCutImporter）：两种口令，
 *       {@code 云2oooole/apidb/<key>} 走 {@code https://textdb.online/<key>} 取 URL-safe base64；
 *       {@code 云2oooole/p/<noteId>} 走 {@code http://netcut.cn/api/note2/info/?note_id=} 取
 *       JSON 的 {@code data.note_content}。上传 POST {@code https://api.textdb.online/update/}，
 *       表单 {@code key=1r2z<秒级时间戳>&value=<base64>}，返回 {@code data.key} 即口令里的 key。</li>
 *   <li>{@code 云5oooole} —— cmd.im（CmdImporter）：GET 详情页，取 {@code .test_box} 的文本。</li>
 *   <li>{@code 云7oooole} —— note.ms（NotesImporter）：口令里的 {@code /x/y} 抹掉后 GET，取 {@code textarea} 的文本。</li>
 *   <li>{@code 云10oooole} —— hastebin（HastebinImporter）：{@code 云10oooole/share/a/b/<key>}，
 *       换成真站 {@code https://hastebin.com/share/<key>} 后 GET，取 {@code code} 的文本。</li>
 * </ul>
 * 还有三个没做，原因写在下面（云1 / 云9 / pasteme 系），不做猜测式实现：
 * <ul>
 *   <li>{@code 云1oooole}（pastebin.com）：海阔先 GET 页面、失败再走 {@code api_raw.php}，
 *       回调里的提取规则没在 smali 里读全，按猜的写会拿错内容；</li>
 *   <li>{@code 云9oooole}（txtpbbd.cn）：靠 WebView 跑 JS 读 {@code textarea.value}，宿主还没有无头 WebView 取值的通道；</li>
 *   <li>{@code pasteme.cn} / {@code paste.yuchen.tech} / {@code paste.ubuntu.com}：上传走 HTTP/2 伪头帧，
 *       解析侧还依赖各自的 {@code ?json=true} 形态，待单独核对。</li>
 * </ul>
 * 请求头沿用海阔的做法：带 {@code referer} 与空 {@code cookie}。
 */
public final class HikerCloudPaste {

    private static final String TAG = "hiker";

    // ---------------------------------------------------------------- 云6：BailanImporter
    private static final String BAILAN = "云6oooole";
    private static final String BAILAN_HOST = "https://pasteme.tyrantg.com";
    /** 口令里固定的一段，服务端就是这么设计的。 */
    private static final String BAILAN_TAG = "/xxxxxx/";
    private static final String BAILAN_GET = "/api/getContent/";

    // ---------------------------------------------------------------- 云2：NetCutImporter
    private static final String NETCUT = "云2oooole";
    private static final String NETCUT_HOST = "https://netcut.cn";
    /** 取内容（文本库）走这个域名，后面直接接 key。 */
    private static final String TEXTDB = "https://textdb.online/";
    /** 上传接口，表单参数 key/value。 */
    private static final String TEXTDB_API = "https://api.textdb.online/update/";
    /** 取笔记正文的接口，后面接 note_id。 */
    private static final String NETCUT_API = "http://netcut.cn/api/note2/info/?note_id=";
    /** 上传时 key 的前缀，海阔写死的。 */
    private static final String NETCUT_KEY = "1r2z";

    // ---------------------------------------------------------------- 云5：CmdImporter
    private static final String CMD = "云5oooole";
    private static final String CMD_HOST = "https://cmd.im";
    /** 正文页里正文的选择器（hiker 的 parseDomForUrl 规则）。 */
    private static final String CMD_DOM = ".test_box&&Text";

    // ---------------------------------------------------------------- 云7：NotesImporter
    private static final String NOTES = "云7oooole";
    private static final String NOTES_HOST = "https://note.ms/";
    /** 口令里占位的一段，取内容时要抹掉。 */
    private static final String NOTES_SLOT = "/x/y";
    private static final String NOTES_DOM = "textarea&&Text";

    // ---------------------------------------------------------------- 云10：HastebinImporter
    private static final String HASTE = "云10oooole";
    /** 海阔用的马甲域名，真站是 hastebin.com。 */
    private static final String HASTE_HOST = "https://hassdtebin.com";
    private static final String HASTE_PATH = "/share/a/b/";
    private static final String HASTE_REAL = "https://hastebin.com/share/";
    private static final String HASTE_DOM = "code&&Text";

    private static final MediaType JSON_TYPE = MediaType.get("application/json; charset=utf-8");

    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .build();

    private HikerCloudPaste() {
    }

    /** 这条文本是不是云剪贴板口令。 */
    public static boolean canParse(String text) {
        String first = firstLine(text);
        return isBailan(first) || isNetcut(first) || isCmd(first) || isNotes(first) || isHaste(first);
    }

    /**
     * 按口令取回原文。
     *
     * @return 取到的内容；口令不合法、网络失败、服务端没有内容时返回空串
     */
    public static String fetch(String text) {
        String first = firstLine(text);
        if (isBailan(first)) return fetchBailan(first);
        if (isNetcut(first)) return fetchNetcut(first);
        if (isCmd(first)) return fetchDom(first.replace(CMD, CMD_HOST), CMD_DOM, CMD_HOST);
        if (isNotes(first)) return fetchDom(first.replace(NOTES, NOTES_HOST).replace(NOTES_SLOT, ""), NOTES_DOM, NOTES_HOST);
        if (isHaste(first)) return fetchDom(first.replace(HASTE, HASTE_HOST).replace(HASTE_HOST + HASTE_PATH, HASTE_REAL), HASTE_DOM, HASTE_HOST);
        return "";
    }

    /**
     * 把文本存到云剪贴板（用云6，口令最短、最通用）。
     *
     * @param password 可空：非空时口令会带 {@code @密码}
     * @return 口令（形如 {@code 云6oooole/xxxxxx/xxx}）；失败返回空串
     */
    public static String upload(String content, String password) {
        if (TextUtils.isEmpty(content)) return "";
        try {
            JSONObject body = new JSONObject();
            body.put("lang", "plain");
            body.put("content", content);
            if (!TextUtils.isEmpty(password)) body.put("password", password);
            String text = postJson(BAILAN_HOST + "/api/create", body.toString(), BAILAN_HOST);
            JSONObject data = new JSONObject(text).optJSONObject("data");
            String path = data == null ? "" : data.optString("path", "");
            if (TextUtils.isEmpty(path)) {
                SpiderDebug.log(TAG, "云6上传没有返回 path body=%s", brief(text));
                return "";
            }
            String code = (BAILAN_HOST + BAILAN_TAG + path).replace(BAILAN_HOST, BAILAN);
            if (!TextUtils.isEmpty(password)) code = code + "@" + password;
            SpiderDebug.log(TAG, "云6上传 ok len=%d", content.length());
            return code;
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "云6上传异常：%s", e.toString());
            return "";
        }
    }

    // ---------------------------------------------------------------- 云6

    private static boolean isBailan(String first) {
        return !TextUtils.isEmpty(first)
                && (first.startsWith(BAILAN + BAILAN_TAG) || first.startsWith(BAILAN_HOST + BAILAN_TAG));
    }

    private static String fetchBailan(String first) {
        String url = first.replace(BAILAN, BAILAN_HOST);
        int at = url.indexOf('@');
        if (at >= 0) url = url.substring(0, at);
        if (!url.contains(BAILAN_TAG)) return "";
        url = url.replace(BAILAN_TAG, BAILAN_GET);
        String body = get(url, BAILAN_HOST + "/");
        if (TextUtils.isEmpty(body)) return "";
        try {
            String content = new JSONObject(body).optString("data", "");
            SpiderDebug.log(TAG, "云6读取 ok len=%d", content.length());
            return content;
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "云6读取解析失败：%s", e.toString());
            return "";
        }
    }

    // ---------------------------------------------------------------- 云2

    private static boolean isNetcut(String first) {
        if (TextUtils.isEmpty(first)) return false;
        return first.startsWith(NETCUT_HOST + "/p/")
                || first.startsWith("http://netcut.cn/p/")
                || first.startsWith(NETCUT + "/p/")
                || first.startsWith(NETCUT + "/apidb/");
    }

    /**
     * 云2 取内容。两个分支跟海阔一致：
     * {@code /apidb/} 是文本库（URL-safe base64），{@code /p/} 是笔记（JSON 的 note_content）。
     */
    private static String fetchNetcut(String first) {
        try {
            if (first.contains("/apidb/")) {
                String path = first.replace(NETCUT + "/apidb/", "");
                String body = get(TEXTDB + path, NETCUT_HOST);
                String content = decodeSafe(body);
                SpiderDebug.log(TAG, "云2 apidb 读取 len=%d", content.length());
                return content;
            }
            String url = first.replace(NETCUT, NETCUT_HOST).split(" ")[0];
            String[] parts = url.split("/p/");
            if (parts.length != 2) return "";
            String noteId = parts[1];
            String body = postForm(NETCUT_API + noteId, new FormBody.Builder().build(), NETCUT_HOST);
            if (TextUtils.isEmpty(body)) return "";
            JSONObject data = new JSONObject(body).optJSONObject("data");
            String content = data == null ? "" : data.optString("note_content", "");
            SpiderDebug.log(TAG, "云2 note 读取 len=%d", content.length());
            return content;
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "云2读取异常：%s", e.toString());
            return "";
        }
    }

    /**
     * 云2 上传：POST 表单 {@code key=1r2z<秒级时间戳>&value=<URL-safe base64>}，
     * 成功后 {@code data.key} 就是口令里的 key（海阔的 shareSync 同此）。
     */
    public static String uploadNetcut(String content) {
        if (TextUtils.isEmpty(content)) return "";
        try {
            String key = NETCUT_KEY + (System.currentTimeMillis() / 1000);
            FormBody body = new FormBody.Builder()
                    .add("key", key)
                    .add("value", encodeSafe(content))
                    .build();
            String text = postForm(TEXTDB_API, body, NETCUT_HOST);
            JSONObject json = new JSONObject(text);
            if (json.optInt("status", 0) != 1) {
                SpiderDebug.log(TAG, "云2上传失败 body=%s", brief(text));
                return "";
            }
            JSONObject data = json.optJSONObject("data");
            String path = data == null ? "" : data.optString("key", "");
            if (TextUtils.isEmpty(path)) return "";
            SpiderDebug.log(TAG, "云2上传 ok len=%d", content.length());
            return NETCUT + "/apidb/" + path;
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "云2上传异常：%s", e.toString());
            return "";
        }
    }

    // ---------------------------------------------------------------- 云5 / 云7 / 云10：网页抓取型

    private static boolean isCmd(String first) {
        return !TextUtils.isEmpty(first) && (first.startsWith(CMD_HOST + "/") || first.startsWith(CMD));
    }

    private static boolean isNotes(String first) {
        return !TextUtils.isEmpty(first) && (first.startsWith(NOTES_HOST) || first.startsWith(NOTES));
    }

    private static boolean isHaste(String first) {
        return !TextUtils.isEmpty(first)
                && (first.startsWith(HASTE_HOST + HASTE_PATH) || first.startsWith(HASTE + HASTE_PATH));
    }

    /** 这三家都是「打开详情页 → 用选择器取文本」，和海阔 parseDomForUrl 走同一条路。 */
    private static String fetchDom(String url, String rule, String referer) {
        String html = get(url, referer);
        if (TextUtils.isEmpty(html)) return "";
        String text = CommonParser.parseDomForUrl(html, rule, "");
        SpiderDebug.log(TAG, "云剪贴板页面解析 %s url=%s len=%d", rule, url, text == null ? 0 : text.length());
        return text == null ? "" : text;
    }

    // ---------------------------------------------------------------- 公共

    private static String get(String url, String referer) {
        try {
            Request request = new Request.Builder()
                    .url(url)
                    .header("referer", hostOf(referer))
                    .header("cookie", "")
                    .get()
                    .build();
            try (Response response = CLIENT.newCall(request).execute()) {
                String body = response.body() == null ? "" : response.body().string();
                if (!response.isSuccessful()) {
                    SpiderDebug.log(TAG, "云剪贴板读取失败 code=%d url=%s", response.code(), url);
                    return "";
                }
                return body;
            }
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "云剪贴板读取异常：%s", e.toString());
            return "";
        }
    }

    private static String postJson(String url, String body, String referer) {
        return postForm(url, RequestBody.create(body, JSON_TYPE), referer);
    }

    private static String postForm(String url, RequestBody body, String referer) {
        try {
            Request request = new Request.Builder()
                    .url(url)
                    .header("referer", hostOf(referer))
                    .header("cookie", "")
                    .post(body)
                    .build();
            try (Response response = CLIENT.newCall(request).execute()) {
                String text = response.body() == null ? "" : response.body().string();
                if (!response.isSuccessful()) {
                    SpiderDebug.log(TAG, "云剪贴板提交失败 code=%d url=%s", response.code(), url);
                    return "";
                }
                return text;
            }
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "云剪贴板提交异常：%s", e.toString());
            return "";
        }
    }

    /** referer 只要 host 那一层，和 hiker 发的 {@code https://host/} 一致。 */
    private static String hostOf(String host) {
        if (TextUtils.isEmpty(host)) return "";
        return host.endsWith("/") ? host : host + "/";
    }

    /** hiker 的 {@code toSafeBase64}：URL_SAFE 且不换行（Base64.NO_WRAP | URL_SAFE）。 */
    private static String encodeSafe(String text) {
        return Base64.encodeToString(text.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                Base64.NO_WRAP | Base64.URL_SAFE);
    }

    /** hiker 的 {@code fromSafeBase64}：解不出来就是内容不对，返回空而不是把 base64 当原文塞回去。 */
    private static String decodeSafe(String text) {
        if (TextUtils.isEmpty(text)) return "";
        try {
            byte[] raw = Base64.decode(text, Base64.NO_WRAP | Base64.URL_SAFE);
            return raw == null ? "" : new String(raw, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "云2 文本库内容不是合法 base64：%s", e.toString());
            return "";
        }
    }

    /** 海阔只认第一行（口令后面可能跟一段说明文字）。 */
    private static String firstLine(String text) {
        if (text == null) return "";
        String value = text.trim();
        int index = value.indexOf('\n');
        return index >= 0 ? value.substring(0, index).trim() : value;
    }

    private static String brief(String text) {
        if (text == null) return "";
        return text.length() > 120 ? text.substring(0, 120) + "…" : text;
    }
}
