package com.fongmi.android.tv.plugin.hiker;

import com.github.catvod.crawler.SpiderDebug;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 网页端（{@code /webplayer/hikerpic}）规则图的取图去重与短期缓存。
 *
 * <p>漫画图集的每张图都要「按图床取密文 + 跑规则自带解密脚本」，一张图在实机上动辄几十秒。
 * 浏览器一次只并发几条连接，但它会在滚动、重排、重试时重复请求同一张图；没有去重时
 * 同一张图会被并行取好几遍、解好几遍，连接配额被自己耗光，图集看起来就是一直黑着。
 *
 * <p>这里只做两件事：
 * <ul>
 *   <li><b>同一张图同一时刻只有一份加载</b>：后到的请求挂在同一份 FutureTask 上，取完共用结果；</li>
 *   <li><b>解完的明文短期留在内存</b>：滑动来回、图集重开不再重新取图重解密。</li>
 * </ul>
 * 不做磁盘缓存：这些响应本身带 {@code Cache-Control: max-age=86400}，持久缓存交给浏览器自己的
 * HTTP 缓存（同一台机、同一份 WebView），服务端再落一份只会多占一份存储。
 */
public final class HikerPicCache {

    private static final String TAG = "hiker";

    /**
     * 内存里最多留这么多明文图：漫画单张解密后常在 1~4MB，32MB 约盖住一屏多一点。
     * 电视端那批盒子堆内存小，留太大反而会把播放器挤出去，够「滑回去不用重取」就行。
     */
    private static final long MEM_LIMIT_BYTES = 32L * 1024L * 1024L;

    /** 取一张图的上限：超过就当作这一张失败，宁可让浏览器先去取别的图，也不整屏一起卡住。 */
    private static final long WAIT_SECONDS = 45;

    /** 预取只排队这么多张，滚动再快也不会把线程池堆满。 */
    private static final int PREFETCH_QUEUE = 12;

    private static final Map<String, byte[]> MEM = new LinkedHashMap<String, byte[]>(16, 0.75f, true) {
        private long bytes;

        @Override
        public byte[] put(String key, byte[] value) {
            byte[] old = super.put(key, value);
            if (old != null) bytes -= old.length;
            bytes += value.length;
            return old;
        }

        @Override
        public byte[] remove(Object key) {
            byte[] old = super.remove(key);
            if (old != null) bytes -= old.length;
            return old;
        }

        @Override
        public void clear() {
            super.clear();
            bytes = 0;
        }

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
            if (bytes <= MEM_LIMIT_BYTES) return false;
            bytes -= eldest.getValue().length;
            return true;
        }
    };

    private static final ConcurrentHashMap<String, FutureTask<byte[]>> IN_FLIGHT = new ConcurrentHashMap<>();

    /** 预取专用的小线程池：3 条足够填满浏览器那一屏，又不会把本来就慢的图床压得更慢。 */
    private static final ThreadPoolExecutor PREFETCH = new ThreadPoolExecutor(3, 3, 30, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(PREFETCH_QUEUE), new java.util.concurrent.ThreadFactory() {
        private final AtomicInteger seq = new AtomicInteger();

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "hiker-pic-prefetch-" + seq.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    }, new ThreadPoolExecutor.DiscardPolicy());

    private HikerPicCache() {
    }

    /** 取一张图（明文图片字节）。同一 key 并发进来只会真正加载一次。 */
    public interface Loader {
        byte[] load();
    }

    public static byte[] get(String key, Loader loader) {
        long start = System.currentTimeMillis();
        byte[] hit = memGet(key);
        if (hit != null) {
            SpiderDebug.log(TAG, "hikerPic 内存命中 len=%d cost=%dms", hit.length, System.currentTimeMillis() - start);
            return hit;
        }
        FutureTask<byte[]> task = new FutureTask<>(() -> {
            byte[] bytes = loader.load();
            if (bytes != null && bytes.length > 0) memPut(key, bytes);
            return bytes;
        });
        FutureTask<byte[]> running = IN_FLIGHT.putIfAbsent(key, task);
        boolean owner = running == null;
        if (owner) {
            task.run();
            IN_FLIGHT.remove(key, task);
        } else {
            task = running;
        }
        try {
            byte[] bytes = task.get(WAIT_SECONDS, TimeUnit.SECONDS);
            SpiderDebug.log(TAG, "hikerPic 取图完成 len=%d 合并=%s cost=%dms",
                    bytes == null ? 0 : bytes.length, String.valueOf(!owner), System.currentTimeMillis() - start);
            return bytes;
        } catch (TimeoutException e) {
            SpiderDebug.log(TAG, "hikerPic 取图超时（>%ds），本张失败 cost=%dms", WAIT_SECONDS, System.currentTimeMillis() - start);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException e) {
            SpiderDebug.log(TAG, "hikerPic 取图异常 err=%s", e.getCause() == null ? e.toString() : e.getCause().toString());
            return null;
        }
    }

    /**
     * 后台预取一张图：图集刚打开时先把首屏几张排上队，浏览器随后发出的请求就能直接命中或合并。
     * 已经在内存里、或者已经有一份请求在飞，就不再排（不会增加任何网络请求）。
     */
    public static void prefetch(String key, Loader loader) {
        if (key == null || key.isEmpty()) return;
        if (memGet(key) != null || IN_FLIGHT.containsKey(key)) return;
        try {
            PREFETCH.execute(() -> get(key, loader));
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "hikerPic 预取排队失败 err=%s", e.toString());
        }
    }

    private static byte[] memGet(String key) {
        if (key == null) return null;
        synchronized (MEM) {
            return MEM.get(key);
        }
    }

    private static void memPut(String key, byte[] value) {
        if (key == null || value == null) return;
        synchronized (MEM) {
            MEM.put(key, value);
        }
    }
}
