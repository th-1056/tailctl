#!/system/bin/sh
DATA_DIR="/data/adb/tailscale"
RUN_DIR="$DATA_DIR/run"

if [ -f "$RUN_DIR/taildrop.pid" ]; then
  kill "$(cat "$RUN_DIR/taildrop.pid")" 2>/dev/null || true
  rm -f "$RUN_DIR/taildrop.pid"
fi
pkill -f "tailscale --socket=$RUN_DIR/tailscaled.sock file get" 2>/dev/null || true

if [ -f "$RUN_DIR/tailscaled.pid" ]; then
  kill "$(cat "$RUN_DIR/tailscaled.pid")" 2>/dev/null || true
  rm -f "$RUN_DIR/tailscaled.pid"
fi
pkill -f "/data/adb/modules/tailscale-daemon/bin/tailscaled" 2>/dev/null || true

while ip rule del pref 5200 2>/dev/null; do :; done
while ip -6 rule del pref 5200 2>/dev/null; do :; done
for p in 5210 5230 5250 5270; do
  ip rule del pref $p 2>/dev/null || true
  ip -6 rule del pref $p 2>/dev/null || true
done
ip route flush table 52 2>/dev/null || true
ip -6 route flush table 52 2>/dev/null || true
rm -f "$RUN_DIR/tailscaled.sock"
