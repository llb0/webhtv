package com.fongmi.android.tv.reader.source;

import io.legado.app.model.analyzeRule.LegadoAnalyzeRule;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Legado 规则桥。
 *
 * 这里不再拆分或解释规则：所有规则交给 LegadoAnalyzeRule（Legado AnalyzeRule 的 JVM 版）。
 * 只保留 webhtv 的页面上下文（source/raw/baseUrl/book）和 JS 执行器注入。
 */
public final class LegadoRule {

    static {
        LegadoAnalyzeRule.setJsEvaluator((js, result, baseUrl) ->
                LegadoJs.eval(js, null, null, baseUrl == null ? "" : baseUrl, result, "", 1));
    }

    private LegadoRule() {
    }

    private static LegadoAnalyzeRule analyzer(Object base, Context ctx) {
        LegadoAnalyzeRule rule = new LegadoAnalyzeRule();
        rule.setContent(base, ctx == null ? null : ctx.baseUrl);
        return rule;
    }

    public static List<Object> nodes(String rule, Object base, Context ctx) {
        if (rule == null || rule.isEmpty() || base == null) return new ArrayList<>();
        try {
            return analyzer(base, ctx).getElements(rule);
        } catch (Throwable e) {
            LegadoTrace.fail("rule-nodes", ctx == null ? null : ctx.source, rule, e);
            return new ArrayList<>();
        }
    }

    public static String string(String rule, Object base, Context ctx) {
        if (rule == null || rule.isEmpty() || base == null) return "";
        try {
            return analyzer(base, ctx).getString(rule);
        } catch (Throwable e) {
            LegadoTrace.fail("rule-string", ctx == null ? null : ctx.source, rule, e);
            return "";
        }
    }

    public static String html(String rule, Object base, Context ctx) {
        if (rule == null || rule.isEmpty() || base == null) return "";
        try {
            return analyzer(base, ctx).getString(rule);
        } catch (Throwable e) {
            LegadoTrace.fail("rule-html", ctx == null ? null : ctx.source, rule, e);
            return "";
        }
    }

    public static class Context {
        public final LegadoSource source;
        public final String raw;
        public final String baseUrl;
        public final Map<String, String> book;
        public final String keyword;
        public final int page;

        public Context(LegadoSource source, String raw, String baseUrl, Map<String, String> book) {
            this(source, raw, baseUrl, book, "", 1);
        }

        public Context(LegadoSource source, String raw, String baseUrl, Map<String, String> book,
                       String keyword, int page) {
            this.source = source;
            this.raw = raw == null ? "" : raw;
            this.baseUrl = baseUrl == null ? "" : baseUrl;
            this.book = book;
            this.keyword = keyword == null ? "" : keyword;
            this.page = page;
        }

        public Context withBook(Map<String, String> book) {
            return new Context(source, raw, baseUrl, book, keyword, page);
        }
    }
}
