#!/bin/sh
# Lance le client dans Ruffle. Réglages et sauvegardes vont dans le dossier personnel.
here=$(dirname "$(readlink -f "$0")")
data="${XDG_DATA_HOME:-$HOME/.local/share}/emu129"
mkdir -p "$data"
# Versions 1.0.x : les sauvegardes étaient dans « sauvegardes ».
[ -d "$data/saves" ] || [ ! -d "$data/sauvegardes" ] || mv "$data/sauvegardes" "$data/saves"
cd "$here/client" || exit 1
missing=$(ldd "$here/ruffle/dofus" | awk '/not found/ { print $1 }')
if [ -n "$missing" ]; then
  echo "Missing libraries, install them with the package manager of your distribution:" >&2
  echo "$missing" >&2
  exit 1
fi
# Entrée du menu des applications : c'est d'elle que viennent le nom et l'icône de la fenêtre sous Wayland.
applications="${XDG_DATA_HOME:-$HOME/.local/share}/applications"
mkdir -p "$applications"
cat > "$applications/org.emu129.dofus.desktop" <<END
[Desktop Entry]
Type=Application
Name=Dofus
Exec="$here/launch.sh"
Icon=$here/dofus.png
Categories=Game;
StartupWMClass=org.emu129.dofus
END
# Serveur maison, si cette version en vise un : adresse directe, ou https:// à travers le relais.
server=127.0.0.1
[ ! -f server.txt ] || read -r server < server.txt
set --
case "$server" in
  http*)
    set -- "$here/relay/bin/java" -m relay/relay.Relay "$server"
    server=127.0.0.1 ;;
esac
# --spoof-url : ouvert comme simple fichier, le client refuse de démarrer (« paramètres de sécurité du lecteur Flash »).
exec "$@" "$here/ruffle/dofus" \
  --config "$data/config" --save-directory "$data/saves" --cache-directory "$data/cache" \
  --socket-allow 127.0.0.1:450 --socket-allow 127.0.0.1:5555 --socket-allow 127.0.0.1:14500 --socket-allow 127.0.0.1:15555 \
  --socket-allow "$server:450" --socket-allow "$server:5555" --tcp-connections deny \
  --filesystem-access-mode allow --no-gui --letterbox on --width 1100 --height 860 \
  --spoof-url http://127.0.0.1/client/loader.swf -PallowResize=true loader.swf
