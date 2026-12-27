package com.fongmi.android.tv.ui.fragment;

import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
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
    /** 上一次条的内容签名：内容没变就不重建，切换筛选后子类那一层变了才重建。 */
    private String mStripSig;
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
        // 条要跟着筛选一起变：切换站点/类型后本页重算，二级筛选那一段要换成新站点下的子类，
        // 所以每次响应都进来，由 refreshFilterStrip 自己按内容签名决定要不要重建。
        refreshFilterStrip(result, first);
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
     * 顶部这一块：**上下两层**，中间一条横线分隔。
     *
     * <p>上层是一级筛选（站点/平台、类型/地区/年份等组），下层是二级筛选（本页子类/榜档）。
     * 为什么不做成左右并排：一级那一层最左往往就是组名/「全部」这类标题，横向并在一起时
     * 两级连成一条，看不出谁在谁下面，也分不清哪一段是站点、哪一段是子类。
     *
     * <p>不是新增入口 —— 二级筛选条本来就是筛选在这一页的入口形态，两者是同一个入口的两层。
     * 层级必须跟规则一致，否则选了站点还是拿旧的类型去取，切换不了。
     *
     * <p>切换筛选后本页重算，下层要换成新站点下的子类：所以每次响应都进来，
     * 用内容签名（组键 + 选项 + 当前选中值）决定要不要重建；签名没变就只是刷新选中态，不闪。
     */
    private void refreshFilterStrip(Result result, boolean first) {
        LinearLayout strip = mBinding.filterStrip;
        // 首页不加二级筛选条：首页那层只有第一屏、没有页码通路，占一条固定条反而暗示「能往下翻」。
        // 首页响应里的子类组仍照旧下发，要切换就走「筛选」入口，与分类页共用一个 setFilter。
        if (isHome()) {
            mStripSig = null;
            strip.removeAllViews();
            strip.setVisibility(View.GONE);
            return;
        }
        List<Filter> upper = stripUpperGroups(result);
        Filter sub = stripSubGroup(result);
        if (upper.isEmpty() && isEmptyGroup(sub)) {
            // 翻页回来的响应常常不带筛选组：不要因此把已经显示的条抹掉，等真正带组的响应再重建。
            if (!first && strip.getChildCount() > 0) return;
            mStripSig = null;
            strip.removeAllViews();
            strip.setVisibility(View.GONE);
            return;
        }
        String sig = stripSignature(upper, sub);
        if (sig.equals(mStripSig) && strip.getChildCount() > 0) {
            strip.setVisibility(View.VISIBLE);
            return;
        }
        mStripSig = sig;
        strip.removeAllViews();
        if (!upper.isEmpty()) strip.addView(stripRow(upper));
        if (!isEmptyGroup(sub)) {
            // 两级都在时才有那条横线：只有一层时不需要分。
            if (!upper.isEmpty()) strip.addView(stripDivider());
            strip.addView(stripRow(Collections.singletonList(sub)));
        }
        strip.setVisibility(strip.getChildCount() == 0 ? View.GONE : View.VISIBLE);
    }

    /** 一层 = 一个可横滑的单行；层内多个组用细竖线隔开（同层并列，不是上下级）。 */
    private View stripRow(List<Filter> groups) {
        LayoutInflater inflater = LayoutInflater.from(requireContext());
        LinearLayout row = new LinearLayout(requireContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        boolean needDivider = false;
        for (Filter group : groups) {
            if (isEmptyGroup(group)) continue;
            if (needDivider) row.addView(groupDivider());
            needDivider = true;
            String selected = mExtends.get(group.getKey());
            for (Value value : group.getValue()) {
                String name = value.getN();
                if (TextUtils.isEmpty(name)) continue;
                TextView chip = (TextView) inflater.inflate(R.layout.adapter_type_dialog, row, false);
                chip.setText(name);
                chip.setSelected(selected != null && selected.equals(value.getV()));
                chip.setOnClickListener(v -> onStripChipClick(group.getKey(), value));
                row.addView(chip);
            }
        }
        HorizontalScrollView scroll = new HorizontalScrollView(requireContext());
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        scroll.addView(row);
        return scroll;
    }

    /** 上下两层之间的横线：一级筛选（站点/维度）与二级筛选（子类）就靠它分开。 */
    private View stripDivider() {
        View view = new View(requireContext());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ResUtil.dp2px(1));
        lp.topMargin = ResUtil.dp2px(3);
        lp.bottomMargin = ResUtil.dp2px(3);
        view.setLayoutParams(lp);
        view.setBackgroundColor(0x33808080);
        return view;
    }

    /** 同一层内不同组之间的细竖线（站点 | 类型 是同级并列，不是上下级）。 */
    private View groupDivider() {
        View view = new View(requireContext());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ResUtil.dp2px(1), ResUtil.dp2px(18));
        lp.setMarginStart(ResUtil.dp2px(6));
        lp.setMarginEnd(ResUtil.dp2px(6));
        lp.topMargin = ResUtil.dp2px(3);
        view.setLayoutParams(lp);
        view.setBackgroundColor(0x22808080);
        return view;
    }

    /**
     * 上层（一级筛选）的分组：除「分类」外的所有组，站点组排最前（上层在上）。
     *
     * <p>只有一个来源：本页响应里按本页 tid 下发的筛选组，不自己判「哪一行是标签」。
     */
    private List<Filter> stripUpperGroups(Result result) {
        List<Filter> out = new ArrayList<>();
        for (Filter group : stripGroupsOf(result)) {
            if (group == null || SUB_CLASS_GROUP.equals(group.getName())) continue;
            out.add(group);
        }
        return out;
    }

    /** 下层（二级筛选）的分组：本页子类/榜档那一组（组名「分类」）。 */
    private Filter stripSubGroup(Result result) {
        for (Filter group : stripGroupsOf(result)) {
            if (group != null && SUB_CLASS_GROUP.equals(group.getName())) return group;
        }
        return null;
    }

    private List<Filter> stripGroupsOf(Result result) {
        if (result == null || result.getFilters() == null) return Collections.emptyList();
        List<Filter> all = result.getFilters().get(getTypeId());
        return all == null ? Collections.<Filter>emptyList() : all;
    }

    private static boolean isEmptyGroup(Filter group) {
        return group == null || group.getValue() == null || group.getValue().isEmpty();
    }

    /** 块的内容签名：两层的组键、组名、每个选项的名字与取值，加上当前的选中值。 */
    private String stripSignature(List<Filter> upper, Filter sub) {
        StringBuilder sb = new StringBuilder();
        appendGroupSig(sb, upper);
        appendGroupSig(sb, isEmptyGroup(sub) ? Collections.<Filter>emptyList() : Collections.singletonList(sub));
        return sb.toString();
    }

    private void appendGroupSig(StringBuilder sb, List<Filter> groups) {
        for (Filter group : groups) {
            if (group == null) continue;
            sb.append('{').append(group.getKey()).append(':').append(group.getName());
            String selected = mExtends.get(group.getKey());
            sb.append('=').append(selected == null ? "" : selected);
            if (group.getValue() != null) {
                for (Value value : group.getValue()) sb.append('|').append(value.getN()).append(',').append(value.getV());
            }
            sb.append('}');
        }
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

    /**
     * 筛选弹窗用的筛选项：把「分类」组剔掉。
     *
     * <p>「分类」组就是本页的子类/榜档（分类/热门/评书/榜单/我的、推荐榜/完结榜/真人榜），
     * 它已经在顶部那条二级筛选条上了；再进筛选弹窗，同一组选项会出现两遍，点哪边都别扭。
     * 与电视端 {@code rowFilters()} 同一口径：一条链路一个来源。
     */
    public List<Filter> getFilters() {
        FolderFragment parent = getParent();
        if (parent == null || parent.getType() == null) return Collections.emptyList();
        List<Filter> filters = new ArrayList<>();
        for (Filter filter : parent.getType().getFilters()) {
            if (filter == null || SUB_CLASS_GROUP.equals(filter.getName())) continue;
            filters.add(copyFilter(filter));
        }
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
