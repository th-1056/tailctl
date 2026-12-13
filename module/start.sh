#!/system/bin/sh
MODDIR="${0%/*}"
BIN="$MODDIR/bin"
DATA_DIR="/data/adb/tailscale"
RUN_DIR="$DATA_DIR/run"
LOG_DIR="$DATA_DIR/logs"
SOCK="$RUN_DIR/tailscaled.sock"
CONFIG_ENV="$DATA_DIR/config.env"

# Default settings (overridden by /data/adb/tailscale/config.env)
HOSTNAME=""
PORT=41641
TAILDROP_DIR="/sdcard/Download/Taildrop"
TAILDROP_ENABLED=1
ACCEPT_ROUTES=false
ACCEPT_DNS=false
ENABLE_SSH=false
MAGICDNS_HOSTS=1

mkdir -p "$DATA_DIR/cache" "$RUN_DIR" "$LOG_DIR"

if [ -f "$CONFIG_ENV" ]; then
  . "$CONFIG_ENV" 2>/dev/null || true
fi

mkdir -p "$TAILDROP_DIR" 2>/dev/null || true

# Stop existing instances cleanly first
"$MODDIR/stop.sh" >/dev/null 2>&1

export HOME="$DATA_DIR"
export XDG_CACHE_HOME="$DATA_DIR/cache"
if [ -d /apex/com.android.conscrypt/cacerts ]; then
  export SSL_CERT_DIR="/apex/com.android.conscrypt/cacerts"
elif [ -d /system/etc/security/cacerts ]; then
  export SSL_CERT_DIR="/system/etc/security/cacerts"
fi

# Android policy routing fix:
# Linux tailscaled installs pref 5210(main)/5230(default)/5250(unreachable) for fwmark 0x80000.
# On Android, main/default tables lack default routes; jumping from pref 5200 to 10000 delegates
# tailscaled's own outbound traffic to Android netd (auto-following Wi-Fi/5G/VPN changes) while
# keeping tailscaled's 5270(lookup 52) rule intact above VpnService(13000) for 100.64.0.0/10.
while ip rule del pref 5200 2>/dev/null; do :; done
ip rule add pref 5200 fwmark 0x80000/0xff0000 goto 10000
while ip -6 rule del pref 5200 2>/dev/null; do :; done
ip -6 rule add pref 5200 fwmark 0x80000/0xff0000 goto 10000

# Start tailscaled with kernel TUN
nohup "$BIN/tailscaled" \
  --tun=tailscale0 \
  --statedir="$DATA_DIR" \
  --state="$DATA_DIR/tailscaled.state" \
  --socket="$SOCK" \
  --port="${PORT:-41641}" \
  </dev/null >>"$LOG_DIR/tailscaled.log" 2>&1 &
TS_PID=$!
echo "$TS_PID" > "$RUN_DIR/tailscaled.pid"

# Wait for unix socket
i=0
while [ ! -S "$SOCK" ] && [ "$i" -lt 30 ]; do
  sleep 0.5
  i=$((i + 1))
done

# Bring interface up
HOST_ARG=""
if [ -n "$HOSTNAME" ]; then
  HOST_ARG="--hostname=$HOSTNAME"
fi

"$BIN/tailscale" --socket="$SOCK" up \
  $HOST_ARG \
  --netfilter-mode=off \
  --accept-routes="${ACCEPT_ROUTES:-false}" \
  --accept-dns="${ACCEPT_DNS:-false}" \
  --ssh="${ENABLE_SSH:-false}" \
  </dev/null >>"$LOG_DIR/up.log" 2>&1 &

# MagicDNS names for Android apps: once logged in, bind-mount a tailnet hosts file over
# /system/etc/hosts in PID 1's mount namespace (one-shot, exits immediately; no resident loop).
if [ "${MAGICDNS_HOSTS:-1}" = "1" ] && [ "${ACCEPT_DNS:-false}" != "true" ]; then
  if [ -f "$MODDIR/magicdns-hosts.sh" ]; then
    sh "$MODDIR/magicdns-hosts.sh" "$BIN/tailscale" "$SOCK" boot </dev/null >>"$LOG_DIR/magicdns.log" 2>&1 &
    echo "$!" > "$RUN_DIR/magicdns.pid"
  fi
fi

# Start Taildrop auto-receiver loop (wait until BackendState is Running to avoid log spam before login)
if [ "${TAILDROP_ENABLED:-1}" = "1" ]; then
  (
    sleep 3
    while kill -0 "$TS_PID" 2>/dev/null; do
      if "$BIN/tailscale" --socket="$SOCK" status --json 2>/dev/null | grep -q '"BackendState":[[:space:]]*"Running"'; then
        mkdir -p "$TAILDROP_DIR" 2>/dev/null
        "$BIN/tailscale" --socket="$SOCK" file get --wait --loop "$TAILDROP_DIR" >>"$LOG_DIR/taildrop.log" 2>&1
      fi
      sleep 5
    done
  ) </dev/null >/dev/null 2>&1 &
  echo "$!" > "$RUN_DIR/taildrop.pid"
fi
