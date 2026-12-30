package com.aiprojects.tailctl;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.StatusBarManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.BlendMode;
import android.graphics.BlendModeColorFilter;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * TailCtl - Google Material Design 3 (Material You) console for the rooted tailscaled module.
 */
public final class MainActivity extends Activity {

    private static final int REQ_PICK_FILES = 1001;
    private static final int REQ_PICK_ADB_PUB = 1002;

    private static final int TAB_NODES = 0;
    private static final int TAB_DROP = 1;
    private static final int TAB_NETWORK = 2;
    private static final int TAB_LOGS = 3;

    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private ThemeTokens t;
    private int currentTab = TAB_NODES;

    // App state
    private TailscaleModels.StatusSnapshot snapshot = new TailscaleModels.StatusSnapshot();
    private WirelessAdbController.AdbStatus adbStatus = new WirelessAdbController.AdbStatus();
    private MagicDnsHosts.Status magicDnsStatus = new MagicDnsHosts.Status();
    private TailscaleConfig.Flags cfgFlags = new TailscaleConfig.Flags();
    private List<TailscaleModels.ReceivedFile> receivedFiles = new ArrayList<>();
    private final Map<String, String> pingCache = new HashMap<>();
    private String selectedDropTarget = "";
    private String netcheckOutput = "";
    private String activeLogKey = "tailscaled";
    private String activeLogText = "正在加载日志…";
    private boolean busy = false;
    private boolean activityResumed = false;
    private int transitionalPollAttempts = 0;
    private static final int MAX_TRANSITIONAL_POLLS = 20;
    private static final long TRANSITIONAL_POLL_DELAY_MS = 1200L;

    private final Runnable transitionalPollTask = new Runnable() {
        @Override
        public void run() {
            if (!activityResumed || isFinishing() || isDestroyed()) return;
            if (busy || !isTransitionalState(snapshot)) return;
            pollTransitionalStatus();
        }
    };

    // Top bar & chrome
    private TextView topSubtitle;
    private ImageView refreshIcon;
    private ProgressBar topProgress;
    private LinearLayout contentContainer;
    private final View[] navPills = new View[4];
    private final ImageView[] navIcons = new ImageView[4];
    private final TextView[] navLabels = new TextView[4];

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        t = new ThemeTokens(this);
        applySystemBars();
        buildRootLayout();
        selectTab(TAB_NODES);
        refreshAll(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityResumed = true;
        if (!busy) {
            refreshAll(false);
        }
    }

    @Override
    protected void onPause() {
        activityResumed = false;
        cancelTransitionalPoll();
        super.onPause();
    }

    private static boolean isTransitionalState(TailscaleModels.StatusSnapshot s) {
        if (s == null || !s.rootAvailable || !s.moduleInstalled || !s.daemonRunning) return false;
        String st = s.backendState == null ? "" : s.backendState;
        return "Starting".equalsIgnoreCase(st)
                || "NoState".equalsIgnoreCase(st)
                || "Unknown".equalsIgnoreCase(st)
                || st.isEmpty();
    }

    private void cancelTransitionalPoll() {
        mainHandler.removeCallbacks(transitionalPollTask);
    }

    private void scheduleTransitionalPollIfNeeded() {
        cancelTransitionalPoll();
        if (!activityResumed || isFinishing() || isDestroyed()) return;
        if (isTransitionalState(snapshot) && transitionalPollAttempts < MAX_TRANSITIONAL_POLLS) {
            mainHandler.postDelayed(transitionalPollTask, TRANSITIONAL_POLL_DELAY_MS);
        }
    }

    private void pollTransitionalStatus() {
        transitionalPollAttempts++;
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final TailscaleModels.StatusSnapshot s = TailscaleClient.fetchStatus();
                final boolean nowRunning = s.daemonRunning && "Running".equalsIgnoreCase(s.backendState);
                final MagicDnsHosts.Status mdns = (nowRunning && s.rootAvailable)
                        ? MagicDnsHosts.syncAndFetchStatus(s.daemonRunning, s.backendState)
                        : null;
                final WirelessAdbController.AdbStatus adb = nowRunning
                        ? WirelessAdbController.fetchStatus()
                        : null;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        snapshot = s;
                        if (mdns != null) magicDnsStatus = mdns;
                        if (adb != null) adbStatus = adb;
                        ensureSelectedDropTarget();
                        updateTopSubtitle();
                        if (nowRunning) {
                            transitionalPollAttempts = 0;
                            TailscaleTileService.requestSync(MainActivity.this);
                            WirelessAdbController.requestTileSync(MainActivity.this);
                        }
                        if (currentTab == TAB_NODES || nowRunning) {
                            renderCurrentTab();
                        }
                        scheduleTransitionalPollIfNeeded();
                    }
                });
            }
        });
    }

    private void applySystemBars() {
        Window w = getWindow();
        if (w != null) {
            w.setStatusBarColor(t.surface);
            w.setNavigationBarColor(t.navBarBg);
        }
    }

    private void buildRootLayout() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(t.surface);
        root.setFitsSystemWindows(true);

        // --- M3 Top App Bar ---
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(t.dp(20), t.dp(12), t.dp(14), t.dp(10));
        topBar.setBackgroundColor(t.surface);

        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView appTitle = new TextView(this);
        appTitle.setText("TailCtl");
        appTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23);
        appTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        appTitle.setTextColor(t.onSurface);
        titleBox.addView(appTitle);

        topSubtitle = new TextView(this);
        topSubtitle.setText("正在连接底层守护进程…");
        topSubtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        topSubtitle.setTextColor(t.onSurfaceVariant);
        titleBox.addView(topSubtitle);

        topBar.addView(titleBox);

        FrameLayout refreshWrap = new FrameLayout(this);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(t.dp(44), t.dp(44));
        refreshWrap.setLayoutParams(rLp);
        refreshWrap.setBackground(t.rippleRounded(t.surfaceContainer, 22f));
        refreshWrap.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshAll(true);
            }
        });

        refreshIcon = new ImageView(this);
        Drawable refDrawable = getDrawable(R.drawable.ic_refresh);
        if (refDrawable != null) {
            refDrawable = refDrawable.mutate();
            applyTint(refDrawable, t.onSurfaceVariant);
            refreshIcon.setImageDrawable(refDrawable);
        }
        FrameLayout.LayoutParams iconLp = new FrameLayout.LayoutParams(t.dp(22), t.dp(22));
        iconLp.gravity = Gravity.CENTER;
        refreshWrap.addView(refreshIcon, iconLp);

        topProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        topProgress.setVisibility(View.GONE);
        FrameLayout.LayoutParams progLp = new FrameLayout.LayoutParams(t.dp(22), t.dp(22));
        progLp.gravity = Gravity.CENTER;
        refreshWrap.addView(topProgress, progLp);

        topBar.addView(refreshWrap);
        root.addView(topBar);

        // --- Scrollable Main Content ---
        ScrollView scrollView = new ScrollView(this);
        scrollView.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        scrollView.setFillViewport(true);
        scrollView.setVerticalScrollBarEnabled(false);

        contentContainer = new LinearLayout(this);
        contentContainer.setOrientation(LinearLayout.VERTICAL);
        contentContainer.setPadding(t.dp(16), t.dp(4), t.dp(16), t.dp(24));
        scrollView.addView(contentContainer);
        root.addView(scrollView);

        // --- M3 Bottom Navigation Bar ---
        View divider = new View(this);
        divider.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        divider.setBackgroundColor(t.isDark ? 0x1FFFFFFF : 0x14000000);
        root.addView(divider);

        LinearLayout navBar = new LinearLayout(this);
        navBar.setOrientation(LinearLayout.HORIZONTAL);
        navBar.setBackgroundColor(t.navBarBg);
        navBar.setPadding(t.dp(8), t.dp(8), t.dp(8), t.dp(10));

        String[] titles = {"设备", "传文件", "网络", "日志"};
        int[] icons = {
                R.drawable.ic_nav_devices,
                R.drawable.ic_nav_drop,
                R.drawable.ic_nav_network,
                R.drawable.ic_nav_logs
        };

        for (int i = 0; i < 4; i++) {
            final int tabIdx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            item.setPadding(0, t.dp(2), 0, t.dp(2));
            item.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    selectTab(tabIdx);
                }
            });

            FrameLayout pill = new FrameLayout(this);
            LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(t.dp(60), t.dp(32));
            pill.setLayoutParams(pillLp);

            ImageView iv = new ImageView(this);
            Drawable d = getDrawable(icons[i]);
            if (d != null) iv.setImageDrawable(d.mutate());
            FrameLayout.LayoutParams ivLp = new FrameLayout.LayoutParams(t.dp(22), t.dp(22));
            ivLp.gravity = Gravity.CENTER;
            pill.addView(iv, ivLp);

            TextView tv = new TextView(this);
            tv.setText(titles[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            tv.setGravity(Gravity.CENTER);
            tv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            tv.setPadding(0, t.dp(4), 0, 0);

            item.addView(pill);
            item.addView(tv);
            navBar.addView(item);

            navPills[i] = pill;
            navIcons[i] = iv;
            navLabels[i] = tv;
        }
        root.addView(navBar);

        setContentView(root);
    }

    private void selectTab(int tab) {
        currentTab = tab;
        for (int i = 0; i < 4; i++) {
            boolean active = (i == tab);
            navPills[i].setBackground(active ? t.roundedRect(t.secondaryContainer, 16f) : null);
            int tint = active ? t.onSecondaryContainer : t.onSurfaceVariant;
            if (navIcons[i].getDrawable() != null) {
                applyTint(navIcons[i].getDrawable(), tint);
            }
            navLabels[i].setTextColor(active ? t.onSurface : t.onSurfaceVariant);
            navLabels[i].setTypeface(Typeface.create(active ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        }
        if (tab == TAB_DROP) {
            refreshReceivedFilesOnly();
        } else if (tab == TAB_LOGS) {
            loadLogAsync(activeLogKey);
        }
        renderCurrentTab();
    }

    private void setBusy(final boolean isBusy) {
        busy = isBusy;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                refreshIcon.setVisibility(isBusy ? View.GONE : View.VISIBLE);
                topProgress.setVisibility(isBusy ? View.VISIBLE : View.GONE);
            }
        });
    }

    private void refreshAll(boolean alsoReloadExtras) {
        cancelTransitionalPoll();
        transitionalPollAttempts = 0;
        setBusy(true);
        final boolean reloadLogs = alsoReloadExtras && currentTab == TAB_LOGS;
        final boolean reloadFiles = alsoReloadExtras || currentTab == TAB_DROP;
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final TailscaleModels.StatusSnapshot s = TailscaleClient.fetchStatus();
                final WirelessAdbController.AdbStatus adb = WirelessAdbController.fetchStatus();
                final MagicDnsHosts.Status mdns = s.rootAvailable
                        ? MagicDnsHosts.syncAndFetchStatus(s.daemonRunning, s.backendState)
                        : new MagicDnsHosts.Status();
                final TailscaleConfig.Flags flags = s.rootAvailable ? TailscaleConfig.fetch() : new TailscaleConfig.Flags();
                final List<TailscaleModels.ReceivedFile> files = reloadFiles ? TailscaleClient.listReceivedFiles() : null;
                final String log = reloadLogs ? TailscaleClient.readLog(activeLogKey) : null;

                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        snapshot = s;
                        adbStatus = adb;
                        magicDnsStatus = mdns;
                        cfgFlags = flags;
                        TailscaleTileService.requestSync(MainActivity.this);
                        if (files != null) receivedFiles = files;
                        if (log != null) activeLogText = log;
                        ensureSelectedDropTarget();
                        updateTopSubtitle();
                        WirelessAdbController.requestTileSync(MainActivity.this);
                        setBusy(false);
                        renderCurrentTab();
                        scheduleTransitionalPollIfNeeded();
                    }
                });
            }
        });
    }

    private void refreshReceivedFilesOnly() {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final List<TailscaleModels.ReceivedFile> files = TailscaleClient.listReceivedFiles();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        receivedFiles = files;
                        if (currentTab == TAB_DROP) renderCurrentTab();
                    }
                });
            }
        });
    }

    private void ensureSelectedDropTarget() {
        List<TailscaleModels.PeerNode> ordered = RecentTargets.sortPeersForDrop(this, snapshot.peers);
        if (ordered.isEmpty()) return;
        for (TailscaleModels.PeerNode p : ordered) {
            if (p.targetName().equalsIgnoreCase(selectedDropTarget)) return;
        }
        selectedDropTarget = ordered.get(0).targetName();
    }

    private void updateTopSubtitle() {
        if (!snapshot.rootAvailable) {
            topSubtitle.setText("未获取到 Root 权限");
            return;
        }
        if (snapshot.modulePendingReboot) {
            topSubtitle.setText("模块已刷入，重启后生效");
            return;
        }
        if (!snapshot.moduleInstalled) {
            topSubtitle.setText("尚未安装 tailscale-daemon 模块");
            return;
        }
        if (!snapshot.daemonRunning) {
            topSubtitle.setText("底层服务已停止");
            return;
        }
        if ("Running".equalsIgnoreCase(snapshot.backendState)) {
            int onlineCount = 0;
            for (TailscaleModels.PeerNode p : snapshot.peers) if (p.online) onlineCount++;
            String sub = snapshot.selfHostName + " · " + snapshot.selfIpv4 + " · " + onlineCount + " 台在线";
            topSubtitle.setText(sub);
        } else {
            topSubtitle.setText("状态：" + snapshot.backendState);
        }
    }

    private void renderCurrentTab() {
        contentContainer.removeAllViews();
        switch (currentTab) {
            case TAB_NODES:
                renderNodesTab();
                break;
            case TAB_DROP:
                renderDropTab();
                break;
            case TAB_NETWORK:
                renderNetworkTab();
                break;
            case TAB_LOGS:
                renderLogsTab();
                break;
        }
    }

    // =========================================================================
    // TAB 1: DEVICES & DAEMON CONTROL
    // =========================================================================
    private void renderNodesTab() {
        boolean running = snapshot.daemonRunning && "Running".equalsIgnoreCase(snapshot.backendState);
        boolean needsLogin = snapshot.daemonRunning &&
                ("NeedsLogin".equalsIgnoreCase(snapshot.backendState) || !snapshot.authUrl.isEmpty());

        int heroBg = running ? t.primaryContainer : (needsLogin ? t.amberBg : t.surfaceContainerHigh);
        int heroFg = running ? t.onPrimaryContainer : (needsLogin ? t.amberFg : t.onSurface);

        LinearLayout hero = t.card(this, heroBg, 28f, 20, 20);
        LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        heroLp.bottomMargin = t.dp(12);
        hero.setLayoutParams(heroLp);

        // Title + Status pill
        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView heroTitle = new TextView(this);
        if (!snapshot.rootAvailable) {
            heroTitle.setText("需要 Root 授权");
        } else if (snapshot.modulePendingReboot) {
            heroTitle.setText("模块待重启生效");
        } else if (!snapshot.moduleInstalled) {
            heroTitle.setText("未安装底层模块");
        } else if (running) {
            heroTitle.setText("已连接 · " + snapshot.selfHostName);
        } else if (needsLogin) {
            heroTitle.setText("等待登录授权");
        } else if (snapshot.daemonRunning) {
            heroTitle.setText("正在连接 (" + snapshot.backendState + ")");
        } else {
            heroTitle.setText("服务已停止");
        }
        heroTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        heroTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heroTitle.setTextColor(heroFg);
        heroTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        headRow.addView(heroTitle);

        boolean envNotReady = !snapshot.rootAvailable || !snapshot.moduleInstalled;
        String badgeLabel = !snapshot.rootAvailable ? "待授权"
                : (snapshot.modulePendingReboot ? "待重启"
                : (!snapshot.moduleInstalled ? "缺少模块"
                : (running ? "内核 TUN" : (snapshot.daemonRunning ? "运行中" : "已关闭"))));
        headRow.addView(t.badge(
                this,
                badgeLabel,
                running ? t.greenBg : (envNotReady ? t.amberBg : t.surfaceContainerLow),
                running ? t.greenFg : (envNotReady ? t.amberFg : t.onSurfaceVariant)
        ));
        hero.addView(headRow);

        // Info subtitle
        StringBuilder meta = new StringBuilder();
        if (!snapshot.rootAvailable) {
            meta.append("请在 Root 管理器（KernelSU / SukiSU / Magisk / APatch）中授予 TailCtl 超级用户权限，然后点击下方重试");
        } else if (snapshot.modulePendingReboot) {
            meta.append("检测到 tailscale-daemon 模块已刷入 /data/adb/modules_update，请重启设备使模块生效");
        } else if (!snapshot.moduleInstalled) {
            meta.append("请先在 Magisk / KernelSU / SukiSU / APatch 中刷入 tailscale-daemon 模块并重启");
        } else {
            if (!snapshot.selfIpv4.isEmpty()) meta.append(snapshot.selfIpv4);
            if (!snapshot.accountLogin.isEmpty()) {
                if (meta.length() > 0) meta.append("  ·  ");
                meta.append(snapshot.accountLogin);
            }
            if (!snapshot.version.isEmpty()) {
                if (meta.length() > 0) meta.append("  ·  ");
                meta.append("v").append(snapshot.version);
            }
            if (meta.length() == 0) {
                if (snapshot.daemonRunning) {
                    meta.append(!snapshot.errorMessage.isEmpty()
                            ? snapshot.errorMessage
                            : "tailscaled 正在初始化并连接中，将自动刷新…");
                } else {
                    meta.append("点击下方按钮启动底层 tailscaled 与 Taildrop");
                }
            } else if (!running && !needsLogin && snapshot.daemonRunning && !snapshot.errorMessage.isEmpty()) {
                meta.append("\n").append(snapshot.errorMessage);
            }
        }

        TextView heroMeta = new TextView(this);
        heroMeta.setText(meta.toString());
        heroMeta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        heroMeta.setTextColor(heroFg);
        heroMeta.setAlpha(0.85f);
        heroMeta.setPadding(0, t.dp(6), 0, t.dp(12));
        hero.addView(heroMeta);

        // Quick copy chips when running
        if (running && !snapshot.selfIpv4.isEmpty()) {
            LinearLayout copyRow = new LinearLayout(this);
            copyRow.setOrientation(LinearLayout.HORIZONTAL);
            copyRow.setPadding(0, 0, 0, t.dp(14));

            TextView cpIp = t.pillButton(this, "复制 IPv4", t.surfaceContainerLow, t.onSurface, false);
            cpIp.setPadding(t.dp(12), t.dp(6), t.dp(12), t.dp(6));
            cpIp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            cpIp.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    copyText("Tailscale IPv4", snapshot.selfIpv4);
                }
            });
            copyRow.addView(cpIp);
            copyRow.addView(t.spacer(this, 8, 1));

            if (!snapshot.selfDnsName.isEmpty()) {
                TextView cpDns = t.pillButton(this, "复制域名", t.surfaceContainerLow, t.onSurface, false);
                cpDns.setPadding(t.dp(12), t.dp(6), t.dp(12), t.dp(6));
                cpDns.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                cpDns.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        copyText("MagicDNS", snapshot.selfDnsName);
                    }
                });
                copyRow.addView(cpDns);
            }
            hero.addView(copyRow);
        }

        // Primary Action Buttons
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);

        if (needsLogin) {
            TextView authBtn = t.pillButton(
                    this,
                    snapshot.authUrl.isEmpty() ? "获取登录链接" : "打开登录授权链接",
                    t.primary,
                    t.onPrimary,
                    false
            );
            authBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f));
            authBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (!snapshot.authUrl.isEmpty()) {
                        openUrl(snapshot.authUrl);
                    } else {
                        triggerLoginFlow();
                    }
                }
            });
            actionRow.addView(authBtn);
            actionRow.addView(t.spacer(this, 8, 1));
        }

        if (!snapshot.rootAvailable || !snapshot.moduleInstalled) {
            TextView retryBtn = t.pillButton(this, "重新检测", t.primary, t.onPrimary, false);
            retryBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            retryBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    refreshAll(true);
                }
            });
            actionRow.addView(retryBtn);
        } else {
            TextView toggleBtn = t.pillButton(
                    this,
                    snapshot.daemonRunning ? "停止服务" : "启动服务",
                    snapshot.daemonRunning ? t.surfaceContainerLow : t.primary,
                    snapshot.daemonRunning ? t.errorFg : t.onPrimary,
                    false
            );
            toggleBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            toggleBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (snapshot.daemonRunning) {
                        runDaemonAction("正在停止 tailscaled…", new Runnable() {
                            @Override
                            public void run() {
                                TailscaleClient.stopDaemon();
                            }
                        });
                    } else {
                        runDaemonAction("正在启动 tailscaled…", new Runnable() {
                            @Override
                            public void run() {
                                TailscaleClient.startDaemon();
                            }
                        });
                    }
                }
            });
            actionRow.addView(toggleBtn);

            if (snapshot.daemonRunning) {
                actionRow.addView(t.spacer(this, 8, 1));
                TextView restartBtn = t.pillButton(this, "重启", t.surfaceContainerLow, t.onSurface, false);
                restartBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f));
                restartBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        runDaemonAction("正在重启 tailscaled…", new Runnable() {
                            @Override
                            public void run() {
                                TailscaleClient.restartDaemon();
                            }
                        });
                    }
                });
                actionRow.addView(restartBtn);
            }
        }

        hero.addView(actionRow);
        contentContainer.addView(hero);

        // Health or Error banner
        if (!snapshot.errorMessage.isEmpty() || !snapshot.health.isEmpty()) {
            LinearLayout warn = t.card(this, t.amberBg, 20f, 16, 14);
            LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            wLp.bottomMargin = t.dp(10);
            warn.setLayoutParams(wLp);

            TextView wt = new TextView(this);
            wt.setText("状态提示");
            wt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            wt.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            wt.setTextColor(t.amberFg);
            warn.addView(wt);

            StringBuilder wb = new StringBuilder();
            if (!snapshot.errorMessage.isEmpty()) wb.append(snapshot.errorMessage);
            for (String h : snapshot.health) {
                if (wb.length() > 0) wb.append('\n');
                wb.append("• ").append(h);
            }
            TextView wm = new TextView(this);
            wm.setText(wb.toString());
            wm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            wm.setTextColor(t.amberFg);
            wm.setPadding(0, t.dp(4), 0, 0);
            warn.addView(wm);
            contentContainer.addView(warn);
        }

        // Peers Section
        contentContainer.addView(t.sectionHeader(this, "Tailnet 设备（" + snapshot.peers.size() + "）"));

        if (snapshot.peers.isEmpty()) {
            LinearLayout empty = t.card(this, t.surfaceContainer, 20f, 18, 22);
            TextView et = new TextView(this);
            et.setText(snapshot.daemonRunning ? "暂无其他节点" : "启动服务后将显示你的 Tailnet 设备");
            et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            et.setTextColor(t.onSurfaceVariant);
            et.setGravity(Gravity.CENTER);
            empty.addView(et);
            contentContainer.addView(empty);
            return;
        }

        for (final TailscaleModels.PeerNode peer : snapshot.peers) {
            LinearLayout card = t.card(this, t.surfaceContainerLow, 20f, 16, 14);
            card.setBackground(t.rippleRounded(t.surfaceContainerLow, 20f));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = t.dp(10);
            card.setLayoutParams(lp);

            LinearLayout row1 = new LinearLayout(this);
            row1.setOrientation(LinearLayout.HORIZONTAL);
            row1.setGravity(Gravity.CENTER_VERTICAL);

            TextView nameTv = new TextView(this);
            nameTv.setText(peer.targetName());
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
            nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            nameTv.setTextColor(t.onSurface);
            row1.addView(nameTv);

            row1.addView(t.spacer(this, 8, 1));
            row1.addView(t.badge(this, peer.os.toUpperCase(Locale.US), t.surfaceContainer, t.onSurfaceVariant));

            if (peer.isExitNode) {
                row1.addView(t.spacer(this, 6, 1));
                row1.addView(t.badge(this, "出口节点", t.primaryContainer, t.onPrimaryContainer));
            }

            View flex = new View(this);
            flex.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
            row1.addView(flex);

            row1.addView(t.badge(
                    this,
                    peer.online ? "在线" : "离线",
                    peer.online ? t.greenBg : t.surfaceContainerHigh,
                    peer.online ? t.greenFg : t.onSurfaceVariant
            ));
            card.addView(row1);

            TextView ipTv = new TextView(this);
            StringBuilder detail = new StringBuilder();
            detail.append(peer.ipv4).append("  ·  ").append(peer.connectionSummary());
            if (peer.rxBytes > 0 || peer.txBytes > 0) {
                detail.append("  ·  ↓").append(TailscaleModels.formatBytes(peer.rxBytes))
                      .append(" ↑").append(TailscaleModels.formatBytes(peer.txBytes));
            }
            ipTv.setText(detail.toString());
            ipTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            ipTv.setTextColor(t.onSurfaceVariant);
            ipTv.setPadding(0, t.dp(6), 0, 0);
            card.addView(ipTv);

            String pingRes = pingCache.get(peer.targetName());
            if (pingRes != null && !pingRes.isEmpty()) {
                TextView pingTv = new TextView(this);
                pingTv.setText("Ping：" + pingRes);
                pingTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                pingTv.setTextColor(t.primary);
                pingTv.setPadding(0, t.dp(5), 0, 0);
                card.addView(pingTv);
            }

            card.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showPeerActionsDialog(peer);
                }
            });
            contentContainer.addView(card);
        }
    }

    private void showPeerActionsDialog(final TailscaleModels.PeerNode peer) {
        String[] items = {
                "复制 IPv4（" + peer.ipv4 + "）",
                "复制 MagicDNS 域名",
                "Ping 测延迟与链路",
                "发送文件到此设备（Taildrop）"
        };
        new AlertDialog.Builder(this)
                .setTitle(peer.targetName() + " · " + peer.os.toUpperCase(Locale.US))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            copyText(peer.targetName() + " IP", peer.ipv4);
                        } else if (which == 1) {
                            copyText(peer.targetName() + " DNS", peer.shortDns());
                        } else if (which == 2) {
                            pingPeerAsync(peer);
                        } else if (which == 3) {
                            selectedDropTarget = peer.targetName();
                            selectTab(TAB_DROP);
                        }
                    }
                })
                .show();
    }

    private void pingPeerAsync(final TailscaleModels.PeerNode peer) {
        final String key = peer.targetName();
        pingCache.put(key, "测试中…");
        renderCurrentTab();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                RootShell.Result r = TailscaleClient.pingPeer(key);
                String out = r.combined();
                String summary = out;
                // Extract last meaningful pong line
                String[] lines = out.split("\n");
                for (int i = lines.length - 1; i >= 0; i--) {
                    String ln = lines[i].trim();
                    if (ln.startsWith("pong from") || ln.contains("timed out") || ln.contains("no reply")) {
                        summary = ln;
                        break;
                    }
                }
                final String finalSummary = summary.isEmpty() ? "无响应" : summary;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        pingCache.put(key, finalSummary);
                        if (currentTab == TAB_NODES) renderCurrentTab();
                    }
                });
            }
        });
    }

    // =========================================================================
    // TAB 2: TAILDROP (SEND + RECEIVED FILES)
    // =========================================================================
    private void renderDropTab() {
        LinearLayout sendCard = t.card(this, t.surfaceContainerLow, 24f, 18, 18);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scLp.bottomMargin = t.dp(12);
        sendCard.setLayoutParams(scLp);

        TextView st = new TextView(this);
        st.setText("发送文件到其他设备");
        st.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        st.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        st.setTextColor(t.onSurface);
        sendCard.addView(st);

        TextView sub = new TextView(this);
        sub.setText("最近使用的前 3 台设备会自动置顶（也支持从任意 App 分享到 TailCtl）");
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        sub.setTextColor(t.onSurfaceVariant);
        sub.setPadding(0, t.dp(4), 0, t.dp(12));
        sendCard.addView(sub);

        // Vertical target device list ordered by Recent Top 3 -> Online -> Name
        List<String> recentList = RecentTargets.load(this);
        List<TailscaleModels.PeerNode> dropPeers = RecentTargets.sortPeersForDrop(this, snapshot.peers);

        LinearLayout targetList = new LinearLayout(this);
        targetList.setOrientation(LinearLayout.VERTICAL);
        targetList.setPadding(0, 0, 0, t.dp(8));

        if (dropPeers.isEmpty()) {
            TextView emptyTarget = new TextView(this);
            emptyTarget.setText("暂无可用设备");
            emptyTarget.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            emptyTarget.setTextColor(t.onSurfaceVariant);
            emptyTarget.setPadding(t.dp(4), t.dp(4), t.dp(4), t.dp(8));
            targetList.addView(emptyTarget);
        } else {
            for (final TailscaleModels.PeerNode peer : dropPeers) {
                boolean selected = peer.targetName().equalsIgnoreCase(selectedDropTarget);
                int recentIdx = RecentTargets.recentRank(recentList, peer.targetName());

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(t.dp(14), t.dp(11), t.dp(14), t.dp(11));
                row.setBackground(selected
                        ? t.rippleRounded(t.primaryContainer, 16f)
                        : t.rippleRounded(t.surfaceContainer, 16f));
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.bottomMargin = t.dp(8);
                row.setLayoutParams(rLp);

                TextView radio = new TextView(this);
                radio.setText(selected ? "●" : "○");
                radio.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                radio.setTextColor(selected ? t.primary : t.onSurfaceVariant);
                radio.setPadding(0, 0, t.dp(10), 0);
                row.addView(radio);

                LinearLayout left = new LinearLayout(this);
                left.setOrientation(LinearLayout.VERTICAL);
                left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView nameTv = new TextView(this);
                nameTv.setText(peer.targetName());
                nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                nameTv.setTextColor(selected ? t.onPrimaryContainer : t.onSurface);
                left.addView(nameTv);

                TextView metaTv = new TextView(this);
                String metaText = peer.ipv4;
                if (!peer.os.isEmpty()) metaText = metaText + "  " + peer.os.toUpperCase(Locale.US);
                metaTv.setText(metaText);
                metaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                metaTv.setTextColor(selected ? t.onPrimaryContainer : t.onSurfaceVariant);
                metaTv.setAlpha(selected ? 0.85f : 1f);
                left.addView(metaTv);

                row.addView(left);

                if (recentIdx >= 0) {
                    row.addView(t.badge(
                            this,
                            recentIdx == 0 ? "上次" : "最近",
                            selected ? t.surfaceContainerLow : t.secondaryContainer,
                            selected ? t.primary : t.onSecondaryContainer
                    ));
                    row.addView(t.spacer(this, 6, 1));
                }

                row.addView(t.badge(
                        this,
                        peer.online ? "在线" : "离线",
                        peer.online ? t.greenBg : t.surfaceContainerHigh,
                        peer.online ? t.greenFg : t.onSurfaceVariant
                ));

                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        selectedDropTarget = peer.targetName();
                        renderCurrentTab();
                    }
                });
                targetList.addView(row);
            }
        }
        sendCard.addView(targetList);

        String targetLabel = selectedDropTarget.isEmpty() ? "目标设备" : selectedDropTarget;
        TextView pickBtn = t.pillButton(
                this,
                "选择文件并发送到 " + targetLabel,
                t.primary,
                t.onPrimary,
                false
        );
        pickBtn.setPadding(t.dp(16), t.dp(12), t.dp(16), t.dp(12));
        pickBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!snapshot.daemonRunning) {
                    Toast.makeText(MainActivity.this, "请先启动底层 tailscaled 服务", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (selectedDropTarget.isEmpty()) {
                    Toast.makeText(MainActivity.this, "当前没有可用的目标设备", Toast.LENGTH_SHORT).show();
                    return;
                }
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                startActivityForResult(intent, REQ_PICK_FILES);
            }
        });
        sendCard.addView(pickBtn);
        contentContainer.addView(sendCard);

        // Received Files Section
        LinearLayout recHeader = new LinearLayout(this);
        recHeader.setOrientation(LinearLayout.HORIZONTAL);
        recHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView rhTitle = t.sectionHeader(this, "已收文件 · Download/Taildrop（" + receivedFiles.size() + "）");
        rhTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        recHeader.addView(rhTitle);

        TextView reloadBtn = t.pillButton(this, "刷新列表", t.surfaceContainer, t.primary, false);
        reloadBtn.setPadding(t.dp(12), t.dp(5), t.dp(12), t.dp(5));
        reloadBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        reloadBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshReceivedFilesOnly();
            }
        });
        recHeader.addView(reloadBtn);
        contentContainer.addView(recHeader);

        if (receivedFiles.isEmpty()) {
            LinearLayout empty = t.card(this, t.surfaceContainer, 20f, 18, 24);
            TextView et = new TextView(this);
            et.setText("暂无已收文件\n在其他设备执行 tailscale file cp <文件> " + snapshot.selfHostName + ": 后会自动出现在这里");
            et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            et.setTextColor(t.onSurfaceVariant);
            et.setGravity(Gravity.CENTER);
            empty.addView(et);
            contentContainer.addView(empty);
            return;
        }

        for (final TailscaleModels.ReceivedFile rf : receivedFiles) {
            LinearLayout fCard = t.card(this, t.surfaceContainerLow, 18f, 14, 12);
            fCard.setBackground(t.rippleRounded(t.surfaceContainerLow, 18f));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = t.dp(8);
            fCard.setLayoutParams(lp);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);

            ImageView iv = new ImageView(this);
            Drawable fd = getDrawable(R.drawable.ic_file);
            if (fd != null) {
                fd = fd.mutate();
                applyTint(fd, t.primary);
                iv.setImageDrawable(fd);
            }
            LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(t.dp(24), t.dp(24));
            ivLp.rightMargin = t.dp(12);
            row.addView(iv, ivLp);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView fn = new TextView(this);
            fn.setText(rf.name);
            fn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            fn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            fn.setTextColor(t.onSurface);
            info.addView(fn);

            TextView fm = new TextView(this);
            fm.setText(TailscaleModels.formatBytes(rf.sizeBytes) + "  ·  " + TailscaleModels.formatEpochSec(rf.mtimeSeconds));
            fm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            fm.setTextColor(t.onSurfaceVariant);
            info.addView(fm);

            row.addView(info);
            fCard.addView(row);

            fCard.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showReceivedFileDialog(rf);
                }
            });
            contentContainer.addView(fCard);
        }
    }

    private void showReceivedFileDialog(final TailscaleModels.ReceivedFile rf) {
        String[] options = {"打开文件", "转发到其他 App", "复制真实路径", "删除文件"};
        new AlertDialog.Builder(this)
                .setTitle(rf.name)
                .setItems(options, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            openOrShareReceivedFile(rf, false);
                        } else if (which == 1) {
                            openOrShareReceivedFile(rf, true);
                        } else if (which == 2) {
                            copyText("文件路径", rf.fullPath);
                        } else if (which == 3) {
                            confirmDeleteReceivedFile(rf);
                        }
                    }
                })
                .show();
    }

    private void cleanupPreviewCache(String keepFileName) {
        File dir = new File(getCacheDir(), "preview");
        if (!dir.isDirectory()) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File c : children) {
            if (keepFileName != null && keepFileName.equals(c.getName())) continue;
            try { c.delete(); } catch (Throwable ignored) {}
        }
    }

    private void openOrShareReceivedFile(final TailscaleModels.ReceivedFile rf, final boolean shareMode) {
        setBusy(true);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                // Strategy A: prefer direct MediaStore URI (zero copy, real /sdcard/Download/Taildrop path);
                // fall back to ephemeral cache/preview/ when Android scoped storage blocks cross-app grant.
                Uri directUri = TailscaleClient.resolveReadableMediaStoreUri(MainActivity.this, rf.fullPath);
                Uri resolvedUri = directUri;
                if (resolvedUri == null) {
                    cleanupPreviewCache(rf.name);
                    File previewFile = new File(new File(getCacheDir(), "preview"), rf.name);
                    boolean copied = TailscaleClient.copyReceivedToCache(rf.fullPath, previewFile, Process.myUid());
                    if (copied) {
                        resolvedUri = TaildropFileProvider.uriForPreviewFile(rf.name);
                    }
                } else {
                    cleanupPreviewCache(null);
                }

                final Uri contentUri = resolvedUri;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        setBusy(false);
                        if (contentUri == null) {
                            Toast.makeText(MainActivity.this, "读取文件失败", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        String mime = TaildropFileProvider.guessMimeType(rf.name);
                        try {
                            Intent intent;
                            if (shareMode) {
                                intent = new Intent(Intent.ACTION_SEND);
                                intent.setType(mime);
                                intent.putExtra(Intent.EXTRA_STREAM, contentUri);
                                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                startActivity(Intent.createChooser(intent, "分享 " + rf.name));
                            } else {
                                intent = new Intent(Intent.ACTION_VIEW);
                                intent.setDataAndType(contentUri, mime);
                                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                startActivity(intent);
                            }
                        } catch (Throwable e) {
                            Toast.makeText(MainActivity.this, "未找到可打开此类文件的应用：" + e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        });
    }

    private void confirmDeleteReceivedFile(final TailscaleModels.ReceivedFile rf) {
        new AlertDialog.Builder(this)
                .setTitle("删除已收文件")
                .setMessage("确认永久删除 " + rf.name + "？")
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        executor.execute(new Runnable() {
                            @Override
                            public void run() {
                                final RootShell.Result r = TailscaleClient.deleteReceivedFile(rf.fullPath);
                                if (r.ok()) {
                                    try { new File(new File(getCacheDir(), "preview"), rf.name).delete(); } catch (Throwable ignored) {}
                                }
                                mainHandler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        Toast.makeText(MainActivity.this, r.ok() ? "已删除" : "删除失败：" + r.combined(), Toast.LENGTH_SHORT).show();
                                        refreshReceivedFilesOnly();
                                    }
                                });
                            }
                        });
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_FILES && resultCode == RESULT_OK && data != null) {
            final List<Uri> uris = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri u = clip.getItemAt(i).getUri();
                    if (u != null) uris.add(u);
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (!uris.isEmpty()) {
                sendPickedUris(uris, selectedDropTarget);
            }
        } else if (requestCode == REQ_PICK_ADB_PUB && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importAdbKeyFromUriAsync(data.getData());
        }
    }

    private void sendPickedUris(final List<Uri> uris, final String target) {
        if (uris == null || uris.isEmpty()) return;
        setBusy(true);

        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicReference<java.lang.Process> activeProc = new AtomicReference<>();

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(t.dp(24), t.dp(16), t.dp(24), t.dp(8));

        final TextView fileTv = new TextView(this);
        fileTv.setText("正在准备 " + uris.size() + " 个文件…");
        fileTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        fileTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        fileTv.setTextColor(t.onSurface);
        fileTv.setMaxLines(2);
        box.addView(fileTv);

        final ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(1000);
        pb.setIndeterminate(true);
        pb.setProgressTintList(ColorStateList.valueOf(t.primary));
        pb.setIndeterminateTintList(ColorStateList.valueOf(t.primary));
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbLp.topMargin = t.dp(14);
        pbLp.bottomMargin = t.dp(10);
        pb.setLayoutParams(pbLp);
        box.addView(pb);

        final TextView detailTv = new TextView(this);
        detailTv.setText("正在连接目标设备…");
        detailTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        detailTv.setTextColor(t.onSurfaceVariant);
        box.addView(detailTv);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Taildrop 发送到 " + target)
                .setView(box)
                .setCancelable(false)
                .setNegativeButton("取消", null)
                .create();
        dialog.show();

        final android.widget.Button cancelButton = dialog.getButton(DialogInterface.BUTTON_NEGATIVE);
        if (cancelButton != null) {
            cancelButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (cancelled.compareAndSet(false, true)) {
                        cancelButton.setEnabled(false);
                        cancelButton.setText("正在取消…");
                        detailTv.setText("正在中止传输…");
                        java.lang.Process p = activeProc.get();
                        if (p != null) {
                            try { p.destroyForcibly(); } catch (Throwable ignored) {}
                        }
                    }
                }
            });
        }

        executor.execute(new Runnable() {
            @Override
            public void run() {
                final int totalFiles = uris.size();
                final String[] names = new String[totalFiles];
                final long[] sizes = new long[totalFiles];
                long sumBytes = 0L;
                boolean allKnown = true;
                for (int i = 0; i < totalFiles; i++) {
                    Uri u = uris.get(i);
                    names[i] = ShareUtils.queryDisplayName(MainActivity.this, u);
                    sizes[i] = ShareUtils.queryFileSize(MainActivity.this, u);
                    if (sizes[i] >= 0) {
                        sumBytes += sizes[i];
                    } else {
                        allKnown = false;
                    }
                }
                final long grandTotal = (allKnown && sumBytes > 0) ? sumBytes : -1L;
                final long startNs = System.nanoTime();
                long completedBytes = 0L;
                String err = null;

                try {
                    for (int i = 0; i < totalFiles; i++) {
                        if (cancelled.get()) break;
                        final int idx = i;
                        final String fname = names[i];
                        final long fsize = sizes[i];
                        final long baseBytes = completedBytes;

                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                String prefix = totalFiles > 1 ? ("[" + (idx + 1) + "/" + totalFiles + "] ") : "";
                                fileTv.setText(prefix + fname);
                                if (grandTotal > 0 || fsize > 0) {
                                    pb.setIndeterminate(false);
                                }
                                if (grandTotal > 0) {
                                    int p = (int) Math.min(999L, (baseBytes * 1000L) / grandTotal);
                                    pb.setProgress(p);
                                    detailTv.setText(ShareUtils.formatBytes(baseBytes) + " / " + ShareUtils.formatBytes(grandTotal));
                                } else if (fsize > 0) {
                                    detailTv.setText("0 B / " + ShareUtils.formatBytes(fsize));
                                } else {
                                    pb.setIndeterminate(true);
                                    detailTv.setText("正在流式传输…");
                                }
                            }
                        });

                        InputStream in = getContentResolver().openInputStream(uris.get(i));
                        if (in == null) {
                            err = "无法读取文件：" + fname;
                            break;
                        }
                        final long[] lastWritten = new long[]{0L};
                        RootShell.Result res;
                        try (InputStream is = in) {
                            res = TailscaleClient.sendStream(
                                    fname,
                                    is,
                                    fsize,
                                    target,
                                    new RootShell.StreamProgressListener() {
                                        @Override
                                        public void onProgress(final long written, final long total, final double speed, final boolean finalizing) {
                                            lastWritten[0] = written;
                                            final long overallSent = baseBytes + written;
                                            final double overallElapsed = Math.max(0.05, (System.nanoTime() - startNs) / 1e9);
                                            final double overallSpeed = overallSent / overallElapsed;
                                            final boolean isLast = (idx == totalFiles - 1);
                                            mainHandler.post(new Runnable() {
                                                @Override
                                                public void run() {
                                                    if (cancelled.get()) return;
                                                    if (grandTotal > 0) {
                                                        long clamped = Math.min(overallSent, grandTotal);
                                                        int permille = (int) Math.min(999L, (clamped * 1000L) / grandTotal);
                                                        int pct = (int) Math.min(99L, (clamped * 100L) / grandTotal);
                                                        pb.setIndeterminate(false);
                                                        pb.setProgress(finalizing && isLast ? Math.max(permille, 995) : permille);
                                                        if (finalizing && isLast) {
                                                            detailTv.setText("99%  |  " + ShareUtils.formatBytes(clamped)
                                                                    + " / " + ShareUtils.formatBytes(grandTotal)
                                                                    + "  |  等待对方确认落盘…");
                                                        } else {
                                                            double remainSec = overallSpeed > 1.0 ? ((grandTotal - clamped) / overallSpeed) : -1.0;
                                                            detailTv.setText(pct + "%  |  " + ShareUtils.formatBytes(clamped)
                                                                    + " / " + ShareUtils.formatBytes(grandTotal)
                                                                    + "  |  " + ShareUtils.formatSpeed(overallSpeed)
                                                                    + "  |  剩余 " + ShareUtils.formatDuration(remainSec));
                                                        }
                                                    } else if (fsize > 0) {
                                                        long clamped = Math.min(written, fsize);
                                                        int permille = (int) Math.min(999L, (clamped * 1000L) / fsize);
                                                        int pct = (int) Math.min(99L, (clamped * 100L) / fsize);
                                                        pb.setIndeterminate(false);
                                                        pb.setProgress(finalizing ? Math.max(permille, 995) : permille);
                                                        if (finalizing) {
                                                            detailTv.setText(pct + "%  |  等待对方确认落盘…");
                                                        } else {
                                                            double remainSec = speed > 1.0 ? ((fsize - clamped) / speed) : -1.0;
                                                            detailTv.setText(pct + "%  |  " + ShareUtils.formatBytes(clamped)
                                                                    + " / " + ShareUtils.formatBytes(fsize)
                                                                    + "  |  " + ShareUtils.formatSpeed(speed)
                                                                    + "  |  剩余 " + ShareUtils.formatDuration(remainSec));
                                                        }
                                                    } else {
                                                        pb.setIndeterminate(true);
                                                        detailTv.setText(finalizing
                                                                ? ("已发送 " + ShareUtils.formatBytes(overallSent) + "  |  等待对方确认落盘…")
                                                                : ("已发送 " + ShareUtils.formatBytes(overallSent) + "  |  " + ShareUtils.formatSpeed(overallSpeed)));
                                                    }
                                                }
                                            });
                                        }
                                    },
                                    cancelled,
                                    activeProc
                            );
                        }
                        if (cancelled.get()) break;
                        if (!res.ok()) {
                            err = res.combined();
                            if (err.isEmpty()) err = "退出码 " + res.exitCode;
                            break;
                        }
                        completedBytes += (fsize >= 0 ? fsize : lastWritten[0]);
                    }
                } catch (Throwable e) {
                    if (!cancelled.get()) {
                        err = e.getMessage();
                        if (err == null || err.trim().isEmpty()) err = e.getClass().getSimpleName();
                    }
                }

                final String finalErr = err;
                final boolean wasCancelled = cancelled.get();
                final long totalTransferred = completedBytes;
                final double totalElapsed = Math.max(0.1, (System.nanoTime() - startNs) / 1e9);

                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        setBusy(false);
                        if (!isFinishing() && !isDestroyed() && dialog.isShowing()) {
                            dialog.dismiss();
                        }
                        if (wasCancelled) {
                            Toast.makeText(MainActivity.this, "已取消发送", Toast.LENGTH_SHORT).show();
                        } else if (finalErr == null) {
                            RecentTargets.record(MainActivity.this, target);
                            selectedDropTarget = target;
                            if (currentTab == TAB_DROP) renderCurrentTab();
                            String summary = "已发送 " + totalFiles + " 个文件到 " + target
                                    + "（" + ShareUtils.formatBytes(totalTransferred)
                                    + "，耗时 " + ShareUtils.formatDuration(totalElapsed) + "）";
                            Toast.makeText(MainActivity.this, summary, Toast.LENGTH_LONG).show();
                        } else {
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("Taildrop 发送失败")
                                    .setMessage(finalErr)
                                    .setPositiveButton("知道了", null)
                                    .show();
                        }
                    }
                });
            }
        });
    }

    // =========================================================================
    // TAB 3: NETWORK (WIRELESS ADB + EXIT NODE + ACCOUNT/LOGIN + NETCHECK)
    // =========================================================================
    private void renderNetworkTab() {
        // 0) Tailscale Wireless ADB (On-Demand) Card
        contentContainer.addView(t.sectionHeader(this, "Tailscale 无线 ADB（按需）"));
        LinearLayout adbCard = t.card(this, t.surfaceContainerLow, 22f, 16, 16);
        LinearLayout.LayoutParams adbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        adbLp.bottomMargin = t.dp(12);
        adbCard.setLayoutParams(adbLp);

        LinearLayout adbHead = new LinearLayout(this);
        adbHead.setOrientation(LinearLayout.HORIZONTAL);
        adbHead.setGravity(Gravity.CENTER_VERTICAL);

        TextView adbTitle = new TextView(this);
        adbTitle.setText(adbStatus.enabled ? "无线调试已开启" : "无线调试已关闭");
        adbTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        adbTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        adbTitle.setTextColor(t.onSurface);
        adbTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        adbHead.addView(adbTitle);

        String adbBadgeText = !adbStatus.installed ? "未部署"
                : (adbStatus.enabled ? "防火墙已保护" : "默认关闭");
        int adbBadgeBg = !adbStatus.installed ? t.amberBg
                : (adbStatus.enabled ? t.greenBg : t.surfaceContainerHigh);
        int adbBadgeFg = !adbStatus.installed ? t.amberFg
                : (adbStatus.enabled ? t.greenFg : t.onSurfaceVariant);
        adbHead.addView(t.badge(this, adbBadgeText, adbBadgeBg, adbBadgeFg));
        adbCard.addView(adbHead);

        StringBuilder adbDetail = new StringBuilder();
        if (!adbStatus.rootAvailable) {
            adbDetail.append("未获取到 Root 权限，授权后即可自动初始化并按需开关。");
        } else if (!adbStatus.installed) {
            adbDetail.append("初始化失败：").append(adbStatus.errorMessage.isEmpty() ? "请点击右上角刷新重试" : adbStatus.errorMessage);
        } else {
            String ep = adbStatus.connectEndpoint();
            adbDetail.append("端点：").append(ep.isEmpty() ? ("端口 " + adbStatus.port) : ep);
            String v6Txt = "na".equals(adbStatus.fwV6State) ? "未启用(已降级)"
                    : (adbStatus.fwV6 ? "已隔离" : "未挂");
            adbDetail.append("\n防火墙：IPv4=").append(adbStatus.fwV4 ? "已隔离" : "未挂")
                     .append(" · IPv6=").append(v6Txt);

            String modeLabel = "peers".equals(adbStatus.allowMode) ? "仅指定设备"
                    : ("custom".equals(adbStatus.allowMode) ? "自定义 CIDR" : "整个 Tailnet");
            adbDetail.append("\n白名单：").append(modeLabel);
            if (!adbStatus.allowPeers.isEmpty()) {
                adbDetail.append("（").append(adbStatus.allowPeers).append("）");
            } else if (!adbStatus.allowV4.isEmpty()) {
                adbDetail.append("（").append(adbStatus.allowV4).append("）");
            }

            if (adbStatus.enabled && adbStatus.autoOffMin > 0 && adbStatus.remainingSec > 0) {
                adbDetail.append("\n自动关闭：剩余约 ").append(adbStatus.remainingLabel());
            } else if (adbStatus.autoOffMin > 0) {
                adbDetail.append("\n自动关闭：开启后 ").append(formatAutoOffSetting(adbStatus.autoOffMin)).append("自动关闭");
            } else {
                adbDetail.append("\n自动关闭：手动关闭");
            }
            adbDetail.append("  ·  已授权公钥：").append(adbStatus.adbKeysCount).append(" 台");
            if (!adbStatus.errorMessage.isEmpty()) {
                adbDetail.append("\n提示：").append(adbStatus.errorMessage);
            }
        }
        TextView adbDesc = new TextView(this);
        adbDesc.setText(adbDetail.toString());
        adbDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        adbDesc.setTextColor(t.onSurfaceVariant);
        adbDesc.setLineSpacing(t.dp(3), 1f);
        adbDesc.setPadding(0, t.dp(6), 0, t.dp(12));
        adbCard.addView(adbDesc);

        if (adbStatus.installed) {
            LinearLayout adbBtns = new LinearLayout(this);
            adbBtns.setOrientation(LinearLayout.HORIZONTAL);

            TextView adbToggle = t.pillButton(
                    this,
                    adbStatus.enabled ? "关闭无线 ADB" : "开启无线 ADB",
                    adbStatus.enabled ? t.errorBg : t.primary,
                    adbStatus.enabled ? t.errorFg : t.onPrimary,
                    false
            );
            adbToggle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            adbToggle.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleWirelessAdbAsync(!adbStatus.enabled);
                }
            });
            adbBtns.addView(adbToggle);

            if (adbStatus.enabled && !adbStatus.connectEndpoint().isEmpty()) {
                adbBtns.addView(t.spacer(this, 8, 1));
                final String cmdText = "adb connect " + adbStatus.connectEndpoint();
                TextView cpCmd = t.pillButton(this, "复制连接命令", t.primaryContainer, t.onPrimaryContainer, false);
                cpCmd.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                cpCmd.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        copyText("ADB 连接命令", cmdText);
                    }
                });
                adbBtns.addView(cpCmd);
            }
            adbCard.addView(adbBtns);

            LinearLayout adbSubBtns = new LinearLayout(this);
            adbSubBtns.setOrientation(LinearLayout.HORIZONTAL);
            adbSubBtns.setPadding(0, t.dp(8), 0, 0);

            TextView cfgBtn = t.pillButton(this, "端口与白名单设置", t.surfaceContainer, t.onSurface, false);
            cfgBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            cfgBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            cfgBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openWirelessAdbConfigDialog();
                }
            });
            adbSubBtns.addView(cfgBtn);
            adbSubBtns.addView(t.spacer(this, 8, 1));

            TextView keyBtn = t.pillButton(this, "导入 ADB 公钥", t.surfaceContainer, t.onSurface, false);
            keyBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            keyBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            keyBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openPubKeyImportDialog();
                }
            });
            adbSubBtns.addView(keyBtn);
            adbCard.addView(adbSubBtns);

            TextView addTileBtn = t.pillButton(this, "添加到系统控制中心快捷开关", t.surfaceContainer, t.onSurface, false);
            LinearLayout.LayoutParams tileBtnLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tileBtnLp.topMargin = t.dp(8);
            addTileBtn.setLayoutParams(tileBtnLp);
            addTileBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            addTileBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    requestAddWirelessAdbTile();
                }
            });
            adbCard.addView(addTileBtn);
        }
        contentContainer.addView(adbCard);

        // 0.5) MagicDNS Hosts Card (Zero resident process)
        contentContainer.addView(t.sectionHeader(this, "MagicDNS 域名解析（Hosts）"));
        LinearLayout mdnsCard = t.card(this, t.surfaceContainerLow, 22f, 16, 16);
        LinearLayout.LayoutParams mdnsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mdnsLp.bottomMargin = t.dp(12);
        mdnsCard.setLayoutParams(mdnsLp);

        LinearLayout mdnsHead = new LinearLayout(this);
        mdnsHead.setOrientation(LinearLayout.HORIZONTAL);
        mdnsHead.setGravity(Gravity.CENTER_VERTICAL);

        TextView mdnsTitle = new TextView(this);
        mdnsTitle.setText(magicDnsStatus.mounted ? "MagicDNS 名称解析已生效"
                : (magicDnsStatus.configEnabled ? "MagicDNS 名称解析待同步" : "MagicDNS 名称解析已停用"));
        mdnsTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        mdnsTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        mdnsTitle.setTextColor(t.onSurface);
        mdnsTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mdnsHead.addView(mdnsTitle);

        String mdnsBadgeTxt;
        int mdnsBadgeBg;
        int mdnsBadgeFg;
        if (magicDnsStatus.acceptDns) {
            mdnsBadgeTxt = "系统接管";
            mdnsBadgeBg = t.surfaceContainerHigh;
            mdnsBadgeFg = t.onSurfaceVariant;
        } else if (!magicDnsStatus.configEnabled) {
            mdnsBadgeTxt = "已停用";
            mdnsBadgeBg = t.surfaceContainerHigh;
            mdnsBadgeFg = t.onSurfaceVariant;
        } else if (magicDnsStatus.mounted) {
            mdnsBadgeTxt = "已挂载";
            mdnsBadgeBg = t.greenBg;
            mdnsBadgeFg = t.greenFg;
        } else {
            mdnsBadgeTxt = "未挂载";
            mdnsBadgeBg = t.amberBg;
            mdnsBadgeFg = t.amberFg;
        }
        mdnsHead.addView(t.badge(this, mdnsBadgeTxt, mdnsBadgeBg, mdnsBadgeFg));
        mdnsCard.addView(mdnsHead);

        StringBuilder mdnsInfo = new StringBuilder();
        if (!snapshot.magicDnsSuffix.isEmpty()) {
            mdnsInfo.append("域名后缀：*.").append(snapshot.magicDnsSuffix);
        } else {
            mdnsInfo.append("域名后缀：登录后自动获取");
        }
        mdnsInfo.append("\n当前映射：").append(magicDnsStatus.mounted
                ? (magicDnsStatus.entryCount + " 台设备（支持完整 .ts.net 域名与短主机名）")
                : "未挂载到全局 /system/etc/hosts");
        mdnsInfo.append("\n机制：按需一次性同步，无常驻后台进程、不额外耗电。若浏览器开启强制安全 DNS（DoH），会绕过系统 hosts。");
        TextView mdnsDesc = new TextView(this);
        mdnsDesc.setText(mdnsInfo.toString());
        mdnsDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mdnsDesc.setTextColor(t.onSurfaceVariant);
        mdnsDesc.setLineSpacing(t.dp(2), 1f);
        mdnsDesc.setPadding(0, t.dp(8), 0, 0);
        mdnsCard.addView(mdnsDesc);

        if (snapshot.rootAvailable && !magicDnsStatus.acceptDns) {
            LinearLayout mdnsBtns = new LinearLayout(this);
            mdnsBtns.setOrientation(LinearLayout.HORIZONTAL);
            mdnsBtns.setPadding(0, t.dp(12), 0, 0);

            TextView syncBtn = t.pillButton(this, "立即同步", t.primaryContainer, t.onPrimaryContainer, false);
            syncBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            syncBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    syncMagicDnsAsync();
                }
            });
            mdnsBtns.addView(syncBtn);
            mdnsBtns.addView(t.spacer(this, 8, 1));

            TextView toggleBtn = t.pillButton(
                    this,
                    magicDnsStatus.configEnabled ? "停用并卸载" : "开启映射",
                    magicDnsStatus.configEnabled ? t.surfaceContainer : t.primary,
                    magicDnsStatus.configEnabled ? t.onSurface : t.onPrimary,
                    false
            );
            toggleBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            toggleBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleMagicDnsAsync(!magicDnsStatus.configEnabled);
                }
            });
            mdnsBtns.addView(toggleBtn);
            mdnsCard.addView(mdnsBtns);
        }
        contentContainer.addView(mdnsCard);

        // 0.75) Power card: screen-off sleep, boot autostart, Control Center tile
        contentContainer.addView(t.sectionHeader(this, "省电与启动"));
        LinearLayout pwrCard = t.card(this, t.surfaceContainerLow, 22f, 16, 16);
        LinearLayout.LayoutParams pwrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pwrLp.bottomMargin = t.dp(12);
        pwrCard.setLayoutParams(pwrLp);

        TextView pwrInfo = new TextView(this);
        pwrInfo.setText("息屏休眠：息屏约 20 秒后冻结 tailscaled（零 CPU、零定时器、零蜂窝数据包），亮屏立即解冻。无线 ADB 开启、充电、或 tailscale0 上有传输时不休眠。休眠期间本机在 Tailnet 中显示离线，电脑发来的 Taildrop 需亮屏后才能接收。" +
                (cfgFlags.scriptPresent ? (cfgFlags.frozen ? "\n当前：已冻结" : (cfgFlags.watcherRunning ? "\n当前：监听中" : "\n当前：未运行")) : "\n当前模块较旧，请刷入新版 tailscale-daemon 模块后生效"));
        pwrInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        pwrInfo.setTextColor(t.onSurfaceVariant);
        pwrInfo.setLineSpacing(t.dp(2), 1f);
        pwrCard.addView(pwrInfo);

        LinearLayout pwrBtns = new LinearLayout(this);
        pwrBtns.setOrientation(LinearLayout.HORIZONTAL);
        pwrBtns.setPadding(0, t.dp(12), 0, 0);

        TextView sleepBtn = t.pillButton(this, cfgFlags.sleepGuard ? "息屏休眠：开" : "息屏休眠：关",
                cfgFlags.sleepGuard ? t.primaryContainer : t.surfaceContainer,
                cfgFlags.sleepGuard ? t.onPrimaryContainer : t.onSurface, false);
        sleepBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sleepBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleConfigAsync(true, !cfgFlags.sleepGuard);
            }
        });
        pwrBtns.addView(sleepBtn);
        pwrBtns.addView(t.spacer(this, 8, 1));

        TextView autoBtn = t.pillButton(this, cfgFlags.autostartOnBoot ? "开机自启：开" : "开机自启：关",
                cfgFlags.autostartOnBoot ? t.primaryContainer : t.surfaceContainer,
                cfgFlags.autostartOnBoot ? t.onPrimaryContainer : t.onSurface, false);
        autoBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        autoBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleConfigAsync(false, !cfgFlags.autostartOnBoot);
            }
        });
        pwrBtns.addView(autoBtn);
        pwrCard.addView(pwrBtns);

        TextView addTsTile = t.pillButton(this, "添加 Tailscale 快捷开关到控制中心", t.surfaceContainer, t.onSurface, false);
        LinearLayout.LayoutParams tsTileLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tsTileLp.topMargin = t.dp(8);
        addTsTile.setLayoutParams(tsTileLp);
        addTsTile.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        addTsTile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestAddTile(TailscaleTileService.class, R.string.tile_tailscale, R.drawable.ic_tile_tailscale);
            }
        });
        pwrCard.addView(addTsTile);
        contentContainer.addView(pwrCard);

        // 1) Exit Node Card
        contentContainer.addView(t.sectionHeader(this, "Exit Node 出口节点"));
        LinearLayout exitCard = t.card(this, t.surfaceContainerLow, 22f, 16, 16);
        LinearLayout.LayoutParams ecLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ecLp.bottomMargin = t.dp(12);
        exitCard.setLayoutParams(ecLp);

        boolean hasActiveExit = !snapshot.activeExitNodeName.isEmpty();
        TextView exitCur = new TextView(this);
        exitCur.setText(hasActiveExit ? ("当前出口节点：" + snapshot.activeExitNodeName) : "当前：不使用出口节点（直连 / 走当前代理）");
        exitCur.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        exitCur.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        exitCur.setTextColor(t.onSurface);
        exitCard.addView(exitCur);

        List<TailscaleModels.PeerNode> exitCandidates = new ArrayList<>();
        for (TailscaleModels.PeerNode p : snapshot.peers) {
            if (p.exitNodeOption) exitCandidates.add(p);
        }

        if (exitCandidates.isEmpty()) {
            TextView note = new TextView(this);
            note.setText("当前 Tailnet 暂无广播 Exit Node 的设备。若在其他节点开启 --advertise-exit-node，刷新后即可在此一键切换。");
            note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            note.setTextColor(t.onSurfaceVariant);
            note.setPadding(0, t.dp(6), 0, 0);
            exitCard.addView(note);
        } else {
            exitCard.addView(t.spacer(this, 1, 10));
            addExitNodeOptionRow(exitCard, "不使用出口节点（直连）", "", !hasActiveExit);
            for (TailscaleModels.PeerNode cand : exitCandidates) {
                boolean active = cand.isExitNode || cand.targetName().equals(snapshot.activeExitNodeName);
                addExitNodeOptionRow(exitCard, cand.targetName() + " (" + cand.ipv4 + ")", cand.ipv4, active);
            }
        }
        contentContainer.addView(exitCard);

        // 2) Account & Auth Card
        contentContainer.addView(t.sectionHeader(this, "账号与登录管理"));
        LinearLayout accCard = t.card(this, t.surfaceContainerLow, 22f, 16, 16);
        LinearLayout.LayoutParams acLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        acLp.bottomMargin = t.dp(12);
        accCard.setLayoutParams(acLp);

        String accInfo =
                "主机名：" + snapshot.selfHostName +
                "\n账号：" + (snapshot.accountLogin.isEmpty() ? "—" : snapshot.accountLogin) +
                "\nTailnet：" + (snapshot.tailnetName.isEmpty() ? "—" : snapshot.tailnetName) +
                "\nIPv4：" + (snapshot.selfIpv4.isEmpty() ? "—" : snapshot.selfIpv4) +
                "\nIPv6：" + (snapshot.selfIpv6.isEmpty() ? "—" : snapshot.selfIpv6) +
                "\n版本：" + (snapshot.version.isEmpty() ? "—" : "v" + snapshot.version);
        TextView accTv = new TextView(this);
        accTv.setText(accInfo);
        accTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        accTv.setTextColor(t.onSurfaceVariant);
        accTv.setLineSpacing(t.dp(3), 1f);
        accCard.addView(accTv);

        if (!snapshot.authUrl.isEmpty()) {
            TextView urlTv = new TextView(this);
            urlTv.setText("当前待授权链接：\n" + snapshot.authUrl);
            urlTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            urlTv.setTextColor(t.primary);
            urlTv.setPadding(0, t.dp(10), 0, 0);
            accCard.addView(urlTv);
        }

        LinearLayout accBtns = new LinearLayout(this);
        accBtns.setOrientation(LinearLayout.HORIZONTAL);
        accBtns.setPadding(0, t.dp(14), 0, 0);

        TextView loginBtn = t.pillButton(
                this,
                snapshot.authUrl.isEmpty() ? "检查/获取登录链接" : "浏览器打开授权",
                t.primaryContainer,
                t.onPrimaryContainer,
                false
        );
        loginBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        loginBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!snapshot.authUrl.isEmpty()) {
                    openUrl(snapshot.authUrl);
                } else {
                    triggerLoginFlow();
                }
            }
        });
        accBtns.addView(loginBtn);
        accBtns.addView(t.spacer(this, 8, 1));

        TextView logoutBtn = t.pillButton(this, "登出设备", t.errorBg, t.errorFg, false);
        logoutBtn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f));
        logoutBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmLogout();
            }
        });
        accBtns.addView(logoutBtn);
        accCard.addView(accBtns);
        contentContainer.addView(accCard);

        // 3) Netcheck Diagnostics Card
        contentContainer.addView(t.sectionHeader(this, "网络诊断（Netcheck）"));
        LinearLayout ncCard = t.card(this, t.surfaceContainerLow, 22f, 16, 16);

        TextView ncBtn = t.pillButton(this, "运行 Tailscale Netcheck", t.primary, t.onPrimary, false);
        ncBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runNetcheckAsync();
            }
        });
        ncCard.addView(ncBtn);

        if (!netcheckOutput.isEmpty()) {
            TextView ncOut = new TextView(this);
            ncOut.setText(netcheckOutput);
            ncOut.setTypeface(Typeface.MONOSPACE);
            ncOut.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            ncOut.setTextColor(t.codeFg);
            ncOut.setBackground(t.roundedRect(t.codeBg, 14f));
            ncOut.setPadding(t.dp(12), t.dp(12), t.dp(12), t.dp(12));
            ncOut.setTextIsSelectable(true);
            LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nLp.topMargin = t.dp(12);
            ncOut.setLayoutParams(nLp);
            ncCard.addView(ncOut);
        }
        contentContainer.addView(ncCard);
    }

    private static String formatAutoOffSetting(int minutes) {
        if (minutes <= 0) return "手动关闭";
        if (minutes % 60 == 0) return (minutes / 60) + " 小时";
        return minutes + " 分钟";
    }

    private void openWirelessAdbConfigDialog() {
        WirelessAdbDialogs.showConfigDialog(
                this, t, adbStatus, snapshot.peers,
                new WirelessAdbDialogs.ConfigSaveCallback() {
                    @Override
                    public void onSave(final WirelessAdbController.AdbConfig cfg) {
                        final boolean wasEnabled = adbStatus.enabled;
                        setBusy(true);
                        executor.execute(new Runnable() {
                            @Override
                            public void run() {
                                final RootShell.Result r = WirelessAdbController.saveConfig(cfg, wasEnabled);
                                final WirelessAdbController.AdbStatus st = WirelessAdbController.fetchStatus();
                                mainHandler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        adbStatus = st;
                                        WirelessAdbController.requestTileSync(MainActivity.this);
                                        setBusy(false);
                                        if (!r.ok()) {
                                            Toast.makeText(MainActivity.this, "保存失败：" + r.combined(), Toast.LENGTH_LONG).show();
                                        } else if (wasEnabled) {
                                            Toast.makeText(MainActivity.this, "配置已保存并热生效", Toast.LENGTH_SHORT).show();
                                        } else {
                                            Toast.makeText(MainActivity.this, "配置已保存（下次开启时生效）", Toast.LENGTH_SHORT).show();
                                        }
                                        if (currentTab == TAB_NETWORK) renderCurrentTab();
                                    }
                                });
                            }
                        });
                    }
                }
        );
    }

    private void openPubKeyImportDialog() {
        setBusy(true);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final List<WirelessAdbController.PubKeyEntry> keys = WirelessAdbController.listAuthorizedKeys();
                final List<TailscaleModels.ReceivedFile> pubs = WirelessAdbController.listTaildropPubFiles();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        setBusy(false);
                        WirelessAdbDialogs.showPubKeyDialog(
                                MainActivity.this, t, keys, pubs,
                                new WirelessAdbDialogs.PubKeyImportCallback() {
                                    @Override
                                    public void onImportText(String keyText) {
                                        importAdbKeyTextAsync(keyText);
                                    }

                                    @Override
                                    public void onImportTaildropFile(TailscaleModels.ReceivedFile file) {
                                        importAdbKeyTaildropAsync(file);
                                    }

                                    @Override
                                    public void onPickFileFromSystem() {
                                        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                                        intent.addCategory(Intent.CATEGORY_OPENABLE);
                                        intent.setType("*/*");
                                        startActivityForResult(intent, REQ_PICK_ADB_PUB);
                                    }
                                }
                        );
                    }
                });
            }
        });
    }

    private void importAdbKeyTextAsync(final String keyText) {
        final boolean wasEnabled = adbStatus.enabled;
        setBusy(true);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final RootShell.Result r = WirelessAdbController.importAdbPublicKey(keyText, wasEnabled);
                final WirelessAdbController.AdbStatus st = WirelessAdbController.fetchStatus();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        adbStatus = st;
                        setBusy(false);
                        showPubKeyImportResult(r);
                        if (currentTab == TAB_NETWORK) renderCurrentTab();
                    }
                });
            }
        });
    }

    private void importAdbKeyTaildropAsync(final TailscaleModels.ReceivedFile rf) {
        final boolean wasEnabled = adbStatus.enabled;
        setBusy(true);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final RootShell.Result r = WirelessAdbController.importAdbPublicKeyFromPath(rf.fullPath, wasEnabled);
                final WirelessAdbController.AdbStatus st = WirelessAdbController.fetchStatus();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        adbStatus = st;
                        setBusy(false);
                        showPubKeyImportResult(r);
                        if (currentTab == TAB_NETWORK) renderCurrentTab();
                    }
                });
            }
        });
    }

    private void importAdbKeyFromUriAsync(final Uri uri) {
        final boolean wasEnabled = adbStatus.enabled;
        setBusy(true);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                RootShell.Result r;
                try {
                    String content = readSmallTextFromUri(uri);
                    r = WirelessAdbController.importAdbPublicKey(content, wasEnabled);
                } catch (Throwable e) {
                    r = new RootShell.Result(1, "", "读取文件失败：" + e.getMessage());
                }
                final RootShell.Result finalRes = r;
                final WirelessAdbController.AdbStatus st = WirelessAdbController.fetchStatus();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        adbStatus = st;
                        setBusy(false);
                        showPubKeyImportResult(finalRes);
                        if (currentTab == TAB_NETWORK) renderCurrentTab();
                    }
                });
            }
        });
    }

    private void showPubKeyImportResult(RootShell.Result r) {
        if (!r.ok()) {
            Toast.makeText(this, "导入失败：" + r.combined(), Toast.LENGTH_LONG).show();
        } else if ("ALREADY_EXISTS".equals(r.stdout.trim())) {
            Toast.makeText(this, "该电脑公钥已在授权列表中，无需重复导入", Toast.LENGTH_SHORT).show();
        } else {
            String tag = r.stdout.startsWith("IMPORTED:") ? r.stdout.substring("IMPORTED:".length()).trim() : "";
            Toast.makeText(this, "已授权公钥" + (tag.isEmpty() ? "" : ("：" + tag)), Toast.LENGTH_LONG).show();
        }
    }

    private String readSmallTextFromUri(Uri uri) throws Exception {
        InputStream in = getContentResolver().openInputStream(uri);
        if (in == null) throw new Exception("无法打开文件流");
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > 16384) throw new Exception("文件过大（adbkey.pub 通常小于 2 KB）");
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            in.close();
        }
    }

    private void toggleWirelessAdbAsync(final boolean enable) {
        setBusy(true);
        final boolean needAutoStart = enable && !adbStatus.tailscaleReady();
        Toast.makeText(this,
                needAutoStart ? "正在启动 Tailscale 并开启无线 ADB…"
                        : (enable ? "正在开启 Tailscale 无线 ADB…" : "正在关闭并清理防火墙…"),
                Toast.LENGTH_SHORT).show();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final RootShell.Result r = enable
                        ? WirelessAdbController.enable()
                        : WirelessAdbController.disable();
                final boolean alsoStoppedTs = !enable && r.stdout != null
                        && r.stdout.contains(WirelessAdbController.TAG_STOPPED_TAILSCALE);
                final WirelessAdbController.AdbStatus st = WirelessAdbController.fetchStatus();
                final TailscaleModels.StatusSnapshot s = (needAutoStart || alsoStoppedTs)
                        ? TailscaleClient.fetchStatus()
                        : null;
                final MagicDnsHosts.Status mdns = (s != null && s.rootAvailable)
                        ? MagicDnsHosts.syncAndFetchStatus(s.daemonRunning, s.backendState)
                        : null;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        adbStatus = st;
                        if (s != null) {
                            snapshot = s;
                            ensureSelectedDropTarget();
                            updateTopSubtitle();
                        }
                        if (mdns != null) magicDnsStatus = mdns;
                        WirelessAdbController.requestTileSync(MainActivity.this);
                        TailscaleTileService.requestSync(MainActivity.this);
                        setBusy(false);
                        if (!r.ok()) {
                            String err = r.combined();
                            Toast.makeText(MainActivity.this,
                                    (enable ? "开启失败：" : "关闭失败：") + (err.isEmpty() ? ("exit " + r.exitCode) : err),
                                    Toast.LENGTH_LONG).show();
                        } else if (st.enabled) {
                            Toast.makeText(MainActivity.this,
                                    "已开启：" + st.connectEndpoint(),
                                    Toast.LENGTH_SHORT).show();
                        } else if (alsoStoppedTs) {
                            Toast.makeText(MainActivity.this, "已联动关闭无线 ADB 与 Tailscale", Toast.LENGTH_SHORT).show();
                        } else {
                            Toast.makeText(MainActivity.this, "已关闭并清理防火墙规则", Toast.LENGTH_SHORT).show();
                        }
                        if (currentTab == TAB_NETWORK || s != null) renderCurrentTab();
                        if (s != null) scheduleTransitionalPollIfNeeded();
                    }
                });
            }
        });
    }

    private void toggleConfigAsync(final boolean sleepGuard, final boolean enable) {
        setBusy(true);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                if (sleepGuard) TailscaleConfig.setSleepGuard(enable);
                else TailscaleConfig.setAutostart(enable);
                final TailscaleConfig.Flags f = TailscaleConfig.fetch();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        cfgFlags = f;
                        setBusy(false);
                        if (currentTab == TAB_NETWORK) renderCurrentTab();
                        Toast.makeText(MainActivity.this,
                                (sleepGuard ? "息屏休眠" : "开机自启") + (enable ? "已开启" : "已关闭"),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void requestAddWirelessAdbTile() {
        requestAddTile(WirelessAdbTileService.class, R.string.tile_wireless_adb, R.drawable.ic_tile_adb);
    }

    private void requestAddTile(Class<?> serviceClass, int labelRes, int iconRes) {
        final String label = getString(labelRes);
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                StatusBarManager sbm = getSystemService(StatusBarManager.class);
                if (sbm != null) {
                    sbm.requestAddTileService(
                            new ComponentName(this, serviceClass),
                            label,
                            Icon.createWithResource(this, iconRes),
                            executor,
                            new Consumer<Integer>() {
                                @Override
                                public void accept(final Integer result) {
                                    mainHandler.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (result != null && result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                                                Toast.makeText(MainActivity.this, "「" + label + "」已在控制中心中", Toast.LENGTH_SHORT).show();
                                            } else if (result != null && result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED) {
                                                Toast.makeText(MainActivity.this, "已添加到控制中心！", Toast.LENGTH_SHORT).show();
                                            }
                                        }
                                    });
                                }
                            }
                    );
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        Toast.makeText(this, "请下拉控制中心 → 点击编辑 → 添加「" + label + "」磁贴", Toast.LENGTH_LONG).show();
    }

    private void addExitNodeOptionRow(LinearLayout parent, String label, final String ipVal, boolean selected) {
        TextView row = t.pillButton(
                this,
                (selected ? "✓ " : "   ") + label,
                selected ? t.primaryContainer : t.surfaceContainer,
                selected ? t.onPrimaryContainer : t.onSurface,
                false
        );
        row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = t.dp(8);
        row.setLayoutParams(lp);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setBusy(true);
                executor.execute(new Runnable() {
                    @Override
                    public void run() {
                        final RootShell.Result r = TailscaleClient.setExitNode(ipVal);
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                Toast.makeText(MainActivity.this,
                                        r.ok() ? "Exit Node 已更新" : "切换失败：" + r.combined(),
                                        Toast.LENGTH_LONG).show();
                                refreshAll(false);
                            }
                        });
                    }
                });
            }
        });
        parent.addView(row);
    }

    private void triggerLoginFlow() {
        setBusy(true);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final RootShell.Result r = TailscaleClient.triggerLogin();
                final TailscaleModels.StatusSnapshot s = TailscaleClient.fetchStatus();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        snapshot = s;
                        setBusy(false);
                        if (!s.authUrl.isEmpty()) {
                            openUrl(s.authUrl);
                        } else {
                            String msg = r.combined();
                            Toast.makeText(MainActivity.this,
                                    msg.isEmpty() ? "当前账号已登录，无需重新授权" : msg,
                                    Toast.LENGTH_LONG).show();
                        }
                        renderCurrentTab();
                    }
                });
            }
        });
    }

    private void confirmLogout() {
        new AlertDialog.Builder(this)
                .setTitle("登出当前设备")
                .setMessage("登出后 " + snapshot.selfHostName + " 将从 Tailnet 下线，需要重新在浏览器授权才能恢复连接。确认登出？")
                .setPositiveButton("确认登出", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        setBusy(true);
                        executor.execute(new Runnable() {
                            @Override
                            public void run() {
                                final RootShell.Result r = TailscaleClient.logout();
                                mainHandler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        Toast.makeText(MainActivity.this,
                                                r.ok() ? "已登出" : "登出失败：" + r.combined(),
                                                Toast.LENGTH_LONG).show();
                                        refreshAll(false);
                                    }
                                });
                            }
                        });
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void runNetcheckAsync() {
        setBusy(true);
        netcheckOutput = "正在运行 netcheck，请稍候（约 3~6 秒）…";
        renderCurrentTab();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final RootShell.Result r = TailscaleClient.runNetcheck();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        setBusy(false);
                        netcheckOutput = r.combined();
                        if (netcheckOutput.isEmpty()) netcheckOutput = "（无输出）";
                        if (currentTab == TAB_NETWORK) renderCurrentTab();
                    }
                });
            }
        });
    }

    // =========================================================================
    // TAB 4: LOGS & ROUTING INSPECTOR
    // =========================================================================
    private void renderLogsTab() {
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout segRow = new LinearLayout(this);
        segRow.setOrientation(LinearLayout.HORIZONTAL);
        segRow.setPadding(0, t.dp(4), 0, t.dp(12));

        String[][] tabs = {
                {"tailscaled", "tailscaled"},
                {"sleepguard", "息屏休眠"},
                {"taildrop", "Taildrop"},
                {"up", "启动/登录"},
                {"routes", "路由与进程"},
                {"adb", "无线 ADB"}
        };
        for (final String[] pair : tabs) {
            boolean sel = pair[0].equals(activeLogKey);
            TextView chip = t.pillButton(
                    this,
                    pair[1],
                    sel ? t.primary : t.surfaceContainer,
                    sel ? t.onPrimary : t.onSurface,
                    false
            );
            chip.setPadding(t.dp(14), t.dp(7), t.dp(14), t.dp(7));
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    activeLogKey = pair[0];
                    loadLogAsync(activeLogKey);
                    renderCurrentTab();
                }
            });
            segRow.addView(chip);
            segRow.addView(t.spacer(this, 8, 1));
        }
        hsv.addView(segRow);
        contentContainer.addView(hsv);

        LinearLayout toolRow = new LinearLayout(this);
        toolRow.setOrientation(LinearLayout.HORIZONTAL);
        toolRow.setPadding(0, 0, 0, t.dp(10));

        TextView bReload = t.pillButton(this, "刷新", t.surfaceContainerHigh, t.onSurface, false);
        bReload.setPadding(t.dp(14), t.dp(7), t.dp(14), t.dp(7));
        bReload.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        bReload.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                loadLogAsync(activeLogKey);
            }
        });
        toolRow.addView(bReload);
        toolRow.addView(t.spacer(this, 8, 1));

        TextView bCopy = t.pillButton(this, "复制内容", t.surfaceContainerHigh, t.onSurface, false);
        bCopy.setPadding(t.dp(14), t.dp(7), t.dp(14), t.dp(7));
        bCopy.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        bCopy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyText("TailCtl 日志", activeLogText);
            }
        });
        toolRow.addView(bCopy);
        toolRow.addView(t.spacer(this, 8, 1));

        TextView bClear = t.pillButton(this, "清空日志", t.errorBg, t.errorFg, false);
        bClear.setPadding(t.dp(14), t.dp(7), t.dp(14), t.dp(7));
        bClear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        bClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                executor.execute(new Runnable() {
                    @Override
                    public void run() {
                        TailscaleClient.clearLogs();
                        loadLogAsync(activeLogKey);
                    }
                });
            }
        });
        toolRow.addView(bClear);
        contentContainer.addView(toolRow);

        HorizontalScrollView codeScroll = new HorizontalScrollView(this);
        codeScroll.setBackground(t.roundedRect(t.codeBg, 18f));
        codeScroll.setPadding(t.dp(14), t.dp(14), t.dp(14), t.dp(14));

        TextView logTv = new TextView(this);
        logTv.setText(activeLogText);
        logTv.setTypeface(Typeface.MONOSPACE);
        logTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        logTv.setTextColor(t.codeFg);
        logTv.setTextIsSelectable(true);
        codeScroll.addView(logTv);

        contentContainer.addView(codeScroll);
    }

    private void loadLogAsync(final String key) {
        activeLogText = "正在读取…";
        setBusy(true);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final String txt = TailscaleClient.readLog(key);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        activeLogText = txt;
                        setBusy(false);
                        if (currentTab == TAB_LOGS) renderCurrentTab();
                    }
                });
            }
        });
    }

    // =========================================================================
    // COMMON UTILITIES
    // =========================================================================
    private void runDaemonAction(final String toastMsg, final Runnable action) {
        cancelTransitionalPoll();
        transitionalPollAttempts = 0;
        Toast.makeText(this, toastMsg, Toast.LENGTH_SHORT).show();
        setBusy(true);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                action.run();
                final TailscaleModels.StatusSnapshot s = TailscaleClient.fetchStatus();
                final MagicDnsHosts.Status mdns = s.rootAvailable
                        ? MagicDnsHosts.syncAndFetchStatus(s.daemonRunning, s.backendState)
                        : new MagicDnsHosts.Status();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        snapshot = s;
                        magicDnsStatus = mdns;
                        TailscaleTileService.requestSync(MainActivity.this);
                        WirelessAdbController.requestTileSync(MainActivity.this);
                        ensureSelectedDropTarget();
                        updateTopSubtitle();
                        setBusy(false);
                        renderCurrentTab();
                        scheduleTransitionalPollIfNeeded();
                    }
                });
            }
        });
    }

    private void syncMagicDnsAsync() {
        setBusy(true);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final MagicDnsHosts.Status st = MagicDnsHosts.syncNow();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        magicDnsStatus = st;
                        setBusy(false);
                        if (currentTab == TAB_NETWORK) renderCurrentTab();
                        if (st.mounted) {
                            Toast.makeText(MainActivity.this, "MagicDNS Hosts 已同步（" + st.entryCount + " 台设备）", Toast.LENGTH_SHORT).show();
                        } else {
                            Toast.makeText(MainActivity.this, "同步未完成：" + st.errorMessage, Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        });
    }

    private void toggleMagicDnsAsync(final boolean enable) {
        setBusy(true);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final MagicDnsHosts.Status st = MagicDnsHosts.setEnabled(enable, snapshot.daemonRunning, snapshot.backendState);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        magicDnsStatus = st;
                        setBusy(false);
                        if (currentTab == TAB_NETWORK) renderCurrentTab();
                        Toast.makeText(MainActivity.this,
                                enable ? (st.mounted ? "已开启 MagicDNS 解析（" + st.entryCount + " 台设备）" : "已保存开启设置，服务运行后生效")
                                       : "已停用并卸载 MagicDNS Hosts 映射",
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void copyText(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            Toast.makeText(this, "已复制：" + text, Toast.LENGTH_SHORT).show();
        }
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Throwable e) {
            copyText("授权链接", url);
            Toast.makeText(this, "无法直接打开浏览器，已复制链接", Toast.LENGTH_LONG).show();
        }
    }

    @SuppressWarnings("deprecation")
    private static void applyTint(Drawable d, int color) {
        if (Build.VERSION.SDK_INT >= 29) {
            d.setColorFilter(new BlendModeColorFilter(color, BlendMode.SRC_IN));
        } else {
            d.setColorFilter(color, PorterDuff.Mode.SRC_IN);
        }
    }

    @Override
    protected void onDestroy() {
        cancelTransitionalPoll();
        super.onDestroy();
        executor.shutdownNow();
    }
}
