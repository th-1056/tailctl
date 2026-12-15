package com.aiprojects.tailctl;

/**
 * Embedded POSIX shell scripts deployed on demand to /data/adb/tailscale/adb/.
 * Designed for broad Android 8-16 compatibility (Magisk / KernelSU / SukiSU / APatch)
 * with zero device-specific hardcoding.
 */
public final class WirelessAdbScripts {

    public static final int SCRIPT_VERSION = 4;
    public static final String BASE_DIR = "/data/adb/tailscale/adb";
    public static final String LEGACY_DIR = "/data/adb/tailscale-adb";
    public static final String VERSION_FILE = BASE_DIR + "/.version";
    public static final String CONFIG_FILE = BASE_DIR + "/config.env";
    public static final String COMMON_SH = BASE_DIR + "/common.sh";
    public static final String ENABLE_SH = BASE_DIR + "/enable.sh";
    public static final String DISABLE_SH = BASE_DIR + "/disable.sh";
    public static final String STATUS_SH = BASE_DIR + "/status.sh";
    public static final String LOG_FILE = BASE_DIR + "/action.log";

    public static final String DEFAULT_TAILNET_V4 = "100.64.0.0/10";
    public static final String DEFAULT_TAILNET_V6 = "fd7a:115c:a1e0::/48";

    public static final String COMMON_CONTENT =
            "#!/system/bin/sh\n" +
            "# Shared helpers for TailCtl on-demand Tailscale Wireless ADB\n" +
            "BASE_DIR='/data/adb/tailscale/adb'\n" +
            "CONF=\"$BASE_DIR/config.env\"\n" +
            "LOG_FILE=\"$BASE_DIR/action.log\"\n" +
            "TIMER_PID_FILE=\"$BASE_DIR/timer.pid\"\n" +
            "AUTO_OFF_FILE=\"$BASE_DIR/auto_off_at\"\n" +
            "\n" +
            "load_config() {\n" +
            "  ADB_PORT=25555\n" +
            "  TS_IFACE=tailscale0\n" +
            "  ALLOW_MODE=tailnet\n" +
            "  ALLOW_IPV4='100.64.0.0/10'\n" +
            "  ALLOW_IPV6='fd7a:115c:a1e0::/48'\n" +
            "  ALLOW_PEERS=''\n" +
            "  AUTO_OFF_MIN=120\n" +
            "  CHAIN_NAME=TS_ADB_IN\n" +
            "  [ -f \"$CONF\" ] && . \"$CONF\"\n" +
            "  ADB_PORT=\"${ADB_PORT:-25555}\"\n" +
            "  TS_IFACE=\"${TS_IFACE:-tailscale0}\"\n" +
            "  ALLOW_MODE=\"${ALLOW_MODE:-tailnet}\"\n" +
            "  AUTO_OFF_MIN=\"${AUTO_OFF_MIN:-120}\"\n" +
            "  CHAIN_NAME=\"${CHAIN_NAME:-TS_ADB_IN}\"\n" +
            "}\n" +
            "\n" +
            "log_msg() {\n" +
            "  mkdir -p \"$BASE_DIR\" 2>/dev/null || true\n" +
            "  printf '[%s] %s\\n' \"$(date '+%Y-%m-%d %H:%M:%S')\" \"$*\" >> \"$LOG_FILE\"\n" +
            "}\n" +
            "\n" +
            "find_cmd() {\n" +
            "  for c in \"/system/bin/$1\" \"/vendor/bin/$1\" \"/system/xbin/$1\" \"$1\"; do\n" +
            "    if [ -x \"$c\" ]; then\n" +
            "      echo \"$c\"\n" +
            "      return 0\n" +
            "    fi\n" +
            "    if command -v \"$c\" >/dev/null 2>&1; then\n" +
            "      command -v \"$c\"\n" +
            "      return 0\n" +
            "    fi\n" +
            "  done\n" +
            "  return 1\n" +
            "}\n" +
            "\n" +
            "detect_firewalls() {\n" +
            "  IPT4=\"$(find_cmd iptables || true)\"\n" +
            "  IPT6=\"$(find_cmd ip6tables || true)\"\n" +
            "  IPV6_OK=0\n" +
            "  if [ -n \"$IPT6\" ] && [ \"$(cat /proc/sys/net/ipv6/conf/all/disable_ipv6 2>/dev/null || echo 0)\" != \"1\" ]; then\n" +
            "    if \"$IPT6\" -w 5 -S INPUT >/dev/null 2>&1; then\n" +
            "      IPV6_OK=1\n" +
            "    fi\n" +
            "  fi\n" +
            "}\n" +
            "\n" +
            "get_ts_v4() {\n" +
            "  ip -4 addr show dev \"$TS_IFACE\" 2>/dev/null | awk '/inet /{print $2}' | cut -d/ -f1 | head -n 1 || true\n" +
            "}\n" +
            "\n" +
            "get_ts_v6() {\n" +
            "  ip -6 addr show dev \"$TS_IFACE\" scope global 2>/dev/null | awk '/inet6 /{print $2}' | cut -d/ -f1 | head -n 1 || true\n" +
            "}\n" +
            "\n" +
            "is_port_listening() {\n" +
            "  PORT_CHK=\"$1\"\n" +
            "  if command -v ss >/dev/null 2>&1; then\n" +
            "    if ss -tln 2>/dev/null | awk -v p=\":${PORT_CHK}\" '$4 ~ (p \"$\") {f=1} END {exit !f}'; then\n" +
            "      return 0\n" +
            "    fi\n" +
            "  fi\n" +
            "  if command -v netstat >/dev/null 2>&1; then\n" +
            "    if netstat -tln 2>/dev/null | awk -v p=\":${PORT_CHK}\" '$4 ~ (p \"$\") {f=1} END {exit !f}'; then\n" +
            "      return 0\n" +
            "    fi\n" +
            "  fi\n" +
            "  HEX_P=\"$(printf '%04X' \"$PORT_CHK\" 2>/dev/null || true)\"\n" +
            "  if [ -n \"$HEX_P\" ]; then\n" +
            "    for f in /proc/net/tcp /proc/net/tcp6; do\n" +
            "      [ -r \"$f\" ] || continue\n" +
            "      if awk -v hp=\":${HEX_P}\" 'NR>1 && $4==\"0A\" && toupper($2) ~ (hp \"$\") {f=1} END {exit !f}' \"$f\" 2>/dev/null; then\n" +
            "        return 0\n" +
            "      fi\n" +
            "    done\n" +
            "  fi\n" +
            "  return 1\n" +
            "}\n" +
            "\n" +
            "stop_auto_off_timer() {\n" +
            "  # SIGTERM is deferred by sh while its foreground sleep runs (up to 300 s), so kill -9 the timer\n" +
            "  # and its sleep child explicitly (with || true because disable.sh runs under set -e).\n" +
            "  if [ -f \"$TIMER_PID_FILE\" ]; then\n" +
            "    TPID=\"$(cat \"$TIMER_PID_FILE\" 2>/dev/null || true)\"\n" +
            "    if [ -n \"$TPID\" ]; then\n" +
            "      pkill -9 -P \"$TPID\" 2>/dev/null || true\n" +
            "      kill -9 \"$TPID\" 2>/dev/null || true\n" +
            "    fi\n" +
            "    rm -f \"$TIMER_PID_FILE\"\n" +
            "  fi\n" +
            "  for TP in $(pgrep -f 'TAILCTL_ADB_AUTO_OFF_TIMER' 2>/dev/null || true); do\n" +
            "    pkill -9 -P \"$TP\" 2>/dev/null || true\n" +
            "    kill -9 \"$TP\" 2>/dev/null || true\n" +
            "  done\n" +
            "  rm -f \"$AUTO_OFF_FILE\"\n" +
            "}\n" +
            "\n" +
            "cleanup_firewalls() {\n" +
            "  detect_firewalls\n" +
            "  for IPT in \"$IPT4\" \"$IPT6\"; do\n" +
            "    [ -n \"$IPT\" ] || continue\n" +
            "    while \"$IPT\" -w 5 -D INPUT -j \"$CHAIN_NAME\" 2>/dev/null; do :; done\n" +
            "    \"$IPT\" -w 5 -F \"$CHAIN_NAME\" 2>/dev/null || true\n" +
            "    \"$IPT\" -w 5 -X \"$CHAIN_NAME\" 2>/dev/null || true\n" +
            "  done\n" +
            "}\n" +
            "\n" +
            "json_escape() {\n" +
            "  printf '%s' \"$1\" | sed 's/\\\\/\\\\\\\\/g; s/\"/\\\\\"/g' | tr '\\r\\n' '  '\n" +
            "}\n";

    public static final String ENABLE_CONTENT =
            "#!/system/bin/sh\n" +
            "set -eu\n" +
            ". /data/adb/tailscale/adb/common.sh\n" +
            "load_config\n" +
            "detect_firewalls\n" +
            "\n" +
            "# 1. Validate port and prerequisites\n" +
            "case \"$ADB_PORT\" in\n" +
            "  ''|*[!0-9]*) echo \"ERROR: invalid ADB_PORT=$ADB_PORT\" >&2; exit 1 ;;\n" +
            "esac\n" +
            "if [ \"$ADB_PORT\" -lt 1024 ] || [ \"$ADB_PORT\" -gt 65535 ]; then\n" +
            "  echo \"ERROR: ADB_PORT must be 1024-65535\" >&2\n" +
            "  exit 1\n" +
            "fi\n" +
            "if [ -z \"$IPT4\" ]; then\n" +
            "  echo \"ERROR: iptables not found; refusing to expose ADB port\" >&2\n" +
            "  log_msg \"[enable] aborted: iptables missing\"\n" +
            "  exit 2\n" +
            "fi\n" +
            "TS_V4=\"$(get_ts_v4)\"\n" +
            "if [ -z \"$TS_V4\" ]; then\n" +
            "  echo \"ERROR: interface $TS_IFACE is not ready; start Tailscale first\" >&2\n" +
            "  log_msg \"[enable] aborted: $TS_IFACE not ready\"\n" +
            "  exit 2\n" +
            "fi\n" +
            "\n" +
            "# 2. Arm firewall FIRST (only allow whitelisted CIDRs on tailscale0; DROP everything else)\n" +
            "apply_fw_chain() {\n" +
            "  IPT=\"$1\"\n" +
            "  SRC_LIST=\"$(printf '%s' \"$2\" | tr ',' ' ')\"\n" +
            "  while \"$IPT\" -w 5 -D INPUT -j \"$CHAIN_NAME\" 2>/dev/null; do :; done\n" +
            "  \"$IPT\" -w 5 -F \"$CHAIN_NAME\" 2>/dev/null || true\n" +
            "  \"$IPT\" -w 5 -X \"$CHAIN_NAME\" 2>/dev/null || true\n" +
            "  \"$IPT\" -w 5 -N \"$CHAIN_NAME\"\n" +
            "  for src in $SRC_LIST; do\n" +
            "    [ -n \"$src\" ] || continue\n" +
            "    \"$IPT\" -w 5 -A \"$CHAIN_NAME\" -i \"$TS_IFACE\" -s \"$src\" -p tcp --dport \"$ADB_PORT\" -j ACCEPT\n" +
            "  done\n" +
            "  \"$IPT\" -w 5 -A \"$CHAIN_NAME\" -p tcp --dport \"$ADB_PORT\" -j DROP\n" +
            "  \"$IPT\" -w 5 -A \"$CHAIN_NAME\" -j RETURN\n" +
            "  \"$IPT\" -w 5 -I INPUT 1 -j \"$CHAIN_NAME\"\n" +
            "  \"$IPT\" -w 5 -C INPUT -j \"$CHAIN_NAME\" 2>/dev/null\n" +
            "}\n" +
            "\n" +
            "apply_fw_chain \"$IPT4\" \"$ALLOW_IPV4\"\n" +
            "if [ \"$IPV6_OK\" = \"1\" ]; then\n" +
            "  apply_fw_chain \"$IPT6\" \"$ALLOW_IPV6\"\n" +
            "fi\n" +
            "log_msg \"[enable] firewall armed port=$ADB_PORT mode=$ALLOW_MODE v4=[$ALLOW_IPV4] v6=[$ALLOW_IPV6] ipv6_ok=$IPV6_OK\"\n" +
            "\n" +
            "# 3. Schedule optional wall-clock auto-off timer (survives app kill & Doze drift)\n" +
            "stop_auto_off_timer\n" +
            "RUNNER=''\n" +
            "command -v setsid >/dev/null 2>&1 && RUNNER='setsid'\n" +
            "case \"$AUTO_OFF_MIN\" in\n" +
            "  ''|*[!0-9]*) AUTO_OFF_MIN=0 ;;\n" +
            "esac\n" +
            "if [ \"$AUTO_OFF_MIN\" -gt 0 ]; then\n" +
            "  NOW_SEC=\"$(date +%s)\"\n" +
            "  DEADLINE=\"$((NOW_SEC + AUTO_OFF_MIN * 60))\"\n" +
            "  echo \"$DEADLINE\" > \"$AUTO_OFF_FILE\"\n" +
            "  $RUNNER /system/bin/sh -c '\n" +
            "    # TAILCTL_ADB_AUTO_OFF_TIMER\n" +
            "    trap \"\" HUP\n" +
            "    DEADLINE=\"$1\"\n" +
            "    while true; do\n" +
            "      NOW=\"$(date +%s)\"\n" +
            "      REM=\"$((DEADLINE - NOW))\"\n" +
            "      if [ \"$REM\" -le 0 ]; then\n" +
            "        /data/adb/tailscale/adb/disable.sh >/dev/null 2>&1 || true\n" +
            "        exit 0\n" +
            "      fi\n" +
            "      STEP=\"$REM\"\n" +
            "      [ \"$STEP\" -gt 300 ] && STEP=300\n" +
            "      sleep \"$STEP\"\n" +
            "    done\n" +
            "  ' _ \"$DEADLINE\" </dev/null >/dev/null 2>&1 &\n" +
            "  echo \"$!\" > \"$TIMER_PID_FILE\"\n" +
            "  log_msg \"[enable] auto-off armed for ${AUTO_OFF_MIN}m (deadline=$DEADLINE)\"\n" +
            "fi\n" +
            "\n" +
            "# 4. Hot-reload firewall without dropping active ADB session if already on target port\n" +
            "CUR_PROP=\"$(getprop service.adb.tcp.port 2>/dev/null || true)\"\n" +
            "if [ \"$CUR_PROP\" = \"$ADB_PORT\" ] && is_port_listening \"$ADB_PORT\" && [ \"${2:-}\" != \"--force-restart\" ]; then\n" +
            "  log_msg \"[enable] already listening on $ADB_PORT (rules/timer refreshed)\"\n" +
            "  echo \"OK: refreshed on ${TS_V4}:${ADB_PORT}\"\n" +
            "  exit 0\n" +
            "fi\n" +
            "\n" +
            "$RUNNER /system/bin/sh -c '\n" +
            "  trap \"\" HUP\n" +
            "  sleep 0.2\n" +
            "  setprop service.adb.tcp.port \"$1\"\n" +
            "  stop adbd\n" +
            "  sleep 0.5\n" +
            "  start adbd\n" +
            "' _ \"$ADB_PORT\" </dev/null >/dev/null 2>&1 &\n" +
            "\n" +
            "if [ \"${1:-}\" = \"--wait\" ]; then\n" +
            "  i=0\n" +
            "  while [ \"$i\" -lt 24 ]; do\n" +
            "    if is_port_listening \"$ADB_PORT\"; then\n" +
            "      log_msg \"[enable] adbd listening confirmed on $ADB_PORT\"\n" +
            "      echo \"OK: enabled on ${TS_V4}:${ADB_PORT}\"\n" +
            "      exit 0\n" +
            "    fi\n" +
            "    sleep 0.25\n" +
            "    i=$((i + 1))\n" +
            "  done\n" +
            "  echo \"ERROR: adbd did not bind port $ADB_PORT in time\" >&2\n" +
            "  log_msg \"[enable] timeout waiting for adbd on $ADB_PORT\"\n" +
            "  exit 4\n" +
            "fi\n" +
            "\n" +
            "log_msg \"[enable] adbd restart scheduled for port=$ADB_PORT\"\n" +
            "echo \"OK: enabling on ${TS_V4}:${ADB_PORT}\"\n";

    public static final String DISABLE_CONTENT =
            "#!/system/bin/sh\n" +
            "set -eu\n" +
            ". /data/adb/tailscale/adb/common.sh\n" +
            "load_config\n" +
            "detect_firewalls\n" +
            "stop_auto_off_timer\n" +
            "\n" +
            "CUR_PROP=\"$(getprop service.adb.tcp.port 2>/dev/null || true)\"\n" +
            "if ! is_port_listening \"$ADB_PORT\" && { [ -z \"$CUR_PROP\" ] || [ \"$CUR_PROP\" = \"-1\" ] || [ \"$CUR_PROP\" = \"0\" ]; }; then\n" +
            "  cleanup_firewalls\n" +
            "  echo 'OK: already disabled'\n" +
            "  exit 0\n" +
            "fi\n" +
            "\n" +
            "RUNNER=''\n" +
            "command -v setsid >/dev/null 2>&1 && RUNNER='setsid'\n" +
            "\n" +
            "$RUNNER /system/bin/sh -c '\n" +
            "  trap \"\" HUP\n" +
            "  . /data/adb/tailscale/adb/common.sh\n" +
            "  load_config\n" +
            "  sleep 0.2\n" +
            "  setprop service.adb.tcp.port -1\n" +
            "  stop adbd\n" +
            "  sleep 0.5\n" +
            "  start adbd\n" +
            "  i=0\n" +
            "  while [ \"$i\" -lt 16 ]; do\n" +
            "    if ! is_port_listening \"$1\"; then\n" +
            "      break\n" +
            "    fi\n" +
            "    sleep 0.2\n" +
            "    i=$((i + 1))\n" +
            "  done\n" +
            "  cleanup_firewalls\n" +
            "  log_msg \"[disable] adbd tcp disabled and firewall cleaned\"\n" +
            "' _ \"$ADB_PORT\" </dev/null >/dev/null 2>&1 &\n" +
            "\n" +
            "if [ \"${1:-}\" = \"--wait\" ]; then\n" +
            "  i=0\n" +
            "  while [ \"$i\" -lt 25 ]; do\n" +
            "    FW_STILL=0\n" +
            "    [ -n \"$IPT4\" ] && \"$IPT4\" -w 5 -C INPUT -j \"$CHAIN_NAME\" 2>/dev/null && FW_STILL=1\n" +
            "    if ! is_port_listening \"$ADB_PORT\" && [ \"$FW_STILL\" = \"0\" ]; then\n" +
            "      echo 'OK: disabled and cleaned'\n" +
            "      exit 0\n" +
            "    fi\n" +
            "    sleep 0.25\n" +
            "    i=$((i + 1))\n" +
            "  done\n" +
            "  cleanup_firewalls\n" +
            "  echo 'OK: disabled (fallback cleanup)'\n" +
            "  exit 0\n" +
            "fi\n" +
            "\n" +
            "log_msg '[disable] disable scheduled'\n" +
            "echo \"OK: disabling port $ADB_PORT\"\n";

    public static final String STATUS_CONTENT =
            "#!/system/bin/sh\n" +
            "set -eu\n" +
            ". /data/adb/tailscale/adb/common.sh\n" +
            "load_config\n" +
            "detect_firewalls\n" +
            "\n" +
            "TS_V4=\"$(get_ts_v4)\"\n" +
            "TS_V6=\"$(get_ts_v6)\"\n" +
            "PROP_PORT=\"$(getprop service.adb.tcp.port 2>/dev/null || true)\"\n" +
            "ADBD_STATE=\"$(getprop init.svc.adbd 2>/dev/null || true)\"\n" +
            "\n" +
            "LISTENING=false\n" +
            "if is_port_listening \"$ADB_PORT\"; then LISTENING=true; fi\n" +
            "\n" +
            "FW_V4=false\n" +
            "if [ -n \"$IPT4\" ] && \"$IPT4\" -w 5 -C INPUT -j \"$CHAIN_NAME\" 2>/dev/null; then FW_V4=true; fi\n" +
            "\n" +
            "FW_V6=false\n" +
            "FW_V6_STATE='off'\n" +
            "if [ \"$IPV6_OK\" != \"1\" ]; then\n" +
            "  FW_V6_STATE='na'\n" +
            "elif \"$IPT6\" -w 5 -C INPUT -j \"$CHAIN_NAME\" 2>/dev/null; then\n" +
            "  FW_V6=true\n" +
            "  FW_V6_STATE='on'\n" +
            "fi\n" +
            "\n" +
            "ENABLED=false\n" +
            "if [ \"$LISTENING\" = \"true\" ] && [ \"$FW_V4\" = \"true\" ] && { [ \"$FW_V6\" = \"true\" ] || [ \"$FW_V6_STATE\" = \"na\" ]; }; then\n" +
            "  ENABLED=true\n" +
            "fi\n" +
            "\n" +
            "AUTO_OFF_AT=0\n" +
            "REMAINING_SEC=0\n" +
            "if [ \"$ENABLED\" = \"true\" ] && [ -f \"$AUTO_OFF_FILE\" ]; then\n" +
            "  AUTO_OFF_AT=\"$(cat \"$AUTO_OFF_FILE\" 2>/dev/null | tr -dc '0-9' || echo 0)\"\n" +
            "  [ -n \"$AUTO_OFF_AT\" ] || AUTO_OFF_AT=0\n" +
            "  NOW_SEC=\"$(date +%s)\"\n" +
            "  if [ \"$AUTO_OFF_AT\" -gt \"$NOW_SEC\" ]; then\n" +
            "    REMAINING_SEC=\"$((AUTO_OFF_AT - NOW_SEC))\"\n" +
            "  fi\n" +
            "fi\n" +
            "\n" +
            "ADB_KEYS_COUNT=0\n" +
            "if [ -f /data/misc/adb/adb_keys ]; then\n" +
            "  ADB_KEYS_COUNT=\"$(awk 'NF>0 {c++} END {print c+0}' /data/misc/adb/adb_keys 2>/dev/null || echo 0)\"\n" +
            "fi\n" +
            "\n" +
            "if [ \"${1:-}\" = \"--json\" ]; then\n" +
            "  printf '{\"enabled\":%s,\"port\":%s,\"prop_port\":\"%s\",\"listening\":%s,\"adbd\":\"%s\",\"tailscale_v4\":\"%s\",\"tailscale_v6\":\"%s\",\"fw_v4\":%s,\"fw_v6\":%s,\"fw_v6_state\":\"%s\",\"allow_mode\":\"%s\",\"allow_v4\":\"%s\",\"allow_v6\":\"%s\",\"allow_peers\":\"%s\",\"auto_off_min\":%s,\"auto_off_at\":%s,\"remaining_sec\":%s,\"adb_keys_count\":%s}\\n' \\\n" +
            "    \"$ENABLED\" \"$ADB_PORT\" \"$(json_escape \"$PROP_PORT\")\" \"$LISTENING\" \"$(json_escape \"$ADBD_STATE\")\" \\\n" +
            "    \"$(json_escape \"$TS_V4\")\" \"$(json_escape \"$TS_V6\")\" \"$FW_V4\" \"$FW_V6\" \"$FW_V6_STATE\" \\\n" +
            "    \"$(json_escape \"$ALLOW_MODE\")\" \"$(json_escape \"$ALLOW_IPV4\")\" \"$(json_escape \"$ALLOW_IPV6\")\" \"$(json_escape \"$ALLOW_PEERS\")\" \\\n" +
            "    \"${AUTO_OFF_MIN:-0}\" \"$AUTO_OFF_AT\" \"$REMAINING_SEC\" \"$ADB_KEYS_COUNT\"\n" +
            "  exit 0\n" +
            "fi\n" +
            "\n" +
            "echo \"enabled:        $ENABLED\"\n" +
            "echo \"adbd:           $ADBD_STATE (prop=$PROP_PORT)\"\n" +
            "echo \"port:           $ADB_PORT (listening=$LISTENING)\"\n" +
            "echo \"tailscale_v4:   ${TS_V4:-<down>}\"\n" +
            "echo \"tailscale_v6:   ${TS_V6:-<down>}\"\n" +
            "echo \"firewall:       v4=$FW_V4 v6=$FW_V6_STATE (chain=$CHAIN_NAME)\"\n" +
            "echo \"allow_mode:     $ALLOW_MODE\"\n" +
            "echo \"whitelist_v4:   ${ALLOW_IPV4:-<none>}\"\n" +
            "echo \"whitelist_v6:   ${ALLOW_IPV6:-<none>}\"\n" +
            "echo \"auto_off_min:   ${AUTO_OFF_MIN:-0} (remaining=${REMAINING_SEC}s)\"\n" +
            "echo \"adb_keys_count: $ADB_KEYS_COUNT\"\n" +
            "if [ \"$FW_V4\" = \"true\" ] && [ -n \"$IPT4\" ]; then\n" +
            "  echo \"--- iptables $CHAIN_NAME ---\"\n" +
            "  \"$IPT4\" -w 5 -L \"$CHAIN_NAME\" -vn 2>/dev/null || true\n" +
            "fi\n" +
            "if [ \"$FW_V6\" = \"true\" ] && [ -n \"$IPT6\" ]; then\n" +
            "  echo \"--- ip6tables $CHAIN_NAME ---\"\n" +
            "  \"$IPT6\" -w 5 -L \"$CHAIN_NAME\" -vn 2>/dev/null || true\n" +
            "fi\n";
}
