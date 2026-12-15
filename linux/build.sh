#!/usr/bin/env bash
# Assemble l'archive Linux (x86_64) à partir de dist/client, dist/ruffle et dist/relay.
#
#   linux/build.sh <version>
set -euo pipefail
cd "$(dirname "$0")/.."
name="Dofus-Linux-$1"
mkdir "dist/$name"
cp -R dist/client dist/ruffle dist/relay dist/icons/dofus.png linux/launch.sh "dist/$name/"
chmod +x "dist/$name/launch.sh" "dist/$name/ruffle/dofus"
tar -czf "dist/$name.tar.gz" -C dist --owner=0 --group=0 "$name"
rm -rf "dist/$name"
