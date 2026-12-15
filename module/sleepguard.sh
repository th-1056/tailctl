#!/system/bin/sh
# Screen-off sleep for tailscaled (event driven, no polling, no notification, no app service).
#
# Why: the Linux tailscaled has no Android Doze awareness. Every short kernel suspend of the phone
# looks like "laptop lid reopened" to it ("monitor: time jump detected"), which triggers rebind,
# captive-portal probe and DERP/control reconnects, waking the cellular modem over and over.
#
# How: block on the Android event log (logcat -b events, tag power_screen_state), which only wakes
# this script when the screen really turns on or off. After the screen has been off for
# SLEEP_DELAY_SEC and no guard objects, tailscaled is frozen (cgroup v2 freezer, SIGSTOP fallback):
# zero CPU, zero timers, zero packets. Screen on thaws it; tailscaled sees one long time jump and
# rebinds by itself within a second or two.
#
# Guards (no freeze while true): wireless ADB listening, charging (SLEEP_SKIP_CHARGING=1),
# tailscale0 carrying traffic (file transfer, ssh, ...). The check is repeated every 60 s.
#
# Usage: sleepguard.sh start|stop|thaw|status|run
#   start  launch the watcher in the background (idempotent)     stop  kill watcher and thaw
#   thaw   only thaw                                             status print state
#   run    the watcher itself (foreground, used by start)
# Config (config.env): SLEEP_GUARD=1  SLEEP_DELAY_SEC=20  SLEEP_SKIP_CHARGING=1

MODE="${1:-status}"
DATA_DIR="/data/adb/tailscale"
RUN_DIR="$DATA_DIR/run"
LOG_DIR="$DATA_DIR/logs"
CONFIG_ENV="$DATA_DIR/config.env"
CG="/sys/fs/cgroup/tailscale"
FLAG="$RUN_DIR/frozen"
GUARD_PIDF="$RUN_DIR/sleepguard.pid"
TIMER_PIDF="$RUN_DIR/sleepguard.timer.pid"

[ -f "$CONFIG_ENV" ] && . "$CONFIG_ENV" 2>/dev/null
: "${SLEEP_GUARD:=1}"
: "${SLEEP_DELAY_SEC:=20}"
: "${SLEEP_SKIP_CHARGING:=1}"
: "${SLEEP_DRY_RUN:=0}"

mkdir -p "$RUN_DIR" "$LOG_DIR" 2>/dev/null

log() { echo "$(date '+%m-%d %H:%M:%S') sleepguard: $*"; }

ts_pid() {
  p="$(cat "$RUN_DIR/tailscaled.pid" 2>/dev/null)"
  [ -n "$p" ] && [ -d "/proc/$p" ] && echo "$p"
}

do_freeze() {
  pid="$(ts_pid)" || { log "no tailscaled to freeze"; return 1; }
  if [ "$SLEEP_DRY_RUN" = "1" ]; then log "DRY-RUN freeze pid=$pid"; return 0; fi
  td_pids="$(pgrep -f "tailscale --socket=$RUN_DIR/tailscaled.sock file get" 2>/dev/null)"
  mkdir -p "$CG" 2>/dev/null
  if [ -w "$CG/cgroup.freeze" ] && echo "$pid" > "$CG/cgroup.procs" 2>/dev/null; then
    for tp in $td_pids; do echo "$tp" > "$CG/cgroup.procs" 2>/dev/null; done
    if echo 1 > "$CG/cgroup.freeze" 2>/dev/null; then
      echo cgroup > "$FLAG"; log "frozen via cgroup pid=$pid"; return 0
    fi
  fi
  if kill -STOP "$pid" 2>/dev/null; then
    for tp in $td_pids; do kill -STOP "$tp" 2>/dev/null; done
    echo stop > "$FLAG"; log "frozen via SIGSTOP pid=$pid"; return 0
  fi
  return 1
}

do_thaw() {
  [ -w "$CG/cgroup.freeze" ] && echo 0 > "$CG/cgroup.freeze" 2>/dev/null
  pid="$(ts_pid)" && kill -CONT "$pid" 2>/dev/null
  for tp in $(pgrep -f "tailscale --socket=$RUN_DIR/tailscaled.sock file get" 2>/dev/null); do
    kill -CONT "$tp" 2>/dev/null
  done
  if [ -f "$FLAG" ]; then rm -f "$FLAG"; [ "$SLEEP_DRY_RUN" = "1" ] || log "thawed"; fi
}

# Prints a reason and returns 0 when freezing must be postponed.
blocked() {
  port="$(getprop service.adb.tcp.port 2>/dev/null)"
  case "$port" in ""|0|-1) ;; *) echo "wireless adb on :$port"; return 0 ;; esac
  if [ "$SLEEP_SKIP_CHARGING" = "1" ]; then
    st="$(cat /sys/class/power_supply/battery/status 2>/dev/null)"
    case "$st" in Charging) echo "charging"; return 0 ;; esac
  fi
  rx0="$(cat /sys/class/net/tailscale0/statistics/rx_bytes 2>/dev/null || echo 0)"
  tx0="$(cat /sys/class/net/tailscale0/statistics/tx_bytes 2>/dev/null || echo 0)"
  sleep 3
  rx1="$(cat /sys/class/net/tailscale0/statistics/rx_bytes 2>/dev/null || echo 0)"
  tx1="$(cat /sys/class/net/tailscale0/statistics/tx_bytes 2>/dev/null || echo 0)"
  d=$(( (rx1 - rx0) + (tx1 - tx0) ))
  [ "$d" -gt 150000 ] && { echo "tailscale0 busy (${d}B/3s)"; return 0; }
  return 1
}

cancel_timer() {
  tp="$(cat "$TIMER_PIDF" 2>/dev/null)"
  if [ -n "$tp" ]; then
    pkill -P "$tp" 2>/dev/null
    kill "$tp" 2>/dev/null
  fi
  rm -f "$TIMER_PIDF"
}

arm_timer() {
  cancel_timer
  (
    sleep "$SLEEP_DELAY_SEC"
    while :; do
      why="$(blocked)" || { do_freeze; break; }
      log "postponed: $why"
      sleep 60
    done
  ) </dev/null >>"$LOG_DIR/sleepguard.log" 2>&1 &
  echo "$!" > "$TIMER_PIDF"
}

screen_awake() {
  dumpsys power 2>/dev/null | grep -m1 "mWakefulness=" | grep -q "Awake"
}

kill_watcher() {
  gp="$(cat "$GUARD_PIDF" 2>/dev/null)"
  [ -n "$gp" ] && kill "$gp" 2>/dev/null
  pkill -f "logcat -b events -v brief -T" 2>/dev/null
  rm -f "$GUARD_PIDF"
}

case "$MODE" in
  start)
    [ "$SLEEP_GUARD" = "1" ] || { log "disabled (SLEEP_GUARD=0)"; exit 0; }
    gp="$(cat "$GUARD_PIDF" 2>/dev/null)"
    [ -n "$gp" ] && [ -d "/proc/$gp" ] && exit 0
    nohup sh "$0" run </dev/null >>"$LOG_DIR/sleepguard.log" 2>&1 &
    echo "$!" > "$GUARD_PIDF"
    ;;
  stop)
    cancel_timer
    kill_watcher
    do_thaw
    rmdir "$CG" 2>/dev/null
    ;;
  thaw)
    cancel_timer
    do_thaw
    ;;
  status)
    st="idle"; [ -f "$FLAG" ] && st="frozen($(cat "$FLAG"))"
    gp="$(cat "$GUARD_PIDF" 2>/dev/null)"
    w="stopped"; [ -n "$gp" ] && [ -d "/proc/$gp" ] && w="running"
    echo "watcher=$w state=$st"
    ;;
  run)
    log "watcher started (delay=${SLEEP_DELAY_SEC}s skipCharging=$SLEEP_SKIP_CHARGING dryRun=$SLEEP_DRY_RUN)"
    screen_awake || arm_timer
    SINCE="$(date '+%m-%d %H:%M:%S.000')"
    logcat -b events -v brief -T "$SINCE" power_screen_state:I '*:S' 2>/dev/null | while read -r line; do
      case "$line" in
        *power_screen_state*)
          v="${line#*\[}"; v="${v%%,*}"
          case "$v" in
            0) log "screen off"; arm_timer ;;
            1) log "screen on"; cancel_timer; do_thaw ;;
          esac
          ;;
      esac
    done
    log "watcher exited"
    ;;
esac
exit 0
