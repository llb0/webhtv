package com.fongmi.android.tv.utils;

import static android.widget.ImageView.ScaleType.CENTER_CROP;
import static android.widget.ImageView.ScaleType.FIT_CENTER;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.View;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.bumptech.glide.Glide;
import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.LazyHeaders;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.impl.CustomTarget;
import com.fongmi.hiker.engine.HikerImageHeaders;
import com.github.catvod.utils.Json;
import com.google.common.net.HttpHeaders;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import jahirfiquitiva.libs.textdrawable.TextDrawable;

public class ImgUtil {

    /**
     * 图片地址的「失败冷却」，不是永久拉黑。
     *
     * <p>原来是一张进程内的永久失败表：某地址失败一次，本进程里所有卡片都只剩标题首字，
     * 要重启才恢复。可很多失败是瞬时的（并发解码、图床抖动、首屏抢带宽），把它当永久结论
     * 就等于把「这次没加载出来」升级成「这张图坏了」——探色那种一小半封面空着、越看越空的主因之一。
     *
     * <p>现在的口径：失败后该地址冷却一段时间不再请求，冷却到期自动重新参与加载；
     * 连续失败按 60s→2min→4min→8min→10min 递增加倍，成功后清零。
     */
    private static final class Cooldown {
        int fails;
        long until;
    }

    private static final Map<String, Cooldown> cooldowns = new ConcurrentHashMap<>();
    private static final long COOLDOWN_BASE_MS = 60_000L;
    private static final long COOLDOWN_MAX_MS = 10 * 60_000L;

    public static void logo(ImageView view) {
        logo(view, VodConfig.get().getConfig().getLogo());
    }

    public static void logo(ImageView view, String logo) {
        try {
            Glide.with(view).load(UrlUtil.convert(logo)).circleCrop().override(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL).error(R.drawable.ic_logo).into(view);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    public static void load(String url, CustomTarget<Bitmap> target) {
        try {
            Glide.with(App.get()).asBitmap().load(getUrl(url)).override(ResUtil.dp2px(96), ResUtil.dp2px(96)).error(R.drawable.artwork).into(target);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    public static void load(Context context, String url, CustomTarget<Drawable> target) {
        try {
            Object model = getUrl(url);
            logHikerTask("发起", url, model, null);
            Glide.with(context).load(model).listener(getTargetListener(url)).override(ResUtil.getScreenWidth(), ResUtil.getScreenHeight()).error(R.drawable.artwork).into(target);
        } catch (Throwable e) {
            e.printStackTrace();
            if (isHikerImageUrl(url)) com.github.catvod.crawler.SpiderDebug.log("hiker", "图片落图 发起异常 url=%s err=%s", clipImageUrl(url), e.toString());
        }
    }

    public static void load(Context context, String url, int width, int height, CustomTarget<Drawable> target) {
        try {
            Object model = getUrl(url);
            logHikerTask("发起", url, model, null);
            Glide.with(context).load(model).listener(getTargetListener(url)).override(width, height).error(R.drawable.artwork).into(target);
        } catch (Throwable e) {
            e.printStackTrace();
            if (isHikerImageUrl(url)) com.github.catvod.crawler.SpiderDebug.log("hiker", "图片落图 发起异常 url=%s err=%s", clipImageUrl(url), e.toString());
        }
    }

    public static void preload(Context context, String url) {
        if (TextUtils.isEmpty(url)) return;
        try {
            Object model = getUrl(url);
            logHikerTask("预载", url, model, null);
            Glide.with(context).load(model).listener(getTargetListener(url)).override(ResUtil.getScreenWidth(), ResUtil.getScreenHeight()).preload();
        } catch (Throwable e) {
            e.printStackTrace();
            if (isHikerImageUrl(url)) com.github.catvod.crawler.SpiderDebug.log("hiker", "图片落图 发起异常 url=%s err=%s", clipImageUrl(url), e.toString());
        }
    }

    public static void clear(ImageView view) {
        try {
            view.setImageDrawable(null);
            Glide.with(view).clear(view);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    public static void load(String text, String url, ImageView view) {
        load(text, url, view, true);
    }

    public static void load(String text, String url, ImageView view, boolean vod) {
        load(text, url, view, vod, 0, 0);
    }

    public static void load(String text, String url, ImageView view, int width, int height) {
        load(text, url, view, true, width, height);
    }

    public static void load(String text, String url, ImageView view, boolean vod, int width, int height) {
        load(text, url, "", view, vod, width, height);
    }

    public static void load(String text, String url, String fallbackUrl, ImageView view, boolean vod, int width, int height) {
        view.setScaleType(vod ? CENTER_CROP : FIT_CENTER);
        String fallback = TextUtils.equals(url, fallbackUrl) ? "" : fallbackUrl;
        if (!vod) view.setVisibility(TextUtils.isEmpty(url) && TextUtils.isEmpty(fallback) ? View.GONE : View.VISIBLE);
        logHikerCard(text, url, fallback, view, vod, width, height);
        if (TextUtils.isEmpty(url) || isFailed(url)) {
            if (isHikerImageUrl(url)) logHikerSkip(url, TextUtils.isEmpty(url) ? "地址为空" : "失败冷却中 剩余" + cooldownLeft(url) + "s");
            if (!TextUtils.isEmpty(fallback) && !isFailed(fallback)) load(text, fallback, view, vod, width, height);
            else showTextDrawable(text, view);
        } else try {
            Object model = getUrl(url);
            logHikerTask("发起", url, model, null);
            RequestBuilder<Drawable> builder = Glide.with(view).load(model);
            if (!TextUtils.isEmpty(fallback) && !isFailed(fallback)) {
                builder.listener(getFallbackListener(text, url, fallback, view, vod, width, height));
            } else {
                builder.listener(getListener(text, url, view, vod));
            }
            if (width > 0 && height > 0) builder.override(width, height);
            if (vod) builder.centerCrop().into(view);
            else builder.fitCenter().into(view);
        } catch (Throwable e) {
            e.printStackTrace();
            if (isHikerImageUrl(url)) com.github.catvod.crawler.SpiderDebug.log("hiker", "图片落图 发起异常 url=%s err=%s", clipImageUrl(url), e.toString());
            showTextDrawable(text, view);
        }
    }

    /** 当前是否处于失败冷却期（历史代码里叫「已失败表」）。冷却到期即视为可重试。 */
    public static boolean isFailed(@Nullable String url) {
        if (TextUtils.isEmpty(url)) return false;
        Cooldown cooldown = cooldowns.get(url);
        if (cooldown == null) return false;
        if (android.os.SystemClock.elapsedRealtime() >= cooldown.until) {
            cooldowns.remove(url);
            return false;
        }
        return true;
    }

    /** 记一次失败并开始（或延长）冷却；连续失败按倍数递增，上限 10 分钟。 */
    private static void markFailed(String url) {
        if (TextUtils.isEmpty(url)) return;
        Cooldown cooldown = cooldowns.computeIfAbsent(url, key -> new Cooldown());
        synchronized (cooldown) {
            cooldown.fails++;
            int shift = Math.min(cooldown.fails - 1, 4);
            long window = Math.min(COOLDOWN_BASE_MS << shift, COOLDOWN_MAX_MS);
            cooldown.until = android.os.SystemClock.elapsedRealtime() + window;
        }
    }

    /** 冷却剩余秒数，成功或未冷却时返回 0。只给日志用。 */
    private static long cooldownLeft(String url) {
        if (TextUtils.isEmpty(url)) return 0;
        Cooldown cooldown = cooldowns.get(url);
        if (cooldown == null) return 0;
        long left = cooldown.until - android.os.SystemClock.elapsedRealtime();
        return left > 0 ? (left + 999) / 1000 : 0;
    }

    public static Object getUrl(String url) {
        if (TextUtils.isEmpty(url)) return null;
        // 8.83 GlideUtil 的顺序：#originalSize# 先剥，再看是不是本机文件，最后才处理请求头后缀。
        url = com.fongmi.hiker.engine.HikerEngine.stripImageFlags(url);
        if (url.startsWith("hiker://files/")) {
            // 本机图片：给 file://<绝对路径>，别再走 UrlUtil.convert（那会把 file:// 改写成本机服务地址）
            try {
                String local = com.fongmi.hiker.engine.HikerEngine.localImageUrl(url);
                if (!TextUtils.isEmpty(local)) return local;
            } catch (Throwable e) {
                com.github.catvod.crawler.SpiderDebug.log("hiker", "本机图片地址转换失败 url=%s err=%s", url, e.toString());
            }
        }
        url = UrlUtil.convert(url);
        if (url.startsWith("data:")) return url;
        // 海阔规则的图片写法：地址后缀 @headers={…} / @js=(input)=>{…}
        // 这类图要走带解密脚本的下载器，否则只会拿到被加密的字节
        if (url.contains("@js=") || url.contains("@headers=")) {
            try {
                String clean = com.fongmi.hiker.engine.HikerEngine.urlOfLink(url);
                java.util.Map<String, String> extra = com.fongmi.hiker.engine.HikerEngine.headersOfLink(url);
                String js = com.fongmi.hiker.engine.HikerEngine.jsOfLink(url);
                if (!TextUtils.isEmpty(clean) && (!TextUtils.isEmpty(js) || !extra.isEmpty())) {
                    com.github.catvod.crawler.SpiderDebug.log("hiker", "图片落图 规则图模型 url=%s 头=%s js=%d",
                            clipImageUrl(clean), extra.keySet(), js == null ? 0 : js.length());
                    return new HikerImageModel(clean, extra, js);
                }
                com.github.catvod.crawler.SpiderDebug.log("hiker", "图片落图 后缀拆不出脚本/头，按普通图 url=%s 头=%d js=%d",
                        clipImageUrl(clean), extra.size(), js == null ? 0 : js.length());
            } catch (Throwable e) {
                com.github.catvod.crawler.SpiderDebug.log("hiker", "解析图片后缀失败 url=%s err=%s", clipImageUrl(url), e.toString());
            }
        }
        boolean hasReferer = false;
        LazyHeaders.Builder builder = new LazyHeaders.Builder();
        // 地址后缀统一交给 HikerEngine 解析（海阔 getGlideUrl 那套）：@headers={…}、
        // @Cookie=、@User-Agent=、@Referer= 四种写法一次拆完，不再在这里各写一套 split。
        java.util.Map<String, String> suffixHeaders = com.fongmi.hiker.engine.HikerEngine.headersOfLink(url);
        for (java.util.Map.Entry<String, String> entry : suffixHeaders.entrySet()) {
            String key = UrlUtil.fixHeader(entry.getKey());
            boolean isReferer = ImageHeaderPolicy.isReferer(key);
            if (isReferer) hasReferer = true;
            // `@Referer=` 值为空是「明确不带 Referer」，不能真的发一个空头出去
            if (TextUtils.isEmpty(entry.getValue())) continue;
            builder.addHeader(key, entry.getValue());
        }
        url = com.fongmi.hiker.engine.HikerEngine.urlOfLink(url);
        int directive = ImageHeaderPolicy.firstDirective(url);
        url = directive < 0 ? url : url.substring(0, directive);
        // 海阔规则图的请求头：hiker 侧剥掉地址后缀时把「这张图要什么 Referer」登记在 HikerImageHeaders。
        // 登记为空串表示规则明确写 `@Referer=`（要的就是不带 Referer），也必须算作「已有决定」，
        // 不能被后面豆瓣兜底顶掉。别的站点/插件不在表里，这里查不到就等于没这回事。
        String hikerReferer = HikerImageHeaders.referer(url);
        if (hikerReferer != null) {
            if (!TextUtils.isEmpty(hikerReferer)) builder.addHeader(HttpHeaders.REFERER, hikerReferer);
            hasReferer = true;
        }
        String referer = ImageHeaderPolicy.doubanImageReferer(url, hasReferer);
        if (!TextUtils.isEmpty(referer)) builder.addHeader(HttpHeaders.REFERER, referer);
        return TextUtils.isEmpty(url) ? null : new GlideUrl(url, builder.build());
    }

    private static Drawable getTextDrawable(String text) {
        text = TextUtils.isEmpty(text) ? "！" : text.substring(0, 1);
        return new TextDrawable.Builder().buildRoundRect(text, ColorGenerator.get400(text), ResUtil.dp2px(4));
    }

    private static void showTextDrawable(String text, ImageView view) {
        showTextDrawable(text, view, true);
    }

    private static void showTextDrawable(String text, ImageView view, boolean clear) {
        try {
            if (clear) Glide.with(view).clear(view);
        } catch (Throwable e) {
            e.printStackTrace();
        }
        view.setImageDrawable(getTextDrawable(text));
    }

    private static RequestListener<Drawable> getFallbackListener(String text, String url, String fallback, ImageView view, boolean vod, int width, int height) {
        return new RequestListener<>() {
            @Override
            public boolean onLoadFailed(@Nullable GlideException e, Object model, @NonNull Target<Drawable> target, boolean isFirstResource) {
                markFailed(url);
                logHikerTask("失败", url, model, e);
                TmdbProxy.RouteSelector.failure(TmdbProxy.RouteSelector.Kind.IMAGE, TmdbProxy.routeForImageUrl(url));
                String autoFallback = TmdbProxy.nextAutoImageUrl(url);
                if (!TextUtils.isEmpty(autoFallback) && !isFailed(autoFallback)) load(text, autoFallback, view, vod, width, height);
                else if (!TextUtils.isEmpty(fallback) && !isFailed(fallback)) load(text, fallback, view, vod, width, height);
                else showTextDrawable(text, view, false);
                return true;
            }

            @Override
            public boolean onResourceReady(Drawable resource, Object model, Target<Drawable> target, DataSource dataSource, boolean isFirstResource) {
                cooldowns.remove(url);
                logHikerReady(url, model, dataSource, resource);
                TmdbProxy.RouteSelector.success(TmdbProxy.RouteSelector.Kind.IMAGE, TmdbProxy.routeForImageUrl(url), 0);
                return false;
            }
        };
    }

    private static RequestListener<Drawable> getListener(String text, String url, ImageView view, boolean vod) {
        return new RequestListener<>() {
            @Override
            public boolean onLoadFailed(@Nullable GlideException e, Object model, @NonNull Target<Drawable> target, boolean isFirstResource) {
                markFailed(url);
                logHikerTask("失败", url, model, e);
                TmdbProxy.RouteSelector.failure(TmdbProxy.RouteSelector.Kind.IMAGE, TmdbProxy.routeForImageUrl(url));
                String autoFallback = TmdbProxy.nextAutoImageUrl(url);
                if (!TextUtils.isEmpty(autoFallback) && !isFailed(autoFallback)) {
                    load(text, autoFallback, view, vod, 0, 0);
                } else {
                    showTextDrawable(text, view, false);
                }
                return true;
            }

            @Override
            public boolean onResourceReady(Drawable resource, Object model, Target<Drawable> target, DataSource dataSource, boolean isFirstResource) {
                cooldowns.remove(url);
                logHikerReady(url, model, dataSource, resource);
                TmdbProxy.RouteSelector.success(TmdbProxy.RouteSelector.Kind.IMAGE, TmdbProxy.routeForImageUrl(url), 0);
                return false;
            }
        };
    }

    /**
     * 海阔规则图片的落图取证：只在「规则图」上打日志（带 {@code @js=}/{@code @headers=} 的地址，
     * 或已经换成 {@link HikerImageModel} 的请求），普通影视图片不受影响。
     *
     * <p>为什么要在这里取证：下载与解密成功只证明「拿到了一份合法字节流」，离「贴到卡片上」
     * 还隔着 Glide 的解码与 target 投递两层。这两层失败时 {@code onLoadFailed} 只做兜底、
     * 原来一条日志都不留，于是「解密成功但界面无图」无从判断是解码失败还是根本没发起请求。
     */
    private static void logHikerTask(String state, String url, Object model, @Nullable GlideException e) {
        if (!isHikerImageUrl(url) && !(model instanceof HikerImageModel)) return;
        StringBuilder detail = new StringBuilder();
        detail.append(" model=").append(model == null ? "null" : model.getClass().getSimpleName());
        if (e != null) detail.append(describe(e));
        com.github.catvod.crawler.SpiderDebug.log("hiker", "图片落图 %s url=%s%s", state, clipImageUrl(url), detail);
    }

    /** 卡片这一侧拿到的是什么：空地址、已失败、走的哪条分支——先证明「请求到底有没有发起」。 */
    private static void logHikerCard(String text, String url, String fallback, ImageView view, boolean vod, int width, int height) {
        if (!isHikerImageUrl(url) && !isHikerImageUrl(fallback)) return;
        com.github.catvod.crawler.SpiderDebug.log("hiker", "图片落图 卡片取值 名=%s url=%s fallback=%s vod=%s 尺寸=%dx%d 冷却=%s view=%dx%d",
                clip(text), clipImageUrl(url), isHikerImageUrl(fallback) ? clipImageUrl(fallback) : "-",
                String.valueOf(vod), width, height,
                isFailed(url) ? ("冷却" + cooldownLeft(url) + "s") : "-",
                view.getWidth(), view.getHeight());
    }

    private static void logHikerSkip(String url, String reason) {
        com.github.catvod.crawler.SpiderDebug.log("hiker", "图片落图 跳过 原因=%s url=%s", reason, clipImageUrl(url));
    }

    /** onResourceReady 侧：谁投递的（网络/磁盘缓存）、画出来的资源类型与尺寸。 */
    private static void logHikerReady(String url, Object model, DataSource source, Drawable resource) {
        if (!isHikerImageUrl(url) && !(model instanceof HikerImageModel)) return;
        String size = "-";
        if (resource instanceof android.graphics.drawable.BitmapDrawable) {
            Bitmap bitmap = ((android.graphics.drawable.BitmapDrawable) resource).getBitmap();
            if (bitmap != null) size = bitmap.getWidth() + "x" + bitmap.getHeight() + "/" + bitmap.getByteCount() + "B";
        } else if (resource != null) {
            size = resource.getClass().getSimpleName() + "/" + resource.getIntrinsicWidth() + "x" + resource.getIntrinsicHeight();
        }
        com.github.catvod.crawler.SpiderDebug.log("hiker", "图片落图 成功 url=%s model=%s source=%s 资源=%s 尺寸=%s",
                clipImageUrl(url), model == null ? "null" : model.getClass().getSimpleName(),
                source == null ? "null" : source.name(), resource == null ? "null" : resource.getClass().getSimpleName(), size);
    }

    /** 只有 CustomTarget/preload 这条路没有卡片兜底，单独记一条失败。 */
    private static RequestListener<Drawable> getTargetListener(String url) {
        return new RequestListener<>() {
            @Override
            public boolean onLoadFailed(@Nullable GlideException e, Object model, @NonNull Target<Drawable> target, boolean isFirstResource) {
                logHikerTask("失败(target)", url, model, e);
                return false;
            }

            @Override
            public boolean onResourceReady(Drawable resource, Object model, Target<Drawable> target, DataSource dataSource, boolean isFirstResource) {
                logHikerReady(url, model, dataSource, resource);
                return false;
            }
        };
    }

    /**
     * GlideException 的日志：除了外层因果链，还要打「每条 root cause 的类名 + 关键栈帧」。
     *
     * <p>只打 message 不够：{@code setDataSource failed: status = 0x80000000} 这种文本
     * ImageDecoder 与 MediaMetadataRetriever（Glide 的 VideoDecoder）都可能抛，只看文本
     * 定不了是哪条解码分支挂的。带上栈帧，一次日志就能指认。
     */
    private static String describe(@Nullable GlideException e) {
        if (e == null) return "";
        StringBuilder detail = new StringBuilder();
        Throwable cause = e;
        for (int depth = 0; cause != null && depth < 3; depth++) {
            detail.append(depth == 0 ? " err=" : " cause=")
                    .append(cause.getClass().getSimpleName()).append(':').append(cause.getMessage());
            cause = cause.getCause();
        }
        List<Throwable> roots;
        try {
            roots = e.getRootCauses();
        } catch (Throwable ignored) {
            return detail.toString();
        }
        if (roots == null || roots.isEmpty()) return detail.toString();
        detail.append(" roots=").append(roots.size());
        Set<String> seen = new HashSet<>();
        int shown = 0;
        for (Throwable root : roots) {
            if (root == null) continue;
            String frames = keyFrames(root);
            if (!seen.add(root.getClass().getName() + '|' + frames)) continue;
            detail.append(" [").append(++shown).append("] ")
                    .append(root.getClass().getSimpleName()).append(':').append(clip(root.getMessage(), 60))
                    .append(" @").append(frames);
            if (shown >= 4) break;
        }
        return detail.toString();
    }

    /** 只留能指认组件的栈帧：跳过 Glide 自身、反射与线程框架。 */
    private static String keyFrames(Throwable throwable) {
        StackTraceElement[] trace = throwable.getStackTrace();
        if (trace == null || trace.length == 0) return "无栈";
        List<String> keep = new ArrayList<>();
        for (StackTraceElement frame : trace) {
            String owner = frame.getClassName();
            if (owner.startsWith("com.bumptech.glide") || owner.startsWith("java.lang.reflect.")
                    || owner.startsWith("android.os.") || owner.startsWith("android.app.")
                    || owner.startsWith("okhttp3.") || owner.startsWith("com.android.internal")) continue;
            int line = frame.getLineNumber();
            keep.add(line > 0 ? owner + '.' + frame.getMethodName() + ':' + line : owner + '.' + frame.getMethodName());
            if (keep.size() >= 5) break;
        }
        return keep.isEmpty() ? "无关键帧" : String.join(" <- ", keep);
    }

    /** 日志用的定长裁剪（换行拍平），与单参数的 {@link #clip(String)} 并存。 */
    private static String clip(@Nullable String text, int limit) {
        if (text == null) return "null";
        String value = text.replace('\n', ' ');
        return value.length() > limit ? value.substring(0, limit) + "…" : value;
    }

    private static boolean isHikerImageUrl(String url) {
        return !TextUtils.isEmpty(url) && (url.contains("@js=") || url.contains("@headers="));
    }

    private static String clip(String text) {
        if (text == null) return "-";
        String value = text.replace('\n', ' ');
        return value.length() > 24 ? value.substring(0, 24) + "…" : value;
    }

    /** 规则图地址里常带整段 {@code @js=} 脚本，日志只留开头，够定位是哪张图。 */
    private static String clipImageUrl(String url) {
        if (url == null) return "null";
        int cut = url.indexOf("@js=");
        if (cut < 0) cut = url.indexOf("@headers=");
        String head = cut < 0 ? url : url.substring(0, cut);
        if (head.length() > 120) head = head.substring(0, 120) + "…";
        return cut < 0 ? head : head + "@js=…";
    }
}
