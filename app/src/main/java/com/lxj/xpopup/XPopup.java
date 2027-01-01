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

        /**
         * 规则把「自己画的弹层」交给 Builder。
         *
         * <p>参数必须是 {@code Object}：规则用 {@code new JavaAdapter(BottomPopupView, {…})} 建弹层时，
         * 宿主给回的是一个承载覆写的 JS 对象（见 {@code HikerJsPopupView}），它不是 {@code BasePopupView}，
         * 写成 {@code asCustom(BasePopupView)} 会在这里抛类型转换错误。真弹层挂在它的 {@code __hostPopup} 上。
         */
        public Builder asCustom(Object popup) {
            BasePopupView target = popup instanceof BasePopupView
                    ? (BasePopupView) popup : hostPopupOf(popup);
            if (target == null) {
                HikerPopupHost.notImplemented("asCustom（传入的对象既不是弹层也没有 __hostPopup）");
                return this;
            }
            this.custom = target;
            target.setPopupCallback(callback);
            target.setAutoDismiss(autoDismiss);
            return this;
        }

        /** 从 JS 对象取它挂着的宿主弹层；普通 Java 对象直接原样判断。 */
        private static BasePopupView hostPopupOf(Object popup) {
            Object value = popup;
            if (value instanceof org.mozilla.javascript.Wrapper) {
                value = ((org.mozilla.javascript.Wrapper) value).unwrap();
            }
            if (value instanceof BasePopupView) return (BasePopupView) value;
            if (!(value instanceof org.mozilla.javascript.Scriptable)) return null;
            try {
                Object host = org.mozilla.javascript.ScriptableObject.getProperty(
                        (org.mozilla.javascript.Scriptable) value, "__hostPopup");
                if (host instanceof org.mozilla.javascript.Wrapper) {
                    host = ((org.mozilla.javascript.Wrapper) host).unwrap();
                }
                return host instanceof BasePopupView ? (BasePopupView) host : null;
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "规则弹层取 __hostPopup 失败 err=%s", String.valueOf(e));
                return null;
            }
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
