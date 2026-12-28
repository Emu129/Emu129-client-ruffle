#!/usr/bin/env bash
# Assemble Ruffle, le lecteur Flash et le relais de chaque système, que l'Uplauncher télécharge à part du client :
#
#   tools/build-components.sh <dossier des icônes> <dossier de sortie>
#
#   ruffle-<système>.tar.gz, flash-<système>.tar.gz et relay-<système>.tar.gz, systèmes nommés comme dans Tauri (windows-x86_64…).
#
# Tout se fait sous Linux x86_64 : la publication du site n'attend pas une machine Windows ou Mac.
# À sources égales, les archives sont identiques octet pour octet : le joueur ne retélécharge que ce qui a changé.
set -euo pipefail
[ $# -eq 2 ] || { echo "usage: $0 <icons directory> <output directory>" >&2; exit 1; }
mkdir -p "$2"
icons=$(cd "$1" && pwd) output=$(cd "$2" && pwd)
cd "$(dirname "$0")/.."
source components.env
source ruffle.env
work=dist/components
rm -rf "$work"
mkdir -p "$work"

# download <variable du fichier> <adresse du dossier>
download() {
  local name=$1 expected=$1_SHA256
  name=${!name} expected=${!expected}
  curl -fsSL --retry 3 -o "$work/$name" "$2/$name"
  echo "$expected  $work/$name" | sha256sum -c --quiet
}

# pack <archive> <dossier> : ordre, dates et propriétaires fixes.
pack() {
  tar --sort=name --mtime=@0 --owner=0 --group=0 --numeric-owner -C "$2" -cf - . | gzip -9n > "$output/$1.tar.gz"
}

jdk_site="https://corretto.aws/downloads/resources/$JDK_VERSION"
pids=()
for jdk in JDK_LINUX_X64 JDK_WINDOWS_X64 JDK_MAC_X64 JDK_MAC_ARM64; do
  download "$jdk" "$jdk_site" & pids+=($!)
done
download CODESIGN "https://github.com/indygreg/apple-platform-rs/releases/download/$CODESIGN_RELEASE" & pids+=($!)
download ADOBE_WINDOWS "$ADOBE_URL/Windows" & pids+=($!)
download ADOBE_MAC "$ADOBE_URL/Macintosh" & pids+=($!)
download ADOBE_LINUX "$ADOBE_URL/Linux" & pids+=($!)
download GTK "$UBUNTU_URL/g/gtk%2b2.0" & pids+=($!)
download NSS "$UBUNTU_URL/n/nss" & pids+=($!)
download NSPR "$UBUNTU_URL/n/nspr" & pids+=($!)
for pid in "${pids[@]}"; do wait "$pid"; done
mkdir "$work/codesign"
tar -xzf "$work/$CODESIGN" -C "$work/codesign" --strip-components=1

# ---------- Relais ----------

extract_jdk() {    # <variable du fichier> <dossier>
  local archive="$work/${!1}"
  mkdir "$work/$2"
  case "$archive" in
    *.zip) 7z x -y -o"$work/$2" "$archive" >/dev/null ;;
    *) tar -xzf "$archive" -C "$work/$2" ;;
  esac
  rm "$archive"
  mv "$work/$2"/*/* "$work/$2/"
}
extract_jdk JDK_LINUX_X64 linux-x86_64
extract_jdk JDK_WINDOWS_X64 windows-x86_64
extract_jdk JDK_MAC_X64 darwin-x86_64
extract_jdk JDK_MAC_ARM64 darwin-aarch64
# jlink de ce JDK précis : celui de la machine de CI change sans prévenir, et le relais avec lui.
export JAVA_HOME="$PWD/$work/linux-x86_64"
pids=()
for platform in windows-x86_64 darwin-x86_64 darwin-aarch64 linux-x86_64; do
  {
    RUNNER_OS=Linux bash relay/build.sh "$work/relay-$platform" "$PWD/$work/$platform"
    pack "relay-$platform" "$work/relay-$platform"
  } & pids+=($!)
done
for pid in "${pids[@]}"; do wait "$pid"; done

# ---------- Ruffle ----------

# Version affichée dans les propriétés du .exe : celle de Ruffle, pas celle du client, qui change à chaque publication.
ruffle_version=$(echo "${RUFFLE_TAG#nightly-}" | sed 's/-0*/./g')
for system in WINDOWS MAC LINUX; do bash tools/download-ruffle.sh "$system" "$work/ruffle-$system"; done
brand() {    # <système> <programme> <sortie>
  mkdir -p "$(dirname "$work/$3")"
  perl tools/brand.pl "$work/ruffle-$1/$2" "$icons/dofus.ico" "$ruffle_version" "$work/$3"
}

# Tchat du 16/9, affiché dans une vue web par Ruffle (ruffle/web-chat.patch). Sans ce dossier, le jeu le dessine lui-même.
chat_page() {    # <dossier>
  mkdir -p "$work/$1"
  cp web/chat.js web/chat.css web/window/* "$work/$1/"
}

brand WINDOWS ruffle.exe windows/Dofus.exe
chat_page windows/chat
cp "$work/ruffle-WINDOWS/LICENSE.md" "$work/windows/"
pack ruffle-windows-x86_64 "$work/windows"

brand LINUX ruffle linux/dofus
cp "$work/ruffle-LINUX/LICENSE.md" "$icons/dofus.png" "$work/linux/"
pack ruffle-linux-x86_64 "$work/linux"

# Mac : une application, pour le nom et l'icône dans le Dock. Universelle, donc la même archive pour les deux puces.
contents=mac/Dofus.app/Contents
brand MAC Ruffle.app/Contents/MacOS/ruffle $contents/MacOS/Dofus
mkdir "$work/$contents/Resources"
cp "$work/ruffle-MAC/LICENSE.md" "$work/$contents/Resources/"
chat_page "$contents/Resources/chat"
sed "s|<string>0\.0\.0</string>|<string>$ruffle_version</string>|" mac/Info.plist > "$work/$contents/Info.plist"
grep -q "<string>$ruffle_version</string>" "$work/$contents/Info.plist"
# Icône .icns : un en-tête, puis l'image de 1024 x 1024 telle quelle (type ic10), que macOS réduit au besoin.
perl -e '
  local $/;
  open my $in, "<:raw", $ARGV[0] or die "$ARGV[0]: $!\n";
  my $png = <$in>;
  die "$ARGV[0] is not a 1024x1024 PNG\n" unless $png =~ /\A\x89PNG/ && unpack("x16 N", $png) == 1024;
  binmode STDOUT;
  print "icns", pack("N", length($png) + 16), "ic10", pack("N", length($png) + 8), $png;
' "$icons/dofus.png" > "$work/$contents/Resources/Dofus.icns"
# Signature locale, sans compte développeur Apple : obligatoire pour s'exécuter sur une puce M.
"$work/codesign/rcodesign" sign --entitlements-xml-file mac/entitlements.plist "$work/mac/Dofus.app" >/dev/null
if grep -q com.apple.security.app-sandbox "$work/$contents/MacOS/Dofus"; then
  echo "The Mac version of Ruffle is still sandboxed: it cannot read the game" >&2
  exit 1
fi
pack ruffle-darwin-universal "$work/mac"

# ---------- Lecteur Flash ----------

# Laissé tel quel, avec la signature d'Adobe.
mkdir -p "$work/flash-windows" "$work/flash-mac" "$work/flash-linux/lib/licenses" "$work/flash-packages"
cp "$work/$ADOBE_WINDOWS" "$work/flash-windows/flashplayer.exe"
pack flash-windows-x86_64 "$work/flash-windows"

# Programme Intel : une puce M le fait tourner avec Rosetta 2.
7z x -y -o"$work/flash-dmg" "$work/$ADOBE_MAC" "Flash Player/Flash Player.app" >/dev/null
mv "$work/flash-dmg/Flash Player/Flash Player.app" "$work/flash-mac/"
chmod -R u=rwX,go=rX "$work/flash-mac"
chmod 755 "$work/flash-mac/Flash Player.app/Contents/MacOS/Flash Player"
pack flash-darwin-universal "$work/flash-mac"

tar -xzf "$work/$ADOBE_LINUX" -C "$work/flash-linux" flashplayer
for package in "$GTK" "$NSS" "$NSPR"; do
  dpkg -x "$work/$package" "$work/flash-packages"
  name=${package%%_*}
  cp -L "$work/flash-packages/usr/share/doc/$name/copyright" "$work/flash-linux/lib/licenses/$name.txt"
done
# Le paquet de NSS range ses modules dans nss/, avec un lien à côté : seul le vrai fichier compte.
find "$work/flash-packages/usr/lib" -regextype posix-extended -not -lname 'nss/*' \
  -regex '.*/lib(gtk-x11|gdk-x11|nss|nspr|smime|ssl|plc|plds|softokn|freebl)[^/]*\.so[^/]*' -exec cp -a {} "$work/flash-linux/lib/" \;
pack flash-linux-x86_64 "$work/flash-linux"

rm -rf "$work"
ls -l "$output"
