# =============================================================================
# 2-build-android.ps1 - Builder l'APK debug Android
# Usage : .\scripts\2-build-android.ps1
#
# - supprime l'APK precedent avant le build (jamais de vieil APK deploye par
#   erreur) ;
# - incremente versionCode, builde, et REMET l'ancien versionCode si le build
#   echoue (pas de trou de numerotation, pas de fichier modifie pour rien) ;
# - verifie que l'APK produit est bien neuf.
# Compatible Windows PowerShell 5.1.
# =============================================================================

$ErrorActionPreference = "Stop"

$env:JAVA_HOME   = "C:\Program Files\Java\jdk-21"
$ANDROID_PROJECT = "C:\Users\thoma\OuT\homestock-android"
$APK_OUT         = "$ANDROID_PROJECT\app\build\outputs\apk\debug\app-debug.apk"

function Fail([string]$msg) {
    Write-Host "`n[android] ECHEC : $msg" -ForegroundColor Red
    throw "[android] $msg"
}

Set-Location $ANDROID_PROJECT

# Lire versionCode / versionName dans build.gradle.kts. Lecture/ecriture en
# octets + UTF-8 sans BOM : Get-Content/Set-Content de PS 5.1 utilisent
# l'encodage ANSI et peuvent abimer les caracteres non ASCII du fichier.
$gradleFile    = Join-Path $ANDROID_PROJECT "app\build.gradle.kts"
$originalBytes = [IO.File]::ReadAllBytes($gradleFile)
$utf8NoBom     = New-Object System.Text.UTF8Encoding($false)
$gradle        = $utf8NoBom.GetString($originalBytes)

$codeMatch = [regex]::Match($gradle, 'versionCode\s*=\s*(\d+)')
$nameMatch = [regex]::Match($gradle, 'versionName\s*=\s*"([^"]+)"')
if (-not $codeMatch.Success) { Fail "versionCode introuvable dans $gradleFile" }
$versionCode    = [int]$codeMatch.Groups[1].Value
$versionName    = $nameMatch.Groups[1].Value
$newVersionCode = $versionCode + 1

# Supprimer l'APK precedent : si le build echoue, il ne reste rien a deployer.
if (Test-Path $APK_OUT) {
    Remove-Item $APK_OUT -Force
    Write-Host "[android] Ancien APK supprime : $APK_OUT"
}

# Remplacer uniquement la PREMIERE occurrence de "versionCode = N".
$versionRegex = [regex]'versionCode\s*=\s*\d+'
$bumped = $versionRegex.Replace($gradle, "versionCode = $newVersionCode", 1)
[IO.File]::WriteAllText($gradleFile, $bumped, $utf8NoBom)
Write-Host "`n[android] versionCode $versionCode -> $newVersionCode (versionName=$versionName)"

$buildStart = Get-Date
$buildOk = $false
try {
    .\gradlew.bat assembleDebug
    if ($LASTEXITCODE -ne 0) { Fail "gradlew assembleDebug a echoue (code $LASTEXITCODE)" }

    if (-not (Test-Path $APK_OUT)) { Fail "APK introuvable apres le build : $APK_OUT" }
    $apk = Get-Item $APK_OUT
    # Marge de 5 s pour les horloges de systemes de fichiers grossieres.
    if ($apk.LastWriteTime -lt $buildStart.AddSeconds(-5)) {
        Fail "l'APK n'est pas neuf (modifie le $($apk.LastWriteTime), build lance le $buildStart)"
    }
    if ($apk.Length -le 0) { Fail "APK vide : $APK_OUT" }
    $buildOk = $true
}
finally {
    if (-not $buildOk) {
        # Build rate : on remet le fichier exactement comme avant (octet pour octet).
        [IO.File]::WriteAllBytes($gradleFile, $originalBytes)
        Write-Host "[android] versionCode remis a $versionCode (build en echec)" -ForegroundColor Yellow
    }
}

$sizeMB = [math]::Round($apk.Length / 1MB, 1)
Write-Host "`n[android] OK - $APK_OUT ($sizeMB MB, versionCode=$newVersionCode, $($apk.LastWriteTime))"
