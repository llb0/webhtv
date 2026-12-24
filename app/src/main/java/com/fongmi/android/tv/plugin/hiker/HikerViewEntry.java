package com.fongmi.android.tv.plugin.hiker;

import android.app.Activity;
import android.content.Intent;
import android.text.TextUtils;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.setting.SiteViewSetting;
import com.github.catvod.crawler.SpiderDebug;

/**
 * 「海阔视图」的唯一入口判断：哪些源能进、当前配的是不是它、怎么进。
 *
 * <p>两端（手机首页、电视点播页）都只调这里，判据只有一份：
 * <ol>
 *   <li>这个源的 api 必须是 hiker 规则（{@link HikerSpider#matches(String)}）；</li>
 *   <li>这个源在「视图设置 · 源默认」里选的是 {@link SiteViewSetting#HIKER}。</li>
 * </ol>
 * 两个条件缺一个就走原生列表——用户改选竖图/横图/方图/自定义之后，
 * 第二个条件自然不成立，等于自动切回原生，不需要另外记状态。
 */
public final class HikerViewEntry {

    private static final String TAG = "hiker";

    /**
     * 当前活着的海阔视图实例，按源记。
     *
     * <p>同一个源同时开两份是「切到海阔视图弹两个首页、要按两次返回才退得出去」的根子：
     * 首页自动进一次（{@code VodFragment.showHikerEntry}）、视图设置里选这一档又开一次
     * （{@code SiteViewDialog}），两条路互相不知道对方开过，清单里的 singleTop 也只挡
     * 「栈顶就是它」的重复，挡不住前后脚两次 startActivity。所以这里做唯一收口：
     * 同一源已经有活着的实例就只把它提到前台，不再新建。
     */
    private static final java.util.Map<String, java.lang.ref.WeakReference<HikerViewActivity>> ALIVE =
            new java.util.WeakHashMap<>();

    private HikerViewEntry() {
    }

    /** 由 {@link HikerViewActivity#onCreate} 登记；实例销毁时注销。 */
    static void register(String siteKey, HikerViewActivity activity) {
        if (TextUtils.isEmpty(siteKey) || activity == null) return;
        synchronized (ALIVE) {
            ALIVE.put(siteKey, new java.lang.ref.WeakReference<>(activity));
        }
    }

    static void unregister(String siteKey, HikerViewActivity activity) {
        if (TextUtils.isEmpty(siteKey) || activity == null) return;
        synchronized (ALIVE) {
            java.lang.ref.WeakReference<HikerViewActivity> ref = ALIVE.get(siteKey);
            if (ref != null && ref.get() == activity) ALIVE.remove(siteKey);
        }
    }

    /** 这个源现在有没有活着的海阔视图。 */
    private static HikerViewActivity aliveOf(String siteKey) {
        synchronized (ALIVE) {
            java.lang.ref.WeakReference<HikerViewActivity> ref = ALIVE.get(siteKey);
            if (ref == null) return null;
            HikerViewActivity activity = ref.get();
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
                ALIVE.remove(siteKey);
                return null;
            }
            return activity;
        }
    }

    public static boolean isHikerSite(String siteKey) {
        if (TextUtils.isEmpty(siteKey)) return false;
        Site site = VodConfig.get().getSite(siteKey);
        return site != null && HikerSpider.matches(site.getApi());
    }

    /** 这个源现在该不该由海阔页面渲染。 */
    public static boolean enabled(String siteKey) {
        return SiteViewSetting.isHiker(siteKey) && isHikerSite(siteKey);
    }

    /** 打开海阔视图；调用方自己保证 {@link #enabled(String)} 为真。 */
    public static void open(Activity activity, String siteKey) {
        if (activity == null || TextUtils.isEmpty(siteKey)) return;
        Site site = VodConfig.get().getSite(siteKey);
        if (site == null) return;
        try {
            Intent intent = new Intent(activity, HikerViewActivity.class);
            intent.putExtra(HikerViewActivity.EXTRA_KEY, siteKey);
            intent.putExtra(HikerViewActivity.EXTRA_API, site.getApi());
            intent.putExtra(HikerViewActivity.EXTRA_NAME, site.getName());
            // 已经有这个源的海阔视图：只把它提到前台，绝不再压一份新的。
            if (aliveOf(siteKey) != null) {
                SpiderDebug.log(TAG, "hikerView 已有同源实例，改为提到前台 site=%s", siteKey);
                intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                activity.startActivity(intent);
                return;
            }
            activity.startActivity(intent);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "hikerView 打开失败 key=%s err=%s", siteKey, e.toString());
        }
    }
}
