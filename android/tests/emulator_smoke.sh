#!/usr/bin/env bash
set -euo pipefail

package=io.jimmy.usbpower
apk=Jimmy-USB-Power-Control-debug.apk
(cd apk && sha256sum -c SHA256SUMS)
adb shell getprop ro.build.version.sdk | tr -d '\r' | grep -Fx -- "$1"
adb install "apk/$apk"
component=$(adb shell cmd package query-activities --components -a android.intent.action.MAIN \
    -c android.intent.category.LAUNCHER -p "$package" | tr -d '\r' | sed -n '/io\.jimmy\.usbpower\//p' | tail -n 1)
[[ "$component" == "$package/.MainActivity" || "$component" == "$package/$package.MainActivity" ]]
adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$component"

ui() {
  adb shell uiautomator dump /data/local/tmp/usb-power-window.xml >/dev/null
  adb exec-out cat /data/local/tmp/usb-power-window.xml
}

window=$(ui)
for attempt in {1..6}; do
  if [[ "$window" == *"Không có quyền root"* ]]; then break; fi
  sleep 1
  window=$(ui)
done
if [[ "$window" != *"USB Power Control"* || "$window" != *"Unknown"* || "$window" != *"Không có quyền root"* ]]; then
  printf '%s\n' "$window"
  adb logcat -b crash -d
  exit 1
fi

# On a non-Pixel emulator the app offers Android Settings. Cancel its confirmation.
read -r x y < <(python3 - "$window" <<'PY'
import re
import sys
from xml.etree import ElementTree

node, = (n for n in ElementTree.fromstring(sys.argv[1]).iter("node")
         if n.get("text") == "Mở cài đặt USB")
left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
print((left + right) // 2, (top + bottom) // 2)
PY
)
adb shell input tap "$x" "$y"
dialog=$(ui)
[[ "$dialog" == *"MTP"* && "$dialog" == *"Hủy"* ]]
adb shell input keyevent BACK
window=$(ui)
[[ "$window" == *"USB Power Control"* && "$window" != *"Đổi vai trò có thể gián đoạn"* ]]

crash=$(adb logcat -b crash -d)
if grep -F "Process: $package," <<< "$crash"; then
  printf '%s\n' "$crash"
  exit 1
fi

# Verify the USB service command on an emulator-only port.
port=usb-power-ci
trap 'adb shell dumpsys usb remove-port "$port" >/dev/null || true' EXIT
adb shell dumpsys usb add-port "$port" dual
adb shell "dumpsys usb connect-port $port ufp 'sink?' 'device?'"
adb shell dumpsys usb set-port-roles "$port" source device
adb shell dumpsys usb ports | python3 -c '
import re
import sys
dump = sys.stdin.read()
assert "is_simulation_active=true" in dump, dump
status = re.search(r"status=\{\s*connected=true\s*current_mode=ufp\s*power_role=source\s*data_role=device", dump)
assert status, dump
'
