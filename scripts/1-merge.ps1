# =============================================================================
# 1-merge.ps1 - Merger la branche Claude dans la branche courante
# Usage : .\scripts\1-merge.ps1
# =============================================================================

$ErrorActionPreference = "Stop"

$REPO         = "C:\Users\thoma\OuT"
$CLAUDE_BRANCH = "claude/homestock-android-app-6zoXD"

# Les commandes natives (git...) ne levent pas d'exception en PowerShell 5.1 :
# on verifie $LASTEXITCODE apres chacune et on s'arrete net en cas d'echec.
function Assert-NativeOk([string]$what) {
    if ($LASTEXITCODE -ne 0) {
        Write-Host "`n[merge] ECHEC : $what (code de sortie $LASTEXITCODE)" -ForegroundColor Red
        throw "[merge] $what a echoue (code $LASTEXITCODE)"
    }
}

Set-Location $REPO

$currentBranch = git rev-parse --abbrev-ref HEAD
Assert-NativeOk "git rev-parse"
Write-Host "`n[merge] Branche courante : $currentBranch"
Write-Host "[merge] Pull depuis origin/$CLAUDE_BRANCH ..."

git pull origin $CLAUDE_BRANCH
Assert-NativeOk "git pull origin $CLAUDE_BRANCH (conflit ? reseau ? -> regler puis relancer)"

Write-Host "`n[merge] OK - commits recents :"
git log --oneline -5
Assert-NativeOk "git log"
