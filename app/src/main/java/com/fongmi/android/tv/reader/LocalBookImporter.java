package com.fongmi.android.tv.reader;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 把本地 TXT / 内含多个 TXT 的 ZIP 导入书架。
 *
 * <p>ZIP 的结构按目录分两种语义：
 * <ul>
 *   <li>根目录下的每个文本文件 = 一本书（合集包的常见形态）；</li>
 *   <li>子文件夹里的多个文本文件 = 一本书的多个章节（文件夹名当书名，每个文件一章），
 *       不再把每一章都算成一本书 —— 那会把一部小说炸成几百上千本。</li>
 * </ul>
 *
 * <p>子文件夹书不复制正文、也不合并落盘：章节正文留在压缩包里，每章按条目名单独读取
 * （{@link ReaderBook#FORMAT_ZIPDIR}），导入时只扫目录并读每本第一章的开头用来识别作者。
 */
public final class LocalBookImporter {

    private static final int MAX_TEXT_BYTES = 20 * 1024 * 1024;
    private static final Pattern LEADING_NUMBER = Pattern.compile("^\\s*\\d+\\s*[、.．_\\-]\\s*");
    private static final Pattern BOOK_NAME = Pattern.compile("《([^》]{1,50})》");
    private static final Pattern AUTHOR = Pattern.compile("作\\s*者\\s*[:：]\\s*([^\\n\\r]{1,30})");
    private static final Pattern TEXT_ENTRY = Pattern.compile("(?i).+\\.(txt|html?)$");

    private LocalBookImporter() {
    }

    public record Result(List<ReaderBook> books, List<String> errors) {
    }

    public interface Progress {
        void onProgress(int percent, String message);
    }

    private interface BytesProgress {
        void onBytes(long read, long total);
    }

    public static Result importFile(String path) {
        return importFile(path, null);
    }

    public static Result importFile(String path, Progress progress) {
        List<ReaderBook> books = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        File file = new File(path == null ? "" : path);
        if (!file.isFile()) {
            errors.add("文件不存在：" + path);
            return new Result(books, errors);
        }
        String name = file.getName();
        String lower = name.toLowerCase(Locale.ROOT);
        try {
            if (lower.endsWith(".txt") || lower.endsWith(".html") || lower.endsWith(".htm")) {
                report(progress, 2, "正在读取 " + name);
                byte[] bytes = readFile(file, MAX_TEXT_BYTES, (read, total) ->
                        report(progress, 2 + (int) Math.min(58, read * 58 / Math.max(1, total)), "正在读取 " + name));
                if (bytes == null) {
                    errors.add(name + "：文件超过 20MB 或读取失败");
                } else {
                    report(progress, 62, "正在识别目录");
                    books.add(build(file.getAbsolutePath(), "", file.length(), stripExt(name), ReaderText.decode(bytes)));
                }
            } else if (lower.endsWith(".zip")) {
                importZip(file, books, errors, progress);
            } else if (lower.endsWith(".epub")) {
                report(progress, 10, "正在解析 EPUB");
                books.add(ReaderEpub.parse(file));
            } else {
                errors.add(name + "：暂只支持 TXT、内含 TXT 的 ZIP 或 EPUB");
            }
        } catch (Exception e) {
            errors.add(name + "：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
        if (!books.isEmpty()) {
            report(progress, 92, "正在保存书架");
            ReaderBookStore store = ReaderBookStore.get();
            for (ReaderBook book : books) {
                ReaderBook old = store.find(book.id);
                if (old != null) {
                    book.lastChapter = old.lastChapter;
                    book.lastAnchor = old.lastAnchor;
                    book.lastTotal = old.lastTotal;
                }
            }
            store.upsertAll(books);
        }
        report(progress, 100, "导入完成");
        return new Result(books, errors);
    }

    private static void importZip(File file, List<ReaderBook> books, List<String> errors, Progress progress) throws Exception {
        ZipFile zip = openZip(file);
        try {
            // 先按目录分组：根目录 = 一本书一个文件；子文件夹 = 一本书（文件是它的章）。
            java.util.Map<String, List<ZipEntry>> groups = new java.util.LinkedHashMap<>();
            int textCount = 0;
            long totalBytes = 0;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory() || entry.getName() == null || !TEXT_ENTRY.matcher(entry.getName()).matches()) continue;
                String folder = folderOf(entry.getName());
                groups.computeIfAbsent(folder, key -> new ArrayList<>()).add(entry);
                textCount++;
                if (entry.getSize() > 0) totalBytes += entry.getSize();
            }
            if (textCount == 0) {
                errors.add(file.getName() + "：压缩包里没有 TXT 文件");
                return;
            }
            int bookCount = countBooks(groups);
            final long total = totalBytes;
            report(progress, 2, "正在扫描压缩包，共 " + bookCount + " 本");
            long processed = 0;
            int done = 0;
            for (java.util.Map.Entry<String, List<ZipEntry>> group : groups.entrySet()) {
                String folder = group.getKey();
                List<ZipEntry> chapters = group.getValue();
                if (chapters.isEmpty()) continue;
                sortChapters(chapters);
                // 子文件夹一整个就是一个书；根目录的文件要逐个计数，所以放到下面的循环里加。
                if (!folder.isEmpty()) done++;
                String label = folder.isEmpty() ? stripExt(new File(chapters.get(0).getName()).getName()) + " 等 " + chapters.size() + " 本"
                        : folder + "（" + chapters.size() + " 章）";
                report(progress, zipPercent(processed, total, done, bookCount, 5), "正在读取 " + done + "/" + bookCount + "：" + label);
                if (folder.isEmpty()) {
                    // 根目录：一个文件一本书，正文整份读进来交给目录解析。
                    for (int i = 0; i < chapters.size(); i++) {
                        ZipEntry entry = chapters.get(i);
                        done++;
                        byte[] bytes = readForBook(zip, entry, errors, progress, processed, total, done, bookCount);
                        if (entry.getSize() > 0) processed += entry.getSize();
                        if (bytes == null) continue;
                        String base = stripExt(new File(entry.getName()).getName());
                        books.add(build(file.getAbsolutePath(), entry.getName(), entry.getSize(), base, ReaderText.decode(bytes)));
                    }
                    continue;
                }
                // 子文件夹：一章一个条目，正文不进内存也不再落盘，只读第一章开头认作者。
                if (chapters.size() == 1) {
                    ZipEntry entry = chapters.get(0);
                    byte[] bytes = readForBook(zip, entry, errors, progress, processed, total, done, bookCount);
                    if (entry.getSize() > 0) processed += entry.getSize();
                    if (bytes == null) continue;
                    books.add(build(file.getAbsolutePath(), entry.getName(), entry.getSize(),
                            stripExt(new File(entry.getName()).getName()), ReaderText.decode(bytes)));
                    continue;
                }
                books.add(buildZipDir(file.getAbsolutePath(), folder, chapters, readHead(zip, chapters.get(0))));
                for (ZipEntry chapter : chapters) if (chapter.getSize() > 0) processed += chapter.getSize();
            }
        } finally {
            try {
                zip.close();
            } catch (Exception ignore) {
            }
        }
    }

    /** 条目所在的目录（不含条目名本身）；根目录返回空串。 */
    private static String folderOf(String entryName) {
        int slash = entryName.lastIndexOf('/');
        return slash <= 0 ? "" : entryName.substring(0, slash);
    }

    /** 预计会导入多少本书：根目录文件各算一本，子文件夹各算一本。 */
    private static int countBooks(java.util.Map<String, List<ZipEntry>> groups) {
        int count = 0;
        for (java.util.Map.Entry<String, List<ZipEntry>> group : groups.entrySet()) {
            count += group.getKey().isEmpty() ? group.getValue().size() : 1;
        }
        return count;
    }

    /** 章节按文件名自然序排：01、02、10 要按数字大小排，不能按字典序排成 01、10、02。 */
    private static void sortChapters(List<ZipEntry> chapters) {
        chapters.sort((a, b) -> compareNatural(new File(a.getName()).getName(), new File(b.getName()).getName()));
    }

    static int compareNatural(String left, String right) {
        int i = 0, j = 0;
        while (i < left.length() && j < right.length()) {
            char a = left.charAt(i), b = right.charAt(j);
            if (Character.isDigit(a) && Character.isDigit(b)) {
                int ei = i, ej = j;
                while (ei < left.length() && Character.isDigit(left.charAt(ei))) ei++;
                while (ej < right.length() && Character.isDigit(right.charAt(ej))) ej++;
                String na = left.substring(i, ei), nb = right.substring(j, ej);
                long va = parseLong(na), vb = parseLong(nb);
                if (va != vb) return va < vb ? -1 : 1;
                if (na.length() != nb.length()) return na.length() < nb.length() ? -1 : 1;
                i = ei;
                j = ej;
                continue;
            }
            if (a != b) return a < b ? -1 : 1;
            i++;
            j++;
        }
        return Integer.compare(left.length() - i, right.length() - j);
    }

    private static long parseLong(String digits) {
        try {
            return Long.parseLong(digits);
        } catch (NumberFormatException e) {
            return Long.MAX_VALUE;
        }
    }

    private static byte[] readForBook(ZipFile zip, ZipEntry entry, List<String> errors, Progress progress,
                                      long processed, long total, int done, int bookCount) {
        if (entry.getSize() > MAX_TEXT_BYTES) {
            errors.add(entry.getName() + "：超过 20MB，已跳过");
            return null;
        }
        try {
            final String name = stripExt(new File(entry.getName()).getName());
            return readEntry(zip, entry, MAX_TEXT_BYTES, (read, entryTotal) ->
                    report(progress, zipPercent(processed + read, total, done, bookCount, 5), "正在读取 " + done + "/" + bookCount + "：" + name));
        } catch (Exception e) {
            errors.add(entry.getName() + "：读取失败（可能加密或损坏），已跳过");
            return null;
        }
    }

    /** 只读一本书第一章的开头几百字节，用来识别作者，不把整本正文拉进内存。 */
    private static String readHead(ZipFile zip, ZipEntry entry) {
        try (InputStream in = zip.getInputStream(entry)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int total = 0;
            int len;
            while (total < 4096 && (len = in.read(buffer)) > 0) {
                int take = Math.min(len, 4096 - total);
                out.write(buffer, 0, take);
                total += take;
            }
            return ReaderText.decode(out.toByteArray());
        } catch (Exception e) {
            return "";
        }
    }

    /** 子文件夹书：书指向压缩包内的目录，每章对应一个条目（条目名存在 ReaderChapter.variable）。 */
    private static ReaderBook buildZipDir(String path, String folder, List<ZipEntry> entries, String head) {
        ReaderBook book = new ReaderBook();
        book.id = sha1(path + "|" + folder + "/");
        book.type = ReaderBook.TYPE_LOCAL;
        book.path = path;
        book.entry = folder + "/";
        book.format = ReaderBook.FORMAT_ZIPDIR;
        long size = 0;
        for (ZipEntry entry : entries) {
            String name = new File(entry.getName()).getName();
            String title = stripExt(name);
            book.chapters.add(new ReaderChapter(title.isEmpty() ? ("第" + (book.chapters.size() + 1) + "章") : title.trim(),
                    0, 0, "", entry.getName()));
            if (entry.getSize() > 0) size += entry.getSize();
        }
        book.size = size;
        book.updatedAt = System.currentTimeMillis();
        String name = cleanName(new File(folder).getName());
        Matcher title = BOOK_NAME.matcher(name);
        book.title = title.find() ? title.group(1).trim() : name;
        String headText = head.length() > 600 ? head.substring(0, 600) : head;
        Matcher author = AUTHOR.matcher(headText);
        book.author = author.find() ? author.group(1).trim() : "";
        return book;
    }

    /** 中文 ZIP 常见 GBK 文件名；先用 UTF-8，出现替换字符再用 GBK 重新打开。 */
    private static ZipFile openZip(File file) throws Exception {
        ZipFile utf8 = new ZipFile(file, StandardCharsets.UTF_8);
        boolean garbled = false;
        Enumeration<? extends ZipEntry> entries = utf8.entries();
        while (entries.hasMoreElements()) {
            String name = entries.nextElement().getName();
            if (name != null && name.indexOf('\uFFFD') >= 0) {
                garbled = true;
                break;
            }
        }
        if (!garbled) return utf8;
        utf8.close();
        return new ZipFile(file, Charset.forName("GBK"));
    }

    private static ReaderBook build(String path, String entry, long size, String rawName, String text) {
        ReaderBook book = new ReaderBook();
        book.id = sha1(path + "|" + entry);
        book.type = ReaderBook.TYPE_LOCAL;
        book.path = path;
        book.entry = entry;
        book.format = entry.isEmpty() ? "txt" : "zip";
        book.size = size;
        book.updatedAt = System.currentTimeMillis();
        String name = cleanName(rawName);
        String head = text.length() > 600 ? text.substring(0, 600) : text;
        Matcher title = BOOK_NAME.matcher(name);
        book.title = title.find() ? title.group(1).trim() : name;
        Matcher author = AUTHOR.matcher(head);
        book.author = author.find() ? author.group(1).trim() : "";
        book.chapters = ReaderToc.parse(text);
        return book;
    }

    static String cleanName(String raw) {
        String name = raw == null ? "" : raw.trim();
        name = LEADING_NUMBER.matcher(name).replaceFirst("");
        Matcher book = BOOK_NAME.matcher(name);
        if (book.find()) return book.group(1).trim();
        return name.isEmpty() ? "未命名" : name;
    }

    private static String stripExt(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static int zipPercent(long bytes, long totalBytes, int done, int count, int start) {
        double progress = totalBytes > 0
                ? (double) bytes / totalBytes * 0.85
                : (double) done / Math.max(1, count) * 0.85;
        return Math.max(2, Math.min(90, start + (int) Math.round(progress * 100)));
    }

    private static void report(Progress progress, int percent, String message) {
        if (progress == null) return;
        progress.onProgress(Math.max(0, Math.min(100, percent)), message);
    }

    private static byte[] readFile(File file, int limit, BytesProgress progress) throws Exception {
        try (FileInputStream in = new FileInputStream(file)) {
            return read(in, limit, file.length(), progress);
        }
    }

    private static byte[] readEntry(ZipFile zip, ZipEntry entry, int limit, BytesProgress progress) throws Exception {
        try (InputStream in = zip.getInputStream(entry)) {
            return read(in, limit, entry.getSize(), progress);
        }
    }

    private static byte[] read(InputStream in, int limit, long totalBytes, BytesProgress progress) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        long knownTotal = totalBytes > 0 ? totalBytes : Math.max(1, limit);
        int len;
        while ((len = in.read(buffer)) > 0) {
            total += len;
            if (total > limit) return null;
            out.write(buffer, 0, len);
            if (progress != null) progress.onBytes(total, knownTotal);
        }
        return out.toByteArray();
    }

    static String sha1(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) out.append(String.format("%02x", b & 0xFF));
            return out.toString();
        } catch (Exception e) {
            return Integer.toHexString(value.hashCode());
        }
    }
}
