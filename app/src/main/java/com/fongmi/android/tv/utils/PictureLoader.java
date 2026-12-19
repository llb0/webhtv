package com.fongmi.android.tv.utils;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.LruCache;

import com.github.catvod.crawler.SpiderDebug;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 图集图片加载器（不走 Glide 网络栈）。
 *
 * <p>为什么不用 Glide：本项目 Glide 用的是 catvod 的 OkHttp 客户端（{@code followRedirects(false)}
 * 加自定义 ProxySelector、手写重定向拦截）。实测这批图片 CDN 在该客户端上只有一行 proxy 选择日志，
 * 之后既没有 connect、也没有 response/failed，请求悬在半空直到超时。
 *
 * <p>为什么用播放器那份客户端派生：{@code OkHttp.player()} 带自定义 DNS（DoH / hosts 覆盖，见
 * {@code OkDns}）和代理规则（{@code OkProxySelector}）。自己 new 一个客户端就是系统 DNS，
 * 日志里 dns/connect 阶段能吃掉十几秒。
 *
 * <p>缓存分两层：<b>字节缓存按 URL</b>（{@link #BYTES}）+ 解码后的 Bitmap 按「URL + 目标尺寸」（{@link #BITMAPS}）。
 * 小窗和全屏目标尺寸不同，只按尺寸做键会导致同一张图下载两遍——「小窗出来了进全屏又转圈」就是这么来的。
 *
 * <p>下载<b>单线程顺序执行</b>：几百张图并发抢同一条慢链路只会让当前页更慢，顺序排队反而更快命中。
 */
public final class PictureLoader {

    private static final int CONNECT_TIMEOUT = 10_000;
    private static final int READ_TIMEOUT = 30_000;
    private static final int MAX_BYTES = 48 * 1024 * 1024;

    /**
     * 独立客户端，但沿用播放器那份 OkHttp 的解析与代理链路；协议固定 HTTP/1.1。
     *
     * <p>日志实测：DNS 5ms、connect/tls 1.2s，但从建连到首字节要 12s 以上、整张图 30s+（约 4~6KB/s），
     * 同样的图浏览器秒开。这种「连接很快、传输被掐」的表现，先排除 HTTP/2 流控（图床的 h2 实现不可靠）。
     */
    private static final OkHttpClient CLIENT = com.github.catvod.net.OkHttp.player().newBuilder()
            .connectTimeout(CONNECT_TIMEOUT, java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(READ_TIMEOUT, java.util.concurrent.TimeUnit.MILLISECONDS)
            .callTimeout(READ_TIMEOUT + CONNECT_TIMEOUT, java.util.concurrent.TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .retryOnConnectionFailure(true)
            .protocols(java.util.Collections.singletonList(okhttp3.Protocol.HTTP_1_1))
            .eventListener(Timing.EVENTS)
            .build();

    /** 单张图分段并发下载：实测同一张图单连接 10~100KB/s 剧烈波动，分段并发能把尾延迟压下来。 */
    private static final int CHUNK_BYTES = 96 * 1024;
    private static final ExecutorService CHUNKS = Executors.newFixedThreadPool(3);

    /** 单线程：图集要按顺序一张张来，并发只会互相拖慢。 */
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** 原图字节（未解码），按 URL 缓存：小窗/全屏共用同一份下载结果。 */
    private static final LruCache<String, byte[]> BYTES = new LruCache<String, byte[]>(24 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, byte[] value) {
            return value == null ? 0 : value.length;
        }
    };

    /** 解码后的位图，按 URL + 目标尺寸缓存，避免来回解码。 */
    private static final LruCache<String, Bitmap> BITMAPS = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value == null ? 0 : value.getByteCount();
        }
    };

    /**
     * 网络计时：把一次请求拆成 dns / connect / tls / 首字节 / 总耗时。
     */
    private static final class Timing extends okhttp3.EventListener {

        private static final java.util.Map<okhttp3.Call, long[]> STARTS = new java.util.concurrent.ConcurrentHashMap<>();
        static final Timing EVENTS = new Timing();

        private static void mark(okhttp3.Call call, int slot) {
            long[] times = STARTS.get(call);
            if (times == null) return;
            synchronized (times) {
                if (times[slot] == 0) times[slot] = System.currentTimeMillis();
            }
        }

        private void report(okhttp3.Call call, java.io.IOException error) {
            long[] times = STARTS.remove(call);
            if (times == null) return;
            long dns = cost(times, 1);
            long connect = cost(times, 2);
            long tls = cost(times, 3);
            long headers = cost(times, 4);
            long all = System.currentTimeMillis() - times[0];
            if (error == null) {
                SpiderDebug.log("picture", "net call host=%s dns=%d connect=%d tls=%d headers=%d all=%d",
                        call.request().url().host(), dns, connect, tls, headers, all);
            } else {
                SpiderDebug.log("picture", "net failed host=%s dns=%d connect=%d tls=%d headers=%d all=%d reason=%s",
                        call.request().url().host(), dns, connect, tls, headers, all, error.getClass().getSimpleName());
            }
        }

        private static long cost(long[] times, int slot) {
            long value;
            synchronized (times) {
                value = times[slot];
            }
            return value == 0 ? -1 : value - times[0];
        }

        @Override
        public void callStart(okhttp3.Call call) {
            STARTS.put(call, new long[]{System.currentTimeMillis(), 0, 0, 0, 0});
        }

        @Override
        public void dnsEnd(okhttp3.Call call, String domainName, java.util.List<java.net.InetAddress> inetAddressList) {
            mark(call, 1);
        }

        @Override
        public void connectEnd(okhttp3.Call call, java.net.InetSocketAddress socketAddress, java.net.Proxy proxy, okhttp3.Protocol protocol) {
            mark(call, 2);
        }

        @Override
        public void secureConnectEnd(okhttp3.Call call, okhttp3.Handshake handshake) {
            mark(call, 3);
        }

        @Override
        public void responseHeadersStart(okhttp3.Call call) {
            mark(call, 4);
        }

        @Override
        public void callEnd(okhttp3.Call call) {
            report(call, null);
        }

        @Override
        public void callFailed(okhttp3.Call call, java.io.IOException e) {
            report(call, e);
        }
    }

    private PictureLoader() {
    }

    public interface Callback {
        /** 成功。 */
        void onSuccess(Bitmap bitmap);

        /** 失败。 */
        void onError(String reason);
    }

    /** 内存里已有的图（含失败时也返回 null，不阻塞主线程）。 */
    public static Bitmap peek(String url) {
        String clean = PictureUtil.stripHeaders(url);
        if (TextUtils.isEmpty(clean)) return null;
        Bitmap cached = BITMAPS.get(bitmapKey(clean, 0));
        if (cached != null && !cached.isRecycled()) return cached;
        byte[] data = BYTES.get(clean);
        if (data == null) return null;
        Bitmap bitmap = decode(data, 0);
        if (bitmap != null) BITMAPS.put(bitmapKey(clean, 0), bitmap);
        return bitmap;
    }

    /**
     * 加载一张图。
     *
     * @param url     图片地址（可带内联请求头，这里会剥掉）
     * @param headers 需要的请求头（Referer/Cookie/UA 等）
     * @param maxDim  目标长边像素（0 表示按原图解码）
     * @param tag     调用方标记（通常是承载图片的 View）；配合 {@link #cancel(Object)} 丢弃过期回调
     */
    public static void load(final String url, final Map<String, String> headers, final int maxDim,
                            final Object tag, final Callback callback) {
        load(null, url, headers, maxDim, tag, callback);
    }

    /**
     * 带「归属者」的加载：owner 通常是看图页 Activity。
     * 页面退出时 {@link #cancelOwner(Object)} 会取消该页名下所有在途请求，排队中的任务直接丢弃。
     */
    public static void load(final Object owner, final String url, final Map<String, String> headers, final int maxDim,
                            final Object tag, final Callback callback) {
        final String clean = PictureUtil.stripHeaders(url);
        if (TextUtils.isEmpty(clean)) {
            if (callback != null) callback.onError("empty-url");
            return;
        }
        Bitmap cached = cachedBitmap(clean, maxDim);
        if (cached != null) {
            if (callback != null) callback.onSuccess(cached);
            return;
        }
        final int generation = generationOf(tag);
        final Entry entry = new Entry(callback, tag, generation, maxDim);
        final boolean pending;
        synchronized (LISTENERS) {
            java.util.List<Entry> waiting = LISTENERS.get(clean);
            pending = waiting != null;
            if (pending) {
                waiting.add(entry);
            } else {
                java.util.List<Entry> fresh = new java.util.ArrayList<>();
                fresh.add(entry);
                LISTENERS.put(clean, fresh);
            }
        }
        if (pending) return;
        EXECUTOR.execute(() -> {
            byte[] data = BYTES.get(clean);
            String reason = "";
            long start = System.currentTimeMillis();
            if (data == null) {
                if (owner != null && ABANDONED.containsKey(owner)) {
                    finish(clean, null, "abandoned");
                    return;
                }
                try {
                    data = fetchBytes(owner, clean, headers);
                } catch (Throwable e) {
                    reason = e.getClass().getSimpleName() + ":" + e.getMessage();
                }
                if (data != null) {
                    BYTES.put(clean, data);
                    SpiderDebug.log("picture", "image ok url=%s bytes=%d ms=%d", clean, data.length,
                            System.currentTimeMillis() - start);
                } else {
                    SpiderDebug.log("picture", "image fail url=%s reason=%s ms=%d", clean, reason,
                            System.currentTimeMillis() - start);
                }
            }
            finish(clean, data, reason);
        });
    }

    private static Bitmap cachedBitmap(String url, int maxDim) {
        String key = bitmapKey(url, maxDim);
        Bitmap cached = BITMAPS.get(key);
        if (cached != null && !cached.isRecycled()) return cached;
        byte[] data = BYTES.get(url);
        if (data == null) return null;
        Bitmap bitmap = decode(data, maxDim);
        if (bitmap != null) BITMAPS.put(key, bitmap);
        return bitmap;
    }

    private static void finish(String url, byte[] data, String reason) {
        final java.util.List<Entry> listeners;
        synchronized (LISTENERS) {
            listeners = LISTENERS.remove(url);
        }
        if (listeners == null) return;
        MAIN.post(() -> {
            for (Entry listener : listeners) {
                // 视图在下载期间被复用/销毁：这一份回调已经过期，贴上去只会串图或一直转圈
                if (listener.tag != null && generationOf(listener.tag) != listener.generation) continue;
                if (listener.callback == null) continue;
                if (data == null) {
                    listener.callback.onError(reason == null || reason.isEmpty() ? "no-bitmap" : reason);
                    continue;
                }
                // 每个等待者按自己的目标尺寸解码：小窗要小的，全屏要大的，同一份字节不用重下
                Bitmap bitmap = cachedBitmap(url, listener.maxDim);
                if (bitmap == null) bitmap = decode(data, listener.maxDim);
                if (bitmap == null) {
                    listener.callback.onError("decode-failed");
                    continue;
                }
                BITMAPS.put(bitmapKey(url, listener.maxDim), bitmap);
                listener.callback.onSuccess(bitmap);
            }
        });
    }

    private static final class Entry {

        private final Callback callback;
        private final Object tag;
        private final int generation;
        private final int maxDim;

        private Entry(Callback callback, Object tag, int generation, int maxDim) {
            this.callback = callback;
            this.tag = tag;
            this.generation = generation;
            this.maxDim = maxDim;
        }
    }

    private static final java.util.Map<Object, Integer> GENERATIONS = new java.util.WeakHashMap<>();
    private static final java.util.Map<String, java.util.List<Entry>> LISTENERS = new java.util.HashMap<>();

    private static final java.util.Map<Object, java.util.List<Call>> CALLS = new java.util.HashMap<>();
    private static final java.util.Map<Object, Boolean> ABANDONED = new java.util.WeakHashMap<>();

    private static void register(Object owner, Call call) {
        if (owner == null || call == null) return;
        synchronized (CALLS) {
            CALLS.computeIfAbsent(owner, key -> new java.util.ArrayList<>()).add(call);
        }
    }

    private static void unregister(Object owner, Call call) {
        if (owner == null || call == null) return;
        synchronized (CALLS) {
            java.util.List<Call> list = CALLS.get(owner);
            if (list == null) return;
            list.remove(call);
            if (list.isEmpty()) CALLS.remove(owner);
        }
    }

    /**
     * 页面退出：取消该页名下所有在途请求，并把该页标记为已放弃，排队中的任务直接丢弃。
     */
    public static void cancelOwner(Object owner) {
        if (owner == null) return;
        java.util.List<Call> list;
        synchronized (CALLS) {
            list = CALLS.remove(owner);
        }
        synchronized (ABANDONED) {
            ABANDONED.put(owner, Boolean.TRUE);
        }
        if (list == null) return;
        for (Call call : list) {
            try {
                call.cancel();
            } catch (Throwable ignored) {
            }
        }
    }

    private static int generationOf(Object tag) {
        if (tag == null) return 0;
        synchronized (GENERATIONS) {
            Integer value = GENERATIONS.get(tag);
            return value == null ? 0 : value;
        }
    }

    /** 取消某视图在途回调（视图被复用/销毁时调用，避免把图贴到错误的 holder 上）。 */
    public static void cancel(Object tag) {
        if (tag == null) return;
        synchronized (GENERATIONS) {
            GENERATIONS.put(tag, generationOf(tag) + 1);
        }
    }

    private static String bitmapKey(String url, int maxDim) {
        return maxDim + "|" + url;
    }

    private static byte[] fetchBytes(Object owner, String url, Map<String, String> headers) throws Exception {
        byte[] data = fetchChunked(owner, url, headers);
        if (data != null) return data;
        data = tryFetch(owner, url, headers, true);
        if (data == null) data = tryFetch(owner, url, headers, false);
        if (data == null) throw new IllegalIOException("fetch failed");
        return data;
    }

    private static Request build(String url, Map<String, String> headers, boolean firstPass, String range) {
        Request.Builder builder = new Request.Builder().url(url).get()
                .header("Accept", "image/avif,image/webp,image/*,*/*;q=0.8");
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                try {
                    builder.header(entry.getKey(), entry.getValue());
                } catch (Throwable ignored) {
                }
            }
        }
        if (!firstPass) {
            // 重试：换同站 Referer + 常见浏览器 UA，多数图床只校验这两项
            builder.header("Referer", originOf(url));
            builder.header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36");
        }
        if (range != null) builder.header("Range", range);
        return builder.build();
    }

    private static byte[] tryFetch(Object owner, String url, Map<String, String> headers, boolean firstPass) throws Exception {
        Call call = CLIENT.newCall(build(url, headers, firstPass, null));
        register(owner, call);
        try (Response response = call.execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                SpiderDebug.log("picture", "image http code=%d url=%s", response.code(), url);
                return null;
            }
            long length = response.body().contentLength();
            if (length > MAX_BYTES) throw new IllegalIOException("too-large:" + length);
            byte[] data = readAll(response.body().byteStream());
            if (data.length < 1024) throw new IllegalIOException("too-small:" + data.length);
            SpiderDebug.log("picture", "image proto=%s len=%d url=%s", response.protocol(), data.length, url);
            return data;
        } finally {
            unregister(owner, call);
        }
    }

    /**
     * 分段并发下载：先要第一段拿到总长度，再把剩余按 {@link #CHUNK_BYTES} 切给 {@link #CHUNKS} 并发拉。
     *
     * <p>日志里同一张 300KB 的图，有时 3 秒、有时 26~37 秒、有时直接 40 秒超时——单条连接吞吐在
     * 10~100KB/s 之间剧烈波动。分段并发把「最慢那一段」的等待摊开，比一条连接硬等更稳。
     *
     * <p>服务器不支持 Range（回 200 或没有 Content-Range）时返回 null，交给单连接整段下载。
     */
    private static byte[] fetchChunked(Object owner, String url, Map<String, String> headers) {
        try {
            byte[] head;
            long total;
            Call call = CLIENT.newCall(build(url, headers, true, "bytes=0-" + (CHUNK_BYTES - 1)));
            register(owner, call);
            try (Response response = call.execute()) {
                if (response.body() == null) return null;
                int code = response.code();
                if (code == 200) {
                    byte[] whole = readAll(response.body().byteStream());
                    if (whole.length < 1024) return null;
                    SpiderDebug.log("picture", "image chunked=off len=%d url=%s", whole.length, url);
                    return whole;
                }
                if (code != 206) return null;
                total = parseTotal(response.header("Content-Range"));
                head = readAll(response.body().byteStream());
            } finally {
                unregister(owner, call);
            }
            if (total <= 0 || total > MAX_BYTES) return null;
            if (head.length >= total) return head;
            long remain = total - head.length;
            int count = (int) ((remain + CHUNK_BYTES - 1) / CHUNK_BYTES);
            if (count <= 0 || count > 12) return null;
            final byte[][] parts = new byte[count][];
            final java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < count; i++) {
                final long start = head.length + (long) i * CHUNK_BYTES;
                final long end = Math.min(start + CHUNK_BYTES - 1, total - 1);
                final int slot = i;
                futures.add(CHUNKS.submit(() -> parts[slot] = fetchRange(owner, url, headers, start, end)));
            }
            for (java.util.concurrent.Future<?> future : futures) {
                try {
                    future.get(READ_TIMEOUT, java.util.concurrent.TimeUnit.MILLISECONDS);
                } catch (Throwable ignored) {
                }
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream((int) Math.min(total, MAX_BYTES));
            out.write(head);
            for (byte[] part : parts) {
                if (part == null) return null;
                out.write(part);
            }
            byte[] data = out.toByteArray();
            if (data.length < total) return null;
            SpiderDebug.log("picture", "image chunked=%d len=%d total=%d url=%s", count, data.length, total, url);
            return data;
        } catch (Throwable e) {
            SpiderDebug.log("picture", "image chunked failed url=%s reason=%s", url, e.getClass().getSimpleName());
            return null;
        }
    }

    private static byte[] fetchRange(Object owner, String url, Map<String, String> headers, long start, long end) {
        Call call = CLIENT.newCall(build(url, headers, true, "bytes=" + start + "-" + end));
        register(owner, call);
        try (Response response = call.execute()) {
            if (response.code() != 206 || response.body() == null) return null;
            byte[] data = readAll(response.body().byteStream());
            long expect = end - start + 1;
            return data.length >= expect ? data : null;
        } catch (Throwable e) {
            return null;
        } finally {
            unregister(owner, call);
        }
    }

    /** 解析 {@code Content-Range: bytes 0-98303/1234567} 里的总长度。 */
    private static long parseTotal(String contentRange) {
        if (contentRange == null) return -1;
        int slash = contentRange.lastIndexOf('/');
        if (slash < 0) return -1;
        try {
            return Long.parseLong(contentRange.substring(slash + 1).trim());
        } catch (Throwable e) {
            return -1;
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
            if (out.size() > MAX_BYTES) throw new IllegalIOException("too-large");
        }
        return out.toByteArray();
    }

    private static Bitmap decode(byte[] data, Integer maxDim) {
        if (data == null) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        if (maxDim != null && maxDim > 0) {
            int sample = 1;
            int longest = Math.max(bounds.outWidth, bounds.outHeight);
            while (longest / sample > maxDim * 2) sample *= 2;
            options.inSampleSize = sample;
        }
        try {
            return BitmapFactory.decodeByteArray(data, 0, data.length, options);
        } catch (OutOfMemoryError e) {
            options.inSampleSize = Math.max(2, options.inSampleSize);
            try {
                return BitmapFactory.decodeByteArray(data, 0, data.length, options);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static String originOf(String url) {
        try {
            int scheme = url.indexOf("://");
            int start = scheme < 0 ? 0 : scheme + 3;
            int end = url.indexOf('/', start);
            return end < 0 ? url : url.substring(0, end) + "/";
        } catch (Throwable ignore) {
            return url;
        }
    }

    private static class IllegalIOException extends Exception {
        IllegalIOException(String message) {
            super(message);
        }
    }
}
