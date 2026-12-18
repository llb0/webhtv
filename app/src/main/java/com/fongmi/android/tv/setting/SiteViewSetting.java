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
import java.util.Locale;
import java.util.Map;

/**
 * 按源的海报形态（「视图设置」）。
 *
 * <p>只覆盖列表卡片的宽高比，不动列表类型：列表型（文件夹）与圆形条目原样保留。
 * 随源是默认值，也是"没有设置"本身——选回随源会把该源的记录直接删掉，
 * 因此被删掉的源不会在本地留下孤儿配置。
 *
 * <p>存储编码：标准档存 {@code "1"/"2"/"3"}，自定义存 {@code "4:<宽高比>"}。
 * 旧版本只写过数字 1~3，Gson 读成字符串后正好落进同一套编码，不需要迁移。
 */
public final class SiteViewSetting {

    public static final int FOLLOW_SOURCE = 0;
    public static final int PORTRAIT = 1;
    public static final int LANDSCAPE = 2;
    public static final int SQUARE = 3;
    public static final int CUSTOM = 4;

    /** 竖图就是源默认的海报比例；横图与方图沿用 CMS 里约定的比例。 */
    private static final float PORTRAIT_RATIO = Style.rect().getRatio();
    private static final float LANDSCAPE_RATIO = 1.33f;
    private static final float SQUARE_RATIO = 1f;

    /** 自定义比例的上下限，与 {@link Style#getRatio()} 的上限对齐，避免存进去再被截断。 */
    private static final float MIN_RATIO = 0.1f;
    private static final float MAX_RATIO = 4f;

    private static final String KEY = "site_view_choice";
    private static final Type MAP_TYPE = new TypeToken<LinkedHashMap<String, String>>() {
    }.getType();

    private SiteViewSetting() {
    }

    public static int get(@Nullable String siteKey) {
        if (TextUtils.isEmpty(siteKey)) return FOLLOW_SOURCE;
        String value = read().get(siteKey);
        return value == null ? FOLLOW_SOURCE : choiceOf(value);
    }

    /** 该源当前生效的宽高比；没有设置（随源）时返回 {@code 0}，调用方应保留源自身比例。 */
    public static float getRatio(@Nullable String siteKey) {
        if (TextUtils.isEmpty(siteKey)) return 0;
        String value = read().get(siteKey);
        return value == null ? 0 : ratioOf(value);
    }

    /** 自定义档填过的比例值，没有自定义时返回空串；用于回填输入框。 */
    @NonNull
    public static String getCustomText(@Nullable String siteKey) {
        float ratio = getRatio(siteKey);
        if (get(siteKey) != CUSTOM || ratio <= 0) return "";
        String text = String.format(Locale.US, "%.2f", ratio);
        if (!text.contains(".")) return text;
        return text.replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    public static void put(@Nullable String siteKey, int choice) {
        if (TextUtils.isEmpty(siteKey)) return;
        if (normalize(choice) == FOLLOW_SOURCE) {
            update(siteKey, null);
            return;
        }
        // 自定义档没有比例可存，只能走 {@link #putCustom}；单独选档不该覆盖已存的自定义值。
        if (normalize(choice) == CUSTOM) return;
        update(siteKey, Integer.toString(normalize(choice)));
    }

    public static void putCustom(@Nullable String siteKey, float ratio) {
        if (TextUtils.isEmpty(siteKey) || ratio <= 0) return;
        update(siteKey, CUSTOM + ":" + String.format(Locale.US, "%.4f", clamp(ratio)));
    }

    /**
     * 把「x:y」或「x」解析成宽高比；两个数都必须是正小数，只写 x 时 y 取 1。
     * 解析失败（格式不对、零、负数、超出上下限）返回 {@code 0}。
     */
    public static float parseRatio(@Nullable String input) {
        String text = input == null ? "" : input.trim();
        if (TextUtils.isEmpty(text)) return 0;
        String[] parts = text.split(":", -1);
        if (parts.length > 2) return 0;
        float width = parsePositive(parts[0]);
        if (width <= 0) return 0;
        float height = parts.length == 2 ? parsePositive(parts[1]) : 1f;
        if (height <= 0) return 0;
        // 超出上下限按非法处理并提示，不静默改成边界值，免得用户以为填了 5:1 却按 4 显示。
        float ratio = width / height;
        return ratio < MIN_RATIO || ratio > MAX_RATIO ? 0 : ratio;
    }

    /** 按当前源的设置改写海报比例；随源、列表型、圆形一律原样返回。 */
    @NonNull
    public static Style apply(@Nullable String siteKey, @Nullable Style style) {
        return applyRatio(getRatio(siteKey), style);
    }

    /**
     * 已经拿到比例时的同一份改写逻辑。
     *
     * <p>批量构建列表（一页几十张卡片）时先取一次比例再逐项应用，避免每张卡片都读一趟
     * SharedPreferences 并反序列化一遍 JSON。
     */
    @NonNull
    public static Style applyRatio(float ratio, @Nullable Style style) {
        Style base = style == null ? Style.rect() : style;
        if (ratio <= 0 || base.isList() || base.isOval()) return base;
        return new Style("rect", ratio);
    }

    public static float ratio(int choice) {
        return switch (normalize(choice)) {
            case LANDSCAPE -> LANDSCAPE_RATIO;
            case SQUARE -> SQUARE_RATIO;
            default -> PORTRAIT_RATIO;
        };
    }

    private static void update(@Nullable String siteKey, @Nullable String encoded) {
        if (TextUtils.isEmpty(siteKey)) return;
        LinkedHashMap<String, String> values = read();
        if (encoded == null) values.remove(siteKey);
        else values.put(siteKey, encoded);
        if (values.isEmpty()) Prefers.remove(KEY);
        else Prefers.put(KEY, App.gson().toJson(values));
    }

    private static int normalize(int choice) {
        return choice >= FOLLOW_SOURCE && choice <= CUSTOM ? choice : FOLLOW_SOURCE;
    }

    private static int choiceOf(String encoded) {
        if (TextUtils.isEmpty(encoded)) return FOLLOW_SOURCE;
        int colon = encoded.indexOf(':');
        String head = colon < 0 ? encoded : encoded.substring(0, colon);
        try {
            return normalize(Integer.parseInt(head.trim()));
        } catch (NumberFormatException e) {
            return FOLLOW_SOURCE;
        }
    }

    private static float ratioOf(String encoded) {
        int choice = choiceOf(encoded);
        if (choice == FOLLOW_SOURCE) return 0;
        if (choice != CUSTOM) return ratio(choice);
        int colon = encoded.indexOf(':');
        if (colon < 0) return 0;
        try {
            float value = Float.parseFloat(encoded.substring(colon + 1).trim());
            return value > 0 ? clamp(value) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static float parsePositive(String text) {
        String value = text.trim();
        if (TextUtils.isEmpty(value)) return 0;
        int dots = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '.') {
                if (++dots > 1) return 0;
                continue;
            }
            if (c < '0' || c > '9') return 0;
        }
        try {
            return Float.parseFloat(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static float clamp(float ratio) {
        return Math.max(MIN_RATIO, Math.min(MAX_RATIO, ratio));
    }

    private static LinkedHashMap<String, String> read() {
        String json = Prefers.getString(KEY, "");
        if (TextUtils.isEmpty(json)) return new LinkedHashMap<>();
        try {
            Map<String, String> parsed = App.gson().fromJson(json, MAP_TYPE);
            LinkedHashMap<String, String> values = new LinkedHashMap<>();
            if (parsed == null) return values;
            for (Map.Entry<String, String> entry : parsed.entrySet()) {
                if (TextUtils.isEmpty(entry.getKey()) || TextUtils.isEmpty(entry.getValue())) continue;
                String encoded = entry.getValue().trim();
                int choice = choiceOf(encoded);
                // 随源不落盘：读到脏数据里的 0 也当作没有设置。
                if (choice == FOLLOW_SOURCE) continue;
                if (choice == CUSTOM && ratioOf(encoded) <= 0) continue;
                values.put(entry.getKey(), encoded);
            }
            return values;
        } catch (Throwable ignored) {
            return new LinkedHashMap<>();
        }
    }
}
