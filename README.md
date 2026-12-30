# Client Dofus 1.29.1 pour Emu129, avec Ruffle

Construit le client avec [Ruffle](https://ruffle.rs) à la place de Flash Player, dans une image Docker qui permet de jouer
dans un navigateur et qui donne à l'[Uplauncher](https://github.com/Emu129/Emu129-Uplauncher) les fichiers du jeu qu'il
installe sur Windows, Mac (puces M et Intel) et Linux.

> **Ce dépôt doit rester privé.** Le code ne contient aucun fichier d'Ankama, mais l'image publiée, si :
> ne la redistribue pas.

## Contenu

Le client vient du dépôt [Emu129-client](https://github.com/Emu129/Emu129-client), récupéré par la CI. Ici :

- `patches/` et `tools/` : adaptations du client à Ruffle, appliquées par `tools/prepare.sh` avec celles d'Emu129-client
  (ses patchs `.pl`, son `apply.pl` et ses classes `patches/sources`, recompilées par FFDec).
- `mac/` : description et droits de l'application Mac de Ruffle.
- `relay/` : relais du jeu installé vers un serveur hébergé derrière HTTPS. Avec `--serve`, il tourne
  seul, pour l'Uplauncher, qui lance lui-même les fenêtres du jeu.
- `web/` et `compose.yaml` : page, relais et image Docker du client navigateur.
- `tools/ExportImages.java` : dessins des objets, monstres, classes, métiers et blasons en WebP, pour les pages du site
  (`/images/items/<type>/<numéro>.webp`, `/images/artworks/<numéro>.webp`…). Faits à la construction, ils ne sont que
  dans l'image.
- `ruffle.env` : version de Ruffle embarquée. `ruffle/` : patchs de son code (voir « Ruffle optimisé »).
- `components.env`, `uplauncher.pub` et `tools/game-*`, `tools/build-components.sh`, `tools/check-game-files.mjs` : fichiers
  du jeu pour l'Uplauncher.

| Adaptation | Effet sous Ruffle |
|---|---|
| `patches/loader-chat-scroll.pl` | Le chat ne remonte plus en haut à chaque message. |
| `patches/core-map-message.pl` | « Chargement de la carte » ne reste plus affiché après un changement de carte. |
| `patches/loader-display-queue.pl` | Les fenêtres s'ouvrent sans figer le jeu. |
| `tools/SplitAccessories.java`, `patches/loader-accessories.pl` | Un personnage ne charge que les équipements qu'il porte, au lieu de tous ceux du jeu. Sans cela, la mémoire se remplit jusqu'au plantage. |
| `tools/copy-fonts.pl` | Polices d'origine (Verdana) au lieu d'Arial. |
| `tools/WidenImports.java` | Cartes et objets visibles. |
| `tools/brand.pl` | Nom et icône de Dofus à la place de ceux de Ruffle, dans le jeu installé par l'Uplauncher. |
| `web/index.html` (touches Maj et Ctrl) | Navigateur : Maj ou Ctrl ne reste plus enfoncé quand la page perd la main pendant que la touche est tenue. Avant, chaque clic devenait Maj + clic (objet inséré dans le tchat) ou Ctrl + clic. À chaque clic, la page envoie à Ruffle le relâchement des touches que le navigateur ne voit pas tenues. |
| `web/chat.js`, `web/chat.css` | Navigateur : le tchat de l'affichage « Moderne (16/9) » est dessiné par la page, en HTML, à côté du jeu, comme dans l'application de Dofus Retro (EMU129-306). Le jeu garde la logique : il envoie ses messages à `chat-panel/send` et demande le prochain geste du joueur à `chat-panel/receive`, deux adresses que la page intercepte, sans réseau. Avant l'entrée en jeu, le panneau est vide et sa saisie est inactive (EMU129-344). En 4/3, le jeu dessine lui-même le tchat. |
| `web/window/`, `ruffle/web-chat.patch` | Jeu installé, sous Windows et Mac : le même tchat, dans une vue web (WebView2, WKWebView) que Ruffle pose à côté du jeu (EMU129-311). Elle ne s'ouvre qu'en « Moderne (16/9) ». La page est dans le dossier `chat` de Ruffle ; sans elle, sans vue web ou sous Linux, le jeu dessine lui-même le tchat. |
| `web/index.html` (fenêtre active) | Navigateur : le jeu sait quand sa fenêtre passe en arrière-plan, pour les options « Comportement en arrière-plan » reprises de Dofus Retro. |

## Ruffle optimisé

Le jeu n'utilise pas les archives officielles de Ruffle, mais la version `RUFFLE_TAG` de `ruffle.env` avec les patchs de
`ruffle/` :

| `ruffle/performance.patch` | Effet |
|---|---|
| Gestionnaires de souris et d'image | Ruffle ne les cherche plus à chaque image sur des milliers d'éléments qui n'en ont pas. |
| Objet sous la souris | Cherché une fois par image, au lieu de plusieurs. |
| Fichiers chargés | Un sprite ou une carte qui ne sert plus est libéré. Avant, chacun restait en mémoire jusqu'à la fermeture du jeu. |

`ruffle/web-chat.patch` ajoute la fonctionnalité `web_chat` de Ruffle Desktop : le tchat du 16/9 dans une vue web. Elle n'est
construite que pour Windows et Mac.

La CI « Ruffle » (`.github/workflows/ruffle.yml`) construit ces archives et les publie dans la Release `RUFFLE_RELEASE`,
qui ne change plus ensuite. Pour changer un patch ou de version de Ruffle :

1. Dans une copie de Ruffle au tag `RUFFLE_TAG`, faire la modification, lancer `cargo test -p tests`, puis `git diff` vers
   `ruffle/<nom>.patch`, avec des fins de ligne Unix.
2. Augmenter le dernier numéro de `RUFFLE_RELEASE`, pousser la branche et attendre la CI « Ruffle ».
3. Copier dans `ruffle.env` les empreintes affichées dans le résumé de cette CI.

## Tests

Le relais (`relay/`) et le serveur de la page (`web/`) ont leurs tests dans `test/`, lancés par la CI
avant toute publication (Java 25 et Maven) :

```sh
node --test test/web/*.test.mjs              # règles du tchat du 16/9 (web/chat.js)
mvn verify                                   # tests et couverture (rapport : target/site/jacoco)
mvn test-compile pitest:mutationCoverage     # tests de mutation (rapport : target/pit-reports)
```

`pom.xml` ne sert qu'à cela et porte deux seuils, qui font échouer la CI : 93 % de lignes couvertes et 90 % de mutants
tués. Les fenêtres du relais (progression de la mise à jour, question et attente de la connexion par Authelia) et
l'ouverture du navigateur n'y sont pas mesurées : rien ne s'affiche dans la CI. Le relais assemblé est, lui, essayé sur
Windows, Mac et Linux, et l'image dans son conteneur.

## Accès de la CI à Emu129-client

La CI lit Emu129-client avec une clé de déploiement en lecture seule. À faire une fois :

1. Créer la paire de clés : `ssh-keygen -t ed25519 -C emu129-ci -f emu129-ci`, sans phrase de passe (Entrée deux fois).
2. Emu129-client, Settings, Deploy keys : ajouter le contenu de `emu129-ci.pub`, sans « Allow write access ».
3. Ce dépôt, Settings, Secrets and variables, Actions : créer `EMU129_CLIENT_KEY` avec le contenu de `emu129-ci`.
4. Supprimer les deux fichiers.

## Reconstruire quand Emu129-client change

Le client vient d'Emu129-client : sans reconstruction ici, ses changements (patchs, `menuadmin.xml`…) n'arrivent ni
chez les joueurs de l'Uplauncher ni sur le site. La CI d'Emu129-client lance donc celle-ci, avec publication, à chaque push
sur son `main`. Elle a besoin d'un jeton, à créer une fois :

1. GitHub, Settings, Developer settings, Personal access tokens, Fine-grained tokens : « Generate new token ».
   Resource owner : l'organisation `Emu129`. Repository access : seulement `Emu129-client-ruffle`.
   Permissions : **Actions**, « Read and write ». Rien d'autre.
2. Emu129-client, Settings, Secrets and variables, Actions : créer `RUFFLE_BUILD_TOKEN` avec ce jeton.

Sans ce secret, la CI d'Emu129-client affiche un avertissement et il faut lancer la construction à la main : Actions,
Build, « Run workflow » sur `main`, sans version.

## Publier une version

Un push sur `main` ne met rien en ligne : la CI construit et essaie l'image, publiée seulement sous `sha-<commit>`. Une
version se publie avec le serveur, sous le même numéro : voir « Publier une version » dans le README
d'[Emu129](https://github.com/Emu129/Emu129). Pour ce dépôt, c'est Actions, Build, « Run workflow », avec le numéro
(`1.2.0`) : l'image part sur ghcr.io avec `v1.2.0` et `latest`, est déployée, puis le tag est posé sur le commit. Le
navigateur et l'Uplauncher prennent la nouvelle version tout seuls ; l'Uplauncher ne télécharge que les fichiers changés.

- `client_ref` choisit un autre commit d'Emu129-client que `main`, pour un correctif urgent qui n'embarque pas le reste.
- Le client affiche au démarrage ce numéro et le build, qui est le numéro de l'exécution de la CI.
- **Retour arrière** : Actions, Rollback, « Run workflow », avec une version déjà publiée. Rien n'est reconstruit et
  l'Uplauncher revient à cette version comme pour une mise à jour.

Les Releases ne reçoivent plus de version du jeu depuis EMU129-110 : l'Uplauncher remplace l'installateur `.exe`, le `.dmg`
et l'archive Linux. Les anciennes y restent, et les clients déjà installés continuent de se mettre à jour (voir « Anciens
clients de bureau »).

## Viser un serveur maison

Pour jouer sur un serveur qui tourne sur une autre machine, crée la variable `SERVER_ADDRESS` dans ce dépôt :
Settings, Secrets and variables, Actions, onglet Variables. Valeur : l'adresse IPv4 fixe de cette machine, par exemple
`192.168.1.50`. Le jeu installé par l'Uplauncher propose alors deux serveurs dans **Perso** : **En ligne** (cette adresse) et **Local**.
Les ports attendus sont 450, 5555 (un port de plus par autre serveur de jeu) et 8080.

Si le serveur est hébergé derrière HTTPS avec l'image du client navigateur (Dokploy, Traefik), mets plutôt l'adresse de
cette page, par exemple `https://jeu.exemple.fr`. Le client passe alors par un petit relais, lancé et arrêté avec lui,
qui utilise le même chemin que la version navigateur : seul le port 443 sert, et tout est chiffré. Il suffit de choisir
**Perso**, puis **En ligne**. En cas de souci, le relais écrit `emu129-relay.log` dans le dossier temporaire de l'ordinateur, sans effacer les lancements précédents.

## Anciens clients de bureau

Les installateurs publiés dans Releases jusqu'à EMU129-110 ne sont plus construits. Ceux que des joueurs ont encore
utilisent leur propre copie de `relay/`, et le site doit garder pour eux `/client-manifest.txt`, `/client/` et
`/desktop-login/`. La CI vérifie toujours leur mise à jour.

### Connexion par Authelia

Si le serveur propose la connexion par Authelia (réglage `emu.web.oidc` d'Emu129), une petite fenêtre demande au
lancement : « Se connecter avec Authelia » ou « Mot de passe du jeu ». Avec Authelia, le navigateur s'ouvre sur la page
`/desktop-login/` du site ; une fois connecté, le site renvoie au relais (sur `127.0.0.1`, port pris au hasard, `state`
aléatoire) le nom du compte et un jeton à usage unique, et le client se lance directement sur la liste des personnages,
comme la page `/play`. Annuler, attendre plus de cinq minutes ou choisir le mot de passe ouvre l'écran de connexion
habituel. Le jeton ne sert qu'une fois : après une déconnexion, relancer le client. Code : `relay/DesktopLogin.java`.

### Mise à jour automatique

Avec une adresse en `https://`, le client de bureau se met à jour tout seul à chaque lancement, sans réinstaller : il
récupère les fichiers du jeu de la version navigateur (`/client-manifest.txt` sur le site), donc la dernière version de
`main` déployée sur Dokploy. Seuls les fichiers modifiés sont téléchargés et vérifiés, puis mis en place ensemble ; une
petite fenêtre montre la progression. Sans réseau, ou si la mise à jour échoue, le jeu se lance tel quel.

- `config.xml` et `server.txt` restent ceux de la version installée : ils décrivent ses serveurs.
- Ruffle et le relais ne sont pas concernés : pour eux, il faut toujours installer une nouvelle version.
- Sur Mac, l'application n'est pas modifiée : le client mis à jour vit dans `~/Library/Application Support/Emu129/client`,
  recopié depuis l'application quand elle change de version.
- Sous Linux, le dossier extrait doit être modifiable par le joueur, sinon le jeu se lance sans mise à jour.

## Fichiers pour l'Uplauncher

L'[Uplauncher](https://github.com/Emu129/Emu129-Uplauncher) installe le jeu depuis le site, jamais depuis Releases.
L'image les sert sous `/game/`, et chaque publication les renouvelle :

| Adresse | Contenu |
|---|---|
| `manifest.json` | Version, adresse du serveur, taille et empreinte SHA-256 de tout ce qui suit |
| `manifest.json.sig` | Signature de `manifest.json`, faite avec la clé de l'Uplauncher |
| `files.txt` | Fichiers du client : empreinte, taille, chemin. Chacun se télécharge sous `/client/` |
| `client.tar` | Tous ces fichiers en un seul téléchargement, pour la première installation. Accepte la reprise (`Range`) au début de chaque fichier |
| `config.xml` | Celui du client de bureau. Celui de `/client/` est réglé pour le navigateur |
| `ruffle-<système>.tar.gz`, `relay-<système>.tar.gz` | Ruffle et le relais, pour Windows, Mac et Linux |
| `flash-<système>.tar.gz` | Le lecteur Flash d'Adobe, téléchargé seulement par les joueurs qui le choisissent. Il lit les mêmes fichiers du client |

Ruffle, le lecteur Flash et le relais sont assemblés sous Linux pour tous les systèmes (`tools/build-components.sh`), avec le JDK et les lecteurs fixés dans
`components.env`. Tant que rien ne change, leurs archives restent identiques : le joueur ne les retélécharge pas.

La signature demande deux secrets dans ce dépôt (Settings, Secrets and variables, Actions), les mêmes que dans
Emu129-Uplauncher : `TAURI_SIGNING_PRIVATE_KEY` et `TAURI_SIGNING_PRIVATE_KEY_PASSWORD`. Sans eux, la CI affiche un
avertissement et la liste n'est pas signée : l'Uplauncher la refuse. `uplauncher.pub` est la clé publique correspondante.

Pour vérifier ce qui est en ligne : `node tools/check-game-files.mjs https://<site> uplauncher.pub`.

## Installer

Avec l'[Uplauncher](https://github.com/Emu129/Emu129-Uplauncher), à télécharger sur la page « Télécharger » du site.

## Jouer dans un navigateur, avec Docker

L'image sert le client et relaie ses connexions vers le serveur. Elle est privée : connecte-toi d'abord avec
`docker login ghcr.io`, ton pseudo GitHub et un jeton personnel (classic) qui a le droit `read:packages`.

Serveur déjà lancé sur la même machine :

```
docker run -d --name emu129-client -p 127.0.0.1:8000:8000 --add-host host.docker.internal:host-gateway ghcr.io/emu129/emu129-client-ruffle:latest
```

Puis ouvre http://localhost:8000/ et choisis **Perso**, **En ligne** : c'est le serveur relié à la page.

| Variable | Défaut | Rôle |
|---|---|---|
| `EMU_HOST` | `host.docker.internal` | Adresse du serveur Emu129, vue depuis le conteneur |
| `EMU_LOGIN_PORT` | `450` | Port de connexion |
| `EMU_GAME_PORT` | `5555` | Port de jeu ; un par serveur de jeu, séparés par des virgules (`5555,5556`). `jeu:5555` pour un serveur de jeu ailleurs que `EMU_HOST` |
| `EMU_HTTP_PORT` | `8080` | Port HTTP, pour les fichiers lang |
| `EMU_PUBLIC_ADDRESS` | `127.0.0.1` | Valeur de `emu.network.public-address` du serveur |
| `PORT` | `8000` | Port d'écoute dans le conteneur |
| `TRUSTED_PROXIES` | `10.0.1.0/24` | Adresses ou réseaux des proxys placés devant la page (Traefik, le site), séparés par des virgules. Eux seuls sont crus quand ils donnent l'adresse du joueur (`X-Forwarded-For`). Par défaut, le réseau `dokploy-network` |

Le relais annonce au serveur l'adresse de chaque joueur (première ligne `PROXY …` de la connexion). Il faut donc un serveur
Emu129 qui la comprend (EMU129-307) : mets toujours le serveur à jour avant ce client. Le serveur ne la croit que si ce
conteneur est dans son réglage `EMU_NETWORK_TRUSTEDRELAYS`.

> La page n'a pas de mot de passe et contient les fichiers du jeu : ne l'ouvre pas sur Internet. Le `127.0.0.1:` devant
> le port la réserve à cette machine ; pour les autres appareils, voir « Serveur maison ».

Derrière le site (Emu129-site, page `/play`), un joueur déjà connecté sur le site entre en jeu sans ressaisir ses
identifiants : la page demande au serveur un jeton à usage unique (`POST /api/session/play-token`, avec le cookie de
session du site), valable cinq minutes, et le passe au client avec le nom du compte. Le client vise directement **Perso**,
**En ligne** et envoie ce jeton à la place du mot de passe. Sans session sur le site, ou servie seule comme ici, la page
garde l'écran de connexion habituel. Le mot de passe ne passe jamais par la page.

La page limite le jeu à 60 images par seconde et réserve d'avance 512 Mo de mémoire pour Ruffle (`web/index.html`). Les
fichiers du client portent un numéro de version dans leur adresse : le navigateur les garde, et les redemande seulement
après une mise à jour. Si tu changes des fichiers à la main, redémarre le serveur de la page, qui calcule ce numéro au démarrage.

### Plusieurs serveurs de jeu

Un deuxième serveur de jeu a son propre port, choisi dans les réglages d'Emu129 (`emu.servers`), par exemple 5556 :

1. Mets `EMU_GAME_PORT=5555,5556` au client navigateur. Il n'atteint que ces ports : tout autre est refusé.
   Si chaque serveur a son conteneur, ajoute son nom : `EMU_GAME_PORT=emu129-game:5555,emu129-fast:5556`.
2. Avec un site derrière HTTPS (Dokploy, Traefik), rien d'autre à ouvrir : le navigateur et le jeu installé passent par
   le port 443. Le port 5556 doit seulement être joignable depuis le conteneur du client, par le réseau Docker.
3. Sur un serveur maison, ajoute `"5556:5556"` aux `ports` du serveur dans `compose.yaml` : le jeu installé s'y
   connecte directement.

Le relais du jeu installé ouvre de lui-même un port local par serveur de jeu ; il n'y a rien à y régler. Un jeu installé
avant cette version ne peut entrer que sur le premier serveur, jusqu'à sa mise à jour.

## Serveur maison

`compose.yaml` lance le serveur et le client navigateur sur une machine toujours allumée. Tous les appareils du même
réseau peuvent alors jouer avec les mêmes comptes et personnages.

1. Donne une adresse IPv4 fixe à la machine (réservation DHCP dans la box).
2. Copies-y `compose.yaml`, `.env.example` renommé en `.env`, et le dossier `client/data/maps` d'Emu129-client.
3. Remplis `.env`, puis lance `docker login ghcr.io` et `docker compose up -d`.
4. Sur chaque appareil, ouvre `http://<adresse>:8000/` et choisis **Perso**, **En ligne**.

| Réglage du serveur | Variable d'environnement |
|---|---|
| Adresse donnée aux clients (IPv4) | `EMU_NETWORK_PUBLICADDRESS` |
| Nom affiché | `EMU_SERVER_NAME` |
| Premier compte | `EMU_DEFAULTACCOUNT_USERNAME`, `EMU_DEFAULTACCOUNT_PASSWORD` |
| Message de bienvenue | `EMU_GAME_WELCOMEMESSAGE` |

Depuis l'extérieur, n'ouvre pas ces ports sur la box : le jeu n'est pas chiffré. Passe par un VPN comme Tailscale ou
WireGuard, et mets dans `SERVER_ADDRESS` l'adresse de la machine dans ce VPN.
