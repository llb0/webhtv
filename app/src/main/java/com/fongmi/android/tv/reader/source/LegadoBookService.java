package com.fongmi.android.tv.reader.source;

import android.text.TextUtils;

import com.fongmi.android.tv.reader.ReaderBook;
import com.fongmi.android.tv.reader.ReaderBookStore;
import com.fongmi.android.tv.reader.ReaderChapter;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 书源业务层：搜索、进源浏览、详情、目录、正文、加书架。 */
public final class LegadoBookService {

    private static final int MAX_CHAPTERS = 20000;

    private LegadoBookService() {
    }

    public static List<BookItem> search(LegadoSource source, String keyword, int page) throws Exception {
        if (source == null) throw new IllegalArgumentException("书源不存在");
        if (TextUtils.isEmpty(source.searchUrl)) throw new IllegalArgumentException("该书源没有搜索地址");
        Request request = buildRequest(source, source.searchUrl, keyword, page);
        String raw = request(source, request);
        Page pageData = new Page(raw, Jsoup.parse(raw), request.url);
        return parseList(source, pageData, source.searchRules(), keyword, page);
    }

    public static List<BookItem> explore(LegadoSource source, String categoryUrl, int page) throws Exception {
        if (source == null) throw new IllegalArgumentException("书源不存在");
        if (TextUtils.isEmpty(categoryUrl)) throw new IllegalArgumentException("该书源没有浏览地址");
        String category = categoryUrl;
        if (isJsRule(category)) {
            category = LegadoJs.eval(jsBody(category), source, null, source.url, null, "", page, "");
        }
        String url = LegadoHttp.resolve(source.url, replacePage(category, page));
        String raw = LegadoHttp.get(source, url);
        Page pageData = new Page(raw, Jsoup.parse(raw), url);
        LegadoSource.RuleSet rules = source.exploreRules();
        // 有些源只配了 ruleSearch，exploreUrl 仍可用；列表规则为空时借用搜索规则，避免分类能点开却全是空。
        if (TextUtils.isEmpty(rules.bookList) && !TextUtils.isEmpty(source.searchRules().bookList)) {
            rules = source.searchRules();
        }
        return parseList(source, pageData, rules, "", page);
    }

    public static List<Category> categories(LegadoSource source) {
        List<Category> out = new ArrayList<>();
        if (source == null || TextUtils.isEmpty(source.exploreUrl)) return out;
        String raw = source.exploreUrl.replace("\r", "\n").trim();
        // Legado 的 exploreUrl 经常是 @js 表达式：JS 里拼分类数组或请求分类页。
        // 以前直接按 &&/换行切文本，会把 "function getUrl(...)" 这类代码切成“分类”，点进去自然 404。
        boolean jsRule = isJsRule(raw);
        if (jsRule) {
            raw = LegadoJs.eval(jsBody(raw), source, null, source.url, null, "", 1, "").trim();
            if (TextUtils.isEmpty(raw)) return out;
        }
        // 新版 Legado 允许 exploreUrl 直接写 JSON 数组/对象；先按 JSON 解析。
        if (raw.startsWith("[") || raw.startsWith("{")) {
            try {
                collectExplore(JsonParser.parseString(raw), out, source);
            } catch (Throwable ignore) {
            }
            return out;
        }
        for (String group : raw.split("&&|\\n")) {
            String item = group == null ? "" : group.trim();
            if (item.isEmpty()) continue;
            String name = "";
            String url = item;
            int split = item.indexOf("::");
            if (split > 0) {
                name = item.substring(0, split).trim();
                url = item.substring(split + 2).trim();
            }
            if (TextUtils.isEmpty(url)) continue;
            addCategory(out, name, url, source);
        }
        return out;
    }

    private static void collectExplore(JsonElement element, List<Category> out, LegadoSource source) {
        if (element == null || element.isJsonNull()) return;
        if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) collectExplore(child, out, source);
        } else if (element.isJsonObject()) {
            JsonObject object = element.getAsJsonObject();
            String name = first(text(object, "name"), text(object, "title"), text(object, "group"));
            String url = first(text(object, "url"), text(object, "link"));
            if (!TextUtils.isEmpty(url)) addCategory(out, name, url, source);
            // 兼容 {group:[{name,url}]} / {data:[...]} 这类包装。
            for (String key : new String[]{"list", "data", "groups", "items", "children"}) {
                JsonElement child = object.get(key);
                if (child != null && (child.isJsonArray() || child.isJsonObject())) collectExplore(child, out, source);
            }
        }
    }

    private static String text(JsonObject object, String key) {
        JsonElement element = object == null ? null : object.get(key);
        if (element == null || element.isJsonNull()) return "";
        return element.isJsonPrimitive() ? element.getAsString() : "";
    }

    private static void addCategory(List<Category> out, String name, String url, LegadoSource source) {
        String cleanUrl = url == null ? "" : url.trim();
        if (TextUtils.isEmpty(cleanUrl)) return;
        for (Category category : out) {
            if (cleanUrl.equals(category.url)) return;
        }
        String cleanName = name == null ? "" : name.trim();
        if (TextUtils.isEmpty(cleanName)) cleanName = fallbackCategoryName(cleanUrl, out.size() + 1, source);
        // 很多源把分类名留空或都写成“浏览”，直接显示会变成一长排同名标签；同名时补序号。
        if (hasCategoryName(out, cleanName)) cleanName = cleanName + " " + (out.size() + 1);
        out.add(new Category(cleanName, cleanUrl));
    }

    private static boolean hasCategoryName(List<Category> out, String name) {
        for (Category category : out) {
            if (category != null && name.equals(category.name)) return true;
        }
        return false;
    }

    private static String fallbackCategoryName(String url, int index, LegadoSource source) {
        try {
            String absolute = LegadoHttp.resolve(source == null ? "" : source.url, url);
            android.net.Uri uri = android.net.Uri.parse(absolute);
            String host = uri.getHost();
            if (!TextUtils.isEmpty(host)) return host;
        } catch (Throwable ignore) {
        }
        return "分类 " + index;
    }

    public static ReaderBook findShelf(LegadoSource source, BookItem item) {
        if (source == null || item == null || TextUtils.isEmpty(item.bookUrl)) return null;
        return ReaderBookStore.get().find(shelfId(source, item));
    }

    private static String shelfId(LegadoSource source, BookItem item) {
        return LegadoSource.hash(source.id() + "|" + item.bookUrl);
    }

    public static ReaderBook addToShelf(LegadoSource source, BookItem item) throws Exception {
        if (source == null || item == null || TextUtils.isEmpty(item.bookUrl)) {
            throw new IllegalArgumentException("书籍地址为空");
        }
        ReaderBook existing = findShelf(source, item);
        if (existing != null) return existing;
        Page detail = page(source, item.bookUrl);
        Detail info = parseDetail(source, detail, item);
        String tocUrl = info.tocUrl;
        List<ReaderChapter> chapters = toc(source, tocUrl, item.bookUrl, detail);
        if (chapters.isEmpty()) throw new IllegalStateException("目录为空，书源规则可能不兼容");

        ReaderBook book = new ReaderBook();
        book.type = ReaderBook.TYPE_LEGADO;
        book.id = shelfId(source, item);
        book.sourceId = source.id();
        book.bookUrl = item.bookUrl;
        book.tocUrl = tocUrl;
        book.title = first(info.name, item.name, "未命名");
        book.author = first(info.author, item.author);
        book.cover = first(info.coverUrl, item.coverUrl);
        book.intro = first(info.intro, item.intro);
        book.format = "legado";
        book.updatedAt = System.currentTimeMillis();
        book.chapters = chapters;
        book.lastChapter = 0;
        ReaderBookStore.get().upsert(book);
        return book;
    }

    public static String chapterContent(ReaderBook book, int index) throws Exception {
        if (book == null || index < 0 || index >= book.chapterCount()) throw new IllegalArgumentException("章节不存在");
        String cached = LegadoOfflineCache.read(book.id, index);
        if (!TextUtils.isEmpty(cached)) return cached;
        String content = downloadChapter(book, index);
        // 在线阅读顺手保留最近一章，断网后至少能重看当前章；整本缓存则必须由用户触发。
        LegadoOfflineCache.write(book.id, index, content);
        return content;
    }

    public static String downloadChapter(ReaderBook book, int index) throws Exception {
        if (book == null || index < 0 || index >= book.chapterCount()) throw new IllegalArgumentException("章节不存在");
        ReaderChapter chapter = book.chapters.get(index);
        return chapterContent(book.sourceId, chapter.url(), book.bookUrl, chapter.title(), ":chapter_" + index);
    }

    private static String chapterContent(String sourceId, String chapterUrl, String base, String title, String tag) throws Exception {
        LegadoSource source = LegadoSourceStore.get().find(sourceId);
        if (source == null) throw new IllegalStateException("书源已删除");
        if (TextUtils.isEmpty(chapterUrl)) throw new IllegalArgumentException("章节地址为空");
        String raw = LegadoHttp.get(source, chapterUrl);
        Page page = new Page(raw, Jsoup.parse(raw), chapterUrl);
        LegadoRule.Context ctx = new LegadoRule.Context(source, raw, chapterUrl, bookMap(null, title, chapterUrl));
        String content = LegadoRule.html(source.contentRules().content, page.doc, ctx);
        String next = source.contentRules().nextContentUrl;
        for (int i = 0; i < 4 && !TextUtils.isEmpty(next); i++) {
            String nextUrl = LegadoRule.string(next, page.doc, ctx);
            if (TextUtils.isEmpty(nextUrl)) break;
            nextUrl = LegadoHttp.resolve(chapterUrl, nextUrl);
            if (nextUrl.equals(chapterUrl)) break;
            String nextRaw = LegadoHttp.get(source, nextUrl);
            Page nextPage = new Page(nextRaw, Jsoup.parse(nextRaw), nextUrl);
            LegadoRule.Context nextCtx = new LegadoRule.Context(source, nextRaw, nextUrl, ctx.book);
            String part = LegadoRule.html(source.contentRules().content, nextPage.doc, nextCtx);
            if (!TextUtils.isEmpty(part)) content = content + "\n" + part;
            page = nextPage;
            ctx = nextCtx;
            next = LegadoRule.string(source.contentRules().nextContentUrl, nextPage.doc, nextCtx);
        }
        if (TextUtils.isEmpty(content)) {
            Element body = page.doc.body();
            if (body != null) {
                body.select("script,style,nav,header,footer").remove();
                content = body.html();
            }
        }
        if (TextUtils.isEmpty(content)) throw new IllegalStateException("正文为空" + tag);
        return content;
    }

    private static List<ReaderChapter> toc(LegadoSource source, String tocUrl, String bookUrl, Page detail) throws Exception {
        Page page = tocUrl.equals(bookUrl) ? detail : page(source, tocUrl);
        List<Object> list = LegadoRule.nodes(source.tocRules().chapterList, page.doc, page.ctx(source, bookUrl));
        if (list.isEmpty()) return new ArrayList<>();
        List<ReaderChapter> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        String nextRule = source.tocRules().nextTocUrl;
        for (int round = 0; round < 5; round++) {
            for (Object node : list) {
                LegadoRule.Context ctx = page.ctx(source, bookUrl);
                String name = LegadoRule.string(source.tocRules().chapterName, node, ctx);
                if (TextUtils.isEmpty(name)) name = defaultName(node);
                String url = LegadoRule.string(source.tocRules().chapterUrl, node, ctx);
                if (TextUtils.isEmpty(url)) url = defaultUrl(node);
                if (TextUtils.isEmpty(url)) continue;
                url = LegadoHttp.resolve(page.url, url);
                if (!seen.add(url)) continue;
                out.add(new ReaderChapter(TextUtils.isEmpty(name) ? "第 " + (out.size() + 1) + " 章" : name.trim(), 0, 0, url));
                if (out.size() >= MAX_CHAPTERS) return out;
            }
            if (TextUtils.isEmpty(nextRule)) break;
            String next = LegadoRule.string(nextRule, page.doc, page.ctx(source, bookUrl));
            if (TextUtils.isEmpty(next)) break;
            next = LegadoHttp.resolve(page.url, next);
            if (next.equals(page.url)) break;
            page = page(source, next);
            list = LegadoRule.nodes(source.tocRules().chapterList, page.doc, page.ctx(source, bookUrl));
            if (list.isEmpty()) break;
        }
        return out;
    }

    private static Detail parseDetail(LegadoSource source, Page page, BookItem item) {
        LegadoRule.Context ctx = new LegadoRule.Context(source, page.raw, page.url,
                bookMap(item, item == null ? "" : item.name, item == null ? "" : item.bookUrl));
        Detail detail = new Detail();
        LegadoSource.RuleSet rules = source.bookInfoRules();
        detail.name = first(LegadoRule.string(rules.name, page.doc, ctx), item.name);
        detail.author = first(LegadoRule.string(rules.author, page.doc, ctx), item.author);
        detail.coverUrl = LegadoHttp.resolve(page.url, LegadoRule.string(rules.coverUrl, page.doc, ctx));
        detail.intro = LegadoRule.string(rules.intro, page.doc, ctx);
        detail.tocUrl = LegadoRule.string(rules.tocUrl, page.doc, ctx);
        if (TextUtils.isEmpty(detail.tocUrl)) detail.tocUrl = item.bookUrl;
        detail.tocUrl = LegadoHttp.resolve(page.url, detail.tocUrl);
        return detail;
    }

    private static List<BookItem> parseList(LegadoSource source, Page page, LegadoSource.RuleSet rules,
                                           String keyword, int pageNo) {
        LegadoRule.Context ctx = page.ctx(source, page.url, keyword, pageNo);
        List<Object> nodes = LegadoRule.nodes(rules.bookList, page.doc, ctx);
        if (nodes.isEmpty()) {
            // bookList 规则写了却没命中，说明规则与页面不兼容；不能拿整个页面当一本书，
            // 否则会出现“一条未命名、点开没目录”的假结果。只有规则本身为空时才退回整页。
            if (!TextUtils.isEmpty(rules.bookList)) return new ArrayList<>();
            nodes = java.util.Collections.singletonList((Object) page.doc);
        }
        List<BookItem> out = new ArrayList<>();
        for (Object node : nodes) {
            LegadoRule.Context childCtx = page.ctx(source, page.url, keyword, pageNo);
            String name = LegadoRule.string(rules.name, node, childCtx);
            if (TextUtils.isEmpty(name)) name = defaultName(node);
            String bookUrl = LegadoRule.string(rules.bookUrl, node, childCtx);
            if (TextUtils.isEmpty(bookUrl)) bookUrl = defaultUrl(node);
            if (TextUtils.isEmpty(bookUrl)) continue;
            BookItem item = new BookItem();
            item.name = TextUtils.isEmpty(name) ? "未命名" : name.trim();
            item.bookUrl = LegadoHttp.resolve(page.url, bookUrl);
            item.author = LegadoRule.string(rules.author, node, childCtx);
            item.coverUrl = LegadoRule.string(rules.coverUrl, node, childCtx);
            if (TextUtils.isEmpty(item.coverUrl)) item.coverUrl = defaultImage(node);
            item.coverUrl = LegadoHttp.resolve(page.url, item.coverUrl);
            item.intro = LegadoRule.string(rules.intro, node, childCtx);
            item.kind = LegadoRule.string(rules.kind, node, childCtx);
            item.lastChapter = LegadoRule.string(rules.lastChapter, node, childCtx);
            item.updateTime = LegadoRule.string(rules.updateTime, node, childCtx);
            item.sourceId = source.id();
            item.sourceName = source.displayName();
            out.add(item);
            if (out.size() >= 100) break;
        }
        return out;
    }

    private static Page page(LegadoSource source, String url) throws Exception {
        String raw = LegadoHttp.get(source, url);
        return new Page(raw, Jsoup.parse(raw), url);
    }

    private static String request(LegadoSource source, Request request) throws Exception {
        String url = LegadoHttp.resolve(source == null ? "" : source.url, request.url);
        if ("POST".equalsIgnoreCase(request.method)) {
            return LegadoHttp.post(source, url, request.body, request.contentType);
        }
        return LegadoHttp.get(source, url);
    }

    /** 解析 searchUrl 里可选的 POST 参数：url,{"method":"POST","body":"..."}。 */
    private static Request buildRequest(LegadoSource source, String template, String keyword, int page) {
        String url = template == null ? "" : template.trim();
        if (isJsRule(url)) {
            url = LegadoJs.eval(jsBody(url), source, null,
                    source == null ? "" : source.url, null, keyword, page, "").trim();
        }
        String options = "";
        int at = url.indexOf(",{");
        if (at < 0) at = url.indexOf(", {");
        if (at > 0) {
            options = url.substring(at + 1).trim();
            url = url.substring(0, at).trim();
        }
        Request request = new Request();
        request.method = "GET";
        request.url = templateUrl(url, keyword, page, source == null ? "" : source.url);
        if (!TextUtils.isEmpty(options)) {
            try {
                com.google.gson.JsonObject object = com.google.gson.JsonParser.parseString(options).getAsJsonObject();
                if (object.has("method")) request.method = object.get("method").getAsString();
                if (object.has("body")) request.body = templateUrl(object.get("body").getAsString(), keyword, page, source == null ? "" : source.url);
                if (object.has("headers") && object.get("headers").isJsonObject()) {
                    com.google.gson.JsonObject headers = object.getAsJsonObject("headers");
                    if (headers.has("Content-Type")) request.contentType = headers.get("Content-Type").getAsString();
                }
            } catch (Throwable ignore) {
            }
        }
        return request;
    }

    private static String templateUrl(String value, String keyword, int page, String baseUrl) {
        String key = keyword == null ? "" : keyword;
        String encoded = LegadoJsApi.urlEncodeStatic(key);
        String url = value == null ? "" : value;
        url = url.replace("{{key}}", encoded)
                .replace("{{searchKey}}", encoded)
                .replace("{{page}}", String.valueOf(Math.max(1, page)))
                .replace("{page}", String.valueOf(Math.max(1, page)))
                .replace("{{key64}}", LegadoJsApi.base64Static(key))
                .replace("{{baseUrl}}", baseUrl == null ? "" : baseUrl);
        return url.trim();
    }

    private static String replacePage(String url, int page) {
        return (url == null ? "" : url)
                .replace("{{page}}", String.valueOf(Math.max(1, page)))
                .replace("{page}", String.valueOf(Math.max(1, page)));
    }

    private static boolean isJsRule(String rule) {
        if (rule == null) return false;
        String value = rule.trim();
        return value.startsWith("@js:") || value.startsWith("@JS:") || value.startsWith("<js>");
    }

    private static String jsBody(String rule) {
        String value = rule == null ? "" : rule.trim();
        if (value.startsWith("@js:") || value.startsWith("@JS:")) return value.substring(4);
        if (value.startsWith("<js>") && value.endsWith("</js>")) return value.substring(4, value.length() - 5);
        return value;
    }

    private static String defaultName(Object node) {
        if (node instanceof Document) return shorten(((Document) node).title(), 120);
        if (node instanceof Element) {
            Element element = (Element) node;
            Element link = element.selectFirst("a");
            String text = link == null ? element.text() : link.text();
            return shorten(text, 120);
        }
        if (node instanceof com.google.gson.JsonObject) {
            com.google.gson.JsonObject object = (com.google.gson.JsonObject) node;
            return first(text(object, "name"), text(object, "title"), text(object, "bookName"), text(object, "chapterName"));
        }
        return "";
    }

    private static String defaultUrl(Object node) {
        if (node instanceof Element) {
            Element element = (Element) node;
            String direct = first(element.attr("href"), element.attr("data-href"), element.attr("data-url"));
            if (!TextUtils.isEmpty(direct)) return direct;
            Element link = element.selectFirst("a");
            return link == null ? "" : first(link.attr("href"), link.attr("data-href"));
        }
        if (node instanceof com.google.gson.JsonObject) {
            com.google.gson.JsonObject object = (com.google.gson.JsonObject) node;
            return first(text(object, "bookUrl"), text(object, "url"), text(object, "link"), text(object, "chapterUrl"));
        }
        String value = node instanceof com.google.gson.JsonPrimitive
                ? ((com.google.gson.JsonPrimitive) node).getAsString() : (node instanceof String ? (String) node : "");
        return value.startsWith("http://") || value.startsWith("https://") || value.startsWith("/") ? value : "";
    }

    private static String defaultImage(Object node) {
        if (node instanceof Element) {
            Element image = ((Element) node).selectFirst("img");
            return image == null ? "" : first(image.attr("data-src"), image.attr("src"));
        }
        if (node instanceof com.google.gson.JsonObject) {
            com.google.gson.JsonObject object = (com.google.gson.JsonObject) node;
            return first(text(object, "coverUrl"), text(object, "cover"), text(object, "pic"));
        }
        return "";
    }

    private static String shorten(String value, int max) {
        if (value == null) return "";
        String text = value.replaceAll("\\s+", " ").trim();
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static String first(String... values) {
        for (String value : values) if (!TextUtils.isEmpty(value)) return value.trim();
        return "";
    }

    private static java.util.Map<String, String> bookMap(BookItem item, String title, String url) {
        java.util.Map<String, String> map = new java.util.LinkedHashMap<>();
        map.put("name", title == null ? "" : title);
        map.put("bookUrl", url == null ? "" : url);
        if (item != null) {
            map.put("author", item.author == null ? "" : item.author);
            map.put("intro", item.intro == null ? "" : item.intro);
            map.put("kind", item.kind == null ? "" : item.kind);
        }
        return map;
    }

    public static final class Category {
        public final String name;
        public final String url;

        public Category(String name, String url) {
            this.name = name;
            this.url = url;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    public static final class BookItem {
        public String name = "";
        public String author = "";
        public String bookUrl = "";
        public String coverUrl = "";
        public String intro = "";
        public String kind = "";
        public String lastChapter = "";
        public String updateTime = "";
        public String sourceId = "";
        public String sourceName = "";
    }

    private static final class Detail {
        String name = "";
        String author = "";
        String coverUrl = "";
        String intro = "";
        String tocUrl = "";
    }

    private static final class Request {
        String url = "";
        String method = "GET";
        String body = "";
        String contentType = "";
    }

    private static final class Page {
        final String raw;
        final Document doc;
        final String url;

        Page(String raw, Document doc, String url) {
            this.raw = raw == null ? "" : raw;
            this.doc = doc == null ? Jsoup.parse("") : doc;
            this.url = url == null ? "" : url;
        }

        LegadoRule.Context ctx(LegadoSource source, String bookUrl) {
            return ctx(source, bookUrl, "", 1);
        }

        LegadoRule.Context ctx(LegadoSource source, String bookUrl, String keyword, int pageNo) {
            java.util.Map<String, String> book = new java.util.LinkedHashMap<>();
            book.put("bookUrl", bookUrl == null ? "" : bookUrl);
            return new LegadoRule.Context(source, raw, url, book, keyword, pageNo);
        }
    }
}
