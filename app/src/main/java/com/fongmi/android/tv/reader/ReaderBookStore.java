package com.fongmi.android.tv.reader;

import com.fongmi.android.tv.App;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 书架元数据存储。书籍量大但只有目录与进度，落一个 JSON 文件即可。 */
public final class ReaderBookStore {

    private static final String FILE_NAME = "reader_books.json";
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private static ReaderBookStore instance;

    private final File file;
    private StoreData data;
    private boolean dirty;

    private ReaderBookStore() {
        file = new File(App.get().getFilesDir(), FILE_NAME);
    }

    public static synchronized ReaderBookStore get() {
        if (instance == null) instance = new ReaderBookStore();
        return instance;
    }

    public synchronized List<ReaderBook> books() {
        ensureLoaded();
        return new ArrayList<>(data.books);
    }

    public synchronized ReaderBook find(String id) {
        if (id == null || id.isEmpty()) return null;
        ensureLoaded();
        for (ReaderBook book : data.books) if (id.equals(book.id)) return book;
        return null;
    }

    public synchronized void upsert(ReaderBook book) {
        if (book == null || book.id == null || book.id.isEmpty()) return;
        ensureLoaded();
        data.books.removeIf(item -> book.id.equals(item.id));
        data.books.add(0, book);
        dirty = true;
        save();
    }

    /** 导入一批书时只落一次盘，避免几十本书反复重写 JSON。 */
    public synchronized void upsertAll(List<ReaderBook> books) {
        if (books == null || books.isEmpty()) return;
        ensureLoaded();
        List<ReaderBook> added = new ArrayList<>();
        for (ReaderBook book : books) {
            if (book == null || book.id == null || book.id.isEmpty()) continue;
            data.books.removeIf(item -> book.id.equals(item.id));
            added.add(book);
        }
        // 保持导入顺序：ZIP 里第一个 TXT 排在最前。
        data.books.addAll(0, added);
        dirty = true;
        save();
    }

    public synchronized void remove(String id) {
        ensureLoaded();
        if (data.books.removeIf(item -> id != null && id.equals(item.id))) {
            dirty = true;
            save();
        }
    }

    public synchronized void updateProgress(String id, int chapter, int anchor, int total) {
        ReaderBook book = find(id);
        if (book == null) return;
        book.lastChapter = Math.max(0, chapter);
        book.lastAnchor = Math.max(0, anchor);
        book.lastTotal = Math.max(0, total);
        book.updatedAt = System.currentTimeMillis();
        dirty = true;
        save();
    }

    public synchronized void rename(String id, String title) {
        ReaderBook book = find(id);
        if (book == null || title == null || title.trim().isEmpty()) return;
        book.title = title.trim();
        book.updatedAt = System.currentTimeMillis();
        dirty = true;
        save();
    }

    public synchronized boolean markOpen(String id) {
        ReaderBook book = find(id);
        if (book == null) return false;
        book.updatedAt = System.currentTimeMillis();
        dirty = true;
        save();
        return true;
    }

    private void ensureLoaded() {
        if (data != null) return;
        data = new StoreData();
        if (!file.isFile()) return;
        try (InputStreamReader reader = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            StoreData loaded = GSON.fromJson(reader, StoreData.class);
            if (loaded != null) {
                data = loaded;
                if (data.books == null) data.books = new ArrayList<>();
            }
        } catch (Exception ignore) {
            data = new StoreData();
        }
    }

    private void save() {
        if (!dirty) return;
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File temp = new File(file.getAbsolutePath() + ".tmp");
        try (OutputStreamWriter writer = new OutputStreamWriter(new FileOutputStream(temp), StandardCharsets.UTF_8)) {
            GSON.toJson(data, writer);
            dirty = false;
        } catch (Exception ignore) {
            return;
        }
        if (!temp.renameTo(file)) {
            // 某些文件系统不支持覆盖式 rename，退回先删再改名。
            if (file.delete()) temp.renameTo(file);
        }
    }

    public synchronized void flush() {
        if (data != null) save();
    }

    public synchronized List<ReaderBook> recent(int limit) {
        List<ReaderBook> list = books();
        Collections.sort(list, (a, b) -> Long.compare(b.updatedAt, a.updatedAt));
        return list.subList(0, Math.min(limit, list.size()));
    }

    static class StoreData {
        int version = 1;
        List<ReaderBook> books = new ArrayList<>();
    }
}
