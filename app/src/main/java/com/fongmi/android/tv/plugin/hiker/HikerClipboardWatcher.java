package com.fongmi.android.tv.plugin.hiker;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.text.TextUtils;

import androidx.appcompat.app.AlertDialog;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.theme.WebHtvAlertDialogBuilder;
import com.fongmi.android.tv.utils.Notify;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Prefers;

import java.util.List;

/**
 * 照搬 hiker 的剪贴板自动识别：回到前台时看一眼剪贴板，发现是海阔小程序分享就弹窗问要不要导入。
 *
 * <p>规则和 hiker 一致的几条：同一条内容只问一次（记在 preferences 里），
 * 已经导入过且内容没变化的直接跳过，用户点取消也不再反复弹。
 */
public final class HikerClipboardWatcher {

    private static final String TAG = "hiker";
    private static final String KEY_HANDLED = "hiker_clip_handled";

    private static long lastCheckAt;
    private static boolean prompting;

    private HikerClipboardWatcher() {
    }

    /** 在 Activity 的 onResume 里调用；没有剪贴板权限/内容也会安全返回。 */
    public static void check(Activity activity) {
        if (prompting) return;
        try {
            if (activity == null || activity.isFinishing() || !Setting.isHikerSitesEnabled()) return;
            long now = System.currentTimeMillis();
            if (now - lastCheckAt < 800) return;
            lastCheckAt = now;
            String text = clipboard(activity);
            String title = HikerSiteStore.clipboardRuleTitle(text);
            if (TextUtils.isEmpty(title)) return;
            String mark = title + "#" + text.trim().hashCode();
            if (mark.equals(Prefers.getString(KEY_HANDLED))) return;
            if (HikerSiteStore.isImported(text)) {
                // 已经导入过、内容也没变，直接把这条记下，以后不再打扰
                Prefers.put(KEY_HANDLED, mark);
                SpiderDebug.log(TAG, "clipboard rule already imported title=%s", title);
                return;
            }
            prompting = true;
            AlertDialog dialog = new WebHtvAlertDialogBuilder(activity)
                    .setTitle(R.string.hiker_clipboard_title)
                    .setMessage(activity.getString(R.string.hiker_clipboard_message, title))
                    .setPositiveButton(R.string.hiker_clipboard_import, (d, w) -> importNow(activity, text, mark))
                    .setNegativeButton(R.string.dialog_negative, (d, w) -> Prefers.put(KEY_HANDLED, mark))
                    .create();
            dialog.setOnDismissListener(d -> prompting = false);
            dialog.show();
        } catch (Throwable e) {
            prompting = false;
            SpiderDebug.log(TAG, "clipboard check failed: %s", e.getMessage());
        }
    }

    private static void importNow(Activity activity, String text, String mark) {
        Prefers.put(KEY_HANDLED, mark);
        try {
            java.util.List<String> ids = HikerSiteStore.importText(text);
            VodConfig.refreshHikerSites();
            Notify.show(String.format(activity.getString(R.string.hiker_import_done), ids.size()));
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "clipboard import failed: %s", e.getMessage());
            Notify.show(e.getMessage());
        }
    }

    private static String clipboard(Context context) {
        try {
            ClipboardManager manager = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (manager == null || !manager.hasPrimaryClip()) return "";
            ClipData clip = manager.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return "";
            CharSequence text = clip.getItemAt(0).coerceToText(context);
            return text == null ? "" : text.toString();
        } catch (Throwable e) {
            return "";
        }
    }
}
