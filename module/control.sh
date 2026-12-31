#!/system/bin/sh
# Only explicit user actions may enable a limit. The monitor can only release.
umask 077
MODDIR=${0%/*}
STATE="$MODDIR/state"
PORT="/sys/class/typec/port0"
cmd=${1:-status}

err() { echo "$*" >&2; return 1; }
partner() { stat -L -c '%d:%i' "${PORT}-partner" 2>/dev/null; }
battery_safe() {
    level=
    read -r level 2>/dev/null < /sys/class/power_supply/battery/capacity || return 1
    case "$level" in ''|*[!0-9]*) return 1;; esac
    [ "$level" -gt 15 ] && [ "$level" -le 100 ]
}
resolve_driver() {
    P=$(readlink -f "$PORT") || return 1
    P=${P%/*}; P=${P%/*}
    case "$P" in /sys/devices/*) return 0;; *) P=; return 1;; esac
}
# Keep independent readings for best-effort cleanup if one node disappears.
read_driver() {
    MODE=unknown
    SI=?; SO=?; SC=?
    [ -n "$P" ] || return 1
    read -r SI 2>/dev/null < "$P/usb_limit_sink_enable" || SI=?
    read -r SC 2>/dev/null < "$P/usb_limit_sink_current" || SC=?
    read -r SO 2>/dev/null < "$P/usb_limit_source_enable" || SO=?
    case "$SC" in ''|*[!0-9]*) return 1;; esac
    case "$SI:$SO" in
        0:0) MODE=normal;;
        0:1) MODE=block-out;;
        1:0) [ "$SC" = 0 ] && MODE=block-in || MODE=custom;;
        1:1) [ "$SC" = 0 ] && MODE=data-only || MODE=custom;;
        *) return 1;;
    esac
}
label() {
    case "$MODE" in
        normal) LABEL=Normal;;
        block-in) LABEL='Block IN';;
        block-out) LABEL='Block OUT';;
        data-only) LABEL='Data Only';;
        custom) LABEL='Android changed';;
        *) LABEL=Unknown;;
    esac
}
report() {
    label
    printf 'USB=%s\nMODE=%s\nSINK_ENABLE=%s\nSINK_CURRENT_UA=%s\nSOURCE_ENABLE=%s\nSAVED_MODE=%s\n' \
        "$LABEL" "$MODE" "$SI" "$SC" "$SO" "$SAVED"
}
# Magisk reads the card into memory when it builds its module list.
# Compare the actual file, even if a failed publish left MODE unchanged.
card_current() {
    label
    prop="$MODDIR/module.prop"
    line="description=USB snapshot: $LABEL | Action shows before and after. Reopen Magisk to refresh."
    while IFS= read -r entry; do
        case "$entry" in description=*) [ "$entry" = "$line" ]; return $?;; esac
    done < "$prop"
    return 1
}
publish() {
    card_current && return 0
    tmp="$MODDIR/.module.prop.$$"
    sed "s/^description=.*/$line/" "$prop" > "$tmp" &&
        grep -Fqx "$line" "$tmp" && chmod 0644 "$tmp" &&
        mv -f "$tmp" "$prop" && card_current && return 0
    rm -f "$tmp"
    err "Card update failed. Use the USB readback below or run control.sh status."
}
# The journal records flags that may need clearing, never desired boot state.
# 'pending' survives an interrupted command or a partially successful reset.
session() {
    SAVED=normal
    OWNER_BOOT=; OWNER_PARTNER=; OWN=0; PHASE=idle
    [ -f "$STATE/session" ] || return 0
    read -r OWNER_BOOT OWNER_PARTNER OWN PHASE < "$STATE/session" || return 1
    if [ "$OWNER_BOOT" != "$BOOT_ID" ]; then
        OWN=0
        return 0
    fi
    # OWN is a bit mask: 1 = sink, 2 = source.
    case "$OWN:$PHASE" in
        1:active) SAVED=block-in;;
        2:active) SAVED=block-out;;
        3:active) SAVED=data-only;;
        1:pending|2:pending|3:pending) ;;
        *) return 1;;
    esac
}
save() {
    if [ "$1" = 0 ]; then
        rm -f "$STATE/session"
        return $?
    fi
    printf '%s %s %s %s\n' "$BOOT_ID" "$OWNER_PARTNER" "$1" "$2" > "$STATE/.session.$$" &&
        mv -f "$STATE/.session.$$" "$STATE/session"
}
# A changed sink current or a newly enabled opposite direction signals
# external control. Never reapply limits removed by Android.
remaining() {
    LEFT=$OWN
    case "$SI:$SC" in
        0:*) LEFT=$((LEFT & 2));;
        1:0) [ $((OWN & 1)) != 0 ] || LEFT=0;;
        1:*) [ "$MODE" = unknown ] || LEFT=0;;
    esac
    case "$SO" in
        0) LEFT=$((LEFT & 1));;
        1) [ $((OWN & 2)) != 0 ] || LEFT=0;;
    esac
    [ "$MODE" != custom ] || LEFT=0
}
native_limit() {
    # Android 17 UsbService logs its result. Only driver readback confirms it.
    dumpsys -t 4 usb limit-power-transfer port0 "$1" >/dev/null 2>&1
}
write_node() {
    [ -f "$P/$1" ] && printf '%s\n' "$2" > "$P/$1"
}
release_limits() {
    read_driver || :
    remaining
    [ "$LEFT" != 0 ] || { save 0; return $?; }
    OWN=$LEFT
    save "$OWN" pending || echo "Cannot journal cleanup" >&2
    read_driver || :
    remaining
    OWN=$LEFT
    if [ "$OWN" = 3 ] && [ "$MODE" = data-only ]; then
        native_limit false || :
    fi
    # A failed HAL reset may have cleared just one direction. Only release
    # still-owned flags, checking the driver again between writes.
    read_driver || :
    remaining
    OWN=$LEFT
    if [ $((OWN & 1)) != 0 ] && [ "$SI:$SC" = 1:0 ]; then
        write_node usb_limit_sink_enable 0 || :
    fi
    read_driver || :
    remaining
    OWN=$LEFT
    if [ $((OWN & 2)) != 0 ] && [ "$SO" = 1 ]; then
        write_node usb_limit_source_enable 0 || :
    fi
    read_driver || :
    remaining
    save "$LEFT" pending || return 1
    [ "$LEFT" = 0 ] || err "USB cleanup incomplete. Check USB power or reboot."
}
reconcile() {
    session || { err "Unreadable session"; return 1; }
    if [ "$OWN" = 0 ]; then
        [ ! -f "$STATE/session" ] || save 0
        return $?
    fi
    read_driver || :
    remaining
    if [ "$LEFT" != "$OWN" ]; then
        save "$LEFT" "$PHASE" || echo "Cannot update session" >&2
        OWN=$LEFT
    fi
    [ "$OWN" != 0 ] || return 0
    if [ "$PHASE" = pending ] || [ "$cmd" = restore ] ||
       [ -e "$MODDIR/remove" ] || [ -e "$MODDIR/disable" ] ||
       [ "$MODE" = unknown ] || [ "$(partner)" != "$OWNER_PARTNER" ] ||
       { [ $((OWN & 1)) != 0 ] && ! battery_safe; }; then
        release_limits
    fi
}
ready() {
    [ ! -e "$MODDIR/remove" ] && [ ! -e "$MODDIR/disable" ] &&
        [ "$(partner)" = "$OWNER_PARTNER" ] && [ -n "$OWNER_PARTNER" ] &&
        read -r boot pid 2>/dev/null < "$STATE/monitor" &&
        [ "$boot" = "$BOOT_ID" ] && kill -0 "$pid" 2>/dev/null
}
# Safety checks are repeated across the wait and before each direct write.
# Never resume a prior cable's request or retry a flag we saw Android clear.
check_request() {
    ready || { err "USB session changed during Data Only"; return 1; }
    battery_safe || { err "Battery low or unavailable during Data Only"; return 1; }
    read_driver || { err "Cannot verify Data Only driver flags"; return 1; }
    if [ "$MODE" = custom ] || { [ "$SC" != 0 ] && [ "$SC" != "$initial_current" ]; }; then
        err "External current limit changed during Data Only"
        return 1
    fi
    if [ "$SI" -lt "$seen_sink" ] || [ "$SO" -lt "$seen_source" ]; then
        err "USB limit cleared during Data Only. Stopping this request."
        return 1
    fi
    seen_sink=$SI
    seen_source=$SO
}
enable_missing_flags() {
    # Only reached after an unchanged, bounded native request. Never loop
    # over writes. MAX77759 samples the current on the sink enable edge.
    check_request || return 1
    [ "$MODE" = "$before" ] || { err "Limits changed before fallback"; return 1; }
    if [ "$SI" = 0 ]; then
        if [ "$SC" != 0 ]; then
            write_node usb_limit_sink_current 0 || { err "Cannot set sink current"; return 1; }
            check_request || return 1
            [ "$MODE" = "$before" ] && [ "$SC" = 0 ] ||
                { err "Sink current readback changed"; return 1; }
        fi
        write_node usb_limit_sink_enable 1 || { err "Cannot enable sink limit"; return 1; }
        check_request || return 1
        [ "$SI" = 1 ] || { err "Sink limit readback failed"; return 1; }
    fi
    if [ "$SO" = 0 ]; then
        write_node usb_limit_source_enable 1 || { err "Cannot enable source limit"; return 1; }
    fi
    check_request && [ "$MODE" = data-only ] ||
        { err "Directional Data Only readback failed"; return 1; }
    sleep 0.1
    check_request || return 1
    echo "Data Only confirmed by driver (directional fallback)"
}
enable_data_only() {
    initial_current=$SC
    seen_sink=$SI
    seen_source=$SO
    native_rc=0
    native_limit true || native_rc=$?
    samples=0
    while :; do
        check_request || return 1
        if [ "$MODE" = data-only ]; then
            sleep 0.1
            check_request || return 1
            echo "Data Only confirmed by driver (Android exit $native_rc)"
            return 0
        fi
        [ "$samples" -lt 10 ] || break
        sleep 0.1
        samples=$((samples+1))
    done
    if [ "$MODE" != "$before" ]; then
        err "Partial Android limit (exit $native_rc, mode $MODE). Aborting."
        return 1
    fi
    echo "Android exit $native_rc, mode still $MODE. Trying missing limits once."
    enable_missing_flags
}
apply_limit() {
    # A writer outside our lock may have raced the journal update. No
    # enable has been attempted yet, so never claim that writer's flags.
    if ! ready || ! read_driver || [ "$MODE" != "$before" ]; then
        save "$prior" pending
        return 1
    fi
    case "$requested" in
        data-only) enable_data_only || return 1;;
        block-in)
            if [ "$SC" != 0 ]; then
                write_node usb_limit_sink_current 0 || return 1
            fi
            if ! ready || ! read_driver || [ "$MODE:$SC" != normal:0 ]; then
                save 0
                return 1
            fi
            write_node usb_limit_sink_enable 1 || return 1;;
        block-out) write_node usb_limit_source_enable 1 || return 1;;
    esac
    read_driver && [ "$MODE" = "$requested" ] && ready
}
set_mode() {
    requested=$1
    case "$requested" in
        normal) target=0;;
        block-in) target=1;;
        block-out) target=2;;
        data-only) target=3;;
        *) err "Invalid mode"; return 1;;
    esac
    session && read_driver || return 1
    [ "$cmd" != cycle ] || [ "$MODE" = "$cycle_start" ] || return 1
    [ "$SAVED" = "$MODE" ] || { err "External USB limit detected. Check Android first."; return 1; }
    [ "$requested" != "$MODE" ] || return 0
    [ "$target" != 0 ] || { release_limits; return $?; }
    if [ $((target & 1)) != 0 ] && ! battery_safe; then
        err "Charging can only be blocked above 15% battery."
        return 1
    fi
    [ "$OWN" != 0 ] || OWNER_PARTNER=$(partner) || { err "Connect USB first"; return 1; }
    ready || { err "USB session changed or service unavailable. Check connection and reboot."; return 1; }
    if [ "$OWN" != 0 ] && [ "$target" != 3 ]; then
        release_limits && read_driver && [ "$MODE" = normal ] || return 1
    fi
    before=$MODE
    prior=$OWN
    [ "$before" != normal ] || prior=0
    save "$target" pending || { err "Cannot record USB session"; return 1; }
    if apply_limit && save "$target" active; then
        reconcile && read_driver && [ "$MODE" = "$requested" ]
        return $?
    fi
    # If nothing changed, keep the confirmed previous directional limit.
    # Otherwise pending cleanup handles partial writes without re-enabling.
    if [ "$requested" = data-only ] && [ "$prior" != 0 ] &&
       ready && read_driver && [ "$MODE" = "$before" ]; then
        save "$prior" active || echo "Cannot keep previous session" >&2
    fi
    reconcile || :
    err "Mode change failed. Check actual USB status."
}

# mksh can close descriptors above 2 when launching an external command.
# Pass a duplicate on stdin to flock. The shell keeps the original open for
# the whole critical section, so the kernel releases it on process exit.
acquire_lock() {
    attempts=0
    while :; do
        if detail=$(flock -n 0 2>&1); then
            return 0
        else
            lock_rc=$?
        fi
        # Toybox reports contention with a silent exit 1. EBADF also
        # returns 1, but includes a diagnostic and must fail immediately.
        if [ "$lock_rc" != 1 ] || [ -n "$detail" ]; then
            err "USB $1 lock failed (exit $lock_rc): $detail"
            return 1
        fi
        attempts=$((attempts+1))
        [ "$attempts" -lt "$2" ] || { err "USB $1 busy"; return 1; }
        sleep 1
    done
}
needs_check() {
    [ "$MODE" = "$previous" ] && card_current || return 0
    [ -f "$STATE/session" ] || return 1
    session || return 0
    [ "$PHASE" = active ] && [ "$OWN" != 0 ] && [ "$MODE" = "$SAVED" ] || return 0
    [ ! -e "$MODDIR/remove" ] && [ ! -e "$MODDIR/disable" ] || return 0
    [ "$(partner)" = "$OWNER_PARTNER" ] || return 0
    [ $((OWN & 1)) = 0 ] || battery_safe || return 0
    return 1
}
monitor() {
    exec 8<>"$STATE/monitor.lock" || return 1
    acquire_lock monitor 1 <&8 || return 1
    printf '%s %s\n' "$BOOT_ID" "$$" > "$STATE/monitor" || return 1
    previous=
    while [ -d "$MODDIR" ]; do
        # Idle checks use shell builtins. Acquire the writer lock only
        # on a transition, disconnect, battery event or recovery.
        [ -n "$P" ] && [ -d "$P" ] || resolve_driver || P=
        read_driver || :
        if needs_check; then
            if sh "$MODDIR/control.sh" reconcile 8>&- >/dev/null; then
                previous=$MODE
            else
                previous=
            fi
        fi
        if [ -e "$MODDIR/remove" ] && [ ! -f "$STATE/session" ]; then break; fi
        sleep 2 8>&-
    done
}
[ "$(id -u)" = 0 ] || { err "Magisk root required"; exit 1; }
read -r BOOT_ID < /proc/sys/kernel/random/boot_id || exit 1
[ -n "$BOOT_ID" ] || exit 1
if [ "$cmd" != status ]; then
    [ -d "$MODDIR" ] || exit 1
    mkdir "$STATE" 2>/dev/null || [ -d "$STATE" ] || exit 1
    chmod 700 "$STATE" || exit 1
fi
if [ "$cmd" = monitor ]; then monitor; exit $?; fi
resolve_driver || P=
if [ "$cmd" = status ]; then
    rc=0
    session || rc=1
    read_driver || rc=1
    report
    exit "$rc"
fi
exec 9<>"$STATE/control.lock" || exit 1
acquire_lock controller 10 <&9 || exit 1
rc=0
reconcile || rc=1
if [ "$rc" = 0 ]; then
    case "$cmd" in
        reconcile|restore) ;;
        cycle|set)
            if ! read_driver; then
                err "Cannot read driver"
                rc=1
            elif [ "$cmd" = cycle ]; then
                label
                echo "Before: $LABEL"
                cycle_start=$MODE
                case "$MODE" in
                    normal) next=block-in;;
                    block-in) next=block-out;;
                    block-out) next=data-only;;
                    *) next=normal;;
                esac
                echo "Requested: $next"
                set_mode "$next" || rc=1
            else
                [ "$#" = 2 ] && set_mode "$2" || rc=1
            fi;;
        *) err "Usage: control.sh status|set MODE|cycle|restore"; rc=1;;
    esac
fi
session || rc=1
read_driver || rc=1
if ! publish; then
    [ "$cmd" != reconcile ] || rc=1
fi
if [ "$cmd" = cycle ]; then
    label
    echo "After: $LABEL"
fi
[ "$cmd" = reconcile ] || report
exit "$rc"
