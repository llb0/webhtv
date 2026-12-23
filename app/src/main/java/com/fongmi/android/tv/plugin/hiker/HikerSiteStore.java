package com.fongmi.android.tv.plugin.hiker;

import android.text.TextUtils;

import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.hiker.compat.HikerLog;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Path;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;

/**
 * 海阔视界小程序 → webhtv 站源的仓储层（main 源集，双端共用）。
 *
 * <p>目录约定（一条小程序 = 一个子目录，一个目录里可以有多个规则文件）：
 * <pre>
 * tvbox/hiker/&lt;id&gt;/rule.json     规则原文（hiker 的 29 个字段原样保存，不做改写）
 * tvbox/hiker/&lt;id&gt;/*.js         规则自带的 JS 插件（hiker://files 映射到这里）
 * tvbox/hiker/&lt;id&gt;/*.mjs       hiker 的「模块」文件（require 用）
 * </pre>
 *
 * <p>导入来源三种，都归到同一个目录结构上：
 * ① 文件：单个 .json / .txt，或 hiker 的小程序包（zip，解包后逐条安装）；
 * ② 明文口令（照搬 hiker 的分享串）：{@code [rule://]说明文字￥home_rule￥<内容>}，
 *    内容可能是 JSON、{@code base64://@标题@<base64>}，或 {@code home_rule_url} 的远程链接；
 * ③ 云剪贴板：把口令文本从远端取回来，取回后与②同一套解析（海阔的序号短码走它私有服务，见下方说明）。
 */
public final class HikerSiteStore {

    private static final String TAG = "hiker";
    public static final String DIR = "hiker";
    private static final String T_HOME = "home_rule";
    private static final String T_HOME_V2 = "home_rule_v2";
    private static final String T_HOME_URL = "home_rule_url";
    private static final String MARK = "￥";

    private HikerSiteStore() {
    }

    /**
     * 把 hiker-core 的引擎日志接到 app 自己的调试日志上（同一条链路、同一个开关），
     * 免得排查时要在 app 调试日志和 logcat 两处来回比时间。
     */
    private static void installLogSink() {
        HikerLog.setSink((level, message) -> {
            if (message == null) return;
            SpiderDebug.log(TAG, "%s %s", level, message);
        });
    }

    public static File root() {
        return new File(Path.root(), "tvbox/" + DIR);
    }

    /** 站点清单：只认有 rule.json 的子目录，标题取 title，缺省用目录名。 */
    public static List<Site> sites() {
        installLogSink();
        // 站点清单一扫出来规则就可能被解析，宿主桥必须先就位：spider 实例是懒创建的，
        // 谁先跑到解析都不该出现「规则级 storage 静默失效」的窗口。
        installHost(com.fongmi.android.tv.App.get());
        List<Site> result = new ArrayList<>();
        if (!Setting.isHikerSitesEnabled()) return result;
        File dir = root();
        if (!dir.exists() || !dir.isDirectory()) return result;
        File[] dirs = dir.listFiles(File::isDirectory);
        if (dirs == null) return result;
        Arrays.sort(dirs, Comparator.comparing(File::getName));
        SpiderDebug.log(TAG, "sites scan dir=%s count=%d", dir.getAbsolutePath(), dirs.length);
        for (File item : dirs) {
            File rule = new File(item, "rule.json");
            if (!rule.exists()) continue;
            JSONObject json = readJson(rule);
            String title = json.optString("title");
            if (TextUtils.isEmpty(title)) title = item.getName();
            Site site = Site.get("HIKER_" + item.getName(), title + " | Hiker");
            site.setType(3);
            site.setApi("hiker://site/" + item.getName());
            site.setSearchable(TextUtils.isEmpty(json.optString("search_url")) ? 0 : 1);
            site.setChangeable(1);
            SpiderDebug.log(TAG, "site id=%s title=%s search=%s", site.getKey(), site.getName(), site.isSearchable());
            result.add(site);
        }
        return result;
    }

    /** 记一次「用过这条规则」，$.getLastRules 按它排序。 */
    public static void touch(String id) {
        JSONObject json = rule(id);
        if (json == null) return;
        try {
            json.put("lastUseTime", System.currentTimeMillis());
            Path.write(new File(dirOf(id), "rule.json"), json.toString(2).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "touch fail id=%s msg=%s", id, e.getMessage());
        }
    }

    public static File dirOf(String id) {
        return new File(root(), id);
    }

    /** 规则原文（未做任何改写）。 */
    public static JSONObject rule(String id) {
        return readJson(new File(dirOf(id), "rule.json"));
    }

    /**
     * 导入一条规则。{@code text} 可以是口令（rule://…）、`￥home_rule￥…￥` 包裹体，或纯 JSON。
     *
     * @return 新站点 id 列表（一条口令里可能带多个小程序包）；失败抛异常由调用方提示
     */
    public static List<String> importText(String text) throws Exception {
        installLogSink();
        SpiderDebug.log(TAG, "importText len=%d prefix=%s", text == null ? 0 : text.length(), text == null ? "" : text.substring(0, Math.min(12, text.length())));
        List<String> ids = importAny(text, 0);
        if (ids.isEmpty()) throw new IllegalArgumentException("没有解析出任何规则");
        SpiderDebug.log(TAG, "importText ok count=%d first=%s", ids.size(), ids.get(0));
        return ids;
    }

    /**
     * 照搬 hiker 的 AutoImportHelper 语义：分享文本整体长这样
     * {@code 海阔视界规则分享，当前分享的是：小程序￥home_rule￥<规则>}，
     * 中间那一段才是真正内容，前面是给人看的说明文字。所以按 {@code ￥} 切开取第 3 段起，
     * 而不是要求用户只粘干货——之前直接 new JSONObject(整段) 就是这个报错来源。
     */
    private static List<String> importAny(String text, int depth) throws Exception {
        List<String> ids = new ArrayList<>();
        if (depth > 2) throw new IllegalArgumentException("导入链路套得太深，已中止");
        String body = normalize(text);
        if (TextUtils.isEmpty(body)) throw new IllegalArgumentException("内容为空");

        if (body.startsWith("rule://")) body = body.substring("rule://".length()).trim();
        String[] parts = body.split(MARK, -1);
        String payload = body;
        int typeIndex = -1;
        if (parts.length >= 3) {
            // hiker 的分享串固定三段：说明文字￥类型￥内容，类型就在 parts[1]。
            // 只有 app 自己/别处加了自定义前缀把类型挤到后面时才往后扫，扫不到就整段当内容，
            // 避免规则 JSON 里自带 ￥ 时被误拆（hiker 此时会把整段原样交回去，我们这里同样退化）。
            if (isRuleType(parts[1].trim())) {
                typeIndex = 1;
            } else {
                for (int i = 1; i < parts.length - 1; i++) {
                    if (isRuleType(parts[i].trim())) {
                        typeIndex = i;
                        break;
                    }
                }
            }
        }
        if (typeIndex >= 0) {
            String type = parts[typeIndex].trim();
            payload = join(parts, typeIndex + 1);
            SpiderDebug.log(TAG, "share type=%s payloadLen=%d", type, payload.length());
            if (T_HOME_URL.equals(type)) {
                return fetchAndImport(payload, depth);
            }
        }
        payload = stripMark(payload).trim();
        if (TextUtils.isEmpty(payload)) throw new IllegalArgumentException("口令里没有内容");

        if (payload.startsWith("base64://")) payload = decodeBase64Rule(payload);
        payload = payload.trim();
        SpiderDebug.log(TAG, "payload prefix=%s len=%d", payload.substring(0, Math.min(12, payload.length())), payload.length());

        if (payload.startsWith("{") || payload.startsWith("[")) {
            return importJson(payload);
        }
        if (payload.startsWith("http") || payload.startsWith("file") || payload.startsWith("hiker://")) {
            return fetchAndImport(payload, depth);
        }
        if (payload.startsWith("云")) {
            // 云剪贴板口令：只有「云<域名>/<路径>」这种能直接还原成链接，
            // 海阔自带的「云剪贴板 1~10」走它自己的私有服务（RuleImporterManager 在开源仓里整类缺失），
            // 服务端地址无从得知，这里不瞎拼地址，直接给可操作的提示。
            String code = payload.substring(1).trim();
            if (code.matches("[A-Za-z0-9.-]+\\.\\w{2,}/.*")) {
                SpiderDebug.log(TAG, "cloud code -> url %s", code);
                return fetchAndImport("https://" + code, depth);
            }
            throw new IllegalArgumentException("这个云剪贴板口令是海阔私有服务的短码（" + code + "），服务端没开源、webhtv 取不回来；请让对方用「明文口令分享」，或直接把规则 JSON / 链接发你");
        }
        // 最后兜底：整段当成 base64 口令
        try {
            return importJson(new String(Base64.getDecoder().decode(payload), StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
        throw new IllegalArgumentException("无法识别的内容，请确认复制的是一段完整的小程序分享口令");
    }

    private static List<String> importJson(String payload) throws Exception {
        List<String> ids = new ArrayList<>();
        String text = payload.trim();
        if (text.startsWith("[")) {
            JSONArray array = new JSONArray(text);
            for (int i = 0; i < array.length(); i++) {
                JSONObject json = array.optJSONObject(i);
                if (json != null && isRule(json)) ids.add(save(json));
            }
            if (ids.isEmpty()) throw new IllegalArgumentException("合集里没有可导入的小程序规则");
            return ids;
        }
        JSONObject json = new JSONObject(text);
        if (!isRule(json)) throw new IllegalArgumentException("不是有效的海阔规则（缺少 url / find_rule）");
        ids.add(save(json));
        return ids;
    }

    private static List<String> fetchAndImport(String url, int depth) throws Exception {
        String link = url.trim();
        SpiderDebug.log(TAG, "fetch rule url=%s", link);
        String text;
        try {
            text = com.github.catvod.net.OkHttp.string(link, 20000);
        } catch (Throwable e) {
            throw new IllegalArgumentException("下载规则失败：" + e.getMessage());
        }
        if (TextUtils.isEmpty(text)) throw new IllegalArgumentException("规则地址返回内容为空");
        SpiderDebug.log(TAG, "fetch rule done len=%d", text.length());
        return importAny(text, depth + 1);
    }

    /**
     * 剪贴板/分享文本里如果确实是海阔小程序口令，返回它要导入的规则 JSON，否则返回 null。
     * 只做「认出来」不做任何写盘或网络动作：home_rule_url 这种要先联网的也先当普通规则，
     * 等用户点了导入再走完整流程。
     */
    public static JSONObject clipboardRule(String text) {
        String body = normalize(text);
        if (TextUtils.isEmpty(body) || body.length() > 512 * 1024) return null;
        try {
            if (body.startsWith("rule://")) body = body.substring("rule://".length()).trim();
            String[] parts = body.split(MARK, -1);
            String payload = body;
            int typeIndex = -1;
            if (parts.length >= 3) {
                if (isRuleType(parts[1].trim())) typeIndex = 1;
                else {
                    for (int i = 1; i < parts.length - 1; i++) {
                        if (isRuleType(parts[i].trim())) {
                            typeIndex = i;
                            break;
                        }
                    }
                }
            }
            // 没有 ￥ 段、也不是纯 JSON/base64 的文本，一律当普通文字，不打扰用户
            if (typeIndex < 0 && !body.startsWith("{") && !body.startsWith("base64://")) return null;
            if (typeIndex >= 0) payload = join(parts, typeIndex + 1);
            payload = stripMark(payload).trim();
            if (payload.startsWith("base64://")) payload = decodeBase64Rule(payload).trim();
            if (!payload.startsWith("{")) return null;
            JSONObject json = new JSONObject(payload);
            return isRule(json) ? json : null;
        } catch (Throwable e) {
            return null;
        }
    }

    public static String clipboardRuleTitle(String text) {
        JSONObject json = clipboardRule(text);
        if (json == null) return null;
        String title = json.optString("title").trim();
        return TextUtils.isEmpty(title) ? null : title;
    }

    /**
     * 这条口令是不是已经导入过（同标题且 url / find_rule / pages 完全一样）。
     * 只是内容相同就不重复提示；规则真升级过（这三处有变化）仍会提示，方便覆盖导入。
     */
    public static boolean isImported(String text) {
        JSONObject json = clipboardRule(text);
        if (json == null) return false;
        String title = json.optString("title").trim();
        if (TextUtils.isEmpty(title)) return false;
        File[] dirs = root().listFiles(File::isDirectory);
        if (dirs == null) return false;
        for (File dir : dirs) {
            File file = new File(dir, "rule.json");
            String raw = readFileQuietly(file);
            // 先按原文粗筛标题，避免每条规则都完整解析（站点多时 onResume 会被拖慢）
            if (TextUtils.isEmpty(raw) || !raw.contains(title)) continue;
            JSONObject saved = readJson(file);
            if (saved == null) continue;
            if (!title.equals(saved.optString("title").trim())) continue;
            if (same(json.optString("url"), saved.optString("url"))
                    && same(json.optString("find_rule"), saved.optString("find_rule"))
                    && same(json.optString("pages"), saved.optString("pages"))) {
                return true;
            }
        }
        return false;
    }

    private static String readFileQuietly(File file) {
        try {
            if (file == null || !file.exists()) return "";
            return new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (Throwable e) {
            return "";
        }
    }

    /** 按标题找已导入的规则（hiker 的跨小程序跳转 hiker://page/xx?rule=标题 会用到）。 */
    public static JSONObject ruleByTitle(String title) {
        if (TextUtils.isEmpty(title)) return null;
        File[] dirs = root().listFiles(File::isDirectory);
        if (dirs == null) return null;
        for (File dir : dirs) {
            JSONObject saved = readJson(new File(dir, "rule.json"));
            if (saved == null) continue;
            if (title.equals(saved.optString("title").trim())) return saved;
        }
        return null;
    }

    private static boolean same(String a, String b) {
        return normalize(a).equals(normalize(b));
    }

    private static boolean isRule(JSONObject json) {
        return json != null && (!TextUtils.isEmpty(json.optString("url")) || !TextUtils.isEmpty(json.optString("find_rule")));
    }

    private static boolean isRuleType(String type) {
        return T_HOME.equals(type) || T_HOME_V2.equals(type) || T_HOME_URL.equals(type);
    }

    private static String decodeBase64Rule(String payload) throws Exception {
        // hiker 的格式：base64://@<标题>@<base64 的 JSON>
        String[] parts = payload.split("@");
        if (parts.length < 3) throw new IllegalArgumentException("base64 口令格式有误");
        String b64 = parts[2].replaceAll("[\\r\\n\\s]", "");
        try {
            return new String(Base64.getDecoder().decode(pad(b64)), StandardCharsets.UTF_8);
        } catch (Throwable e) {
            throw new IllegalArgumentException("base64 解码失败：" + e.getMessage());
        }
    }

    private static String pad(String b64) {
        int mod = b64.length() % 4;
        if (mod == 1) return b64;
        if (mod == 2) return b64 + "==";
        if (mod == 3) return b64 + "=";
        return b64;
    }

    private static String stripMark(String text) {
        String value = text;
        while (value.endsWith(MARK)) value = value.substring(0, value.length() - MARK.length());
        return value;
    }

    private static String join(String[] parts, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < parts.length; i++) {
            if (i > from) sb.append(MARK);
            sb.append(parts[i]);
        }
        return sb.toString();
    }

    private static String normalize(String text) {
        if (text == null) return "";
        String value = text.replace("\r", "");
        if (value.startsWith("\ufeff")) value = value.substring(1);
        return value.trim();
    }

    /**
     * 导入一个文件：zip 包按条目逐个安装，纯文本/JSON 直接安装。
     *
     * @return 本次导入的站点 id（顺序即打包顺序）。调用方要据此提示「跳到哪个站点」，
     *         所以这里必须回 id 而不是只给条数——条数对不上人，也选不出跳转目标。
     */
    public static List<String> importFile(File file) throws Exception {
        if (file == null || !file.exists()) throw new IllegalArgumentException("文件不存在");
        byte[] bytes;
        try {
            bytes = java.nio.file.Files.readAllBytes(file.toPath());
        } catch (Throwable e) {
            bytes = Path.read(file).getBytes(StandardCharsets.UTF_8);
        }
        SpiderDebug.log(TAG, "importFile path=%s size=%d", file.getAbsolutePath(), bytes.length);
        if (isZip(bytes)) return importZip(file);
        String text = new String(bytes, StandardCharsets.UTF_8).trim();
        return importText(text);
    }

    private static List<String> importZip(File file) throws Exception {
        List<String> ids = new ArrayList<>();
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(file)) {
            java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                java.util.zip.ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                byte[] data = readAll(zip.getInputStream(entry));
                String name = entry.getName();
                if (name.endsWith(".json")) {
                    try {
                        JSONObject json = new JSONObject(new String(data, StandardCharsets.UTF_8));
                        if (json.has("url") || json.has("find_rule")) {
                            ids.add(save(json));
                            continue;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                // 非规则文件（JS 插件/模块）挂到同名站点目录下
                String id = safeId(com.github.catvod.utils.Util.md5(name));
                File dir = dirOf(id);
                if (!dir.exists()) dir.mkdirs();
                Path.write(new File(dir, new File(name).getName()), data);
            }
        }
        return ids;
    }

    private static String save(JSONObject json) throws Exception {
        String title = json.optString("title");
        String id = safeId(TextUtils.isEmpty(title) ? com.github.catvod.utils.Util.md5(json.toString()) : title);
        File dir = dirOf(id);
        if (!dir.exists() && !dir.mkdirs()) throw new IllegalArgumentException("无法创建目录");
        Path.write(new File(dir, "rule.json"), json.toString(2).getBytes(StandardCharsets.UTF_8));
        SpiderDebug.log(TAG, "save id=%s title=%s class=%s url=%s dir=%s", id, title,
                json.optString("class_name"), json.optString("url"), dir.getAbsolutePath());
        return id;
    }

    /**
     * 口令的反向生成，照搬 hiker {@code AutoImportHelper.getCommand} + 复制处的前缀：
     * {@code rule://海阔视界规则分享，当前分享的是：小程序￥home_rule￥<JSON>}。
     * 原文不加密、末尾不带 ￥——hiker 就是这么贴的，别的海阔用户拿到能直接用。
     */
    public static String toCommand(String id) {
        JSONObject json = rule(id);
        if (json == null) return "";
        return "rule://海阔视界规则分享，当前分享的是：小程序" + MARK + T_HOME + MARK + json;
    }

    /** 宿主桥只需装一次：重复装会反复 new 桥对象，且 HikerProxy.install 每次都会重登记路由。 */
    private static volatile boolean hostInstalled;

    /**
     * 注册宿主能力桥（对应 hiker 里 JSEngine 直接调 EventBus/剪贴板的那部分）。
     * 只登记 webhtv 真能做的事，做不到的直接写调试日志，让规则"没反应"但不崩。
     */
    public static void installHost(android.content.Context context) {
        if (hostInstalled) return;
        synchronized (HikerSiteStore.class) {
            if (hostInstalled) return;
            installHostOnce(context);
            hostInstalled = true;
        }
    }

    private static void installHostOnce(android.content.Context context) {
        final android.content.Context app = context == null ? null : context.getApplicationContext();
        com.fongmi.hiker.compat.HikerHost.setSink(new com.fongmi.hiker.compat.HikerHost.Sink() {
            @Override
            public void loading(boolean show, String text) {
                SpiderDebug.log(TAG, "hiker loading show=%s text=%s", show, text);
            }

            @Override
            public void copy(String text) {
                if (app == null || TextUtils.isEmpty(text)) return;
                try {
                    android.content.ClipboardManager manager = (android.content.ClipboardManager) app.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                    if (manager != null) manager.setPrimaryClip(android.content.ClipData.newPlainText("hiker", text));
                    SpiderDebug.log(TAG, "hiker copy len=%d", text.length());
                } catch (Throwable e) {
                    SpiderDebug.log(TAG, "hiker copy fail msg=%s", e.getMessage());
                }
            }

            @Override
            public void pageMeta(String type, String value) {
                SpiderDebug.log(TAG, "hiker page %s=%s", type, value);
            }

            @Override
            public void ui(String action, String value) {
                SpiderDebug.log(TAG, "hiker ui %s=%s", action, value);
            }

            @Override
            public String fetchByWebView(String url, java.util.Map<String, Object> options) {
                SpiderDebug.log(TAG, "hiker fcbw via sink url=%s", url);
                return HikerWebCapture.html(url, null, null, 30000L, "");
            }
        });
        // 手册「使用WebView获取源码」「后台执行webRule的代码」：走宿主无窗口 WebView
        com.fongmi.hiker.compat.HikerHost.setWebBridge(new com.fongmi.hiker.compat.HikerHost.WebBridge() {
            @Override
            public String html(String url, java.util.Map<String, String> headers, java.util.List<String> blockRules, long timeoutMs, String checkJs) {
                return HikerWebCapture.html(url, headers, blockRules, timeoutMs, checkJs);
            }

            @Override
            public String eval(String url, java.util.Map<String, String> headers, java.util.List<String> blockRules, long timeoutMs, String js, long intervalMs) {
                return HikerWebCapture.eval(url, headers, blockRules, timeoutMs, js, intervalMs);
            }
        });
        // 规则本地代理复用宿主 HTTP 端口（/hiker/m3u8/…），这里把基地址来源注册进去
        com.fongmi.android.tv.server.process.HikerProxy.install();
        // 规则要的界面能力（确认框/选择框/二维码/扫码/动作链接）交给宿主已有界面组件
        HikerUi.install();
        // 规则要的播放能力（refreshVideoUrl）转给当前播放页
        HikerPlay.install();
        com.fongmi.hiker.compat.HikerHost.setRuleBridge(new com.fongmi.hiker.compat.HikerHost.RuleBridge() {
            @Override
            public String jsonByTitle(String title) {
                return HikerSiteStore.jsonByTitle(title);
            }

            @Override
            public java.util.List<String> allJson() {
                return HikerSiteStore.allRuleJson();
            }

            @Override
            public boolean saveStorage(String title, String storage) {
                return HikerSiteStore.saveStorage(title, storage);
            }
        });
    }

    /** 规则库里的全部规则 JSON（$.getRuleCount / $.getLastRules 用）。 */
    public static List<String> allRuleJson() {
        List<String> result = new ArrayList<>();
        File dir = root();
        File[] dirs = dir.exists() ? dir.listFiles(File::isDirectory) : null;
        if (dirs == null) return result;
        for (File item : dirs) {
            File rule = new File(item, "rule.json");
            if (!rule.exists()) continue;
            try {
                result.add(new String(java.nio.file.Files.readAllBytes(rule.toPath()), StandardCharsets.UTF_8));
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "allRuleJson read fail %s msg=%s", rule.getAbsolutePath(), e.getMessage());
            }
        }
        return result;
    }

    /** 按标题取规则 JSON（$.getItem 等按规则找 storage 用）。 */
    public static String jsonByTitle(String title) {
        JSONObject json = jsonOfTitle(title);
        return json == null ? null : json.toString();
    }

    /** 回写某条规则的 storage 字段（$.setItem / $.clearItem 用），只改这一个字段。 */
    public static boolean saveStorage(String title, String storage) {
        JSONObject json = jsonOfTitle(title);
        if (json == null) return false;
        File dir = dirOf(safeId(title));
        if (!dir.exists() && !dir.mkdirs()) return false;
        try {
            json.put("storage", storage);
            Path.write(new File(dir, "rule.json"), json.toString(2).getBytes(StandardCharsets.UTF_8));
            SpiderDebug.log(TAG, "saveStorage title=%s len=%d", title, storage == null ? 0 : storage.length());
            return true;
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "saveStorage fail title=%s msg=%s", title, e.getMessage());
            return false;
        }
    }

    private static JSONObject jsonOfTitle(String title) {
        JSONObject json = readJson(new File(dirOf(safeId(title)), "rule.json"));
        if (json != null && title.equals(json.optString("title"))) return json;
        for (String item : allRuleJson()) {
            JSONObject object = null;
            try {
                object = new JSONObject(item);
            } catch (Throwable ignored) {
            }
            if (object != null && title.equals(object.optString("title"))) return object;
        }
        return null;
    }

    public static boolean delete(String id) {
        File dir = dirOf(id);
        if (dir.exists()) return deleteTree(dir);
        return true;
    }

    private static boolean deleteTree(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        return file.delete();
    }

    private static String safeId(String name) {
        String id = name.replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
        return id.length() > 64 ? id.substring(0, 40) + "_" + com.github.catvod.utils.Util.md5(name).substring(0, 8) : id;
    }

    private static boolean isZip(byte[] bytes) {
        return bytes != null && bytes.length > 4 && (bytes[0] & 0xFF) == 0x50 && (bytes[1] & 0xFF) == 0x4B;
    }

    private static byte[] readAll(java.io.InputStream in) throws Exception {
        try (java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int len;
            while ((len = in.read(buf)) > 0) out.write(buf, 0, len);
            return out.toByteArray();
        }
    }

    private static JSONObject readJson(File file) {
        try {
            String text = Path.read(file);
            return TextUtils.isEmpty(text) ? new JSONObject() : new JSONObject(text);
        } catch (Throwable e) {
            return new JSONObject();
        }
    }
}
