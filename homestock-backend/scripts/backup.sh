#!/bin/sh
# =============================================================================
# HomeStock — sauvegarde complète, à lancer SUR LE NAS (hôte Docker).
#
#   sh ~/homestock-backend/scripts/backup.sh
#
# Crée  $BACKUP_ROOT/AAAA-MM-JJ_HHMMSS/ contenant :
#   homestock.dump   pg_dump -Fc de la base (vérifié avec pg_restore --list)
#   photos/          copie du volume photos (docker cp depuis homestock-api)
#   env.backup       copie du .env (mot de passe de la base !)
#   export.json      GET /export de l'API (secours lisible, best effort)
#   MANIFEST.txt     résumé (tailles, nombre de photos, sha256 du dump)
#
# Puis supprime les sauvegardes de plus de KEEP_DAYS jours (uniquement des
# dossiers AAAA-MM-JJ_* directement dans BACKUP_ROOT, jamais moins de
# KEEP_MIN sauvegardes), et seulement si la sauvegarde du jour a réussi.
#
# Code retour : 0 = OK, 1 = échec (la base ou les photos n'ont pas pu être
# sauvegardées). Un /export indisponible (API arrêtée) n'est qu'un
# avertissement : le dump est la sauvegarde de référence.
#
# Variables surchargeables (environnement) :
#   DOCKER        binaire docker (défaut : celui du TNAS, sinon `docker`)
#   BACKUP_ROOT   dossier des sauvegardes (défaut : ~/homestock-backups)
#   BACKEND_DIR   dossier du backend (défaut : dossier parent de ce script)
#   KEEP_DAYS     rétention en jours (défaut : 14)
#   KEEP_MIN      nombre minimal de sauvegardes conservées (défaut : 3)
#   DB_CONTAINER  (défaut : homestock-db)   API_CONTAINER (défaut : homestock-api)
#   API_URL       (défaut : http://localhost:$API_PORT, API_PORT lu dans .env)
# =============================================================================
set -u
umask 077   # les sauvegardes contiennent le .env (mot de passe)

log()  { printf '%s [backup] %s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "$*"; }
warn() { printf '%s [backup] ATTENTION : %s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "$*" >&2; }
die()  {
    printf '%s [backup] ECHEC : %s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "$*" >&2
    exit 1
}

# --- Docker ------------------------------------------------------------------
DOCKER="${DOCKER:-/Volume2/@apps/DockerEngine/dockerd/bin/docker}"
if [ ! -x "$DOCKER" ]; then
    if command -v docker >/dev/null 2>&1; then
        DOCKER="$(command -v docker)"
    else
        die "binaire docker introuvable (ni $DOCKER ni 'docker' dans le PATH). Définissez DOCKER=/chemin/vers/docker"
    fi
fi

# --- Chemins -------------------------------------------------------------------
SCRIPT_DIR="$(cd "$(dirname "$0")" 2>/dev/null && pwd)" || die "dossier du script introuvable"
BACKEND_DIR="${BACKEND_DIR:-$(dirname "$SCRIPT_DIR")}"
ENV_FILE="$BACKEND_DIR/.env"
BACKUP_ROOT="${BACKUP_ROOT:-${HOME:-}/homestock-backups}"
KEEP_DAYS="${KEEP_DAYS:-14}"
KEEP_MIN="${KEEP_MIN:-3}"
DB_CONTAINER="${DB_CONTAINER:-homestock-db}"
API_CONTAINER="${API_CONTAINER:-homestock-api}"

# Garde-fous sur BACKUP_ROOT : chemin absolu, pas la racine, pas $HOME lui-même.
case "$BACKUP_ROOT" in
    /*) ;;
    *) die "BACKUP_ROOT doit être un chemin absolu (actuel : '$BACKUP_ROOT')" ;;
esac
BACKUP_ROOT="${BACKUP_ROOT%/}"
[ -n "$BACKUP_ROOT" ] || die "BACKUP_ROOT ne peut pas être /"
[ "$BACKUP_ROOT" != "${HOME:-/nonexistent}" ] || die "BACKUP_ROOT ne peut pas être \$HOME lui-même"
case "$KEEP_DAYS" in ''|*[!0-9]*) die "KEEP_DAYS doit être un entier" ;; esac
case "$KEEP_MIN" in ''|*[!0-9]*) die "KEEP_MIN doit être un entier" ;; esac

# Lecture d'une valeur du .env sans l'exécuter (pas de `source`).
env_get() {
    _v=""
    if [ -f "$ENV_FILE" ]; then
        _v="$(tr -d '\r' < "$ENV_FILE" \
            | sed -n "s/^[[:space:]]*$1[[:space:]]*=[[:space:]]*//p" \
            | tail -n 1 \
            | sed -e 's/[[:space:]]*$//' -e 's/^"\(.*\)"$/\1/' -e "s/^'\(.*\)'\$/\1/")"
    fi
    if [ -n "$_v" ]; then printf '%s' "$_v"; else printf '%s' "$2"; fi
}

PG_USER="$(env_get POSTGRES_USER homestock)"
PG_DB="$(env_get POSTGRES_DB homestock)"
API_PORT="$(env_get API_PORT 8098)"
API_URL="${API_URL:-http://localhost:$API_PORT}"

mkdir -p "$BACKUP_ROOT" || die "impossible de créer $BACKUP_ROOT"

# --- Verrou (pas deux sauvegardes en même temps : cron + déploiement) -------
LOCK="$BACKUP_ROOT/.backup.lock"
if ! mkdir "$LOCK" 2>/dev/null; then
    # Verrou orphelin (machine redémarrée pendant une sauvegarde) : > 3 h.
    if [ -n "$(find "$LOCK" -maxdepth 0 -mmin +180 2>/dev/null)" ]; then
        warn "verrou orphelin supprimé : $LOCK"
        rmdir "$LOCK" 2>/dev/null || true
        mkdir "$LOCK" 2>/dev/null || die "verrou $LOCK impossible à prendre"
    else
        die "une sauvegarde est déjà en cours ($LOCK existe)"
    fi
fi
STAMP="$(date '+%Y-%m-%d_%H%M%S')"
DEST="$BACKUP_ROOT/$STAMP"
WORK="$DEST.partial"
cleanup() {
    rmdir "$LOCK" 2>/dev/null || true
}
trap cleanup EXIT
trap 'exit 1' INT TERM HUP

"$DOCKER" inspect -f '{{.State.Running}}' "$DB_CONTAINER" 2>/dev/null | grep -q true \
    || die "le conteneur $DB_CONTAINER n'est pas démarré : impossible de sauvegarder la base"

[ ! -e "$WORK" ] && [ ! -e "$DEST" ] || die "$DEST existe déjà"
mkdir -p "$WORK" || die "impossible de créer $WORK"
log "Sauvegarde vers $DEST"

# --- 1. Base de données ---------------------------------------------------

log "pg_dump de la base '$PG_DB' (utilisateur '$PG_USER') ..."
if ! "$DOCKER" exec "$DB_CONTAINER" pg_dump -U "$PG_USER" -d "$PG_DB" -Fc > "$WORK/homestock.dump.tmp"; then
    die "pg_dump a échoué (sauvegarde incomplète laissée dans $WORK)"
fi
[ -s "$WORK/homestock.dump.tmp" ] || die "le dump est vide (sauvegarde incomplète laissée dans $WORK)"
# Vérifie que l'archive est lisible par pg_restore (sans rien restaurer).
if ! "$DOCKER" exec -i "$DB_CONTAINER" pg_restore --list < "$WORK/homestock.dump.tmp" > "$WORK/homestock.dump.list"; then
    die "le dump est illisible par pg_restore (sauvegarde incomplète laissée dans $WORK)"
fi
grep -q 'TABLE DATA .* objets ' "$WORK/homestock.dump.list" \
    || die "le dump ne contient pas la table objets (sauvegarde incomplète laissée dans $WORK)"
mv "$WORK/homestock.dump.tmp" "$WORK/homestock.dump" || die "mv du dump impossible"
DUMP_SIZE="$(wc -c < "$WORK/homestock.dump" | tr -d ' ')"
log "dump OK ($DUMP_SIZE octets)"

# --- 2. Photos (fonctionne aussi si homestock-api est arrêté) ---------------
log "copie des photos depuis $API_CONTAINER:/data/photos ..."
if ! "$DOCKER" cp "$API_CONTAINER:/data/photos" "$WORK/photos"; then
    die "copie des photos impossible (docker cp) — sauvegarde incomplète laissée dans $WORK"
fi
NB_PHOTOS="$(find "$WORK/photos" -type f | wc -l | tr -d ' ')"
log "photos OK ($NB_PHOTOS fichier(s))"

# --- 3. .env ---------------------------------------------------------------
if [ -f "$ENV_FILE" ]; then
    cp "$ENV_FILE" "$WORK/env.backup" || die "copie de $ENV_FILE impossible"
    log ".env copié"
else
    warn "$ENV_FILE introuvable : valeurs par défaut de docker-compose utilisées, rien à copier"
fi

# --- 4. Export JSON (secours lisible ; avertissement seulement) ----------
EXPORT_STATUS="absent"
if command -v curl >/dev/null 2>&1; then
    curl -fsS --max-time 120 "$API_URL/export" -o "$WORK/export.json.tmp" && EXPORT_STATUS="ok"
elif command -v wget >/dev/null 2>&1; then
    wget -q -T 120 -O "$WORK/export.json.tmp" "$API_URL/export" && EXPORT_STATUS="ok"
else
    warn "ni curl ni wget : export JSON ignoré"
fi
if [ "$EXPORT_STATUS" = "ok" ] && [ -s "$WORK/export.json.tmp" ]; then
    mv "$WORK/export.json.tmp" "$WORK/export.json"
    log "export JSON OK"
else
    rm -f "$WORK/export.json.tmp"
    EXPORT_STATUS="ECHEC"
    warn "export JSON indisponible ($API_URL/export) — le dump reste la sauvegarde de référence"
fi

# --- 5. Manifeste + finalisation -------------------------------------------
DUMP_SHA="n/a"
if command -v sha256sum >/dev/null 2>&1; then
    DUMP_SHA="$(sha256sum "$WORK/homestock.dump" | cut -d' ' -f1)"
fi
{
    echo "date=$STAMP"
    echo "database=$PG_DB user=$PG_USER container=$DB_CONTAINER"
    echo "dump_bytes=$DUMP_SIZE"
    echo "dump_sha256=$DUMP_SHA"
    echo "photos_files=$NB_PHOTOS"
    echo "export_json=$EXPORT_STATUS"
} > "$WORK/MANIFEST.txt"

mv "$WORK" "$DEST" || die "impossible de renommer $WORK en $DEST"
log "Sauvegarde terminée : $DEST"

# --- 6. Rétention (uniquement après une sauvegarde réussie) ----------------
# Seuls les dossiers nommés AAAA-MM-JJ_* directement sous BACKUP_ROOT sont
# candidats ; les sauvegardes complètes ne descendent jamais sous KEEP_MIN.
PATTERN='20[0-9][0-9]-[0-9][0-9]-[0-9][0-9]_*'
TOTAL="$(find "$BACKUP_ROOT" -mindepth 1 -maxdepth 1 -type d -name "$PATTERN" ! -name '*.partial' | wc -l | tr -d ' ')"
find "$BACKUP_ROOT" -mindepth 1 -maxdepth 1 -type d -name "$PATTERN" -mtime +"$KEEP_DAYS" \
    | sort \
    | while IFS= read -r OLD; do
        [ "$OLD" = "$DEST" ] && continue
        case "$OLD" in
            "$BACKUP_ROOT"/20[0-9][0-9]-[0-9][0-9]-[0-9][0-9]_*.partial)
                log "rétention : suppression de la sauvegarde incomplète $OLD"
                rm -rf -- "$OLD"
                ;;
            "$BACKUP_ROOT"/20[0-9][0-9]-[0-9][0-9]-[0-9][0-9]_*)
                [ "$TOTAL" -gt "$KEEP_MIN" ] || continue
                log "rétention : suppression de $OLD (> $KEEP_DAYS jours)"
                rm -rf -- "$OLD" && TOTAL=$((TOTAL - 1))
                ;;
            *) warn "chemin inattendu ignoré : $OLD" ;;
        esac
    done

if [ "$EXPORT_STATUS" != "ok" ]; then
    log "Terminé avec avertissement (export JSON manquant)."
fi
exit 0
