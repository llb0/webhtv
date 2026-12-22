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
import com.fongmi.android.tv.lab.LabFileBrowserDialog;
import com.fongmi.android.tv.plugin.hiker.HikerSiteStore;
import com.fongmi.android.tv.theme.WebHtvAlertDialogBuilder;
import com.fongmi.android.tv.utils.Notify;
import com.github.catvod.crawler.SpiderDebug;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 海阔小程序导入入口（文件 / 明文口令 / 云剪贴板），以及已导入规则的管理（删除）。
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
                activity.getString(R.string.hiker_import_clipboard),
                activity.getString(R.string.hiker_import_manage)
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
                        case 2:
                            fromClipboard(activity, callback);
                            break;
                        default:
                            manage(activity, callback);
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
                int count = HikerSiteStore.importFile(new File(path));
                Notify.show(String.format(activity.getString(R.string.hiker_import_done), count));
                if (callback != null) callback.onChanged();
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
            String id = HikerSiteStore.importText(text);
            SpiderDebug.log(TAG, "import text ok id=%s", id);
            Notify.show(String.format(activity.getString(R.string.hiker_import_done), 1));
            if (callback != null) callback.onChanged();
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "import text fail msg=%s", e.getMessage());
            Notify.show(activity.getString(R.string.hiker_import_failed) + "：" + e.getMessage());
        }
    }

    /** 已导入规则：点条目标题删除该规则（含它的 js 插件目录）。 */
    private static void manage(Activity activity, Callback callback) {
        List<File> dirs = new ArrayList<>();
        File root = HikerSiteStore.root();
        File[] files = root.listFiles(File::isDirectory);
        if (files != null) for (File dir : files) if (new File(dir, "rule.json").exists()) dirs.add(dir);
        SpiderDebug.log(TAG, "manage list count=%d", dirs.size());
        if (dirs.isEmpty()) {
            Notify.show(R.string.hiker_import_none);
            return;
        }
        String[] names = new String[dirs.size()];
        for (int i = 0; i < dirs.size(); i++) {
            String title = HikerSiteStore.rule(dirs.get(i).getName()).optString("title");
            names[i] = TextUtils.isEmpty(title) ? dirs.get(i).getName() : title;
        }
        new WebHtvAlertDialogBuilder(activity)
                .setTitle(R.string.hiker_import_manage)
                .setItems(names, (dialog, which) -> confirmDelete(activity, dirs.get(which).getName(), names[which], callback))
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    private static void confirmDelete(Activity activity, String id, String title, Callback callback) {
        new WebHtvAlertDialogBuilder(activity)
                .setTitle(R.string.hiker_import_delete_title)
                .setMessage(String.format(activity.getString(R.string.hiker_import_delete_message), title))
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> {
                    HikerSiteStore.delete(id);
                    SpiderDebug.log(TAG, "delete id=%s", id);
                    Notify.show(String.format(activity.getString(R.string.hiker_import_deleted), title));
                    if (callback != null) callback.onChanged();
                })
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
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

    /** 给设置项用的摘要文字。 */
    public static String summary(Context context) {
        File root = HikerSiteStore.root();
        File[] files = root.listFiles(File::isDirectory);
        int count = 0;
        if (files != null) for (File dir : files) if (new File(dir, "rule.json").exists()) count++;
        return String.format(context.getString(R.string.hiker_import_count), count);
    }
}
