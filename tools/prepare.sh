#!/usr/bin/env bash
# Prépare le client pour Ruffle à partir du dépôt Emu129-client.
#
#   tools/prepare.sh <dépôt Emu129-client> <dossier de sortie>
#
# Le client d'origine n'est jamais modifié. Demande Perl et Java 17 ou plus.
set -euo pipefail
[ $# -eq 2 ] || { echo "usage: $0 <Emu129-client repository> <output directory>" >&2; exit 1; }
source=$1 output=$2
root=$(cd "$(dirname "$0")/.." && pwd)
[ ! -e "$output" ] || { echo "$output already exists" >&2; exit 1; }

mkdir -p "$(dirname "$output")"
cp -R "$source/client" "$output"
rm -f "$output/Dofus.exe" "$output/dofus.dll" "$output/Dofus.html"    # remplacés par Ruffle

# Les patchs des deux dépôts en une fois : certains modifient le même fichier, à partir du même original.
patches=$(mktemp -d)
trap 'rm -rf "$patches"' EXIT
cp "$source/patches/"*.pl "$patches/"
cp "$root/patches/"*.pl "$patches/"
# Classes ActionScript recompilées par FFDec (Emu129-client), après les patchs de bytecode.
if [ -d "$source/patches/sources" ]; then
  cp -R "$source/patches/sources" "$patches/"
  bash "$source/tools/download-ffdec.sh"
  export FFDEC_JAR=${FFDEC_JAR:-$(cd "$source" && pwd)/dist/ffdec/ffdec-cli.jar}
fi
# Symboles graphiques ajoutés aux SWF (Emu129-client, paquets faits par tools/transplant-retro-ui.py).
if [ -d "$source/patches/symbols" ]; then
  cp -R "$source/patches/symbols" "$patches/"
fi
# Lecteur affiché par le client au démarrage : « ruffle-nightly-2026-12-15-emu129.1 » est la 2026-12-15, build 1.
source "$root/ruffle.env"
[[ $RUFFLE_RELEASE =~ ^ruffle-nightly-([0-9-]+)-emu129\.([0-9]+)$ ]] || { echo "Unexpected RUFFLE_RELEASE: $RUFFLE_RELEASE" >&2; exit 1; }
export RUFFLE_VERSION=${BASH_REMATCH[1]} RUFFLE_BUILD=${BASH_REMATCH[2]}
perl "$patches/apply.pl" "$output" --no-backup
perl "$root/tools/copy-fonts.pl" "$output"
${SPLIT_ACCESSORIES:-java "$root/tools/SplitAccessories.java"} "$output"
${WIDEN_IMPORTS:-java "$root/tools/WidenImports.java"} "$output"
find "$output" -name '*.before-ruffle' -delete
