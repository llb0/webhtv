package com.fongmi.hiker.compat;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.widget.Toast;

import com.alibaba.fastjson.JSON;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * hiker 引擎与宿主（webhtv）之间唯一的接触面。
 *
 * <p>原 hiker 直接摸 Application / LitePal / EventBus / XPopup；本模块不接这些框架，
 * 全部收口到这里：宿主在启动时 {@link #init(Context)}，需要弹窗时实现 {@link UiBridge}。
 */
public final class HikerEnv {

    /** 宿主 UI 桥：toast 之外的交互（confirm/input 等）。未注册时只写日志，不阻塞解析。 */
    public interface UiBridge {

        /** 确认弹窗。onResult 在任意线程回调，true=确定。 */
        void confirm(String title, String message, Result result);

        interface Result {
            void onResult(boolean ok);
        }
    }

    private static Context app;
    private static SharedPreferences prefs;
    private static UiBridge ui;
    private static boolean traceLog;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private HikerEnv() {
    }

    public static void init(Context context) {
        if (context == null) return;
        app = context.getApplicationContext();
        prefs = app.getSharedPreferences("hiker", Context.MODE_PRIVATE);
    }

    public static void setUiBridge(UiBridge bridge) {
        ui = bridge;
    }

    public static Context app() {
        return app;
    }

    public static SharedPreferences prefs() {
        return prefs;
    }

    public static boolean isTraceLog() {
        return traceLog;
    }

    public static void setTraceLog(boolean value) {
        traceLog = value;
    }

    public static void toast(String msg) {
        if (TextUtils.isEmpty(msg) || app == null) return;
        MAIN.post(() -> Toast.makeText(app, msg, Toast.LENGTH_SHORT).show());
    }

    public static void confirm(String title, String message, UiBridge.Result result) {
        if (ui == null) {
            HikerLog.w("confirm 忽略（宿主未注册 UI 桥）：%s / %s", title, message);
            if (result != null) result.onResult(false);
            return;
        }
        MAIN.post(() -> ui.confirm(title == null ? "" : title, message == null ? "" : message, ok -> {
            if (result != null) result.onResult(ok);
        }));
    }

    /** hiker 的 rules 根目录（对应原 getRootDir 下的 rules）。 */
    public static File rulesRoot() {
        File root = app == null ? null : app.getExternalFilesDir(null);
        if (root == null) root = app == null ? new File("/") : app.getFilesDir();
        return new File(root, "hiker");
    }

    /** hiker://files 的映射根：<rules>/files。 */
    public static File filesRoot() {
        return new File(rulesRoot(), "files");
    }

    /** 读模块自带 asset（Hikerurl.js 等 JS 胶水）。 */
    public static String assetString(String name) {
        if (app == null || TextUtils.isEmpty(name)) return "";
        // assets 不保证 available() 给出完整长度（压缩/流式 asset 会返回 0），
        // 之前按 available() 一次分配再读，读成空串会让 $ 插件失效，这里改成按块读到 EOF。
        try (InputStream is = app.getAssets().open(name)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int r;
            while ((r = is.read(buf)) > 0) out.write(buf, 0, r);
            return out.toString("UTF-8");
        } catch (Throwable e) {
            HikerLog.e(e);
            return "";
        }
    }

    public static String appVersion() {
        if (app == null) return "";
        try {
            return app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName;
        } catch (Throwable e) {
            return "";
        }
    }

    public static String kvGet(String key, String def) {
        return prefs == null ? def : prefs.getString(key, def);
    }

    public static void kvPut(String key, String value) {
        if (prefs != null) prefs.edit().putString(key, value).apply();
    }

    public static String toJson(Object o) {
        try {
            return JSON.toJSONString(o);
        } catch (Throwable e) {
            return "{}";
        }
    }

    /** 票根用的临时 id。 */
    public static String uuid() {
        return java.util.UUID.randomUUID().toString();
    }

    /** 本机局域网 IP（原实现走 LocalServerParser，这里只做简单网卡遍历）。 */
    public static String ip() {
        try {
            java.util.Enumeration<java.net.NetworkInterface> nifs = java.net.NetworkInterface.getNetworkInterfaces();
            while (nifs.hasMoreElements()) {
                java.net.NetworkInterface nif = nifs.nextElement();
                java.util.Enumeration<java.net.InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    java.net.InetAddress addr = addrs.nextElement();
                    if (addr instanceof java.net.Inet4Address && !addr.isLoopbackAddress()) {
                        String host = addr.getHostAddress();
                        if (host != null && !host.startsWith("127.")) return host;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }
}
