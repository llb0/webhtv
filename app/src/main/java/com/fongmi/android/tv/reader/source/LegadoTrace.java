package com.fongmi.android.tv.reader.source;

import android.text.TextUtils;
import android.util.Log;

/**
 * 书源解析诊断日志。
 *
 * <p>书源规则失败时不能静默返回空，否则只能看到“没内容”，无法判断是分类 JS、列表规则、
 * 书名规则还是详情/目录规则的问题。这里统一输出源名、阶段、规则和结果规模，正文/html
 * 只截断到有限长度，避免日志爆炸。</p>
 */
public final class LegadoTrace {

    private static final String TAG = "TV-legado";
    private static final int MAX = 600;

    private LegadoTrace() {
    }

    public static void stage(String stage, LegadoSource source, String message) {
        Log.d(TAG, "[" + (source == null ? "?" : source.displayName()) + "] " + stage + " " + cut(message));
    }

    public static void rule(String stage, LegadoSource source, String rule, String message) {
        Log.d(TAG, "[" + (source == null ? "?" : source.displayName()) + "] " + stage
                + " rule=" + cut(rule) + " " + cut(message));
    }

    public static void fail(String stage, LegadoSource source, String rule, Throwable error) {
        Log.w(TAG, "[" + (source == null ? "?" : source.displayName()) + "] " + stage
                + " rule=" + cut(rule) + " error=" + (error == null ? "empty" : error.getClass().getSimpleName()
                + ": " + error.getMessage()));
    }

    private static String cut(String value) {
        if (TextUtils.isEmpty(value)) return "";
        String text = value.replace('\n', ' ').replace('\r', ' ').trim();
        return text.length() <= MAX ? text : text.substring(0, MAX) + "…";
    }
}
