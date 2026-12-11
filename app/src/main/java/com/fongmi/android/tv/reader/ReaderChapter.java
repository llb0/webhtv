package com.fongmi.android.tv.reader;

/** 一章：本地书用全文区间 [start, end)，在线书用 url 定位正文。 */
public record ReaderChapter(String title, int start, int end, String url) {

    public ReaderChapter(String title, int start, int end) {
        this(title, start, end, "");
    }

    public boolean remote() {
        return url != null && !url.isEmpty();
    }
}
