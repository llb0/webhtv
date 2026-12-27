package com.fongmi.android.tv.ui.fragment;

import android.annotation.SuppressLint;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.leanback.widget.ArrayObjectAdapter;
import androidx.leanback.widget.FocusHighlight;
import androidx.leanback.widget.HorizontalGridView;
import androidx.leanback.widget.ItemBridgeAdapter;
import androidx.leanback.widget.ListRow;
import androidx.leanback.widget.ListRowPresenter;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.Product;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Cache;
import com.fongmi.android.tv.bean.Filter;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Style;
import com.fongmi.android.tv.bean.Value;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.FragmentTypeBinding;
import com.fongmi.android.tv.model.SiteViewModel;
import com.fongmi.android.tv.setting.SiteViewSetting;
import com.fongmi.android.tv.ui.activity.CollectActivity;
import com.fongmi.android.tv.ui.activity.HistoryResumeCoordinator;
import com.fongmi.android.tv.ui.activity.HomeActivity;
import com.fongmi.android.tv.ui.activity.VideoActivity;
import com.fongmi.android.tv.ui.base.BaseFragment;
import com.fongmi.android.tv.ui.custom.CustomRowPresenter;
import com.fongmi.android.tv.ui.custom.CustomScroller;
import com.fongmi.android.tv.ui.custom.CustomSelector;
import com.fongmi.android.tv.ui.presenter.FilterPresenter;
import com.fongmi.android.tv.ui.presenter.VodPresenter;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.google.common.collect.Lists;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

public class TypeFragment extends BaseFragment implements CustomScroller.Callback, VodPresenter.OnClickListener, SwipeRefreshLayout.OnRefreshListener {

    /** 子类/榜档次 filter 组名：海阔源里「只是标签」的那一行（分类/热门/评书/榜单/我的、推荐榜/…）。 */
    private static final String SUB_CLASS_GROUP = "分类";

    /** 当前分类的筛选项（键是筛选组 key，值是选中项的 v）：顶部固定条与行内筛选行共用这一份。 */
    private HashMap<String, String> mExtends;
    private FragmentTypeBinding mBinding;
    private ArrayObjectAdapter mAdapter;
    private ArrayObjectAdapter mLast;
    private CustomScroller mScroller;
    private SiteViewModel mViewModel;
    private List<Filter> mFilters;
    private Integer pendingContentRow;
    private int contentFocusGeneration;
    private int scrollGeneration;
    private boolean headerVisible;
    private boolean filterVisible;

    public static TypeFragment newInstance(String key, String typeId, Style style, HashMap<String, String> extend, boolean folder) {
        return newInstance(key, typeId, style, extend, folder, -1, null, -1);
    }

    public static TypeFragment newInstance(String key, String typeId, Style style, HashMap<String, String> extend, boolean folder, int historyResumeCid, String historyResumeKey, int historyResumeTargetCid) {
        Bundle args = new Bundle();
        args.putString("key", key);
        args.putString("typeId", typeId);
        args.putBoolean("folder", folder);
        args.putParcelable("style", style);
        args.putSerializable("extend", extend);
        args.putInt("historyResumeCid", historyResumeCid);
        args.putString("historyResumeKey", historyResumeKey);
        args.putInt("historyResumeTargetCid", historyResumeTargetCid);
        TypeFragment fragment = new TypeFragment();
        fragment.setArguments(args);
        return fragment;
    }

    private String getKey() {
        return getArguments().getString("key");
    }

    private String getTypeId() {
        return getArguments().getString("typeId");
    }

    private boolean isFolder() {
        return getArguments().getBoolean("folder");
    }

    private int getHistoryResumeCid() {
        return getArguments().getInt("historyResumeCid", -1);
    }

    private String getHistoryResumeKey() {
        return getArguments().getString("historyResumeKey");
    }

    private int getHistoryResumeTargetCid() {
        return getArguments().getInt("historyResumeTargetCid", -1);
    }

    private boolean isHistoryResume() {
        return getHistoryResumeCid() >= 0 && getHistoryResumeTargetCid() >= 0 && getHistoryResumeKey() != null && !getHistoryResumeKey().isEmpty();
    }

    private Style getStyle() {
        // 「视图设置」按源覆盖海报比例；文件夹列表保持列表形态，不受影响。
        return SiteViewSetting.apply(getKey(), getTypeId(), isFolder() ? Style.list() : getSite().getStyle(getArguments().getParcelable("style")));
    }

    private HashMap<String, String> getExtend() {
        return (HashMap<String, String>) getArguments().getSerializable("extend");
    }

    private List<Filter> getFilter() {
        String typeId = getTypeId();
        if (!Cache.contains(typeId) && getParent() != null && getParent().getType() != null) typeId = getParent().getType().getTypeId();
        return Cache.copy(typeId);
    }

    private Site getSite() {
        return VodConfig.get().getSite(getKey());
    }

    private FolderFragment getParent() {
        return ((FolderFragment) getParentFragment());
    }

    /** 这一层是「点海报才推出来的目录页」：详情形态的判定只在这种层上做，首页/分类页不动。 */
    private boolean isPushedLayer() {
        return getArguments() != null && getArguments().getBoolean("pushed", false);
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return mBinding = FragmentTypeBinding.inflate(inflater, container, false);
    }

    /** 这一层是「目录」还是「详情形态」已经判过了：只有点海报推出来的那一层才需要判。 */
    private boolean mShapeDecided;

    @Override
    protected void initView() {
        mScroller = new CustomScroller(this);
        mExtends = getExtend();
        mFilters = getFilter();
        setRecyclerView();
        setViewModel();
        setFilters();
        getVideo();
    }

    @Override
    protected void initEvent() {
        mBinding.swipeLayout.setOnRefreshListener(this);
        mBinding.recycler.addOnScrollListener(mScroller);
    }

    @SuppressLint("RestrictedApi")
    private void setRecyclerView() {
        CustomSelector selector = new CustomSelector();
        selector.addPresenter(Vod.class, new VodPresenter(this, Style.list()));
        // 卡片行按到最左/最右时在本行内环跳到另一端。此前边界键交给 edgeListener 由 VodActivity 切到
        // 相邻分类，用户反馈"想继续在同列表里翻，不该整个分类换掉"，所以改走行内环绕。
        selector.addPresenter(ListRow.class, new CustomRowPresenter(ResUtil.dpOf(R.dimen.webhtv_size_tv_card_gap), this::onContentHorizontalEdge).setWrapFocus(true), VodPresenter.class);
        selector.addPresenter(ListRow.class, new CustomRowPresenter(8, FocusHighlight.ZOOM_FACTOR_NONE, HorizontalGridView.FOCUS_SCROLL_ALIGNED, true), FilterPresenter.class);
        mBinding.recycler.setAdapter(new ItemBridgeAdapter(mAdapter = new ArrayObjectAdapter(selector)));
        mBinding.recycler.setHeader(getActivity(), getParent().getScrollHeaderIds());
        mBinding.recycler.setHeaderVisibilityListener(getParent()::onScrollHeaderVisibilityChanged);
        mBinding.recycler.setVerticalSpacing(ResUtil.dp2px(16));
    }

    private void setViewModel() {
        mViewModel = new ViewModelProvider(this).get(SiteViewModel.class);
        mViewModel.getResult().observe(getViewLifecycleOwner(), this::setAdapter);
    }

    private void setFilters() {
        for (Filter filter : mFilters) {
            if (mExtends.containsKey(filter.getKey())) {
                filter.setSelected(mExtends.get(filter.getKey()));
            }
        }
    }

    private void setClick(ArrayObjectAdapter adapter, String key, Value item) {
        for (int i = 0; i < adapter.size(); i++) ((Value) adapter.get(i)).setSelected(item);
        adapter.notifyArrayItemRangeChanged(0, adapter.size());
        if (item.isSelected()) mExtends.put(key, item.getV());
        else mExtends.remove(key);
        onRefresh();
    }

    private void getVideo() {
        mLast = null;
        checkFilter();
        mScroller.reset();
        if ("home".equals(getTypeId())) {
            // 首页形态（聚合听书的 番茄畅听 那一页）选了子类（分类/热门/评书/榜单/我的）：
            // 缓存里那份是没带选中的默认页，必须带着选中态真取一次；没选就照旧用缓存，不多发请求。
            if (!mExtends.isEmpty()) {
                mAdapter.removeItems(0, mAdapter.size());
                mBinding.progressLayout.showProgress();
                mViewModel.homeContent(new HashMap<>(mExtends));
                return;
            }
            Result result = new Result();
            result.setList(HomeActivity.sRecommendCache);
            setAdapter(result);
            return;
        }
        getVideo(getTypeId(), "1");
    }

    private void getVideo(String typeId, String page) {
        mViewModel.categoryContent(getKey(), typeId, page, true, mExtends);
    }

    private void setAdapter(Result result) {
        boolean first = mScroller.first();
        boolean flag = mExtends.isEmpty();
        int size = result.getList().size();
        // 推出来的这一层先判形态（open_detail 是消耗式的，先取出来再交给 openDetailIfAsked）：
        // 是详情形态就一直不画那张「共 N 集」的卡，接着开详情并撤层；是普通目录才把列表放出来。
        String openDetail = result == null ? null : result.getOpenDetail();
        boolean detailShape = openDetail != null && !openDetail.isEmpty();
        boolean deciding = isPushedLayer() && !mShapeDecided;
        if (deciding) mShapeDecided = true;
        if (deciding && detailShape) {
            // 目录层直接就是详情形态（歌单/专辑/听书/短剧）：保持中间转圈，不画那张「共 N 集」的卡，
            // 紧接着 openDetailIfAsked 会开详情并撤掉这一层，用户看到的是「点海报 → 详情」。
            mBinding.progressLayout.showProgress();
        } else {
            mBinding.progressLayout.showContent(first & flag, size);
        }
        mBinding.swipeLayout.setRefreshing(false);
        mScroller.endLoading(result);
        // 只在第一页重建固定条：翻页回来的响应可能不带筛选组，跟着重建会把已经显示的条抹掉。
        if (first) refreshFilterStrip(result);
        applyFiltersFromResult(result);
        if (size > 0) {
            addVideo(result);
            applyPendingContentFocus();
        }
        if ("home".equals(getTypeId()) && HomeActivity.sPendingVideo != null) {
            Vod pending = HomeActivity.sPendingVideo;
            HomeActivity.sPendingVideo = null;
            mBinding.recycler.post(() -> onItemClick(pending));
            return;
        }
        openDetailIfAsked(result, openDetail);
    }

    /**
     * 规则这一页其实已经是详情（目录层直接给出了剧集/线路）时，响应里带 {@code open_detail}：
     * 收到就直接按这条卡进详情，不把一张「共 N 集」的卡留在列表里等用户点。
     * {@code Result.getOpenDetail()} 读一次即清空，重复观察不会反复弹详情。
     */
    private void openDetailIfAsked(Result result, String openDetail) {
        // open_detail 是消耗式的（读一次即清），所以判形态那次读到的值原样带过来；
        // 这里不再读一次——再读就是空串，详情永远开不起来。
        if (openDetail == null || openDetail.isEmpty()) return;
        if (result.getList().isEmpty()) return;
        Vod vod = result.getList().get(0);
        com.github.catvod.crawler.SpiderDebug.log("hiker", "原生列表收到详情形态，直接进详情 name=%s id=%s",
                vod.getName(), openDetail.length() > 64 ? openDetail.substring(0, 64) : openDetail);
        FolderFragment parent = getParent();
        // 这一层是「点海报才推出来的目录页」时，规则已经直接在目录层给出剧集/线路，宿主接着开详情，
        // 于是这层只会剩一张「共 N 集」的卡。开着它就等于多垫了一层：从详情返回落在这张卡上，
        // 还要再按一次返回才回列表。开详情的同时把这层撤掉，返回直接回列表。
        boolean dropLayer = isPushedLayer() && parent != null;
        mBinding.recycler.post(() -> {
            onItemClick(vod);
            if (dropLayer) parent.dropPushedLayer();
        });
    }

    private void addVideo(Result result) {
        Style style = SiteViewSetting.apply(getKey(), getTypeId(), result.getStyle(getStyle()));
        if (style.isList()) mAdapter.addAll(mAdapter.size(), result.getList());
        else addGrid(result.getList(), style);
        checkMore();
    }

    /**
     * 分类页自己 push 出来的筛选行：写回缓存，必要时补到列表顶部。
     *
     * <p>海阔的筛选是「进分类页现拉」的，宿主不再为每个分类各预跑一次首页脚本（那等于进站先多点
     * 四五次请求，容易被站点当成异常），而是跟着这一页的列表一起拿到。
     */
    private void applyFiltersFromResult(Result result) {
        if (result == null || result.getFilters() == null || result.getFilters().isEmpty()) return;
        List<Filter> groups = result.getFilters().get(getTypeId());
        if (groups == null || groups.isEmpty()) return;
        if (sameFilterKeys(mFilters, groups)) return;
        Cache.put(getTypeId(), groups);
        if (filterVisible) hideFilter();
        mFilters = Cache.copy(getTypeId());
        setFilters();
        if (filterVisible && !mFilters.isEmpty()) showFilter();
    }

    private boolean sameFilterKeys(List<Filter> a, List<Filter> b) {
        if (a == null || b == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!a.get(i).getKey().equals(b.get(i).getKey())) return false;
        return true;
    }

    private void checkMore() {
        if (mScroller.isDisable() || mAdapter.size() >= 5) return;
        mScroller.checkMore();
    }

    private boolean checkLastSize(List<Vod> items, Style style) {
        if (mLast == null || items.isEmpty()) return false;
        int size = Product.getColumn(style) - mLast.size();
        if (size == 0) return false;
        size = Math.min(size, items.size());
        mLast.addAll(mLast.size(), items.subList(0, size));
        addGrid(items.subList(size, items.size()), style);
        return true;
    }

    private void addGrid(List<Vod> items, Style style) {
        if (checkLastSize(items, style)) return;
        List<ListRow> rows = new ArrayList<>();
        VodPresenter presenter = new VodPresenter(this, style);
        for (List<Vod> part : Lists.partition(items, Product.getColumn(style))) {
            mLast = new ArrayObjectAdapter(presenter);
            mLast.addAll(0, part);
            rows.add(new ListRow(mLast));
        }
        mAdapter.addAll(mAdapter.size(), rows);
    }

    /**
     * 行内筛选行要显示的分组：去掉「分类」那一组。
     *
     * <p>「分类」（海阔源里的子类：分类/热门/评书/榜单/我的、推荐榜/完结榜/真人榜）固定在这一页顶上
     * {@code filterStrip}，同一组再进列表就是「同一个东西两处出现」，点哪边都别扭。
     */
    private List<Filter> rowFilters() {
        List<Filter> out = new ArrayList<>();
        for (Filter filter : mFilters) {
            if (filter != null && !SUB_CLASS_GROUP.equals(filter.getName())) out.add(filter);
        }
        return out;
    }

    /**
     * 顶部固定的二级筛选条：只放「分类」这一组（本页的子类/榜档）。
     *
     * <p>这些条目本来只是标签，规则没给封面；以前它们排在海报墙里，既是一张张无图大卡，
     * 往下翻两下又被挤出屏幕。海阔本体里它们固定在这一页顶上，点一下原地重算本页。
     *
     * <p>数据只有一个来源：响应里的筛选组（与行内筛选行同一份），这里不另判「哪一行是标签」。
     */
    private void refreshFilterStrip(Result result) {
        // 首页不加二级筛选条（首页那层只有第一屏、没有页码通路）：子类组仍照旧下发，切换走「筛选」入口。
        if ("home".equals(getTypeId())) {
            mBinding.filterStrip.setVisibility(View.GONE);
            mBinding.filterStrip.setAdapter(null);
            return;
        }
        Filter group = pickSubClassGroup(result);
        if (group == null) {
            mBinding.filterStrip.setVisibility(View.GONE);
            mBinding.filterStrip.setAdapter(null);
            return;
        }
        // 没有名字的选项（空占位）不画：条上出现一枚点不动的空白 chip 比没有更糟。
        List<Value> values = new ArrayList<>();
        for (Value value : group.getValue()) if (value != null && !value.getN().isEmpty()) values.add(value);
        if (values.isEmpty()) {
            mBinding.filterStrip.setVisibility(View.GONE);
            mBinding.filterStrip.setAdapter(null);
            return;
        }
        String key = group.getKey();
        if (mExtends.containsKey(key)) group.setSelected(mExtends.get(key));
        FilterPresenter presenter = new FilterPresenter(key);
        ArrayObjectAdapter strip = new ArrayObjectAdapter(presenter);
        presenter.setOnClickListener((clickKey, item) -> setClick(strip, clickKey, item));
        strip.setItems(values, null);
        mBinding.filterStrip.setAdapter(new ItemBridgeAdapter(strip));
        mBinding.filterStrip.setVisibility(View.VISIBLE);
    }

    /**
     * 响应里这一页的「分类」组；没有就返回 null（这一页没有子类标签）。
     *
     * <p>只按本页 tid 取，不放宽：三种会下挂筛选的页面（{@code categoryContent}、{@code DIR_ID}、
     * {@code CATE_ID}）都是以这一页自己的 type_id 为键，取不到就是这一页没有。
     */
    private Filter pickSubClassGroup(Result result) {
        if (result == null || result.getFilters() == null) return null;
        return findSubClass(result.getFilters().get(getTypeId()));
    }

    private Filter findSubClass(List<Filter> groups) {
        if (groups == null) return null;
        for (Filter group : groups) {
            if (group != null && SUB_CLASS_GROUP.equals(group.getName())) return group;
        }
        return null;
    }

    private ListRow getRow(Filter filter) {
        FilterPresenter presenter = new FilterPresenter(filter.getKey());
        ArrayObjectAdapter adapter = new ArrayObjectAdapter(presenter);
        presenter.setOnClickListener((key, item) -> setClick(adapter, key, item));
        adapter.setItems(filter.getValue(), null);
        return new ListRow(adapter);
    }

    private void showFilter() {
        List<ListRow> rows = new ArrayList<>();
        for (Filter filter : rowFilters()) rows.add(getRow(filter));
        mBinding.recycler.postDelayed(() -> mBinding.recycler.scrollToPosition(0), 48);
        mAdapter.addAll(0, rows);
    }

    private void hideFilter() {
        mAdapter.removeItems(0, rowFilters().size());
    }

    public void toggleFilter(boolean visible) {
        if (rowFilters().isEmpty()) return;
        this.filterVisible = visible;
        if (visible) showFilter();
        else hideFilter();
    }

    private void checkFilter() {
        int adapterSize = mAdapter.size();
        int filterSize = filterVisible ? rowFilters().size() : 0;
        if (adapterSize > filterSize) mAdapter.removeItems(filterSize, mAdapter.size() - filterSize);
        if (adapterSize == 0) mBinding.progressLayout.showProgress();
        else mBinding.swipeLayout.setRefreshing(true);
    }

    public boolean resetFilter() {
        if (mFilters.isEmpty()) return false;
        boolean changed = !mExtends.isEmpty();
        for (Filter filter : mFilters) {
            for (Value value : filter.getValue()) {
                if (value.isSelected()) changed = true;
                value.setSelected(false);
            }
        }
        mExtends.clear();
        if (changed) {
            // Rebuilding the rows is what makes the chips render as unselected; skip it when
            // nothing was selected so a no-op long press does not scroll the panel back to row 0.
            if (filterVisible) {
                hideFilter();
                showFilter();
            }
            onRefresh();
            Notify.show(R.string.filter_reset);
        }
        return changed;
    }

    public void onRefresh() {
        getVideo();
    }

    @Override
    public void onItemClick(Vod item) {
        if (item.isAction()) {
            com.fongmi.android.tv.content.ActionCardHelper.handleAction(requireActivity(), getKey(), item.getAction());
        } else if (item.isFolder()) {
            getParent().openFolder(item.getId(), mExtends);
            headerVisible = mBinding.recycler.isHeaderVisible();
        } else {
            if (getSite().isIndex()) {
                if (isHistoryResume()) HistoryResumeCoordinator.openSearch(requireActivity(), getHistoryResumeCid(), getHistoryResumeKey(), getHistoryResumeTargetCid(), item.getName());
                else CollectActivity.start(requireActivity(), item.getName());
            } else if (isHistoryResume()) {
                item.setSite(getSite());
                HistoryResumeCoordinator.openSelected(requireActivity(), getHistoryResumeCid(), getHistoryResumeKey(), getHistoryResumeTargetCid(), item);
            } else {
                VideoActivity.start(requireActivity(), getKey(), item, isFolder() ? item.getName() : null);
            }
        }
    }

    @Override
    public boolean onLongClick(Vod item) {
        if (item.isAction() || item.isFolder()) return false;
        CollectActivity.start(requireActivity(), item.getName());
        return true;
    }

    @Override
    public boolean onLoadMore(String page) {
        // 首页那层没有页码通路（也没有二级筛选条），不能再拿 "home" 当分类去走分类页取数。
        if ("home".equals(getTypeId())) return false;
        getVideo(getTypeId(), page);
        return true;
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (hidden) {
            scrollGeneration++;
            contentFocusGeneration++;
            pendingContentRow = null;
            mBinding.recycler.showHeader();
        } else {
            if (headerVisible) mBinding.recycler.showHeader();
            else mBinding.recycler.hideHeader();
            mBinding.recycler.requestFocus();
            applyPendingContentFocus();
        }
    }

    private void onContentHorizontalEdge(boolean towardEnd) {
        int contentRow = getContentRow();
        if (contentRow >= 0) getParent().onContentHorizontalEdge(contentRow, towardEnd);
    }

    private int getContentRow() {
        return mBinding.recycler.getSelectedPosition() - (filterVisible ? mFilters.size() : 0);
    }

    public boolean requestContentFocus() {
        if (mBinding == null || !mBinding.progressLayout.isContent() || mAdapter == null || mAdapter.size() == 0) return false;
        View child = mBinding.recycler.getFocusedChild();
        if (child == null && mBinding.recycler.getChildCount() > 0) child = mBinding.recycler.getChildAt(0);
        if (child != null) return child.requestFocus();
        return mBinding.recycler.requestFocus();
    }

    public void scrollContentToTop() {
        scrollContentToTop(++scrollGeneration);
    }

    public void scrollContentToTop(int generation) {
        if (mBinding == null || mAdapter == null) return;
        int target = filterVisible ? mFilters.size() : 0;
        scrollGeneration = generation;
        mBinding.recycler.post(() -> {
            if (generation != scrollGeneration || mBinding == null || mAdapter == null || mAdapter.size() <= target || !isVisible() || getParentFragment() == null || !getParentFragment().isVisible()) return;
            mBinding.recycler.showHeader();
            mBinding.recycler.scrollToPosition(target);
        });
    }

    public void requestContentFocus(int contentRow) {
        requestContentFocus(contentRow, contentFocusGeneration + 1);
    }

    public void requestContentFocus(int contentRow, int generation) {
        pendingContentRow = Math.max(0, contentRow);
        contentFocusGeneration = generation;
        applyPendingContentFocus();
    }

    public void clearContentFocusRequest() {
        pendingContentRow = null;
        contentFocusGeneration++;
        scrollGeneration++;
    }

    private void applyPendingContentFocus() {
        if (pendingContentRow == null || mBinding == null || mAdapter == null || !mBinding.progressLayout.isContent()) return;
        if (!isVisible() || getParentFragment() == null || !getParentFragment().isVisible()) return;
        int filterOffset = filterVisible ? mFilters.size() : 0;
        int contentCount = mAdapter.size() - filterOffset;
        if (contentCount <= 0) return;
        int target = filterOffset + Math.min(pendingContentRow, contentCount - 1);
        int generation = contentFocusGeneration;
        pendingContentRow = null;
        mBinding.recycler.showHeader();
        mBinding.recycler.setSelectedPosition(target, holder -> focusFirstCard(holder, generation));
    }

    private void focusFirstCard(RecyclerView.ViewHolder holder, int generation) {
        if (generation != contentFocusGeneration || !isVisible() || getParentFragment() == null || !getParentFragment().isVisible()) return;
        if (holder instanceof ItemBridgeAdapter.ViewHolder bridge && bridge.getViewHolder() instanceof ListRowPresenter.ViewHolder row) {
            HorizontalGridView grid = row.getGridView();
            if (grid.getAdapter() != null && grid.getAdapter().getItemCount() > 0) {
                grid.setSelectedPosition(0, item -> {
                    if (generation == contentFocusGeneration && isVisible() && getParentFragment() != null && getParentFragment().isVisible()) item.itemView.requestFocus();
                });
                return;
            }
        }
        holder.itemView.requestFocus();
    }

    @Override
    public void onDestroyView() {
        pendingContentRow = null;
        contentFocusGeneration++;
        scrollGeneration++;
        super.onDestroyView();
    }

}
