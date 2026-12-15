#!/system/bin/sh
DATA_DIR="/data/adb/tailscale"
RUN_DIR="$DATA_DIR/run"
MODDIR="${0%/*}"

# Stop the screen-off sleep watcher and thaw tailscaled first (a frozen process cannot exit cleanly)
if [ -f "$MODDIR/sleepguard.sh" ]; then
  sh "$MODDIR/sleepguard.sh" stop >/dev/null 2>&1 || true
else
  [ -w /sys/fs/cgroup/tailscale/cgroup.freeze ] && echo 0 > /sys/fs/cgroup/tailscale/cgroup.freeze 2>/dev/null
fi
pkill -f "sleepguard.sh run" 2>/dev/null || true
pkill -f "logcat -b events -v brief -T" 2>/dev/null || true
rm -f "$RUN_DIR/sleepguard.pid" "$RUN_DIR/sleepguard.timer.pid" "$RUN_DIR/frozen"

# Also turn off on-demand Tailscale Wireless ADB cleanly if active
if [ -x "$DATA_DIR/adb/disable.sh" ]; then
  "$DATA_DIR/adb/disable.sh" >/dev/null 2>&1 || true
fi

if [ -f "$RUN_DIR/taildrop.pid" ]; then
  kill "$(cat "$RUN_DIR/taildrop.pid")" 2>/dev/null || true
  rm -f "$RUN_DIR/taildrop.pid"
fi
pkill -f "tailscale --socket=$RUN_DIR/tailscaled.sock file get" 2>/dev/null || true

if [ -f "$RUN_DIR/magicdns.pid" ]; then
  kill "$(cat "$RUN_DIR/magicdns.pid")" 2>/dev/null || true
  rm -f "$RUN_DIR/magicdns.pid"
fi
if [ -f "$MODDIR/magicdns-hosts.sh" ]; then
  sh "$MODDIR/magicdns-hosts.sh" "" "" off >/dev/null 2>&1 || true
elif [ -f "$DATA_DIR/magicdns-hosts.sh" ]; then
  sh "$DATA_DIR/magicdns-hosts.sh" "" "" off >/dev/null 2>&1 || true
fi

if [ -f "$RUN_DIR/tailscaled.pid" ]; then
  kill "$(cat "$RUN_DIR/tailscaled.pid")" 2>/dev/null || true
  rm -f "$RUN_DIR/tailscaled.pid"
fi
pkill -f "/data/adb/modules/tailscale-daemon/bin/tailscaled" 2>/dev/null || true
sleep 0.3
rmdir /sys/fs/cgroup/tailscale 2>/dev/null || true

while ip rule del pref 5200 2>/dev/null; do :; done
while ip -6 rule del pref 5200 2>/dev/null; do :; done
for p in 5210 5230 5250 5270; do
  ip rule del pref $p 2>/dev/null || true
  ip -6 rule del pref $p 2>/dev/null || true
done
ip route flush table 52 2>/dev/null || true
ip -6 route flush table 52 2>/dev/null || true
rm -f "$RUN_DIR/tailscaled.sock"
