// Télécharge tout ce que l'Uplauncher peut télécharger, et le vérifie comme lui :
//
//   node tools/check-game-files.mjs <adresse du site> [clé publique de l'Uplauncher]
//
// Avec la clé (uplauncher.pub), la signature de la liste est obligatoire.
import { createHash, createPublicKey, verify } from "node:crypto";
import { readFileSync } from "node:fs";

const [site, keyFile] = process.argv.slice(2);
const base = `${site.replace(/\/$/, "")}/game/`;
const sha256 = (data) => createHash("sha256").update(data).digest("hex");

async function get(url, headers = {}) {
  const response = await fetch(new URL(url, base), { headers });
  if (!response.ok) throw new Error(`${response.status} for ${response.url}`);
  return response;
}

async function fetchChecked({ url, size, sha256: expected }) {
  const data = Buffer.from(await (await get(url)).arrayBuffer());
  if (data.length !== size || sha256(data) !== expected) throw new Error(`Wrong content for ${url}`);
  return data;
}

/** Signature minisign (celle de Tauri) : deux octets d'algorithme, huit de numéro de clé, puis la signature Ed25519. */
function checkSignature(data, encodedSignature, encodedKey) {
  const lines = (encoded) => Buffer.from(encoded, "base64").toString("utf8").split("\n");
  const key = Buffer.from(lines(encodedKey)[1], "base64");
  const [, signatureLine, comment, commentSignature] = lines(encodedSignature);
  const signature = Buffer.from(signatureLine, "base64");
  if (!signature.subarray(2, 10).equals(key.subarray(2, 10))) throw new Error("The list is signed with another key");
  const publicKey = createPublicKey({ format: "jwk", key: { kty: "OKP", crv: "Ed25519", x: key.subarray(10).toString("base64url") } });
  const hashed = signature.subarray(0, 2).toString() === "ED";
  const signed = hashed ? createHash("blake2b512").update(data).digest() : data;
  const trusted = Buffer.concat([signature.subarray(10), Buffer.from(comment.replace(/^trusted comment: /, ""))]);
  if (!verify(null, signed, publicKey, signature.subarray(10))
      || !verify(null, trusted, publicKey, Buffer.from(commentSignature, "base64"))) throw new Error("Invalid signature");
}

/** Contenu d'un .tar, fichier par fichier, sans le garder en mémoire. */
async function* readTar(stream) {
  let pending = Buffer.alloc(0);
  const reader = stream[Symbol.asyncIterator]();
  const take = async (length) => {
    const chunks = [pending];
    let available = pending.length;
    while (available < length) {
      const { value, done } = await reader.next();
      if (done) throw new Error("Truncated archive");
      chunks.push(value);
      available += value.length;
    }
    const all = Buffer.concat(chunks);
    pending = all.subarray(length);
    return all.subarray(0, length);
  };
  while (true) {
    const header = await take(512);
    if (header.every((byte) => byte === 0)) return;
    const name = header.toString("utf8", 0, 100).replace(/\0.*/s, "");
    const size = parseInt(header.toString("latin1", 124, 135), 8);
    const data = await take(size);
    await take((512 - (size % 512)) % 512);
    yield [name, data];
  }
}

const manifestData = Buffer.from(await (await get("manifest.json")).arrayBuffer());
if (keyFile) {
  checkSignature(manifestData, await (await get("manifest.json.sig")).text(), readFileSync(keyFile, "utf8"));
  console.log("Signature OK");
}
const manifest = JSON.parse(manifestData);
const { client, platforms } = manifest;

const expected = new Map((await fetchChecked(client.list)).toString("utf8").trim().split("\n").map((line) => {
  const [hash, size, ...path] = line.split(" ");
  return [path.join(" "), { hash, size: Number(size) }];
}));
if (expected.size !== client.files) throw new Error(`${expected.size} files in the list, ${client.files} announced`);
await fetchChecked(client.config);

const archives = new Map(Object.values(platforms).flatMap(Object.values).map((archive) => [archive.url, archive]));
for (const archive of archives.values()) await fetchChecked(archive);
console.log(`Version ${manifest.version}: ${archives.size} components OK`);

// Un fichier seul, pris comme pour une mise à jour.
const [path, file] = [...expected].find(([name]) => name === "loader.swf");
await fetchChecked({ url: client.filesUrl + path, size: file.size, sha256: file.hash });

// Reprise d'un téléchargement interrompu : l'archive à partir du dernier fichier de la liste.
const [lastPath, last] = [...expected].at(-1);
const blocks = (size) => 512 + Math.ceil(size / 512) * 512;
const start = [...expected.values()].reduce((sum, { size }) => sum + blocks(size), 0) - blocks(last.size);
const resumed = await get(client.archive, { Range: `bytes=${start}-` });
if (resumed.status !== 206) throw new Error(`Resume refused: ${resumed.status}`);
const entries = [];
for await (const [name, data] of readTar(resumed.body)) entries.push(`${name} ${sha256(data)}`);
if (entries.join() !== `${lastPath} ${last.hash}`) throw new Error(`Wrong resumed archive: ${entries.join().slice(0, 200)}`);

for await (const [name, data] of readTar((await get(client.archive)).body)) {
  const file = expected.get(name);
  if (!file || file.size !== data.length || file.hash !== sha256(data)) throw new Error(`Wrong file in the archive: ${name}`);
  expected.delete(name);
}
if (expected.size) throw new Error(`${expected.size} files missing from the archive`);
console.log(`Archive OK, ${client.files} files`);
