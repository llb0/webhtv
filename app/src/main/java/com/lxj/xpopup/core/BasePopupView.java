package com.lxj.xpopup.core;

import android.app.Activity;
import android.content.Context;
import android.view.View;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.plugin.hiker.HikerPopupHost;
import com.google.android.material.bottomsheet.BottomSheetDialog;

import com.github.catvod.crawler.SpiderDebug;

/**
 * 海阔本体 {@code com.lxj.xpopup.core.BasePopupView} 的最小兼容壳（source set：app/src/main，双端共用）。
 *
 * <p>规则侧的用法只有三步：{@code new XxxPopup(ctx).with…()}、{@code XPopup.Builder.asCustom(popup).show()}、
 * 然后 {@code popup.dismiss()} / {@code popup.dismissWith(func)}。本体里它是一层真正的 View 容器，
 * 宿主这边直接用 {@link BottomSheetDialog} 承载内容视图，{@link #findViewById(int)} 转发到内容视图上，
 * 规则用它去挂自己的 adapter / 改标题。
 *
 * <p>不在 UI 线程的调用一律 post 过去：规则脚本在解析线程上跑，本体的 show 也是这么处理的。
 */
public class BasePopupView {

    protected final Context context;
    protected View contentView;
    protected BottomSheetDialog dialog;
    private Object dismissCallback;
    private boolean destroyed;
    private com.lxj.xpopup.interfaces.XPopupCallback popupCallback;
    private boolean autoDismiss = true;

    public BasePopupView(Context context) {
        this.context = context;
    }

    public void setPopupCallback(com.lxj.xpopup.interfaces.XPopupCallback callback) {
        this.popupCallback = callback;
    }

    /** 本体 autoDismiss=false 时点完不自动收：宿主由规则自己调 dismiss，这里只记录。 */
    public void setAutoDismiss(boolean autoDismiss) {
        this.autoDismiss = autoDismiss;
    }

    public boolean isAutoDismiss() {
        return autoDismiss;
    }

    /** 子类实现：给出弹层的内容视图（返回 null 表示这一类宿主不支持）。 */
    protected View buildContent(Context ui) {
        return null;
    }

    /** 内容视图建好、还没 show 之前调一次：规则要靠它挂 adapter（本体的 onCreate 回调）。 */
    protected void onContentReady() {
    }

    public View findViewById(int id) {
        return contentView == null ? null : contentView.findViewById(id);
    }

    public void show() {
        App.post(this::showOnMain);
    }

    private void showOnMain() {
        if (destroyed || (dialog != null && dialog.isShowing())) return;
        Activity activity = HikerPopupHost.activity();
        if (activity == null || activity.isFinishing()) {
            SpiderDebug.log("hiker", "规则弹窗没有可用界面，已忽略 popup=%s",
                    getClass().getSimpleName());
            return;
        }
        if (contentView == null) contentView = buildContent(activity);
        if (contentView == null) return;
        dialog = new BottomSheetDialog(activity);
        dialog.setContentView(contentView);
        dialog.setOnDismissListener(d -> finish());
        onContentReady();
        if (popupCallback != null) {
            try {
                // 本体在「视图建好、还没显示」时回调 beforeShow：规则的滚动定位就挂在这里，
                // 所以必须在 dialog.show() 之前调，晚于它滚动就看不到效果。
                popupCallback.beforeShow(this);
            } catch (Throwable e) {
                SpiderDebug.log("hiker", "规则弹层 beforeShow 回调失败 err=%s", String.valueOf(e));
            }
        }
        dialog.show();
        if (popupCallback != null) {
            try {
                popupCallback.onCreated(this);
                popupCallback.onShow(this);
            } catch (Throwable e) {
                SpiderDebug.log("hiker", "规则弹层回调失败 err=%s", String.valueOf(e));
            }
        }
    }

    public void dismiss() {
        App.post(() -> {
            if (dialog != null && dialog.isShowing()) dialog.dismiss();
            else finish();
        });
    }

    /** 本体语义：先收起，再执行回调（规则靠它判断「点完是要关弹窗的」）。 */
    public void dismissWith(Object callback) {
        dismissCallback = callback;
        dismiss();
    }

    private void finish() {
        destroyed = true;
        if (popupCallback != null) {
            try {
                popupCallback.onDismiss(this);
            } catch (Throwable e) {
                SpiderDebug.log("hiker", "规则弹层关闭回调失败 err=%s", String.valueOf(e));
            }
        }
        Object callback = dismissCallback;
        dismissCallback = null;
        if (callback == null) return;
        // 回调是规则的闭包：放到弹窗线程池里跑，里面可能带网络请求（见 HikerPopupHost 的说明）。
        HikerPopupHost.runCallback(callback, null);
    }
}
