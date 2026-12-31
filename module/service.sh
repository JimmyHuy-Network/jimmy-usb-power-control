#!/system/bin/sh
MODDIR=${0%/*}
# Clear only our own stale lock from a previous boot; no USB writes by default.
rmdir "$MODDIR/state/lock" 2>/dev/null || :
[ "$(cat "$MODDIR/state/remember" 2>/dev/null)" = on ] || exit 0
# Wait for Android and the USB HAL, with a finite timeout.
i=0
while [ "$(getprop sys.boot_completed)" != 1 ] && [ "$i" -lt 120 ]; do
    sleep 2
    i=$((i+1))
done
[ "$(getprop sys.boot_completed)" = 1 ] || exit 0
sleep 3
sh "$MODDIR/control.sh" boot-restore > "$MODDIR/state/boot.log" 2>&1
