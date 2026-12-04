package com.mil.cftunnel;

/** 用户可调配置 */
public final class Config {

    public int localPort = 8888;
    public String targetHost = "127.0.0.1";
    public int targetPort = 8080;
    /** http2 / quic */
    public String protocol = "http2";
    /** 0=auto 4=仅IPv4 6=仅IPv6 */
    public int edgeIpVersion = 0;
    public boolean keepAwake = true;
    /** 访问令牌，空字符串表示不启用 */
    public String token = "";
    /** 无限攻击测试模式：关闭防爆破锁定 */
    public boolean unlimitedAttack = false;
    /** 仅 Header 鉴权：拒绝 ?token= 查询参数，避免令牌出现在 URL/日志/Referer 里 */
    public boolean headerOnly = false;

    /**
     * Cloudflare 固定隧道 Token（named tunnel）。非空时不申请 trycloudflare 临时地址，
     * 因此不会触发 429 限额。留空则使用原有的临时隧道模式。
     */
    public String tunnelToken = "";
    /** 固定隧道在 Cloudflare 后台配置的对外域名，仅用于界面显示与复制 */
    public String publicHost = "";

    /** 是否使用固定隧道模式 */
    public boolean namedTunnel() {
        return tunnelToken != null && tunnelToken.trim().length() > 0;
    }

    public String localUrl() {
        return "http://127.0.0.1:" + localPort;
    }

    public String targetDesc() {
        return targetHost + ":" + targetPort;
    }
}

