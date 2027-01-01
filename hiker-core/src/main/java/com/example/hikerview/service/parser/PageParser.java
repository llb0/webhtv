package com.example.hikerview.service.parser;

/**
 * 海阔本体 {@code com.example.hikerview.service.parser.PageParser} 的宿主兼容面。
 *
 * <p>规则脚本用 {@code Packages.com.example.hikerview.service.parser.PageParser.isPageUrl(url)}
 * 判断一个地址是不是页面模块（{@code hiker://page/…}）。本宿主以前没有这个类，
 * 规则反射拿到的是 {@code [JavaPackage com.example.hikerview.service.parser.PageParser]}，
 * 调用属性时直接抛「isPageUrl 不是函数，而是 object」，被规则自己的 try/catch 吞掉后
 * 表现为「阅动漫解析失败！」（日志实证：5.6.0-beta-202701012353 上点「切换源」，
 * setError 行数 298 详情即此）。
 *
 * <p>这里只还原本体里 {@code isPageUrl} 这一条纯判据：本体实现是
 * {@code StringUtil.isNotEmpty(url) && url.startsWith("hiker://page/")}，
 * 不碰数据库、不碰规则对象，等价替换没有歧义。
 *
 * <p>本体另外两个静态方法 {@code getNextPage} / {@code parsePageRule} 的出入参是
 * {@code com.example.hikerview.ui.home.model.ArticleListRule}（本体模型类），这里的等价能力
 * 在 {@link com.fongmi.hiker.engine.HikerEngine#nextPage} 与 JSEngine 的 pageRule 里，
 * 类名不同、不能靠一个同名方法糊过去。规则当前没调用它们，真要用到再按实际签名补，
 * 不预先造一个签名对不上、语义也不对的空壳。
 */
public final class PageParser {

    private PageParser() {
    }

    /**
     * 是否页面模块地址：与本体 {@code PageParser.isPageUrl} 同义。
     *
     * @param url 待判定的地址
     * @return 形如 {@code hiker://page/xxx} 时返回 true
     */
    public static boolean isPageUrl(String url) {
        return url != null && !url.isEmpty() && url.startsWith("hiker://page/");
    }
}
