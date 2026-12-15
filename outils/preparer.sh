#!/usr/bin/env bash
# Prépare le client pour Ruffle à partir du dépôt Emu129-client.
#
#   outils/preparer.sh <dépôt Emu129-client> <dossier de sortie>
#
# Le client d'origine n'est jamais modifié. Demande Perl et Java 17 ou plus.
set -euo pipefail
[ $# -eq 2 ] || { echo "usage : $0 <dépôt Emu129-client> <dossier de sortie>" >&2; exit 1; }
source=$1 sortie=$2
ici=$(cd "$(dirname "$0")/.." && pwd)
[ ! -e "$sortie" ] || { echo "$sortie existe déjà" >&2; exit 1; }

mkdir -p "$(dirname "$sortie")"
cp -R "$source/client" "$sortie"
rm -f "$sortie/Dofus.exe" "$sortie/dofus.dll" "$sortie/Dofus.html"    # remplacés par Ruffle

# Les patchs des deux dépôts en une fois : certains modifient le même fichier, à partir du même original.
patchs=$(mktemp -d)
trap 'rm -rf "$patchs"' EXIT
cp "$source/patches/"*.pl "$patchs/"
cp "$ici/patches/"*.pl "$patchs/"
perl "$patchs/appliquer.pl" "$sortie" --sans-sauvegarde
perl "$ici/outils/copier-polices.pl" "$sortie"
${ECLATER:-java "$ici/outils/EclaterAccessoires.java"} "$sortie"
${ELARGIR:-java "$ici/outils/ElargirImports.java"} "$sortie"
find "$sortie" -name '*.avant-ruffle' -delete
