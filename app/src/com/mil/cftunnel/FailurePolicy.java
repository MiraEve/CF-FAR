package com.mil.cftunnel;

import java.util.Locale;

/**
 * 失败分类与重连决策（纯 Java，无 Android 依赖，可单测）。
 *
 * 为什么单独抽出来：429 是 Cloudflare 对临时隧道的配额限制，不是本机故障。
 * 对它重试只会让限流加重，必须与真实的网络抖动区别对待。
 */
public final class FailurePolicy {

    public static final String NONE = "";
    /** Cloudflare 临时隧道配额耗尽（429），必须停止重试并进入冷却 */
    public static final String RATE_LIMIT = "RATE_LIMIT";
    /** 固定隧道 token 无效，重试无意义 */
    public static final String AUTH = "AUTH";
    /** 临时隧道分配失败但非限额，重试无意义 */
    public static final String PROVISION = "PROVISION";
    /** 其它网络类故障，允许退避重连 */
    public static final String OTHER = "OTHER";

    /** 触发 429 后的冷却窗口（秒）；窗口内再点启动直接拒绝，防止继续撞限额 */
    public static final int RATE_LIMIT_COOLDOWN_SEC = 90;

    private FailurePolicy() {
    }

    /** 对 cloudflared 的一行输出分类；正常输出返回 NONE。 */
    public static String classifyLine(String line) {
        if (line == null) {
            return NONE;
        }
        String s = line.toLowerCase(Locale.ROOT);
        boolean has429 = s.contains("429");
        boolean status429 = has429 && (s.contains("status") || s.contains("provision")
                || s.contains("too many") || s.contains("http") || s.contains("code"));
        if (status429 || s.contains("too many requests") || s.contains("rate limit")) {
            return RATE_LIMIT;
        }
        if (s.contains("invalid token") || s.contains("token is invalid")
                || s.contains("unauthorized") || s.contains("authentication failed")) {
            return AUTH;
        }
        if (s.contains("provisioning failed") || s.contains("failed to create tunnel")
                || s.contains("tunnel creation failed")) {
            return PROVISION;
        }
        return NONE;
    }

    /** 是否允许自动重连。限流、鉴权、分配失败都必须停。 */
    public static boolean shouldReconnect(String kind) {
        return !RATE_LIMIT.equals(kind) && !AUTH.equals(kind) && !PROVISION.equals(kind);
    }

    /** 重连延迟（秒）；0 表示不重连。保留原有的线性退避用于真实网络故障。 */
    public static int delaySeconds(String kind, int restartCount) {
        if (!shouldReconnect(kind)) {
            return 0;
        }
        int n = restartCount < 1 ? 1 : restartCount;
        return Math.min(30, 2 * n);
    }

    /** 给界面看的短文案，明确说明是「对方限额」而不是「App 坏了」。 */
    public static String rateLimitTitle() {
        return "临时隧道被 Cloudflare 限流（429）";
    }

    public static String rateLimitAdvice(long remainSec) {
        String head = remainSec > 0
                ? "已停止重连，冷却 " + remainSec + " 秒（继续重试只会延长限额）"
                : "已停止重连（继续重试只会延长限额）";
        return head + "。\n"
                + "① 切换网络：WiFi ↔ 手机流量，出口 IP 变了通常立刻恢复；\n"
                + "② 等 10-30 分钟后再点启动；\n"
                + "③ 要稳定使用，填「固定隧道 Token」——不经过临时隧道，不受此限额影响。";
    }
}
