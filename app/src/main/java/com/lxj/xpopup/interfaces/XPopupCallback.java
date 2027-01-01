package com.lxj.xpopup.interfaces;

import com.lxj.xpopup.core.BasePopupView;

/**
 * 本体 {@code XPopupCallback} 的兼容壳。
 *
 * <p>必须是**接口**：规则写 {@code new XPopupCallback({…})}，Rhino 对接口才会用 JavaAdapter
 * 现成一个实现类；写成抽象类，`new` 一个对象字面量就会报「不是函数，它是 object」。
 * 方法名和参数顺序与本体的 8 个回调一致。
 */
public interface XPopupCallback {

    void beforeShow(BasePopupView popupView);

    void onCreated(BasePopupView popupView);

    void onShow(BasePopupView popupView);

    void onDismiss(BasePopupView popupView);

    void beforeDismiss(BasePopupView popupView);

    boolean onBackPressed(BasePopupView popupView);

    void onDrag(BasePopupView popupView, float value, float percent, boolean upOrLeft);

    void onKeyBoardStateChanged(BasePopupView popupView, int height);
}
