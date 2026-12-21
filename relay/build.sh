#!/usr/bin/env bash
# Assemble le relais et le strict nécessaire de Java pour le lancer : rien à installer sur la machine du joueur.
#
#   relay/build.sh <sortie> [JDK de la machine visée, par défaut celui qui construit]
set -euo pipefail
output=$1 target=${2:-$JAVA_HOME}
[ -d "$target/jmods" ] || target="$target/Contents/Home"
here=$(cd "$(dirname "$0")" && pwd)
classes=$(mktemp -d)
trap 'rm -rf "$classes"' EXIT
"$JAVA_HOME/bin/javac" --release 21 -encoding UTF-8 -d "$classes" "$here/module-info.java" "$here/Relay.java" "$here/ClientUpdater.java" "$here/DesktopLogin.java"
separator=:
if [ "${RUNNER_OS:-}" = Windows ]; then
  separator=';'
  classes_path=$(cygpath -w "$classes") target=$(cygpath -w "$target")
else
  classes_path=$classes
fi
"$JAVA_HOME/bin/jlink" --module-path "$target/jmods$separator$classes_path" --add-modules relay \
  --strip-java-debug-attributes --no-header-files --no-man-pages --output "$output"
