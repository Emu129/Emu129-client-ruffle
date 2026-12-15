#!/usr/bin/env bash
# Assemble « Dofus.app » et son .dmg à partir de dist/client, dist/ruffle et dist/relay
# (un dossier par processeur). À lancer sur un Mac.
#
#   mac/build.sh <version>
set -euo pipefail
version=$1
cd "$(dirname "$0")/.."
app="dist/Dofus.app"

mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources"
cp mac/Info.plist "$app/Contents/"
plutil -replace CFBundleShortVersionString -string "$version" "$app/Contents/Info.plist"
plutil -replace CFBundleVersion -string "$version" "$app/Contents/Info.plist"
cp mac/launcher dist/ruffle/Dofus "$app/Contents/MacOS/"
chmod +x "$app/Contents/MacOS/"*
cp dist/ruffle/LICENSE.md "$app/Contents/Resources/"
iconset=dist/Dofus.iconset
mkdir "$iconset"
for size in 16 32 128 256 512; do
  sips -z $size $size dist/icons/dofus.png --out "$iconset/icon_${size}x$size.png" >/dev/null
  sips -z $((size * 2)) $((size * 2)) dist/icons/dofus.png --out "$iconset/icon_${size}x$size@2x.png" >/dev/null
done
iconutil -c icns "$iconset" -o "$app/Contents/Resources/Dofus.icns"
cp -R dist/client "$app/Contents/Resources/client"
cp -R dist/relay "$app/Contents/Resources/relay"

# Signature locale, sans compte développeur Apple : obligatoire pour s'exécuter sur une puce M.
codesign --force --sign - "$app/Contents/MacOS/Dofus"
codesign --force --sign - "$app"

mkdir dist/dmg
cp -R "$app" dist/dmg/
ln -s /Applications dist/dmg/Applications
hdiutil create -volname "Dofus" -srcfolder dist/dmg -format UDZO -ov "dist/Dofus-$version.dmg"
rm -rf dist/dmg
