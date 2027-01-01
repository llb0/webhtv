package com.lxj.xpopup.core;

import android.content.Context;
import android.graphics.Color;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.hiker.service.parser.JSEngine;

import com.github.catvod.crawler.SpiderDebug;

import org.mozilla.javascript.Function;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;

/**
 * 规则用 {@code new JavaAdapter(com.lxj.xpopup.core.BottomPopupView, { getImplLayoutId, onCreate, … })}
 * 自己画出来的底部弹层，落到宿主上的桥（source set：{@code app/src/main}，电视端 + 手机端共用）。
 *
 * <p>Android 上的 Rhino 没有 dexmaker，<b>不能</b>在运行时生成 Java 子类（{@code JavaAdapter} 一调就抛
 * {@code can't load this type of class file}）。而规则这条用法不是「继承一下补个长按」，是整块 UI：
 * 它覆写 {@code getImplLayoutId} 指定布局、在 {@code onCreate} 里 {@code findViewById} 找控件、挂 adapter、
 * 设点击，覆写里还会调 {@code this.super$onCreate()}。丢掉覆写就没有界面，所以只能由宿主给一个**真能被覆写**的壳。
 *
 * <p>做法：JS 侧（{@code JSEngine} 的 JavaAdapter 兼容层）把规则传的覆写对象原样留在一个纯 JS 对象
 * （下称 proxy）上，再让本类持有 proxy。生命周期和方法都转回 proxy：
 * <ul>
 *   <li>{@code findViewById(id)} → 宿主容器里的控件；规则用的 {@code com.example.hikerview.R.id.*}
 *       已经映射到宿主的控件 id（见那个兼容壳），所以它找到的是宿主真控件；</li>
 *   <li>{@code onCreate()} → 在内容视图建好、{@code show()} 之前，UI 线程同步回调（本体同一时机）；</li>
 *   <li>{@code this.super$onCreate()} → {@link #superOnCreate()}，落到父类同一时机；</li>
 *   <li>规则在覆写里给 {@code this} 加字段（{@code this.titleView = …}）—— proxy 是 JS 对象，随便加。</li>
 * </ul>
 *
 * <p>规则指定的布局 id 宿主这边一律不用：{@code com.example.hikerview.R.layout.*} 是本体那套 xml，
 * 宿主没有，兼容壳里给的是 0。宿主用自己画的「标题 + 列表 + 按钮」容器，控件 id 与本体同值，
 * 规则的 {@code findViewById} 照样命中。
 */
public class HikerJsPopupView extends BottomPopupView {

    private static final String TAG = "hiker";

    /** 规则传进来的覆写对象（JS 侧 proxy）。 */
    private final Scriptable proxy;
    /** 规则当初 {@code new JavaAdapter(base, …)} 写的基类，只用于日志与排查。 */
    private final Class<?> base;
    private TextView titleView;
    private RecyclerView recycler;
    private TextView actionView;

    public HikerJsPopupView(Context context, Scriptable proxy, Class<?> base) {
        super(context);
        this.proxy = proxy;
        this.base = base;
    }

    /** 供规则里的 {@code this.super$getPopupHeight()}：退回父类按屏幕比例算的高度。 */
    public int getPopupHeightBase() {
        return super.getPopupHeight();
    }

    /**
     * 告诉 JS 侧的 JavaAdapter 兼容层：桥接结果是「弹层」，请把 JS proxy 交给规则而不是本对象。
     *
     * <p>规则拿弹层的返回值当 {@code this} 用（{@code popup.titleView = …}、{@code popup.show()}），
     * 只有 proxy 能随便加字段；宿主这边只持有 proxy、靠它转回调，两边不会错位。
     * Adapter / ViewHolder 那几种反过来，必须给真 Java 对象（要交给 setAdapter、要调 setSelectedIndex）。
     */
    public boolean bridgeAsJsProxy() {
        return true;
    }

    /** 供规则里的 {@code this.super$onCreate()}：本体语义就是父类同一时机的实现。 */
    public void superOnCreate() {
        super.onContentReady();
    }

    @Override
    protected View buildContent(Context ui) {
        LinearLayout root = new LinearLayout(ui);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(com.fongmi.android.tv.R.drawable.shape_dialog_glass_panel);
        int pad = com.example.hikerview.utils.DisplayUtil.dpToPx(ui, 12);
        root.setPadding(pad, pad, pad, pad);

        titleView = new TextView(ui);
        // 规则用 R.id.title / R.id.ad_list_title_text 找它，两个常量在兼容壳里都指着这个 id
        titleView.setId(com.fongmi.android.tv.R.id.hiker_popup_title);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        titleView.setGravity(Gravity.CENTER);
        titleView.setPadding(0, pad, 0, pad);
        root.addView(titleView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        recycler = new RecyclerView(ui);
        // 规则用 R.id.recyclerView / R.id.ad_list_recycler_view 找它
        recycler.setId(com.fongmi.android.tv.R.id.hiker_popup_recycler);
        recycler.setClipToPadding(false);
        recycler.setLayoutManager(new GridLayoutManager(ui, 1));
        root.addView(recycler, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                contentHeight()));

        actionView = new TextView(ui);
        // 规则用 R.id.ad_list_add 找它（本体那套「更新日志」布局里的确认按钮）
        actionView.setId(com.fongmi.android.tv.R.id.hiker_popup_action);
        actionView.setText("关闭");
        actionView.setTextColor(Color.WHITE);
        actionView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        actionView.setGravity(Gravity.CENTER);
        actionView.setPadding(0, pad, 0, pad);
        actionView.setOnClickListener(v -> dismiss());
        root.addView(actionView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return root;
    }

    @Override
    protected void onContentReady() {
        // 本体在「视图建好、还没 show」时回调 onCreate：规则的 adapter、标题、按钮点击全挂在这一步，
        // 晚于 dialog.show() 就会先闪一个空弹层。所以这里必须同步调（runInline 的语义）。
        if (!(property("onCreate") instanceof Function)) {
            SpiderDebug.log(TAG, "规则弹层没有覆写 onCreate，只显示宿主默认容器 base=%s",
                    base == null ? "?" : base.getName());
            return;
        }
        try {
            JSEngine.getInstance().callJsFunctionWithThis(property("onCreate"), proxy, new Object[]{proxy});
        } catch (Throwable e) {
            // 规则覆写里抛错不能崩界面：弹层已经建好了，记下来按「只显示宿主容器」继续
            SpiderDebug.log(TAG, "规则弹层 onCreate 失败 base=%s err=%s",
                    base == null ? "?" : base.getName(), String.valueOf(e));
        }
    }

    /**
     * 列表区高度：规则覆写了 {@code getPopupHeight} 就按它的值（它在里面常按传入的 height 比例算），
     * 没覆写或算不出来就用父类默认比例。覆写里调 {@code this.super$getPopupHeight()} 不会递归：
     * 那条走 {@link #getPopupHeightBase()}，直接读父类。
     */
    private int contentHeight() {
        Object fn = property("getPopupHeight");
        if (!(fn instanceof Function)) return super.getPopupHeight();
        Object value = JSEngine.getInstance().callJsFunctionWithThis(fn, proxy, new Object[0]);
        if (value instanceof Number) {
            int height = ((Number) value).intValue();
            // 只接受「屏幕高度以内、不是负数」的值：规则算错时不能把弹层撑出屏幕
            if (height > 0 && height <= super.getPopupHeight() * 3) return height;
            SpiderDebug.log(TAG, "规则弹层的 getPopupHeight 值异常，改用默认高度 value=%s", height);
        }
        return super.getPopupHeight();
    }

    private Object property(String name) {
        if (proxy == null) return null;
        try {
            return ScriptableObject.getProperty(proxy, name);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "规则弹层取覆写方法失败 name=%s err=%s", name, String.valueOf(e));
            return null;
        }
    }
}
