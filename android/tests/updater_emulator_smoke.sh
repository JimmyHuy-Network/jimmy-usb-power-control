#!/usr/bin/env bash
set -euo pipefail

package=io.jimmy.usbpower
apk=Jimmy-USB-Power-Control-debug.apk
(cd apk && sha256sum -c SHA256SUMS)
adb shell getprop ro.build.version.sdk | tr -d '\r' | grep -Fx -- "$1"
adb install "apk/$apk"
adb install -t android-instrumentation/app-debug-androidTest.apk
adb logcat -b crash -c
adb shell cmd appops set "$package" REQUEST_INSTALL_PACKAGES allow
adb shell run-as "$package" mkdir -p cache/apk-updates
for fixture in android-update-fixtures/*.apk; do
  name=$(basename "$fixture")
  adb shell "run-as $package sh -c 'cat > cache/apk-updates/$name'" < "$fixture"
done
adb shell am instrument -w -e updater true "$package.test/io.jimmy.usbpower.StartupTest" | tee instrumentation.log
crash=$(adb logcat -b crash -d)
if ! grep -F 'OK (2 tests)' instrumentation.log; then
  printf '%s\n' "$crash"
  exit 1
fi
if grep -F "Process: $package," <<< "$crash"; then
  printf '%s\n' "$crash"
  exit 1
fi

# Exercise Android's signed replacement check independently from the opt-in UI test.
adb install -r android-update-fixtures/same-signer.apk
adb shell dumpsys package "$package" | grep -E 'versionCode=108([[:space:]]|$)'
adb shell run-as "$package" cat files/updater-ci-state | tr -d '\r' | grep -Fx keep-after-update
