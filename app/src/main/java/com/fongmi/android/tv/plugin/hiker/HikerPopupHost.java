package com.fongmi.android.tv.plugin.hiker;

import android.app.Activity;
import android.content.Context;
import android.text.TextUtils;
import android.view.View;

import com.fongmi.android.tv.App;
import com.fongmi.hiker.service.parser.JSEngine;
import com.github.catvod.crawler.SpiderDebug;

import java.util.ArrayList;
import java.util.List;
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
        // 同 runInline：参数里是 Java 视图对象时必须过 javaToJS，规则才能 view.getContext() 这类取属性
        runTask(() -> JSEngine.getInstance().callJsFunctionWithThis(fn, null, args));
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
        // 走 withThis：它会把参数里的 Java 对象（view、holder 之类）过一遍 javaToJS，
        // 否则规则闭包里 view.xxx / viewHolder.itemView 这种写法取不到属性
        return JSEngine.getInstance().callJsFunctionWithThis(fn, null, args);
    }

    /**
     * 规则 {@code new JavaAdapter(基类, {覆写…}, 构造参数…)} 的落地入口（由 {@code JSEngine} 反射调用）。
     *
     * <p>Android 上的 Rhino 不能运行时生成 Java 子类，所以「规则继承一个宿主类、覆写几个方法」只能由宿主接：
     * 这里按基类分派到宿主准备好的具体子类，把规则传来的覆写对象（proxy）挂上去，之后覆写方法都由宿主
     * 转回 proxy。规则代码一个字都不用改。
     *
     * <p>覆盖的基类（都是规则里真实出现过的写法）：
     * <ul>
     *   <li>{@code com.lxj.xpopup.core.BottomPopupView} 等弹层基类 → {@code HikerJsPopupView}；</li>
     *   <li>{@code com.example.hikerview.ui.home.view.BookmarkFolderAdapter}（规则里叫 IconAdapter）
     *       → {@code HikerJsBookmarkAdapter}，规则靠覆写 {@code onBindViewHolder} 给格子挂长按；</li>
     *   <li>{@code RecyclerView.Adapter} → {@code HikerJsAdapter}；</li>
     *   <li>{@code RecyclerView.ViewHolder} → {@code HikerJsViewHolder}。</li>
     * </ul>
     *
     * @param base     规则写的基类。注意 Rhino 把它转成 {@code Object} 参数时已经解包过，
     *                 拿到的是 {@code java.lang.Class}，不是 {@code NativeJavaClass}（早期按后者判断，
     *                 结果每次桥接都被判成「不是 Java 类」，日志实证：{@code 基类不是 Java 类 type=java.lang.Class}）
     * @param proxy    JS 侧承载覆写的对象
     * @param ctorArgs 规则跟在覆写对象后面的构造参数（JS 数组，可能为空）
     * @return 桥接实例；基类不在上面这张表里、缺参数、没有可用界面时返回 null（调用方按「不支持」抛错）
     */
    public static Object newJsBridge(Object base, Object proxy, Object ctorArgs) {
        Class<?> cls = asClass(base);
        if (cls == null) {
            SpiderDebug.log(TAG, "JavaAdapter 桥接跳过：基类不是 Java 类 type=%s",
                    base == null ? "null" : base.getClass().getName());
            return null;
        }
        if (!(proxy instanceof org.mozilla.javascript.Scriptable)) {
            SpiderDebug.log(TAG, "JavaAdapter 桥接跳过：覆写对象不是 JS 对象 base=%s", cls.getName());
            return null;
        }
        org.mozilla.javascript.Scriptable overrides = (org.mozilla.javascript.Scriptable) proxy;
        Object[] args = unpackArgs(ctorArgs);

        if (com.lxj.xpopup.core.BasePopupView.class.isAssignableFrom(cls)) {
            Activity activity = activity();
            if (activity == null) {
                SpiderDebug.log(TAG, "JavaAdapter 桥接跳过：没有可用界面 base=%s", cls.getName());
                return null;
            }
            SpiderDebug.log(TAG, "JavaAdapter 桥接：规则弹层改走宿主 JS 弹层 base=%s", cls.getName());
            return new com.lxj.xpopup.core.HikerJsPopupView(activity, overrides, cls);
        }
        if (com.example.hikerview.ui.home.view.BookmarkFolderAdapter.class.isAssignableFrom(cls)) {
            // 规则写法：new JavaAdapter(IconAdapter, {onBindViewHolder}, ctx, booksList, 点击函数, false)
            Context context = args.length > 0 && args[0] instanceof Context
                    ? (Context) args[0] : activity() != null ? activity() : App.get();
            List items = args.length > 1 && args[1] instanceof List ? (List) args[1] : new ArrayList<>();
            Object listener = args.length > 2 ? args[2] : null;
            boolean grid = args.length > 3 && args[3] instanceof Boolean && (Boolean) args[3];
            SpiderDebug.log(TAG, "JavaAdapter 桥接：图标列表适配器 base=%s 条目=%d 列数模式=%s",
                    cls.getName(), items.size(), grid);
            return new com.example.hikerview.ui.home.view.HikerJsBookmarkAdapter(
                    context, items, listener, grid, overrides);
        }
        if (androidx.recyclerview.widget.RecyclerView.ViewHolder.class.isAssignableFrom(cls)) {
            View itemView = args.length > 0 && args[0] instanceof View ? (View) args[0] : null;
            if (itemView == null) {
                SpiderDebug.log(TAG, "JavaAdapter 桥接跳过：ViewHolder 没有 itemView base=%s", cls.getName());
                return null;
            }
            return new com.fongmi.android.tv.plugin.hiker.HikerJsViewHolder(itemView, overrides);
        }
        if (androidx.recyclerview.widget.RecyclerView.Adapter.class.isAssignableFrom(cls)) {
            SpiderDebug.log(TAG, "JavaAdapter 桥接：列表适配器 base=%s", cls.getName());
            return new com.fongmi.android.tv.plugin.hiker.HikerJsAdapter(overrides);
        }
        // 其它基类（各种接口、Android 系统类）要的是「真子类」，宿主没有对应实现：
        // 如实返回 null，让规则侧拿到可读错误，绝不假装成功
        SpiderDebug.log(TAG, "JavaAdapter 桥接跳过：宿主没有这个基类的桥接实现 base=%s", cls.getName());
        return null;
    }

    /** Rhino 可能给 {@code NativeJavaClass}，也可能已解包成 {@code java.lang.Class}。 */
    private static Class<?> asClass(Object base) {
        if (base instanceof Class) return (Class<?>) base;
        if (base instanceof org.mozilla.javascript.NativeJavaClass) {
            return ((org.mozilla.javascript.NativeJavaClass) base).getClassObject();
        }
        if (base instanceof org.mozilla.javascript.Wrapper) {
            Object value = ((org.mozilla.javascript.Wrapper) base).unwrap();
            if (value instanceof Class) return (Class<?>) value;
            if (value instanceof org.mozilla.javascript.NativeJavaClass) {
                return ((org.mozilla.javascript.NativeJavaClass) value).getClassObject();
            }
        }
        return null;
    }

    /** 把规则传的构造参数（JS 数组）取成 Java 数组，Java 对象顺便解包。 */
    private static Object[] unpackArgs(Object ctorArgs) {
        if (!(ctorArgs instanceof org.mozilla.javascript.Scriptable)) return new Object[0];
        org.mozilla.javascript.Scriptable array = (org.mozilla.javascript.Scriptable) ctorArgs;
        Object lengthObj = org.mozilla.javascript.ScriptableObject.getProperty(array, "length");
        int length = lengthObj instanceof Number ? ((Number) lengthObj).intValue() : 0;
        Object[] args = new Object[Math.max(0, length)];
        for (int i = 0; i < args.length; i++) {
            // 必须用 int 索引取：JS 数组是 NativeArray，只认整数下标，用字符串 "0" 取会拿到 NOT_FOUND
            Object value = org.mozilla.javascript.ScriptableObject.getProperty(array, i);
            if (value == org.mozilla.javascript.Scriptable.NOT_FOUND
                    || value instanceof org.mozilla.javascript.Undefined) {
                value = null;
            } else if (value instanceof org.mozilla.javascript.NativeArray) {
                // 规则常把「图标列表」直接写成 JS 数组：宿主构造参数要的是 java.util.List，
                // NativeArray 过不了参数类型检查，这里转成 List（元素保持原样，JS 对象留给适配器读属性）
                value = toList((org.mozilla.javascript.NativeArray) value);
            } else if (value instanceof org.mozilla.javascript.Wrapper) {
                value = ((org.mozilla.javascript.Wrapper) value).unwrap();
            }
            args[i] = value;
        }
        return args;
    }

    /** JS 数组 → java.util.List，元素逐个解包（Java 对象取出真身，JS 对象原样保留）。 */
    private static List toList(org.mozilla.javascript.NativeArray array) {
        int length = (int) array.getLength();
        List<Object> list = new ArrayList<>(Math.max(0, length));
        for (int i = 0; i < length; i++) {
            Object value = org.mozilla.javascript.ScriptableObject.getProperty(array, i);
            if (value instanceof org.mozilla.javascript.Wrapper) {
                value = ((org.mozilla.javascript.Wrapper) value).unwrap();
            }
            list.add(value);
        }
        return list;
    }

    /** 未实现的弹层形态统一在这里报一句，避免规则侧一片静默。 */
    public static void notImplemented(String name) {
        SpiderDebug.log(TAG, "规则要的弹层宿主未实现：%s", TextUtils.isEmpty(name) ? "?" : name);
        App.post(() -> com.fongmi.android.tv.utils.Notify.show("该弹层宿主未实现：" + name));
    }
}
