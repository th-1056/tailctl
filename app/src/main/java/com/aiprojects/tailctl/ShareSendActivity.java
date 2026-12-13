package com.aiprojects.tailctl;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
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

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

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
    private ProgressBar transferBar;
    private TextView transferDetail;
    private TextView cancelBtn;
    private boolean sending = false;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final AtomicReference<java.lang.Process> activeProc = new AtomicReference<>();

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

        transferBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        transferBar.setMax(1000);
        transferBar.setIndeterminate(true);
        transferBar.setProgressTintList(ColorStateList.valueOf(t.primary));
        transferBar.setIndeterminateTintList(ColorStateList.valueOf(t.primary));
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        tbLp.topMargin = t.dp(10);
        transferBar.setLayoutParams(tbLp);
        transferBar.setVisibility(View.GONE);
        card.addView(transferBar);

        transferDetail = new TextView(this);
        transferDetail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        transferDetail.setTextColor(t.onSurfaceVariant);
        transferDetail.setPadding(0, t.dp(4), 0, 0);
        transferDetail.setVisibility(View.GONE);
        card.addView(transferDetail);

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

        cancelBtn = t.pillButton(this, "取消", t.surfaceContainerHigh, t.onSurface, false);
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        cancelLp.topMargin = t.dp(14);
        cancelBtn.setLayoutParams(cancelLp);
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!sending) {
                    finish();
                } else if (cancelled.compareAndSet(false, true)) {
                    cancelBtn.setText("正在取消…");
                    statusLabel.setText("正在中止传输…");
                    java.lang.Process p = activeProc.get();
                    if (p != null) {
                        try { p.destroyForcibly(); } catch (Throwable ignored) {}
                    }
                }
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
        cancelled.set(false);
        progressBar.setVisibility(View.VISIBLE);
        transferBar.setIndeterminate(true);
        transferBar.setProgress(0);
        transferBar.setVisibility(View.VISIBLE);
        transferDetail.setText("正在准备文件…");
        transferDetail.setVisibility(View.VISIBLE);
        statusLabel.setText("正在发送到 " + targetHost + "…");
        cancelBtn.setText("取消发送");
        peerContainer.setAlpha(0.45f);

        executor.execute(new Runnable() {
            @Override
            public void run() {
                final long startNs = System.nanoTime();
                long completedBytes = 0L;
                String error = null;

                try {
                    if (!incomingUris.isEmpty()) {
                        final int totalFiles = incomingUris.size();
                        final String[] names = new String[totalFiles];
                        final long[] sizes = new long[totalFiles];
                        long sumBytes = 0L;
                        boolean allKnown = true;
                        for (int i = 0; i < totalFiles; i++) {
                            Uri u = incomingUris.get(i);
                            names[i] = ShareUtils.queryDisplayName(ShareSendActivity.this, u);
                            sizes[i] = ShareUtils.queryFileSize(ShareSendActivity.this, u);
                            if (sizes[i] >= 0) {
                                sumBytes += sizes[i];
                            } else {
                                allKnown = false;
                            }
                        }
                        final long grandTotal = (allKnown && sumBytes > 0) ? sumBytes : -1L;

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
                                    statusLabel.setText("发送到 " + targetHost + "：" + prefix + fname);
                                    if (grandTotal > 0 || fsize > 0) {
                                        transferBar.setIndeterminate(false);
                                    }
                                    if (grandTotal > 0) {
                                        transferBar.setProgress((int) Math.min(999L, (baseBytes * 1000L) / grandTotal));
                                        transferDetail.setText(ShareUtils.formatBytes(baseBytes) + " / " + ShareUtils.formatBytes(grandTotal));
                                    } else if (fsize > 0) {
                                        transferDetail.setText("0 B / " + ShareUtils.formatBytes(fsize));
                                    } else {
                                        transferBar.setIndeterminate(true);
                                        transferDetail.setText("正在流式传输…");
                                    }
                                }
                            });

                            InputStream in = getContentResolver().openInputStream(incomingUris.get(i));
                            if (in == null) {
                                error = "无法读取文件：" + fname;
                                break;
                            }
                            final long[] lastWritten = new long[]{0L};
                            RootShell.Result res;
                            try (InputStream is = in) {
                                res = TailscaleClient.sendStream(
                                        fname,
                                        is,
                                        fsize,
                                        targetHost,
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
                                                            transferBar.setIndeterminate(false);
                                                            transferBar.setProgress(finalizing && isLast ? Math.max(permille, 995) : permille);
                                                            if (finalizing && isLast) {
                                                                transferDetail.setText("99%  |  " + ShareUtils.formatBytes(clamped)
                                                                        + " / " + ShareUtils.formatBytes(grandTotal)
                                                                        + "  |  等待对方确认落盘…");
                                                            } else {
                                                                double remainSec = overallSpeed > 1.0 ? ((grandTotal - clamped) / overallSpeed) : -1.0;
                                                                transferDetail.setText(pct + "%  |  " + ShareUtils.formatBytes(clamped)
                                                                        + " / " + ShareUtils.formatBytes(grandTotal)
                                                                        + "  |  " + ShareUtils.formatSpeed(overallSpeed)
                                                                        + "  |  剩余 " + ShareUtils.formatDuration(remainSec));
                                                            }
                                                        } else if (fsize > 0) {
                                                            long clamped = Math.min(written, fsize);
                                                            int permille = (int) Math.min(999L, (clamped * 1000L) / fsize);
                                                            int pct = (int) Math.min(99L, (clamped * 100L) / fsize);
                                                            transferBar.setIndeterminate(false);
                                                            transferBar.setProgress(finalizing ? Math.max(permille, 995) : permille);
                                                            transferDetail.setText(finalizing
                                                                    ? (pct + "%  |  等待对方确认落盘…")
                                                                    : (pct + "%  |  " + ShareUtils.formatBytes(clamped)
                                                                            + " / " + ShareUtils.formatBytes(fsize)
                                                                            + "  |  " + ShareUtils.formatSpeed(speed)));
                                                        } else {
                                                            transferBar.setIndeterminate(true);
                                                            transferDetail.setText(finalizing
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
                                error = res.combined();
                                if (error.isEmpty()) error = "发送失败（退出码 " + res.exitCode + "）";
                                break;
                            }
                            completedBytes += (fsize >= 0 ? fsize : lastWritten[0]);
                        }
                    } else {
                        byte[] data = incomingText.getBytes(StandardCharsets.UTF_8);
                        String txtName = "shared_text_" + System.currentTimeMillis() + ".txt";
                        try (InputStream is = new ByteArrayInputStream(data)) {
                            RootShell.Result res = TailscaleClient.sendStream(
                                    txtName, is, data.length, targetHost, null, cancelled, activeProc);
                            if (!cancelled.get() && !res.ok()) {
                                error = res.combined();
                                if (error.isEmpty()) error = "发送失败（退出码 " + res.exitCode + "）";
                            }
                        }
                        completedBytes = data.length;
                    }
                } catch (Throwable e) {
                    if (!cancelled.get()) {
                        error = e.getMessage();
                        if (error == null || error.trim().isEmpty()) error = e.getClass().getSimpleName();
                    }
                }

                final String finalError = error;
                final boolean wasCancelled = cancelled.get();
                final long totalTransferred = completedBytes;
                final double totalElapsed = Math.max(0.1, (System.nanoTime() - startNs) / 1e9);

                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        sending = false;
                        progressBar.setVisibility(View.GONE);
                        transferBar.setVisibility(View.GONE);
                        transferDetail.setVisibility(View.GONE);
                        peerContainer.setAlpha(1f);
                        cancelBtn.setText("取消");
                        if (wasCancelled) {
                            statusLabel.setText("已取消发送，可重新选择设备：");
                            Toast.makeText(ShareSendActivity.this, "已取消发送", Toast.LENGTH_SHORT).show();
                        } else if (finalError == null) {
                            RecentTargets.record(ShareSendActivity.this, targetHost);
                            Toast.makeText(
                                    ShareSendActivity.this,
                                    "已发送到 " + targetHost + "（" + ShareUtils.formatBytes(totalTransferred)
                                            + "，耗时 " + ShareUtils.formatDuration(totalElapsed) + "）",
                                    Toast.LENGTH_LONG
                            ).show();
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
        cancelled.set(true);
        java.lang.Process p = activeProc.get();
        if (p != null) {
            try { p.destroyForcibly(); } catch (Throwable ignored) {}
        }
        super.onDestroy();
        executor.shutdownNow();
    }
}
