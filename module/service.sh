#!/system/bin/sh
MODDIR="${0%/*}"

# Wait for Android boot completed
while [ "$(getprop sys.boot_completed)" != "1" ]; do
  sleep 2
done
sleep 5

"$MODDIR/start.sh" >/dev/null 2>&1 &
