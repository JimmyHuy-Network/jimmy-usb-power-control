#!/system/bin/sh
# No power-role, charge-level, USB data, or temperature-protection changes.
# All arguments are fixed command names; no arbitrary sysfs writes.
umask 077
MODDIR=${0%/*}
STATE="$MODDIR/state"
PORT="/sys/class/typec/port0"
LOCK="$STATE/lock"

err() { printf '%s\n' "$*" >&2; return 1; }
valid_mode() { case "$1" in normal|block-in|block-out|data-only) return 0;; *) return 1;; esac; }
resolve_driver() {
    P=$(readlink -f "$PORT") || return 1
    P=${P%/*}; P=${P%/*}
    case "$P" in /sys/devices/*) ;; *) return 1;; esac
    for n in usb_limit_sink_current usb_limit_sink_enable usb_limit_source_enable; do
        [ -r "$P/$n" ] && [ -w "$P/$n" ] || return 1
    done
}
read_driver() {
    SI=$(cat "$P/usb_limit_sink_enable") || return 1
    SC=$(cat "$P/usb_limit_sink_current") || return 1
    SO=$(cat "$P/usb_limit_source_enable") || return 1
    case "$SI:$SO" in 0:0|0:1|1:0|1:1) ;; *) return 1;; esac
    case "$SC" in ''|*[!0-9]*) return 1;; esac
    case "$SI:$SO" in
        0:0) MODE=normal;;
        0:1) MODE=block-out;;
        1:0) [ "$SC" = 0 ] && MODE=block-in || MODE=custom;;
        1:1) [ "$SC" = 0 ] && MODE=data-only || MODE=custom;;
    esac
}
read_pref() {
    REMEMBER=$(cat "$STATE/remember" 2>/dev/null)
    [ "$REMEMBER" = on ] || REMEMBER=off
    SAVED=$(cat "$STATE/mode" 2>/dev/null)
    valid_mode "$SAVED" || SAVED=normal
}
write_pref() {
    [ ! -d "$STATE/$1" ] || return 1
    printf '%s\n' "$2" > "$STATE/.$1.$$" &&
        mv -f "$STATE/.$1.$$" "$STATE/$1"
}
show_status() {
    read_driver || { err "Cannot read driver"; return 1; }
    read_pref
    printf 'MODE=%s\nSINK_ENABLE=%s\nSINK_CURRENT_UA=%s\nSOURCE_ENABLE=%s\nREMEMBER=%s\nSAVED_MODE=%s\n' \
        "$MODE" "$SI" "$SC" "$SO" "$REMEMBER" "$SAVED"
}
write_node() {
    printf '%s\n' "$2" > "$P/$1" || return 1
    value=$(cat "$P/$1") || return 1
    [ "$value" = "$2" ]
}
# If a setting is already correct, do not cause an unnecessary renegotiation.
set_node() {
    value=$(cat "$P/$1") || return 1
    [ "$value" = "$2" ] || write_node "$1" "$2"
}
apply_driver() {
    target_si=$1; target_sc=$2; target_so=$3
    now_si=$(cat "$P/usb_limit_sink_enable") || return 1
    now_sc=$(cat "$P/usb_limit_sink_current") || return 1
    if [ "$target_si" = 0 ]; then
        set_node usb_limit_sink_enable 0 || return 1
        # When disabling a vote, leave configured current unchanged.
    else
        # MAX77759 latches the current when the enable vote is set.
        if [ "$now_si" = 1 ] && [ "$now_sc" != "$target_sc" ]; then
            write_node usb_limit_sink_enable 0 || return 1
        fi
        set_node usb_limit_sink_current "$target_sc" || return 1
        set_node usb_limit_sink_enable 1 || return 1
    fi
    set_node usb_limit_source_enable "$target_so"
}
rollback_driver() {
    # Restore the prior enable/current state, including dormant current value.
    if [ "$OLD_SI" = 0 ]; then
        set_node usb_limit_sink_enable 0 &&
        set_node usb_limit_sink_current "$OLD_SC" &&
        set_node usb_limit_source_enable "$OLD_SO"
    else
        apply_driver "$OLD_SI" "$OLD_SC" "$OLD_SO"
    fi
}
# Recovery is one-way. Never reapply a limit after a partial release.
release_limits() {
    failed=0
    set_node usb_limit_sink_enable 0 || failed=1
    set_node usb_limit_source_enable 0 || failed=1
    if ! read_driver || [ "$MODE" != normal ]; then failed=1; fi
    if ! write_pref mode normal; then
        failed=1
        err "Could not save Normal. Check boot settings before reboot." || :
        write_pref remember off || :
    fi
    if [ "$1" = restore ]; then
        write_pref remember off || failed=1
    fi
    show_status || failed=1
    if [ "$failed" != 0 ]; then
        err "Recovery incomplete. Check both USB flags and saved settings."
        return 1
    fi
    return 0
}
set_mode() {
    requested=$1
    valid_mode "$requested" || { err "Invalid mode"; return 1; }
    if [ "$requested" = normal ]; then
        release_limits normal
        return $?
    fi
    read_driver || return 1
    OLD_SI=$SI; OLD_SC=$SC; OLD_SO=$SO
    case "$requested" in
        normal) target_in=0; target_out=0;;
        block-in) target_in=1; target_out=0;;
        block-out) target_in=0; target_out=1;;
        data-only) target_in=1; target_out=1;;
    esac
    if ! apply_driver "$target_in" 0 "$target_out" || ! read_driver || [ "$MODE" != "$requested" ]; then
        rollback_driver || printf '%s\n' "WARNING: rollback incomplete; manually restore Normal." >&2
        err "Mode change failed or driver readback did not match"
        return 1
    fi
    if ! write_pref mode "$requested"; then
        rollback_driver || printf '%s\n' "WARNING: rollback incomplete; manually restore Normal." >&2
        err "Cannot save mode; reverted where possible"
        return 1
    fi
    show_status
}
take_lock() {
    mkdir -p "$STATE" || return 1
    chmod 700 "$STATE" || return 1
    # No background writer or polling loop. Serialize explicit requests.
    attempts=0
    while ! mkdir "$LOCK" 2>/dev/null; do
        attempts=$((attempts+1))
        [ "$attempts" -lt 10 ] || { err "Busy; reboot if a killed command left a lock."; return 1; }
        sleep 1
    done
    trap 'rmdir "$LOCK" 2>/dev/null || :' EXIT
    trap 'exit 130' INT TERM HUP
}
[ "$(id -u)" = 0 ] || { err "Magisk root required"; exit 1; }
cmd=${1:-status}
resolve_driver || { err "Compatible MAX77759 USB driver nodes not found"; exit 1; }
case "$cmd" in
    status) show_status; exit $?;;
    restore) ;; # emergency and uninstall paths can restore even while disabled
    *)
        [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] ||
            { err "Module disabled or scheduled for removal"; exit 1; };;
esac
take_lock || exit 1
case "$cmd" in
    set) [ "$#" = 2 ] && set_mode "$2" || exit 1;;
    cycle)
        read_driver || exit 1
        case "$MODE" in normal) next=block-in;; block-in) next=block-out;; block-out) next=data-only;; *) next=normal;; esac
        set_mode "$next" || exit 1;;
    remember)
        case "${2:-}" in
            on)
                read_driver && valid_mode "$MODE" ||
                    { err "Select a standard mode first"; exit 1; }
                write_pref mode "$MODE" && write_pref remember on || exit 1;;
            off) write_pref remember off || exit 1;;
            *) err "Usage: remember on|off"; exit 1;;
        esac
        show_status;;
    boot-restore)
        read_pref
        [ "$REMEMBER" = on ] || { printf 'Boot restore disabled; no USB writes.\n'; exit 0; }
        case "$SAVED" in
            normal) printf "Saved mode Normal; no USB writes at boot.\n"; exit 0;;
            block-in|data-only)
                level=$(cat /sys/class/power_supply/battery/capacity 2>/dev/null)
                case "$level" in ''|*[!0-9]*) level=0;; esac
                if [ "$level" -le 15 ]; then
                    printf 'Boot restore skipped: battery at or below 15%% or unknown.\n'
                    exit 0
                fi;;
        esac
        set_mode "$SAVED" || exit 1;;
    restore)
        release_limits restore || exit 1;;
    *) err "Usage: control.sh status|set MODE|cycle|remember on|off|restore"; exit 1;;
esac
