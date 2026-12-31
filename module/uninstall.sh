#!/system/bin/sh
MODDIR=${0%/*}
# Best effort: remove our two current-limiting votes before Magisk removes us.
sh "$MODDIR/control.sh" restore || echo "Restore failed. Reboot or manually disable both limits."
