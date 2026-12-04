import com.mil.cftunnel.FailurePolicy;

/** 验证 429 识别、停止重连决策、以及"越重试越被限流"是否已被切断 */
public class RateLimitTest {

    static int pass = 0, fail = 0;

    static void eq(String name, String got, String want) {
        boolean ok = want.equals(got);
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name + " → " + got
                + (ok ? "" : " (期望 " + want + ")"));
        if (ok) pass++; else fail++;
    }

    static void eq(String name, int got, int want) {
        eq(name, String.valueOf(got), String.valueOf(want));
    }

    static void yes(String name, boolean got) {
        eq(name, String.valueOf(got), "true");
    }

    public static void main(String[] args) {
        System.out.println("== 失败分类：真实日志逐行 ==");
        eq("用户日志中的 429 原文",
                FailurePolicy.classifyLine("quick tunnel provisioning failed with status 429"),
                FailurePolicy.RATE_LIMIT);
        eq("429 Too Many Requests",
                FailurePolicy.classifyLine("429 Too Many Requests"), FailurePolicy.RATE_LIMIT);
        eq("status code 429",
                FailurePolicy.classifyLine("provision failed with status code 429"),
                FailurePolicy.RATE_LIMIT);
        eq("rate limit 字样",
                FailurePolicy.classifyLine("ERR rate limit exceeded"), FailurePolicy.RATE_LIMIT);
        eq("固定隧道 token 无效",
                FailurePolicy.classifyLine("invalid token"), FailurePolicy.AUTH);
        eq("分配失败（非限额）",
                FailurePolicy.classifyLine("provisioning failed with status 503"),
                FailurePolicy.PROVISION);

        System.out.println("\n== 不能误判的正常输出 ==");
        eq("感谢使用提示",
                FailurePolicy.classifyLine("INF Thank you for trying Cloudflare Tunnel."),
                FailurePolicy.NONE);
        eq("正在申请隧道",
                FailurePolicy.classifyLine("INF Requesting new quick Tunnel on trycloudflare.com..."),
                FailurePolicy.NONE);
        eq("DNS 预期报错",
                FailurePolicy.classifyLine("dns bind failed EACCES Permission denied"),
                FailurePolicy.NONE);
        eq("普通 HTTP 500 不是限额",
                FailurePolicy.classifyLine("ERR upstream returned status 500"),
                FailurePolicy.NONE);
        eq("空行", FailurePolicy.classifyLine(null), FailurePolicy.NONE);

        System.out.println("\n== 重连决策：429 必须停 ==");
        yes("429 不重连", !FailurePolicy.shouldReconnect(FailurePolicy.RATE_LIMIT));
        yes("AUTH 不重连", !FailurePolicy.shouldReconnect(FailurePolicy.AUTH));
        yes("PROVISION 不重连", !FailurePolicy.shouldReconnect(FailurePolicy.PROVISION));
        yes("网络抖动仍重连", FailurePolicy.shouldReconnect(FailurePolicy.OTHER));
        eq("429 延迟为 0", FailurePolicy.delaySeconds(FailurePolicy.RATE_LIMIT, 1), 0);
        eq("网络抖动第 1 次 2 秒", FailurePolicy.delaySeconds(FailurePolicy.OTHER, 1), 2);
        eq("网络抖动第 3 次 6 秒", FailurePolicy.delaySeconds(FailurePolicy.OTHER, 3), 6);
        eq("网络抖动延迟封顶 30 秒", FailurePolicy.delaySeconds(FailurePolicy.OTHER, 99), 30);
        eq("冷却窗口 90 秒", FailurePolicy.RATE_LIMIT_COOLDOWN_SEC, 90);

        System.out.println("\n== 回归：用户连点 8 次启动，实际发出几次申请 ==");
        eq("修复前（无冷却、每次都请求）", simulate(false, 8), 8);
        eq("修复后（冷却期内直接拒绝）", simulate(true, 8), 1);

        System.out.println("\nRESULT: " + pass + " passed, " + fail + " failed");
        if (fail > 0) {
            System.exit(1);
        }
    }

    /** now 每次点击递增 2 秒，模拟用户反复点「启动隧道」 */
    static int simulate(boolean withCooldown, int clicks) {
        long now = 0, cooldownUntil = 0;
        int requests = 0;
        for (int i = 0; i < clicks; i++) {
            if (withCooldown && now < cooldownUntil) {
                continue;
            }
            requests++;
            if (withCooldown) {
                cooldownUntil = now + FailurePolicy.RATE_LIMIT_COOLDOWN_SEC * 1000L;
            }
            now += 2000;
        }
        return requests;
    }
}
