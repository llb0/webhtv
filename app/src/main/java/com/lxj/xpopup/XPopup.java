package com.lxj.xpopup;

import android.content.Context;
import android.view.View;

import com.fongmi.android.tv.plugin.hiker.HikerPopupHost;
import com.lxj.xpopup.core.BasePopupView;
import com.lxj.xpopup.interfaces.XPopupCallback;

import com.github.catvod.crawler.SpiderDebug;

/**
 * 本体 {@code com.lxj.xpopup.XPopup} 的最小兼容壳（source set：app/src/main，双端共用）。
 *
 * <p>只实现规则弹窗真正走的那一条路：{@code new Builder(ctx).borderRadius(..).moveUpToKeyboard(..)
 * .setPopupCallback(..).asCustom(popup).show()}，以及 show 之后对它的 {@code dismiss()}。
 * 其余形态（loading / 纯文本列表 / attach 列表）宿主没有对应控件，按约定**明确报未实现**，
 * 不假装成功——规则侧的 try/catch 会把这句话 toast 出来，一眼能看出是宿主缺能力。
 */
public final class XPopup {

    private XPopup() {
    }

    public static class Builder {

        private static final String TAG = "hiker";

        private final Context context;
        private BasePopupView custom;
        private XPopupCallback callback;
        private boolean autoDismiss = true;

        public Builder(Context context) {
            this.context = context;
        }

        /** 圆角、键盘、暗化这些外观项宿主用自己的弹层主题，记下来只为链式调用不报错。 */
        public Builder borderRadius(int radiusPx) {
            return this;
        }

        public Builder moveUpToKeyboard(boolean move) {
            return this;
        }

        public Builder autoDismiss(boolean autoDismiss) {
            this.autoDismiss = autoDismiss;
            return this;
        }

        public Builder atView(View view) {
            return this;
        }

        public Builder setPopupCallback(XPopupCallback callback) {
            this.callback = callback;
            if (custom != null) custom.setPopupCallback(callback);
            return this;
        }

        public Builder asCustom(BasePopupView popup) {
            this.custom = popup;
            if (popup != null) {
                popup.setPopupCallback(callback);
                popup.setAutoDismiss(autoDismiss);
            }
            return this;
        }

        public BasePopupView show() {
            if (custom == null) {
                HikerPopupHost.notImplemented("show（没有 asCustom 内容）");
                return null;
            }
            custom.setAutoDismiss(autoDismiss);
            custom.setPopupCallback(callback);
            custom.show();
            return custom;
        }

        /** 规则拿到的是这个 Builder（{@code bottomPop.dismiss()}），转发给真正的弹层。 */
        public void dismiss() {
            if (custom != null) custom.dismiss();
        }

        public BasePopupView asLoading(Object text, int type) {
            HikerPopupHost.notImplemented("asLoading");
            return unsupported();
        }

        public BasePopupView asCenterList(Object title, Object options, Object icons, int index,
                                          Object listener) {
            HikerPopupHost.notImplemented("asCenterList");
            return unsupported();
        }

        public BasePopupView asBottomList(Object title, Object options, Object icons, int index,
                                          Object listener) {
            HikerPopupHost.notImplemented("asBottomList");
            return unsupported();
        }

        public BasePopupView asAttachList(Object options, Object icons, Object listener) {
            HikerPopupHost.notImplemented("asAttachList");
            return unsupported();
        }

        /** 未实现的形态也给一个空壳，规则接着调 show()/dismiss() 不会 NPE。 */
        private BasePopupView unsupported() {
            BasePopupView popup = new BasePopupView(context);
            custom = popup;
            SpiderDebug.log(TAG, "规则弹层未实现，已忽略 builder=%s", "unsupported");
            return popup;
        }
    }
}
