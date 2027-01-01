package com.example.hikerview.ui.home.view;

import android.content.Context;

import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.hiker.service.parser.JSEngine;

import com.github.catvod.crawler.SpiderDebug;

import org.mozilla.javascript.Function;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;

import java.util.List;

/**
 * 规则 {@code new JavaAdapter(IconAdapter, { onBindViewHolder }, ctx, booksList, 点击函数, false)} 的宿主实现
 * （source set：{@code app/src/main}，电视端 + 手机端共用）。
 *
 * <p>规则要的不是「另一个适配器」，是**继承** {@link BookmarkFolderAdapter} 再覆写 {@code onBindViewHolder}：
 * 里面先 {@code this.super$onBindViewHolder(viewHolder, i)} 让基类把图标和名字绑上去，然后自己给格子挂长按
 * （{@code itemView.findViewById(R.id.item_bg).setOnLongClickListener(…)}，弹的是「改名/删除」那套管理菜单）。
 *
 * <p>Android 的 Rhino 生成不了子类，所以覆写由这里接住：基类照常绑数据，覆写交给 proxy。
 * 基类一个字不用改——规则读的 {@code TitleHolder}、{@code setSelectedIndex}、点击回调都在基类上。
 */
public class HikerJsBookmarkAdapter extends BookmarkFolderAdapter {

    private static final String TAG = "hiker";

    /** 规则传进来的覆写对象（JS proxy）。 */
    private final Scriptable proxy;

    /**
     * 最近一次由 JS 覆写成功走完基类绑定的位置。
     *
     * <p>规则覆写里第一步就是 {@code this.super$onBindViewHolder(holder, i)}，后面才是自己那段长按逻辑。
     * 后段抛错时宿主不能整格留白，要补一次基类绑定；但如果基类绑定已经由规则调过，就不能再绑第二遍。
     */
    private int lastSuperPosition = -1;

    public HikerJsBookmarkAdapter(Context context, List items, Object listener, boolean grid,
                                  Scriptable proxy) {
        super(context, items, listener, grid);
        this.proxy = proxy;
    }

    @Override
    public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
        Object override = property("onBindViewHolder");
        if (!(override instanceof Function)) {
            // 规则没覆写（或覆写不是函数）：退回基类绑定，不能因为规则写法怪就让格子空着
            SpiderDebug.log(TAG, "图标适配器没有覆写 onBindViewHolder，走基类绑定 position=%d", position);
            super.onBindViewHolder(holder, position);
            return;
        }
        lastSuperPosition = -1;
        try {
            JSEngine.getInstance().callJsFunctionWithThis(override, proxy, new Object[]{holder, position});
        } catch (Throwable e) {
            // 覆写里的异常不能把列表绑定整条打断（最常见的是它给格子挂长按监听时失败）
            SpiderDebug.log(TAG, "图标适配器覆写 onBindViewHolder 失败 position=%d err=%s",
                    position, String.valueOf(e));
        }
        if (property("super$onBindViewHolder") instanceof Function && lastSuperPosition != position) {
            // 规则本来就打算靠 super$ 让宿主绑图标/名字，只是之前那段抛错没走到：这里补齐，
            // 保证格子照常显示，最多少了它的长按；规则自己全画（没有 super$）时绝不插手
            super.onBindViewHolder(holder, position);
        }
    }

    /**
     * 给规则里的 {@code this.super$onBindViewHolder(viewHolder, i)}：调基类同一实现
     * （规则用它让宿主把图标/名字/选中态绑上去，自己的覆写只补长按）。
     */
    public void superOnBindViewHolder(RecyclerView.ViewHolder holder, int position) {
        super.onBindViewHolder(holder, position);
        lastSuperPosition = position;
    }

    /** 供规则读列表长度（部分规则会 {@code iconAdapter.getItemCount()} 做判断）。 */
    public int superGetItemCount() {
        return super.getItemCount();
    }

    private Object property(String name) {
        if (proxy == null) return null;
        try {
            return ScriptableObject.getProperty(proxy, name);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "图标适配器取覆写方法失败 name=%s err=%s", name, String.valueOf(e));
            return null;
        }
    }
}
