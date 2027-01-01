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

        /** 规则侧只用 {getImplLayoutId} 的返回值，宿主按自己的方式建视图，这里给 0。 */
        public static final int hiker_popup_list = 0;
    }
}
