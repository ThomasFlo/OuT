# =============================================================================
# release.ps1 - Pipeline complet : merge -> build -> deploy
# Usage : .\scripts\release.ps1
#
# Chaque etape leve une erreur en cas d'echec (git, gradlew, ssh, scp...) :
# le pipeline s'arrete alors immediatement, sans executer les etapes suivantes.
# =============================================================================

$ErrorActionPreference = "Stop"
$SCRIPTS = "$PSScriptRoot"

Write-Host "============================================================"
Write-Host " RELEASE PIPELINE"
Write-Host "============================================================"

function Invoke-Step([string]$name, [string]$script) {
    $global:LASTEXITCODE = 0
    & $script
    # Filet de securite : un script qui se terminerait par "exit N" sans lever
    # d'exception est aussi considere comme un echec.
    if ($LASTEXITCODE -ne 0) { throw "etape '$name' terminee avec le code $LASTEXITCODE" }
    Write-Host ""
}

try {
    Invoke-Step "merge"  "$SCRIPTS\1-merge.ps1"
    Invoke-Step "build"  "$SCRIPTS\2-build-android.ps1"
    Invoke-Step "deploy" "$SCRIPTS\3-deploy-nas.ps1"
}
catch {
    Write-Host ""
    Write-Host "============================================================" -ForegroundColor Red
    Write-Host " RELEASE ECHOUEE : $($_.Exception.Message)" -ForegroundColor Red
    Write-Host "============================================================" -ForegroundColor Red
    exit 1
}

Write-Host "============================================================"
Write-Host " RELEASE COMPLETE"
Write-Host "============================================================"
