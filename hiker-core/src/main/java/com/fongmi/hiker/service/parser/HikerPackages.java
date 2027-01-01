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
        return delegate.get(name, start);
    }

    @Override
    public boolean has(String name, Scriptable start) {
        if ("".equals(path) && JAVA.equals(name)) return true;
        if (JAVA.equals(path) && "net".equals(name)) return true;
        if (NET.equals(path) && "URL".equals(name)) return true;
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
