package com.fongmi.android.tv.plugin.hiker;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 聚合类小程序（聚合大全V2）在宿主原生列表里的映射，以及音频直链的分流。
 *
 * <p>这一页的条目分两类「导航」：icon_5 的影视/音乐/听书/短剧/直播是**大类**（脚本写 ak_module 再 refreshPage，
 * 切的是整页模块），scroll_button 的精选推荐/电影/剧集/综艺/动漫是**子类**（脚本写 sd_cls）。
 * 以前的判据只认 scroll_button 行，于是大类被当成影片进了海报墙、子类被当成分类栏，
 * chips 行又没有组名，chipFilterGroups 一个组都产不出来（日志 filters=0），子类在宿主里无处可放。
 *
 * <p>音频同理：kuwo 的 {@code .flac} 不在 Sniffer 的 SNIFFER 正则里，被判成 parse=1 丢给 WebView 嗅探；
 * 而音乐播放器的入口又被「音频站点白名单」挡住（站点名里没有 {@code [音]}/{@code [听]}）。
 *
 * <p>只做源码断言：编译环境没有 JDK 工具链时，靠它守住这几处语义不被改回去。
 */
public class HikerSpiderModuleClassSourceTest {

    private static final String SPIDER = "com/fongmi/android/tv/plugin/hiker/HikerSpider.java";
    private static final String AUDIO_UTIL = "com/fongmi/android/tv/utils/AudioUtil.java";
    private static final String AUDIO_ACTIVITY = "com/fongmi/android/tv/ui/activity/AudioActivity.java";

    @Test
    public void iconModuleCardsBecomeClassesAndChipRowBecomesFilters() throws Exception {
        String source = readSource(SPIDER);
        // 大类判据：icon* + @lazyRule + refreshPage，且没有 @rule= 目录载荷（顺丰那种目录入口不受影响）
        String moduleSwitch = methodBody(source, "private boolean isModuleSwitch(ArticleList item)");
        assertTrue(moduleSwitch.contains("col.startsWith(\"icon\")"));
        assertTrue(moduleSwitch.contains("\"@lazyRule=\""));
        assertTrue(moduleSwitch.contains("refreshPage"));
        assertTrue(moduleSwitch.contains("!url.contains(\"@rule=\")"));
        // 大类行 → 分类栏：homeContent 先认大类，再退回原来的 chips 分类
        String home = methodBody(source, "public String homeContent(boolean filter, HashMap<String, String> extend)");
        assertTrue(home.contains("mode=module-classes"));
        // 大类分支要压在原 chips 分类分支之前（cateClasses 先跑只是为了顺手记下标 chip 的真实地址）
        assertTrue(home.indexOf("if (moduleClasses.length() > 0)") < home.indexOf("} else if (cateClasses.length() > 0)"));
        // 子类 chips 行在模块模式下变成「分类」筛选组，进分类页时也一样（否则进大类后筛选条是空的）
        // 层级口径：分类栏（站点/大类）不进筛选条；站点那一层做「站点」组，类型/档位做「分类」组（二级）。
        String groups = methodBody(source, "private JSONArray moduleFilterGroups(List<ArticleList> items)");
        assertTrue(groups.contains("moduleFilterGroups(items, null)"));
        String groupsWithClass = methodBody(source, "private JSONArray moduleFilterGroups(List<ArticleList> items, List<ArticleList> classRow)");
        assertTrue(groupsWithClass.contains("chipFilterGroups(items, classRow)"));
        // 分层只在 chipFilterGroups 一处做：站点组 → 维度组 → 分类组（不在 moduleFilterGroups 里再补一份）
        String chipGroups = methodBody(source, "private JSONArray chipFilterGroups(List<ArticleList> items, List<ArticleList> classRow)");
        assertTrue(chipGroups.contains("subSiteValues(items, classRow)"));
        assertTrue(chipGroups.contains("subChipValues(items, classRow)"));
        assertTrue("站点组必须以站点组名下发", chipGroups.contains("chipGroup(SITE_LAYER_GROUP, site)"));
        assertTrue(chipGroups.contains("chipGroup("));
        assertTrue(source.contains("group.put(\"key\", FILTER_KEY + name)"));
        String dyn = methodBody(source, "private String dynContent(ArticleListRule rule, String payload, int page, HashMap<String, String> extend)");
        // 首页与分类页共用同一份筛选执行入口（applyDynChips），不再各写一份两趟逻辑
        assertTrue(home.contains("applyDynChips(rule, rule, extend,"));
        assertTrue(dyn.contains("applyDynChips(rule, rule, extend,"));
        assertTrue(dyn.contains("moduleRow(items) != null"));
        assertTrue(dyn.contains("moduleFilterGroups(items)"));
    }

    @Test
    public void moduleCardsAndFoldChipAreNotContentOrClasses() throws Exception {
        String source = readSource(SPIDER);
        // 大类卡不再进海报墙
        String contents = methodBody(source, "private List<ArticleList> contents(List<ArticleList> items)");
        assertTrue(contents.contains("isModuleSwitch(item)"));
        // ➥ 折叠开关（sd_fold）不算分类：日志里 classes=6 而真分类只有 5 个
        String fold = methodBody(source, "private boolean isFoldClick(String url)");
        assertTrue(fold.contains("MY_RULE.group"));
        assertTrue(fold.contains("FOLD_VAR.matcher(url).find()"));
        assertTrue(source.contains("FOLD_VAR = java.util.regex.Pattern.compile("));
    }

    @Test
    public void currentModuleIsReadFromTheRuleVariableBeforeTrustingColour() throws Exception {
        String source = readSource(SPIDER);
        String selected = methodBody(source, "private String selectedModuleId(List<ArticleList> items)");
        // 先读规则自己的状态变量（getMyVar），读不到才退到「唯一一项被标色」
        assertTrue(selected.contains("HikerEngine.lazyRule(\"js:getMyVar('\" + key + \"','')\""));
        assertTrue(selected.indexOf("getMyVar") < selected.indexOf("moduleTitleMarked"));
        assertTrue(selected.contains("markedCount == 1"));
        // 认不出就不挂筛选：挂错模块的子类，点一下取回的是空页面
        String filters = methodBody(source, "private JSONObject moduleFilters(List<ArticleList> items)");
        assertTrue(filters.contains("if (TextUtils.isEmpty(tid))"));
    }

    @Test
    public void audioFilesAreDirectAndReachTheMusicPlayer() throws Exception {
        String spider = readSource(SPIDER);
        // 音频直链不该被当成「需要嗅探」：.flac 不在 Sniffer.SNIFFER 正则里
        assertTrue(spider.contains("|| com.fongmi.android.tv.utils.AudioUtil.isAudioUrl(sniffUrl)"));
        String direct = spider.substring(spider.indexOf("boolean direct = !sniffUrl.startsWith(\"hiker://\")"));
        assertTrue(direct.contains("Sniffer.isVideoFormat(sniffUrl)"));
        // 白名单不再一刀切：链接本身是音频文件时也要进音乐播放器
        String util = readSource(AUDIO_UTIL);
        String should = methodBody(util, "public static boolean shouldRouteAudio(String key, Result result)");
        assertTrue(should.indexOf("isAudioSiteEnabled(key)") < should.indexOf("isAudioSiteExplicitlyDisabled(key, siteName(key))"));
        assertTrue(should.contains("return isAudio(result);"));
        String activity = readSource(AUDIO_ACTIVITY);
        String start = methodBody(activity, "public static boolean startIfAudio(Activity activity, String playbackKey, String siteKey, String flag, String vodName, String vodPic, List<Episode> episodes, int index, Result result, long timeout)");
        assertTrue(start.contains("AudioUtil.shouldRouteAudio(siteKey, result)"));
        assertFalse(start.contains("if (!AudioUtil.isAudioSiteEnabled(siteKey)) return false;"));
    }

    /**
     * 层级口径（跟着规则自己的写法走，不按站点名）：
     * 组名「站点/来源/平台」那一行是这一层的名字（分类栏），「类型/地区/年份/排序」才是它下面的子类；
     * 站点层不能落进筛选条，否则层级整个倒过来（类型当大类、站点当子类）。
     */
    @Test
    public void siteLayerIsClassBarAndDimensionRowsAreTheOnlyStripSource() throws Exception {
        String source = readSource(SPIDER);
        // 站点层行不进筛选条
        String reject = methodBody(source, "private String stateChipRowReject(List<ArticleList> row, List<ArticleList> classRow)");
        assertTrue(reject.contains("isSiteLayerLabel(rowLabel(row))"));
        // 带组名的那一行（类型/地区…）不能当整页模块切换
        String module = methodBody(source, "private List<ArticleList> moduleRow(List<ArticleList> items)");
        assertTrue(module.contains("isGroupNameAt(items, i)"));
        assertTrue("组名行必须先把已攒的段清掉", module.contains("labeled = true;\n                row.clear();"));
        // 分类栏挑选：维度行排最后（有站点行就一定用站点行）
        String pick = methodBody(source, "private List<ArticleList> pickClassRow(List<ArticleList> items)");
        assertTrue(pick.contains("isFilterDimLabel(label)"));
        assertTrue(pick.indexOf("isSiteLayerLabel(label)") < pick.indexOf("pick = dim;"));
        // 一层 = 同一基址 + 同一控件族：站点那排 flex 与类型那排 scroll 不能并成一行
        String rows = methodBody(source, "private List<List<ArticleList>> subChipRows(List<ArticleList> items, List<ArticleList> classRow)");
        assertTrue(rows.contains("chipLayerKey(item)"));
        assertTrue(rows.contains("isCurrentPagePlaceholder(item)"));
        String key = methodBody(source, "private static String chipLayerKey(ArticleList item)");
        assertTrue(key.contains("chipBaseOf(url)"));
        assertTrue(key.contains("chipColFamily(item.getType())"));
        // 站点（平台切换器）：脚本自读自写同一变量（getMyVar 读、putMyVar 写回翻转值）才算切换器
        String switcher = methodBody(source, "private static boolean isSwitcherChip(ArticleList item)");
        assertTrue(switcher.contains("isSwitcherUrl("));
        assertTrue(source.contains("SWITCH_KEY = java.util.regex.Pattern.compile("));
        // 单项行只有切换器一种合法身份 → 挂到「分类」组首项（站点在上、类型在下）
        String add = methodBody(source, "private void addChipRow(List<List<ArticleList>> out, List<ArticleList> row, List<ArticleList> classRow)");
        assertTrue(add.contains("row.size() == 1"));
        assertTrue(add.contains("isSwitcherChip(row.get(0))"));
        // 切换器只执行一次：否则筛选值每次刷新都把它翻一次，源会跟着来回跳
        assertTrue(source.contains("SWITCH_ONCE.add("));
        assertTrue(source.contains("if (isSwitcherUrl(entry.getValue()))"));
        // 三级层级：站点（一级筛选）/ 子类（二级筛选）分开取值，判据只看规则写出来的字面量键
        String siteValues = methodBody(source, "private JSONArray subSiteValues(List<ArticleList> items, List<ArticleList> classRow)");
        assertTrue(siteValues.contains("chipLayerValues(items, classRow, true)"));
        String layer = methodBody(source, "private JSONArray chipLayerValues(List<ArticleList> items, List<ArticleList> classRow, boolean site)");
        assertTrue(layer.contains("isSiteLayerRow(row) != site"));
        String siteRow = methodBody(source, "private static boolean isSiteLayerRow(List<ArticleList> row)");
        assertTrue(siteRow.contains("hasSwitcher(row)"));
        assertTrue(siteRow.contains("rowVarKey(row)"));
        assertTrue(source.contains("CHIP_VAR = java.util.regex.Pattern.compile("));
        // 平台切换器（⇄）本身不是站点取值：它只是「摊开/收起平台列表」的开关，
        // 当成取值点下去，原生列表会拿到一张只有平台文字行的页面（空页）。
        String chipValues = methodBody(source, "private JSONArray chipsGroupValues(List<ArticleList> chips)");
        assertTrue("切换器不能进任何一级/二级筛选的取值列表", chipValues.contains("if (isSwitcherChip(item)) continue;"));
        // 站点层只有切换器时，宿主代点一次把平台枚举读成站点值，再还原变量（收起态）
        String expand = methodBody(source, "private List<ArticleList> expandSiteSwitcher(ArticleListRule rule, String url, List<ArticleList> items)");
        assertTrue(expand.contains("isSiteLayerRow(row)"));
        assertTrue(expand.contains("isSwitcherChip(only)"));
        assertTrue(expand.contains("clickRule(swUrl, rule)"));
        assertTrue(expand.contains("run(rule, url)"));
        assertTrue("代点必须还原变量，否则页面停在被摊开的平台枚举态", expand.contains("engine.restoreVars(snapshot)"));
        // 真筛选组的判据里，站点组和分类组都不算「真维度」（仍要去点展开取类型/地区/年份）
        String real = methodBody(source, "private static boolean hasRealFilterGroup(JSONArray groups)");
        assertTrue(real.contains("SITE_LAYER_GROUP"));
    }

    private static String readSource(String relative) throws Exception {
        Path moduleRelative = Path.of("src", "main", "java").resolve(relative);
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
