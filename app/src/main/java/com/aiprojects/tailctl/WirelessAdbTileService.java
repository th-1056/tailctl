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
 * Quick Settings Tile for toggling Tailscale-only Wireless ADB on demand from the Control Center.
 */
public final class WirelessAdbTileService extends TileService {

    private static volatile WirelessAdbTileService activeInstance;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean toggling = new AtomicBoolean(false);

    public static void requestSync(Context context) {
        WirelessAdbTileService inst = activeInstance;
        if (inst != null && !inst.toggling.get()) {
            inst.refreshTileAsync();
        }
        if (context == null) return;
        try {
            TileService.requestListeningState(
                    context.getApplicationContext(),
                    new ComponentName(context.getApplicationContext(), WirelessAdbTileService.class)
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
                final WirelessAdbController.AdbStatus st = WirelessAdbController.fetchStatus();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        applyStatusToTile(st);
                    }
                });
            }
        });
    }

    private void performToggleAsync() {
        if (!toggling.compareAndSet(false, true)) return;

        Tile tile = getQsTile();
        boolean currentlyActive = tile != null && tile.getState() == Tile.STATE_ACTIVE;
        setTileTransitioning(currentlyActive ? "关闭中…" : "开启中…");

        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    WirelessAdbController.AdbStatus cur = WirelessAdbController.fetchStatus();
                    if (!cur.installed) {
                        postToast("未部署 /data/adb/tailscale-adb 脚本");
                        postApplyStatus(cur);
                        return;
                    }
                    final boolean targetEnable = !cur.enabled;
                    WirelessAdbController.StageListener stage = new WirelessAdbController.StageListener() {
                        @Override
                        public void onStage(final String text) {
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    setTileTransitioning(text);
                                }
                            });
                            if ("开启 ADB…".equals(text)) {
                                TailscaleTileService.requestSync(getApplicationContext());
                            }
                        }
                    };
                    final RootShell.Result res = targetEnable
                            ? WirelessAdbController.enable(stage)
                            : WirelessAdbController.disable(stage);
                    final WirelessAdbController.AdbStatus after = WirelessAdbController.fetchStatus();
                    postApplyStatus(after);
                    TailscaleTileService.requestSync(getApplicationContext());
                    if (!res.ok()) {
                        String err = res.combined();
                        postToast((targetEnable ? "开启失败：" : "关闭失败：") + (err.isEmpty() ? ("exit " + res.exitCode) : err));
                    } else if (after.enabled) {
                        postToast("Tailscale 无线 ADB 已开启 (" + after.connectEndpoint() + ")");
                    } else if (res.stdout != null && res.stdout.contains(WirelessAdbController.TAG_STOPPED_TAILSCALE)) {
                        postToast("已联动关闭无线 ADB 与 Tailscale");
                    } else {
                        postToast("Tailscale 无线 ADB 已关闭");
                    }
                } finally {
                    toggling.set(false);
                }
            }
        });
    }

    private void setTileTransitioning(String subtitle) {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setLabel(getString(R.string.tile_wireless_adb));
        if (Build.VERSION.SDK_INT >= 29) {
            tile.setSubtitle(subtitle);
        }
        tile.updateTile();
    }

    private void postApplyStatus(final WirelessAdbController.AdbStatus st) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                applyStatusToTile(st);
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

    private void applyStatusToTile(WirelessAdbController.AdbStatus st) {
        Tile tile = getQsTile();
        if (tile == null) return;

        tile.setLabel(getString(R.string.tile_wireless_adb));
        if (!st.rootAvailable) {
            tile.setState(Tile.STATE_UNAVAILABLE);
            setSubtitleCompat(tile, "无 Root 权限");
        } else if (!st.installed) {
            tile.setState(Tile.STATE_UNAVAILABLE);
            setSubtitleCompat(tile, "未部署脚本");
        } else if (st.enabled) {
            tile.setState(Tile.STATE_ACTIVE);
            String rem = st.remainingLabel();
            String sub;
            if (st.port > 0 && !rem.isEmpty()) {
                sub = ":" + st.port + " · 剩 " + rem;
            } else if (st.port > 0) {
                sub = ":" + st.port + " 防火墙已保护";
            } else {
                sub = "已开启";
            }
            setSubtitleCompat(tile, sub);
        } else if (!st.tailscaleReady()) {
            tile.setState(Tile.STATE_INACTIVE);
            setSubtitleCompat(tile, "点按联动开启");
        } else {
            tile.setState(Tile.STATE_INACTIVE);
            setSubtitleCompat(tile, "已关闭");
        }
        tile.updateTile();
    }

    private static void setSubtitleCompat(Tile tile, CharSequence text) {
        if (Build.VERSION.SDK_INT >= 29) {
            tile.setSubtitle(text);
        }
    }

    @Override
    public void onDestroy() {
        if (activeInstance == this) activeInstance = null;
        super.onDestroy();
        executor.shutdownNow();
    }
}
