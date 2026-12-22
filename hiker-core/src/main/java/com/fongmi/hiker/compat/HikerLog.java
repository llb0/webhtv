package com.fongmi.hiker.compat;

import android.util.Log;

/** 原 hiker 用 timber 打日志；这里统一落到 logcat，前缀固定，便于过滤。 */
public final class HikerLog {

    private static final String TAG = "Hiker";
    private static boolean enabled = true;

    private HikerLog() {
    }

    public static void setEnabled(boolean value) { enabled = value; }

    public static void d(String msg, Object... args) { if (!enabled) return; Log.d(TAG, format(msg, args)); }

    public static void i(String msg, Object... args) { if (!enabled) return; Log.i(TAG, format(msg, args)); }

    public static void w(String msg, Object... args) { if (!enabled) return; Log.w(TAG, format(msg, args)); }

    public static void e(String msg, Object... args) { Log.e(TAG, format(msg, args)); }

    public static void e(Throwable e) {
        if (e == null) return;
        Log.e(TAG, Log.getStackTraceString(e));
    }

    private static String format(String msg, Object... args) {
        if (msg == null) return "null";
        if (args == null || args.length == 0) return msg;
        try {
            return String.format(msg, args);
        } catch (Throwable e) {
            return msg;
        }
    }
}
