package com.fongmi.android.tv.ui.fragment;

import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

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

    /** 当前分类的筛选项（键是筛选组的 key，值是选中项的 v）：筛选弹窗用这一份。 */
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

    /** 这一层是「点海报才推出来的目录页」：详情形态的判定只在这种层上做，首页/分类页不动。 */
    private boolean isPushedLayer() {
        return getArguments() != null && getArguments().getBoolean("pushed", false);
    }

    /** 这一层是「目录」还是「详情形态」已经判过了：只有点海报推出来的那一层才需要判。 */
    private boolean mShapeDecided;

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
        // 推出来的这一层先判形态（open_detail 是消耗式的，先取出来再交给 openDetailIfAsked）：
        // 是详情形态就一直不画那张「共 N 集」的卡，只留中间转圈，接着开详情并撤层；
        // 是普通目录才把列表放出来。首页/分类页本来就没藏过，这里直接可见。
        String openDetail = result == null ? null : result.getOpenDetail();
        boolean detailShape = openDetail != null && !openDetail.isEmpty();
        boolean deciding = isPushedLayer() && !mShapeDecided;
        if (deciding) mShapeDecided = true;
        if (deciding && detailShape) {
            // 目录层直接就是详情形态（歌单/专辑/听书/短剧）：保持中间转圈，不画那张「共 N 集」的卡，
            // 紧接着 openDetailIfAsked 会开详情并撤掉这一层，用户看到的是「点海报 → 详情」。
            mBinding.progressLayout.showProgress();
        } else {
            mBinding.progressLayout.showContent(first, size);
        }
        mBinding.swipeLayout.setRefreshing(false);
        mScroller.endLoading(result);
        if (size > 0) addVideo(result);
        applyFiltersFromResult(result);
        openDetailIfAsked(result, openDetail);
    }

    /**
     * 规则这一页其实已经是详情（目录层直接给出了剧集/线路）时，响应里带 {@code open_detail}。
     * 宿主收到就按这条卡进详情，而不是把一张「共 N 集」的卡留在列表里等用户点——
     * 那种卡点开是直接起播，播放页返回时也没有详情页可回。
     *
     * <p>{@code Result.getOpenDetail()} 是消耗式的（读一次就清空），所以同一个 Result 被重复观察
     * （返回本页、配置变更）不会反复弹详情。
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
            if (sameFilterContent(type.getFilters(), groups)) return;
            type.setFilters(groups);
            parent.onFilterGroupsChanged();
            return;
        }
    }

    /**
     * 比的是**分组内容**，不只是分组键。
     *
     * <p>翻页时每页都会带回同一份分组，那种情况没必要刷界面；但切换一级筛选后，本页的「分类」
     * 组键往往没变、里面的选项整排换了（河马短剧的子类 ≠ 七猫短剧的子类）。只比键的话这一页
     * 就判成「没变」，弹窗与二级筛选永远停在旧站点下的选项 —— 那正是动态刷新失效的根因。
     */
    private boolean sameFilterContent(List<Filter> a, List<Filter> b) {
        if (a == null || b == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            Filter x = a.get(i);
            Filter y = b.get(i);
            if (x == null || y == null) return false;
            if (!TextUtils.equals(x.getKey(), y.getKey())) return false;
            if (!TextUtils.equals(x.getName(), y.getName())) return false;
            if (!TextUtils.equals(x.getInit(), y.getInit())) return false;
            List<Value> vx = x.getValue() == null ? Collections.<Value>emptyList() : x.getValue();
            List<Value> vy = y.getValue() == null ? Collections.<Value>emptyList() : y.getValue();
            if (vx.size() != vy.size()) return false;
            for (int j = 0; j < vx.size(); j++) {
                Value px = vx.get(j);
                Value py = vy.get(j);
                if (px == null || py == null) return false;
                if (!TextUtils.equals(px.getN(), py.getN())) return false;
                if (!TextUtils.equals(px.getV(), py.getV())) return false;
            }
        }
        return true;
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

    /**
     * 筛选弹窗用的筛选项：**全部组都在**，本页子类/榜档那一组（组名「分类」）排在最后。
     *
     * <p>这里不再把「分类」组剔出去。剔出去的那一版等于把二级筛选从原生入口里拿掉了：
     * 用户点漏斗只能改站点/类型，子类还得另找地方点一次，同一件事两个入口、两条链路。
     * 现在只有一个入口（漏斗弹窗），两级都在里面，中间由弹窗自己画一条横线分开
     * （见 {@link #getFilterDividerName()}）。
     */
    public List<Filter> getFilters() {
        FolderFragment parent = getParent();
        if (parent == null || parent.getType() == null) return Collections.emptyList();
        List<Filter> filters = new ArrayList<>();
        Filter subClass = null;
        for (Filter filter : parent.getType().getFilters()) {
            if (filter == null) continue;
            if (SUB_CLASS_GROUP.equals(filter.getName())) subClass = filter;
            else filters.add(copyFilter(filter));
        }
        // 二级那一组固定压在最下面：弹窗按「一级在上、二级在下」的层级摆，顺序要稳住。
        if (subClass != null) filters.add(copyFilter(subClass));
        return filters;
    }

    /** 弹窗里在那一条（本页子类/榜档组）之前画横线；没有这一组时不画。 */
    public String getFilterDividerName() {
        return SUB_CLASS_GROUP;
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
