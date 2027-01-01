#!/usr/bin/env bash
set -euo pipefail

image=$1
api=$2
target=${3:-google_apis}
avd=usb-power-ci
export ANDROID_AVD_HOME="$RUNNER_TEMP/usb-power-avds"
mkdir -p "$ANDROID_AVD_HOME"
export ANDROID_SERIAL=emulator-5554
adb start-server
printf 'no\n' | avdmanager create avd --force --name "$avd" \
  --package "system-images;android-$image;$target;x86_64" --device pixel_7 \
  --path "$ANDROID_AVD_HOME/$avd.avd"
cat >> "$ANDROID_AVD_HOME/$avd.avd/config.ini" <<'INI'
hw.cpu.ncore=4
hw.ramSize=4096M
disk.dataPartition.size=6144M
INI

graphics=(-gpu swangle -feature -Vulkan)
emulator="$ANDROID_HOME/emulator/emulator"
if [[ "$api" == 37 ]]; then
  # Emulator 37.3.10 aborts in SurfaceFlinger on this image in CI.
  pinned="$RUNNER_TEMP/emulator-37.2.12"
  mkdir -p "$pinned"
  curl --fail --silent --show-error --location --retry 2 --proto '=https' --proto-redir '=https' \
    --output "$pinned/emulator.zip" \
    https://dl.google.com/android/repository/emulator-linux_x64-16428233.zip
  (cd "$pinned" && printf '%s  %s\n' \
    b08fc43d8608d2955f607f1b287beb525041e730086bdca3af152accac3af9c1 emulator.zip | sha256sum -c -)
  unzip -q "$pinned/emulator.zip" -d "$pinned"
  emulator="$pinned/emulator/emulator"
  graphics=(-gpu lavapipe)
fi
"$emulator" -port 5554 -avd "$avd" -no-window "${graphics[@]}" \
  -no-snapshot -noaudio -no-boot-anim -no-metrics > emulator.log 2>&1 &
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

# On API 37 the emulator's gesture-handle color sampling crashes SurfaceFlinger.
# Use Android's standard three-button navigation on this test device.
navigation_ready() {
  local overlay=com.android.internal.systemui.navbar.threebutton
  if [[ "$api" != 37 ]]; then return 0; fi
  if timeout 5 adb shell cmd overlay list android | grep -Fq "[x] $overlay"; then return 0; fi
  timeout 8 adb shell cmd overlay enable-exclusive --category "$overlay" || return 1
  return 1
}

consecutive=0
for ((attempt=0; attempt<75; attempt++)); do
  kill -0 "$emulator_pid"
  if ready && navigation_ready; then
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
