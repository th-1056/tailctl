#!/system/bin/sh
MODDIR="${0%/*}"
"$MODDIR/stop.sh" >/dev/null 2>&1 || true
# Note: /data/adb/tailscale/tailscaled.state and config.env are intentionally preserved
# so reinstalling keeps your node identity. Remove /data/adb/tailscale manually to wipe.
