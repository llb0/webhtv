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

    private HikerViewEntry() {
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
            activity.startActivity(intent);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "hikerView 打开失败 key=%s err=%s", siteKey, e.toString());
        }
    }
}
