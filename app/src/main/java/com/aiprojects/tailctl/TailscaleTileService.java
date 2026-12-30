package com.aiprojects.tailctl;

import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Control Center tile that starts and stops the whole tailscaled stack on demand
 * (tailscaled, Taildrop receiver, MagicDNS hosts mount, wireless ADB, sleep watcher).
 */
public final class TailscaleTileService extends TileService {

    private static volatile TailscaleTileService activeInstance;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean toggling = new AtomicBoolean(false);

    public static void requestSync(Context context) {
        TailscaleTileService inst = activeInstance;
        if (inst != null && !inst.toggling.get()) {
            inst.refreshTileAsync();
        }
        if (context == null) return;
        try {
            TileService.requestListeningState(
                    context.getApplicationContext(),
                    new ComponentName(context.getApplicationContext(), TailscaleTileService.class)
            );
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onStartListening() {
        super.onStartListening();
        activeInstance = this;
        refreshTileAsync();
    }

    @Override
    public void onStopListening() {
        if (activeInstance == this) activeInstance = null;
        super.onStopListening();
    }

    @Override
    public void onTileAdded() {
        super.onTileAdded();
        refreshTileAsync();
    }

    @Override
    public void onClick() {
        super.onClick();
        if (toggling.get()) return;
        Runnable action = new Runnable() {
            @Override
            public void run() {
                performToggleAsync();
            }
        };
        if (isLocked()) {
            unlockAndRun(action);
        } else {
            action.run();
        }
    }

    private void refreshTileAsync() {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final TailscaleModels.StatusSnapshot s = TailscaleClient.fetchStatus();
                postApply(s);
            }
        });
    }

    private void performToggleAsync() {
        if (!toggling.compareAndSet(false, true)) return;

        Tile tile = getQsTile();
        final boolean wasActive = tile != null && tile.getState() == Tile.STATE_ACTIVE;
        setTransitioning(wasActive ? "关闭中…" : "开启中…");

        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    if (wasActive) {
                        TailscaleClient.stopDaemon();
                        postToast("Tailscale 已关闭");
                    } else {
                        TailscaleClient.startDaemon();
                        TailscaleModels.StatusSnapshot s = TailscaleClient.fetchStatus();
                        // Wait up to ~15 s for control plane + DERP netcheck handshake before syncing MagicDNS.
                        for (int i = 0; i < 30 && !"Running".equalsIgnoreCase(s.backendState); i++) {
                            try { Thread.sleep(500); } catch (InterruptedException ignored) { break; }
                            s = TailscaleClient.fetchStatus();
                        }
                        if ("Running".equalsIgnoreCase(s.backendState)) {
                            MagicDnsHosts.syncAndFetchStatus(s.daemonRunning, s.backendState);
                            postToast("Tailscale 已开启");
                        } else {
                            postToast("Tailscale 已启动，等待连接（状态：" + s.backendState + "）");
                        }
                    }
                    postApply(TailscaleClient.fetchStatus());
                    WirelessAdbController.requestTileSync(getApplicationContext());
                } finally {
                    toggling.set(false);
                }
            }
        });
    }

    private void setTransitioning(String subtitle) {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setLabel(getString(R.string.tile_tailscale));
        setSubtitleCompat(tile, subtitle);
        tile.updateTile();
    }

    private void postApply(final TailscaleModels.StatusSnapshot s) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                applyToTile(s);
            }
        });
    }

    private void postToast(final String msg) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void applyToTile(TailscaleModels.StatusSnapshot s) {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setLabel(getString(R.string.tile_tailscale));
        if (!s.rootAvailable) {
            tile.setState(Tile.STATE_UNAVAILABLE);
            setSubtitleCompat(tile, "无 Root 权限");
        } else if (!s.moduleInstalled) {
            tile.setState(Tile.STATE_UNAVAILABLE);
            setSubtitleCompat(tile, "未安装模块");
        } else if (!s.daemonRunning) {
            tile.setState(Tile.STATE_INACTIVE);
            setSubtitleCompat(tile, "已关闭");
        } else if ("Running".equalsIgnoreCase(s.backendState)) {
            tile.setState(Tile.STATE_ACTIVE);
            int online = 0;
            for (TailscaleModels.PeerNode p : s.peers) if (p.online) online++;
            setSubtitleCompat(tile, s.selfIpv4 + " · " + online + " 台在线");
        } else if ("Sleeping".equalsIgnoreCase(s.backendState)) {
            tile.setState(Tile.STATE_ACTIVE);
            setSubtitleCompat(tile, "息屏休眠中");
        } else {
            tile.setState(Tile.STATE_ACTIVE);
            setSubtitleCompat(tile, "连接中（" + s.backendState + "）");
        }
        tile.updateTile();
    }

    private static void setSubtitleCompat(Tile tile, String sub) {
        if (Build.VERSION.SDK_INT >= 29) {
            tile.setSubtitle(sub);
        }
    }

    @Override
    public void onDestroy() {
        if (activeInstance == this) activeInstance = null;
        super.onDestroy();
        executor.shutdown();
    }
}
