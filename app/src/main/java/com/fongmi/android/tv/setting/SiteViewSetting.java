package com.fongmi.android.tv.setting;

import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Style;
import com.github.catvod.utils.Prefers;
import com.google.gson.reflect.TypeToken;

import java.lang.reflect.Type;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 按源的海报形态（「视图设置」）。
 *
 * <p>只覆盖列表卡片的宽高比，不动列表类型：列表型（文件夹）与圆形条目原样保留。
 * 随源是默认值，也是"没有设置"本身——选回随源会把该源的记录直接删掉，
 * 因此被删掉的源不会在本地留下孤儿配置。
 */
public final class SiteViewSetting {

    public static final int FOLLOW_SOURCE = 0;
    public static final int PORTRAIT = 1;
    public static final int LANDSCAPE = 2;
    public static final int SQUARE = 3;

    /** 竖图就是源默认的海报比例；横图与方图沿用 CMS 里约定的比例。 */
    private static final float PORTRAIT_RATIO = Style.rect().getRatio();
    private static final float LANDSCAPE_RATIO = 1.33f;
    private static final float SQUARE_RATIO = 1f;

    private static final String KEY = "site_view_choice";
    private static final Type MAP_TYPE = new TypeToken<LinkedHashMap<String, Integer>>() {
    }.getType();

    private SiteViewSetting() {
    }

    public static int get(@Nullable String siteKey) {
        if (TextUtils.isEmpty(siteKey)) return FOLLOW_SOURCE;
        Integer value = read().get(siteKey);
        return value == null ? FOLLOW_SOURCE : normalize(value);
    }

    public static void put(@Nullable String siteKey, int choice) {
        if (TextUtils.isEmpty(siteKey)) return;
        LinkedHashMap<String, Integer> values = read();
        if (normalize(choice) == FOLLOW_SOURCE) values.remove(siteKey);
        else values.put(siteKey, normalize(choice));
        if (values.isEmpty()) Prefers.remove(KEY);
        else Prefers.put(KEY, App.gson().toJson(values));
    }

    /**
     * 按当前源的设置改写海报比例；随源、列表型、圆形一律原样返回。
     */
    @NonNull
    public static Style apply(@Nullable String siteKey, @Nullable Style style) {
        Style base = style == null ? Style.rect() : style;
        int choice = get(siteKey);
        if (choice == FOLLOW_SOURCE || base.isList() || base.isOval()) return base;
        return new Style("rect", ratio(choice));
    }

    public static float ratio(int choice) {
        return switch (normalize(choice)) {
            case LANDSCAPE -> LANDSCAPE_RATIO;
            case SQUARE -> SQUARE_RATIO;
            default -> PORTRAIT_RATIO;
        };
    }

    private static int normalize(int choice) {
        return choice >= FOLLOW_SOURCE && choice <= SQUARE ? choice : FOLLOW_SOURCE;
    }

    private static LinkedHashMap<String, Integer> read() {
        String json = Prefers.getString(KEY, "");
        if (TextUtils.isEmpty(json)) return new LinkedHashMap<>();
        try {
            Map<String, Integer> parsed = App.gson().fromJson(json, MAP_TYPE);
            LinkedHashMap<String, Integer> values = new LinkedHashMap<>();
            if (parsed == null) return values;
            for (Map.Entry<String, Integer> entry : parsed.entrySet()) {
                if (TextUtils.isEmpty(entry.getKey()) || entry.getValue() == null) continue;
                int choice = normalize(entry.getValue());
                // 随源不落盘：读到脏数据里的 0 也当作没有设置。
                if (choice == FOLLOW_SOURCE) continue;
                values.put(entry.getKey(), choice);
            }
            return values;
        } catch (Throwable ignored) {
            return new LinkedHashMap<>();
        }
    }
}
