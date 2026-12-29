package com.fongmi.android.tv.server;

import com.fongmi.android.tv.server.LanActionGate.Verdict;
import com.github.catvod.crawler.SpiderDebug;

import fi.iki.elonen.NanoHTTPD.IHTTPSession;
import fi.iki.elonen.NanoHTTPD.Response;

/**
 * 局域网控制授权的统一入口。
 *
 * <p>{@code /action} 由 {@link com.fongmi.android.tv.server.process.Action} 做动作级判定；其它能读本机数据、
 * 能改本机状态的通路（文件列表/上传/删除、消息与嗅探、中转设置、PC 管理端）都先过这里做设备级判定。
 *
 * <p>判据与配对完全一致，与动作类别无关、明文与 HTTPS 共用：已配对设备（凭据匹配，或来源地址是配对时
 * 记下的地址）与本机回环放行，其余一律拒绝。设备身份只来自配对，不用局域网「发现」。
 */
public final class LanAccess {

    private LanAccess() {
    }

    /** 设备级结论；{@code null} 表示放行。 */
    public static Verdict check(IHTTPSession session) {
        // 本机回环先放行：本机读自己的配置、字幕、备份走的都是 http://127.0.0.1:<port>/...，
        // 回环在设备上只可能是本机进程，不需要配对，也不受接收开关影响。
        String address = session.getRemoteIpAddress();
        if (isLoopback(address)) return null;
        LanPairingController controller = LanPeers.get();
        if (!controller.isEnabled()) return LanActionGate.decide(LanPeerAuthorization.Decision.DISABLED);
        String device = LanActionGate.header(session.getHeaders(), LanActionGate.HEADER_DEVICE);
        String credential = LanActionGate.header(session.getHeaders(), LanActionGate.HEADER_CREDENTIAL);
        LanPeerAuthorization.Decision paired = controller.authorizeDevice(device, credential);
        if (paired == LanPeerAuthorization.Decision.ALLOW) {
            LanPeerStore.putName(device, LanActionGate.deviceName(session.getHeaders()));
            LanPeerStore.putAddress(device, address);
            return null;
        }
        if (!pairedDeviceAt(address).isEmpty()) return null;
        return LanActionGate.decide(paired);
    }

    /** 不通过时直接返回 403 响应，通过返回 {@code null}。 */
    public static Response deny(IHTTPSession session) {
        Verdict verdict = check(session);
        if (verdict == null) return null;
        SpiderDebug.log("lan-access", "denied:%s from=%s path=%s", verdict.message(),
                session.getRemoteIpAddress(), session.getUri());
        Response.Status status = Response.Status.lookup(verdict.status());
        return Nano.error(status == null ? Response.Status.FORBIDDEN : status, "LAN action denied: " + verdict.message());
    }

    /** 来源地址对应的已配对设备 uuid，认不出返回空串。 */
    public static String pairedDeviceAt(String address) {
        if (address == null || address.isEmpty()) return "";
        return LanPeerStore.pairedDeviceAt(address);
    }

    public static boolean isLoopback(String address) {
        if (address == null) return false;
        return "127.0.0.1".equals(address) || "::1".equals(address) || "0:0:0:0:0:0:0:1".equals(address)
                || address.startsWith("127.") || "localhost".equalsIgnoreCase(address);
    }
}
