# =============================================================================
# 3-deploy-nas.ps1 - Deployer backend + APK sur le NAS et rebuilder homestock-api
# Usage : .\scripts\3-deploy-nas.ps1
#
# Ordre (chaque etape s'arrete net en cas d'echec) :
#   1. lecture de versionCode/versionName + SHA-256 local de l'APK
#   2. SAUVEGARDE du NAS (scripts/backup.sh) - pas de sauvegarde, pas de deploiement
#   3. envoi + extraction du backend
#   4. envoi de l'APK sous un nom temporaire (+ verification SHA-256 sur le NAS)
#   5. docker compose up -d --build (tous les services, volumes conserves)
#   6. attente de http://<nas>:<port>/health (90 s max)
#   7. publication : mv atomique de l'APK + version.json (avec sha256)
# L'APK n'est donc propose aux telephones qu'une fois le backend repondu.
# Pour sauter la sauvegarde apres une sauvegarde precedente :
#   $env:HOMESTOCK_SKIP_BACKUP = "1"
# Compatible Windows PowerShell 5.1.
# =============================================================================

$ErrorActionPreference = "Stop"

# -- Config -------------------------------------------------------------------
$NAS_HOST        = "tomsuperflo@192.168.1.3"
$NAS_PORT        = "9222"
$NAS_BACKEND_DIR = "~/homestock-backend"
$DOCKER_COMPOSE  = "/Volume2/@apps/DockerEngine/dockerd/bin/docker-compose"
$API_PORT        = "8098"
$HEALTH_TIMEOUT_S = 90
$SKIP_NAS_BACKUP = ($env:HOMESTOCK_SKIP_BACKUP -eq "1")

$REPO            = "C:\Users\thoma\OuT"
$ANDROID_PROJECT = "$REPO\homestock-android"
$APK_SRC         = "$ANDROID_PROJECT\app\build\outputs\apk\debug\app-debug.apk"
$BACKUP_SCRIPT   = "$REPO\homestock-backend\scripts\backup.sh"
$TAR_TMP         = "$env:TEMP\homestock-backend.tar.gz"
# -----------------------------------------------------------------------------

$NAS_IP = $NAS_HOST.Split('@')[-1]
# Meme dossier, ecrit pour un shell POSIX ("~" ne s'expanse pas entre guillemets).
$NAS_DIR_SH = $NAS_BACKEND_DIR -replace '^~', '$HOME'
$REMOTE_APK_TMP = "${NAS_BACKEND_DIR}/apk/.homestock-latest.apk.uploading"

function Fail([string]$msg) {
    Write-Host "`n[deploy] ECHEC : $msg" -ForegroundColor Red
    throw "[deploy] $msg"
}

# Les commandes natives (ssh, scp, tar) ne levent pas d'exception en
# PowerShell 5.1 : verifier $LASTEXITCODE apres chacune.
function Assert-NativeOk([string]$what) {
    if ($LASTEXITCODE -ne 0) { Fail "$what (code de sortie $LASTEXITCODE)" }
}

# Execute un script shell sur le NAS. Transmis en base64 pour eviter tout
# probleme de guillemets entre PowerShell 5.1, ssh.exe et le shell distant.
function Invoke-NasScript([string]$script, [string]$what) {
    $clean = $script -replace "`r", ""
    $b64 = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($clean))
    $remote = 'echo ' + $b64 + ' | base64 -d > /tmp/homestock-deploy-$$.sh && sh /tmp/homestock-deploy-$$.sh < /dev/null; rc=$?; rm -f /tmp/homestock-deploy-$$.sh; exit $rc'
    ssh -p $NAS_PORT $NAS_HOST $remote
    Assert-NativeOk $what
}

try {
    # 1. Version + empreinte de l'APK ----------------------------------------
    $gradleBytes = [IO.File]::ReadAllBytes("$ANDROID_PROJECT\app\build.gradle.kts")
    $gradle      = (New-Object System.Text.UTF8Encoding($false)).GetString($gradleBytes)
    $versionCode = [regex]::Match($gradle, 'versionCode\s*=\s*(\d+)').Groups[1].Value
    $versionName = [regex]::Match($gradle, 'versionName\s*=\s*"([^"]+)"').Groups[1].Value
    if (-not $versionCode) { Fail "versionCode introuvable dans build.gradle.kts" }
    Write-Host "`n[deploy] versionCode=$versionCode  versionName=$versionName"

    if (-not (Test-Path $APK_SRC)) {
        Fail "APK introuvable - lance d'abord 2-build-android.ps1"
    }
    $apkItem = Get-Item $APK_SRC
    $apkSha  = (Get-FileHash -Path $APK_SRC -Algorithm SHA256).Hash.ToLowerInvariant()
    $apkSize = [long]$apkItem.Length
    Write-Host "[deploy] APK $([math]::Round($apkSize / 1MB, 1)) MB, sha256=$apkSha"

    if (-not (Test-Path $BACKUP_SCRIPT)) { Fail "script de sauvegarde introuvable : $BACKUP_SCRIPT" }

    # 2. Sauvegarde du NAS AVANT toute modification ---------------------------
    if (-not $SKIP_NAS_BACKUP) {
        Write-Host "`n[deploy] Sauvegarde du NAS (backup.sh) ..."
        ssh -p $NAS_PORT $NAS_HOST "mkdir -p ${NAS_BACKEND_DIR}/scripts"
        Assert-NativeOk "creation du dossier scripts sur le NAS"
        scp -O -P $NAS_PORT $BACKUP_SCRIPT "${NAS_HOST}:${NAS_BACKEND_DIR}/scripts/backup.sh.upload"
        Assert-NativeOk "envoi de backup.sh"
        $backupScript = @'
set -e
D="__DIR__"
tr -d '\r' < "$D/scripts/backup.sh.upload" > "$D/scripts/backup.sh.tmp"
mv -f "$D/scripts/backup.sh.tmp" "$D/scripts/backup.sh"
rm -f "$D/scripts/backup.sh.upload"
chmod +x "$D/scripts/backup.sh"
BACKEND_DIR="$D" sh "$D/scripts/backup.sh"
'@
        Invoke-NasScript ($backupScript.Replace('__DIR__', $NAS_DIR_SH)) "sauvegarde NAS (backup.sh) - deploiement annule, rien n'a ete modifie"
        Write-Host "[deploy] Sauvegarde OK"
    } else {
        Write-Host "`n[deploy] Sauvegarde sautee (HOMESTOCK_SKIP_BACKUP=1)"
    }

    # 3. Backend --------------------------------------------------------------
    Write-Host "`n[deploy] Archivage du backend ..."
    tar -czf $TAR_TMP `
        --exclude='homestock-backend/.env' `
        --exclude='homestock-backend/**/__pycache__' `
        --exclude='homestock-backend/apk/*.apk' `
        -C $REPO homestock-backend
    Assert-NativeOk "tar du backend"

    Write-Host "[deploy] Transfert du backend ..."
    scp -O -P $NAS_PORT $TAR_TMP "${NAS_HOST}:/tmp/homestock-backend.tar.gz"
    Assert-NativeOk "envoi de l'archive backend"
    $extractScript = @'
set -e
D="__DIR__"
tar -xzf /tmp/homestock-backend.tar.gz -C "$(dirname "$D")"
rm -f /tmp/homestock-backend.tar.gz
# Scripts shell : fins de ligne Unix meme si le checkout Windows est en CRLF.
for f in "$D"/scripts/*.sh; do
  [ -f "$f" ] || continue
  tr -d '\r' < "$f" > "$f.tmp" && mv -f "$f.tmp" "$f" && chmod +x "$f"
done
# Ancien script de dedoublonnage (ids en dur) : on le desactive s'il traine.
if [ -f "$D/scripts/dedupe-objets.sql" ]; then
  mkdir -p "$D/scripts/archive"
  mv "$D/scripts/dedupe-objets.sql" "$D/scripts/archive/dedupe-objets.sql.disabled-$(date +%Y%m%d%H%M%S)"
  echo "[nas] ancien scripts/dedupe-objets.sql desactive (archive/)"
fi
'@
    Invoke-NasScript ($extractScript.Replace('__DIR__', $NAS_DIR_SH)) "extraction du backend sur le NAS"

    # 4. APK sous un nom temporaire -------------------------------------------
    Write-Host "[deploy] Transfert de l'APK (nom temporaire) ..."
    ssh -p $NAS_PORT $NAS_HOST "mkdir -p ${NAS_BACKEND_DIR}/apk"
    Assert-NativeOk "creation du dossier apk sur le NAS"
    scp -O -P $NAS_PORT $APK_SRC "${NAS_HOST}:${REMOTE_APK_TMP}"
    Assert-NativeOk "envoi de l'APK"
    $verifyScript = @'
set -e
F="__DIR__/apk/.homestock-latest.apk.uploading"
[ -s "$F" ] || { echo "[nas] APK temporaire absent ou vide" >&2; exit 3; }
if command -v sha256sum >/dev/null 2>&1; then
  H=$(sha256sum "$F" | cut -d' ' -f1)
  if [ "$H" != "__SHA__" ]; then echo "[nas] SHA-256 different sur le NAS : $H" >&2; exit 3; fi
  echo "[nas] SHA-256 de l'APK verifie"
else
  echo "[nas] sha256sum absent : verification de l'empreinte ignoree"
fi
'@
    Invoke-NasScript ($verifyScript.Replace('__DIR__', $NAS_DIR_SH).Replace('__SHA__', $apkSha)) "verification de l'APK sur le NAS"

    # 5. Rebuild + appliquer docker-compose.yml -------------------------------
    # Tous les services : compose ne recree que ceux dont la config a change
    # (restart, limites RAM, logs...), les volumes de donnees sont conserves.
    Write-Host "`n[deploy] docker compose up -d --build ..."
    ssh -p $NAS_PORT $NAS_HOST "$DOCKER_COMPOSE -f ${NAS_BACKEND_DIR}/docker-compose.yml up -d --build"
    Assert-NativeOk "docker compose up -d --build"

    # 6. Attendre que l'API reponde -------------------------------------------
    $healthUrl = "http://${NAS_IP}:${API_PORT}/health"
    Write-Host "[deploy] Attente de $healthUrl (max $HEALTH_TIMEOUT_S s) ..."
    $deadline = (Get-Date).AddSeconds($HEALTH_TIMEOUT_S)
    $healthy = $false
    while ((Get-Date) -lt $deadline) {
        try {
            # /health renvoie {"status":"ok"} ; Invoke-RestMethod le parse en objet.
            $resp = Invoke-RestMethod -Uri $healthUrl -UseBasicParsing -TimeoutSec 5
            if ($resp.status -eq "ok") { $healthy = $true; break }
        } catch {
            # API pas encore prete : on reessaie.
        }
        Start-Sleep -Seconds 3
    }
    if (-not $healthy) {
        Fail ("l'API ne repond pas sur $healthUrl apres $HEALTH_TIMEOUT_S s. " +
              "L'APK n'a PAS ete publie. Diagnostic : ssh -p $NAS_PORT $NAS_HOST " +
              "'/Volume2/@apps/DockerEngine/dockerd/bin/docker logs --tail 100 homestock-api'")
    }
    Write-Host "[deploy] API OK"

    # 7. Publication atomique : APK puis version.json --------------------------
    Write-Host "[deploy] Publication de l'APK + version.json ..."
    $meta = [ordered]@{
        version_code = [int]$versionCode
        version_name = $versionName
        sha256       = $apkSha
        size_bytes   = $apkSize
        notes        = "versionCode=$versionCode"
    }
    $json     = $meta | ConvertTo-Json -Compress
    $jsonB64  = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($json))
    $publishScript = @'
set -e
A="__DIR__/apk"
mv -f "$A/.homestock-latest.apk.uploading" "$A/homestock-latest.apk"
echo __JSONB64__ | base64 -d > "$A/.version.json.tmp"
mv -f "$A/.version.json.tmp" "$A/version.json"
cat "$A/version.json"
echo
'@
    Invoke-NasScript ($publishScript.Replace('__DIR__', $NAS_DIR_SH).Replace('__JSONB64__', $jsonB64)) "publication de l'APK / version.json"
}
finally {
    # Nettoyage local (ne touche que l'archive temporaire).
    if (Test-Path $TAR_TMP) { Remove-Item $TAR_TMP -Force }
}

Write-Host "`n[deploy] Termine - versionCode=$versionCode deploye sur $NAS_HOST (API OK, APK publie)" -ForegroundColor Green
