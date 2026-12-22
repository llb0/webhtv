package com.fongmi.android.tv.plugin.hiker;

import android.text.TextUtils;

import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.hiker.compat.HikerLog;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Path;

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
 * ② 明文口令：{@code rule://} + Base64({@code ￥home_rule￥<JSON>￥})；
 * ③ 云剪贴板：本质是把口令文本从远端取回来，取回后与②同一套解析。
 */
public final class HikerSiteStore {

    private static final String TAG = "hiker";
    public static final String DIR = "hiker";
    private static final String HOME_RULE = "home_rule";
    private static final String HOME_RULE_V2 = "home_rule_v2";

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
            Site site = Site.get("HIKER_" + item.getName(), title);
            site.setType(3);
            site.setApi("hiker://site/" + item.getName());
            site.setSearchable(TextUtils.isEmpty(json.optString("search_url")) ? 0 : 1);
            site.setChangeable(1);
            SpiderDebug.log(TAG, "site id=%s title=%s search=%s", site.getKey(), title, site.isSearchable());
            result.add(site);
        }
        return result;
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
     * @return 新站点 id；失败抛异常由调用方提示
     */
    public static String importText(String text) throws Exception {
        installLogSink();
        SpiderDebug.log(TAG, "importText len=%d prefix=%s", text == null ? 0 : text.length(), text == null ? "" : text.substring(0, Math.min(12, text.length())));
        String raw = unwrap(text);
        if (TextUtils.isEmpty(raw)) throw new IllegalArgumentException("内容为空");
        JSONObject json = new JSONObject(raw);
        if (TextUtils.isEmpty(json.optString("url")) && TextUtils.isEmpty(json.optString("find_rule"))) {
            throw new IllegalArgumentException("不是有效的海阔规则（缺少 url / find_rule）");
        }
        return save(json);
    }

    /** 导入一个文件：zip 包按条目逐个安装，纯文本/JSON 直接安装。 */
    public static int importFile(File file) throws Exception {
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
        if (text.startsWith("{")) {
            importText(text);
            return 1;
        }
        return importText(text) == null ? 0 : 1;
    }

    private static int importZip(File file) throws Exception {
        int count = 0;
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
                            save(json);
                            count++;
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
        return count;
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

    private static String unwrap(String text) {
        if (text == null) return "";
        String value = text.trim();
        if (value.startsWith("rule://")) value = value.substring("rule://".length());
        if (value.startsWith("￥")) {
            int end = value.lastIndexOf("￥");
            if (end > 0) value = value.substring(1, end);
        }
        if (value.startsWith(HOME_RULE_V2 + "￥")) value = value.substring((HOME_RULE_V2 + "￥").length());
        else if (value.startsWith(HOME_RULE + "￥")) value = value.substring((HOME_RULE + "￥").length());
        if (value.endsWith("￥")) value = value.substring(0, value.length() - 1);
        if (!value.startsWith("{")) {
            try {
                value = new String(Base64.getDecoder().decode(value.trim()), StandardCharsets.UTF_8);
            } catch (Throwable ignored) {
            }
        }
        return value.trim();
    }

    /** 口令的反向生成（供「分享」使用，和 hiker 的完整编码一致）。 */
    public static String toCommand(String id) {
        JSONObject json = rule(id);
        if (json == null) return "";
        String raw = "￥" + HOME_RULE + "￥" + json + "￥";
        return "rule://" + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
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
