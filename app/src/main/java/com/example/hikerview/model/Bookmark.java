package com.example.hikerview.model;

/**
 * 本体 {@code com.example.hikerview.model.Bookmark} 的最小兼容壳（source set：app/src/main，双端共用）。
 *
 * <p>规则弹窗（hikerPop）把每一项都包成这个对象再交给列表：{@code new Bookmark(); setTitle/setUrl/setIcon}
 * 之后在点击回调里读回 {@code getTitle()/getIcon()/getUrl()}。字段本身在宿主没有语义，
 * 只要 getter/setter 齐全、类型是 String/boolean，规则的读写就成立。
 */
public class Bookmark {

    private String title = "";
    private String url = "";
    private String icon = "";
    private String id = "";
    private boolean dir;

    public Bookmark() {
    }

    public String getTitle() {
        return title == null ? "" : title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getUrl() {
        return url == null ? "" : url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getIcon() {
        return icon == null ? "" : icon;
    }

    public void setIcon(String icon) {
        this.icon = icon;
    }

    public String getId() {
        return id == null ? "" : id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public boolean isDir() {
        return dir;
    }

    public void setDir(boolean dir) {
        this.dir = dir;
    }
}
