package com.fongmi.hiker.engine;

import android.content.Context;
import android.text.TextUtils;

import com.fongmi.hiker.compat.HikerEnv;
import com.fongmi.hiker.compat.HikerLog;
import com.fongmi.hiker.service.parser.HomeParser;
import com.fongmi.hiker.service.parser.HttpHelper;
import com.fongmi.hiker.service.parser.JsEngineBridge;
import com.fongmi.hiker.ui.base.BaseCallback;
import com.fongmi.hiker.ui.home.model.ArticleList;
import com.fongmi.hiker.ui.home.model.ArticleListRule;
import com.fongmi.hiker.utils.StringUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 宿主入口：把一条海阔小程序规则跑成一次结果。
 *
 * <p>阶段1 只接「首页/分类列表」：取页面 → 规则解析（DOM 走 HomeParser，js: 走 JSEngine.parseHome）→ 条目列表。
 * 详情、搜索、播放按同一套方式在阶段2扩展。
 */
public final class HikerEngine {

    private static final long TIMEOUT_SECONDS = 20;

    private HikerEngine() {
    }

    public static void init(Context context) {
        HikerEnv.init(context);
    }

    public static List<ArticleList> home(ArticleListRule rule, String url) {
        List<ArticleList> empty = new ArrayList<>();
        if (rule == null) return empty;
        String target = StringUtil.isNotEmpty(url) ? url : rule.getUrl();
        if (TextUtils.isEmpty(target)) return empty;
        String html = fetch(rule, target);
        if (TextUtils.isEmpty(html)) return empty;

        String findRule = rule.getFind_rule();
        HikerLog.d("home start id=%s jsRule=%s htmlLen=%d", rule.getTitle(), StringUtil.isEmpty(findRule) ? "" : findRule.substring(0, Math.min(24, findRule.length())), html.length());
        if (StringUtil.isNotEmpty(findRule) && findRule.startsWith("js:")) {
            final CountDownLatch latch = new CountDownLatch(1);
            final List<ArticleList> holder = new ArrayList<>();
            JsEngineBridge.parseHomeCallBack(target, rule.getCol_type(), rule, findRule, html, true, new BaseCallback<ArticleList>() {
                @Override
                public void bindArrayToView(String action, List<ArticleList> data) {
                    if (data != null) holder.addAll(data);
                    latch.countDown();
                }

                @Override
                public void bindObjectToView(String action, Object data) {
                    // onUpdate 单条刷新，首页链路不需要
                }

                @Override
                public void error(String title, String msg, String code, Exception e) {
                    HikerLog.e("首页解析失败 %s：%s %s", title, msg, code);
                    latch.countDown();
                }
            });
            try {
                latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return holder;
        }

        final CountDownLatch latch = new CountDownLatch(1);
        final List<ArticleList> holder = new ArrayList<>();
        HomeParser.findList(target, rule, findRule, html, true, new BaseCallback<ArticleList>() {
            @Override
            public void bindArrayToView(String action, List<ArticleList> data) {
                if (data != null) holder.addAll(data);
                latch.countDown();
            }

            @Override
            public void bindObjectToView(String action, Object data) {
            }

            @Override
            public void error(String title, String msg, String code, Exception e) {
                HikerLog.e("首页解析失败 %s：%s %s", title, msg, code);
                latch.countDown();
            }
        });
        try {
            latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return holder;
    }

    /**
     * 取页面源码。hiker 的 ua 字段是枚举（pc / mobile / auto），不是真 UA 串，
     * 这里按 {@link com.fongmi.hiker.constants.UAEnum} 换成正真的 UA，auto 不带头。
     */
    public static String fetch(ArticleListRule rule, String url) {
        Map<String, Object> op = new HashMap<>();
        String ua = com.fongmi.hiker.constants.UAEnum.getByCode(rule.getUa()).getContent();
        if (StringUtil.isNotEmpty(ua)) {
            Map<String, String> headers = new HashMap<>();
            headers.put("User-Agent", ua);
            op.put("headers", headers);
        }
        long start = System.currentTimeMillis();
        HikerLog.d("fetch start url=%s ua=%s", url, StringUtil.isEmpty(ua) ? "auto" : rule.getUa());
        String html = HttpHelper.fetch(url, op, null, (path, toHex) -> false);
        HikerLog.d("fetch done url=%s len=%d cost=%dms", url, html == null ? 0 : html.length(), System.currentTimeMillis() - start);
        return html;
    }
}
