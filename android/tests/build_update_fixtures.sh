#!/usr/bin/env bash
set -euo pipefail

mkdir -p android-update-fixtures
cp android/app/build/outputs/apk/debug/app-debug.apk android-update-fixtures/current.apk
build() {
  local code=$1 version=$2 file=$3
  shift 3
  (
    cd android
    gradle --no-daemon :app:assembleDebug "-PapkFixtureVersionCode=$code" \
      "-PapkFixtureVersionName=$version" "$@"
  )
  cp android/app/build/outputs/apk/debug/app-debug.apk "android-update-fixtures/$file"
}
build 110 1.0.10 same-signer.apk
build 110 1.0.10 wrong-package.apk -PapkFixturePackage=true
build 104 1.0.4 downgrade.apk

# This ephemeral key is for the rejection fixture, never for distribution.
umask 077
fixture_keys=$(mktemp -d)
trap 'rm -rf "$fixture_keys"' EXIT
keytool -genkeypair -keystore "$fixture_keys/fixture.p12" -storetype PKCS12 \
  -alias fixture -storepass fixture-only-testing -keypass fixture-only-testing \
  -keyalg RSA -keysize 2048 -validity 1 -dname CN=UpdaterSmokeFixture >/dev/null 2>&1
"$ANDROID_HOME/build-tools/35.0.0/apksigner" sign --ks "$fixture_keys/fixture.p12" --ks-key-alias fixture \
  --ks-pass pass:fixture-only-testing --key-pass pass:fixture-only-testing \
  --out android-update-fixtures/wrong-signer.apk android-update-fixtures/same-signer.apk
rm -f android-update-fixtures/*.idsig
