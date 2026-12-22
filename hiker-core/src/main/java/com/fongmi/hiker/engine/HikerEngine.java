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

    /** 取页面源码；UA 由规则给（hiker 的 ua 字段是 pc/mobile 枚举，阶段1 原样当 UA 用）。 */
    public static String fetch(ArticleListRule rule, String url) {
        Map<String, Object> op = new HashMap<>();
        if (StringUtil.isNotEmpty(rule.getUa())) {
            Map<String, String> headers = new HashMap<>();
            headers.put("User-Agent", rule.getUa());
            op.put("headers", headers);
        }
        return HttpHelper.fetch(url, op, null, (path, toHex) -> false);
    }
}
