# Client Dofus 1.29.1 pour Emu129, avec Ruffle

Construit le client avec [Ruffle](https://ruffle.rs) à la place de Flash Player, pour Windows, Mac (puces M et Intel)
et Linux, et une image Docker qui permet de jouer dans un navigateur.

> **Ce dépôt doit rester privé.** Le code ne contient aucun fichier d'Ankama, mais les exécutables et l'image publiés, si :
> ne les redistribue pas.

## Contenu

Le client vient du dépôt [Emu129-client](https://github.com/RawZ06/Emu129-client), récupéré par la CI. Ici :

- `patches/` et `outils/` : adaptations du client à Ruffle, appliquées par `outils/preparer.sh`.
- `installer/`, `mac/` et `linux/` : assemblage des versions de bureau.
- `web/` et `compose.yaml` : page, relais et image Docker du client navigateur.
- `ruffle.env` : version de Ruffle embarquée.

| Adaptation | Effet sous Ruffle |
|---|---|
| `patches/loader-chat-defilement.pl` | Le chat ne remonte plus en haut à chaque message. |
| `patches/core-message-carte.pl` | « Chargement de la carte » ne reste plus affiché après un changement de carte. |
| `outils/copier-polices.pl` | Polices d'origine (Verdana) au lieu d'Arial. |
| `outils/ElargirImports.java` | Cartes, objets et équipements visibles. |

## Accès de la CI à Emu129-client

La CI lit Emu129-client avec une clé de déploiement en lecture seule. À faire une fois :

1. Créer la paire de clés : `ssh-keygen -t ed25519 -C emu129-ci -f emu129-ci`, sans phrase de passe (Entrée deux fois).
2. Emu129-client, Settings, Deploy keys : ajouter le contenu de `emu129-ci.pub`, sans « Allow write access ».
3. Ce dépôt, Settings, Secrets and variables, Actions : créer `EMU129_CLIENT_KEY` avec le contenu de `emu129-ci`.
4. Supprimer les deux fichiers.

## Publier une version

```
git tag v1.0.0
git push origin v1.0.0
```

L'installateur `.exe`, le `.dmg` et l'archive Linux arrivent dans Releases, et l'image sur ghcr.io avec le même tag.
Chaque push sur `main` les construit aussi : fichiers dans les artefacts de la CI, gardés un jour, et image `latest`.

## Installer

Démarre d'abord le serveur Emu129, puis choisis la configuration **Local**. Elle vise `127.0.0.1` :
le serveur doit tourner sur la même machine que le client.

- **Windows** : lance `Emu129-Client-Ruffle-Setup-<version>.exe`. Il n'est pas signé, SmartScreen peut avertir.
- **Mac** : ouvre le `.dmg` et glisse « Dofus Emu129 » dans Applications. L'application n'est pas signée par Apple :
  au premier lancement macOS la bloque, il faut l'autoriser dans Réglages Système, Confidentialité et sécurité,
  « Ouvrir quand même ».
- **Linux** (x86_64) : extrais `Emu129-Client-Ruffle-Linux-<version>.tar.gz` et lance `./lancer.sh`. Il faut ALSA
  (`libasound2`) et, sous X11, `libxkbcommon-x11`, présents sur la plupart des distributions de bureau.

## Jouer dans un navigateur, avec Docker

L'image sert le client et relaie ses connexions vers le serveur. Elle est privée : connecte-toi d'abord avec
`docker login ghcr.io`, ton pseudo GitHub et un jeton personnel (classic) qui a le droit `read:packages`.

Serveur déjà lancé sur la même machine :

```
docker run -d --name emu129-client -p 127.0.0.1:8000:8000 --add-host host.docker.internal:host-gateway ghcr.io/rawz06/emu129-client-ruffle:latest
```

Puis ouvre http://localhost:8000/ et choisis la configuration **Local**. Pour lancer le serveur et le client ensemble,
utilise `compose.yaml`.

| Variable | Défaut | Rôle |
|---|---|---|
| `EMU_HOST` | `host.docker.internal` | Adresse du serveur Emu129, vue depuis le conteneur |
| `EMU_LOGIN_PORT` | `450` | Port de connexion |
| `EMU_GAME_PORT` | `5555` | Port de jeu |
| `EMU_HTTP_PORT` | `8080` | Port HTTP, pour les fichiers lang |
| `EMU_PUBLIC_ADDRESS` | `127.0.0.1` | Valeur de `emu.network.public-address` du serveur |
| `PORT` | `8000` | Port d'écoute dans le conteneur |

> La page n'a pas de mot de passe et contient les fichiers du jeu : garde `127.0.0.1:` devant le port, ou place
> devant elle un accès protégé, en HTTPS, si d'autres personnes doivent y jouer.
