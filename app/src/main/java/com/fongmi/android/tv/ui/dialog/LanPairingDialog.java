package com.fongmi.android.tv.ui.dialog;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.lifecycle.LifecycleOwner;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Device;
import com.fongmi.android.tv.server.LanPairingController;
import com.fongmi.android.tv.server.LanPeerStore;
import com.fongmi.android.tv.server.LanPeers;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.theme.WebHtvAlertDialogBuilder;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.ScanTask;
import com.fongmi.android.tv.utils.Util;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.Task;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class LanPairingDialog {

    /** 发起配对的同网扫描最多等这么久：扫不齐也先列出来，用户还能自己去推送页扫。 */
    private static final long SCAN_TIMEOUT_MS = 8000L;

    private LanPairingDialog() {
    }

    public static void show(Fragment fragment) {
        show(fragment, () -> {});
    }

    public static void show(Fragment fragment, Runnable refresh) {
        if (fragment.getView() != null && fragment.getActivity() != null) show(fragment.getActivity(), fragment.getViewLifecycleOwner(), refresh);
    }

    public static void show(FragmentActivity activity, Runnable refresh) {
        show(activity, activity, refresh);
    }

    public static void updateSummary(TextView summary) {
        Task.loaderExecutor().execute(() -> {
            String value;
            try {
                value = state(summary.getContext(), read());
            } catch (RuntimeException e) {
                value = summary.getContext().getString(R.string.lan_pairing_storage_error);
            }
            String text = value;
            App.post(() -> {
                if (summary.isAttachedToWindow()) summary.setText(text);
            });
        });
    }

    private static Snapshot read() {
        LanPairingController controller = LanPeers.get();
        boolean enabled = controller.isEnabled();
        List<String> ids = new ArrayList<>(controller.partners().keySet());
        Collections.sort(ids);
        return new Snapshot(enabled, fingerprint(), Server.get().getLanError(), ids);
    }

    private static String fingerprint() {
        Server server = Server.get();
        return server.getLanPort() == 0 ? "" : server.getLanFingerprint();
    }

    private static String state(Context context, Snapshot snapshot) {
        // 免授权访问开着时，授权判定压根不看配对与接收开关：这一行必须说「免授权访问」，
        // 否则接收明明关着、控制其实全放行，列表上还写着「接收已关闭」。
        if (com.fongmi.android.tv.setting.Setting.isLanFreeAccess()) {
            return context.getString(R.string.lan_free_active);
        }
        if (!snapshot.enabled) return context.getString(R.string.lan_pairing_disabled);
        if (snapshot.fingerprint.isEmpty()) {
            // 证书没起来时把真实原因给出来，别只说“未就绪”：精简固件上常见的是 Keystore 不可用。
            return snapshot.error.isEmpty() ? context.getString(R.string.lan_pairing_not_ready)
                    : context.getString(R.string.lan_pairing_not_ready_reason, snapshot.error);
        }
        return context.getString(R.string.lan_pairing_enabled, snapshot.ids.size());
    }

    private static void show(FragmentActivity activity, LifecycleOwner owner, Runnable refresh) {
        if (!LanRemotePairDialog.visible(activity)) return;
        WebHtvAlertDialogBuilder builder = builder(activity);
        Context context = builder.getContext();
        LinearLayout content = LanRemotePairDialog.content(context);
        // 「发起配对」是主动方向（本机去找对方、由本机核对指纹并输对方屏幕上的配对码），
        // 它和下面那一整块「接收」不是一件事：放在最上面，按遥控器进页面第一下就能看到。
        MaterialButton pair = button(content, R.string.lan_pairing_pair_device);
        TextView status = LanRemotePairDialog.text(content, false);
        TextView policy = LanRemotePairDialog.text(content, false);
        policy.setText(R.string.lan_pairing_policy);
        MaterialSwitch enabled = new MaterialSwitch(context);
        enabled.setText(R.string.lan_pairing_toggle);
        content.addView(enabled);
        MaterialButton generate = button(content, R.string.lan_pairing_new_code);
        TextView code = LanRemotePairDialog.text(content, true);
        TextView digest = LanRemotePairDialog.text(content, true);
        // 配对码与指纹只有「生成配对码」之后才有内容：一开始就藏起来。
        // 空 TextView 仍然占一行高度，钉在「生成配对码」和「管理已配对设备」之间就是那一块空白。
        code.setVisibility(View.GONE);
        digest.setVisibility(View.GONE);
        MaterialButton devices = button(content, R.string.lan_pairing_entry);
        MaterialButton revokeAll = button(content, R.string.lan_pairing_revoke_all);
        // 顶部「免授权访问」：开着的时候下面这一整块跟授权有关的东西全部藏起来，只剩这个开关。
        MaterialSwitch free = new MaterialSwitch(context);
        free.setText(R.string.lan_free_toggle);
        content.addView(free, 0);
        outlineSwitch(free);
        ScrollView scroll = LanRemotePairDialog.scroll(content);
        // 配对码/指纹不参与「隐藏授权块」：它们本来就按有无内容自己显隐，
        // 一律置 VISIBLE 会在开关来回切时把两行空文本又摆回来（空白复活）。
        View[] gated = new View[]{pair, status, policy, enabled, generate, devices, revokeAll};
        Runnable applyFree = () -> {
            int visibility = free.isChecked() ? View.GONE : View.VISIBLE;
            for (View view : gated) view.setVisibility(visibility);
            boolean hasCode = code.getText() != null && code.getText().length() > 0;
            int codeVisibility = !free.isChecked() && hasCode ? View.VISIBLE : View.GONE;
            code.setVisibility(codeVisibility);
            digest.setVisibility(codeVisibility);
            // 授权块全藏起来后不能让对话框留一大片空白：容器高度跟着内容收。
            App.post(() -> fitToContent(scroll, content));
        };
        free.setChecked(com.fongmi.android.tv.setting.Setting.isLanFreeAccess());
        free.setOnCheckedChangeListener((view, checked) -> {
            com.fongmi.android.tv.setting.Setting.putLanFreeAccess(checked);
            applyFree.run();
            // 设置页那一行的摘要按免授权/接收状态算，切了开关要立刻跟着变。
            refresh.run();
        });
        applyFree.run();
        // 电视端走遥控器焦点，但只加外框、不铺底色：铺浅底会把开关文字和按钮文字压住，
        // 反而比原对话框更难看清。按钮保留原有填充外观，只在聚焦时描边。
        outlineSwitch(enabled);
        outlineButton(generate);
        outlineButton(pair);
        outlineButton(devices);
        outlineButton(revokeAll);
        AlertDialog dialog = builder.setTitle(R.string.lan_pairing_entry).setView(scroll)
                .setNegativeButton(android.R.string.cancel, null).create();
        if (!LanRemotePairDialog.open(owner, dialog, refresh)) return;
        // 遥控器进来时焦点原本落在可选中/可聚焦的说明文字上，要连按几次方向键才走到第一个开关。
        // 这里直接把焦点放到“接收端开关”上，进页面按一下上下左右就能操作。
        // 免授权开关排在第一位，焦点直接给它。
        focusFirst(dialog, scroll, content, free);
        fitToContent(scroll, content);

        class Manager {
            void run(Operation operation) {
                enabled.setEnabled(false);
                generate.setEnabled(false);
                pair.setEnabled(false);
                devices.setEnabled(false);
                revokeAll.setEnabled(false);
                code.setVisibility(View.GONE);
                digest.setVisibility(View.GONE);
                status.setText(R.string.lan_pairing_loading);
                Task.execute(() -> {
                    Result result = null;
                    boolean failed = false;
                    try {
                        result = operation.run();
                    } catch (RuntimeException e) {
                        failed = true;
                    }
                    Snapshot snapshot;
                    try {
                        snapshot = read();
                    } catch (RuntimeException e) {
                        snapshot = null;
                    }
                    boolean error = failed;
                    Snapshot current = snapshot;
                    Result outcome = result;
                    App.post(() -> {
                        refresh.run();
                        if (!dialog.isShowing() || !LanRemotePairDialog.visible(activity)) return;
                        if (current == null || error) Notify.show(R.string.lan_pairing_storage_error);
                        if (current == null) {
                            status.setText(R.string.lan_pairing_storage_error);
                            return;
                        }
                        render(current);
                        if (outcome == null) return;
                        if (outcome.code != null && current.enabled && !current.fingerprint.isEmpty()) {
                            code.setText(context.getString(R.string.lan_pairing_code, outcome.code));
                            digest.setText(context.getString(R.string.lan_pairing_fingerprint, LanRemotePairDialog.grouped(current.fingerprint)));
                            code.setVisibility(View.VISIBLE);
                            digest.setVisibility(View.VISIBLE);
                        } else if (outcome.preparing) status.setText(R.string.lan_pairing_preparing);
                        if (outcome.revoked > 0) Notify.show(context.getString(R.string.lan_pairing_revoked, outcome.revoked));
                    });
                });
            }

            void render(Snapshot snapshot) {
                status.setText(state(context, snapshot));
                enabled.setOnCheckedChangeListener(null);
                enabled.setChecked(snapshot.enabled);
                enabled.setOnCheckedChangeListener((view, checked) -> run(() -> {
                    LanPeers.get().setEnabled(checked);
                    if (checked) Server.get().start();
                    return null;
                }));
                enabled.setEnabled(true);
                generate.setEnabled(snapshot.enabled);
                // 主动配对与「接收开关」无关：本机是发起方，能不能配对只看对方是否开启接收，
                // 所以这个按钮跟着接收开关一起灰掉没有道理，这里始终可点。
                pair.setEnabled(true);
                devices.setText(context.getString(R.string.lan_pairing_manage, snapshot.ids.size()));
                devices.setEnabled(!snapshot.ids.isEmpty());
                revokeAll.setEnabled(!snapshot.ids.isEmpty());
                devices.setOnClickListener(view -> {
                    String[] ids = snapshot.ids.toArray(new String[0]);
                    Task.execute(() -> {
                        String[] labels = deviceLabels(ids);
                        App.post(() -> {
                            if (!dialog.isShowing()) return;
                            AlertDialog list = builder(activity).setTitle(R.string.lan_pairing_entry)
                                    .setItems(labels, (popup, which) -> confirm(context.getString(R.string.lan_pairing_revoke_one, labels[which]), ids[which]))
                                    .setNegativeButton(android.R.string.cancel, null).create();
                            LanRemotePairDialog.open(owner, list, null);
                        });
                    });
                });
            }

            void confirm(String message, String id) {
                AlertDialog confirmation = builder(activity).setTitle(R.string.lan_pairing_revoke_confirm).setMessage(message)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.lan_pairing_revoke_confirm, (popup, which) -> run(() -> {
                            LanPairingController controller = LanPeers.get();
                            int count = 0;
                            if (id == null) {
                                for (String target : controller.partners().keySet()) if (controller.revoke(target)) count++;
                                if (count > 0) LanPeerStore.clearNames();
                            } else if (controller.revoke(id)) {
                                count++;
                                LanPeerStore.removeName(id);
                            }
                            return new Result(null, false, count);
                        })).create();
                LanRemotePairDialog.open(owner, confirmation, null);
            }
            /**
             * 主动发起配对：列出局域网里已发现、且还没配对的设备，选中一台就走现有的「配对接收设备」
             * 流程（探对方证书指纹 → 核对 → 输对方屏幕上的配对码）。用完的是一次性配对码，
             * 所以一个方向成功后，另一个方向就不必再走一遍投屏/推送入口。
             */
            void chooseTarget() {
                pair.setEnabled(false);
                status.setText(R.string.lan_pairing_pair_scanning);
                // 先扫一遍同网设备：只靠「发现缓存」时，对方如果没被推送/投屏扫过就不在列表里，
                // 用户看到的就是「两台机在同一局域网却互相发现不了」。扫描与推送同一套探测
                // （逐个试 9978~9998 的 /device），扫完再把缓存里的设备并进来。
                Task.execute(() -> {
                    scanLan();
                    List<Device> targets = new ArrayList<>();
                    List<String> labels = new ArrayList<>();
                    try {
                        Set<String> pairedIds = LanPeers.get().partners().keySet();
                        Set<String> used = new HashSet<>();
                        for (Device device : Device.getAll()) {
                            if (device.isDLNA()) continue;
                            if (device.getIp().isEmpty() || device.getUuid().isEmpty()) continue;
                            if (pairedIds.contains(device.getUuid())) continue;
                            String name = LanPeerStore.name(device.getUuid());
                            if (name.isEmpty()) name = device.getName();
                            String label = name.isEmpty() ? fallbackLabel(device.getUuid()) : name;
                            if (!used.add(label)) label = label + " · " + shortId(device.getUuid());
                            labels.add(label);
                            targets.add(LanRemotePairDialog.snapshot(device));
                        }
                    } catch (RuntimeException ignored) {
                        // 发现列表读不出来就按「没发现」处理，别把界面卡在这里。
                    }
                    // 扫描期间状态行显示的是「正在扫描…」，回到这一页要把接收状态写回去。
                    // 快照在后台线程读好再交给界面，别在主线程读控制器/证书。
                    Snapshot afterScan;
                    try {
                        afterScan = read();
                    } catch (RuntimeException e) {
                        afterScan = null;
                    }
                    Snapshot restore = afterScan;
                    App.post(() -> {
                        if (!dialog.isShowing()) {
                            pair.setEnabled(true);
                            return;
                        }
                        if (restore != null) render(restore);
                        if (targets.isEmpty()) {
                            Notify.show(R.string.lan_pairing_pair_no_device);
                            pair.setEnabled(true);
                            return;
                        }
                        String[] items = labels.toArray(new String[0]);
                        AlertDialog picker = builder(activity).setTitle(R.string.lan_pairing_pair_pick)
                                .setItems(items, (popup, which) -> start(targets.get(which)))
                                .setNegativeButton(android.R.string.cancel, null).create();
                        LanRemotePairDialog.open(owner, picker, () -> pair.setEnabled(true));
                    });
                });
            }

            /** 同网扫描（不拉起本机接收服务），最多等 SCAN_TIMEOUT_MS，扫到多少算多少。 */
            void scanLan() {
                java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                ScanTask scan = new ScanTask(new ScanTask.Listener() {
                    @Override
                    public void onFind(Device device) {
                        // ScanTask 已经把设备落库（Device.save），这里只需要知道「扫完了」。
                    }

                    @Override
                    public void onFinish() {
                        latch.countDown();
                    }
                });
                try {
                    scan.startScanOnly();
                    latch.await(SCAN_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } catch (RuntimeException e) {
                    // 扫描本身失败不该挡住配对：缓存里有设备就照样列出来。
                    android.util.Log.w("LanPairing", "同网扫描失败：" + e);
                } finally {
                    scan.stop();
                }
            }

            void start(Device target) {
                LanRemotePairDialog.withPairing(activity, target,
                        () -> dialog.isShowing() && LanRemotePairDialog.visible(activity),
                        () -> Notify.show(R.string.lan_pairing_pair_done),
                        () -> {});
            }
        }
        Manager manager = new Manager();
        pair.setOnClickListener(view -> manager.chooseTarget());
        generate.setOnClickListener(view -> manager.run(() -> {
            if (fingerprint().isEmpty()) {
                Server.get().start();
                return new Result(null, true, 0);
            }
            return new Result(LanPeers.get().issuePairingCode(), false, 0);
        }));
        revokeAll.setOnClickListener(view -> manager.confirm(context.getString(R.string.lan_pairing_revoke_all_confirm), null));
        manager.run(() -> null);
    }

    private static String[] deviceLabels(String[] ids) {
        Map<String, String> discovered = new HashMap<>();
        try {
            for (Device device : Device.getAll()) if (!device.getName().isEmpty()) discovered.put(device.getUuid(), device.getName());
        } catch (RuntimeException ignored) {
            // The registry is authoritative; local discovery names are optional.
        }
        String[] labels = new String[ids.length];
        Set<String> used = new HashSet<>();
        for (int i = 0; i < ids.length; i++) {
            // 名字优先：接收时存下的（发送端上报）→ 本地发现缓存 → 实在没有就只给短号，
            // 不再把整串 64 位十六进制糊在列表里，用户根本对不上是哪台设备。
            String name = LanPeerStore.name(ids[i]);
            if (name.isEmpty()) name = discovered.getOrDefault(ids[i], "");
            String label = name.isEmpty() ? fallbackLabel(ids[i]) : name;
            // 同名设备（两台同型号）用短号区分，避免撤销时选错。
            if (!used.add(label)) label = label + " · " + shortId(ids[i]);
            labels[i] = label;
        }
        return labels;
    }

    private static String fallbackLabel(String id) {
        return ResUtil.getString(R.string.lan_pairing_unnamed, shortId(id));
    }

    private static String shortId(String id) {
        String value = id == null ? "" : id;
        return value.length() <= 8 ? value : value.substring(0, 8);
    }

    /**
     * 打开后把焦点放到第一个可操作的开关上。
     * <p>
     * 弹窗内容里的状态、策略说明、本机地址都是可选中文字，遥控器从第一个可聚焦控件开始按，
     * 要按三次方向键才落到按钮上。这里在布局完成后再请求一次焦点，并把该行滚到可见区域。
     */
    /**
     * 滚动容器高度贴住内容。
     *
     * <p>免授权开关开着的时候，下面整块授权组件都是 GONE，若容器还按整屏高度撑开，
     * 开关底下就会留一大片空白。这里把 ScrollView 的高度直接改成内容的实测高度。
     */
    private static void fitToContent(ScrollView scroll, View content) {
        content.post(() -> {
            int height = content.getHeight();
            if (height <= 0) return;
            ViewGroup.LayoutParams params = scroll.getLayoutParams();
            if (params == null || params.height == height) return;
            params.height = height;
            scroll.setLayoutParams(params);
        });
    }

    private static void focusFirst(AlertDialog dialog, ScrollView scroll, View row, View target) {
        View decor = dialog.getWindow() == null ? null : dialog.getWindow().getDecorView();
        if (decor == null) return;
        decor.post(() -> {
            if (!dialog.isShowing() || !target.isShown()) return;
            target.requestFocus();
            scroll.requestChildRectangleOnScreen(row,
                    new Rect(target.getLeft(), target.getTop(), target.getRight(), target.getBottom()), false);
        });
    }

    private static WebHtvAlertDialogBuilder builder(Context context) {
        return new WebHtvAlertDialogBuilder(context, R.style.ThemeOverlay_WebHTV_Dialog);
    }

    private static MaterialButton button(LinearLayout content, int label) {
        MaterialButton button = new MaterialButton(content.getContext());
        button.setText(label);
        content.addView(button);
        return button;
    }

    /** 开关：焦点只画外框，不给整块浅底——浅底会把开关里的文字压住。 */
    private static void outlineSwitch(View view) {
        if (!Util.isLeanback()) return;
        view.setFocusable(true);
        view.setBackgroundResource(R.drawable.selector_lan_focus);
        int horizontal = ResUtil.dp2px(12);
        int vertical = ResUtil.dp2px(6);
        view.setPadding(horizontal, vertical, horizontal, vertical);
    }

    /** 按钮：保留原本的填充外观，只在聚焦时加一圈描边。 */
    private static void outlineButton(MaterialButton button) {
        if (!Util.isLeanback()) return;
        button.setFocusable(true);
        button.setStrokeColor(ColorStateList.valueOf(0xFF1A73E8));
        button.setOnFocusChangeListener((v, focused) -> ((MaterialButton) v).setStrokeWidth(ResUtil.dp2px(focused ? 2 : 0)));
    }

    private interface Operation {
        Result run();
    }

    private record Snapshot(boolean enabled, String fingerprint, String error, List<String> ids) {
    }

    private record Result(String code, boolean preparing, int revoked) {
    }
}
