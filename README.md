# OùT - HomeStock

Application de localisation d'objets à domicile pour un couple sur deux Pixel,
avec **recherche sémantique vocale** et **synchronisation temps réel** via un
backend auto-hébergé sur NAS.

- **Backend** : FastAPI + PostgreSQL/pgvector + service d'embeddings multilingue, le tout en Docker.
- **Android** : Kotlin + Jetpack Compose (Material 3, dark mode), MVVM + Hilt + Room, Retrofit + WebSocket, CameraX, SpeechRecognizer.

```
.
├── homestock-backend/    # API, base de données, embeddings (Docker)
└── homestock-android/    # Application Android (projet Gradle)
```

---

## 1. Backend — déploiement Docker sur NAS

Compatible Synology, QNAP, Unraid (tout hôte avec Docker + docker-compose).

### Prérequis
- Docker et Docker Compose.
- ~2 Go de RAM libre (le modèle d'embeddings est chargé en mémoire).
- Accès LAN entre le NAS et les téléphones.

### Étapes

```bash
cd homestock-backend
cp .env.example .env          # ajustez mot de passe + port (API_PORT, défaut 8080)
docker compose up -d --build
```

Le premier build télécharge le modèle
`sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2` (~120 Mo) et
l'intègre à l'image `homestock-embeddings`, qui fonctionne ensuite **100 % offline**.

### Vérification

```bash
curl http://<IP_DU_NAS>:8080/health        # -> {"status":"ok"}
curl http://<IP_DU_NAS>:8080/zones         # -> 21 zones pré-créées
```

Documentation interactive : `http://<IP_DU_NAS>:8080/docs`

### Conteneurs
| Conteneur | Rôle |
|-----------|------|
| `homestock-db` | PostgreSQL 15 + pgvector + pg_trgm |
| `homestock-embeddings` | Vectorisation (sentence-transformers), port interne 9000 |
| `homestock-ollama` | **Optionnel** (profil compose `local-llm`, arrêté par défaut) : LLM local (Llama 3.2 3B) du niveau d'analyse « local », déconseillé. Les analyses de vins passent par 1min.ai (`ONEMIN_API_KEY`, voir `.env.example`) |
| `homestock-api` | API REST + WebSocket, exposé sur `API_PORT` |

Au démarrage, l'API crée les tables et l'index GIN trigram, applique les
migrations idempotentes (`app/migrations.py`, jamais de suppression de données)
et insère les **21 zones** et les **18 catégories** par défaut. La recherche
sémantique fait un parcours exact (pas d'index approximatif : à l'échelle d'une
maison c'est rapide et aucun objet n'est manqué) ; une tâche de fond calcule les
vecteurs manquants dès que le service d'embeddings répond.

Tous les conteneurs redémarrent automatiquement (`restart: always`), leurs logs
sont limités (3 × 10 Mo) et Ollama, s'il est activé, est plafonné (`OLLAMA_MEM_LIMIT`,
`OLLAMA_CPUS`, voir `.env.example` — `OLLAMA_CPUS` ne doit pas dépasser le
nombre de cœurs du NAS).

### Réseau & sécurité
- Seul `homestock-api` est exposé sur le LAN (port `API_PORT`).
- Les téléphones se connectent en HTTP/WS clair sur le LAN privé (pas de TLS requis).
- **L'API n'a pas d'authentification et autorise toutes les origines (CORS `*`)** :
  c'est volontaire pour un usage privé à deux sur réseau local. **Ne l'exposez pas
  directement sur Internet.** Pour un accès distant, placez un reverse-proxy TLS
  avec authentification (Synology, Traefik…) devant l'API.

### Sauvegarde
- Les données vivent dans les volumes Docker `homestock-db-data` et `homestock-photos`
  (**ne jamais** les renommer, ni lancer `docker compose down -v` / `volume prune`).
- Sauvegarde complète nocturne, restauration, copie hors du NAS et clé de signature
  Android : voir **§ 5 ci-dessous**.
- Export/Import JSON également disponibles via l'app (Paramètres) ou les endpoints
  `GET /export` et `POST /import`. L'import refuse une base déjà peuplée ; utilisez
  `POST /import?replace=true` pour écraser les données existantes (une copie de
  l'état courant est d'abord écrite dans le volume photos,
  `/data/photos/_backups/pre-import-<date>.json` ; si elle échoue, l'import est annulé).

---

## 2. Application Android — compilation

### Prérequis
- Android Studio (Koala ou plus récent) **ou** un JDK 17 + le SDK Android.
- Les Pixel 8/9 (ou tout appareil **Android 11+ / API 30+**).

### Génération du wrapper Gradle (une seule fois)
Le dépôt ne versionne pas `gradle-wrapper.jar`. Ouvrez simplement le dossier
`homestock-android/` dans Android Studio (il configure le wrapper
automatiquement), ou en ligne de commande :

```bash
cd homestock-android
gradle wrapper --gradle-version 8.9   # nécessite un Gradle local
```

### Compilation de l'APK

```bash
cd homestock-android
./gradlew assembleDebug
# APK : app/build/outputs/apk/debug/app-debug.apk
```

Installez l'APK sur chaque Pixel (`adb install` ou copie directe).

### Premier lancement (wizard)
1. Saisir l'**IP du NAS** + le **port** (ex. `192.168.1.50` / `8080`), bouton « Tester la connexion ».
2. Saisir les **prénoms** des deux profils et choisir le profil courant.
3. Terminer : l'app synchronise les zones/objets et bascule sur l'écran principal.

---

## 3. Utilisation

- **Rechercher** (onglet 🔍) : tape ou dicte. La recherche est sémantique
  (« outil pour visser » trouve « tournevis ») via pgvector, fusionnée avec la
  recherche plein-texte française (Reciprocal Rank Fusion), déclenchée au fil de
  la frappe (debounce). La **localisation complète** est affichée en grand, en
  premier ; un badge rouge/orange signale les objets périmés / bientôt périmés.
- **Voix** : le micro dans la barre de recherche.
  - Question (« où sont mes chaussures d'hiver ? ») → recherche.
  - Commande (« range les chaussures dans le meuble sous l'escalier ») → pré-remplit
    le formulaire d'ajout (objet, zone par matching flou, emplacement, quantité).
- **Ajouter** (FAB +) : formulaire en 4 étapes (objet → localisation → détails → confirmation),
  photos via CameraX (compressées à 800 px avant upload), sous-formulaire vin si catégorie « cave à vins ».
  La saisie du nom **suggère les objets similaires existants** (réutilise leur catégorie/emplacement).
- **Modifier / supprimer** : depuis l'écran de détail d'un objet (le même stepper sert à l'édition).
- **Zones** (🏠) / **Catégories** (📂) : navigation, filtres et recherche texte dans une zone.
- **Cave à vins** : statistiques, filtres par type, bouton « Je débouche une bouteille ».
- **Paramètres** (⚙️) : NAS, profils, zones (ajout/renommage/activation), langue vocale,
  notifications d'expiration, mode debug (affiche les scores), export/import JSON.
- **Notifications** : un job WorkManager quotidien alerte des produits expirant sous 3 jours,
  même app fermée.
- **Retour haptique** sur les actions importantes (enregistrement, suppression, débouchage, voix).

### Synchronisation & offline
- Room est la **source de vérité locale** : l'app fonctionne hors-ligne.
- Un WebSocket persistant (reconnexion exponentielle) propage chaque changement entre
  les téléphones ; un point vert/rouge indique l'état de connexion.
- Les écritures faites hors-ligne sont mises en file et poussées à la reconnexion
  (résolution « last write wins » côté serveur).

---

## 4. Architecture technique

### Recherche hybride (backend)
1. La requête est vectorisée par le service embeddings (3 s max ; au-delà, la
   recherche continue sans la partie sémantique).
2. pgvector calcule la similarité cosinus (seuil `SEMANTIC_THRESHOLD`, 0.4 par défaut).
3. PostgreSQL full-text français (préfixes `to_tsquery`) et trigrammes `pg_trgm`
   (fautes de frappe) en parallèle, chacun isolé dans un SAVEPOINT : l'échec de
   l'un ne casse pas les autres.
4. Les trois classements sont fusionnés par **RRF** puis renvoyés triés.

À chaque sauvegarde d'objet, le vecteur est (re)généré à partir de
`nom + sous-catégorie + notes + catégorie`.

### Stack Android
`data/` (Room local, Retrofit/WebSocket remote, repository offline-first) ·
`domain/` (modèles, catégories) · `ui/` (Compose, navigation, écrans, thème) ·
`voice/` (SpeechRecognizer + parser NLP regex) · `di/` (Hilt).

---

## 5. Sauvegarde, restauration et clé de signature

> Les volumes Docker contiennent **le seul exemplaire** de l'inventaire et des photos.
> Une sauvegarde qui reste sur le NAS ne protège pas d'une panne du NAS : copiez-la ailleurs.

### Ce que fait `scripts/backup.sh`

Le script tourne **sur le NAS** (hôte Docker) et crée
`~/homestock-backups/AAAA-MM-JJ_HHMMSS/` :

| Fichier | Contenu |
|---------|---------|
| `homestock.dump` | `pg_dump -Fc` de la base, vérifié avec `pg_restore --list` (doit contenir la table `objets`) |
| `photos/` | copie du volume photos (`docker cp homestock-api:/data/photos`), y compris les instantanés `_backups/pre-import-*.json` |
| `env.backup` | copie du `.env` (contient le mot de passe de la base : dossier privé, `umask 077`) |
| `export.json` | `GET /export` (secours lisible ; simple avertissement si l'API est arrêtée) |
| `MANIFEST.txt` | date, taille et SHA-256 du dump, nombre de photos |

Le dossier est écrit en `.partial` puis renommé : une sauvegarde sans `.partial` est
complète. Après une sauvegarde **réussie**, les dossiers `AAAA-MM-JJ_*` de plus de
14 jours sont supprimés (jamais moins de 3 sauvegardes conservées, rien d'autre
n'est touché). Code retour ≠ 0 et message `ECHEC : …` si la base ou les photos
n'ont pas pu être sauvegardées.

Lancement manuel :

```sh
ssh -p 9222 tomflo@192.168.1.3
sh ~/homestock-backend/scripts/backup.sh
ls -l ~/homestock-backups/
```

Variables utiles : `BACKUP_ROOT` (dossier, défaut `~/homestock-backups`),
`KEEP_DAYS` (14), `KEEP_MIN` (3), `DOCKER` (défaut
`/Volume2/@apps/DockerEngine/dockerd/bin/docker`, sinon `docker` du PATH).

`scripts/3-deploy-nas.ps1` lance automatiquement cette sauvegarde **avant chaque
déploiement** et s'arrête si elle échoue (la base doit donc tourner pour déployer).

### Planifier une sauvegarde chaque nuit (TNAS)

**Option A — crontab** (une seule fois, en SSH sur le NAS) :

```sh
mkdir -p ~/homestock-backups
crontab -e
# ajouter cette ligne (tous les jours à 3 h 17) :
17 3 * * * /bin/sh $HOME/homestock-backend/scripts/backup.sh >> $HOME/homestock-backups/backup.log 2>&1
```

Vérifier le lendemain : `tail -n 20 ~/homestock-backups/backup.log` et
`ls ~/homestock-backups/`. L'utilisateur de la tâche doit pouvoir lancer `docker`
(le même que pour les déploiements).

**Option B — planificateur de TOS** : si `crontab` n'est pas disponible pour votre
utilisateur, ou s'il est réinitialisé après une mise à jour de TOS, créez une tâche
quotidienne dans le planificateur de tâches de TOS (Panneau de configuration,
intitulé selon la version) avec la commande :
`/bin/sh /home/tomflo/homestock-backend/scripts/backup.sh >> /home/tomflo/homestock-backups/backup.log 2>&1`
(adaptez `/home/tomflo` au résultat de `echo $HOME` sur le NAS).

### Copier les sauvegardes hors du NAS

Au moins une fois par semaine (règle 3-2-1 : 3 copies, 2 supports, 1 hors site).
Depuis Windows (PowerShell) :

```powershell
scp -O -P 9222 -r tomflo@192.168.1.3:homestock-backups/2026-12-20_031700 D:\Sauvegardes\homestock\
```

ou un disque USB / une application de synchronisation de TOS vers un autre support
ou un cloud. Les sauvegardes contiennent le `.env` : gardez-les privées.

### Restaurer

Dans une session SSH sur le NAS :

```sh
DOCKER=/Volume2/@apps/DockerEngine/dockerd/bin/docker
B=~/homestock-backups/AAAA-MM-JJ_HHMMSS        # la sauvegarde à restaurer

# 0. Sauvegarder d'abord l'état actuel, même abîmé (on pourra revenir en arrière)
sh ~/homestock-backend/scripts/backup.sh

# 1. Arrêter l'API : plus aucune écriture pendant la restauration
$DOCKER stop homestock-api

# 2. Vérifier que le dump est lisible
$DOCKER exec -i homestock-db pg_restore --list < "$B/homestock.dump" | head

# 3. Restaurer la base dans le conteneur en marche.
#    --clean --if-exists : remplace les tables actuelles par celles du dump.
#    --single-transaction : tout ou rien (en cas d'erreur, la base reste inchangée).
$DOCKER exec -i homestock-db pg_restore -U homestock -d homestock \
    --clean --if-exists --no-owner --single-transaction < "$B/homestock.dump"

# 4. Remettre les photos (fonctionne aussi conteneur arrêté)
$DOCKER cp "$B/photos/." homestock-api:/data/photos/

# 5. Seulement si le .env a été perdu (le mot de passe doit correspondre à la base)
#    cp "$B/env.backup" ~/homestock-backend/.env

# 6. Redémarrer et vérifier
$DOCKER start homestock-api
curl http://localhost:8080/health
curl -s http://localhost:8080/export | head -c 300
```

Remplacez `homestock` (utilisateur / base) si vous avez changé `POSTGRES_USER` /
`POSTGRES_DB` dans `.env`. Le dump conserve les identifiants : les téléphones se
resynchronisent normalement. Pour seulement **inspecter** une sauvegarde sans
toucher à la base en service, restaurez-la dans une base à part :

```sh
$DOCKER exec homestock-db createdb -U homestock homestock_verif
$DOCKER exec -i homestock-db pg_restore -U homestock -d homestock_verif --no-owner < "$B/homestock.dump"
$DOCKER exec homestock-db psql -U homestock -d homestock_verif -c "select count(*) from objets"
# puis, pour libérer la place : dropdb -U homestock homestock_verif  (JAMAIS « homestock » !)
```

Secours si le dump est inutilisable : `export.json` peut être réimporté avec
`curl -X POST -H "Content-Type: application/json" --data-binary @"$B/export.json" "http://localhost:8080/import?replace=true"`
(un instantané de l'état courant est écrit avant ; les identifiants sont renumérotés,
les téléphones devront tout resynchroniser ; les photos se restaurent comme à l'étape 4).

### ⚠️ Clé de signature de l'APK Android

L'APK est signé avec la clé de debug du PC de build :
`%USERPROFILE%\.android\debug.keystore` (créée automatiquement par le SDK Android).
Si ce fichier est perdu (nouveau PC, Windows réinstallé, dossier `.android`
supprimé), le prochain APK sera signé avec une **autre clé** : Android refusera la
mise à jour et il faudra **désinstaller l'app**, ce qui **efface la base locale du
téléphone, y compris les modifications faites hors ligne et pas encore
synchronisées**.

- Copiez ce fichier avec vos sauvegardes, hors du PC :
  `Copy-Item "$env:USERPROFILE\.android\debug.keystore" "D:\Sauvegardes\homestock\debug.keystore"`
- Sur un nouveau PC, remettez-le à `%USERPROFILE%\.android\debug.keystore` **avant** le
  premier build.
- Si une désinstallation est malgré tout nécessaire : vérifiez d'abord que chaque
  téléphone est synchronisé (point vert, plus rien en attente) et faites un export
  depuis Paramètres.
