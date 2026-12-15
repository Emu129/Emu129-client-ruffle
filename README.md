# Client Dofus 1.29.1 pour Emu129, avec Ruffle

Construit le client pour Windows et pour Mac (puces M et Intel) avec [Ruffle](https://ruffle.rs) à la place de Flash Player.

> **Ce dépôt doit rester privé.** Le code ne contient aucun fichier d'Ankama, mais les exécutables publiés, si :
> ne les redistribue pas.

## Contenu

Le client vient du dépôt [Emu129-client](https://github.com/RawZ06/Emu129-client), récupéré par la CI. Ici :

- `patches/` et `outils/` : adaptations du client à Ruffle, appliquées par `outils/preparer.sh`.
- `installer/` et `mac/` : installateur Windows et application Mac.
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

L'installateur `.exe` et le `.dmg` arrivent dans Releases. Chaque push sur `main` les construit aussi, dans les
artefacts de la CI, gardés un jour.

## Installer

Démarre d'abord le serveur Emu129, puis choisis la configuration **Local**. Elle vise `127.0.0.1` :
le serveur doit tourner sur la même machine que le client.

- **Windows** : lance `Emu129-Client-Ruffle-Setup-<version>.exe`. Il n'est pas signé, SmartScreen peut avertir.
- **Mac** : ouvre le `.dmg` et glisse « Dofus Emu129 » dans Applications. L'application n'est pas signée par Apple :
  au premier lancement macOS la bloque, il faut l'autoriser dans Réglages Système, Confidentialité et sécurité,
  « Ouvrir quand même ».
