package com.fongmi.android.tv.ui.dialog;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.lab.LabFileBrowserDialog;
import com.fongmi.android.tv.plugin.hiker.HikerCloudPaste;
import com.fongmi.android.tv.plugin.hiker.HikerSiteStore;
import com.fongmi.android.tv.event.ServerEvent;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.theme.WebHtvAlertDialogBuilder;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.QRCode;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Util;
import com.github.catvod.crawler.SpiderDebug;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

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
    private static final int ACT_FILE = 0;
    private static final int ACT_PASTE = 1;
    private static final int ACT_CLIPBOARD = 2;
    private static final int ACT_SCAN = 3;
    private static final int ACT_EXPORT = 4;

    public interface Callback {
        /** 站点列表变了，页面跟着刷新摘要。 */
        void onChanged();

        /**
         * 用户确认「跳转到刚导入的站点」之后调用：当前页面自己回到点播首页。
         * 手机端是切回首页、电视端是结束增强功能页——{@code setHome} 只切源并刷新首页数据，
         * 不会替你翻页，设置页上确认跳转后仍停在设置页就是这个原因。
         * 不实现也行：自动识别剪贴板那条路径本来就在首页。
         */
        default void onJumped() {
        }
    }

    private HikerImportDialog() {
    }

    public static void show(Activity activity, Callback callback) {
        // 菜单按端拼：电视端没有剪贴板，剪贴板一项不出现，换成扫码导入（手机扫码在网页里粘贴口令）。
        java.util.List<String> labels = new java.util.ArrayList<>();
        java.util.List<Integer> actions = new java.util.ArrayList<>();
        labels.add(activity.getString(R.string.hiker_import_file));
        actions.add(ACT_FILE);
        labels.add(activity.getString(R.string.hiker_import_paste));
        actions.add(ACT_PASTE);
        if (Util.isLeanback()) {
            labels.add(activity.getString(R.string.hiker_import_scan));
            actions.add(ACT_SCAN);
        } else {
            labels.add(activity.getString(R.string.hiker_import_clipboard));
            actions.add(ACT_CLIPBOARD);
        }
        labels.add(activity.getString(R.string.hiker_export));
        actions.add(ACT_EXPORT);
        new WebHtvAlertDialogBuilder(activity)
                .setTitle(R.string.hiker_import_title)
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    if (which < 0 || which >= actions.size()) return;
                    switch (actions.get(which)) {
                        case ACT_FILE:
                            pickFile(activity, callback);
                            break;
                        case ACT_PASTE:
                            pasteText(activity, callback);
                            break;
                        case ACT_CLIPBOARD:
                            fromClipboard(activity, callback);
                            break;
                        case ACT_SCAN:
                            scanImport(activity, callback);
                            break;
                        default:
                            exportMenu(activity);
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
                afterImport(activity, ids, callback);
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

    /**
     * 电视端扫码导入：二维码对话框 + 手机在网页上粘贴口令。
     *
     * <p>做法与仓库里既有的扫码输入一致（如字幕接口、直播 EPG、多仓地址）：二维码指向本机网页的
     * 「設定」页，手机在上面填好后由 {@code ServerEvent.SETTING} 把文本送回应用，对话框开着时接收。
     * 电视没有剪贴板、遥控器也打不进一长串口令，扫码就是把输入搬到手机上；不用全屏扫码界面。
     *
     * <p>两处日志是这个入口唯一的排查依据，别看结果猜：对话框打开时记一条带地址的日志（地址不对
     * 手机根本打不开页面），收到网页提交后再记一条（没这条就说明请求没到电视）。
     */
    private static void scanImport(Activity activity, Callback callback) {
        String address = Server.get().getAddress(4);
        SpiderDebug.log(TAG, "import entry=scan address=%s", address);
        if (TextUtils.isEmpty(address) || address.contains(":0") || address.contains(":-1")) {
            SpiderDebug.log(TAG, "import scan 服务地址不可用 address=%s", address);
            Notify.show(R.string.hiker_import_failed);
            return;
        }
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.HORIZONTAL);
        int pad = ResUtil.dp2px(16);
        box.setPadding(pad, pad, pad, 0);

        int qrSize = ResUtil.dp2px(160);
        ImageView qr = new ImageView(activity);
        qr.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Bitmap bitmap = QRCode.getLightBitmap(address, 200, 0);
        if (bitmap != null) qr.setImageBitmap(bitmap);
        box.addView(qr, new LinearLayout.LayoutParams(qrSize, qrSize));

        LinearLayout pane = new LinearLayout(activity);
        pane.setOrientation(LinearLayout.VERTICAL);
        pane.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams paneParams =
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        paneParams.leftMargin = ResUtil.dp2px(16);
        TextView hint = new TextView(activity);
        hint.setText(R.string.hiker_import_scan_hint);
        hint.setTextSize(14);
        hint.setLineSpacing(ResUtil.dp2px(4), 1f);
        pane.addView(hint, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView link = new TextView(activity);
        link.setText(address);
        link.setTextSize(12);
        LinearLayout.LayoutParams linkParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        linkParams.topMargin = ResUtil.dp2px(6);
        pane.addView(link, linkParams);
        box.addView(pane, paneParams);

        ScanReceiver receiver = new ScanReceiver(activity, callback);
        EventBus.getDefault().register(receiver);
        new WebHtvAlertDialogBuilder(activity)
                .setTitle(R.string.hiker_import_scan_title)
                .setView(box)
                .setNegativeButton(R.string.dialog_negative, null)
                .setOnDismissListener(dialog -> EventBus.getDefault().unregister(receiver))
                .show();
    }

    /** 网页提交回来的口令：和粘贴走同一条导入链路。 */
    public static final class ScanReceiver {
        private final java.lang.ref.WeakReference<Activity> activity;
        private final Callback callback;

        ScanReceiver(Activity activity, Callback callback) {
            this.activity = new java.lang.ref.WeakReference<>(activity);
            this.callback = callback;
        }

        @Subscribe(threadMode = ThreadMode.MAIN)
        public void onServerSetting(ServerEvent event) {
            if (event == null || event.type() != ServerEvent.Type.SETTING) return;
            String text = event.text() == null ? "" : event.text().trim();
            Activity target = activity.get();
            SpiderDebug.log(TAG, "import scan 收到网页文本 len=%d activity=%b", text.length(), target != null);
            if (target == null || TextUtils.isEmpty(text)) return;
            importText(target, text, callback);
        }
    }

    private static void importText(Activity activity, String text, Callback callback) {
        importText(activity, text, callback, 0);
    }

    /**
     * 云剪贴板口令（{@code 云6oooole/xxxxxx/…}）本身不是规则文本，先联网换回原文再走原流程。
     *
     * <p>取内容是网络请求，不能留在 UI 线程；{@code depth} 只用来挡住「口令里套口令」的环形内容。
     */
    private static void importText(Activity activity, String text, Callback callback, int depth) {
        if (HikerCloudPaste.canParse(text)) {
            if (depth >= 2) {
                SpiderDebug.log(TAG, "import text 云剪贴板套娃过深，放弃");
                Notify.show(R.string.hiker_import_failed);
                return;
            }
            SpiderDebug.log(TAG, "import text 云剪贴板口令 len=%d depth=%d", text.length(), depth);
            // 读取过程不弹提示，取不到内容也只记日志：用户点了导入就一路走到成功为止
            new Thread(() -> {
                String content = HikerCloudPaste.fetch(text);
                activity.runOnUiThread(() -> {
                    if (TextUtils.isEmpty(content)) {
                        SpiderDebug.log(TAG, "import text 云剪贴板没有取到内容，口令可能已失效");
                        Notify.show(activity.getString(R.string.hiker_import_failed) + "：云剪贴板没有取到内容，口令可能已失效");
                        return;
                    }
                    importText(activity, content, callback, depth + 1);
                });
            }, "hiker-cloud-import").start();
            return;
        }
        try {
            java.util.List<String> ids = HikerSiteStore.importText(text);
            SpiderDebug.log(TAG, "import text ok count=%d first=%s", ids.size(), ids.isEmpty() ? "" : ids.get(0));
            Notify.show(String.format(activity.getString(R.string.hiker_import_done), ids.size()));
            afterImport(activity, ids, callback);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "import text fail msg=%s", e.getMessage());
            String reason = TextUtils.isEmpty(e.getMessage()) ? "规则内容无法识别" : e.getMessage();
            Notify.show(activity.getString(R.string.hiker_import_failed) + "：" + reason);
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

    // ---------------------------------------------------------------- 导出

    /**
     * 导出已导入的小程序：先选一条规则，再选「复制分享口令 / 保存小程序包」。
     *
     * <p>口令是海阔自己的分享格式（{@code rule://…￥home_rule￥<规则 JSON>}），海阔本体
     * 粘进导入就能用，跨设备迁移也走它；小程序包是 zip（rule.json + 插件 js），
     * 规则引用 {@code hiker://files/xxx.js} 时只有包才搬得动。
     */
    private static void exportMenu(Activity activity) {
        java.util.List<String[]> rules = HikerSiteStore.list();
        if (rules.isEmpty()) {
            Notify.show(R.string.hiker_import_none);
            return;
        }
        String[] titles = new String[rules.size()];
        for (int i = 0; i < rules.size(); i++) titles[i] = rules.get(i)[1];
        SpiderDebug.log(TAG, "export menu count=%d", titles.length);
        new WebHtvAlertDialogBuilder(activity)
                .setTitle(R.string.hiker_export_title)
                .setItems(titles, (dialog, which) -> {
                    if (which < 0 || which >= rules.size()) return;
                    showExportActions(activity, rules.get(which)[0], titles[which]);
                })
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    private static void showExportActions(Activity activity, String id, String title) {
        String[] actions = {
                activity.getString(R.string.hiker_export_copy),
                activity.getString(R.string.hiker_export_share_file),
                activity.getString(R.string.hiker_export_file),
                // 云剪贴板：把整段口令（home_rule_v2 + base64，很长）存到公共剪贴板，
                // 只把一条短口令发给别人——照海阔 BailanImporter（云6）/ NetCutImporter（云2）的做法。
                "上传云剪贴板（云6，短口令）",
                "上传云剪贴板（云2，文本库）",
                "上传云剪贴板（云1，pastebin）",
                "上传云剪贴板（云9，txtpad）"
        };
        new WebHtvAlertDialogBuilder(activity)
                .setTitle(title)
                .setItems(actions, (dialog, which) -> {
                    if (which == 0) copyCommand(activity, id, title);
                    else if (which == 1) saveShareFile(activity, id, title);
                    else if (which == 2) savePackage(activity, id, title);
                    else uploadCloud(activity, id, title, which - 3);
                })
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    /**
     * 导出到云剪贴板：内容仍是海阔口径的分享口令，只是不再整段贴给别人，而是上传后只给出短口令。
     *
     * @param service 0 走云6（pasteme）、1 走云2（textdb 文本库）、2 走云1（pastebin）、3 走云9（txtpad）
     */
    private static void uploadCloud(Activity activity, String id, String title, int service) {
        new Thread(() -> {
            String code = "";
            String message;
            try {
                String command = HikerSiteStore.exportCommand(id);
                if (TextUtils.isEmpty(command)) {
                    message = "上传云剪贴板失败：规则读不出来";
                } else {
                    if (service == 1) code = HikerCloudPaste.uploadNetcut(command);
                    else if (service == 2) code = HikerCloudPaste.uploadPaste(command, title);
                    else if (service == 3) code = HikerCloudPaste.uploadTxtpad(command);
                    else code = HikerCloudPaste.upload(command, "");
                    message = TextUtils.isEmpty(code) ? "上传云剪贴板失败" : "云剪贴板口令已复制到剪贴板";
                }
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "export cloud fail id=%s msg=%s", id, e.getMessage());
                message = "上传云剪贴板失败：" + e.getMessage();
            }
            final String value = code;
            final String text = message;
            activity.runOnUiThread(() -> {
                if (!TextUtils.isEmpty(value)) {
                    try {
                        ClipboardManager manager = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (manager != null) manager.setPrimaryClip(ClipData.newPlainText("hiker", value));
                        SpiderDebug.log(TAG, "export cloud ok id=%s title=%s len=%d", id, title, value.length());
                    } catch (Throwable e) {
                        SpiderDebug.log(TAG, "export cloud clipboard fail id=%s msg=%s", id, e.getMessage());
                    }
                }
                Notify.show(text);
            });
        }, "hiker-cloud-export").start();
    }

    private static void copyCommand(Activity activity, String id, String title) {
        final String command;
        try {
            command = HikerSiteStore.exportCommand(id);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "export command fail id=%s msg=%s", id, e.getMessage());
            Notify.show(R.string.hiker_export_failed);
            return;
        }
        if (TextUtils.isEmpty(command)) {
            SpiderDebug.log(TAG, "export command empty id=%s", id);
            Notify.show(R.string.hiker_export_failed);
            return;
        }
        try {
            ClipboardManager manager = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (manager == null) throw new IllegalStateException("no clipboard");
            manager.setPrimaryClip(ClipData.newPlainText("hiker", command));
            SpiderDebug.log(TAG, "export command ok id=%s title=%s len=%d", id, title, command.length());
            Notify.show(R.string.hiker_export_copied);
        } catch (Throwable e) {
            SpiderDebug.log(TAG, "export command clipboard fail id=%s msg=%s", id, e.getMessage());
            Notify.show(R.string.hiker_export_failed);
        }
    }

    /**
     * 保存成分享文件（.txt）：内容就是海阔分享出来的那段文本（home_rule_v2 + base64），
     * 跟用户之间互相传的那种文件完全一样，能直接发人、也能被导入侧原样吃下。
     */
    private static void saveShareFile(Activity activity, String id, String title) {
        new Thread(() -> {
            String message;
            try {
                File out = HikerSiteStore.exportShareFile(id);
                message = String.format(activity.getString(R.string.hiker_export_done), out.getAbsolutePath());
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "export share file fail id=%s msg=%s", id, e.getMessage());
                message = activity.getString(R.string.hiker_export_failed) + "：" + e.getMessage();
            }
            final String text = message;
            activity.runOnUiThread(() -> Notify.show(text));
        }, "hiker-export").start();
    }

    /** 打包要读整个小程序目录、写 zip，放后台线程；结果回主线程提示。 */
    private static void savePackage(Activity activity, String id, String title) {
        new Thread(() -> {
            String message;
            try {
                File out = HikerSiteStore.exportPackage(id);
                message = String.format(activity.getString(R.string.hiker_export_done), out.getAbsolutePath());
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "export package fail id=%s msg=%s", id, e.getMessage());
                message = activity.getString(R.string.hiker_export_failed) + "：" + e.getMessage();
            }
            final String text = message;
            activity.runOnUiThread(() -> Notify.show(text));
        }, "hiker-export").start();
    }

    /**
     * 导入成功后问一句「是否跳转到该站点」，确认后把它设为首页源（等价海阔里点进刚导入的小程序）。
     *
     * <p>只在「刚好导入一条」时问：一次导入多个时没有默认目标，替用户挑第一条属于猜。
     * 站点从刷新后的站点列表里按 key 取，拿不到对象就不问（宁可不跳，也不能把 home 指到一个不在列表里的站点）。
     */
    /** @return 是否真的弹了询问（没弹时调用方要自己补一次首页刷新）。 */
    private static boolean askJump(Activity activity, java.util.List<String> ids, Callback callback) {
        if (activity == null || activity.isFinishing() || ids == null || ids.size() != 1) return false;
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
            return false;
        }
        final Site target = site;
        SpiderDebug.log(TAG, "askJump ask key=%s name=%s", key, target.getName());
        AlertDialog dialog = new WebHtvAlertDialogBuilder(activity)
                .setTitle(R.string.hiker_import_jump_title)
                .setMessage(String.format(activity.getString(R.string.hiker_import_jump_message), target.getName()))
                .setPositiveButton(R.string.hiker_import_jump_positive, (d, which) -> {
                    SpiderDebug.log(TAG, "askJump go key=%s", key);
                    // setHome 内部会发一次首页刷新，这一次就是导入后的重载
                    VodConfig.get().setHome(target);
                    // 页面还停在增强功能里：由调用方把自己带回点播首页
                    if (callback != null) {
                        try {
                            callback.onJumped();
                        } catch (Throwable e) {
                            SpiderDebug.log(TAG, "jump back fail msg=%s", e.getMessage());
                        }
                    }
                })
                .setNegativeButton(R.string.dialog_negative, (d, which) -> refreshHome())
                .create();
        // 点外部或系统收回也按「不跳转」处理：站点列表已经重建，总得把首页刷一次
        dialog.setOnCancelListener(d -> refreshHome());
        dialog.show();
        return true;
    }

    /**
     * 导入成功后的统一收尾（设置里的三个入口和回到前台自动识别剪贴板都走这里）。
     *
     * <p>顺序：只重建站点列表（不通知首页）→ 问「是否跳转」→ 用户回答之后再刷新首页一次。
     * 反过来先刷新首页就会两件事同帧发生：首页一边重载、提示一边弹出，提示被压住看不见，
     * 用户只能自己去站点栏选。一次导入多条时不问（没有默认目标，不替用户挑），直接刷新首页。
     */
    public static void afterImport(Activity activity, java.util.List<String> ids, Callback callback) {
        VodConfig.refreshHikerSites(false);
        if (callback != null) {
            try {
                callback.onChanged();
            } catch (Throwable e) {
                SpiderDebug.log(TAG, "import callback fail msg=%s", e.getMessage());
            }
        }
        // 弹了就等用户回答：跳转由 setHome 自己刷一次，取消/点外部也补一次刷新
        if (askJump(activity, ids, callback)) return;
        refreshHome();
    }

    /**
     * 站点列表已重建、用户也回答了「不跳转」时的收口。事件组合与
     * {@link VodConfig#refreshHikerSites()} 保持一致（日志 logo、历史、站点栏都要跟着更新），
     * 只是时机推迟到用户回答之后。
     */
    private static void refreshHome() {
        com.fongmi.android.tv.event.ConfigEvent.vod();
        com.fongmi.android.tv.event.RefreshEvent.home();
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
