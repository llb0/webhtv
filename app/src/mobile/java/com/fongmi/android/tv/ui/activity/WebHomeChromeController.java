package com.fongmi.android.tv.ui.activity;

import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.RelativeLayout;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.databinding.ActivityHomeBinding;
import com.fongmi.android.tv.theme.ThemeController;
import com.fongmi.android.tv.utils.Util;
import com.fongmi.android.tv.web.WebHomeChrome;
import com.fongmi.android.tv.web.WebHomeChromeOptions;
import com.fongmi.android.tv.web.WebHomeViewport;
import com.google.gson.JsonObject;

final class WebHomeChromeController {

    private static final String STATE_MODE = "webHomeChromeMode";

    interface Host {

        boolean isWebHomeChromeActive();

        void onWebHomeChromeChanged(String mode);

        void onWebHomeViewportChanged(WebHomeViewport viewport);
    }

    private final HomeActivity activity;
    private final ActivityHomeBinding binding;
    private final Host host;
    private final int navigationBaseHeight;
    private WindowInsetsCompat insets;
    private WebHomeChromeOptions options;
    private WebHomeViewport viewport;
    private String mode;
    private int safeBottomMax;
    /**
     * 铺底色时刷到系统栏上的颜色，与站点自己声明的 scrim 分开记：站点那份是「我页面底色是什么」，
     * 铺底色这份是「宿主把外壳刷成了什么」。混成一个字段会互相污染——WebHome 站点换页重发
     * chrome 时会把宿主刷过的颜色当成自己的底色再报一遍。
     */
    private int barScrim = Color.TRANSPARENT;
    private boolean barScrimApplied;

    WebHomeChromeController(HomeActivity activity, ActivityHomeBinding binding, Host host, Bundle savedInstanceState, JsonObject startupChrome) {
        this.activity = activity;
        this.binding = binding;
        this.host = host;
        this.navigationBaseHeight = binding.navigation.getLayoutParams().height;
        // 「WebHome 主页全屏」已取消：模式恒为 normal，顶栏、状态栏、底部导航始终在位；
        // 站点下发的 scrim 与系统栏图标深浅仍按原样保留（它们描述的是站点自己的页面底色）。
        WebHomeChromeOptions startup = savedInstanceState == null && startupChrome != null
                ? WebHomeChromeOptions.from(startupChrome, WebHomeChrome.NORMAL) : null;
        this.options = (startup == null ? WebHomeChromeOptions.normal() : startup).withMode(WebHomeChrome.NORMAL);
        this.mode = WebHomeChrome.NORMAL;
        this.viewport = WebHomeViewport.EMPTY.withChrome(mode, false);
        init();
    }

    private void init() {
        binding.getRoot().setFitsSystemWindows(false);
        ViewCompat.setOnApplyWindowInsetsListener(binding.getRoot(), (view, windowInsets) -> {
            insets = windowInsets;
            applyLayout();
            dispatchViewport();
            return windowInsets;
        });
        apply(options);
        ViewCompat.requestApplyInsets(binding.getRoot());
    }

    void save(Bundle outState) {
        outState.putString(STATE_MODE, mode);
    }

    void applyDefault(Site site) {
        apply(WebHomeChromeOptions.fromSite(site));
    }

    void applyDefault(JsonObject chrome) {
        apply(WebHomeChromeOptions.from(chrome, WebHomeChrome.NORMAL));
    }

    void setChrome(JsonObject payload) {
        apply(WebHomeChromeOptions.from(payload, mode));
    }

    /**
     * 只把状态栏与系统导航条刷成给定底色，模式与其它 chrome 选项都不动。
     *
     * <p>海阔视图里整块内容区的底色是规则页面自己的 {@code --bg}，与宿主壁纸差得远时会在
     * 状态栏、导航条那两条空档上露出一条很突兀的边。让 WebView 伸进状态栏要改 topMargin、
     * WebView padding 与绘制顺序，等于重排一次尺寸；这里改成「把系统栏刷成同一个色」，
     * WebView 的尺寸一点不动，视觉上是同一块底色连着走。
     */
    void setBarScrim(int color) {
        if (barScrimApplied && barScrim == color) return;
        barScrim = color;
        barScrimApplied = true;
        refreshLayout();
    }

    /**
     * 铺底色时系统栏该用哪个颜色：站点自己报过 scrim 就用它（那才是它页面的底色），
     * 没报过才用调用方给的宿主深浅色兜底。
     */
    int backdropScrim(int fallback) {
        if (options == null) return fallback;
        return Color.alpha(options.topScrim) != 0 ? options.topScrim : fallback;
    }

    void setLegacyToolbar(boolean visible) {
        // 全屏档取消后，「收起工具条」这一语义没有了：无论站点/旧接口要什么，都回到 normal。
        apply(WebHomeChromeOptions.normal());
    }

    void restore() {
        apply(options == null ? WebHomeChromeOptions.normal() : options);
    }

    void refreshLayout() {
        applySystemBars();
        applyCutoutMode();
        applyLayout();
        dispatchViewport();
    }

    boolean consumeBack() {
        // 全屏档取消后，返回键没有「先退出全屏」这一步可消费。
        return false;
    }

    void onWindowFocusChanged(boolean hasFocus) {
        // 不再隐藏系统栏：拿回焦点时无需重新隐藏。
    }

    void onConfigurationChanged() {
        safeBottomMax = 0;
        ViewCompat.requestApplyInsets(binding.getRoot());
        dispatchViewport();
    }

    void destroy() {
        // 系统栏从未被隐藏，这里不需要收尾还原。
    }

    String getMode() {
        return mode;
    }

    WebHomeViewport getViewport() {
        return viewport;
    }

    private void apply(WebHomeChromeOptions next) {
        // 全屏档取消：任何来源（站点默认 chrome、运行时 chrome、restore）都规整成 normal。
        next = next.withMode(WebHomeChrome.NORMAL);
        mode = WebHomeChrome.NORMAL;
        options = next;
        // 站点重新报了 chrome：外壳刷过的颜色作废，先按站点自己声明的 scrim 走。
        barScrimApplied = false;
        refreshLayout();
        host.onWebHomeChromeChanged(mode);
    }

    private void applySystemBars() {
        WebHomeChromeOptions effectiveOptions = isActive() ? options : WebHomeChromeOptions.normal();
        int top = barScrimApplied ? barScrim : effectiveOptions.topScrim;
        int bottom = barScrimApplied ? barScrim : effectiveOptions.bottomScrim;
        Window window = activity.getWindow();
        window.setStatusBarColor(top);
        window.setNavigationBarColor(bottom);
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(window, window.getDecorView());
        controller.setAppearanceLightStatusBars(useDarkIcons(effectiveOptions.statusBarStyle, top));
        controller.setAppearanceLightNavigationBars(useDarkIcons(effectiveOptions.navigationBarStyle, bottom));
        // 系统栏始终显示（不再有 immersive 一档）。
        Util.showSystemUI(activity);
    }

    private void applyCutoutMode() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return;
        WindowManager.LayoutParams params = activity.getWindow().getAttributes();
        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
        activity.getWindow().setAttributes(params);
    }

    private void applyLayout() {
        boolean active = isActive();
        boolean normal = !active || WebHomeChrome.NORMAL.equals(mode);
        binding.navigation.setVisibility(normal ? View.VISIBLE : View.GONE);
        WebHomeViewport current = buildViewport();
        int top = normal ? current.getSafeTop() : 0;
        int bottom = normal ? current.getSafeBottom() : 0;
        binding.container.setPadding(0, top, 0, 0);
        binding.navigation.setPadding(0, 0, 0, bottom);
        ViewGroup.LayoutParams params = binding.navigation.getLayoutParams();
        int height = navigationBaseHeight + bottom;
        if (params.height != height) {
            params.height = height;
            binding.navigation.setLayoutParams(params);
        }
        RelativeLayout.LayoutParams container = (RelativeLayout.LayoutParams) binding.container.getLayoutParams();
        if (binding.navigation.getVisibility() == View.VISIBLE) container.addRule(RelativeLayout.ABOVE, binding.navigation.getId());
        else container.removeRule(RelativeLayout.ABOVE);
        binding.container.setLayoutParams(container);
    }

    private void dispatchViewport() {
        viewport = buildViewport();
        host.onWebHomeViewportChanged(viewport);
    }

    private WebHomeViewport buildViewport() {
        String mode = effectiveMode();
        WebHomeViewport current = WebHomeViewport.from(insets, mode, safeBottomMax);
        safeBottomMax = Math.max(safeBottomMax, current.getSafeBottom());
        return WebHomeViewport.from(insets, mode, safeBottomMax);
    }

    private boolean isActive() {
        return host.isWebHomeChromeActive();
    }

    private String effectiveMode() {
        return isActive() ? mode : WebHomeChrome.NORMAL;
    }

    /**
     * @param scrim 该侧系统栏自身的底色；TRANSPARENT 表示这一侧没有底色、露出来的是下层内容。
     *
     * <p>自动样式此前只按主题明暗取值（浅色主题 → 深色图标），但手机端每个页面底下都铺着
     * 全局壁纸（内置壁纸与用户照片都是深色），系统栏透明时透出的正是这块深色壁纸：
     * 深色图标压在深色壁纸上几乎没有对比度，标题栏文字与图标基本看不见——这与「对话框一
     * 出现就正常」的观感一致（遮罩把壁纸压暗之后对比度才回来）。所以自动样式必须看真正的
     * 底材：**系统栏透明 → 底材是恒暗的壁纸 → 用浅色（白）图标**；只有站点真的给系统栏
     * 涂了不透明底色时，才按主题明暗决定。
     *
     * <p>站点显式声明 light / dark 时不介入：那是站点对自己配色下的明确要求。
     */
    private boolean useDarkIcons(String style, int scrim) {
        if (WebHomeChromeOptions.STYLE_DARK.equals(style)) return true;
        if (WebHomeChromeOptions.STYLE_LIGHT.equals(style)) return false;
        if (Color.alpha(scrim) == 0) return false;
        return !ThemeController.isNight(activity);
    }
}
