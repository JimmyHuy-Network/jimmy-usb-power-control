#!/system/bin/sh
MODDIR=${0%/*}
echo "USB Power Control: cycle to next mode"
sh "$MODDIR/control.sh" cycle || exit 1
echo "Normal -> Block IN -> Block OUT -> Data Only -> Normal"
