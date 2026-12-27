package com.fongmi.android.tv.theme;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.widget.TextView;

import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.bottomnavigation.BottomNavigationView;

import java.util.ArrayList;
import java.util.List;

/**
 * 让「列表区域以外」的宿主样式跟随**系统**深浅色，用于海阔视图。
 *
 * <p>海阔视图里页面内容是规则自己按系统深/浅色渲染的（{@code prefers-color-scheme}），而宿主这边
 * 一直吃的是 App 自己的外观设置：用户把 App 固定成浅色、系统是深色时，工具栏与底部导航是白的、
 * 顶上那片网页是黑的，接缝很明显。所以进入海阔视图期间把这几处按**系统**深浅重涂一遍，
 * 退出时原样还回去，App 主题本身不受影响（不改 {@code AppCompatDelegate}，也不重建界面 ——
 * 一重建 WebView 就会重载、页面栈和滚动位置全丢）。
 *
 * <p>只重涂「外壳」：背景、文字、底部导航的配色与系统栏图标明暗。强调色仍取系统深/浅色对应的一套
 * {@link ThemeTokens}，与 App 主题里的强调色一致（同一套材质色）。
 */
public final class SystemNightChrome {

    private final Activity activity;
    private final List<View> backgrounds = new ArrayList<>();
    private final List<Drawable> savedBackgrounds = new ArrayList<>();
    private final List<TextView> texts = new ArrayList<>();
    private final List<ColorStateList> savedTexts = new ArrayList<>();
    private final List<BottomNavigationView> navs = new ArrayList<>();
    private final List<ColorStateList> savedNavIcons = new ArrayList<>();
    private final List<ColorStateList> savedNavTexts = new ArrayList<>();
    private final List<Drawable> savedNavBackgrounds = new ArrayList<>();
    private int savedStatusBar;
    private int savedNavBar;
    private boolean applied;

    public SystemNightChrome(Activity activity) {
        this.activity = activity;
    }

    /** 系统当前是不是深色（取系统配置，不受 App 强制外观影响）。 */
    public static boolean systemNight() {
        Configuration config = Resources.getSystem().getConfiguration();
        return (config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    /** 系统深/浅色对应的一套材质色。 */
    public static ThemeTokens systemTokens() {
        return systemNight() ? ThemeTokens.dark() : ThemeTokens.light();
    }

    /** 背景跟随系统深浅（工具栏、外壳根布局这类）。 */
    public void followBackground(View... views) {
        for (View view : views) if (view != null && !backgrounds.contains(view)) backgrounds.add(view);
    }

    /** 文字颜色跟随系统深浅（标题这类）。 */
    public void followText(TextView... views) {
        for (TextView view : views) if (view != null && !texts.contains(view)) texts.add(view);
    }

    /** 底部导航整体跟随：背景、图标、文字。 */
    public void followNavigation(BottomNavigationView... views) {
        for (BottomNavigationView view : views) if (view != null && !navs.contains(view)) navs.add(view);
    }

    public boolean isApplied() {
        return applied;
    }

    /** 按系统深浅重涂一遍；重复调用不叠加（原值只存一份，还回去时才对得上）。 */
    public void apply() {
        if (applied) return;
        ThemeTokens tokens = systemTokens();
        savedStatusBar = activity.getWindow().getStatusBarColor();
        savedNavBar = activity.getWindow().getNavigationBarColor();
        activity.getWindow().setStatusBarColor(tokens.colorSurface());
        activity.getWindow().setNavigationBarColor(tokens.colorSurface());
        if (activity.getWindow().getDecorView() != null) {
            WindowInsetsControllerCompat bars = new WindowInsetsControllerCompat(
                    activity.getWindow(), activity.getWindow().getDecorView());
            bars.setAppearanceLightStatusBars(!systemNight());
            bars.setAppearanceLightNavigationBars(!systemNight());
        }
        for (View view : backgrounds) {
            savedBackgrounds.add(view.getBackground());
            view.setBackgroundColor(tokens.colorSurface());
        }
        for (TextView view : texts) {
            savedTexts.add(view.getTextColors());
            view.setTextColor(tokens.colorOnSurface());
        }
        ColorStateList navColors = navColors(tokens);
        for (BottomNavigationView view : navs) {
            savedNavIcons.add(view.getItemIconTintList());
            savedNavTexts.add(view.getItemTextColor());
            savedNavBackgrounds.add(view.getBackground());
            view.setItemIconTintList(navColors);
            view.setItemTextColor(navColors);
            view.setBackgroundColor(tokens.colorSurface());
        }
        applied = true;
    }

    /** 还原 App 主题的外观（背景、文字、底部导航、系统栏）。 */
    public void restore() {
        if (!applied) return;
        for (int i = backgrounds.size() - 1; i >= 0; i--) {
            backgrounds.get(i).setBackground(savedBackgrounds.size() > i ? savedBackgrounds.get(i) : null);
        }
        for (int i = texts.size() - 1; i >= 0; i--) {
            if (savedTexts.size() > i && savedTexts.get(i) != null) texts.get(i).setTextColor(savedTexts.get(i));
            else texts.get(i).setTextColor(ThemeController.current() == null
                    ? texts.get(i).getCurrentTextColor() : ThemeController.current().colorOnSurface());
        }
        for (int i = navs.size() - 1; i >= 0; i--) {
            BottomNavigationView view = navs.get(i);
            view.setItemIconTintList(savedNavIcons.get(i));
            view.setItemTextColor(savedNavTexts.get(i));
            view.setBackground(savedNavBackgrounds.get(i));
        }
        activity.getWindow().setStatusBarColor(savedStatusBar);
        activity.getWindow().setNavigationBarColor(savedNavBar);
        if (activity.getWindow().getDecorView() != null) {
            WindowInsetsControllerCompat bars = new WindowInsetsControllerCompat(
                    activity.getWindow(), activity.getWindow().getDecorView());
            boolean appLight = !ThemeController.isNight(activity);
            bars.setAppearanceLightStatusBars(appLight);
            bars.setAppearanceLightNavigationBars(appLight);
        }
        applied = false;
    }

    /** 底部导航的配色状态表：选中项用强调色，其余用正文色。 */
    private static ColorStateList navColors(ThemeTokens tokens) {
        int[][] states = new int[][]{{android.R.attr.state_checked}, new int[]{}};
        int[] colors = new int[]{tokens.colorPrimary(), tokens.colorOnSurface()};
        return new ColorStateList(states, colors);
    }
}
