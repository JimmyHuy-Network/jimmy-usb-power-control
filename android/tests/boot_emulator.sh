#!/usr/bin/env bash
set -euo pipefail

image=$1
api=$2
avd=usb-power-ci
export ANDROID_AVD_HOME="$RUNNER_TEMP/usb-power-avds"
mkdir -p "$ANDROID_AVD_HOME"
export ANDROID_SERIAL=emulator-5554
adb start-server
printf 'no\n' | avdmanager create avd --force --name "$avd" \
  --package "system-images;android-$image;google_apis;x86_64" --device pixel_7 \
  --path "$ANDROID_AVD_HOME/$avd.avd"
cat >> "$ANDROID_AVD_HOME/$avd.avd/config.ini" <<'INI'
hw.cpu.ncore=4
hw.ramSize=4096M
disk.dataPartition.size=6144M
INI

gpu=swiftshader
if [[ "$api" == 35 ]]; then gpu=swangle; fi
"$ANDROID_HOME/emulator/emulator" -port 5554 -avd "$avd" -no-window -gpu "$gpu" \
  -feature -Vulkan -no-snapshot -noaudio -no-boot-anim -no-metrics > emulator.log 2>&1 &
emulator_pid=$!
shutdown() {
  rc=$?
  if ((rc != 0)); then
    tail -n 80 emulator.log | sed -E 's/(adb.pubkey|Sending adb public key).*/\1 [omitted]/'
    timeout 10 adb logcat -b crash -d || true
  fi
  timeout 5 adb emu kill >/dev/null 2>&1 || true
  kill "$emulator_pid" 2>/dev/null || true
}
trap shutdown EXIT

ready() {
  local status
  status=$(timeout 5 adb shell 'getprop sys.boot_completed; service check package; service check input' 2>/dev/null) || return 1
  status=$(tr -d '\r' <<< "$status")
  [[ "$status" == $'1\nService package: found\nService input: found' ]] || return 1
  timeout 8 adb shell cmd package path android | grep -q '^package:'
}

consecutive=0
for ((attempt=0; attempt<75; attempt++)); do
  kill -0 "$emulator_pid"
  if ready; then
    ((consecutive+=1))
    if ((consecutive >= 3)); then break; fi
  else
    consecutive=0
  fi
  sleep 4
done
if ((consecutive < 3)); then
  echo "Android package and input services did not become ready" >&2
  exit 1
fi
adb shell wm dismiss-keyguard
bash "${SMOKE_SCRIPT:-android/tests/emulator_smoke.sh}" "$api"
