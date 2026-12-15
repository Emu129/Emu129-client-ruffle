#!/usr/bin/env bash
# Assemble l'archive Linux (x86_64) à partir de dist/client, dist/ruffle et dist/relais.
#
#   linux/construire.sh <version>
set -euo pipefail
cd "$(dirname "$0")/.."
nom="Emu129-Client-Ruffle-Linux-$1"
mkdir "dist/$nom"
cp -R dist/client dist/ruffle dist/relais linux/lancer.sh "dist/$nom/"
chmod +x "dist/$nom/lancer.sh" "dist/$nom/ruffle/ruffle"
tar -czf "dist/$nom.tar.gz" -C dist --owner=0 --group=0 "$nom"
rm -rf "dist/$nom"
