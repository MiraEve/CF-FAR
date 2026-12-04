package com.mil.cftunnel;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import android.widget.Toast;

public class MainActivity extends Activity {

    private EditText etLocalPort;
    private EditText etToken;
    private TextView tvAlert;
    private TextView tvErrorAlert;
    private String lastSeenError = "";
    private EditText etTunnelToken;
    private EditText etPublicHost;
    private TextView tvTokenState;
    private TextView tvVersion;
    private android.widget.CheckBox cbUnlimited;
    private TextView tvAuditAlert;
    private android.widget.CheckBox cbHeaderOnly;
    private TextView tvHeaderOnlyState;
    private boolean suppressAutoRestart;
    private long lastSeenBackendFail;
    private int lastSeenAccess = 0;
    private Intent pendingStart;
    private EditText etHost;
    private EditText etTargetPort;
    private RadioGroup rgProtocol;
    private TextView tvState;
    private TextView tvUrl;
    private TextView tvLog;
    private ScrollView svLog;
    private Button btnStart;
    private Button btnStop;
    private TextView tvLatency;
    private TextView tvLatencyState;
    private TextView tvSecAllowed;
    private TextView tvSecBlocked;
    private TextView tvSecState;
    private TextView tvSecLast;
    private volatile boolean latencyLoop = true;
    /** 界面不在前台时暂停探测：TCP 连接同样会唤醒射频，后台跑没意义 */
    private volatile boolean latencyPaused = false;
    private volatile String latencyUrl = "";
    private volatile long latencyMs = -1L;
    private volatile boolean latencyTimeout = false;
    private volatile int latencySamplesOk = 0;
    private volatile long latencyJitterMs = -1L;

    private boolean autoScroll = true;
    private volatile boolean logTouching = false;
    private volatile boolean dirty;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final Logger.Listener logListener = new Logger.Listener() {
        public void onLog(String line) {
            dirty = true;
        }
    };

    private final Runnable refresher = new Runnable() {
        public void run() {
            if (dirty && !logTouching) {
                dirty = false;
                boolean wasAtBottom = svLog.getChildAt(0) == null ||
                        svLog.getChildAt(0).getBottom() - (svLog.getScrollY() + svLog.getHeight()) < 48;
                tvLog.setText(renderLog(Logger.tail(320)));
                if (autoScroll && wasAtBottom) {
                    svLog.post(new Runnable() {
                        public void run() { svLog.fullScroll(View.FOCUS_DOWN); }
                    });
                }
            }
            refreshStatus();
            ui.postDelayed(this, 700);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);

        Logger.init(new java.io.File(getFilesDir(), "tunnel.log"));

        etLocalPort = (EditText) findViewById(R.id.etLocalPort);
        etToken = (EditText) findViewById(R.id.etToken);
        etTunnelToken = (EditText) findViewById(R.id.etTunnelToken);
        etPublicHost = (EditText) findViewById(R.id.etPublicHost);
        tvErrorAlert = (TextView) findViewById(R.id.tvErrorAlert);
        tvErrorAlert.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                v.setVisibility(View.GONE);
                lastSeenError = TunnelService.lastError == null ? "" : TunnelService.lastError;
            }
        });
        tvAlert = (TextView) findViewById(R.id.tvAlert);
        tvTokenState = (TextView) findViewById(R.id.tvTokenState);
        tvVersion = (TextView) findViewById(R.id.tvVersion);
        tvVersion.setText("v" + appVersion() + " · " + android.os.Build.SUPPORTED_ABIS[0]);
        cbUnlimited = (android.widget.CheckBox) findViewById(R.id.cbUnlimited);
        tvAuditAlert = (TextView) findViewById(R.id.tvAuditAlert);
        cbHeaderOnly = (android.widget.CheckBox) findViewById(R.id.cbHeaderOnly);
        tvHeaderOnlyState = (TextView) findViewById(R.id.tvHeaderOnlyState);
        cbHeaderOnly.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton b, boolean checked) {
                // 落盘只是"记住了"，真正决定网关行为的是运行中的那个实例。
                // 不重启的话，网关仍按启动时的 headerOnly 走 —— 这正是
                // "我明明关了仅 Header，链接却还是报 401" 的根因。
                getSharedPreferences("cfg", MODE_PRIVATE).edit()
                        .putBoolean("headerOnly", checked).apply();
                updateHeaderOnlyState();
                if (suppressAutoRestart) {
                    return;
                }
                restartIfRunning(checked != TunnelService.headerOnlyActive,
                        checked ? "仅 Header 鉴权已开启" : "仅 Header 鉴权已关闭");
            }
        });
        updateAuditState();
        cbUnlimited.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton b, boolean checked) {
                updateAuditState();
                // 勾选状态立刻落盘，不依赖点「启动」
                getSharedPreferences("cfg", MODE_PRIVATE).edit()
                        .putBoolean("unlimitedAttack", checked).apply();
                if (suppressAutoRestart) {
                    return;
                }
                restartIfRunning(checked != TunnelService.unlimitedAttackActive,
                        checked ? "无限攻击测试模式已开启" : "无限攻击测试模式已关闭");
            }
        });
        tvAlert.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                tvAlert.setVisibility(View.GONE);
            }
        });
        findViewById(R.id.btnGenToken).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                etToken.setText(genToken());
                updateTokenState();
                toast("已生成 32 位随机令牌（约 190 bit 熵）");
            }
        });
        findViewById(R.id.btnSelfTest).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                selfTest();
            }
        });
        etToken.addTextChangedListener(new android.text.TextWatcher() {
            public void afterTextChanged(android.text.Editable s) {
                updateTokenState();
            }
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }
        });
        etHost = (EditText) findViewById(R.id.etHost);
        etTargetPort = (EditText) findViewById(R.id.etTargetPort);
        rgProtocol = (RadioGroup) findViewById(R.id.rgProtocol);
        tvState = (TextView) findViewById(R.id.tvState);
        tvUrl = (TextView) findViewById(R.id.tvUrl);
        tvLog = (TextView) findViewById(R.id.tvLog);
        svLog = (ScrollView) findViewById(R.id.svLog);
        tvLatency = (TextView) findViewById(R.id.tvLatency);
        tvLatencyState = (TextView) findViewById(R.id.tvLatencyState);
        tvSecAllowed = (TextView) findViewById(R.id.tvSecAllowed);
        tvSecBlocked = (TextView) findViewById(R.id.tvSecBlocked);
        tvSecState = (TextView) findViewById(R.id.tvSecState);
        tvSecLast = (TextView) findViewById(R.id.tvSecLast);
        svLog.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, android.view.MotionEvent event) {
                int action = event.getActionMasked();
                if (action == android.view.MotionEvent.ACTION_DOWN || action == android.view.MotionEvent.ACTION_MOVE) {
                    logTouching = true;
                } else if (action == android.view.MotionEvent.ACTION_UP || action == android.view.MotionEvent.ACTION_CANCEL) {
                    logTouching = false;
                }
                return false;
            }
        });
        svLog.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            public void onScrollChange(View v, int x, int y, int oldX, int oldY) {
                autoScroll = svLog.getChildAt(0) == null ||
                        svLog.getChildAt(0).getBottom() - (y + svLog.getHeight()) < 48;
            }
        });
        btnStart = (Button) findViewById(R.id.btnStart);
        btnStop = (Button) findViewById(R.id.btnStop);

        etHost.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);

        loadPrefs();

        btnStart.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startTunnel();
            }
        });
        btnStop.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                stopTunnel();
            }
        });
        findViewById(R.id.btnCopyUrl).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                copyUrlWithToken();
            }
        });
        findViewById(R.id.btnCopyHeader).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                copyHeaderToken();
            }
        });
        findViewById(R.id.btnCopyCurl).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                copyCurl();
            }
        });
        findViewById(R.id.btnCopyLog).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                copy(Logger.dump());
                toast("全部日志已复制（" + Logger.lineCount() + " 行）");
            }
        });
        findViewById(R.id.btnShareLog).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                shareLog();
            }
        });
        findViewById(R.id.btnClearLog).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Logger.clear();
                tvLog.setText("");
                toast("日志已清空");
            }
        });

        tvUrl.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                copyUrlWithToken();
            }
        });

        lastSeenAccess = TunnelService.accessCount;
        Logger.addListener(logListener);
        dirty = true;
        ui.post(refresher);
        startLatencyMonitor();
    }

    /** 隧道跑着的时候，改了生效条件就自动重启 —— 否则网关用的还是老配置 */
    private void restartIfRunning(boolean differs, String what) {
        if (!differs) {
            updateHeaderOnlyState();
            return;
        }
        boolean running = (TunnelService.state == TunnelService.STATE_STARTING
                || TunnelService.state == TunnelService.STATE_RUNNING);
        if (!running) {
            updateHeaderOnlyState();
            return;
        }
        toast(what + "，正在重启隧道使配置生效…");
        startTunnel();      // startTunnel 内部发现隧道在跑，会 stop -> 延时 -> start
    }

    private void loadPrefs() {
        suppressAutoRestart = true;
        try {
            loadPrefsInner();
        } finally {
            suppressAutoRestart = false;
        }
        updateHeaderOnlyState();
    }

    /** 开关勾选值 vs 网关真正生效值，两者必须能被看见地对齐 */
    private void updateHeaderOnlyState() {
        if (tvHeaderOnlyState == null || cbHeaderOnly == null) {
            return;
        }
        boolean want = cbHeaderOnly.isChecked();
        boolean active = TunnelService.headerOnlyActive;
        boolean running = (TunnelService.state == TunnelService.STATE_STARTING
                || TunnelService.state == TunnelService.STATE_RUNNING);
        if (!running) {
            tvHeaderOnlyState.setTextColor(0xFF9E9E9E);
            tvHeaderOnlyState.setText(want
                    ? "○ 仅 Header（未运行，启动后 ?token= 将被拒绝）"
                    : "○ 未运行 —— 启动后链接 / Header 都可用");
        } else if (want != active) {
            tvHeaderOnlyState.setTextColor(0xFFEF6C00);
            tvHeaderOnlyState.setText("⚠ 设置与网关不一致，正在重启生效…");
        } else if (want) {
            tvHeaderOnlyState.setTextColor(0xFF1565C0);
            tvHeaderOnlyState.setText("■ 仅 Header 已生效 —— ?token= 一律 401，请用 Header 按钮");
        } else {
            tvHeaderOnlyState.setTextColor(0xFF2E7D32);
            tvHeaderOnlyState.setText("■ 三种方式都可用 —— 链接可直接打开");
        }
    }

    private void loadPrefsInner() {
        SharedPreferences sp = getSharedPreferences("cfg", MODE_PRIVATE);
        etLocalPort.setText(String.valueOf(sp.getInt("localPort", 8888)));
        etHost.setText(sp.getString("targetHost", "127.0.0.1"));
        etTargetPort.setText(String.valueOf(sp.getInt("targetPort", 8080)));
        etToken.setText(sp.getString("token", ""));
        etTunnelToken.setText(sp.getString("tunnelToken", ""));
        etPublicHost.setText(sp.getString("publicHost", ""));
        cbUnlimited.setChecked(sp.getBoolean("unlimitedAttack", false));
        cbHeaderOnly.setChecked(sp.getBoolean("headerOnly", false));
        String p = sp.getString("protocol", "http2");
        if ("quic".equals(p)) {
            rgProtocol.check(R.id.rbQuic);
        } else {
            rgProtocol.check(R.id.rbHttp2);
        }
        tvLog.setText(Logger.tail(200));
    }

    private void savePrefs(Config c) {
        SharedPreferences sp = getSharedPreferences("cfg", MODE_PRIVATE);
        sp.edit()
                .putInt("localPort", c.localPort)
                .putString("targetHost", c.targetHost)
                .putInt("targetPort", c.targetPort)
                .putString("protocol", c.protocol)
                .putString("token", c.token)
                .putBoolean("unlimitedAttack", c.unlimitedAttack)
                .putBoolean("headerOnly", c.headerOnly)
                .putString("tunnelToken", c.tunnelToken)
                .putString("publicHost", c.publicHost)
                .apply();
    }

    private int parseInt(EditText et, int def, String name) {
        try {
            String s = et.getText().toString().trim();
            if (s.length() == 0) {
                return def;
            }
            int v = Integer.parseInt(s);
            if (v < 1 || v > 65535) {
                toast(name + " 需在 1-65535 之间");
                return -1;
            }
            return v;
        } catch (Throwable e) {
            toast(name + " 不是合法数字");
            return -1;
        }
    }

    private void startTunnel() {
        lastSeenError = "";
        if (tvErrorAlert != null) {
            tvErrorAlert.setVisibility(View.GONE);
        }
        Config c = new Config();
        int lp = parseInt(etLocalPort, 8888, "本地端口");
        if (lp < 0) {
            return;
        }
        int tp = parseInt(etTargetPort, 8080, "目标端口");
        if (tp < 0) {
            return;
        }
        String host = etHost.getText().toString().trim();
        if (host.length() == 0) {
            host = "127.0.0.1";
        }
        String hl = host.toLowerCase();
        boolean loopback = hl.equals("127.0.0.1") || hl.equals("localhost") || hl.equals("::1") || hl.equals("0.0.0.0");
        if (loopback && tp == lp) {
            toast("本地端口不能和目标端口相同（会自己转发给自己），请把本地端口改成如 8888");
            return;
        }
        c.localPort = lp;
        c.targetHost = host;
        c.targetPort = tp;
        c.protocol = rgProtocol.getCheckedRadioButtonId() == R.id.rbQuic ? "quic" : "http2";
        c.token = etToken.getText().toString().trim();
        c.tunnelToken = etTunnelToken.getText().toString().trim();
        c.publicHost = etPublicHost.getText().toString().trim();
        c.unlimitedAttack = cbUnlimited.isChecked();
        c.headerOnly = cbHeaderOnly.isChecked();
        c.keepAwake = true;
        savePrefs(c);

        Intent i = new Intent(this, TunnelService.class);
        i.setAction(TunnelService.ACTION_START);
        i.putExtra("localPort", c.localPort);
        i.putExtra("targetHost", c.targetHost);
        i.putExtra("targetPort", c.targetPort);
        i.putExtra("protocol", c.protocol);
        i.putExtra("keepAwake", c.keepAwake);
        i.putExtra("token", c.token);
        i.putExtra("tunnelToken", c.tunnelToken);
        i.putExtra("publicHost", c.publicHost);
        i.putExtra("unlimitedAttack", c.unlimitedAttack);
        i.putExtra("headerOnly", c.headerOnly);
        pendingStart = i;

        boolean running = (TunnelService.state == TunnelService.STATE_STARTING
                || TunnelService.state == TunnelService.STATE_RUNNING);
        if (running) {
            // 运行中改了参数（尤其令牌）必须真正重启才生效
            Intent stop = new Intent(this, TunnelService.class);
            stop.setAction(TunnelService.ACTION_STOP);
            startService(stop);
            toast("配置已更新，正在重启隧道…");
            ui.postDelayed(new Runnable() {
                public void run() {
                    startService(pendingStart);
                }
            }, 1000);
        } else {
            startService(i);
            toast(c.unlimitedAttack ? "⚠ 无限攻击测试模式已开启，防爆破已关闭"
                    : "正在启动，首次运行需要释放二进制，请稍候");
        }

        tvState.setText("状态: 启动中 ...");
    }

    private void stopTunnel() {
        Intent i = new Intent(this, TunnelService.class);
        i.setAction(TunnelService.ACTION_STOP);
        startService(i);
        tvState.setText("状态: 停止中 ...");
    }

    /** 审计模式提示条：勾选才显示，明确告诉用户已关闭防爆破以及怎么关回去 */
    private void updateAuditState() {
        if (tvAuditAlert == null || cbUnlimited == null) {
            return;
        }
        tvAuditAlert.setVisibility(cbUnlimited.isChecked() ? View.VISIBLE : View.GONE);
    }

    /**
     * Measures TCP connect time to the Cloudflare edge behind the public tunnel hostname.
     * DNS lookup is deliberately outside the timed section; this is TCP RTT approximation,
     * not ICMP ping and not an end-to-end measurement of the local origin service.
     */
    private void startLatencyMonitor() {
        Thread t = new Thread(new Runnable() {
            public void run() {
                while (latencyLoop) {
                    if (latencyPaused) {
                        try { Thread.sleep(1000); } catch (InterruptedException ignored) { }
                        continue;
                    }
                    final String current = TunnelService.publicUrl;
                    if (TunnelService.state == TunnelService.STATE_RUNNING && current != null && current.length() > 0) {
                        long[] samples = new long[5];
                        int ok = 0;
                        try {
                            URL parsed = new URL(current);
                            String host = parsed.getHost();
                            int port = parsed.getPort() > 0 ? parsed.getPort() : ("https".equalsIgnoreCase(parsed.getProtocol()) ? 443 : 80);
                            // Resolve once per round so DNS latency does not pollute TCP connect timing.
                            InetAddress[] addresses = InetAddress.getAllByName(host);
                            for (int i = 0; i < 5 && latencyLoop; i++) {
                                Socket socket = new Socket();
                                long began = android.os.SystemClock.elapsedRealtime();
                                try {
                                    socket.connect(new InetSocketAddress(addresses[i % addresses.length], port), 2200);
                                    samples[ok++] = android.os.SystemClock.elapsedRealtime() - began;
                                } catch (Exception ignored) {
                                    // A failed connect is counted as packet/connect loss for this round.
                                } finally {
                                    try { socket.close(); } catch (Exception ignored) { }
                                }
                                if (i < 4) try { Thread.sleep(180); } catch (InterruptedException ignored) { }
                            }
                            latencySamplesOk = ok;
                            latencyUrl = current;
                            latencyTimeout = ok < 3; // Require a majority, not one lucky success.
                            if (ok >= 3) {
                                java.util.Arrays.sort(samples, 0, ok);
                                latencyMs = samples[ok / 2];
                                latencyJitterMs = samples[ok - 1] - samples[0];
                            } else {
                                latencyMs = -1L;
                                latencyJitterMs = -1L;
                            }
                        } catch (Exception e) {
                            latencyUrl = current;
                            latencySamplesOk = 0;
                            latencyTimeout = true;
                            latencyMs = -1L;
                            latencyJitterMs = -1L;
                        }
                    } else {
                        latencyMs = -1L;
                        latencySamplesOk = 0;
                        latencyTimeout = false;
                        latencyJitterMs = -1L;
                        latencyUrl = "";
                    }
                    ui.post(new Runnable() { public void run() { updateLatencyView(); } });
                    try { Thread.sleep(8000); } catch (InterruptedException ignored) { }
                }
            }
        }, "edge-tcp-monitor");
        t.setDaemon(true);
        t.start();
    }

    private void updateLatencyView() {
        if (tvLatency == null || tvLatencyState == null) return;
        if (latencyUrl.length() == 0) {
            tvLatency.setText("-- ms");
            tvLatencyState.setText("等待隧道连接");
            tvLatencyState.setTextColor(0xFF8993A5);
        } else if (latencyTimeout || latencyMs < 0) {
            tvLatency.setText("-- ms");
            tvLatencyState.setText("边缘 TCP 连接失败 · 成功 " + latencySamplesOk + "/5");
            tvLatencyState.setTextColor(0xFFD14343);
        } else {
            tvLatency.setText(latencyMs + " ms");
            String grade = latencyMs < 100 ? "很快" : latencyMs < 200 ? "良好" : latencyMs < 400 ? "一般" : latencyMs < 800 ? "偏慢" : "较慢";
            tvLatencyState.setText("边缘 TCP · " + latencySamplesOk + "/5 · 抖动 " + latencyJitterMs + " ms · " + grade);
            tvLatencyState.setTextColor(latencyMs < 200 ? 0xFF16845B : latencyMs < 800 ? 0xFF9A6700 : 0xFFD14343);
        }
    }

    /**
     * 日志分级着色：威胁行红底加粗，扫一眼就能分辨"被拦了"还是"放行了"。
     * 颜色只在 Spannable 上设置，不改原始日志文本，复制/导出的内容不受影响。
     */
    private static final int C_THREAT = 0xFFFF6B6B;
    private static final int C_THREAT_BG = 0x33FF5F56;
    private static final int C_ALLOW = 0xFF4ADE80;
    private static final int C_SYS = 0xFF7DD3FC;
    private static final int C_DNS = 0xFF94A3B8;
    private static final int C_CF = 0xFF5B6B85;
    private static final int C_WARN = 0xFFFBBF24;
    private static final int C_DEFAULT = 0xFFCBD5E1;

    private static boolean isThreat(String ln) {
        if (ln.contains("[dns]")) {
            return false;   // DNS 中继 53 端口被拒是 Android 预期限制，不是安全事件
        }
        return ln.contains("拦截") || ln.contains("拒绝") || ln.contains("锁定")
                || ln.contains("未授权") || ln.contains("转发失败") || ln.contains("后端不可达")
                || ln.contains("401") || ln.contains("429") || ln.contains("失败")
                || ln.contains(" ERR ");
    }

    private static int colorOf(String ln) {
        if (isThreat(ln)) {
            return C_THREAT;
        }
        if (ln.contains("放行")) {
            return C_ALLOW;
        }
        if (ln.contains(" WRN ") || ln.contains("⚠")) {
            return C_WARN;
        }
        if (ln.contains("[sys]")) {
            return C_SYS;
        }
        if (ln.contains("[dns]")) {
            return C_DNS;
        }
        if (ln.contains("[cf]")) {
            return C_CF;
        }
        return C_DEFAULT;
    }

    private CharSequence renderLog(String raw) {
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
        if (raw == null) {
            return sb;
        }
        String[] lines = raw.split("\n");
        for (int i = 0; i < lines.length; i++) {
            String ln = lines[i];
            int start = sb.length();
            sb.append(ln);
            if (i < lines.length - 1) {
                sb.append("\n");
            }
            int end = sb.length();
            if (end <= start) {
                continue;
            }
            int span = android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE;
            sb.setSpan(new android.text.style.ForegroundColorSpan(colorOf(ln)), start, end, span);
            if (isThreat(ln)) {
                sb.setSpan(new android.text.style.BackgroundColorSpan(C_THREAT_BG), start, end, span);
                sb.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), start, end, span);
            }
        }
        return sb;
    }

    /** 安全概览卡：放行/拦截计数 + 最近事件的来源 IP */
    private void updateSecurityPanel() {
        if (tvSecAllowed == null) {
            return;
        }
        tvSecAllowed.setText(String.valueOf(TunnelService.allowedCount));
        tvSecBlocked.setText(String.valueOf(TunnelService.blockedCount));
        int st = TunnelService.state;
        if (st == TunnelService.STATE_RUNNING) {
            tvSecState.setText("防护中");
            tvSecState.setTextColor(0xFF0F9D63);
        } else if (st == TunnelService.STATE_STARTING) {
            tvSecState.setText("启动中");
            tvSecState.setTextColor(0xFFB7791F);
        } else {
            tvSecState.setText("待机");
            tvSecState.setTextColor(0xFF8993A5);
        }
        if (TunnelService.accessCount > 0) {
            String ip = TunnelService.lastAccessIp == null ? "--" : TunnelService.lastAccessIp;
            boolean ok = TunnelService.lastAccessAllowed;
            tvSecLast.setText((ok ? "最近放行  " : "最近拦截  ") + ip + "   " + TunnelService.lastAccessDesc);
            tvSecLast.setTextColor(ok ? 0xFF0F9D63 : 0xFFD14343);
        } else {
            tvSecLast.setText("暂无访问记录 —— 有人连接时显示来源 IP 与路径");
            tvSecLast.setTextColor(0xFF8993A5);
        }
    }

    private void refreshStatus() {
        updateSecurityPanel();
        updateTokenState();
        updateAuditState();
        updateHeaderOnlyState();
        // 启动失败（尤其 429 限流）必须显示在界面上，不能只写在日志里
        String err = TunnelService.lastError;
        if (err != null && err.length() > 0 && !err.equals(lastSeenError)
                && TunnelService.state == TunnelService.STATE_IDLE) {
            lastSeenError = err;
            tvErrorAlert.setVisibility(View.VISIBLE);
            tvErrorAlert.setText(err);
        }
        if (PortForwarder.lastBackendFailAt != lastSeenBackendFail) {
            lastSeenBackendFail = PortForwarder.lastBackendFailAt;
            if (lastSeenBackendFail > 0) {
                tvAlert.setVisibility(View.VISIBLE);
                tvAlert.setText("✖ " + PortForwarder.lastBackendFailMsg);
            }
        }
        if (TunnelService.accessCount != lastSeenAccess) {
            lastSeenAccess = TunnelService.accessCount;
            showAccessAlert();
        }
        int s = TunnelService.state;
        String u = TunnelService.publicUrl;
        switch (s) {
            case TunnelService.STATE_STARTING:
                tvState.setText("状态: 连接中 ...");
                break;
            case TunnelService.STATE_RUNNING:
                tvState.setText("状态: 运行中");
                break;
            case TunnelService.STATE_STOPPING:
                tvState.setText("状态: 停止中 ...");
                break;
            default:
                if (FailurePolicy.RATE_LIMIT.equals(TunnelService.lastFailureKind)) {
                    tvState.setText("状态: 限流暂停（看下方提示）");
                } else if (err != null && err.length() > 0) {
                    tvState.setText("状态: 启动失败（看下方提示）");
                } else {
                    tvState.setText("状态: 未运行");
                }
                break;
        }
        updateLatencyView();
        if (u != null && u.length() > 0) {
            tvUrl.setText(u + "\n（点击复制）");
        } else if (s == TunnelService.STATE_IDLE) {
            tvUrl.setText("—");
        }
    }

    /**
     * 令牌状态：四态实时反馈。
     * A 空          -> 红色：未启用
     * B 有令牌/未跑 -> 绿色：已填写，启动后生效
     * C 运行中且一致-> 绿色：已启用（N 位）生效中
     * D 运行中但不一致 -> 橙色：改了没重启
     */
    private void updateTokenState() {
        if (tvTokenState == null || etToken == null) {
            return;
        }
        String t = etToken.getText().toString().trim();
        boolean running = (TunnelService.state == TunnelService.STATE_STARTING
                || TunnelService.state == TunnelService.STATE_RUNNING);
        boolean same = TunnelService.tokenSig(t).equals(TunnelService.activeTokenSig);
        if (t.length() == 0) {
            tvTokenState.setTextColor(0xFFD50000);
            tvTokenState.setText("⚠️ 令牌: 未启用 —— 任何人拿到地址即可访问");
        } else if (!running) {
            tvTokenState.setTextColor(0xFF2E7D32);
            tvTokenState.setText("🔒 令牌: 已填写（" + t.length() + " 位），点「启动隧道」后生效");
        } else if (same && TunnelService.tokenActive) {
            tvTokenState.setTextColor(0xFF2E7D32);
            tvTokenState.setText("🔒 令牌: 已启用（" + TunnelService.tokenLen + " 位）· 生效中");
        } else {
            tvTokenState.setTextColor(0xFFEF6C00);
            tvTokenState.setText("⚠️ 令牌已修改，当前运行的是旧令牌（" + TunnelService.tokenLen
                    + " 位）—— 点「启动隧道」重启后生效");
        }
    }

    /** 从系统读版本号，避免源码和实际安装包对不上 */
    private String appVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable e) {
            return "?";
        }
    }

    private void showAccessAlert() {
        long ts = TunnelService.lastAccessAt;
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(ts);
        String time = String.format("%02d:%02d:%02d",
                cal.get(java.util.Calendar.HOUR_OF_DAY),
                cal.get(java.util.Calendar.MINUTE),
                cal.get(java.util.Calendar.SECOND));
        boolean ok = TunnelService.lastAccessAllowed;
        tvAlert.setVisibility(View.VISIBLE);
        tvAlert.setText("● 有人连接  第 " + TunnelService.accessCount + " 次   " + time
                + (ok ? "   已放行" : "   已拦截")
                + "\n   " + TunnelService.lastAccessDesc);
    }

    /** SecureRandom 走系统 CSPRNG（/dev/urandom），32 位 base62 约 190 bit 熵 */
    private String genToken() {
        final String chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        java.security.SecureRandom sr = new java.security.SecureRandom();
        StringBuilder sb = new StringBuilder(32);
        for (int i = 0; i < 32; i++) {
            sb.append(chars.charAt(sr.nextInt(chars.length())));
        }
        return sb.toString();
    }

    /** 方式一：短链式（?token=）。临时发给别人最省事，代价是令牌进 URL / 日志 / Referer。 */
    private void copyUrlWithToken() {
        String u = TunnelService.publicUrl;
        if (u == null || u.length() == 0) {
            toast("还没有生成隧道地址");
            return;
        }
        String t = etToken.getText().toString().trim();
        if (t.length() == 0) {
            copy(u);
            toast("地址已复制（未启用令牌）");
            return;
        }
        if (cbHeaderOnly.isChecked()) {
            copy(u);
            toast("仅 Header 模式：只复制地址，令牌请用「Header」按钮");
            return;
        }
        String enc;
        try {
            enc = java.net.URLEncoder.encode(t, "UTF-8");
        } catch (Throwable e) {
            enc = t;
        }
        copy(u + (u.indexOf('?') >= 0 ? "&" : "?") + "token=" + enc);
        toast("地址 + 令牌已复制（临时分享用）");
    }

    /** 方式二：只复制请求头，URL 保持干净，适合长期使用 */
    private void copyHeaderToken() {
        String t = etToken.getText().toString().trim();
        if (t.length() == 0) {
            toast("令牌为空，先点「随机」生成一个");
            return;
        }
        copy("Authorization: Bearer " + t);
        toast("已复制请求头 —— Authorization: Bearer " + maskToken(t));
    }

    /** 方式三：复制可直接粘贴执行的 curl 命令 */
    private void copyCurl() {
        String u = TunnelService.publicUrl;
        if (u == null || u.length() == 0) {
            toast("还没有生成隧道地址");
            return;
        }
        String t = etToken.getText().toString().trim();
        String cmd = t.length() == 0
                ? "curl -i \"" + u + "/\""
                : "curl -i -H \"Authorization: Bearer " + t + "\" \"" + u + "/\"";
        copy(cmd);
        toast("curl 命令已复制，可直接在终端粘贴执行");
    }

    private String maskToken(String t) {
        if (t.length() <= 8) {
            return "****";
        }
        return t.substring(0, 4) + "****" + t.substring(t.length() - 2);
    }

    /**
     * 自检：直接打本地网关端口。
     * 网关生效时，不带令牌的请求会被自家网关拦下返回 401，根本到不了后端服务。
     */
    private void selfTest() {
        final int port = parseInt(etLocalPort, 8888, "本地端口");
        if (port < 0) {
            return;
        }
        final String tk = etToken.getText().toString().trim();
        if (tk.length() == 0) {
            toast("令牌为空，网关未启用，自检无意义");
            return;
        }
        toast("自检中…");
        new Thread(new Runnable() {
            public void run() {
                String noTok = localGet(port, null);
                final String msg;
                if (noTok == null) {
                    msg = "自检失败：本地端口 " + port + " 无响应，请先点「启动」";
                } else if (noTok.contains(" 401 ")) {
                    msg = "自检通过 ✓ 网关已生效（无令牌被拦 401）";
                } else {
                    msg = "自检失败 ✗ 无令牌也能通过，网关没生效：请确认令牌已填 + 点过「启动」";
                }
                ui.post(new Runnable() {
                    public void run() {
                        toast(msg);
                        tvAlert.setVisibility(View.VISIBLE);
                        tvAlert.setText(msg);
                    }
                });
            }
        }, "selftest").start();
    }

    private String localGet(int port, String token) {
        java.net.Socket s = null;
        try {
            s = new java.net.Socket("127.0.0.1", port);
            s.setSoTimeout(5000);
            String req = "GET / HTTP/1.1\r\nHost: 127.0.0.1\r\nX-Self-Test: 1\r\n"
                    + (token != null ? "X-Auth-Token: " + token + "\r\n" : "")
                    + "Connection: close\r\n\r\n";
            s.getOutputStream().write(req.getBytes("ISO-8859-1"));
            s.getOutputStream().flush();
            byte[] buf = new byte[512];
            int n = s.getInputStream().read(buf);
            return n > 0 ? new String(buf, 0, n, "ISO-8859-1") : "";
        } catch (Throwable e) {
            return null;
        } finally {
            if (s != null) {
                try {
                    s.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private void copy(String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("cftunnel", text));
        } catch (Throwable e) {
            toast("复制失败: " + e);
        }
    }

    private void shareLog() {
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_SUBJECT, "Cloudflare 隧道日志");
            i.putExtra(Intent.EXTRA_TEXT, Logger.dump());
            startActivity(Intent.createChooser(i, "分享日志"));
        } catch (Throwable e) {
            toast("分享失败: " + e);
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        latencyPaused = false;
        updateTokenState();
        refreshStatus();
    }

    @Override
    protected void onPause() {
        latencyPaused = true;
        super.onPause();
    }

    protected void onDestroy() {
        Logger.removeListener(logListener);
        ui.removeCallbacks(refresher);
        latencyLoop = false;
        super.onDestroy();
    }
}

