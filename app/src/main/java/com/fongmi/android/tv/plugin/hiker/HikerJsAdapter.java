package com.fongmi.android.tv.plugin.hiker;

import android.view.ViewGroup;

import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.hiker.service.parser.JSEngine;

import com.github.catvod.crawler.SpiderDebug;

import org.mozilla.javascript.Function;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;

/**
 * 规则 {@code new JavaAdapter(RecyclerView.Adapter, { getItemCount, onCreateViewHolder, onBindViewHolder })}
 * 的宿主实现（source set：{@code app/src/main}，电视端 + 手机端共用）。
 *
 * <p>规则场景是「自己用代码拼一套 View（比如首页轮播、分类格），再包成一个 Adapter 交给 RecyclerView」，
 * 抽象方法全部在规则自己的覆写里。宿主这边只做转发：三个抽象方法原样问 proxy，返回值按 Java 类型收口。
 */
public class HikerJsAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    private static final String TAG = "hiker";

    private final Scriptable proxy;

    /**
     * 缓存条目数。
     *
     * <p>{@code getItemCount} 会被 RecyclerView 在布局阶段反复问（滚动时每帧多次），每次都穿进 Rhino
     * 代价太大，也把 UI 线程频繁带进 JS 上下文。数量本身只在规则改数据后变，所以缓存到
     * {@code notifyDataSetChanged} 为止——规则改完列表都会调它。
     */
    private int cachedCount = -1;

    public HikerJsAdapter(Scriptable proxy) {
        this.proxy = proxy;
    }

    @Override
    public int getItemCount() {
        if (cachedCount >= 0) return cachedCount;
        Object value = call("getItemCount", new Object[0]);
        if (!(value instanceof Number)) {
            // 规则没给数量时按空列表处理，不能让 RecyclerView 拿到脏值
            SpiderDebug.log(TAG, "规则适配器 getItemCount 返回非法值 value=%s", String.valueOf(value));
            cachedCount = 0;
            return 0;
        }
        cachedCount = ((Number) value).intValue();
        return cachedCount > 0 ? cachedCount : 0;
    }

    @Override
    public void notifyDataSetChanged() {
        // 规则改完数据一定走这里：清掉缓存，下次问再回 JS 取
        cachedCount = -1;
        super.notifyDataSetChanged();
    }

    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
        Object value = call("onCreateViewHolder", new Object[]{parent, viewType});
        if (value instanceof RecyclerView.ViewHolder) return (RecyclerView.ViewHolder) value;
        // 返回 null 会让 RecyclerView 直接抛「Cannot create ViewHolder」崩掉界面；
        // 这里给一个空白格兜住，错误已经落日志
        SpiderDebug.log(TAG, "规则适配器 onCreateViewHolder 没有返回 ViewHolder value=%s，改用空白格",
                String.valueOf(value));
        return new HikerJsViewHolder(new android.view.View(parent == null ? null : parent.getContext()), null);
    }

    @Override
    public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
        call("onBindViewHolder", new Object[]{holder, position});
    }

    @Override
    public int getItemViewType(int position) {
        Object value = call("getItemViewType", new Object[]{position});
        return value instanceof Number ? ((Number) value).intValue() : 0;
    }

    private Object call(String name, Object[] args) {
        Object fn = property(name);
        // onCreateViewHolder / onBindViewHolder / getItemViewType 在规则里可能没覆写（只有 getItemCount 必写），
        // 缺失是正常情况，不报错也不刷日志
        if (!(fn instanceof Function)) return null;
        try {
            return JSEngine.getInstance().callJsFunctionWithThis(fn, proxy, args);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "规则适配器 %s 执行失败 err=%s", name, String.valueOf(e));
            return null;
        }
    }

    private Object property(String name) {
        if (proxy == null) return null;
        try {
            return ScriptableObject.getProperty(proxy, name);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "规则适配器取方法失败 name=%s err=%s", name, String.valueOf(e));
            return null;
        }
    }
}
