package com.fongmi.hiker.service.parser;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;

/**
 * 规则脚本里 {@code Packages.java.net.URL} 的替身：只负责解析地址、把连接交给
 * {@link HikerUrlConnection}（宿主网络栈）。
 *
 * <p>为什么不用真的 {@code java.net.URL}：它的 {@code openConnection()} 返回平台内部实现类，
 * Rhino 反射调用会被模块/可见性挡住（见 {@link HikerUrlConnection} 的说明）。
 * 本类是 public 普通类，Rhino 可以自由调用，规则侧写法完全不变。
 *
 * <p>地址解析用 {@link URI}，失败时退回按字符串保留：规则常把不规范的地址直接塞进来，
 * 抛异常反而不如「原样留着、让请求自己报错」好用。
 */
public class HikerUrl {

    private final String spec;
    private final URI uri;

    public HikerUrl(String spec) {
        this.spec = spec == null ? "" : spec;
        this.uri = parse(this.spec);
    }

    public HikerUrl(HikerUrl base, String spec) {
        this(resolve(base == null ? "" : base.spec, spec));
    }

    public HikerUrl(String protocol, String host, String file) {
        this(protocol + "://" + host + (file == null ? "" : file));
    }

    public HikerUrl(String protocol, String host, int port, String file) {
        this(protocol + "://" + host + (port > 0 ? ":" + port : "") + (file == null ? "" : file));
    }

    public HikerUrlConnection openConnection() {
        return new HikerUrlConnection(spec);
    }

    public InputStream openStream() throws IOException {
        return openConnection().getInputStream();
    }

    public String getProtocol() {
        return uri != null ? uri.getScheme() : "";
    }

    public String getHost() {
        return uri != null && uri.getHost() != null ? uri.getHost() : "";
    }

    public int getPort() {
        return uri != null ? uri.getPort() : -1;
    }

    public int getDefaultPort() {
        String scheme = getProtocol();
        if ("https".equalsIgnoreCase(scheme)) return 443;
        if ("http".equalsIgnoreCase(scheme)) return 80;
        return -1;
    }

    public String getPath() {
        return uri != null && uri.getPath() != null ? uri.getPath() : "";
    }

    public String getQuery() {
        return uri != null && uri.getQuery() != null ? uri.getQuery() : "";
    }

    public String getRef() {
        return uri != null && uri.getFragment() != null ? uri.getFragment() : "";
    }

    public String getAuthority() {
        return uri != null && uri.getAuthority() != null ? uri.getAuthority() : "";
    }

    public String getUserInfo() {
        return uri != null && uri.getUserInfo() != null ? uri.getUserInfo() : "";
    }

    public String getFile() {
        return getPath() + (getQuery().isEmpty() ? "" : "?" + getQuery());
    }

    public String getExternalForm() {
        return spec;
    }

    public URI toURI() {
        return uri;
    }

    public Object getContent() {
        return spec;
    }

    @Override
    public String toString() {
        return spec;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof HikerUrl && spec.equals(((HikerUrl) other).spec);
    }

    @Override
    public int hashCode() {
        return spec.hashCode();
    }

    private static URI parse(String spec) {
        try {
            return new URI(spec);
        } catch (Exception e) {
            return null;
        }
    }

    private static String resolve(String base, String spec) {
        if (spec == null) return base;
        try {
            return new URI(base).resolve(spec).toString();
        } catch (Exception e) {
            return spec;
        }
    }
}
