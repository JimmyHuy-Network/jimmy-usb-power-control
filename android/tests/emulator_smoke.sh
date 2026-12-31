#!/usr/bin/env bash
set -euo pipefail

package=io.jimmy.usbpower
apk=Jimmy-USB-Power-Control-debug.apk
(cd apk && sha256sum -c SHA256SUMS)
adb shell getprop ro.build.version.sdk | tr -d '\r' | grep -Fx -- "$1"
adb install "apk/$apk"
adb install -t android-instrumentation/app-debug-androidTest.apk
adb logcat -b crash -c
adb shell wm dismiss-keyguard
adb shell am instrument -w "$package.test/io.jimmy.usbpower.StartupTest" | tee instrumentation.log
crash=$(adb logcat -b crash -d)
if ! grep -F 'OK (1 test)' instrumentation.log; then
  printf '%s\n' "$crash"
  exit 1
fi
if grep -F "Process: $package," <<< "$crash"; then
  printf '%s\n' "$crash"
  exit 1
fi
