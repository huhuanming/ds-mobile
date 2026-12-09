#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 2 || ! $1 =~ ^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ ]]; then
    printf 'Usage: %s vMAJOR.MINOR.PATCH OUTPUT.dmg\n' "$0" >&2
    exit 2
fi

version=${1#v}
output=$(cd "$(dirname "$2")" && pwd)/$(basename "$2")
ios_root=$(cd "$(dirname "$0")" && pwd)
build=$(mktemp -d "${TMPDIR:-/tmp}/ds-mobile-mac.XXXXXXXX")
mount="$build/mounted"
mounted=

cleanup() {
    if [[ -n "$mounted" ]]; then
        hdiutil detach "$mount" -quiet || return
    fi
    rm -rf -- "$build"
}
trap cleanup EXIT

cd "$ios_root"
xcodegen generate
xcodebuild -project DSMobile.xcodeproj -scheme DSMobile -configuration Release \
    -destination 'generic/platform=macOS,variant=Mac Catalyst' \
    -derivedDataPath "$build/derived" -archivePath "$build/DSMobile.xcarchive" \
    MARKETING_VERSION="$version" CURRENT_PROJECT_VERSION="$version" \
    CODE_SIGN_IDENTITY=- CODE_SIGNING_REQUIRED=NO archive

mkdir "$build/image" "$mount"
ditto "$build/DSMobile.xcarchive/Products/Applications/DSMobile.app" "$build/image/DS Mobile.app"
ln -s /Applications "$build/image/Applications"
hdiutil create -quiet -format UDZO -volname 'DS Mobile' -srcfolder "$build/image" "$build/DSMobile.dmg"
hdiutil verify -quiet "$build/DSMobile.dmg"
hdiutil attach -quiet -nobrowse -readonly -mountpoint "$mount" "$build/DSMobile.dmg"
mounted=yes

app="$mount/DS Mobile.app"
codesign --verify --deep --strict "$app"
signature=$(codesign -dv "$app" 2>&1)
grep -Fxq 'Signature=adhoc' <<< "$signature"
test ! -e "$app/Contents/embedded.provisionprofile"
test "$(plutil -extract CFBundleShortVersionString raw "$app/Contents/Info.plist")" = "$version"
executable="$app/Contents/MacOS/DSMobile"
architectures=" $(lipo -archs "$executable") "
[[ "$architectures" == *" arm64 "* && "$architectures" == *" x86_64 "* ]]
xcrun vtool -arch arm64 -show-build "$executable" | grep -E 'platform +MACCATALYST'
hdiutil detach "$mount" -quiet
mounted=
mv -- "$build/DSMobile.dmg" "$output"
