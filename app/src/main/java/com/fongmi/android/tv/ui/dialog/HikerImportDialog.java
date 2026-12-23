package com.fongmi.android.tv.ui.dialog;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.text.TextUtils;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.lab.LabFileBrowserDialog;
import com.fongmi.android.tv.plugin.hiker.HikerSiteStore;
import com.fongmi.android.tv.theme.WebHtvAlertDialogBuilder;
import com.fongmi.android.tv.utils.Notify;
import com.github.catvod.crawler.SpiderDebug;

import java.io.File;

/**
 * 海阔小程序导入入口（文件 / 明文口令 / 云剪贴板）。删除统一走站点管理对话框
 * （与文件源、iDuanJu 插件站点同一套删除入口，见 SiteDialog）。
 *
 * <p>三种导入最终都落到 {@link HikerSiteStore} 的同一套目录结构：
 * 文件（json/txt/zip 小程序包）、口令文本（rule://… 或 ￥home_rule￥…￥）、
 * 剪贴板文本（本质就是口令，很多规则分享就是复制到剪贴板）。
 * 弹窗统一用 {@link WebHtvAlertDialogBuilder}，跟随 app 主题。
 */
public final class HikerImportDialog {

    private static final String TAG = "hiker";

    public interface Callback {
        void onChanged();
    }

    private HikerImportDialog() {
    }

    public static void show(Activity activity, Callback callback) {
        String[] entries = {
                activity.getString(R.string.hiker_import_file),
                activity.getString(R.string.hiker_import_paste),
                activity.getString(R.string.hiker_import_clipboard)
        };
        new WebHtvAlertDialogBuilder(activity)
                .setTitle(R.string.hiker_import_title)
                .setItems(entries, (dialog, which) -> {
                    switch (which) {
                        case 0:
                            pickFile(activity, callback);
                            break;
                        case 1:
                            pasteText(activity, callback);
                            break;
                        default:
                            fromClipboard(activity, callback);
                    }
                })
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    private static void pickFile(Activity activity, Callback callback) {
        SpiderDebug.log(TAG, "import entry=file");
        new LabFileBrowserDialog(activity, false, path -> {
            SpiderDebug.log(TAG, "import file picked path=%s", path);
            if (TextUtils.isEmpty(path)) return;
            try {
                java.util.List<String> ids = HikerSiteStore.importFile(new File(path));
                Notify.show(String.format(activity.getString(R.string.hiker_import_done), ids.size()));
                afterChange(callback);
                askJump(activity, ids);
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "import file fail path=%s msg=%s", path, e.getMessage());
                Notify.show(activity.getString(R.string.hiker_import_failed) + "：" + e.getMessage());
            }
        }).show();
    }

    private static void pasteText(Activity activity, Callback callback) {
        SpiderDebug.log(TAG, "import entry=paste");
        EditText input = new EditText(activity);
        input.setText(clipboardText(activity));
        input.setHint(R.string.hiker_import_hint);
        input.setMinLines(6);
        input.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        FrameLayout box = new FrameLayout(activity);
        int pad = Math.round(16 * activity.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(input, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        new WebHtvAlertDialogBuilder(activity)
                .setTitle(R.string.hiker_import_paste)
                .setView(box)
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> importText(activity, input.getText() == null ? "" : input.getText().toString(), callback))
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    private static void fromClipboard(Activity activity, Callback callback) {
        String text = clipboardText(activity);
        SpiderDebug.log(TAG, "import entry=clipboard len=%d", text == null ? 0 : text.length());
        if (TextUtils.isEmpty(text)) {
            Notify.show(R.string.hiker_import_clipboard_empty);
            return;
        }
        importText(activity, text, callback);
    }

    private static void importText(Activity activity, String text, Callback callback) {
        try {
            java.util.List<String> ids = HikerSiteStore.importText(text);
            SpiderDebug.log(TAG, "import text ok count=%d first=%s", ids.size(), ids.isEmpty() ? "" : ids.get(0));
            Notify.show(String.format(activity.getString(R.string.hiker_import_done), ids.size()));
            afterChange(callback);
            askJump(activity, ids);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "import text fail msg=%s", e.getMessage());
            Notify.show(activity.getString(R.string.hiker_import_failed) + "：" + e.getMessage());
        }
    }

    private static String clipboardText(Context context) {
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

    /**
     * 导入成功后问一句「是否跳转到该站点」，确认后把它设为首页源（等价海阔里点进刚导入的小程序）。
     *
     * <p>只在「刚好导入一条」时问：一次导入多个时没有默认目标，替用户挑第一条属于猜。
     * 站点从刷新后的站点列表里按 key 取，拿不到对象就不问（宁可不跳，也不能把 home 指到一个不在列表里的站点）。
     */
    private static void askJump(Activity activity, java.util.List<String> ids) {
        if (activity == null || activity.isFinishing() || ids == null || ids.size() != 1) return;
        Site site = null;
        String key = "HIKER_" + ids.get(0);
        for (Site item : VodConfig.get().getSites()) {
            if (item != null && key.equals(item.getKey())) {
                site = item;
                break;
            }
        }
        if (site == null) {
            SpiderDebug.log(TAG, "askJump site not found key=%s", key);
            return;
        }
        final Site target = site;
        SpiderDebug.log(TAG, "askJump ask key=%s name=%s", key, target.getName());
        new WebHtvAlertDialogBuilder(activity)
                .setTitle(R.string.hiker_import_jump_title)
                .setMessage(String.format(activity.getString(R.string.hiker_import_jump_message), target.getName()))
                .setPositiveButton(R.string.hiker_import_jump_positive, (dialog, which) -> {
                    SpiderDebug.log(TAG, "askJump go key=%s", key);
                    VodConfig.get().setHome(target);
                })
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    /** 导入成功后统一处理：立刻刷新站点列表，再通知调用方（列表 UI）。 */
    private static void afterChange(Callback callback) {
        VodConfig.refreshHikerSites();
        if (callback == null) return;
        try {
            callback.onChanged();
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "import callback fail msg=%s", e.getMessage());
        }
    }

    /** 给设置项用的摘要文字。 */
    public static String summary(Context context) {
        File root = HikerSiteStore.root();
        File[] files = root.listFiles(File::isDirectory);
        int count = 0;
        if (files != null) for (File dir : files) if (new File(dir, "rule.json").exists()) count++;
        return String.format(context.getString(R.string.hiker_import_count), count);
    }
}
