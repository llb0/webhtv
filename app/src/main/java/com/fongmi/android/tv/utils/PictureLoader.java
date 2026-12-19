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
 * 之后既没有 connect、也没有 response/failed，请求悬在半空直到超时——而同一张图浏览器/curl 直连
 * 一两秒就 200。
 *
 * <p>为什么自己建 OkHttp 客户端而不是 HttpURLConnection：图集几百张图全在同一个 CDN 主机上，
 * 用 HttpURLConnection 每张图都要新建连接、重做 TLS 握手，日志里常见 10s 连接超时、30s+ 才拿到一张；
 * 独立客户端带连接池 + HTTP/2 + 会话复用，同一批图基本是连续的。
 *
 * <p>缓存：解码后的 Bitmap 走内存 LRU（按字节计），翻回上一张不再重新下载。
 */
public final class PictureLoader {

    private static final int CONNECT_TIMEOUT = 10_000;
    private static final int READ_TIMEOUT = 30_000;
    private static final int MAX_BYTES = 48 * 1024 * 1024;

    /**
     * IPv4 优先解析。
     *
     * <p>图床同时下发 IPv6/IPv4 记录，设备所在网络若 IPv6 不通，OkHttp 会先连 IPv6 一直等到超时
     * 才回落 IPv4（日志里单张图 20~28 秒、连接阶段占大头就是这个原因）；浏览器有并发探测所以秒开。
     * 这里把 IPv4 排到前面，把「先撞墙再回落」变成「一次连上」。
     */
    private static final okhttp3.Dns IPV4_FIRST = hostname -> {
        java.util.List<java.net.InetAddress> all = okhttp3.Dns.SYSTEM.lookup(hostname);
        java.util.List<java.net.InetAddress> v4 = new java.util.ArrayList<>();
        java.util.List<java.net.InetAddress> v6 = new java.util.ArrayList<>();
        for (java.net.InetAddress address : all) {
            if (address instanceof java.net.Inet4Address) v4.add(address);
            else v6.add(address);
        }
        if (v4.isEmpty()) return all;
        v4.addAll(v6);
        return v4;
    };

    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(3);
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT, java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(READ_TIMEOUT, java.util.concurrent.TimeUnit.MILLISECONDS)
            .callTimeout(READ_TIMEOUT + CONNECT_TIMEOUT, java.util.concurrent.TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .retryOnConnectionFailure(true)
            .eventListener(Timing.EVENTS)
            .dns(IPV4_FIRST)
            .build();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());



    /**
     * 网络计时：把一次请求拆成 dns / connect / tls / 首字节 / 总耗时。
     *
     * <p>图集单张能到 20~28 秒，只有把时间落到具体阶段才知道是解析、握手还是传输慢。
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
    }


    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(16 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value == null ? 0 : value.getByteCount();
        }
    };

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
        String key = cacheKey(url, 0);
        return CACHE.get(key);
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
     * 页面退出时 {@link #cancelOwner(Object)} 会断开该页名下所有连接，否则队列里的预载会继续跑，
     * 退出后日志还在刷 image ok/fail。
     */
    public static void load(final Object owner, final String url, final Map<String, String> headers, final int maxDim,
                            final Object tag, final Callback callback) {
        final String clean = PictureUtil.stripHeaders(url);
        if (TextUtils.isEmpty(clean)) {
            if (callback != null) callback.onError("empty-url");
            return;
        }
        final String key = cacheKey(clean, maxDim);
        Bitmap cached = CACHE.get(key);
        if (cached != null && !cached.isRecycled()) {
            if (callback != null) callback.onSuccess(cached);
            return;
        }
        final int generation = generationOf(tag);
        final Entry entry = new Entry(callback, tag, generation);
        synchronized (LISTENERS) {
            java.util.List<Entry> waiting = LISTENERS.get(key);
            if (waiting != null) {
                waiting.add(entry);
                return;
            }
            java.util.List<Entry> fresh = new java.util.ArrayList<>();
            fresh.add(entry);
            LISTENERS.put(key, fresh);
        }
        EXECUTOR.execute(() -> {
            Bitmap bitmap = null;
            String reason = "";
            long start = System.currentTimeMillis();
            if (owner != null && ABANDONED.containsKey(owner)) {
                finish(key, null, "abandoned");
                return;
            }
            try {
                bitmap = fetch(owner, clean, headers, maxDim);
            } catch (Throwable e) {
                reason = e.getClass().getSimpleName() + ":" + e.getMessage();
            }
            long cost = System.currentTimeMillis() - start;
            if (bitmap != null) {
                CACHE.put(key, bitmap);
                SpiderDebug.log("picture", "image ok url=%s %dx%d ms=%d", clean, bitmap.getWidth(), bitmap.getHeight(), cost);
            } else {
                SpiderDebug.log("picture", "image fail url=%s reason=%s ms=%d", clean, reason, cost);
            }
            finish(key, bitmap, reason);
        });
    }

    private static void finish(String key, Bitmap bitmap, String reason) {
        final java.util.List<Entry> listeners;
        synchronized (LISTENERS) {
            listeners = LISTENERS.remove(key);
        }
        if (listeners == null) return;
        MAIN.post(() -> {
            for (Entry listener : listeners) {
                // 视图在下载期间被复用/销毁：这一份回调已经过期，贴上去只会串图或一直转圈
                if (listener.tag != null && generationOf(listener.tag) != listener.generation) continue;
                if (listener.callback == null) continue;
                if (bitmap != null && !bitmap.isRecycled()) {
                    if (!bitmap.isRecycled()) listener.callback.onSuccess(bitmap);
                } else {
                    listener.callback.onError(reason == null || reason.isEmpty() ? "no-bitmap" : reason);
                }
            }
        });
    }

    private static final class Entry {

        private final Callback callback;
        private final Object tag;
        private final int generation;

        private Entry(Callback callback, Object tag, int generation) {
            this.callback = callback;
            this.tag = tag;
            this.generation = generation;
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
     *
     * <p>没有这一步，退出看图页后队列里剩下的预载会继续下载，日志一直刷到几十秒后。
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

    private static String cacheKey(String url, int maxDim) {
        return maxDim + "|" + url;
    }

    /**
     * 下载一张图。用独立配好的 OkHttp 客户端：连接池 + HTTP/2 + TLS 会话复用。
     *
     * <p>对比过 HttpURLConnection：图集同属一个 CDN 主机，每张图都新建连接时握手要几秒，
     * 日志里常见 10s 连接超时、30s+ 才拿到一张；复用一条连接后同一批图基本是连续的。
     */
    private static Bitmap fetch(Object owner, String url, Map<String, String> headers, int maxDim) throws Exception {
        Bitmap bitmap = tryFetch(owner, url, headers, maxDim, true);
        if (bitmap == null) bitmap = tryFetch(owner, url, headers, maxDim, false);
        if (bitmap == null) throw new IllegalIOException("fetch failed");
        return bitmap;
    }

    private static Bitmap tryFetch(Object owner, String url, Map<String, String> headers, int maxDim, boolean firstPass) throws Exception {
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
        Call call = CLIENT.newCall(builder.build());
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
            return decode(data, maxDim == 0 ? null : maxDim);
        } finally {
            unregister(owner, call);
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
