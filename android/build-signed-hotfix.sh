#!/usr/bin/env bash
# Run on the original signing host; do not transfer the private release key.
set -euo pipefail
umask 077
cd "$(dirname "$0")"
: "${TESS_KEYSTORE_PATH:?Set the existing TalkingTess release keystore path}"
: "${TESS_KEYSTORE_PASSWORD:?Set the existing release store password}"
: "${TESS_KEY_ALIAS:?Set the existing release alias}"
: "${TESS_KEY_PASSWORD:?Set the existing release key password}"
test -f "$TESS_KEYSTORE_PATH"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
test -n "$sdk" || { echo "Set ANDROID_SDK_ROOT or ANDROID_HOME" >&2; exit 1; }
signer="$sdk/build-tools/35.0.0/apksigner"
test -x "$signer"
expected=15cd983e3e5f3807107207ad9742d8d1f0acf77c62e33ec9b51e3770b79a9cff
# Compare the public certificate before spending time building. Do not print secrets.
actual="$(LC_ALL=C keytool -list -v -keystore "$TESS_KEYSTORE_PATH" -storepass:env TESS_KEYSTORE_PASSWORD -alias "$TESS_KEY_ALIAS" | awk '/SHA256:/{gsub(/:/,"",$2); print tolower($2); exit}')"
test "$actual" = "$expected" || { echo "Refusing to build with a different release certificate" >&2; exit 1; }
gradle_bin="${GRADLE_BIN:-gradle}"
"$gradle_bin" :app:testDebugUnitTest :app:lintVitalRelease :app:assembleRelease
apk=app/build/outputs/apk/release/app-release.apk
test -f "$apk"
certs="$("$signer" verify --verbose --print-certs "$apk")"
printf '%s\n' "$certs"
actual="$(printf '%s\n' "$certs" | awk -F': ' '/Signer #1 certificate SHA-256 digest:/{print tolower($2)}')"
test "$actual" = "$expected" || { echo "Unexpected APK signing certificate; do not publish" >&2; exit 1; }
sha256sum "$apk"
printf '\nVerified signing identity. Install on a test device before publishing this APK.\n'
