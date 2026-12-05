#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
if [[ "$(uname -s)" != Darwin ]]; then
    echo "La création du DMG exige macOS et les outils Xcode." >&2
    exit 1
fi

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
staging="$work/dmg"
app="$staging/EasyPhotoDropForGrandpa.app"
mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources" "$work/AppIcon.iconset" "$root/dist"
cp "$root/macos/Info.plist" "$app/Contents/Info.plist"
/usr/libexec/PlistBuddy -c "Set :CFBundleShortVersionString ${PHOTODROP_VERSION:-0.1.0}" "$app/Contents/Info.plist"
/usr/libexec/PlistBuddy -c "Set :CFBundleVersion ${PHOTODROP_VERSION_CODE:-1}" "$app/Contents/Info.plist"
plutil -lint "$app/Contents/Info.plist"

for px in 16 32 128 256 512; do
    sips -z "$px" "$px" "$root/macos/Logo.png" --out "$work/AppIcon.iconset/icon_${px}x${px}.png" >/dev/null
    double=$((px * 2))
    sips -z "$double" "$double" "$root/macos/Logo.png" --out "$work/AppIcon.iconset/icon_${px}x${px}@2x.png" >/dev/null
done
iconutil -c icns "$work/AppIcon.iconset" -o "$app/Contents/Resources/AppIcon.icns"

sdk="$(xcrun --sdk macosx --show-sdk-path)"
for arch in arm64 x86_64; do
    xcrun --sdk macosx swiftc -swift-version 5 -target "${arch}-apple-macosx13.0" -sdk "$sdk" -O \
        "$root/macos/PhotoDropApp.swift" "$root/macos/ReceiverModel.swift" "$root/macos/Dashboard.swift" \
        -o "$work/ui-$arch"
    goarch=amd64
    [[ "$arch" != arm64 ]] || goarch=arm64
    (
        cd "$root/receiver"
        SDKROOT="$sdk" MACOSX_DEPLOYMENT_TARGET=13.0 GOOS=darwin GOARCH="$goarch" CGO_ENABLED=1 \
            CC="$(xcrun --find clang)" CGO_CFLAGS="-arch $arch -isysroot '$sdk' -mmacosx-version-min=13.0" \
            CGO_LDFLAGS="-arch $arch -isysroot '$sdk' -mmacosx-version-min=13.0" go build -trimpath -o "$work/receiver-$arch" .
    )
done

lipo -create "$work/ui-arm64" "$work/ui-x86_64" -output "$app/Contents/MacOS/PhotoDrop"
lipo -create "$work/receiver-arm64" "$work/receiver-x86_64" -output "$app/Contents/MacOS/photodrop-receiver"
for executable in "$app"/Contents/MacOS/*; do
    chmod 755 "$executable"
    lipo "$executable" -verify_arch arm64 x86_64
done
codesign --force --sign - --timestamp=none "$app/Contents/MacOS/photodrop-receiver"
codesign --force --sign - --timestamp=none "$app"
codesign --verify --deep --strict --verbose=2 "$app"
ln -s /Applications "$staging/Applications"
hdiutil create -ov -volname "EasyPhotoDropForGrandpa" -srcfolder "$staging" -format UDZO "$root/dist/PhotoDrop.dmg"
hdiutil verify "$root/dist/PhotoDrop.dmg"
