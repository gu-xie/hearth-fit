#!/usr/bin/env bash
# Run on a disposable packaged app, before signing the update descriptor.
set -euo pipefail
app="${1:?usage: prepare-macos-update.sh APP ARCH OUTPUT_DIR}"
arch="${2:?expected arm64 or x86_64}"
out="${3:?missing output directory}"
: "${SIGN_ID:?missing Developer ID Application signing identity}"
[[ "$(basename "$app")" == "Hearth Fit Vault.app" ]]
[[ "$arch" == arm64 || "$arch" == x86_64 ]]
scripts="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$out"
asset="$out/macos-$arch.update"
[[ ! -e "$asset" && ! -e "$asset.sig" ]]
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
/usr/bin/codesign --force --options runtime --timestamp --sign "$SIGN_ID" "$app"
/usr/bin/codesign --verify --deep --strict "$app"
/usr/bin/ditto -c -k --keepParent "$app" "$tmp/notary.zip"
"$scripts/notarize-macos.sh" "$tmp/notary.zip"
/usr/bin/xcrun stapler staple "$app"
/usr/bin/xcrun stapler validate "$app"
/usr/sbin/spctl -a -t execute "$app"
/usr/bin/ditto -c -k --keepParent "$app" "$asset"
