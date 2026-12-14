package com.fongmi.android.tv.ui.activity;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;

import androidx.viewbinding.ViewBinding;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.ActivityLegadoBookDetailBinding;
import com.fongmi.android.tv.reader.ReaderBook;
import com.fongmi.android.tv.reader.source.LegadoBookService;
import com.fongmi.android.tv.reader.source.LegadoSearchSession;
import com.fongmi.android.tv.reader.source.LegadoSource;
import com.fongmi.android.tv.reader.source.LegadoSourceStore;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.novel.ReaderToast;
import com.fongmi.android.tv.ui.web.WebReaderActivity;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 书源详情页。搜索/浏览点结果先到这里：
 * 显示简介、封面、目录数，可加入书架、可阅读、可换源。
 * 阅读本身不落书架；是否收藏由用户在这里或退出阅读时确认。
 */
public class LegadoBookDetailActivity extends BaseActivity implements LegadoSearchSession.Listener {

    private static final ExecutorService IO = Executors.newSingleThreadExecutor();

    private ActivityLegadoBookDetailBinding mBinding;
    private LegadoBookService.BookItem current;
    private LegadoBookService.BookDetail detail;
    private String groupKey = "";
    private int generation;
    private LegadoSearchSession searchSession;
    private AlertDialog sourceSearchDialog;
    private boolean searchingSources;

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityLegadoBookDetailBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        mBinding.back.setOnClickListener(v -> finish());
        mBinding.add.setOnClickListener(v -> addToShelf());
        mBinding.read.setOnClickListener(v -> openReader());
        mBinding.switchSource.setOnClickListener(v -> switchSource());

        Intent intent = getIntent();
        current = new LegadoBookService.BookItem();
        current.sourceId = intent.getStringExtra(LegadoSearchActivity.EXTRA_SOURCE_ID);
        current.bookUrl = intent.getStringExtra(LegadoSearchActivity.EXTRA_BOOK_URL);
        current.name = intent.getStringExtra(LegadoSearchActivity.EXTRA_BOOK_NAME);
        current.author = intent.getStringExtra(LegadoSearchActivity.EXTRA_BOOK_AUTHOR);
        current.coverUrl = intent.getStringExtra(LegadoSearchActivity.EXTRA_BOOK_COVER);
        current.intro = intent.getStringExtra(LegadoSearchActivity.EXTRA_BOOK_INTRO);
        groupKey = intent.getStringExtra(LegadoSearchActivity.EXTRA_GROUP_KEY);
        if (current.sourceId == null) current.sourceId = "";
        if (current.bookUrl == null) current.bookUrl = "";
        if (current.name == null) current.name = "";
        if (current.author == null) current.author = "";
        if (current.coverUrl == null) current.coverUrl = "";
        if (current.intro == null) current.intro = "";
        if (groupKey == null) groupKey = "";
        bindHeader();
        loadDetail(current);
    }

    private void bindHeader() {
        mBinding.name.setText(TextUtils.isEmpty(current.name) ? "未命名" : current.name);
        mBinding.author.setText(TextUtils.isEmpty(current.author) ? "作者未知" : current.author);
        LegadoSource source = LegadoSourceStore.get().find(current.sourceId);
        mBinding.source.setText(source == null ? "书源已删除" : source.displayName());
        mBinding.intro.setText(TextUtils.isEmpty(current.intro) ? "暂无简介" : current.intro);
        if (!TextUtils.isEmpty(current.coverUrl)) {
            Glide.with(this).load(current.coverUrl)
                    .placeholder(R.drawable.ic_logo)
                    .error(R.drawable.ic_logo)
                    .diskCacheStrategy(DiskCacheStrategy.ALL)
                    .into(mBinding.cover);
        } else {
            mBinding.cover.setImageResource(R.drawable.ic_logo);
        }
    }

    private void loadDetail(LegadoBookService.BookItem item) {
        LegadoSource source = LegadoSourceStore.get().find(item.sourceId);
        if (source == null) {
            ReaderToast.show(this, getString(R.string.reader_source_no_source));
            return;
        }
        int gen = ++generation;
        mBinding.loading.setVisibility(View.VISIBLE);
        mBinding.loadingText.setText("正在读取详情");
        IO.execute(() -> {
            try {
                LegadoBookService.BookDetail loaded = LegadoBookService.loadDetail(source, item);
                runOnUiThread(() -> {
                    if (gen != generation || isFinishing() || isDestroyed()) return;
                    detail = loaded;
                    current = item;
                    applyDetail(loaded);
                });
            } catch (Throwable e) {
                runOnUiThread(() -> {
                    if (gen != generation || isFinishing() || isDestroyed()) return;
                    mBinding.loading.setVisibility(View.GONE);
                    mBinding.chapters.setText("目录读取失败：" + message(e));
                    mBinding.read.setEnabled(false);
                    ReaderToast.show(LegadoBookDetailActivity.this, message(e));
                });
            }
        });
    }

    private void applyDetail(LegadoBookService.BookDetail loaded) {
        mBinding.loading.setVisibility(View.GONE);
        ReaderBook book = loaded.book;
        mBinding.name.setText(TextUtils.isEmpty(book.title) ? "未命名" : book.title);
        mBinding.author.setText(TextUtils.isEmpty(book.author) ? "作者未知" : book.author);
        mBinding.intro.setText(TextUtils.isEmpty(book.intro) ? "暂无简介" : book.intro);
        mBinding.chapters.setText("共 " + book.chapterCount() + " 章");
        LegadoSource source = LegadoSourceStore.get().find(book.sourceId);
        mBinding.source.setText(source == null ? "书源已删除" : source.displayName());
        if (!TextUtils.isEmpty(book.cover)) {
            Glide.with(this).load(book.cover)
                    .placeholder(R.drawable.ic_logo)
                    .error(R.drawable.ic_logo)
                    .diskCacheStrategy(DiskCacheStrategy.ALL)
                    .into(mBinding.cover);
        }
        boolean inShelf = LegadoBookService.findShelf(source, current) != null;
        mBinding.add.setText(inShelf ? "已在书架" : "加入书架");
        mBinding.read.setEnabled(book.chapterCount() > 0);
    }

    private void addToShelf() {
        if (detail == null || detail.book == null) return;
        LegadoSource source = LegadoSourceStore.get().find(detail.book.sourceId);
        if (LegadoBookService.findShelf(source, current) != null) {
            ReaderToast.show(this, getString(R.string.reader_source_in_shelf));
            return;
        }
        try {
            LegadoBookService.saveToShelf(detail.book);
            mBinding.add.setText("已在书架");
            ReaderToast.show(this, "已加入书架");
        } catch (Throwable e) {
            ReaderToast.show(this, message(e));
        }
    }

    private void openReader() {
        if (detail == null || detail.book == null || detail.book.chapterCount() == 0) {
            ReaderToast.show(this, "目录为空，暂时无法阅读");
            return;
        }
        WebReaderActivity.startPreview(this, detail.book);
    }

    private LegadoSearchSession.Group currentGroup() {
        if (searchSession == null) searchSession = LegadoSearchSession.get();
        LegadoSearchSession.Group group = searchSession.findGroup(groupKey);
        if (group == null && detail != null) {
            group = searchSession.findGroup(detail.book.title, detail.book.author);
        }
        return group;
    }

    private void switchSource() {
        LegadoSearchSession.Group group = currentGroup();
        if (group != null && group.sourceCount() > 1) {
            showSourceChooser(group);
            return;
        }
        searchOtherSources();
    }

    private void showSourceChooser(LegadoSearchSession.Group group) {
        List<LegadoBookService.BookItem> sources = group.sources();
        if (sources.size() <= 1) {
            ReaderToast.show(this, "没有找到其他书源");
            return;
        }
        String[] names = new String[sources.size()];
        for (int i = 0; i < sources.size(); i++) {
            LegadoBookService.BookItem item = sources.get(i);
            names[i] = item.sourceName + (TextUtils.isEmpty(item.lastChapter) ? "" : "  ·  " + item.lastChapter);
        }
        new AlertDialog.Builder(this)
                .setTitle("选择书源")
                .setItems(names, (d, which) -> {
                    LegadoBookService.BookItem item = sources.get(which);
                    if (!TextUtils.equals(item.bookUrl, current.bookUrl)) loadDetail(item);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** App 重启后进程内搜索缓存没了，按书名 + 作者重新搜，再给用户选源。 */
    private void searchOtherSources() {
        if (searchingSources || detail == null) return;
        String name = detail.book.title;
        if (TextUtils.isEmpty(name)) return;
        if (searchSession == null) searchSession = LegadoSearchSession.get();
        searchingSources = true;
        searchSession.addListener(this);
        sourceSearchDialog = new AlertDialog.Builder(this)
                .setTitle("正在搜索其他书源")
                .setMessage("按书名和作者重新搜索，可随时停止。")
                .setCancelable(false)
                .setNegativeButton("停止", (d, w) -> searchSession.stop())
                .setOnDismissListener(d -> {
                    if (searchingSources) searchSession.removeListener(this);
                })
                .show();
        searchSession.search(name, LegadoSourceStore.get().enabled());
    }

    @Override
    public void onSearchChanged(LegadoSearchSession.Snapshot snapshot) {
        if (!searchingSources) return;
        if (sourceSearchDialog != null && !snapshot.running) {
            searchingSources = false;
            searchSession.removeListener(this);
            if (sourceSearchDialog.isShowing()) sourceSearchDialog.dismiss();
            sourceSearchDialog = null;
            LegadoSearchSession.Group group = searchSession.findGroup(
                    detail == null ? "" : detail.book.title,
                    detail == null ? "" : detail.book.author);
            if (group != null) {
                groupKey = group.key;
                showSourceChooser(group);
            } else {
                ReaderToast.show(this, "没有找到其他书源");
            }
        }
    }

    private static String message(Throwable e) {
        if (e == null) return "";
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    @Override
    protected void onDestroy() {
        generation++;
        if (searchSession != null) searchSession.removeListener(this);
        super.onDestroy();
    }
}
