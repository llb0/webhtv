package com.fongmi.android.tv.ui.dialog;

import android.app.Activity;
import android.graphics.Typeface;
import android.text.InputType;
import android.text.method.DigitsKeyListener;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;

import androidx.appcompat.app.AlertDialog;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.setting.SiteViewSetting;
import com.fongmi.android.tv.theme.WebHtvAlertDialogBuilder;
import com.fongmi.android.tv.utils.Notify;

/**
 * 「视图设置」：给当前源挑一种海报形态，手机与电视共用同一份选择项。
 *
 * <p>构建方式与 {@link WebHomeThemeDialog} 等首页级选择弹窗保持一致：走
 * {@link WebHtvAlertDialogBuilder} + {@code Theme_WebHTV_Dialog}，使用共享的
 * {@code dialog_negative} 取消按钮，并在 {@code show()} 之后调用 {@link LightDialog#apply}
 * 让面板跟随主题底色。
 *
 * <p>最后一项是自定义宽高比：可以只填一个数（等于 {@code x:1}），也可以填 {@code x:y}，
 * 两个数都允许小数。格式与取值范围统一由 {@link SiteViewSetting#parseRatio} 校验，
 * 不合法就地提示、不关窗，输入保留在框里继续改。
 */
public final class SiteViewDialog {

    private SiteViewDialog() {
    }

    public static void show(Activity activity, String siteKey, Runnable onChanged) {
        String[] items = activity.getResources().getStringArray(R.array.select_site_view);
        AlertDialog dialog = new WebHtvAlertDialogBuilder(activity, R.style.Theme_WebHTV_Dialog)
                .setTitle(R.string.site_view)
                .setMessage(R.string.site_view_hint)
                .setSingleChoiceItems(items, SiteViewSetting.get(siteKey), (alert, which) -> {
                    alert.dismiss();
                    if (which == SiteViewSetting.CUSTOM) {
                        showCustomInput(activity, siteKey, onChanged);
                        return;
                    }
                    SiteViewSetting.put(siteKey, which);
                    if (onChanged != null) onChanged.run();
                })
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
        LightDialog.apply(dialog);
    }

    private static void showCustomInput(Activity activity, String siteKey, Runnable onChanged) {
        EditText input = new EditText(activity);
        input.setSingleLine(true);
        input.setTypeface(Typeface.MONOSPACE);
        // 既要能打小数点，也要能打冒号：数字键盘上没有冒号，所以用文本键盘 + 字符白名单。
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_NORMAL
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setKeyListener(DigitsKeyListener.getInstance("0123456789.:"));
        input.setHint(R.string.site_view_custom_hint);
        input.setText(SiteViewSetting.getCustomText(siteKey));
        input.setSelection(input.length());

        FrameLayout container = new FrameLayout(activity);
        int padding = Math.round(24 * activity.getResources().getDisplayMetrics().density);
        container.setPadding(padding, 0, padding, 0);
        container.addView(input, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        AlertDialog alert = new WebHtvAlertDialogBuilder(activity, R.style.Theme_WebHTV_Dialog)
                .setTitle(R.string.site_view_custom)
                .setView(container)
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.dialog_positive, null)
                .show();
        LightDialog.apply(alert);
        // show() 之后接管确定键：格式不对就提示并留在窗口里改，而不是关窗丢弃输入。
        // 不动 OnShowListener——它归 MaterialAlertDialogBuilder 所有，抢过来会丢窗口内边距。
        alert.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String text = input.getText() == null ? "" : input.getText().toString();
            float ratio = SiteViewSetting.parseRatio(text);
            if (ratio <= 0) {
                Notify.show(R.string.site_view_custom_invalid);
                input.requestFocus();
                return;
            }
            SiteViewSetting.putCustom(siteKey, ratio);
            alert.dismiss();
            if (onChanged != null) onChanged.run();
        });
        input.requestFocus();
    }
}
