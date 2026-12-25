package com.fongmi.android.tv.plugin.hiker;

import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentActivity;

import com.fongmi.android.tv.ui.activity.VideoActivity;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.Sniffer;
import com.github.catvod.crawler.SpiderDebug;

import org.json.JSONObject;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 海阔视图的独立入口：一层壳，内容全在 {@link HikerViewPanel}。
 *
 * <p>面板抽出去之后，首页可以直接把同一块 View 放进列表区域，不必再跳到另一个整页页面；
 * 这里保留成独立 Activity，供电视端首页入口和调试时整页打开用。两者是同一份实现，
 * 不存在「网页里一处、App 里一处」两套排版。
 */
public class HikerViewActivity extends FragmentActivity implements HikerViewPanel.Listener {

    public static final String EXTRA_KEY = "siteKey";
    public static final String EXTRA_API = "api";
    public static final String EXTRA_NAME = "name";

    private static final String TAG = "hiker";

    private HikerViewPanel panel;
    private String siteKey;

    /** 桥回调：起播、外部跳转、吐司这些动作需要 Activity 身份，面板不持有。 */
    private final HikerViewBridge.Host host = new HikerViewBridge.Host() {

        @Override
        public void onPlay(String url, JSONObject header, String name) {
            Map<String, String> headers = new LinkedHashMap<>();
            if (header != null) {
                for (Iterator<String> it = header.keys(); it.hasNext(); ) {
                    String key = it.next();
                    headers.put(key, header.optString(key));
                }
            }
            // 海阔视图把 lazyRule 的结果直接交过来，可能是 x5Play://{urls:[…],headers:[…]} 播放包：
            // 按本体语义剥前缀、取第一条地址，并把包里的 Referer/UA 并进请求头，否则播放器拿不到流。
            String playUrl = HikerPlay.resolve(url, headers);
            runOnUiThread(() -> {
                try {
                    VideoActivity.push(HikerViewActivity.this, Sniffer.pushPayload(playUrl, headers, name), name);
                } catch (Throwable e) {
                    SpiderDebug.log(TAG, "hikerView 起播失败 url=%s err=%s", Sniffer.pushUrl(url), e.toString());
                    Notify.show(com.fongmi.android.tv.R.string.hiker_view_play_failed);
                }
            });
        }

        @Override
        public void onPlayVod(String vodId, String name, String pic, String episodeUrl) {
            // 带整页剧集进播放页：剧集列表由宿主 detailContent 出，自动下一集/选集/换线路/续播
            // 都是原生行为，海阔视图不再自己维护播放队列。
            runOnUiThread(() -> {
                try {
                    VideoActivity.startEpisode(HikerViewActivity.this, siteKey, vodId, name, pic, "", episodeUrl);
                } catch (Throwable e) {
                    SpiderDebug.log(TAG, "hikerView 起播失败 vod=%s episode=%s err=%s", vodId, episodeUrl, e.toString());
                    Notify.show(com.fongmi.android.tv.R.string.hiker_view_play_failed);
                }
            });
        }

        @Override
        public void onMediaHeaders(JSONObject header) {
            // 请求头由面板自己存：页面里的图片要按它去代取。这里不需要做别的。
        }

        @Override
        public void onToast(String text) {
            if (!TextUtils.isEmpty(text)) Notify.show(text);
        }

        @Override
        public void onExternal(String url) {
            if (TextUtils.isEmpty(url)) return;
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Throwable e) {
                Notify.show(com.fongmi.android.tv.R.string.hiker_view_failed);
            }
        }

        @Override
        public void onExit() {
            runOnUiThread(HikerViewActivity.this::finish);
        }
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        siteKey = getIntent().getStringExtra(EXTRA_KEY);
        String api = getIntent().getStringExtra(EXTRA_API);
        String name = getIntent().getStringExtra(EXTRA_NAME);
        setTitle(TextUtils.isEmpty(name) ? getString(com.fongmi.android.tv.R.string.hiker_view_title) : name);
        // 登记给 HikerViewEntry：同一个源已经有活着的海阔视图时，再来一次 open 只把它提到前台。
        // 不登记的话「首页自动进 + 视图设置里手动进」会各开一份，返回要按两次才退得出去。
        HikerViewEntry.register(siteKey, this);
        panel = new HikerViewPanel(this, siteKey, api, this);
        setContentView(panel);
        // 必须在 setContentView 之后：system bar 的外观挂在 decorView 上，
        // 先设 insets 外观、再 setContentView，decor 重建会把外观丢掉（浅色模式下就是白底白图标）。
        applyWindowTheme();
        // Android 13 起，清单里开了 enableOnBackInvokedCallback 的 Activity 走 OnBackInvokedDispatcher，
        // 系统的返回手势/返回键不再调 onBackPressed。只写在 onBackPressed 里的话，这台机器上
        // 「逐层退回上一页」等于不存在——返回手势直接把整个视图关掉。
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::backStep);
        }
    }

    /** 当前是不是宿主外观的深色模式：海阔视界自己跟随它，海阔视图也要跟着走。 */
    private boolean isNightMode() {
        try {
            // 先看 Activity 自己的配置：AppCompat 已把「外观设置」落到这里，用户看到的就是它。
            // 以前先读 Application，两者不一致时（外观设置与系统不同的机型/场景）会得出相反结论，
            // 页面按深色画、内核却当浅色页去反色，表现就是简介展开后文字发黑。
            Configuration configuration = getResources().getConfiguration();
            return (configuration.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "hikerView 读取深色模式失败，按深色处理 err=%s", HikerPageSession.describe(e));
            return true;
        }
    }

    /**
     * 窗口与状态栏跟着深色/浅色走，别让两者打架。
     *
     * <p>海阔视界本身跟随系统深色/浅色，页面底色也必须跟着变（浅色系统上刷深色页面，
     * 状态栏、滚动条、手势区都会对不上）。这里按同一套判断给窗口底色，并把系统栏图标的明暗
     * 调到与底色相反：深底配浅色图标、浅底配深色图标。
     */
    private void applyWindowTheme() {
        try {
            android.view.Window window = getWindow();
            boolean night = isNightMode();
            int barColor = Color.parseColor(night ? "#121212" : "#FFFFFF");
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
            window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(barColor));
            window.setStatusBarColor(barColor);
            window.setNavigationBarColor(barColor);
            boolean lightIcons = night;
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                android.view.WindowInsetsController controller = window.getInsetsController();
                if (controller != null) {
                    // APPEARANCE_LIGHT_* = 深色图标（配浅底）；深色底必须把它清掉。
                    int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    controller.setSystemBarsAppearance(lightIcons ? 0 : mask, mask);
                }
            } else {
                int flags = window.getDecorView().getSystemUiVisibility();
                if (lightIcons) {
                    flags &= ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                        flags &= ~(View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
                    }
                } else {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                        flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                    }
                }
                window.getDecorView().setSystemUiVisibility(flags);
            }
            SpiderDebug.log(TAG, "hikerView 窗口跟随主题 night=%s status=%s",
                    String.valueOf(night), night ? "#121212" : "#FFFFFF");
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "hikerView 窗口主题设置失败 err=%s", HikerPageSession.describe(e));
        }
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyWindowTheme();
        if (panel != null) panel.refreshTheme();
        SpiderDebug.log(TAG, "hikerView 系统深浅色切换 night=%s", String.valueOf(isNightMode()));
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (panel != null) panel.injectFocusKey(event);
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        // 低于 Android 13 走这条；13 及以上由 onCreate 里注册的 OnBackInvokedCallback 调 backStep()。
        backStep();
    }

    private void backStep() {
        if (panel != null) panel.back();
        else finish();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 用户可能在系统设置里切了深浅色、或从播放器回来时宿主重设过系统栏：
        // 每次回到前台都按当前配置重新对齐一次，别让状态栏图标和底色打架。
        applyWindowTheme();
        // 系统在后台切了深浅色时 onConfigurationChanged 不一定会送到这个已暂停的页面，
        // 回到前台时按真实配置补一次，保证「切了系统深色 → 回到海阔视图」立刻跟着变。
        if (panel != null) panel.refreshTheme();
    }

    /**
     * 已经在栈里的海阔视图被再次打开（{@link HikerViewEntry#open} 带 REORDER_TO_FRONT/SINGLE_TOP）。
     *
     * <p>同一个源：什么都不做，页面栈和滚动位置都不该因为一次重复的「进海阔视图」被重置——
     * 以前这里没有实现，二次 open 会直接新建一份，于是首页被叠成两层，返回要按两次。
     * 换了源：旧会话连同页面栈一起丢掉，按新源重建。
     */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent == null) return;
        String key = intent.getStringExtra(EXTRA_KEY);
        setIntent(intent);
        if (TextUtils.isEmpty(key) || TextUtils.equals(key, siteKey)) {
            SpiderDebug.log(TAG, "hikerView 重复打开同一源，保持当前页面 site=%s", siteKey);
            return;
        }
        SpiderDebug.log(TAG, "hikerView 切换源 %s -> %s，按新源重建", siteKey, key);
        HikerPageSession.release(siteKey);
        recreate();
    }

    @Override
    protected void onDestroy() {
        HikerViewEntry.unregister(siteKey, this);
        if (panel != null) {
            // 只有用户真的离开（finish）才丢会话：播放器把 Activity 顶到后台时被系统回收的情况，
            // isFinishing() 是 false，会话要留着，重建后靠它恢复页面栈（返回才能逐级退回）。
            panel.destroy(isFinishing());
            panel = null;
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------------ 面板回调

    @Override
    public HikerViewBridge.Host host() {
        return host;
    }

    /**
     * 页面栈到底了：整页形态下这里就是退出。
     *
     * <p>首页内嵌形态不同——那边会先判断是不是全屏，是就先退全屏，见 VodFragment 里的实现。
     */
    @Override
    public void onExitRequested() {
        runOnUiThread(this::finish);
    }

    @Override
    public boolean isNight() {
        return isNightMode();
    }
}
