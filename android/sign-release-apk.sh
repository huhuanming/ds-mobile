#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 3 ]]; then
    printf 'Usage: %s KEYSTORE INPUT_APK OUTPUT_APK\n' "$0" >&2
    exit 2
fi

: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK root}"
: "${ANDROID_SIGNING_PASSWORD:?Set the release keystore password}"

keystore=$1
unsigned_apk=$2
output_apk=$3
build_tools="$ANDROID_HOME/build-tools/36.0.0"

temp_dir=$(mktemp -d "${TMPDIR:-/tmp}/ds-mobile-apk.XXXXXXXX")
aligned_apk="$temp_dir/aligned.apk"
signed_apk="$temp_dir/signed.apk"
cleanup() {
    for apk in "$aligned_apk" "$signed_apk"; do
        if [[ -e "$apk" ]]; then rm -- "$apk"; fi
    done
    rmdir -- "$temp_dir"
}
trap cleanup EXIT

"$build_tools/zipalign" -P 16 4 "$unsigned_apk" "$aligned_apk"
"$build_tools/apksigner" sign --ks "$keystore" --ks-type PKCS12 --ks-key-alias ds-mobile \
    --ks-pass env:ANDROID_SIGNING_PASSWORD --key-pass env:ANDROID_SIGNING_PASSWORD \
    --v4-signing-enabled false \
    --out "$signed_apk" "$aligned_apk"

bash "$(dirname "$0")/verify-release-apk.sh" "$signed_apk"
mv -- "$signed_apk" "$output_apk"
