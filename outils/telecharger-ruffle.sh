#!/usr/bin/env bash
# Télécharge la version de Ruffle fixée dans ruffle.env, vérifie son empreinte et l'extrait dans dist/ruffle.
#
#   outils/telecharger-ruffle.sh <WINDOWS|MAC|LINUX|WEB>
set -euo pipefail
cd "$(dirname "$0")/.."
source ruffle.env
nom=RUFFLE_$1 attendu=RUFFLE_$1_SHA256
nom=${!nom} attendu=${!attendu}
mkdir -p dist/ruffle
archive="dist/$nom"
curl -fsSL --retry 3 -o "$archive" "https://github.com/ruffle-rs/ruffle/releases/download/$RUFFLE_TAG/$nom"
obtenu=$(openssl dgst -sha256 -r "$archive" | cut -d' ' -f1)
[ "$obtenu" = "$attendu" ] || { echo "Empreinte de Ruffle inattendue : $obtenu" >&2; exit 1; }
case "$nom" in
  *.zip) 7z x -y -odist/ruffle "$archive" >/dev/null ;;
  *) tar -xzf "$archive" -C dist/ruffle ;;
esac
rm "$archive"
