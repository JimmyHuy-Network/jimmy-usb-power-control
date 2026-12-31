#!/system/bin/sh
ui_print "- Jimmy USB Power Control 1.0.4"
[ "$BOOTMODE" = true ] || abort "! Install via Magisk app on the booted phone."
command -v flock >/dev/null || abort "! File locking (flock) required."
dev=$(getprop ro.product.device)
[ "$dev" = cheetah ] || ui_print "! Device name not cheetah; checking actual driver nodes."
p=$(readlink -f /sys/class/typec/port0)
p=${p%/*}; p=${p%/*}
case "$p" in /sys/devices/*) ;; *) abort "! Cannot resolve USB-C driver.";; esac
for f in usb_limit_sink_current usb_limit_sink_enable usb_limit_source_enable; do
    [ -r "$p/$f" ] && [ -w "$p/$f" ] || abort "! Missing writable driver node: $f"
done
set_perm "$MODPATH/control.sh" 0 0 0755
set_perm "$MODPATH/action.sh" 0 0 0755
set_perm "$MODPATH/service.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755
ui_print "- No USB writes during installation."
ui_print "- Reboot, then use Action to cycle modes."
ui_print "- USB limits apply only to the current cable session."
