#!/usr/bin/env bash
# Assemble « Dofus Emu129.app » et son .dmg à partir de dist/client, dist/ruffle et dist/relais
# (un dossier par processeur). À lancer sur un Mac.
#
#   mac/construire.sh <version>
set -euo pipefail
version=$1
cd "$(dirname "$0")/.."
app="dist/Dofus Emu129.app"
origine=dist/ruffle/Ruffle.app/Contents

mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources"
cp mac/Info.plist "$app/Contents/"
plutil -replace CFBundleShortVersionString -string "$version" "$app/Contents/Info.plist"
plutil -replace CFBundleVersion -string "$version" "$app/Contents/Info.plist"
cp mac/lanceur "$origine/MacOS/ruffle" "$app/Contents/MacOS/"
chmod +x "$app/Contents/MacOS/"*
cp "$origine/Resources/RuffleMacIcon.icns" dist/ruffle/LICENSE.md "$app/Contents/Resources/"
cp -R dist/client "$app/Contents/Resources/client"
cp -R dist/relais "$app/Contents/Resources/relais"

# Signature locale, sans compte développeur Apple : obligatoire pour s'exécuter sur une puce M.
codesign --force --sign - "$app/Contents/MacOS/ruffle"
codesign --force --sign - "$app"

mkdir dist/dmg
cp -R "$app" dist/dmg/
ln -s /Applications dist/dmg/Applications
hdiutil create -volname "Dofus Emu129" -srcfolder dist/dmg -format UDZO -ov "dist/Emu129-Client-Ruffle-$version.dmg"
rm -rf dist/dmg
