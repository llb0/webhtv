package com.fongmi.android.tv.ui.dialog;

import android.app.Activity;
import android.graphics.Typeface;
import android.text.InputType;
import android.text.method.DigitsKeyListener;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.core.widget.TextViewCompat;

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
 * <p>标题下面那行「仅对当前源生效」不能用 {@code setMessage}：{@code AlertController}
 * 只要看到 message 就把 {@code ListView} 丢掉（只有 message 为空时才把列表换进来），
 * 结果是一条提示把选项全吞了。这里改用自定义标题：在标准标题模板（同一份
 * {@code abc_alert_dialog_title_material}，样式与左右内缩原样沿用）下面追加一行正文，
 * 列表与选项不受影响；那一行不参与焦点，电视端方向键仍然直接落到选项和取消键上。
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
                .setCustomTitle(buildTitle(activity))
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

    /**
     * 标题 + 副行提示：以标准标题模板为骨架，字号、字色、左右内缩都与其它弹窗一致。
     */
    private static View buildTitle(Activity activity) {
        ViewGroup top = (ViewGroup) activity.getLayoutInflater()
                .inflate(androidx.appcompat.R.layout.abc_alert_dialog_title_material, null);
        ViewGroup template = top.findViewById(androidx.appcompat.R.id.title_template);
        TextView title = top.findViewById(androidx.appcompat.R.id.alertTitle);
        if (template != null && title != null) {
            title.setText(R.string.site_view);
            // 模板自带的标题下分隔（原来留给列表与标题之间的间距）不要带进窗口：
            // 同一套 id 出现两次会让 AlertController 找错那个 Space。
            View divider = top.findViewById(androidx.appcompat.R.id.titleDividerNoCustom);
            if (divider != null) top.removeView(divider);
            // 提示行接在标题模板之后（模板是 top 的直接子视图，标题本身还在模板里面）。
            addHint(activity, top, template, template.getPaddingLeft(), template.getPaddingRight());
            return top;
        }
        return buildFallbackTitle(activity);
    }

    /** 标题模板取不到时的兜底：只保证有标题和提示，不让弹窗缺标题或崩掉。 */
    private static View buildFallbackTitle(Activity activity) {
        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * activity.getResources().getDisplayMetrics().density);
        TextView title = new TextView(activity);
        TextViewCompat.setTextAppearance(title, R.style.TextAppearance_WebHTV_DialogTitle);
        title.setText(R.string.site_view);
        top.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addHint(activity, top, title, padding, padding);
        return top;
    }

    private static void addHint(Activity activity, ViewGroup top, View anchor,
                                int paddingLeft, int paddingRight) {
        TextView hint = new TextView(activity);
        TextViewCompat.setTextAppearance(hint, R.style.TextAppearance_WebHTV_DialogBody);
        hint.setText(R.string.site_view_hint);
        // 左对齐标题：沿用标题模板解析后的左右内缩，不另猜一套间距。
        hint.setPadding(paddingLeft, 0, paddingRight, 0);
        // 只作说明，不参与焦点：电视端方向键直接落到选项与取消键。
        hint.setFocusable(false);
        hint.setClickable(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Math.round(4 * activity.getResources().getDisplayMetrics().density);
        int index = top.indexOfChild(anchor);
        top.addView(hint, index < 0 ? top.getChildCount() : index + 1, lp);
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
