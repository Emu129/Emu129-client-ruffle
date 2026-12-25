// Écrit ce que l'Uplauncher lit pour installer et mettre à jour le jeu :
//
//   node tools/game-manifest.mjs <client> <config.xml de bureau> <composants> <sortie> <version> <https://serveur>
//
//   files.txt       fichiers du client, une ligne chacun : empreinte SHA-256, taille, chemin (comme /client-manifest.txt)
//   manifest.json   version, adresse du serveur, et empreinte de tout le reste : c'est le seul fichier à signer
//   config.xml, *.tar.gz   copiés tels quels
//
// config.xml n'est pas dans files.txt : celui du site est réglé pour le navigateur, l'Uplauncher prend celui de bureau.
import { createHash } from "node:crypto";
import { copyFileSync, mkdirSync, readdirSync, readFileSync, statSync, writeFileSync } from "node:fs";
import { join } from "node:path";

// Système des archives de Ruffle et du lecteur Flash : la même pour les deux puces de Mac.
const PLAYERS = {
  "windows-x86_64": "windows-x86_64",
  "darwin-x86_64": "darwin-universal",
  "darwin-aarch64": "darwin-universal",
  "linux-x86_64": "linux-x86_64",
};
const DESKTOP_FILES = ["config.xml", "server.txt"];

const [client, config, components, output, version, server] = process.argv.slice(2);
if (!server) {
  console.error("usage: game-manifest.mjs <client> <desktop config.xml> <components> <output> <version> <https://server>");
  process.exit(2);
}
if (!/^https:\/\/[A-Za-z0-9.-]+(:[0-9]+)?\/?$/.test(server)) throw new Error(`Invalid server address: ${server}`);
mkdirSync(output, { recursive: true });

const sha256 = (path) => createHash("sha256").update(readFileSync(path)).digest("hex");
const describe = (name) => ({ url: name, size: statSync(join(output, name)).size, sha256: sha256(join(output, name)) });
const publish = (source, name) => {
  copyFileSync(source, join(output, name));
  return describe(name);
};

const files = readdirSync(client, { recursive: true, withFileTypes: true })
  .filter((entry) => entry.isFile())
  .map((entry) => join(entry.parentPath, entry.name).slice(join(client, "/").length).replaceAll("\\", "/"))
  .filter((path) => !DESKTOP_FILES.includes(path))
  .sort();
let totalSize = 0;
const lines = files.map((path) => {
  const { size } = statSync(join(client, path));
  totalSize += size;
  return `${sha256(join(client, path))} ${size} ${path}\n`;
});
writeFileSync(join(output, "files.txt"), lines.join(""));

const platforms = {};
const component = (name) => publish(join(components, `${name}.tar.gz`), `${name}.tar.gz`);
for (const [platform, players] of Object.entries(PLAYERS)) {
  platforms[platform] = {
    ruffle: component(`ruffle-${players}`),
    flash: component(`flash-${players}`),
    relay: component(`relay-${platform}`),
  };
}
const manifest = {
  format: 1,
  version,
  server: server.replace(/\/$/, ""),
  // Adresses relatives à celle de manifest.json. archive : tous les fichiers de la liste en un seul .tar, pour la
  // première installation ; ensuite, un fichier changé se prend dans filesUrl.
  client: {
    list: describe("files.txt"), files: files.length, totalSize, archive: "client.tar", filesUrl: "../client/",
    config: publish(config, "config.xml"),
  },
  platforms,
};
writeFileSync(join(output, "manifest.json"), `${JSON.stringify(manifest, null, 2)}\n`);
console.log(`Version ${version}: ${files.length} files, ${(totalSize / 1e6).toFixed(0)} MB`);
