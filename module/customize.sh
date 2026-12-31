#!/system/bin/sh
ui_print "- Jimmy USB Power Control 1.0.2"
[ "$BOOTMODE" = true ] || abort "! Install via Magisk app on the booted phone."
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
ui_print "- Boot restore is OFF by default."

# Preserve only valid saved preferences from the installed module.
old=/data/adb/modules/jimmy_usb_power_control/state
if [ -d "$old" ] && [ ! -L "$old" ] && [ -f "$old/mode" ] && [ ! -L "$old/mode" ]; then
    saved=$(cat "$old/mode")
    case "$saved" in
        normal|block-in|block-out|data-only)
            opt=off
            if [ -f "$old/remember" ] && [ ! -L "$old/remember" ] && [ "$(cat "$old/remember")" = on ]; then
                opt=on
            fi
            mkdir -p "$MODPATH/state" &&
                printf '%s\n' "$saved" > "$MODPATH/state/mode" &&
                printf '%s\n' "$opt" > "$MODPATH/state/remember" ||
                abort "! Cannot migrate USB settings"
            set_perm_recursive "$MODPATH/state" 0 0 0700 0600
            ;;
    esac
fi
