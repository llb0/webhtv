package com.fongmi.android.tv.reader.source;

import android.text.TextUtils;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import io.legado.app.model.analyzeRule.LegadoRuleEngine;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Legado 规则求值器。
 *
 * <p>HTML/JSON 选择交给 {@code legado-core} 里的 Legado 原分析器；这里只处理 JS 后缀、
 * {{}} 模板和 webhtv 的上下文变量。</p>
 */
public final class LegadoRule {

    private static final Pattern ATTR_SUFFIX = Pattern.compile("(.*)/@([A-Za-z0-9_:.-]+)$", Pattern.DOTALL);
    private static final Pattern TEXT_SUFFIX = Pattern.compile("(.*)/text\\(\\)$", Pattern.DOTALL);
    // Legado 的 class.xxx.0 / tag.a.0 是索引选择，不是 CSS 类名，jsoup 不认这种写法。
    private static final Pattern CSS_INDEX = Pattern.compile("(.+)\\.(-?\\d+)$");
    private static final Pattern JS_SUFFIX = Pattern.compile("^(.*?)<js>(.*)</js>$", Pattern.DOTALL);
    private static final Pattern AT_JS_SUFFIX = Pattern.compile("^(.*?)@js:(.*)$", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern TEMPLATE = Pattern.compile("\\{\\{(.*?)\\}\\}", Pattern.DOTALL);

    private LegadoRule() {
    }

    public static List<Object> nodes(String rule, Object base, Context ctx) {
        // 空规则在 Legado 里返回空，而不是把整个节点当结果。以前这里返回 base，
        // 会让详情/正文的空规则直接拿到整页文本（甚至整页 HTML）。
        if (TextUtils.isEmpty(rule)) return Collections.emptyList();
        String value = rule.trim();
        if ((isKernelHtmlRule(value) && (base instanceof Element || base instanceof Document))
                || isKernelJsonRule(value, base, ctx)) {
            return selectPart(value, Collections.singletonList(base), ctx);
        }
        // @js 里可能出现 || 和 ##，不做拆分。
        if (!value.startsWith("@js:") && !value.startsWith("<js>") && value.contains("||")) {
            for (String part : value.split("\\|\\|")) {
                List<Object> result = nodes(part, base, ctx);
                if (!result.isEmpty()) return result;
            }
            return Collections.emptyList();
        }
        return selectPart(value, Collections.singletonList(base), ctx);
    }

    public static String string(String rule, Object base, Context ctx) {
        if (rule != null && rule.contains("##")) {
            return replaceRegex(string(splitRegexBase(rule), base, ctx), rule);
        }
        if (isKernelJsonRule(rule, base, ctx)) {
            String text = LegadoRuleEngine.jsonString(jsonRaw(base, ctx), rule);
            if (text != null && !text.isEmpty()) return text.trim();
        }
        if (isKernelHtmlRule(rule) && (base instanceof Element || base instanceof Document)) {
            String text = LegadoRuleEngine.htmlString(base, rule);
            if (text != null && !text.isEmpty()) return text.trim();
        }
        List<Object> nodes = nodes(rule, base, ctx);
        return nodes.isEmpty() ? "" : value(nodes.get(0)).trim();
    }

    public static String html(String rule, Object base, Context ctx) {
        if (rule != null && rule.contains("##")) {
            return replaceRegex(html(splitRegexBase(rule), base, ctx), rule);
        }
        if (isKernelJsonRule(rule, base, ctx)) {
            String text = LegadoRuleEngine.jsonString(jsonRaw(base, ctx), rule);
            if (text != null && !text.isEmpty()) return text;
        }
        if (isKernelHtmlRule(rule) && (base instanceof Element || base instanceof Document)) {
            String text = LegadoRuleEngine.htmlString(base, rule);
            if (text != null && !text.isEmpty()) return text;
        }
        List<Object> nodes = nodes(rule, base, ctx);
        if (nodes.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        for (Object node : nodes) {
            String part = htmlValue(node);
            if (part == null || part.isEmpty()) continue;
            if (out.length() > 0) out.append('\n');
            out.append(part);
        }
        return out.toString();
    }

    private static List<Object> selectPart(String raw, List<Object> bases, Context ctx) {
        String part = raw == null ? "" : raw.trim();
        if (part.isEmpty()) return new ArrayList<>(bases);
        List<Object> out = new ArrayList<>();
        for (Object base : bases) {
            List<Object> one = selectOne(part, base, ctx);
            if (one != null) out.addAll(one);
        }
        return out;
    }

    private static List<Object> selectOne(String rule, Object base, Context ctx) {
        if (base == null) return Collections.emptyList();
        String value = rule == null ? "" : rule.trim();
        // 先展开 {{规则}} 模板；Legado 常见于 kind/书址这类“模板 + <js>后处理”的写法。
        boolean templateExpanded = value.contains("{{");
        if (templateExpanded) value = interpolate(value, base, ctx);
        // Legado 的 selector<js>...</js> / selector@js:... 表示先取值，再把结果作为
        // JS 的 result 执行。以前整串交给 JSON/CSS，bookUrl 这种规则永远为空。
        Matcher jsSuffix = JS_SUFFIX.matcher(value);
        if (templateExpanded && !jsSuffix.matches() && !AT_JS_SUFFIX.matcher(value).matches()) {
            // Legado 把 {{...}} 当成字符串拼接：整段展开后就是字面量，不能再拿它去跑 CSS/JSONPath。
            // 以前 URL 模板展开成 https://...?id=123 后还会继续按规则解析，结果永远是空。
            String outside = TEMPLATE.matcher(value).replaceAll("");
            if (!looksLikeSelector(outside)) {
                List<Object> literal = new ArrayList<>();
                literal.add(value);
                return literal;
            }
        }
        if (jsSuffix.matches() && !jsSuffix.group(1).trim().isEmpty()) {
            // 模板展开后的前缀是字面量，不能再当 CSS/JSON 规则求值，否则 kind 的 JS 收到空 result。
            Object selected = templateExpanded
                    ? jsSuffix.group(1)
                    : firstOrString(selectOne(jsSuffix.group(1), base, ctx));
            return js(jsSuffix.group(2), selected, ctx);
        }
        Matcher atJsSuffix = AT_JS_SUFFIX.matcher(value);
        if (atJsSuffix.matches() && !atJsSuffix.group(1).trim().isEmpty()) {
            Object selected = templateExpanded
                    ? atJsSuffix.group(1)
                    : firstOrString(selectOne(atJsSuffix.group(1), base, ctx));
            return js(atJsSuffix.group(2), selected, ctx);
        }
        rule = value;
        // 规则选择交给 Legado 内核；这里只保留 JS 后缀和模板展开。
        if (isKernelJsonRule(rule, base, ctx)) {
            List<Object> kernel = LegadoRuleEngine.jsonNodes(jsonRaw(base, ctx), rule);
            if (!kernel.isEmpty()) return kernel;
        }
        if (isKernelHtmlRule(rule)) {
            List<Object> kernel = LegadoRuleEngine.htmlNodes(base, rule);
            if (!kernel.isEmpty()) return kernel;
        }
        // JSON 书源的字段规则通常不带 $，例如 name:"title"、chapterName:"chapterName"。
        // 以前只把 $ 开头当 JSON，导致书名/章节名在 JSON 源上全部为空。
        if (base instanceof JsonElement && !rule.startsWith("/") && !rule.startsWith("@") && !rule.startsWith("$")) {
            List<Object> jsonNodes = json(rule, base, ctx);
            if (!jsonNodes.isEmpty()) return jsonNodes;
        }
        // @tag.xxx 是选择子节点，不是属性；必须排在单属性规则之前。
        if (rule.startsWith("@tag.")) return css(rule, base);
        // 单独的 @text/@html/@href/@src：Legado 表示直接取 base 自身，不能再走 css 选择器。
        if (rule.matches("@[A-Za-z0-9_:.-]+")) return attribute(rule.substring(1), base);
        if (rule.startsWith("@css:")) return css(rule.substring(5), base);
        if (rule.startsWith("@xpath:") || rule.startsWith("@XPath:")) return xpath(rule.substring(7), base);
        if (rule.startsWith("@json:") || rule.startsWith("@JSON:")) return json(rule.substring(6), base, ctx);
        if (rule.startsWith("@js:") || rule.startsWith("@JS:")) return js(rule.substring(4), base, ctx);
        if (rule.startsWith("<js>") && rule.endsWith("</js>")) return js(rule.substring(4, rule.length() - 5), base, ctx);
        if (rule.startsWith("/") && rule.lastIndexOf('/') > 1) {
            int last = rule.lastIndexOf('/');
            String flags = rule.substring(last + 1);
            if (flags.matches("[imsu]*")) return regex(rule, base);
        }
        if (rule.startsWith("$")) return json(rule, base, ctx);
        // Legado 未写前缀的规则默认是它自己的 CSS 简写（class.foo、tag.a、@text 等），不是 XPath。
        // 先按 CSS 求值；明显是 XPath 或 CSS 没有命中时再回退 XPath，兼容两类老源。
        if (!rule.startsWith("/") && !rule.startsWith("(")) {
            List<Object> cssNodes = css(rule, base);
            if (!cssNodes.isEmpty()) return cssNodes;
        }
        return xpath(rule, base);
    }

    private static List<Object> attribute(String name, Object base) {
        if (base == null || TextUtils.isEmpty(name)) return Collections.emptyList();
        List<Object> out = new ArrayList<>();
        out.add(valueOfAttribute(name, base));
        return out;
    }

    /** 模板变量取值；模板本身没有命中时保留空串，避免把 {{x}} 当 CSS 类名。 */
    private static String interpolate(String rule, Object base, Context ctx) {
        Matcher matcher = TEMPLATE.matcher(rule);
        StringBuffer out = new StringBuffer();
        while (matcher.find()) {
            String value = string(matcher.group(1), base, ctx);
            matcher.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    /** 后缀 JS 的 result：单值保持原类型；多值必须传数组，否则目录规则只会拿到第一条。 */
    private static Object firstOrString(List<Object> nodes) {
        if (nodes == null || nodes.isEmpty()) return "";
        if (nodes.size() == 1) return jsBase(nodes.get(0));
        JsonArray array = new JsonArray();
        for (Object node : nodes) {
            if (node instanceof JsonElement) array.add((JsonElement) node);
            else if (node instanceof Element) array.add(((Element) node).text());
            else if (node instanceof Document) array.add(((Document) node).text());
            else array.add(value(node));
        }
        return array;
    }

    private static Object jsBase(Object node) {
        if (node instanceof Element) return ((Element) node).text();
        if (node instanceof Document) return ((Document) node).text();
        return node;
    }

    /** Legado 的 ## 是替换正则，不是规则链；先取第一段，再对结果做替换。 */
    private static String splitRegexBase(String rule) {
        int at = rule.indexOf("##");
        return at < 0 ? rule : rule.substring(0, at);
    }

    private static String replaceRegex(String value, String rule) {
        if (value == null || rule == null) return value == null ? "" : value;
        String[] parts = rule.split("##", -1);
        if (parts.length < 2 || parts[1].isEmpty()) return value;
        String pattern = parts[1];
        String replacement = parts.length > 2 ? parts[2] : "";
        try {
            return value.replaceAll(pattern, replacement);
        } catch (Throwable e) {
            return value;
        }
    }

    /** 模板拼接后剩下的部分是否仍是一条选择器，而不是 URL/纯文本。 */
    private static boolean looksLikeSelector(String value) {
        String text = value == null ? "" : value.trim();
        if (text.isEmpty()) return false;
        return text.indexOf('@') >= 0
                || text.startsWith(".") || text.startsWith("#")
                || text.startsWith("class.") || text.startsWith("tag.")
                || text.startsWith("id.") || text.startsWith("children")
                || text.startsWith("text.") || text.startsWith("@css:")
                || text.startsWith("//") || text.startsWith("/");
    }

    private static boolean isKernelHtmlRule(String rule) {
        if (rule == null || rule.isEmpty()) return false;
        if (rule.startsWith("/") && rule.lastIndexOf('/') > 1) return false;
        return !rule.contains("<js>") && !rule.contains("@js:") && !rule.contains("@JS:")
                && !rule.contains("{{") && !rule.startsWith("$") && !rule.contains("://")
                && !rule.startsWith("@json:") && !rule.startsWith("@JSON:")
                && !rule.startsWith("@xpath:") && !rule.startsWith("@XPath:")
                && !rule.startsWith("@css:") && !rule.contains("##");
    }

    private static boolean isKernelJsonRule(String rule, Object base, Context ctx) {
        if (rule == null || rule.isEmpty()) return false;
        if (rule.contains("<js>") || rule.contains("@js:") || rule.contains("@JS:") || rule.contains("{{")) return false;
        if (rule.contains("||") || rule.contains("&&")) return false;
        if (rule.startsWith("$") || base instanceof JsonElement) return true;
        // 正文/目录接口直接返回 JSON 时，Legado 会把整页当 JsonPath 文档，而不是 HTML。
        return ctx != null && isJsonText(ctx.raw) && !rule.startsWith("@");
    }

    private static boolean isJsonText(String text) {
        if (TextUtils.isEmpty(text)) return false;
        String value = text.trim();
        return value.startsWith("{") || value.startsWith("[");
    }

    private static String jsonRaw(Object base, Context ctx) {
        if (base instanceof JsonElement) return base.toString();
        if (ctx != null && !TextUtils.isEmpty(ctx.raw)) return ctx.raw;
        String text = asText(base);
        return text == null ? "" : text;
    }


    private static String valueOfAttribute(String name, Object base) {
        if (base instanceof Element) {
            Element element = (Element) base;
            if ("text".equals(name)) return element.text();
            if ("html".equals(name)) return element.html();
            return element.attr(name);
        }
        if (base instanceof Document) {
            Element element = ((Document) base).body();
            if (element == null) return "";
            if ("text".equals(name)) return element.text();
            if ("html".equals(name)) return element.html();
            return element.attr(name);
        }
        if (base instanceof JsonElement) {
            JsonElement element = (JsonElement) base;
            if (element.isJsonObject()) {
                JsonElement child = element.getAsJsonObject().get(name);
                if (child != null && child.isJsonPrimitive()) return child.getAsString();
            }
        }
        String text = value(base);
        if ("text".equals(name) || "html".equals(name)) return text;
        return "";
    }

    private static List<Object> css(String selectorRule, Object base) {
        String selector = selectorRule == null ? "" : selectorRule.trim();
        // Legado 的 @tag.xxx 表示“取子节点”，不是属性；必须先换掉，否则会被当成属性名截断。
        selector = selector.replace("@tag.", " ");
        String attr = null;
        int at = selector.lastIndexOf('@');
        if (at > 0) {
            String suffix = selector.substring(at + 1);
            if (suffix.matches("[A-Za-z0-9_:.-]+")) {
                attr = suffix;
                selector = selector.substring(0, at);
            }
        }
        if (TextUtils.isEmpty(selector)) return Collections.emptyList();
        selector = normalizeCss(selector);
        int index = Integer.MIN_VALUE;
        Matcher indexMatcher = CSS_INDEX.matcher(selector);
        if (indexMatcher.matches()) {
            selector = indexMatcher.group(1).trim();
            try {
                index = Integer.parseInt(indexMatcher.group(2));
            } catch (Throwable ignore) {
                index = Integer.MIN_VALUE;
            }
        }
        Element root = asElement(base);
        if (root == null) return Collections.emptyList();
        Elements elements;
        try {
            elements = root.select(selector);
        } catch (Throwable e) {
            return Collections.emptyList();
        }
        if (index != Integer.MIN_VALUE && !elements.isEmpty()) {
            int position = index < 0 ? elements.size() + index : index;
            if (position < 0 || position >= elements.size()) return Collections.emptyList();
            elements = new Elements(elements.get(position));
        }
        List<Object> out = new ArrayList<>();
        for (Element element : elements) {
            if (attr == null) out.add(element);
            else if ("text".equals(attr)) out.add(element.text());
            else if ("html".equals(attr)) out.add(element.html());
            else out.add(element.attr(attr));
        }
        if ("html".equals(attr)) return out;
        return out;
    }

    private static List<Object> xpath(String expressionRule, Object base) {
        String expression = expressionRule == null ? "" : expressionRule.trim();
        String attr = null;
        Matcher matcher = ATTR_SUFFIX.matcher(expression);
        if (matcher.matches()) {
            expression = matcher.group(1);
            attr = matcher.group(2);
        }
        boolean text = false;
        matcher = TEXT_SUFFIX.matcher(expression);
        if (matcher.matches()) {
            expression = matcher.group(1);
            text = true;
        }
        Element root = asElement(base);
        if (root == null) return Collections.emptyList();
        Elements elements;
        try {
            elements = root.selectXpath(expression);
        } catch (Throwable e) {
            // 有些源把 CSS 规则漏写前缀；XPath 失败时再按 CSS 试一次。
            try {
                elements = root.select(normalizeCss(expression));
            } catch (Throwable ignored) {
                return Collections.emptyList();
            }
        }
        List<Object> out = new ArrayList<>();
        for (Element element : elements) {
            if (text) out.add(element.text());
            else if (attr != null) out.add(element.attr(attr));
            else out.add(element);
        }
        return out;
    }

    private static List<Object> json(String pathRule, Object base, Context ctx) {
        JsonElement root = null;
        String path = pathRule == null ? "" : pathRule.trim();
        if (base instanceof JsonElement) {
            root = (JsonElement) base;
        } else if (ctx != null && !TextUtils.isEmpty(ctx.raw)) {
            try {
                root = JsonParser.parseString(ctx.raw);
            } catch (Throwable ignore) {
            }
        }
        if (root == null) {
            try {
                root = JsonParser.parseString(asText(base));
            } catch (Throwable ignore) {
                return Collections.emptyList();
            }
        }
        List<JsonElement> values = jsonPath(root, path);
        List<Object> out = new ArrayList<>();
        for (JsonElement value : values) {
            if (value != null && value.isJsonArray()) {
                for (JsonElement child : value.getAsJsonArray()) out.add(child);
            } else {
                out.add(value);
            }
        }
        return out;
    }

    private static List<Object> js(String scriptRule, Object base, Context ctx) {
        String script = scriptRule == null ? "" : scriptRule.trim();
        if (TextUtils.isEmpty(script)) return Collections.emptyList();
        String result;
        try {
            result = LegadoJs.eval(script,
                    ctx == null ? null : ctx.source,
                    ctx == null ? null : ctx.book,
                    ctx == null ? "" : ctx.baseUrl,
                    base,
                    ctx == null ? "" : ctx.keyword,
                    ctx == null ? 1 : ctx.page,
                    ctx == null ? "" : ctx.raw);
        } catch (Throwable e) {
            LegadoTrace.fail("rule-js", ctx == null ? null : ctx.source, script, e);
            return Collections.emptyList();
        }
        if (result == null || result.isEmpty() || "undefined".equals(result) || "null".equals(result)) {
            LegadoTrace.rule("rule-js-empty", ctx == null ? null : ctx.source, script, "empty result");
            return Collections.emptyList();
        }
        String trimmed = result.trim();
        if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            try {
                JsonElement parsed = JsonParser.parseString(trimmed);
                List<Object> out = new ArrayList<>();
                if (parsed.isJsonArray()) for (JsonElement e : parsed.getAsJsonArray()) out.add(e);
                else out.add(parsed);
                return out;
            } catch (Throwable ignore) {
            }
        }
        return Collections.singletonList(result);
    }

    private static List<Object> regex(String rule, Object base) {
        String text = asText(base);
        int last = rule.lastIndexOf('/');
        String body = rule.substring(1, last);
        String flags = rule.substring(last + 1);
        int options = 0;
        if (flags.contains("i")) options |= Pattern.CASE_INSENSITIVE;
        if (flags.contains("s")) options |= Pattern.DOTALL;
        if (flags.contains("m")) options |= Pattern.MULTILINE;
        try {
            Pattern pattern = Pattern.compile(body, options);
            Matcher matcher = pattern.matcher(text);
            List<Object> out = new ArrayList<>();
            while (matcher.find()) {
                out.add(matcher.groupCount() > 0 && matcher.group(1) != null ? matcher.group(1) : matcher.group());
                if (out.size() >= 500) break;
            }
            return out;
        } catch (Throwable e) {
            return Collections.emptyList();
        }
    }

    /**
     * 轻量 JSONPath：覆盖书源常用的 {@code $}、点路径、数组下标、[*] 通配和简单递归。
     */
    private static List<JsonElement> jsonPath(JsonElement root, String path) {
        if (root == null) return Collections.emptyList();
        String p = path == null ? "" : path.trim();
        if (p.isEmpty() || "$".equals(p)) return Collections.singletonList(root);
        if (p.startsWith("$")) p = p.substring(1);
        List<JsonElement> current = new ArrayList<>();
        current.add(root);
        int i = 0;
        while (i < p.length()) {
            char ch = p.charAt(i);
            if (ch == '.') {
                boolean recursive = i + 1 < p.length() && p.charAt(i + 1) == '.';
                i++;
                if (recursive) i++;
                int start = i;
                while (i < p.length() && p.charAt(i) != '.' && p.charAt(i) != '[') i++;
                String key = p.substring(start, i);
                if (key.isEmpty()) continue;
                List<JsonElement> next = new ArrayList<>();
                for (JsonElement element : current) collectKey(element, key, recursive, next);
                current = next;
                if (current.isEmpty()) return current;
            } else if (ch == '[') {
                int end = p.indexOf(']', i);
                if (end < 0) break;
                String token = p.substring(i + 1, end).trim();
                i = end + 1;
                List<JsonElement> next = new ArrayList<>();
                if ("*".equals(token)) {
                    for (JsonElement element : current) collectAll(element, next);
                } else if (token.matches("-?\\d+")) {
                    int index = Integer.parseInt(token);
                    for (JsonElement element : current) {
                        if (element.isJsonArray()) {
                            JsonArray array = element.getAsJsonArray();
                            int at = index < 0 ? array.size() + index : index;
                            if (at >= 0 && at < array.size()) next.add(array.get(at));
                        }
                    }
                } else {
                    String key = unquote(token);
                    for (JsonElement element : current) collectKey(element, key, false, next);
                }
                current = next;
                if (current.isEmpty()) return current;
            } else {
                int start = i;
                while (i < p.length() && p.charAt(i) != '.' && p.charAt(i) != '[') i++;
                String key = p.substring(start, i);
                List<JsonElement> next = new ArrayList<>();
                for (JsonElement element : current) collectKey(element, key, false, next);
                current = next;
                if (current.isEmpty()) return current;
            }
        }
        return current;
    }

    private static void collectKey(JsonElement element, String key, boolean recursive, List<JsonElement> out) {
        if (element == null) return;
        if (element.isJsonObject()) {
            JsonObject object = element.getAsJsonObject();
            JsonElement child = object.get(key);
            if (child != null) out.add(child);
            if (recursive) {
                for (Map.Entry<String, JsonElement> entry : object.entrySet()) collectKey(entry.getValue(), key, true, out);
            }
        } else if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) collectKey(child, key, recursive, out);
        }
    }

    private static void collectAll(JsonElement element, List<JsonElement> out) {
        if (element == null) return;
        if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) out.add(child);
        } else if (element.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) out.add(entry.getValue());
        }
    }

    private static String unquote(String text) {
        if (text == null) return "";
        String value = text.trim();
        if ((value.startsWith("'") && value.endsWith("'")) || (value.startsWith("\"") && value.endsWith("\""))) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    /** Legado 简写：class.foo、id.foo、tag.li、class.foo@tag.li → 标准 CSS。 */
    private static String normalizeCss(String selector) {
        String value = selector == null ? "" : selector.trim();
        value = value.replaceAll("(^|\\s)class\\.", "$1.");
        value = value.replaceAll("(^|\\s)id\\.", "$1#");
        value = value.replaceAll("(^|\\s)tag\\.", "$1");
        value = value.replace("@tag.", " ");
        value = value.replaceAll("\\s+", " ").trim();
        return value;
    }

    private static Element asElement(Object base) {
        if (base instanceof Element) return (Element) base;
        if (base instanceof Document) return ((Document) base).body();
        if (base instanceof JsonElement) return Jsoup.parse(value(base));
        if (base instanceof String) return Jsoup.parse((String) base);
        return null;
    }

    private static String asText(Object base) {
        if (base instanceof Element) return ((Element) base).outerHtml();
        if (base instanceof Document) return ((Document) base).outerHtml();
        return value(base);
    }

    private static String value(Object node) {
        if (node == null) return "";
        if (node instanceof String) return (String) node;
        if (node instanceof JsonPrimitive) return ((JsonPrimitive) node).getAsString();
        if (node instanceof JsonElement) return node.toString();
        if (node instanceof Element) return ((Element) node).text();
        if (node instanceof Document) return ((Document) node).text();
        return String.valueOf(node);
    }

    private static String htmlValue(Object node) {
        if (node == null) return "";
        if (node instanceof Element) return ((Element) node).html();
        if (node instanceof Document) return ((Document) node).html();
        if (node instanceof String) return (String) node;
        return value(node);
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

        public Context(LegadoSource source, String raw, String baseUrl, Map<String, String> book, String keyword, int page) {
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
