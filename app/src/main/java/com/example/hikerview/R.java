package com.example.hikerview;

/**
 * 本体 {@code com.example.hikerview.R} 的兼容壳（source set：app/src/main，双端共用）。
 *
 * <p>规则弹窗在 JS 里直接写 {@code R.id.recyclerView}、{@code R.id.title}、{@code R.id.item_bg}、
 * {@code R.drawable.bg_round_all_rice}（找控件、给列表设背景）。宿主没有本体那套布局，
 * 于是把这几项**映射到宿主自己的 id/资源**：规则拿到的仍然是一个合法 id，
 * findViewById / ContextCompat.getDrawable 都能用，只是指向宿主的弹层控件。
 */
public final class R {

    private R() {
    }

    public static final class id {
        private id() {
        }

        /** 图标网格（本体 {@code CustomBottomRecyclerViewPopup} 里的列表）。 */
        public static final int recyclerView = com.fongmi.android.tv.R.id.hiker_popup_recycler;
        /** 弹层标题。 */
        public static final int title = com.fongmi.android.tv.R.id.hiker_popup_title;
        /** 单格里那块可长按的底板。 */
        public static final int item_bg = com.fongmi.android.tv.R.id.hiker_popup_item_bg;

        // 下面三项是本体「更新日志」弹层（rule: yd_find.js 的 _pop）用的 id：
        // 宿主只有一套弹层容器，所以标题/列表直接与上面的 id 同值（同一个控件两个名字），
        // 确认按钮单独一项。规则 findViewById 拿到的都是宿主真控件。

        public static final int ad_list_title_text = com.fongmi.android.tv.R.id.hiker_popup_title;
        public static final int ad_list_recycler_view = com.fongmi.android.tv.R.id.hiker_popup_recycler;
        public static final int ad_list_add = com.fongmi.android.tv.R.id.hiker_popup_action;
    }

    public static final class drawable {
        private drawable() {
        }

        /** 本体给列表设的圆角背景：用宿主自己的弹层面板底。 */
        public static final int bg_round_all_rice = com.fongmi.android.tv.R.drawable.shape_dialog_glass_panel;
    }

    public static final class layout {
        private layout() {
        }

        /**
         * 规则侧只用 {getImplLayoutId} 的返回值，宿主按自己的方式建视图，这里给 0。
         *
         * <p>弹层实现是 {@code com.lxj.xpopup.core.HikerJsPopupView}：它认这个返回值但不用它，
         * 容器（标题 + 列表 + 按钮）是代码建的。给 0 表示「宿主不用这份 xml」。
         */
        public static final int hiker_popup_list = 0;
        /** 本体 {@code pop_custom_center_recycler_view}：同上，宿主不用这份 xml。 */
        public static final int pop_custom_center_recycler_view = 0;
        /** 本体同名的暗色版本：宿主主题自适应，不需要单独一份。 */
        public static final int pop_custom_center_recycler_view_dark = 0;
        /** 本体「更新日志」弹层的布局：宿主用同一个容器。 */
        public static final int activit_ad_list = 0;
    }
}
