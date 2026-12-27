package com.fongmi.android.tv.ui.fragment;

import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.Product;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Filter;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Style;
import com.fongmi.android.tv.bean.Value;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.FragmentTypeBinding;
import com.fongmi.android.tv.model.SiteViewModel;
import com.fongmi.android.tv.setting.SiteViewSetting;
import com.fongmi.android.tv.ui.activity.HistoryResumeCoordinator;
import com.fongmi.android.tv.ui.activity.SearchActivity;
import com.fongmi.android.tv.ui.activity.VideoActivity;
import com.fongmi.android.tv.ui.adapter.VodAdapter;
import com.fongmi.android.tv.ui.base.BaseFragment;
import com.fongmi.android.tv.ui.custom.CustomScroller;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

public class TypeFragment extends BaseFragment implements CustomScroller.Callback, VodAdapter.OnClickListener, SwipeRefreshLayout.OnRefreshListener {

    /** 子类/榜档次 filter 组名：海阔源里「只是标签」的那一行（分类/热门/评书/榜单/我的、推荐榜/…）。 */
    private static final String SUB_CLASS_GROUP = "分类";

    /** 当前分类的筛选项（键是筛选组的 key，值是选中项的 v）：二级筛选条与筛选弹窗共用这一份。 */
    private HashMap<String, String> mExtends;
    private FragmentTypeBinding mBinding;
    private CustomScroller mScroller;
    private SiteViewModel mViewModel;
    private VodAdapter mAdapter;

    public static TypeFragment newInstance(String key, String typeId, Style style, HashMap<String, String> extend, boolean folder, int y) {
        return newInstance(key, typeId, style, extend, folder, y, -1, null, -1);
    }

    public static TypeFragment newInstance(String key, String typeId, Style style, HashMap<String, String> extend, boolean folder, int y, int historyResumeCid, String historyResumeKey, int historyResumeTargetCid) {
        Bundle args = new Bundle();
        args.putInt("y", y);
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

    private Style getStyle() {
        // 「视图设置」按源覆盖海报比例；文件夹列表保持列表形态，不受影响。
        return SiteViewSetting.apply(getKey(), getTypeId(), isFolder() ? Style.list() : getSite().getStyle(getArguments().getParcelable("style")));
    }

    private HashMap<String, String> getExtend() {
        return (HashMap<String, String>) getArguments().getSerializable("extend");
    }

    private int getY() {
        return getArguments().getInt("y");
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

    private boolean isHome() {
        return "home".equals(getTypeId());
    }

    private Site getSite() {
        return VodConfig.get().getSite(getKey());
    }

    private FolderFragment getParent() {
        return (FolderFragment) getParentFragment();
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return mBinding = FragmentTypeBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        mBinding.progressLayout.showProgress();
        mScroller = new CustomScroller(this);
        mExtends = getExtend();
        setRecyclerView();
        setViewModel();
        getVideo();
    }

    @Override
    protected void initEvent() {
        mBinding.swipeLayout.setOnRefreshListener(this);
        mBinding.recycler.addOnScrollListener(mScroller);
    }

    private void setRecyclerView() {
        mBinding.recycler.setTranslationY(-ResUtil.dp2px(getY()));
        mBinding.recycler.setHasFixedSize(true);
        setStyle(getStyle());
    }

    private void setStyle(Style style) {
        mBinding.recycler.setAdapter(mAdapter = new VodAdapter(this, style, Product.getSpec(requireActivity(), style)));
        mBinding.recycler.setLayoutManager(style.isList() ? new LinearLayoutManager(requireActivity()) : new GridLayoutManager(getContext(), Product.getColumn(requireActivity(), style)));
    }

    private void setViewModel() {
        mViewModel = new ViewModelProvider(this).get(SiteViewModel.class);
        mViewModel.getResult().observe(getViewLifecycleOwner(), this::setAdapter);
    }

    private void getHome() {
        // 首页形态（聚合听书的 番茄畅听 那一页）的子类 chip 也是「分类」组的一项：
        // 不带这份选中态，首页脚本根本不知道要切到哪个子类，点了等于没点。
        HashMap<String, String> extend = mExtends.isEmpty() ? null : new HashMap<>(mExtends);
        mAdapter.clear(() -> mViewModel.homeContent(extend));
    }

    private void getVideo() {
        mScroller.reset();
        mAdapter.clear(() -> {
            if (!mBinding.swipeLayout.isRefreshing()) mBinding.progressLayout.showProgress();
            if (isHome()) setAdapter(getParent().getResult());
            else getVideo(getTypeId(), "1");
        });
    }

    private void getVideo(String typeId, String page) {
        mViewModel.categoryContent(getKey(), typeId, page, true, mExtends);
    }

    private void setAdapter(Result result) {
        boolean first = mScroller.first();
        int size = result.getList().size();
        mBinding.progressLayout.showContent(first, size);
        mBinding.swipeLayout.setRefreshing(false);
        mScroller.endLoading(result);
        if (size > 0) addVideo(result);
        // 只在第一页重建：翻页回来的响应可能不带筛选组，跟着重建会把已经显示的条抹掉。
        if (first) refreshFilterStrip(result);
        applyFiltersFromResult(result);
        openDetailIfAsked(result);
    }

    /**
     * 规则这一页其实已经是详情（目录层直接给出了剧集/线路）时，响应里带 {@code open_detail}。
     * 宿主收到就按这条卡进详情，而不是把一张「共 N 集」的卡留在列表里等用户点——
     * 那种卡点开是直接起播，播放页返回时也没有详情页可回。
     *
     * <p>{@code Result.getOpenDetail()} 是消耗式的（读一次就清空），所以同一个 Result 被重复观察
     * （返回本页、配置变更）不会反复弹详情。
     */
    private void openDetailIfAsked(Result result) {
        String openDetail = result == null ? null : result.getOpenDetail();
        if (openDetail == null || openDetail.isEmpty()) return;
        if (result.getList().isEmpty()) return;
        Vod vod = result.getList().get(0);
        com.github.catvod.crawler.SpiderDebug.log("hiker", "原生列表收到详情形态，直接进详情 name=%s id=%s",
                vod.getName(), openDetail.length() > 64 ? openDetail.substring(0, 64) : openDetail);
        mBinding.recycler.post(() -> onItemClick(vod));
    }

    /**
     * 分类页自己 push 出来的筛选行：写回这个分类，筛选按钮与弹窗立刻可用。
     *
     * <p>海阔的筛选本来就是「进分类页现拉」：这一页把列表和筛选一起给出来。宿主这边跟它一致，
     * 不再为每个分类各预跑一次首页脚本（那等于进站先多点四五次请求，容易被站点当异常），
     * 而是分类页第一页回来时顺带写回，界面再刷一次筛选按钮的显隐。
     */
    private void applyFiltersFromResult(Result result) {
        if (result == null || result.getFilters() == null || result.getFilters().isEmpty()) return;
        List<Filter> groups = result.getFilters().get(getTypeId());
        if (groups == null || groups.isEmpty()) return;
        FolderFragment parent = getParent();
        Result home = parent == null ? null : parent.getResult();
        if (home == null || home.getTypes() == null) return;
        for (com.fongmi.android.tv.bean.Class type : home.getTypes()) {
            if (!getTypeId().equals(type.getTypeId())) continue;
            if (sameFilterKeys(type.getFilters(), groups)) return;
            type.setFilters(groups);
            parent.onFilterGroupsChanged();
            return;
        }
    }

    /** 只比分组键：翻页时每页都会带回同一份分组，没必要每页都刷界面。 */
    private boolean sameFilterKeys(List<Filter> a, List<Filter> b) {
        if (a == null || b == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!a.get(i).getKey().equals(b.get(i).getKey())) return false;
        return true;
    }

    /**
     * 顶部二级筛选条：只放「分类」这一组（本页的子类/榜档）。
     *
     * <p>为什么不放在列表里：这些条目本来只是标签，规则没给封面，排进海报墙就是一张张无图大卡，
     * 而且往下翻两下就被挤出屏幕。海阔本体里它们就固定在这一页顶上，点一下原地重算本页。
     *
     * <p>数据只有一个来源：响应里的筛选组（与「筛选」弹窗同一份），这里不再自己判「哪一行是标签」。
     */
    private void refreshFilterStrip(Result result) {
        LinearLayout row = mBinding.filterStripRow;
        row.removeAllViews();
        // 首页不加二级筛选条：首页那层只有第一屏、没有页码通路，占一条固定条反而暗示「能往下翻」。
        // 首页响应里的子类组仍照旧下发，要切换就走「筛选」入口，与分类页共用一个 setFilter。
        if (isHome()) {
            mBinding.filterStrip.setVisibility(View.GONE);
            return;
        }
        Filter group = pickSubClassGroup(result);
        if (group == null) {
            mBinding.filterStrip.setVisibility(View.GONE);
            return;
        }
        String selected = mExtends.get(group.getKey());
        LayoutInflater inflater = LayoutInflater.from(requireContext());
        for (Value value : group.getValue()) {
            String name = value.getN();
            if (TextUtils.isEmpty(name)) continue;
            TextView chip = (TextView) inflater.inflate(R.layout.adapter_type_dialog, row, false);
            chip.setText(name);
            chip.setSelected(selected != null && selected.equals(value.getV()));
            chip.setOnClickListener(v -> onStripChipClick(group.getKey(), value));
            row.addView(chip);
        }
        mBinding.filterStrip.setVisibility(row.getChildCount() == 0 ? View.GONE : View.VISIBLE);
    }

    /**
     * 响应里这一页的「分类」组；没有就返回 null（这一页没有子类标签）。
     *
     * <p>只按本页 tid 取，不放宽：分类页（{@code categoryContent}）、目录页（{@code DIR_ID}）、
     * 动态分类页（{@code CATE_ID}）都是以这一页自己的 type_id 为键下发的，取不到就是这一页没有，
     * 退一步「响应里只有一份就用它」会把别的分类的筛选串到这一页来。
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

    /**
     * 点条上的子类：与「筛选」弹窗走同一个入口 {@link #setFilter}，不另开一条执行路径。
     *
     * <p>点已选中的那一项等于取消（回到这一页的默认态）；值是空的不写进 extend（那是「全部」）。
     */
    private void onStripChipClick(String key, Value value) {
        boolean again = value.getV().equals(mExtends.get(key));
        Value pick = Value.create(value.getN(), value.getV());
        pick.setSelected(!again && !TextUtils.isEmpty(value.getV()));
        setFilter(key, pick);
    }

    private void addVideo(Result result) {
        Style style = SiteViewSetting.apply(getKey(), getTypeId(), result.getVod().getStyle(getStyle()));
        if (!style.equals(mAdapter.getStyle())) setStyle(style);
        mAdapter.addAll(result.getList(), this::checkMore);
    }

    private void checkMore() {
        mBinding.recycler.post(() -> {
            if (isHome()) return;
            mScroller.checkMore(mBinding.recycler);
        });
    }

    public void scrollToTop() {
        mBinding.recycler.smoothScrollToPosition(0);
    }

    public List<Filter> getFilters() {
        FolderFragment parent = getParent();
        if (parent == null || parent.getType() == null) return Collections.emptyList();
        List<Filter> filters = new ArrayList<>();
        for (Filter filter : parent.getType().getFilters()) filters.add(copyFilter(filter));
        return filters;
    }

    private Filter copyFilter(Filter filter) {
        Filter copy = filter.copy();
        Value selected = mExtends.containsKey(filter.getKey()) ? Value.create(mExtends.get(filter.getKey())) : null;
        for (Value value : copy.getValue()) value.setSelected(value.equals(selected));
        return copy;
    }

    public void setFilter(String key, Value value) {
        if (value.isSelected()) mExtends.put(key, value.getV());
        else mExtends.remove(key);
        onRefresh();
    }

    @Override
    public void onRefresh() {
        if (isHome()) getHome();
        else getVideo();
    }

    @Override
    public boolean onLoadMore(String page) {
        if (isHome()) return false;
        getVideo(getTypeId(), page);
        return true;
    }

    @Override
    public void onItemClick(Vod item) {
        if (item.isAction()) {
            com.fongmi.android.tv.content.ActionCardHelper.handleAction(requireActivity(), getKey(), item.getAction());
        } else if (item.isFolder()) {
            getParent().openFolder(item.getId(), mExtends);
        } else {
            if (getSite().isIndex()) {
                if (isHistoryResume()) HistoryResumeCoordinator.openSearch(requireActivity(), getHistoryResumeCid(), getHistoryResumeKey(), getHistoryResumeTargetCid(), item.getName());
                else SearchActivity.start(requireActivity(), item.getName());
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
        SearchActivity.start(requireActivity(), item.getName());
        return true;
    }
}
