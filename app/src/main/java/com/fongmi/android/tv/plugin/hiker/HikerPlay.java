package com.fongmi.android.tv.plugin.hiker;

import com.fongmi.hiker.compat.HikerHost;
import com.github.catvod.crawler.SpiderDebug;

import java.lang.ref.WeakReference;
import java.util.Map;

/**
 * 海阔规则的播放桥（main 源集，双端共用）。
 *
 * <p>手册 {@code refreshVideoUrl(url, reset)}：规则算出新地址后要求「换掉当前这一集的地址继续播」。
 * 宿主没有「一边解一边换流」的热替换入口，但有「换 Result 但保留播放位置」的既有链路
 * （播放页换线路/换内核走的就是它），所以这里把规则请求转给当前正在播放的页面，
 * 由 {@code VideoActivity}（手机端/电视端各一份）落到那条链路上。
 *
 * <p>用弱引用持有，播放页销毁后桥自然失效，不会把已结束的会话拖住。
 */
public final class HikerPlay implements HikerHost.PlayBridge {

    private static final String TAG = "hiker";

    /** 播放页实现：把当前这一集换成新地址继续播；返回 false 表示当前无法接管。 */
    public interface Refresher {
        boolean refreshPlayUrl(String url, Map<String, String> headers, boolean reset);
    }

    private static volatile WeakReference<Refresher> current;

    public static void install() {
        HikerHost.setPlayBridge(new HikerPlay());
    }

    /** 播放页起播后挂上自己（后挂的覆盖先挂的：只有一个前台播放页）。 */
    public static void attach(Refresher refresher) {
        current = refresher == null ? null : new WeakReference<>(refresher);
    }

    public static void detach(Refresher refresher) {
        Refresher active = active();
        if (active != null && active == refresher) current = null;
    }

    private static Refresher active() {
        WeakReference<Refresher> reference = current;
        return reference == null ? null : reference.get();
    }

    @Override
    public boolean refresh(String url, Map<String, String> headers, boolean reset) {
        Refresher refresher = active();
        if (refresher == null) {
            SpiderDebug.log(TAG, "refreshVideoUrl 当前没有正在播放的页面，已忽略 url=%s", url);
            return false;
        }
        return refresher.refreshPlayUrl(url, headers, reset);
    }
}
