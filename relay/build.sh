#!/usr/bin/env bash
# Assemble le relais et le strict nécessaire de Java pour le lancer : rien à installer sur la machine du joueur.
#
#   relay/build.sh <sortie> [JDK de la machine visée, par défaut celui qui construit]
set -euo pipefail
output=$1 target=${2:-$JAVA_HOME}
[ -d "$target/bin" ] || target="$target/Contents/Home"
here=$(cd "$(dirname "$0")" && pwd)
classes=$(mktemp -d)
trap 'rm -rf "$classes"' EXIT
"$JAVA_HOME/bin/javac" --release 25 -encoding UTF-8 -d "$classes" "$here/module-info.java" "$here/Relay.java" "$here/ClientUpdater.java" "$here/DesktopLogin.java"
classes_path=$classes
if [ "${RUNNER_OS:-}" = Windows ]; then classes_path=$(cygpath -w "$classes"); fi
# Depuis Java 24, un JDK peut venir sans son dossier jmods : son propre jlink sait alors se servir du JDK lui-même.
jlink="$target/bin/jlink" module_path=$classes_path
# JDK d'un autre système (tools/build-components.sh) : son jlink ne se lance pas ici, celui de JAVA_HOME lit ses jmods.
if ! "$jlink" --version >/dev/null 2>&1; then
  [ -d "$target/jmods" ] || { echo "No usable jlink and no jmods in $target" >&2; exit 1; }
  jlink="$JAVA_HOME/bin/jlink" module_path="$target/jmods:$classes_path"
fi
"$jlink" --module-path "$module_path" --add-modules relay \
  --strip-java-debug-attributes --no-header-files --no-man-pages --output "$output"
