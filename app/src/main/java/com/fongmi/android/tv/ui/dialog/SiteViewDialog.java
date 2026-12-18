package com.fongmi.android.tv.ui.dialog;

import android.app.Activity;

import androidx.appcompat.app.AlertDialog;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.setting.SiteViewSetting;
import com.fongmi.android.tv.theme.WebHtvAlertDialogBuilder;

/**
 * 「视图设置」：给当前源挑一种海报形态，手机与电视共用同一份选择项。
 *
 * <p>构建方式与 {@link WebHomeThemeDialog} 等首页级选择弹窗保持一致：走
 * {@link WebHtvAlertDialogBuilder} + {@code Theme_WebHTV_Dialog}，使用共享的
 * {@code dialog_negative} 取消按钮，并在 {@code show()} 之后调用 {@link LightDialog#apply}
 * 让面板跟随主题底色。
 */
public final class SiteViewDialog {

    private SiteViewDialog() {
    }

    public static void show(Activity activity, String siteKey, Runnable onChanged) {
        String[] items = activity.getResources().getStringArray(R.array.select_site_view);
        AlertDialog dialog = new WebHtvAlertDialogBuilder(activity, R.style.Theme_WebHTV_Dialog)
                .setTitle(R.string.site_view)
                .setSingleChoiceItems(items, SiteViewSetting.get(siteKey), (alert, which) -> {
                    alert.dismiss();
                    SiteViewSetting.put(siteKey, which);
                    if (onChanged != null) onChanged.run();
                })
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
        LightDialog.apply(dialog);
    }
}
