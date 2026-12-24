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
# Policy routing: tailscaled's own packets (fwmark 0x80000) jump from pref 5200 to this pref.
# 16000 skips proxy VPNs at pref 13000 and avoids Android 17+ where pref 10000 was removed.
# If the configured pref does not exist in `ip rule`, start.sh auto-falls back to a valid pref.
POLICY_GOTO_PREF=16000
# 1 = do not upload tailscaled logs to Tailscale (also disables log based support)
TS_NO_LOGS=1
# 1 = freeze tailscaled while the screen is off (see sleepguard.sh)
SLEEP_GUARD=1

mkdir -p "$DATA_DIR/cache" "$RUN_DIR" "$LOG_DIR"

if [ -f "$CONFIG_ENV" ]; then
  . "$CONFIG_ENV" 2>/dev/null || true
fi

mkdir -p "$TAILDROP_DIR" 2>/dev/null || true

# Stop existing instances cleanly first (also thaws a frozen tailscaled)
"$MODDIR/stop.sh" >/dev/null 2>&1

# Keep the daemon log small: rotate once it grows past 2 MB.
if [ -f "$LOG_DIR/tailscaled.log" ] && [ "$(wc -c < "$LOG_DIR/tailscaled.log")" -gt 2097152 ]; then
  mv -f "$LOG_DIR/tailscaled.log" "$LOG_DIR/tailscaled.log.1"
fi
if [ -f "$LOG_DIR/taildrop.log" ] && [ "$(wc -c < "$LOG_DIR/taildrop.log")" -gt 262144 ]; then
  : > "$LOG_DIR/taildrop.log"
fi

export HOME="$DATA_DIR"
export XDG_CACHE_HOME="$DATA_DIR/cache"
if [ -d /apex/com.android.conscrypt/cacerts ]; then
  export SSL_CERT_DIR="/apex/com.android.conscrypt/cacerts"
elif [ -d /system/etc/security/cacerts ]; then
  export SSL_CERT_DIR="/system/etc/security/cacerts"
fi

# Android policy routing fix:
# Linux tailscaled installs pref 5210(main)/5230(default)/5250(unreachable) for fwmark 0x80000.
# On Android, main/default tables lack default routes; jumping from pref 5200 to POLICY_GOTO_PREF
# delegates tailscaled's own outbound traffic to Android's routing rules while keeping tailscaled's
# 5270(lookup 52) rule intact above VpnService(13000) for 100.64.0.0/10.
# Android 17+ removed pref 10000 (causing `goto 10000 [unresolved]` -> 5250 unreachable), so we
# validate that the target pref exists in `ip rule` and fall back to the first valid pref.
resolve_goto_pref() {
  _cmd="$1"
  _want="$2"
  _rules="$($_cmd rule show 2>/dev/null)"
  if printf '%s\n' "$_rules" | grep -q "^${_want}:"; then
    echo "$_want"
    return
  fi
  for _cand in 16000 11000 10500 10000; do
    if printf '%s\n' "$_rules" | grep -q "^${_cand}:"; then
      echo "$_cand"
      return
    fi
  done
  echo "$_want"
}

GOTO_V4="$(resolve_goto_pref ip "${POLICY_GOTO_PREF:-16000}")"
GOTO_V6="$(resolve_goto_pref "ip -6" "${POLICY_GOTO_PREF:-16000}")"
while ip rule del pref 5200 2>/dev/null; do :; done
ip rule add pref 5200 fwmark 0x80000/0xff0000 goto "$GOTO_V4"
while ip -6 rule del pref 5200 2>/dev/null; do :; done
ip -6 rule add pref 5200 fwmark 0x80000/0xff0000 goto "$GOTO_V6"

# Start tailscaled with kernel TUN
LOG_ARG=""
if [ "${TS_NO_LOGS:-1}" = "1" ]; then
  LOG_ARG="--no-logs-no-support"
fi
nohup "$BIN/tailscaled" \
  --tun=tailscale0 \
  --statedir="$DATA_DIR" \
  --state="$DATA_DIR/tailscaled.state" \
  --socket="$SOCK" \
  --port="${PORT:-41641}" \
  $LOG_ARG \
  </dev/null >>"$LOG_DIR/tailscaled.log" 2>&1 &
TS_PID=$!
echo "$TS_PID" > "$RUN_DIR/tailscaled.pid"

# Wait for unix socket
i=0
while [ ! -S "$SOCK" ] && [ "$i" -lt 30 ]; do
  sleep 0.5
  i=$((i + 1))
done

# Bring interface up (avoid Android's default uname 'localhost' when HOSTNAME is empty)
if [ -z "$HOSTNAME" ]; then
  _raw_host="$(getprop ro.product.marketname 2>/dev/null)"
  [ -z "$_raw_host" ] && _raw_host="$(getprop ro.product.model 2>/dev/null)"
  [ -z "$_raw_host" ] && _raw_host="$(getprop ro.product.device 2>/dev/null)"
  _auto_host="$(printf '%s' "$_raw_host" | tr '[:upper:]' '[:lower:]' | sed 's/[^a-z0-9-]/-/g; s/--*/-/g; s/^-//; s/-$//' | cut -c1-32)"
  if [ -n "$_auto_host" ] && [ "$_auto_host" != "localhost" ]; then
    HOSTNAME="$_auto_host"
  fi
fi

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

# Screen-off sleep: event driven watcher that freezes tailscaled while the screen is off.
if [ "${SLEEP_GUARD:-1}" = "1" ] && [ -f "$MODDIR/sleepguard.sh" ]; then
  sh "$MODDIR/sleepguard.sh" start </dev/null >/dev/null 2>&1
fi

# Start Taildrop auto-receiver loop (wait until BackendState is Running to avoid log spam before login)
if [ "${TAILDROP_ENABLED:-1}" = "1" ]; then
  (
    sleep 3
    while kill -0 "$TS_PID" 2>/dev/null; do
      if "$BIN/tailscale" --socket="$SOCK" status --json 2>/dev/null | grep -q '"BackendState":[[:space:]]*"Running"'; then
        mkdir -p "$TAILDROP_DIR" 2>/dev/null
        if [ -d "$TAILDROP_DIR" ]; then
          if "$BIN/tailscale" --socket="$SOCK" file get --wait --conflict=rename "$TAILDROP_DIR" >>"$LOG_DIR/taildrop.log" 2>&1; then
            # Trigger Android MediaStore scan right after files land (zero extra resident polling)
            SCAN_PATH="$TAILDROP_DIR"
            case "$SCAN_PATH" in
              /sdcard/*) SCAN_PATH="/storage/emulated/0/${SCAN_PATH#/sdcard/}" ;;
              /sdcard)   SCAN_PATH="/storage/emulated/0" ;;
            esac
            if command -v content >/dev/null 2>&1; then
              content call --uri content://media --method scan_file --arg "$SCAN_PATH" >/dev/null 2>&1 || true
            else
              am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file://$SCAN_PATH" >/dev/null 2>&1 || true
            fi
            continue
          fi
        else
          # /sdcard not mounted yet (before first unlock after boot): wait quietly
          sleep 25
        fi
      fi
      sleep 5
    done
  ) </dev/null >/dev/null 2>&1 &
  echo "$!" > "$RUN_DIR/taildrop.pid"
fi
