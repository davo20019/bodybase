#!/usr/bin/env bash
# Sign only the fixed outputs from the Android job. Never print credentials.
set -euo pipefail
umask 077
: "${ANDROID_KEYSTORE_BASE64:?}" "${ANDROID_KEY_ALIAS:?}" "${ANDROID_STORE_PASSWORD:?}"
: "${ANDROID_KEY_PASSWORD:?}" "${ANDROID_CERT_SHA256:?}"
[[ "$ANDROID_CERT_SHA256" =~ ^[[:xdigit:]]{64}$ ]]
tools="$ANDROID_HOME/build-tools/36.0.0"
private=$(mktemp -d)
trap 'rm -rf "$private"' EXIT
printf '%s' "$ANDROID_KEYSTORE_BASE64" | openssl base64 -d -A > "$private/release.jks"
unset ANDROID_KEYSTORE_BASE64
sign_app() {
    local apk="$1" dest="$2" actual
    "$tools/apksigner" sign --ks "$private/release.jks" --ks-key-alias "$ANDROID_KEY_ALIAS" \
        --ks-pass env:ANDROID_STORE_PASSWORD --key-pass env:ANDROID_KEY_PASSWORD \
        --out "$dest" "$apk"
    actual=$("$tools/apksigner" verify --verbose --print-certs "$dest" |
        sed -n 's/^Signer #1 certificate SHA-256 digest: //p')
    [[ "$actual" == "$(printf '%s' "$ANDROID_CERT_SHA256" | tr A-F a-f)" ]]
}
sign_app unsigned/night-phone/app/build/outputs/apk/release/app-release-unsigned.apk release/BodyReadoutPhone.apk
sign_app unsigned/wear/build/outputs/apk/release/wear-release-unsigned.apk release/BodyReadoutWatch.apk
cd release
shasum -a 256 ./*.apk ./*.whl ./*.zip RELEASE.md > SHA256SUMS
shasum -a 256 -c SHA256SUMS
