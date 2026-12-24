#!/system/bin/sh
SKIPUNZIP=0

ui_print "- Tailscale Daemon & Taildrop (kernel tailscale0)"

case "$ARCH" in
  arm64|x64)
    ui_print "- Detected architecture: $ARCH"
    ;;
  *)
    abort "! Unsupported architecture: $ARCH (arm64 or x64 required)"
    ;;
esac

if [ -f "$MODPATH/arch.txt" ]; then
  PKG_ARCH="$(cat "$MODPATH/arch.txt" | tr -d '\r\n ')"
  if [ -n "$PKG_ARCH" ] && [ "$PKG_ARCH" != "$ARCH" ]; then
    abort "! Package is built for $PKG_ARCH, but device is $ARCH"
  fi
fi

set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/bin/tailscaled" 0 0 0755
set_perm "$MODPATH/bin/tailscale" 0 0 0755
set_perm "$MODPATH/service.sh" 0 0 0755
set_perm "$MODPATH/start.sh" 0 0 0755
set_perm "$MODPATH/stop.sh" 0 0 0755
set_perm "$MODPATH/magicdns-hosts.sh" 0 0 0755
set_perm "$MODPATH/sleepguard.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755

DATA_DIR="/data/adb/tailscale"
mkdir -p "$DATA_DIR/cache" "$DATA_DIR/run" "$DATA_DIR/logs"

if [ ! -f "$DATA_DIR/config.env" ]; then
  cat <<'EOF' > "$DATA_DIR/config.env"
# TailCtl / tailscale-daemon configuration
# Leave HOSTNAME empty to auto-derive from device model (avoids Android's default 'localhost').
HOSTNAME=""
PORT=41641
TAILDROP_DIR="/sdcard/Download/Taildrop"
TAILDROP_ENABLED=1
ACCEPT_ROUTES=false
ACCEPT_DNS=false
ENABLE_SSH=false
MAGICDNS_HOSTS=1
# 1 = start tailscaled at boot, 0 = only on demand (TailCtl app / Control Center tile)
AUTOSTART_ON_BOOT=1
# 1 = freeze tailscaled while the screen is off (no CPU, timers or cellular packets)
SLEEP_GUARD=1
SLEEP_DELAY_SEC=20
SLEEP_SKIP_CHARGING=1
# Where tailscaled's own packets jump from pref 5200 (16000 = skip proxy VPN at 13000 & Android 17+ safe)
POLICY_GOTO_PREF=16000
# 1 = do not upload tailscaled logs to Tailscale
TS_NO_LOGS=1
EOF
  chmod 644 "$DATA_DIR/config.env"
  ui_print "- Created default config: $DATA_DIR/config.env"
else
  ui_print "- Kept existing config: $DATA_DIR/config.env"
fi

ui_print "- Installation complete. Reboot or open TailCtl to start & login."
