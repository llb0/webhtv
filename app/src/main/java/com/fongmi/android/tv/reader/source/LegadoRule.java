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

    private LegadoRule() {
    }

    private static LegadoAnalyzeRule analyzer(Object base, Context ctx) {
        LegadoAnalyzeRule rule = new LegadoAnalyzeRule();
        rule.setContent(base, ctx == null ? null : ctx.baseUrl);
        if (ctx != null) {
            // source/book/keyword/page 必须跟随本次规则求值，不能由全局静态执行器提供。
            rule.setJsEvaluator((js, result, baseUrl) -> LegadoJs.eval(
                    js, ctx.source, ctx.book, baseUrl == null ? "" : baseUrl,
                    result, ctx.keyword, ctx.page, ctx.raw));
        }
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

    /**
     * 一次规则求值会话。
     *
     * Legado 的 BookInfo/BookList/BookChapterList 各自复用一个 AnalyzeRule：
     * init 的 @put 变量、setContent(item) 后的子规则都依赖同一个实例。
     * 以前每个字段 new 一个 AnalyzeRule，规则虽然一样，变量和内容上下文却不连续。
     */
    public static class Session {
        private final LegadoAnalyzeRule rule;
        private Context ctx;
        private Object content;

        public Session(Object content, Context ctx) {
            this.ctx = ctx;
            this.content = content;
            rule = analyzer(content, ctx);
        }

        public Session setContent(Object content) {
            if (content != null) {
                this.content = content;
                rule.setContent(content, rule.getBaseUrl());
            }
            return this;
        }

        /** 换到下一页：内容、baseUrl、JS 里的页面原文一起更新，变量表继续沿用。 */
        public Session setPage(String raw, String baseUrl) {
            ctx = ctx == null ? null : ctx.withPage(raw, baseUrl);
            content = raw == null ? "" : raw;
            rule.setContent(content, baseUrl);
            if (ctx != null) {
                rule.setJsEvaluator((js, result, base) -> LegadoJs.eval(
                        js, ctx.source, ctx.book, base == null ? "" : base,
                        result, ctx.keyword, ctx.page, ctx.raw));
            }
            return this;
        }

        public String string(String ruleStr) {
            try {
                String value = rule.getString(ruleStr);
                // Legado 的 JSON 规则允许直接写对象字段名（如 turl）。个别 JSONPath
                // 实现对裸字段名兼容不同，规则求值为空时按 Legado 的 JSON 对象语义再取一次。
                if (value == null || value.isEmpty()) {
                    if (content instanceof com.google.gson.JsonObject && ruleStr != null
                            && ruleStr.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                        com.google.gson.JsonElement node = ((com.google.gson.JsonObject) content).get(ruleStr);
                        if (node != null && node.isJsonPrimitive()) return node.getAsString();
                    }
                }
                return value == null ? "" : value;
            } catch (Throwable e) {
                return "";
            }
        }

        public Object element(String ruleStr) {
            try {
                return rule.getElement(ruleStr);
            } catch (Throwable e) {
                return null;
            }
        }

        public List<Object> nodes(String ruleStr) {
            try {
                return rule.getElements(ruleStr);
            } catch (Throwable e) {
                return new ArrayList<>();
            }
        }

        /** 等价于 Legado AnalyzeRule.getStringList：把规则结果按行/JSON 数组展开。 */
        public List<String> strings(String ruleStr) {
            List<String> out = new ArrayList<>();
            String value = string(ruleStr);
            if (value == null) return out;
            String text = value.trim();
            if (text.isEmpty()) return out;
            if (text.startsWith("[")) {
                try {
                    com.google.gson.JsonElement element = com.google.gson.JsonParser.parseString(text);
                    if (element.isJsonArray()) {
                        for (com.google.gson.JsonElement child : element.getAsJsonArray()) {
                            if (child.isJsonPrimitive()) out.add(child.getAsString());
                        }
                        return out;
                    }
                } catch (Throwable ignore) {
                }
            }
            for (String line : text.split("\\r?\\n")) {
                if (!line.trim().isEmpty()) out.add(line.trim());
            }
            return out;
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

        public Context withPage(String raw, String baseUrl) {
            return new Context(source, raw, baseUrl, book, keyword, page);
        }
    }
}
