#!/usr/bin/env bash
# Télécharge la version de Ruffle fixée dans ruffle.env, vérifie son empreinte et l'extrait dans dist/ruffle (ou le dossier donné).
#
#   tools/download-ruffle.sh <WINDOWS|MAC|LINUX|WEB> [dossier de sortie, depuis la racine du dépôt]
set -euo pipefail
cd "$(dirname "$0")/.."
source ruffle.env
name=RUFFLE_$1 expected=RUFFLE_$1_SHA256
name=${!name} expected=${!expected}
output=${2:-dist/ruffle}
mkdir -p "$output"
archive="dist/$name"
curl -fsSL --retry 3 -o "$archive" "https://github.com/Emu129/Emu129-client-ruffle/releases/download/$RUFFLE_RELEASE/$name"
actual=$(openssl dgst -sha256 -r "$archive" | cut -d' ' -f1)
[ "$actual" = "$expected" ] || { echo "Unexpected Ruffle checksum: $actual" >&2; exit 1; }
case "$name" in
  *.zip) 7z x -y -o"$output" "$archive" >/dev/null ;;
  *) tar -xzf "$archive" -C "$output" ;;
esac
rm "$archive"
