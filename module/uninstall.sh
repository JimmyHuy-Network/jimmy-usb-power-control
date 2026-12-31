#!/system/bin/sh
MODDIR=${0%/*}
sh "$MODDIR/control.sh" restore || {
    echo "USB cleanup incomplete. Check USB power or reboot."
    exit 1
}
