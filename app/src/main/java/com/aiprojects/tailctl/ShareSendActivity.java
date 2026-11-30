package com.aiprojects.tailctl;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * System Share Sheet receiver: sends shared files or plain text directly via Taildrop
 * without touching Android VpnService or interrupting FlClash.
 */
public final class ShareSendActivity extends Activity {

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ThemeTokens t;

    private final List<Uri> incomingUris = new ArrayList<>();
    private String incomingText = null;

    private LinearLayout peerContainer;
    private TextView statusLabel;
    private ProgressBar progressBar;
    private boolean sending = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        t = new ThemeTokens(this);

        parseIntent(getIntent());
        if (incomingUris.isEmpty() && (incomingText == null || incomingText.trim().isEmpty())) {
            Toast.makeText(this, "未接收到可发送的内容", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        buildUi();
        loadPeers();
    }

    @SuppressWarnings("deprecation")
    private void parseIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (uri != null) {
                incomingUris.add(uri);
            } else {
                String txt = intent.getStringExtra(Intent.EXTRA_TEXT);
                if (txt != null) incomingText = txt;
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) {
                for (Uri u : list) {
                    if (u != null) incomingUris.add(u);
                }
            }
        }
    }

    private void buildUi() {
        FrameLayout backdrop = new FrameLayout(this);
        backdrop.setPadding(t.dp(20), t.dp(24), t.dp(20), t.dp(24));
        backdrop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!sending) finish();
            }
        });

        LinearLayout card = t.card(this, t.surfaceContainerLow, 28f, 20, 20);
        card.setClickable(true);
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        cardLp.gravity = Gravity.CENTER;
        backdrop.addView(card, cardLp);

        TextView title = new TextView(this);
        title.setText("Taildrop 发送");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setTextColor(t.onSurface);
        card.addView(title);

        TextView summary = new TextView(this);
        summary.setText(buildSummaryText());
        summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        summary.setTextColor(t.onSurfaceVariant);
        summary.setPadding(0, t.dp(6), 0, t.dp(14));
        card.addView(summary);

        LinearLayout progressRow = new LinearLayout(this);
        progressRow.setOrientation(LinearLayout.HORIZONTAL);
        progressRow.setGravity(Gravity.CENTER_VERTICAL);
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        progressRow.addView(progressBar);
        statusLabel = new TextView(this);
        statusLabel.setText("正在获取 Tailscale 设备列表…");
        statusLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        statusLabel.setTextColor(t.onSurfaceVariant);
        statusLabel.setPadding(t.dp(10), 0, 0, 0);
        progressRow.addView(statusLabel);
        card.addView(progressRow);

        ScrollView scroll = new ScrollView(this);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        scrollLp.topMargin = t.dp(12);
        scroll.setLayoutParams(scrollLp);

        peerContainer = new LinearLayout(this);
        peerContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(peerContainer);
        card.addView(scroll);

        TextView cancelBtn = t.pillButton(this, "取消", t.surfaceContainerHigh, t.onSurface, false);
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        cancelLp.topMargin = t.dp(14);
        cancelBtn.setLayoutParams(cancelLp);
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!sending) finish();
            }
        });
        card.addView(cancelBtn);

        setContentView(backdrop);
        if (getWindow() != null) {
            getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private String buildSummaryText() {
        if (!incomingUris.isEmpty()) {
            if (incomingUris.size() == 1) {
                return "文件：" + ShareUtils.queryDisplayName(this, incomingUris.get(0));
            }
            return "共 " + incomingUris.size() + " 个文件（首个：" + ShareUtils.queryDisplayName(this, incomingUris.get(0)) + "）";
        }
        String preview = incomingText.length() > 60 ? incomingText.substring(0, 60) + "…" : incomingText;
        return "文本内容（保存为 .txt 发送）：" + preview;
    }

    private void loadPeers() {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final TailscaleModels.StatusSnapshot snap = TailscaleClient.fetchStatus();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        progressBar.setVisibility(View.GONE);
                        peerContainer.removeAllViews();
                        if (!snap.daemonRunning || snap.peers.isEmpty()) {
                            statusLabel.setText(snap.daemonRunning ? "未找到可用设备" : "底层 tailscaled 未运行，请先打开 TailCtl 启动服务");
                            return;
                        }
                        statusLabel.setText("选择接收设备（最近使用的前 3 台置顶）：");
                        List<String> recentList = RecentTargets.load(ShareSendActivity.this);
                        List<TailscaleModels.PeerNode> orderedPeers = RecentTargets.sortPeersForDrop(ShareSendActivity.this, snap.peers);
                        for (final TailscaleModels.PeerNode peer : orderedPeers) {
                            int recentIdx = RecentTargets.recentRank(recentList, peer.targetName());
                            LinearLayout row = new LinearLayout(ShareSendActivity.this);
                            row.setOrientation(LinearLayout.HORIZONTAL);
                            row.setGravity(Gravity.CENTER_VERTICAL);
                            row.setPadding(t.dp(14), t.dp(12), t.dp(14), t.dp(12));
                            row.setBackground(t.rippleRounded(peer.online ? t.surfaceContainer : t.surface, 16f));
                            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT
                            );
                            lp.bottomMargin = t.dp(8);
                            row.setLayoutParams(lp);

                            LinearLayout left = new LinearLayout(ShareSendActivity.this);
                            left.setOrientation(LinearLayout.VERTICAL);
                            left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                            TextView nameTv = new TextView(ShareSendActivity.this);
                            nameTv.setText(peer.targetName());
                            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
                            nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                            nameTv.setTextColor(t.onSurface);
                            left.addView(nameTv);

                            TextView subTv = new TextView(ShareSendActivity.this);
                            subTv.setText(peer.ipv4 + "  " + peer.os.toUpperCase());
                            subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                            subTv.setTextColor(t.onSurfaceVariant);
                            left.addView(subTv);

                            row.addView(left);
                            if (recentIdx >= 0) {
                                row.addView(t.badge(
                                        ShareSendActivity.this,
                                        recentIdx == 0 ? "上次" : "最近",
                                        t.secondaryContainer,
                                        t.onSecondaryContainer
                                ));
                                row.addView(t.spacer(ShareSendActivity.this, 6, 1));
                            }
                            row.addView(t.badge(
                                    ShareSendActivity.this,
                                    peer.online ? "在线" : "离线",
                                    peer.online ? t.greenBg : t.surfaceContainerHigh,
                                    peer.online ? t.greenFg : t.onSurfaceVariant
                            ));

                            row.setOnClickListener(new View.OnClickListener() {
                                @Override
                                public void onClick(View v) {
                                    if (!sending) sendToPeer(peer.targetName());
                                }
                            });
                            peerContainer.addView(row);
                        }
                    }
                });
            }
        });
    }

    private void sendToPeer(final String targetHost) {
        sending = true;
        progressBar.setVisibility(View.VISIBLE);
        statusLabel.setText("正在发送到 " + targetHost + "…");
        peerContainer.setAlpha(0.45f);

        executor.execute(new Runnable() {
            @Override
            public void run() {
                List<File> staged = null;
                String error = null;
                try {
                    if (!incomingUris.isEmpty()) {
                        staged = ShareUtils.stageUris(ShareSendActivity.this, incomingUris);
                    } else {
                        staged = Collections.singletonList(ShareUtils.stagePlainText(ShareSendActivity.this, incomingText));
                    }
                    RootShell.Result res = TailscaleClient.sendFiles(staged, targetHost);
                    if (!res.ok()) {
                        error = res.combined();
                        if (error.isEmpty()) error = "发送失败（退出码 " + res.exitCode + "）";
                    }
                } catch (Throwable e) {
                    error = e.getMessage();
                } finally {
                    ShareUtils.cleanupStage(staged);
                }

                final String finalError = error;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        sending = false;
                        progressBar.setVisibility(View.GONE);
                        peerContainer.setAlpha(1f);
                        if (finalError == null) {
                            RecentTargets.record(ShareSendActivity.this, targetHost);
                            Toast.makeText(ShareSendActivity.this, "已通过 Taildrop 发送到 " + targetHost, Toast.LENGTH_LONG).show();
                            finish();
                        } else {
                            statusLabel.setText("发送失败：" + finalError);
                            Toast.makeText(ShareSendActivity.this, "发送失败：" + finalError, Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }
}
