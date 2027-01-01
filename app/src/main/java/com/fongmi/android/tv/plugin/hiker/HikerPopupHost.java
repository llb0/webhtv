package com.fongmi.android.tv.plugin.hiker;

import android.app.Activity;
import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.hiker.service.parser.JSEngine;
import com.github.catvod.crawler.SpiderDebug;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 规则弹窗（海阔本体 {@code hikerPop} 那一套）落到宿主上的公共壳。
 *
 * <p>为什么需要这一层：本体弹窗把 JS **闭包**交给界面对象（{@code click(items, i, manage)}、
 * {@code dismissWith(func)}），用户点完界面回头调它。宿主这边有三个和本体不同的前提，
 * 必须在这里统一处理，界面类（{@code com.lxj.xpopup} / {@code com.example.hikerview}）只管画控件：
 *
 * <ol>
 *   <li><b>线程</b>：点击回调跑在 UI 线程，闭包里可能发网络请求（规则侧的 {@code $.require}、
 *       {@code fetch}），所以回调用一条独立的工作线程，不占用也不阻塞 UI；</li>
 *   <li><b>刷新</b>：闭包典型结尾是 {@code putMyVar(...) + refreshPage(false)}。正常点击链路里
 *       「重算本页」是靠 {@link JSEngine#refreshPageCount()} 的差值被点击分发那一层发现的，
 *       而弹窗回调不在那条链路上 —— 差值没人看，界面就不会变（用户看到「切了站点但页面没动」）。
 *       这里自己取差值，变了就让海阔视图按 {@code refresh} 重拉这一页；</li>
 *   <li><b>没有界面</b>：Activity 可能已经销毁，全部按「日志 + 忽略」处理，绝不抛到 UI 线程。</li>
 * </ol>
 *
 * <p>source set：{@code app/src/main}（电视端 + 手机端共用）。
 */
public final class HikerPopupHost {

    private static final String TAG = "hiker";

    /** 规则弹窗回调专用线程：单线程即可，弹窗点击本来就是串行的。 */
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "hiker-popup");
        thread.setDaemon(true);
        return thread;
    });

    private HikerPopupHost() {
    }

    public static Activity activity() {
        Activity activity = App.activity();
        if (activity == null) activity = App.anyActivity();
        return activity;
    }

    /**
     * 执行规则交出来的 JS 闭包，并按需要重算当前海阔页。
     *
     * @param fn   规则传进来的 function（Rhino 侧是 {@code org.mozilla.javascript.Function}）
     * @param args 调用参数，允许 null
     */
    public static void runCallback(Object fn, Object[] args) {
        if (fn == null) return;
        runTask(() -> JSEngine.getInstance().callJsFunction(fn, args));
    }

    /** 弹层里的任何一次用户操作都在这里落地：工作线程 + 「要不要重算本页」的判定。 */
    public static void runTask(Runnable task) {
        if (task == null) return;
        WORKER.execute(() -> {
            JSEngine engine = JSEngine.getInstance();
            int before = engine.refreshPageCount();
            try {
                task.run();
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "规则弹窗回调失败 err=%s", String.valueOf(e));
            }
            if (engine.refreshPageCount() == before) return;
            HikerViewPanel panel = HikerViewPanel.current();
            if (panel == null) {
                SpiderDebug.log(TAG, "弹窗回调要求重算本页，但没有打开的海阔视图，已忽略");
                return;
            }
            SpiderDebug.log(TAG, "弹窗回调要求重算本页，让海阔视图按 refresh 重拉这一页");
            panel.reloadFromPopup();
        });
    }

    /**
     * 在**调用方线程同步**执行规则闭包。
     *
     * <p>只给「弹层建视图」这类必须落在 UI 线程的回调用（本体的 onCreate 回调：规则在里面
     * {@code recyclerView.setAdapter(...)}，必须和视图同一线程）。业务回调一律走
     * {@link #runCallback}，那里才有刷新判定与工作线程。
     */
    public static Object runInline(Object fn, Object[] args) {
        return JSEngine.getInstance().callJsFunction(fn, args);
    }

    /**
     * 规则 {@code new JavaAdapter(<XPopup 弹层基类>, {…})} 的落地入口（由 {@code JSEngine} 反射调用）。
     *
     * <p>Android 上的 Rhino 不能运行时生成 Java 子类，所以规则「覆写父类画一块 UI」这件事只能由宿主接：
     * 这里把规则传的覆写对象（proxy）交给 {@code com.lxj.xpopup.core.HikerJsPopupView}，
     * 之后 {@code getImplLayoutId}/{@code onCreate}/{@code super$onCreate} 都由它转回 proxy，规则代码不用改。
     *
     * @param base  规则写的基类（Rhino 的 {@code NativeJavaClass}）
     * @param proxy JS 侧那个承载覆写的对象
     * @return 桥接弹层；不是宿主认识的 XPopup 弹层基类、或没有可用界面时返回 null（调用方按「不支持」抛错）
     */
    public static Object newJsPopup(Object base, Object proxy) {
        if (!(base instanceof org.mozilla.javascript.NativeJavaClass)) {
            SpiderDebug.log(TAG, "JavaAdapter 桥接跳过：基类不是 Java 类 type=%s",
                    base == null ? "null" : base.getClass().getName());
            return null;
        }
        Class<?> cls = ((org.mozilla.javascript.NativeJavaClass) base).getClassObject();
        if (!com.lxj.xpopup.core.BasePopupView.class.isAssignableFrom(cls)) {
            // 只桥接宿主自己那套弹层壳。其它基类（RecyclerView.Adapter / ViewHolder / 各种接口）
            // 需要的是「真子类」，宿主没有对应实现，如实返回 null 让规则侧拿到明确错误。
            SpiderDebug.log(TAG, "JavaAdapter 桥接跳过：基类不在宿主弹层兼容层里 base=%s", cls.getName());
            return null;
        }
        if (!(proxy instanceof org.mozilla.javascript.Scriptable)) {
            SpiderDebug.log(TAG, "JavaAdapter 桥接跳过：覆写对象不是 JS 对象 base=%s", cls.getName());
            return null;
        }
        Activity activity = activity();
        if (activity == null) {
            SpiderDebug.log(TAG, "JavaAdapter 桥接跳过：没有可用界面 base=%s", cls.getName());
            return null;
        }
        SpiderDebug.log(TAG, "JavaAdapter 桥接：规则弹层改走宿主 JS 弹层 base=%s", cls.getName());
        return new com.lxj.xpopup.core.HikerJsPopupView(activity, (org.mozilla.javascript.Scriptable) proxy, cls);
    }

    /** 未实现的弹层形态统一在这里报一句，避免规则侧一片静默。 */
    public static void notImplemented(String name) {
        SpiderDebug.log(TAG, "规则要的弹层宿主未实现：%s", TextUtils.isEmpty(name) ? "?" : name);
        App.post(() -> com.fongmi.android.tv.utils.Notify.show("该弹层宿主未实现：" + name));
    }
}
