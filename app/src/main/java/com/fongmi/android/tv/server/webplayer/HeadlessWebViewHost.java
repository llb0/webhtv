package com.fongmi.android.tv.server.webplayer;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Build;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.FrameLayout;

import com.github.catvod.crawler.SpiderDebug;

/**
 * 后台 WebView 的宿主。
 *
 * <p>有悬浮窗权限时优先挂 1px 透明窗口：窗口对象真实存在，站点才会认为页面可见并初始化播放器。
 * 没权限时不挂窗口，用 Application Context 创建 WebView，并按手机竖屏尺寸 measure/layout，
 * 避免宽高为 0 导致站点跳过首屏渲染。</p>
 */
final class HeadlessWebViewHost {

    private static final String TAG = "HeadlessWebView";

    private HeadlessWebViewHost() {
    }

    static Host attach(Context context, WebView view, boolean preferOverlay) {
        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        int width = Math.max(720, dm.widthPixels > 0 ? dm.widthPixels : 720);
        int height = Math.max(960, dm.heightPixels > 0 ? dm.heightPixels : 960);
        if (preferOverlay && hasOverlayPermission(context)) {
            try {
                return attachOverlay(context, view, width, height);
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "overlay attach failed, fallback app-context: %s", e.getMessage());
            }
        }
        layout(view, width, height);
        SpiderDebug.log(TAG, "host mode=appctx %sx%s", width, height);
        return new Host(null, null, view, "appctx", width, height);
    }

    private static Host attachOverlay(Context context, WebView view, int width, int height) {
        Context app = context.getApplicationContext();
        WindowManager manager = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        if (manager == null) throw new IllegalStateException("WINDOW_MANAGER_MISSING");
        FrameLayout root = new FrameLayout(app);
        root.addView(view, new FrameLayout.LayoutParams(width, height));
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                1, 1,
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = 0;
        params.y = 0;
        try {
            manager.addView(root, params);
            layout(view, width, height);
        } catch (Throwable e) {
            try { manager.removeView(root); } catch (Throwable ignored) { }
            throw e;
        }
        SpiderDebug.log(TAG, "host mode=overlay %sx%s", width, height);
        return new Host(manager, root, view, "overlay", width, height);
    }

    private static void layout(WebView view, int width, int height) {
        try {
            int wSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY);
            int hSpec = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY);
            view.measure(wSpec, hSpec);
            view.layout(0, 0, width, height);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "layout failed: %s", e.getMessage());
        }
    }

    static boolean hasOverlayPermission(Context context) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context);
    }

    static final class Host {
        private final WindowManager manager;
        private final FrameLayout root;
        private final WebView view;
        final String mode;
        final int width;
        final int height;

        private Host(WindowManager manager, FrameLayout root, WebView view, String mode, int width, int height) {
            this.manager = manager;
            this.root = root;
            this.view = view;
            this.mode = mode;
            this.width = width;
            this.height = height;
        }

        void detach() {
            try { if (manager != null && root != null) manager.removeView(root); } catch (Throwable ignored) { }
            try { if (view != null) { view.stopLoading(); view.destroy(); } } catch (Throwable ignored) { }
        }
    }
}
