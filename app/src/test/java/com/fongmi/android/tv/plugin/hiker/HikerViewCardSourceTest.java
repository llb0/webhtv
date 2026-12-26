package com.fongmi.android.tv.plugin.hiker;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 海阔视图的卡片与横幅照本体的 ArticleColTypeEnum 语义落地：
 *
 * <p>本体 {@code getByCode} 认不出某个 col_type 时一律返回 {@code MOVIE_3}——图在上、标题在图下面，
 * 没有整卡高斯模糊、也没有标题压在图上。以前渲染层自己发明了 {@code card_pic_*} 的样式（封面当底色模糊、
 * 标题压图），屏幕上看就是「图糊得看不出内容、字还盖着图」。
 *
 * <p>横幅是规则用 {@code $require("hiker://page/BannerCarousel6")} 塞进来的原生轮播，
 * 渲染层按整宽圆角海报画，不能落到文本兜底里变成一条空白。
 *
 * <p>只做源码断言：编译环境没有 JDK 工具链时，靠它守住这几处语义不被改回去。
 */
public class HikerViewCardSourceTest {

    @Test
    public void unknownColTypeFallsBackToMovie3LikeTheHost() throws Exception {
        String render = readAsset("render.js");
        // 本体 getByCode 兜底：认不出就按 movie_3 画，而且要在取 span 之前换，否则整行占满 60 格。
        assertTrue(render.contains("if (!COLTYPE[t]) t = 'movie_3';"));
        String body = methodBody(render, "function renderOne(item, index, tv)");
        assertTrue(body.indexOf("if (!COLTYPE[t]) t = 'movie_3';") < body.indexOf("var off = offsets(t);"));
    }

    @Test
    public void rendererHasNoInventedBlurOrOverlayCard() throws Exception {
        String render = readAsset("render.js");
        String css = readAsset("style.css");
        // 本体没有 card_pic_* 这套样式，渲染层不许再自己造一套（模糊底图 + 标题压图）。
        assertFalse("render.js 里不该再有 card_pic 的渲染分支", render.contains("card_pic_1"));
        assertFalse("render.js 里不该再有 card_pic 的渲染分支", render.contains("card_pic_3"));
        assertFalse(render.contains("function cardPic("));
        assertFalse(render.contains("renderStack("));
        assertFalse("封面不许做高斯模糊", css.contains("filter: blur"));
        assertFalse(css.contains(".cardpic"));
    }

    @Test
    public void bannerRowsRenderAsFullWidthPoster() throws Exception {
        String render = readAsset("render.js");
        assertTrue(render.contains("if (isBannerRow(item))"));
        // 本体横幅是 $require 回来的原生轮播，条目类型带 carousel；认不出类型但又只有一张图的也是它。
        String body = methodBody(render, "function isBannerRow(item)");
        assertTrue(body.contains("type.indexOf('carousel') >= 0"));
        assertTrue(body.contains("!COLTYPE[type] && !!imageOf(item) && !titleOf(item)"));
        assertTrue(render.contains("out.push(renderBanner(slides))"));
        // 横幅整行独占，span 按 60/0/60，且图片按自身比例整宽铺开
        String banner = methodBody(render, "function renderBanner(items)");
        assertTrue(banner.contains("offsets('pic_1_full')"));
        assertTrue(banner.contains("class=\"banner-card"));
        String css = readAsset("style.css");
        assertTrue(css.contains(".banner-card img { display: block; width: 100%; height: auto; }"));
        assertTrue(css.contains(".banners {"));
    }

    @Test
    public void transcoderSkipsBytesThatAreAlreadyJpeg() throws Exception {
        String source = readSource(Path.of("com", "fongmi", "android", "tv", "plugin", "hiker", "HikerImageTranscoder.java"));
        String body = methodBody(source, "public static byte[] toJpeg(byte[] data, String url)");
        // 地址后缀像 heic 不代表字节还是 heic：转码结果会回写缓存，再看后缀就会二次解码 + 二次压缩。
        assertTrue(body.contains("if (isJpeg(data)) return null;"));
        assertTrue(body.indexOf("if (isJpeg(data)) return null;") < body.indexOf("inJustDecodeBounds"));
        assertTrue(source.contains("public static boolean isJpeg(byte[] data)"));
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
