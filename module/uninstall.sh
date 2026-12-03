#!/system/bin/sh
MODDIR="${0%/*}"
if [ -x /data/adb/tailscale/adb/disable.sh ]; then
  /data/adb/tailscale/adb/disable.sh --wait >/dev/null 2>&1 || true
fi
"$MODDIR/stop.sh" >/dev/null 2>&1 || true
# Note: /data/adb/tailscale/tailscaled.state, config.env and adb/config.env are intentionally preserved
# so reinstalling keeps your node identity. Remove /data/adb/tailscale manually to wipe.
