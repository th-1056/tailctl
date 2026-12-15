#!/system/bin/sh
MODDIR="${0%/*}"

# AUTOSTART_ON_BOOT=0 in /data/adb/tailscale/config.env keeps tailscaled off after boot;
# start it on demand from the TailCtl app or its Control Center tile.
CONFIG_ENV="/data/adb/tailscale/config.env"
AUTOSTART_ON_BOOT=1
if [ -f "$CONFIG_ENV" ]; then
  . "$CONFIG_ENV" 2>/dev/null || true
fi
if [ "${AUTOSTART_ON_BOOT:-1}" = "0" ]; then
  exit 0
fi

# Wait for Android boot completed
while [ "$(getprop sys.boot_completed)" != "1" ]; do
  sleep 2
done
sleep 5

"$MODDIR/start.sh" >/dev/null 2>&1 &
