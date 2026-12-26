package com.fongmi.android.tv.plugin.hiker;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 海阔视图的「分类/筛选行」照 hiker 的 ArticleListFragment 落地：
 * initHeaders 在列表页最前面给几行 chip（class / area / year / sort），点哪一项就是
 * onClassClick——换当前维度的取值后重载同一页，不往页面栈里压新页。
 *
 * <p>这里只做源码断言：编译环境没有 JDK 工具链时，靠它守住几处语义不被改回去。
 */
public class HikerViewHeaderSourceTest {

    @Test
    public void openInitialisesFirstHeaderLikeTheHost() throws Exception {
        String body = methodBody(readSession(), "public JSONObject open()");
        // 本体 instance()：class -> area -> year -> sort 取第一个非空的维度去占 fyAll
        assertTrue(body.contains("rule.setFirstHeader(firstHeaderOf(rule));"));
        for (String dim : new String[]{"\"class\"", "\"area\"", "\"year\"", "\"sort\""}) {
            assertTrue("firstHeaderOf 少了 " + dim + " 这一档",
                    methodBody(readSession(), "private static String firstHeaderOf(ArticleListRule rule)").contains(dim));
        }
    }

    @Test
    public void loadBuildsHeaderRowsForListPagesOnly() throws Exception {
        String body = methodBody(readSession(), "private boolean load(Page page, boolean detail)");
        assertTrue(body.contains("if (detail) page.headers.clear();"));
        assertTrue(body.contains("else fillHeaders(page);"));
        String fill = methodBody(readSession(), "private void fillHeaders(Page page)");
        for (String dim : new String[]{"\"class\"", "\"area\"", "\"year\"", "\"sort\""}) {
            assertTrue("fillHeaders 少了 " + dim + " 这一行", fill.contains("addHeaderChips(") && fill.contains(dim));
        }
        // 选中态按规则上该维度的当前取值判，不另记状态
        assertTrue(methodBody(readSession(), "private void addHeaderChips(").contains("link.equals(current)"));
    }

    @Test
    public void stateSendsHeadersWithNegativeIndexAndKeepsRawIndexes() throws Exception {
        String body = methodBody(readSession(), "public JSONObject state()");
        assertTrue(body.contains("itemJson(page.headers.get(i), -i - 1)"));
        assertTrue(body.contains("itemJson(page.raw.get(i), i)"));
        // 分类行必须在内容之前（本体 headers 排在 dataList 前面）
        assertTrue(body.indexOf("page.headers.get(i)") < body.indexOf("page.raw.get(i)"));
    }

    @Test
    public void clickRoutesNegativeIndexToClassSwitch() throws Exception {
        String body = methodBody(readSession(), "public JSONObject click(int index, String value)");
        int negative = body.indexOf("if (index < 0)");
        assertTrue(negative >= 0);
        assertTrue(body.contains("return openClass(page, page.headers.get(at));"));
        // 负数分支必须在 raw 取条目之前
        assertTrue(negative < body.indexOf("page.raw.get(index)"));
    }

    @Test
    public void openClassReloadsSamePageInsteadOfPushing() throws Exception {
        String body = methodBody(readSession(), "private JSONObject openClass(");
        assertTrue(body.contains("rule.setFirstHeader(dim);"));
        assertTrue(body.contains("rule.setPage(1);"));
        assertTrue(body.contains("next.url = firstPageUrl(rule);"));
        // 本体换的是同一页：替换栈顶，返回键不留「上一个分类」
        assertTrue(body.contains("stack.pop();"));
        assertTrue(body.contains("stack.push(next);"));
        assertFalse("分类切换不能压新页", body.contains("stack.push(page);"));
    }

    @Test
    public void rendererDrawsHeaderRowWithSelectedChip() throws Exception {
        String render = readAsset("render.js");
        assertTrue(render.contains("if (type === 'header')"));
        assertTrue(render.contains("function renderHeaders(items)"));
        assertTrue(render.contains("var on = extra.selected === true || extra.selected === 'true';"));
        assertTrue(render.contains("' on'"));
        String css = readAsset("style.css");
        assertTrue(css.contains(".chip.on"));
        assertTrue(css.contains("background: var(--accent);"));
    }

    private static String readSession() throws Exception {
        return readSource(Path.of("com", "fongmi", "android", "tv", "plugin", "hiker", "HikerPageSession.java"));
    }

    private static String readSource(Path relative) throws Exception {
        Path moduleRelative = Path.of("src", "main", "java").resolve(relative);
        Path path = Files.exists(moduleRelative) ? moduleRelative : Path.of("app").resolve(moduleRelative);
        return Files.readString(path, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static String readAsset(String name) throws Exception {
        Path moduleRelative = Path.of("src", "main", "assets", "hiker-view", name);
        Path path = Files.exists(moduleRelative) ? moduleRelative : Path.of("app").resolve(moduleRelative);
        return Files.readString(path, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue("source is missing " + signature, start >= 0);
        int open = source.indexOf('{', start + signature.length());
        assertTrue("source is missing the body of " + signature, open > start);
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            char current = source.charAt(i);
            if (current == '{') depth++;
            else if (current == '}' && --depth == 0) return source.substring(start, i + 1);
        }
        throw new AssertionError("unclosed body for " + signature);
    }
}
