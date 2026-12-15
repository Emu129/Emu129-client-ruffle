#!/bin/sh
# Lance le client dans Ruffle. Réglages et sauvegardes vont dans le dossier personnel.
dossier=$(dirname "$(readlink -f "$0")")
donnees="${XDG_DATA_HOME:-$HOME/.local/share}/emu129"
mkdir -p "$donnees"
cd "$dossier/client" || exit 1
manquantes=$(ldd "$dossier/ruffle/ruffle" | awk '/not found/ { print $1 }')
if [ -n "$manquantes" ]; then
  echo "Bibliothèques manquantes, à installer avec le gestionnaire de paquets de ta distribution :" >&2
  echo "$manquantes" >&2
  exit 1
fi
# Serveur maison, si cette version en vise un : adresse directe, ou https:// à travers le relais.
serveur=127.0.0.1
[ ! -f serveur.txt ] || read -r serveur < serveur.txt
set --
case "$serveur" in
  http*)
    set -- "$dossier/relais/bin/java" -m relais/relais.Relais "$serveur"
    serveur=127.0.0.1 ;;
esac
# --spoof-url : ouvert comme simple fichier, le client refuse de démarrer (« paramètres de sécurité du lecteur Flash »).
exec "$@" "$dossier/ruffle/ruffle" \
  --config "$donnees/config" --save-directory "$donnees/sauvegardes" --cache-directory "$donnees/cache" \
  --socket-allow 127.0.0.1:450 --socket-allow 127.0.0.1:5555 --socket-allow 127.0.0.1:14500 --socket-allow 127.0.0.1:15555 \
  --socket-allow "$serveur:450" --socket-allow "$serveur:5555" --tcp-connections deny \
  --filesystem-access-mode allow --letterbox on --width 1100 --height 860 \
  --spoof-url http://127.0.0.1/client/loader.swf -PallowResize=true loader.swf
