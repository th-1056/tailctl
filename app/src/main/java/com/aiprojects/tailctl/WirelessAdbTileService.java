package com.aiprojects.tailctl;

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

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean toggling = new AtomicBoolean(false);

    @Override
    public void onStartListening() {
        super.onStartListening();
        refreshTileAsync();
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
                    final RootShell.Result res = targetEnable
                            ? WirelessAdbController.enable()
                            : WirelessAdbController.disable();
                    final WirelessAdbController.AdbStatus after = WirelessAdbController.fetchStatus();
                    postApplyStatus(after);
                    if (!res.ok()) {
                        String err = res.combined();
                        postToast((targetEnable ? "开启失败：" : "关闭失败：") + (err.isEmpty() ? ("exit " + res.exitCode) : err));
                    } else if (after.enabled) {
                        postToast("Tailscale 无线 ADB 已开启 (" + after.connectEndpoint() + ")");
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
            setSubtitleCompat(tile, "Tailscale 未就绪");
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
        super.onDestroy();
        executor.shutdownNow();
    }
}
