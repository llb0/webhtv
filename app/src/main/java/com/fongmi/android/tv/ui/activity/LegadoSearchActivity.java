package com.fongmi.android.tv.ui.activity;

import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.ui.novel.ReaderToast;
import com.fongmi.android.tv.databinding.ActivityLegadoSearchBinding;
import com.fongmi.android.tv.reader.ReaderBook;
import com.fongmi.android.tv.reader.source.LegadoBookService;
import com.fongmi.android.tv.reader.source.LegadoSource;
import com.fongmi.android.tv.reader.source.LegadoSourceStore;
import com.fongmi.android.tv.reader.source.LegadoTrace;
import com.fongmi.android.tv.ui.adapter.LegadoBookAdapter;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.web.WebReaderActivity;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 找书页：全源搜索，或从某个书源直接进源浏览。
 * 搜索结果按来源聚合，点书籍或“加入书架”会抓目录并落到现有书架。
 */
public class LegadoSearchActivity extends BaseActivity implements LegadoBookAdapter.OnClickListener {

    public static final String EXTRA_SOURCE_ID = "legadoSourceId";
    public static final String EXTRA_BROWSE = "legadoBrowse";

    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    // 书源搜索是网络请求集合，4 个线程会被几百个源拖死；提高到 24 个并改为“完成一个收一个”。
    private static final ExecutorService SEARCH_POOL = Executors.newFixedThreadPool(24);

    private ActivityLegadoSearchBinding mBinding;
    private LegadoBookAdapter mAdapter;
    private LegadoSource selectedSource;
    private List<LegadoBookService.Category> categories = new ArrayList<>();
    private int categoryIndex = -1;
    private int page;
    private int generation;
    private volatile boolean loading;
    // 全源搜索不能每次“加载更多”都从第一个源重跑，否则 25 秒预算每次都会停在同一批快源上。
    private final List<LegadoSource> searchSources = new ArrayList<>();
    private final java.util.Set<String> resultKeys = new java.util.LinkedHashSet<>();
    private int searchCursor;
    private String searchKeyword = "";
    private static final int SEARCH_BATCH = 32;

    public static Intent browseIntent(Context context, String sourceId) {
        Intent intent = new Intent(context, LegadoSearchActivity.class);
        intent.putExtra(EXTRA_SOURCE_ID, sourceId);
        intent.putExtra(EXTRA_BROWSE, true);
        return intent;
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityLegadoSearchBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        mAdapter = new LegadoBookAdapter(this);
        mBinding.recycler.setLayoutManager(new LinearLayoutManager(this));
        mBinding.recycler.setHasFixedSize(true);
        mBinding.recycler.setAdapter(mAdapter);
        mBinding.back.setOnClickListener(v -> finish());
        mBinding.search.setOnClickListener(v -> startSearch());
        mBinding.query.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                startSearch();
                return true;
            }
            return false;
        });
        mBinding.more.setOnClickListener(v -> loadPage(false));

        String sourceId = getIntent().getStringExtra(EXTRA_SOURCE_ID);
        boolean browse = getIntent().getBooleanExtra(EXTRA_BROWSE, false);
        if (browse && !TextUtils.isEmpty(sourceId)) {
            selectedSource = LegadoSourceStore.get().find(sourceId);
            if (selectedSource == null) {
                ReaderToast.show(this, getString(R.string.reader_source_no_source));
                finish();
                return;
            }
            mBinding.searchRow.setVisibility(View.GONE);
            mBinding.title.setText(selectedSource.displayName());
            loadCategories();
        } else {
            mBinding.categoryScroll.setVisibility(View.GONE);
            mBinding.query.requestFocus();
            mBinding.empty.setText(R.string.reader_source_search_hint);
            mBinding.empty.setVisibility(View.VISIBLE);
        }
    }

    private void loadCategories() {
        mBinding.loading.setVisibility(View.VISIBLE);
        mBinding.loadingText.setText(R.string.reader_source_searching);
        IO.execute(() -> {
            List<LegadoBookService.Category> list = LegadoBookService.categories(selectedSource);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                mBinding.loading.setVisibility(View.GONE);
                categories = list;
                mBinding.categories.removeAllViews();
                if (list.isEmpty()) {
                    mBinding.empty.setText(R.string.reader_source_explore_empty);
                    mBinding.empty.setVisibility(View.VISIBLE);
                    return;
                }
                mBinding.categoryScroll.setVisibility(View.VISIBLE);
                for (int i = 0; i < list.size(); i++) addCategoryChip(i, list.get(i).name);
                selectCategory(0, true);
            });
        });
    }

    private void addCategoryChip(int index, String name) {
        TextView chip = new TextView(this);
        chip.setText(name);
        chip.setTextSize(14);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(dp(14), 0, dp(14), 0);
        chip.setMinHeight(dp(38));
        chip.setBackgroundResource(R.drawable.selector_reader_focus);
        chip.setClickable(true);
        chip.setFocusable(true);
        chip.setOnClickListener(v -> selectCategory(index, true));
        mBinding.categories.addView(chip, new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));
        if (index > 0) ((android.widget.LinearLayout.LayoutParams) chip.getLayoutParams()).setMarginStart(dp(8));
    }

    private void selectCategory(int index, boolean load) {
        if (index < 0 || index >= categories.size()) return;
        categoryIndex = index;
        for (int i = 0; i < mBinding.categories.getChildCount(); i++) {
            View child = mBinding.categories.getChildAt(i);
            if (!(child instanceof TextView)) continue;
            boolean active = i == index;
            ((TextView) child).setTextColor(active ? colorPrimary() : colorOnSurfaceVariant());
            ((TextView) child).setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        if (load) {
            page = 0;
            resultKeys.clear();
            mAdapter.clear();
            loadPage(true);
        }
    }

    private void startSearch() {
        if (selectedSource != null) return;
        String keyword = mBinding.query.getText() == null ? "" : mBinding.query.getText().toString().trim();
        if (TextUtils.isEmpty(keyword)) {
            ReaderToast.show(this, getString(R.string.reader_source_search_hint));
            return;
        }
        searchKeyword = keyword;
        searchSources.clear();
        searchSources.addAll(LegadoSourceStore.get().enabled());
        searchCursor = 0;
        resultKeys.clear();
        page = 0;
        mAdapter.clear();
        loadPage(true);
    }

    private void loadPage(boolean reset) {
        if (loading) return;
        if (selectedSource != null) {
            if (categoryIndex < 0 || categoryIndex >= categories.size()) return;
            loadBrowsePage(reset);
        } else {
            loadSearchPage(reset);
        }
    }

    private void loadSearchPage(boolean reset) {
        String keyword = searchKeyword;
        if (TextUtils.isEmpty(keyword)) return;
        loading = true;
        int gen = ++generation;
        if (reset) {
            searchCursor = 0;
            page = 1;
        }
        prepareLoading(reset);
        final int batchStart = searchCursor;
        final int batchEnd = Math.min(searchSources.size(), batchStart + SEARCH_BATCH);
        if (batchStart >= searchSources.size()) {
            loading = false;
            mBinding.loading.setVisibility(View.GONE);
            mBinding.more.setVisibility(View.GONE);
            return;
        }
        searchCursor = batchEnd;
        final int requestPage = page;
        LegadoTrace.stage("search-batch", null, "range=" + batchStart + "-" + batchEnd + "/" + searchSources.size() + " page=" + requestPage);
        IO.execute(() -> {
            List<LegadoSource> sources = new ArrayList<>(searchSources.subList(batchStart, batchEnd));
            if (sources.isEmpty()) {
                finishLoad(gen, reset, new ArrayList<>(), "没有启用的书源", searchCursor < searchSources.size());
                return;
            }

            // 之前 invokeAll(tasks, 30s) 是“所有书源合计 30 秒”，排在后面的几百个源会被直接取消。
            // 现在改成完成队列：哪个源先返回就先收，给整体搜索一个时间预算，未完成的源单独取消。
            ExecutorCompletionService<SearchResult> completion =
                    new ExecutorCompletionService<>(SEARCH_POOL);
            List<Future<SearchResult>> futures = new ArrayList<>();
            int skipped = 0;
            for (LegadoSource source : sources) {
                if (source == null || TextUtils.isEmpty(source.searchUrl)) {
                    skipped++;
                    continue;
                }
                futures.add(completion.submit(() -> {
                    try {
                        return new SearchResult(source, LegadoBookService.search(source, keyword, requestPage), null);
                    } catch (Throwable e) {
                        return new SearchResult(source, new ArrayList<>(), message(e));
                    }
                }));
            }
            if (futures.isEmpty()) {
                finishLoad(gen, reset, new ArrayList<>(),
                        skipped + " 个书源没有搜索地址", searchCursor < searchSources.size());
                return;
            }

            List<LegadoBookService.BookItem> books = new ArrayList<>();
            int failed = 0;
            int completed = 0;
            long deadline = System.currentTimeMillis() + 25_000L;
            for (int i = 0; i < futures.size(); i++) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) {
                    failed += futures.size() - i;
                    break;
                }
                try {
                    Future<SearchResult> future = completion.poll(remain, TimeUnit.MILLISECONDS);
                    if (future == null) {
                        failed += futures.size() - i;
                        break;
                    }
                    SearchResult result = future.get();
                    completed++;
                    if (result == null) continue;
                    if (result.error != null) {
                        failed++;
                        LegadoTrace.fail("search-source", result.source, null, new IllegalStateException(result.error));
                    }
                    books.addAll(result.items);
                } catch (Throwable e) {
                    failed++;
                }
            }
            for (Future<SearchResult> future : futures) {
                if (!future.isDone()) future.cancel(true);
            }
            String note = null;
            if (skipped > 0 || failed > 0) {
                note = "已处理 " + completed + " 个，"
                        + (skipped > 0 ? skipped + " 个无搜索地址" : "")
                        + (skipped > 0 && failed > 0 ? "，" : "")
                        + (failed > 0 ? failed + " 个超时或失败" : "");
            }
            finishLoad(gen, reset, dedupe(books), note, searchCursor < searchSources.size());
        });
    }

    private void loadBrowsePage(boolean reset) {
        LegadoBookService.Category category = categories.get(categoryIndex);
        loading = true;
        int gen = ++generation;
        int next = reset ? 1 : page + 1;
        page = next;
        prepareLoading(reset);
        IO.execute(() -> {
            try {
                List<LegadoBookService.BookItem> books = LegadoBookService.explore(selectedSource, category.url, next);
                finishLoad(gen, reset, books, null, !books.isEmpty());
            } catch (Throwable e) {
                finishLoad(gen, reset, new ArrayList<>(), message(e), false);
            }
        });
    }

    private void prepareLoading(boolean reset) {
        if (reset) {
            mAdapter.clear();
            mBinding.empty.setVisibility(View.GONE);
        }
        mBinding.more.setVisibility(View.GONE);
        mBinding.loading.setVisibility(View.VISIBLE);
        mBinding.loadingProgress.setIndeterminate(true);
        mBinding.loadingText.setText(R.string.reader_source_searching);
    }

    private void finishLoad(int gen, boolean reset, List<LegadoBookService.BookItem> books, String error, boolean sourceHasMore) {
        runOnUiThread(() -> {
            if (gen != generation || isFinishing() || isDestroyed()) return;
            loading = false;
            mBinding.loading.setVisibility(View.GONE);
            List<LegadoBookService.BookItem> fresh = new ArrayList<>();
            for (LegadoBookService.BookItem item : books) {
                if (item == null) continue;
                if (resultKeys.add(item.sourceId + "|" + item.bookUrl)) fresh.add(item);
            }
            mAdapter.append(fresh);
            if (mAdapter.size() == 0) {
                if (error == null) mBinding.empty.setText(R.string.reader_source_search_empty);
                else mBinding.empty.setText(error);
                mBinding.empty.setVisibility(View.VISIBLE);
                mBinding.more.setVisibility(sourceHasMore ? View.VISIBLE : View.GONE);
            } else {
                mBinding.empty.setVisibility(View.GONE);
                mBinding.more.setVisibility(sourceHasMore ? View.VISIBLE : View.GONE);
            }
            if (reset) {
                mBinding.recycler.post(() -> {
                    View first = mBinding.recycler.getLayoutManager() == null ? null
                            : ((LinearLayoutManager) mBinding.recycler.getLayoutManager()).findViewByPosition(0);
                    if (first != null) first.requestFocus();
                });
            }
        });
    }

    private static List<LegadoBookService.BookItem> dedupe(List<LegadoBookService.BookItem> books) {
        Map<String, LegadoBookService.BookItem> map = new LinkedHashMap<>();
        for (LegadoBookService.BookItem item : books) {
            if (item == null) continue;
            map.put(item.sourceId + "|" + item.bookUrl, item);
        }
        return new ArrayList<>(map.values());
    }

    @Override
    public void onItemClick(LegadoBookService.BookItem item) {
        addToShelf(item, true);
    }

    @Override
    public void onAddClick(LegadoBookService.BookItem item) {
        addToShelf(item, false);
    }

    private void addToShelf(LegadoBookService.BookItem item, boolean open) {
        if (item == null) return;
        LegadoSource source = LegadoSourceStore.get().find(item.sourceId);
        if (source == null) {
            ReaderToast.show(this, getString(R.string.reader_source_no_source));
            return;
        }
        ReaderToast.show(this, getString(R.string.reader_source_loading_book));
        IO.execute(() -> {
            try {
                ReaderBook existing = LegadoBookService.findShelf(source, item);
                ReaderBook book = existing == null ? LegadoBookService.addToShelf(source, item) : existing;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    ReaderToast.show(this, getString(existing == null ? R.string.reader_source_added : R.string.reader_source_in_shelf));
                    if (open) {
                        Intent intent = new Intent(this, WebReaderActivity.class);
                        intent.putExtra(WebReaderActivity.EXTRA_READER_BOOK_ID, book.id);
                        intent.putExtra(WebReaderActivity.EXTRA_READER_CHAPTER, book.lastChapter);
                        startActivity(intent);
                    }
                });
            } catch (Throwable e) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    ReaderToast.show(this, getString(R.string.reader_source_add_failed, message(e)));
                });
            }
        });
    }

    private static String message(Throwable e) {
        if (e == null) return "";
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private int colorPrimary() {
        return themeColor(android.R.attr.textColorPrimary, 0xFF4A90D9);
    }

    private int colorOnSurfaceVariant() {
        return themeColor(android.R.attr.textColorSecondary, 0xFF888888);
    }

    private int themeColor(int attr, int fallback) {
        android.content.res.TypedArray array = getTheme().obtainStyledAttributes(new int[]{attr});
        try {
            return array.getColor(0, fallback);
        } finally {
            array.recycle();
        }
    }

    @Override
    protected void onDestroy() {
        generation++;
        super.onDestroy();
    }

    private static final class SearchResult {
        final LegadoSource source;
        final List<LegadoBookService.BookItem> items;
        final String error;

        SearchResult(LegadoSource source, List<LegadoBookService.BookItem> items, String error) {
            this.source = source;
            this.items = items == null ? new ArrayList<>() : items;
            this.error = error;
        }
    }
}
