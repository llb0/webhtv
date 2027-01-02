package com.fongmi.hiker.service.parser;

import org.mozilla.javascript.NativeJavaClass;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;

import com.fongmi.hiker.compat.HikerLog;

/**
 * 规则脚本里 {@code Packages} / {@code java} 的转发器：只把 {@code java.net.URL} 换成宿主实现
 * （{@link HikerUrl}），其余每个名字原样交给原来的 Java 包对象。
 *
 * <p>为什么要换：规则不经过宿主 {@code fetch}，自己写 {@code new Packages.java.net.URL(u).openConnection()}，
 * 而 {@code openConnection()} 返回的是平台内部实现类，Rhino 要靠反射去调它 —— 这条路是否走得通
 * 由 Rhino 版本与平台内部类可见性决定（实测 rhino 1.7.13 在桌面直接 IllegalAccessException，
 * 1.8.1 正常），规则无从左右。换成宿主 public 类后，连接走宿主网络栈，顺带把请求打进日志。
 *
 * <p>只动这一个类名：{@code Packages.java.security.MessageDigest}、{@code Packages.javax.crypto.Cipher}、
 * {@code Packages.org.jsoup.parser.Parser} 这些规则重度依赖的包全部原样透传，
 * 转发失败一律回落原对象，绝不让替换本身成为新的失败点。
 */
public class HikerPackages extends ScriptableObject {

    private static final String JAVA = "java";
    private static final String NET = "java.net";
    /**
     * 规则与远程依赖库直接引用的海阔客户端类：宿主没有这些 Java 类，
     * 包路径下取到的是 NativeJavaPackage（属性是 object 不是函数），见 {@link HikerCompatClass}。
     * 值是「包路径 → 类名」，两个都按海阔的真实语义复刻。
     */
    private static final java.util.Map<String, String> COMPAT = new java.util.HashMap<>();

    static {
        COMPAT.put("com.example.hikerview.ui.browser.model", "UrlDetector");
        COMPAT.put("com.example.hikerview.service.parser", "PageParser");
    }

    private final Scriptable delegate;
    private final String path;

    public HikerPackages(Scriptable delegate, String path) {
        this.delegate = delegate;
        this.path = path == null ? "" : path;
    }

    /**
     * 在 scope 上装好替换：{@code Packages} 与顶层别名 {@code java} 都要换
     * （规则里 {@code java.net.URL} 与 {@code Packages.java.net.URL} 两种写法都常见）。
     */
    public static void install(Scriptable scope) {
        if (scope == null) return;
        try {
            Object packages = scope.get("Packages", scope);
            if (packages instanceof Scriptable) {
                ScriptableObject.putProperty(scope, "Packages", wrap(scope, (Scriptable) packages, ""));
            }
            Object java = scope.get(JAVA, scope);
            if (java instanceof Scriptable) {
                ScriptableObject.putProperty(scope, JAVA, wrap(scope, (Scriptable) java, JAVA));
            }
            // 规则的另一种写法是裸类路径 com.example.hikerview…（Rhino 隐式导入 com）：
            // 顶层 com 也换成转发器，兼容类的包路径才拦得住。
            Object com = scope.get("com", scope);
            if (com instanceof Scriptable) {
                ScriptableObject.putProperty(scope, "com", wrap(scope, (Scriptable) com, "com"));
            }
        } catch (Throwable e) {
            HikerLog.w("Packages 覆盖 java.net.URL 失败（规则照旧走原生 URL）：%s", e);
        }
    }

    private static HikerPackages wrap(Scriptable scope, Scriptable delegate, String path) {
        HikerPackages proxy = new HikerPackages(delegate, path);
        proxy.setParentScope(scope);
        proxy.setPrototype(ScriptableObject.getObjectPrototype(scope));
        return proxy;
    }

    @Override
    public String getClassName() {
        return "Packages";
    }

    @Override
    public Object get(String name, Scriptable start) {
        if ("".equals(path) && JAVA.equals(name)) return step(start, name, JAVA);
        if (JAVA.equals(path) && "net".equals(name)) return step(start, name, NET);
        if (NET.equals(path) && "URL".equals(name)) {
            // 必须是 NativeJavaClass 而不是 javaToJS(Class)：后者返回 NativeJavaObject，
            // 规则写 new Packages.java.net.URL(u) 会报 "…is not a function, it is object"。
            // 换成 NativeJavaClass 后 new 出来就是 new HikerUrl(u)，构造签名与原 URL 一致。
            return new NativeJavaClass(ScriptableObject.getTopLevelScope(start instanceof Scriptable ? start : this), HikerUrl.class);
        }
        String compat = COMPAT.get(path);
        if (compat != null && compat.equals(name)) return compatBridge(start, compat);
        Object child = delegate.get(name, start);
        // 兼容类的包路径要能一路走到底：Rhino 的 NativeJavaPackage 每取一段就会返回一个新的、
        // 没被代理的包对象，path 停在第一段的话特判永远命中不了。所以只把「通向兼容类」的那几段
        // 继续包转发器，其它包原样透传（java.security / javax.crypto / org.jsoup 不受影响）。
        if (child instanceof Scriptable) {
            String next = "".equals(path) ? name : path + "." + name;
            if (underCompat(next)) return wrap(start instanceof Scriptable ? start : this, (Scriptable) child, next);
        }
        return child;
    }

    /** {@code next} 是否还是某个兼容类包路径的前缀（等于它或比它浅）。 */
    private static boolean underCompat(String next) {
        if (next == null || next.isEmpty()) return false;
        for (String pkg : COMPAT.keySet()) {
            if (pkg.equals(next) || pkg.startsWith(next + ".")) return true;
        }
        return false;
    }

    /** 兼容类桥：其余类名照旧透传，只有规则真正依赖的那几个类换成语义复刻实现。 */
    private Object compatBridge(Scriptable start, String cls) {
        HikerCompatClass bridge = new HikerCompatClass(cls);
        Scriptable scope = ScriptableObject.getTopLevelScope(start instanceof Scriptable ? start : this);
        bridge.setParentScope(scope);
        bridge.setPrototype(ScriptableObject.getObjectPrototype(scope));
        return bridge;
    }

    @Override
    public boolean has(String name, Scriptable start) {
        if ("".equals(path) && JAVA.equals(name)) return true;
        if (JAVA.equals(path) && "net".equals(name)) return true;
        if (NET.equals(path) && "URL".equals(name)) return true;
        String compat = COMPAT.get(path);
        if (compat != null && compat.equals(name)) return true;
        String next = "".equals(path) ? name : path + "." + name;
        if (underCompat(next)) return true;
        return delegate.has(name, start);
    }

    @Override
    public Object[] getIds() {
        return delegate.getIds();
    }

    private Object step(Scriptable start, String name, String nextPath) {
        Object child = delegate.get(name, start);
        if (!(child instanceof Scriptable)) return child;
        return wrap(start instanceof Scriptable ? start : this, (Scriptable) child, nextPath);
    }
}
