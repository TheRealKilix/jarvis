$ErrorActionPreference = "Stop"
$script = Join-Path $PSScriptRoot "start_tailscale.ps1"
if (-not (Test-Path $script)) {
    throw "Le lanceur Tailscale est introuvable : $script"
}
& $script
exit $LASTEXITCODE
