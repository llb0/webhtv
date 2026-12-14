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
        LegadoTrace.rule("search-url", source, source.searchUrl, "page=" + page + " url=" + request.url);
        LegadoHttp.Result response = request(source, request);
        LegadoTrace.stage("search-response", source, "len=" + response.body.length() + " url=" + response.url);
        Page pageData = new Page(response.body, Jsoup.parse(response.body), response.url);
        List<BookItem> books = parseList(source, pageData, source.searchRules(), keyword, page, true, "search");
        LegadoTrace.stage("search-result", source, "books=" + books.size());
        return books;
    }

    public static List<BookItem> explore(LegadoSource source, String categoryUrl, int page) throws Exception {
        if (source == null) throw new IllegalArgumentException("书源不存在");
        if (TextUtils.isEmpty(categoryUrl)) throw new IllegalArgumentException("该书源没有浏览地址");
        String category = categoryUrl;
        if (isJsRule(category)) {
            category = LegadoJs.eval(jsBody(category), source, null, source.url, null, "", page, "");
        }
        // 和 Legado AnalyzeUrl 一致：分类地址同样可能带 POST 参数，页号由规则模板替换。
        Request request = buildRequest(source, category, "", page);
        String url = LegadoHttp.resolve(source.url, request.url);
        LegadoTrace.rule("explore-url", source, categoryUrl, "page=" + page + " url=" + url);
        LegadoHttp.Result response = request(source, request);
        LegadoTrace.stage("explore-response", source, "len=" + response.body.length() + " url=" + response.url);
        Page pageData = new Page(response.body, Jsoup.parse(response.body), response.url);
        // Legado BookList：只有浏览规则为空时才借用搜索规则；写了浏览规则但结果为空，
        // 不再自行重试搜索规则，而是按 Legado 把当前页当详情页解析。
        LegadoSource.RuleSet rules = source.exploreRules();
        boolean borrowed = TextUtils.isEmpty(rules.bookList);
        if (borrowed) {
            rules = source.searchRules();
        }
        List<BookItem> books = parseList(source, pageData, rules, "", page, false,
                borrowed ? "explore-search-rules" : "explore");
        LegadoTrace.stage("explore-result", source, "books=" + books.size());
        return books;
    }

    public static List<Category> categories(LegadoSource source) {
        List<Category> out = new ArrayList<>();
        if (source == null || TextUtils.isEmpty(source.exploreUrl)) return out;
        String raw = source.exploreUrl.replace("\r", "\n").trim();
        // Legado 的 exploreUrl 经常是 @js 表达式：JS 里拼分类数组或请求分类页。
        // 以前直接按 &&/换行切文本，会把 "function getUrl(...)" 这类代码切成“分类”，点进去自然 404。
        boolean jsRule = isJsRule(raw);
        LegadoTrace.rule("categories", source, source.exploreUrl, "type=" + (jsRule ? "js" : "text"));
        if (jsRule) {
            raw = LegadoJs.eval(jsBody(raw), source, null, source.url, null, "", 1, "").trim();
            LegadoTrace.stage("categories-js", source, "len=" + raw.length() + " out=" + raw);
            // 防御：JS 没返回值时可能拿到函数源码或 undefined/null，不能当分类列表继续切分。
            if (TextUtils.isEmpty(raw) || raw.startsWith("function ") || raw.startsWith("function(")
                    || raw.contains("=>") || "undefined".equals(raw) || "null".equals(raw)) {
                LegadoTrace.stage("categories-js-invalid", source, "out=" + raw);
                return out;
            }
        }
        // 新版 Legado 允许 exploreUrl 直接写 JSON 数组/对象；先按 JSON 解析。
        if (raw.startsWith("[") || raw.startsWith("{")) {
            try {
                collectExplore(JsonParser.parseString(raw), out, source);
                LegadoTrace.stage("categories-json", source, "count=" + out.size());
            } catch (Throwable e) {
                LegadoTrace.fail("categories-json", source, "exploreUrl", e);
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
        LegadoTrace.stage("categories-result", source, "count=" + out.size() + " first=" + (out.isEmpty() ? "" : out.get(0).name + " " + out.get(0).url));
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

    /**
     * 只抓详情和目录，不落书架。搜索结果/浏览列表点进来先走这里；
     * 是否收藏由用户在详情页决定，阅读过不等于收藏。
     */
    public static BookDetail loadDetail(LegadoSource source, BookItem item) throws Exception {
        if (source == null || item == null || TextUtils.isEmpty(item.bookUrl)) {
            throw new IllegalArgumentException("书籍地址为空");
        }
        Page detail = page(source, item.bookUrl);
        Detail info = parseDetail(source, detail, item);
        String tocUrl = TextUtils.isEmpty(info.tocUrl) ? item.bookUrl : info.tocUrl;
        List<ReaderChapter> chapters = toc(source, tocUrl, item.bookUrl, detail);
        if (chapters.isEmpty()) {
            // Legado BookChapterList 对空目录抛 TocEmptyException；不能把“0 章”当成正常详情页。
            throw new IllegalStateException("目录为空，书源目录规则可能不兼容");
        }
        LegadoTrace.stage("detail", source, "name=" + info.name + " toc=" + tocUrl + " chapters=" + chapters.size());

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
        return new BookDetail(book, chapters);
    }

    /** 把已经加载好的详情/目录落书架，不再重复请求源站。 */
    public static ReaderBook saveToShelf(ReaderBook book) {
        if (book == null || TextUtils.isEmpty(book.id)) throw new IllegalArgumentException("书目为空");
        if (book.chapters == null || book.chapters.isEmpty()) throw new IllegalStateException("目录为空，书源规则可能不兼容");
        ReaderBookStore.get().upsert(book);
        return book;
    }

    public static ReaderBook addToShelf(LegadoSource source, BookItem item) throws Exception {
        ReaderBook existing = findShelf(source, item);
        if (existing != null) return existing;
        return saveToShelf(loadDetail(source, item).book);
    }

    public static String chapterContent(ReaderBook book, int index) throws Exception {
        if (book == null || index < 0 || index >= book.chapterCount()) throw new IllegalArgumentException("章节不存在");
        String cached = LegadoOfflineCache.read(book.id, index);
        // 旧版本可能把只含 <br>/空白的内容写进缓存；这种缓存必须丢弃重拉，否则永远显示空白。
        if (!blankContent(cached)) return cached;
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
        LegadoHttp.Result response = LegadoHttp.fetchResult(source, chapterUrl, "GET", null, null);
        LegadoTrace.stage("content-response", source, "len=" + response.body.length() + " " + tag);
        Page page = new Page(response.body, Jsoup.parse(response.body), response.url);
        LegadoRule.Context ctx = new LegadoRule.Context(source, response.body, chapterUrl, bookMap(null, title, chapterUrl));
        LegadoSource.RuleSet rules = source.contentRules();
        LegadoRule.Session session = new LegadoRule.Session(page.raw, ctx);
        String content = trimContent(session.string(rules.content));
        LegadoTrace.rule("content", source, rules.content, "len=" + (content == null ? 0 : content.length()));
        // nextContentUrl 在 Legado 是 getStringList，可能是多页并发列表；
        // 这里按顺序取所有未访问过的下一页，直到没有新地址，避免正文只取第一页。
        Set<String> visited = new LinkedHashSet<>();
        visited.add(chapterUrl);
        for (int i = 0; i < 8 && !TextUtils.isEmpty(rules.nextContentUrl); i++) {
            List<String> nextUrls = session.strings(rules.nextContentUrl);
            boolean advanced = false;
            for (String rawNext : nextUrls) {
                String nextUrl = LegadoHttp.resolve(page.url, rawNext);
                if (TextUtils.isEmpty(nextUrl) || !visited.add(nextUrl)) continue;
                LegadoHttp.Result nextResponse = LegadoHttp.fetchResult(source, nextUrl, "GET", null, null);
                page = new Page(nextResponse.body, Jsoup.parse(nextResponse.body), nextResponse.url);
                session.setPage(page.raw, page.url);
                String part = trimContent(session.string(rules.content));
                if (!blankContent(part)) content = content + "\n" + part;
                advanced = true;
                break;
            }
            if (!advanced) break;
        }
        if (!TextUtils.isEmpty(rules.replaceRegex) && !blankContent(content)) {
            // Legado BookContent：全文替换在正文拼接完成后执行。
            content = trimContent(new LegadoRule.Session(content, ctx).string(rules.replaceRegex));
        }
        if (blankContent(content)) {
            LegadoTrace.rule("content-empty", source, source.contentRules().content, "rule returned blank");
        } else {
            content = legadoText(content);
        }
        LegadoTrace.stage("content-result", source, "len=" + (content == null ? 0 : content.length()) + " " + tag);
        if (blankContent(content)) throw new IllegalStateException("正文为空" + tag);
        return content;
    }

    /**
     * Legado 阅读端最终展示的是排版后的文本，而不是原始 HTML。
     * 这里只做展示层归一：保留段落/换行，去掉脚本样式和标签，避免阅读页出现 <br>、&nbsp; 明文。
     */
    private static String legadoText(String value) {
        if (TextUtils.isEmpty(value)) return "";
        if (value.indexOf('<') < 0 && value.indexOf('&') < 0) return value.trim();
        Document doc = Jsoup.parseBodyFragment(value);
        doc.select("script,style,iframe,noscript,object,embed").remove();
        for (Element br : doc.select("br")) br.replaceWith(new org.jsoup.nodes.TextNode("\n"));
        for (Element block : doc.select("p,div,section,article,blockquote,h1,h2,h3,h4,h5,h6,li,tr")) {
            block.appendText("\n");
        }
        String text = doc.body() == null ? "" : doc.body().wholeText();
        text = org.jsoup.parser.Parser.unescapeEntities(text, false)
                .replace('\u00A0', ' ')
                .replace('\u3000', ' ');
        text = text.replaceAll("[\\t ]+", " ").replaceAll(" *\\n *", "\n").replaceAll("\\n{3,}", "\n\n");
        return text.trim();
    }

    private static String trimContent(String value) {
        return value == null ? "" : value.trim();
    }

    private static boolean blankContent(String value) {
        if (TextUtils.isEmpty(value)) return true;
        String plain = value.replaceAll("<[^>]+>", "")
                .replace("&nbsp;", " ")
                .replace("\u00A0", " ")
                .replace("\u3000", " ")
                .trim();
        return plain.isEmpty();
    }

    private static List<ReaderChapter> toc(LegadoSource source, String tocUrl, String bookUrl, Page detail) throws Exception {
        Page page;
        if (tocUrl.equals(bookUrl)) {
            page = detail;
        } else {
            page = page(source, tocUrl);
        }
        LegadoRule.Context ctx = page.ctx(source, bookUrl);
        LegadoSource.RuleSet rules = source.tocRules();
        String chapterRule = rules.chapterList == null ? "" : rules.chapterList;
        boolean reverse = false;
        if (chapterRule.startsWith("-")) {
            reverse = true;
            chapterRule = chapterRule.substring(1);
        }
        if (chapterRule.startsWith("+")) chapterRule = chapterRule.substring(1);
        LegadoRule.Session session = new LegadoRule.Session(page.raw, ctx);
        List<Object> list = session.nodes(chapterRule);
        // 有些源只写 chapterList[0].volumeList，但接口实际是多卷；Legado 原规则也只会命中第一卷。
        // 这里按卷展开，避免多卷书只剩开头 1 章。只在规则显式使用 volumeList 时启用。
        if (chapterRule.contains("volumeList") && page.raw != null && page.raw.trim().startsWith("{")) {
            List<Object> volumes = io.legado.app.model.analyzeRule.LegadoRuleEngine.jsonVolumeItems(page.raw);
            if (volumes.size() > list.size()) {
                list = volumes;
                LegadoTrace.rule("toc-volumes", source, chapterRule, "nodes=" + list.size());
            }
        }
        LegadoTrace.rule("toc-list", source, chapterRule, "nodes=" + list.size() + " toc=" + tocUrl);
        if (list.isEmpty()) return new ArrayList<>();
        List<ReaderChapter> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        String nextRule = rules.nextTocUrl;
        for (int round = 0; round < 5; round++) {
            for (Object node : list) {
                session.setContent(node);
                String name = session.string(rules.chapterName);
                String url = session.string(rules.chapterUrl);
                if (TextUtils.isEmpty(name)) continue;
                // Legado：章节地址为空时用当前目录页地址兜底，再由去重过滤重复项。
                if (TextUtils.isEmpty(url)) url = page.url;
                url = LegadoHttp.resolve(page.url, url);
                if (!seen.add(url)) continue;
                out.add(new ReaderChapter(name.trim(), 0, 0, url));
                if (out.size() >= MAX_CHAPTERS) return out;
            }
            if (TextUtils.isEmpty(nextRule)) break;
            // 回到整个目录页再取 nextTocUrl；不能停留在最后一个章节节点上取。
            session.setContent(page.raw);
            List<String> nextUrls = session.strings(nextRule);
            if (nextUrls.isEmpty()) break;
            boolean advanced = false;
            for (String rawNext : nextUrls) {
                String next = LegadoHttp.resolve(page.url, rawNext);
                if (TextUtils.isEmpty(next) || next.equals(page.url)) continue;
                page = page(source, next);
                session.setPage(page.raw, page.url);
                list = session.nodes(chapterRule);
                if (!list.isEmpty()) {
                    advanced = true;
                    break;
                }
            }
            if (!advanced) break;
        }
        if (reverse) java.util.Collections.reverse(out);
        return out;
    }

    private static Detail parseDetail(LegadoSource source, Page page, BookItem item) {
        LegadoRule.Context ctx = new LegadoRule.Context(source, page.raw, page.url,
                bookMap(item, item == null ? "" : item.name, item == null ? "" : item.bookUrl));
        Detail detail = new Detail();
        LegadoSource.RuleSet rules = source.bookInfoRules();
        LegadoRule.Session session = new LegadoRule.Session(page.raw, ctx);
        // 与 Legado BookInfo 完全一致：init 不是“从 JSON 里取一个 tocUrl 键”，
        // 而是把 init 的返回值整体设为后续详情规则的 content。
        // 源里常见 init 返回含 turl/freeUrl 的对象，tocUrl/name/author 都基于这个对象继续取。
        if (!TextUtils.isEmpty(rules.init)) {
            Object initContent = session.element(rules.init);
            if (initContent != null) {
                session.setContent(initContent);
                LegadoTrace.rule("detail-init", source, rules.init, "content=" + shortValue(initContent));
            }
        }
        String infoName = session.string(rules.name);
        String infoAuthor = session.string(rules.author);
        // Legado 只有书源显式配置 canReName 时才覆盖搜索结果里的书名/作者。
        boolean canReName = !TextUtils.isEmpty(rules.canReName);
        detail.name = (item == null || TextUtils.isEmpty(item.name) || canReName)
                ? first(infoName, item == null ? "" : item.name)
                : item.name;
        detail.author = (item == null || TextUtils.isEmpty(item.author) || canReName)
                ? first(infoAuthor, item == null ? "" : item.author)
                : item.author;
        String cover = session.string(rules.coverUrl);
        detail.coverUrl = TextUtils.isEmpty(cover) ? "" : LegadoHttp.resolve(page.url, cover);
        detail.intro = legadoText(session.string(rules.intro));
        detail.lastChapter = session.string(rules.lastChapter);
        detail.tocUrl = session.string(rules.tocUrl);
        if (TextUtils.isEmpty(detail.tocUrl)) {
            // Legado BookInfo：tocUrl 为空时回退详情页地址；若两者相同，目录解析复用详情响应。
            detail.tocUrl = page.url;
            LegadoTrace.rule("detail-toc-empty", source, rules.tocUrl, "fallback=" + detail.tocUrl);
        }
        detail.tocUrl = LegadoHttp.resolve(page.url, detail.tocUrl);
        LegadoTrace.rule("detail-info", source, rules.name, "name=" + detail.name + " toc=" + detail.tocUrl);
        return detail;
    }

    private static String shortValue(Object value) {
        if (value == null) return "null";
        String text = String.valueOf(value).replace('\n', ' ').trim();
        return text.length() > 160 ? text.substring(0, 160) + "..." : text;
    }

    private static List<BookItem> parseList(LegadoSource source, Page page, LegadoSource.RuleSet rules,
                                           String keyword, int pageNo, boolean search, String stage) {
        // Legado BookList：先看 bookUrlPattern，命中说明当前地址已经是详情页，只产出一条。
        if (search && source != null && !TextUtils.isEmpty(source.bookUrlPattern)) {
            try {
                if (page.url.matches(source.bookUrlPattern)) {
                    LegadoTrace.rule(stage + "-detail-page", source, source.bookUrlPattern, "url=" + page.url);
                    BookItem one = detailAsItem(source, page, keyword, pageNo, stage);
                    if (one != null) return java.util.Collections.singletonList(one);
                }
            } catch (Throwable ignore) {
            }
        }
        LegadoRule.Context ctx = page.ctx(source, page.url, keyword, pageNo);
        // 关键：Legado AnalyzeRule.setContent(body) 收到的是原始响应。JSON 源必须让
        // AnalyzeByJSonPath 读原文；先 Jsoup.parse 会把 JSON 包成 HTML，$.data 必然为空。
        LegadoRule.Session session = new LegadoRule.Session(page.raw, ctx);
        String listRule = rules.bookList == null ? "" : rules.bookList;
        boolean reverse = false;
        if (listRule.startsWith("-")) {
            reverse = true;
            listRule = listRule.substring(1);
        }
        if (listRule.startsWith("+")) listRule = listRule.substring(1);
        List<Object> nodes = session.nodes(listRule);
        LegadoTrace.rule(stage + "-bookList", source, listRule, "nodes=" + nodes.size());
        if (nodes.isEmpty()) {
            // Legado BookList：只有没配置 bookUrlPattern 时才把当前页当详情页解析；
            // 配置了详情页匹配却仍为空，说明这个地址不是详情页，不能硬造一条结果。
            if (!TextUtils.isEmpty(source.bookUrlPattern)) {
                LegadoTrace.rule(stage + "-bookList-empty", source, listRule, "pattern set, no fallback");
                return new ArrayList<>();
            }
            LegadoTrace.rule(stage + "-bookList-empty", source, listRule, "no node, parse as detail");
            BookItem one = detailAsItem(source, page, keyword, pageNo, stage);
            return one == null ? new ArrayList<>() : java.util.Collections.singletonList(one);
        }
        List<BookItem> out = new ArrayList<>();
        for (Object node : nodes) {
            // 同一列表内复用同一个规则会话，bookList 规则里的 @put 变量对子规则继续有效。
            session.setContent(node);
            String name = session.string(rules.name);
            if (TextUtils.isEmpty(name)) {
                LegadoTrace.rule(stage + "-name-empty", source, rules.name, "node=" + nodePreview(node));
                continue;
            }
            String bookUrl = session.string(rules.bookUrl);
            // Legado：bookUrl 为空时回退列表页地址，由详情页规则继续解析。
            if (TextUtils.isEmpty(bookUrl)) bookUrl = page.url;
            BookItem item = new BookItem();
            item.name = name.trim();
            item.bookUrl = LegadoHttp.resolve(page.url, bookUrl);
            item.author = session.string(rules.author);
            item.coverUrl = session.string(rules.coverUrl);
            item.coverUrl = LegadoHttp.resolve(page.url, item.coverUrl);
            item.intro = legadoText(session.string(rules.intro));
            List<String> kinds = session.strings(rules.kind);
            item.kind = TextUtils.join(",", kinds);
            item.lastChapter = session.string(rules.lastChapter);
            item.updateTime = session.string(rules.updateTime);
            item.sourceId = source.id();
            item.sourceName = source.displayName();
            out.add(item);
            if (out.size() <= 3) LegadoTrace.rule(stage + "-item", source, rules.name, "name=" + item.name + " url=" + item.bookUrl);
            if (out.size() <= 3) LegadoTrace.rule(stage + "-bookUrl", source, rules.bookUrl, "url=" + item.bookUrl);
            if (out.size() >= 1000) break;
        }
        if (reverse) java.util.Collections.reverse(out);
        // Legado BookList 用 LinkedHashSet 去重；同一本书在推荐位重复出现时不能重复出卡。
        java.util.LinkedHashMap<String, BookItem> unique = new java.util.LinkedHashMap<>();
        for (BookItem item : out) {
            String key = TextUtils.isEmpty(item.bookUrl) ? item.name : item.bookUrl;
            if (!unique.containsKey(key)) unique.put(key, item);
        }
        return new ArrayList<>(unique.values());
    }

    /** 列表规则为空时按详情页解析；这是 Legado BookList 的兜底，不是 webhtv 自造。 */
    private static BookItem detailAsItem(LegadoSource source, Page page, String keyword, int pageNo, String stage) {
        BookItem seed = new BookItem();
        seed.bookUrl = page.url;
        seed.sourceId = source.id();
        seed.sourceName = source.displayName();
        Detail info = parseDetail(source, page, seed);
        if (TextUtils.isEmpty(info.name)) {
            LegadoTrace.rule(stage + "-detail-empty", source, source.bookInfoRules().name, "url=" + page.url);
            return null;
        }
        BookItem item = new BookItem();
        item.name = info.name;
        item.author = info.author;
        item.bookUrl = page.url;
        item.coverUrl = info.coverUrl;
        item.intro = info.intro;
        item.lastChapter = info.lastChapter;
        item.sourceId = source.id();
        item.sourceName = source.displayName();
        return item;
    }

    private static String nodePreview(Object node) {
        if (node == null) return "null";
        if (node instanceof Element) return shorten(((Element) node).outerHtml(), 240);
        return shorten(String.valueOf(node), 240);
    }

    private static Page page(LegadoSource source, String url) throws Exception {
        LegadoHttp.Result response = LegadoHttp.fetchResult(source, url, "GET", null, null);
        LegadoTrace.stage("page", source, "len=" + response.body.length() + " url=" + response.url);
        return new Page(response.body, Jsoup.parse(response.body), response.url);
    }

    private static LegadoHttp.Result request(LegadoSource source, Request request) throws Exception {
        String url = LegadoHttp.resolve(source == null ? "" : source.url, request.url);
        return LegadoHttp.fetchResult(source, url, request.method, request.body, request.contentType);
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
        String url = replacePageList(value == null ? "" : value, page);
        url = url.replace("{{key}}", encoded)
                .replace("{{searchKey}}", encoded)
                .replace("{{page}}", String.valueOf(Math.max(1, page)))
                .replace("{page}", String.valueOf(Math.max(1, page)))
                .replace("{{key64}}", LegadoJsApi.base64Static(key))
                .replace("{{baseUrl}}", baseUrl == null ? "" : baseUrl);
        return url.trim();
    }

    /**
     * Legado AnalyzeUrl 的 <a,b,c> 是“按页取 URL 片段”，不是 URL 字面量。
     * 腐小说等源的分类地址写成 /xiandai/<,list_{{page}}.html>：
     * 第 1 页取空串 -> /xiandai/，第 2 页才取 list_2.html。
     * webhtv 以前把尖括号原样发出去，服务器直接 404。
     */
    private static String replacePageList(String value, int page) {
        String url = value == null ? "" : value;
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("<(.*?)>").matcher(url);
        StringBuffer out = new StringBuffer();
        while (matcher.find()) {
            String[] pages = matcher.group(1).split(",", -1);
            String picked = pages[Math.min(Math.max(1, page), pages.length) - 1].trim();
            matcher.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(picked));
        }
        matcher.appendTail(out);
        return out.toString();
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
        putUrlVars(map, url);
        return map;
    }

    /**
     * 很多源在列表的 bookUrl 规则里 java.put('bid', ...)，详情 init 再 java.get('bid')。
     * webhtv 的列表与详情不是同一次脚本调用，必须从 bookUrl 把常用 id 还原到书籍上下文，
     * 否则详情会拿到上一本书的 bid，目录接口就返回别的书/空目录。
     */
    private static void putUrlVars(java.util.Map<String, String> map, String url) {
        if (TextUtils.isEmpty(url)) return;
        java.util.regex.Matcher path = java.util.regex.Pattern.compile("/bid/([^/?#]+)").matcher(url);
        if (path.find()) map.put("bid", path.group(1));
        java.util.regex.Matcher query = java.util.regex.Pattern.compile(
                "(?:^|[?&])(bookId|bid|novelId|bookid|id)=([^&#]+)",
                java.util.regex.Pattern.CASE_INSENSITIVE).matcher(url);
        while (query.find()) {
            String key = query.group(1);
            if (TextUtils.isEmpty(map.get(key))) map.put(key, query.group(2));
        }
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

    public static final class BookDetail {
        public final ReaderBook book;
        public final List<ReaderChapter> chapters;

        BookDetail(ReaderBook book, List<ReaderChapter> chapters) {
            this.book = book;
            this.chapters = chapters == null ? new ArrayList<>() : chapters;
        }
    }

    private static final class Detail {
        String name = "";
        String author = "";
        String coverUrl = "";
        String intro = "";
        String tocUrl = "";
        String lastChapter = "";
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
            putUrlVars(book, bookUrl);
            return new LegadoRule.Context(source, raw, url, book, keyword, pageNo);
        }
    }
}
