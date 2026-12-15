#!/usr/bin/env bash
# Assemble le relais et le strict nécessaire de Java pour le lancer : rien à installer sur la machine du joueur.
#
#   relais/construire.sh <sortie> [JDK de la machine visée, par défaut celui qui construit]
set -euo pipefail
sortie=$1 cible=${2:-$JAVA_HOME}
[ -d "$cible/jmods" ] || cible="$cible/Contents/Home"
ici=$(cd "$(dirname "$0")" && pwd)
classes=$(mktemp -d)
trap 'rm -rf "$classes"' EXIT
"$JAVA_HOME/bin/javac" --release 21 -encoding UTF-8 -d "$classes" "$ici/module-info.java" "$ici/Relais.java"
separateur=:
if [ "${RUNNER_OS:-}" = Windows ]; then
  separateur=';'
  classes_java=$(cygpath -w "$classes") cible=$(cygpath -w "$cible")
else
  classes_java=$classes
fi
"$JAVA_HOME/bin/jlink" --module-path "$cible/jmods$separateur$classes_java" --add-modules relais \
  --strip-java-debug-attributes --no-header-files --no-man-pages --output "$sortie"
