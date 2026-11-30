$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

$port = 3000
$apiSource = Get-Content -LiteralPath (Join-Path $PSScriptRoot "app\interfaces\chat_api.py") -Raw
$uiVersionMatch = [regex]::Match($apiSource, "UI_VERSION\s*=\s*['""]([^'""]+)['""]")
if (-not $uiVersionMatch.Success) {
    throw "Impossible de déterminer la version de l'interface JARVIS."
}
$uiVersion = $uiVersionMatch.Groups[1].Value
$tailscaleCommand = Get-Command tailscale -ErrorAction SilentlyContinue
if (-not $tailscaleCommand) {
    throw "Tailscale n'est pas dans le PATH. Installez Tailscale puis reconnectez ce PC au tailnet."
}
$tailscale = $tailscaleCommand.Source
$tailnet = & $tailscale status --json | ConvertFrom-Json
if ($LASTEXITCODE -ne 0 -or $tailnet.BackendState -ne "Running") {
    throw "Tailscale n'est pas connecté. Connectez ce PC au tailnet puis relancez start.bat."
}

$dnsName = ([string]$tailnet.Self.DNSName).TrimEnd(".")
if (-not $dnsName) {
    throw "Tailscale n'a pas fourni le nom DNS de ce PC."
}
$publicUrl = "https://$dnsName"

$python = Join-Path $PSScriptRoot "venv\Scripts\python.exe"
if (-not (Test-Path $python)) {
    $python = (Get-Command python -ErrorAction Stop).Source
}
$env:JARVIS_HOST = "127.0.0.1"
$env:JARVIS_PORT = [string]$port

$backend = $null
$backendStarted = $false
try {
    $serverInfo = $null
    try {
        $serverInfo = Invoke-RestMethod -Uri "http://127.0.0.1:$port/api/me" -TimeoutSec 2
    }
    catch {
        $serverInfo = $null
    }

    if ($serverInfo -and $serverInfo.ui_version -ne $uiVersion) {
        $listenerIds = @(
            Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue |
                Select-Object -ExpandProperty OwningProcess -Unique
        )
        if ($listenerIds.Count -eq 0) {
            throw "Une ancienne instance JARVIS répond sans écouter sur le port attendu."
        }

        $serverProcessIds = [System.Collections.Generic.List[int]]::new()
        foreach ($listenerId in $listenerIds) {
            $process = Get-CimInstance Win32_Process -Filter "ProcessId = $listenerId"
            while ($process -and $process.CommandLine -match '(?i)\bapp\.main\b') {
                if (-not $serverProcessIds.Contains([int]$process.ProcessId)) {
                    $serverProcessIds.Add([int]$process.ProcessId)
                }
                $process = Get-CimInstance Win32_Process `
                    -Filter "ProcessId = $($process.ParentProcessId)" `
                    -ErrorAction SilentlyContinue
            }
            if (-not $serverProcessIds.Contains([int]$listenerId)) {
                throw "Le port $port répond avec une ancienne version, mais le processus n’est pas reconnu comme JARVIS. Arrêt manuel requis."
            }
        }

        foreach ($processId in $serverProcessIds) {
            if (Get-Process -Id $processId -ErrorAction SilentlyContinue) {
                Write-Host "Arrêt de l’ancienne instance JARVIS (PID $processId)..."
                Stop-Process -Id $processId -ErrorAction Stop
            }
        }
        for ($attempt = 0; $attempt -lt 20; $attempt++) {
            if (-not (Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue)) {
                break
            }
            Start-Sleep -Milliseconds 500
        }
        if (Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue) {
            throw "L’ancienne instance JARVIS n’a pas libéré le port $port."
        }
        $serverInfo = $null
    }

    if (-not $serverInfo) {
        if (Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue) {
            throw "Le port $port est déjà utilisé par un autre programme. Libérez-le puis relancez start.bat."
        }
        Write-Host "Démarrage du serveur JARVIS sur le port $port..."
        $backend = Start-Process -FilePath $python -ArgumentList "-m app.main" `
            -WorkingDirectory $PSScriptRoot -PassThru -WindowStyle Hidden
        $backendStarted = $true
        for ($attempt = 0; $attempt -lt 40; $attempt++) {
            if ($backend.HasExited) {
                throw "Le serveur JARVIS s'est arrêté avant de démarrer."
            }
            try {
                $serverInfo = Invoke-RestMethod `
                    -Uri "http://127.0.0.1:$port/api/me" -TimeoutSec 2
                break
            }
            catch {
                Start-Sleep -Seconds 1
            }
        }
        if (-not $serverInfo) {
            throw "JARVIS n'a pas répondu sur http://127.0.0.1:$port."
        }
    } else {
        Write-Host "Réutilisation du serveur JARVIS déjà actif sur le port $port."
    }
    if ($serverInfo.ui_version -ne $uiVersion) {
        throw "Le serveur JARVIS démarré ne correspond pas au code local ($($serverInfo.ui_version) au lieu de $uiVersion)."
    }

    $health = Invoke-RestMethod -Uri "http://127.0.0.1:$port/api/health" -TimeoutSec 10
    if (-not $health.available) {
        $ollamaCommand = Get-Command ollama -ErrorAction SilentlyContinue
        $ollamaPath = if ($ollamaCommand) {
            $ollamaCommand.Source
        } else {
            Join-Path $env:LOCALAPPDATA "Programs\Ollama\ollama.exe"
        }
        if (-not (Test-Path $ollamaPath)) {
            throw "Ollama ne répond pas et ollama.exe est introuvable. Démarrez Ollama puis relancez."
        }
        Write-Host "Démarrage d'Ollama..."
        Start-Process -FilePath $ollamaPath -ArgumentList "serve" -WindowStyle Hidden | Out-Null
        $ollamaReady = $false
        for ($attempt = 0; $attempt -lt 30; $attempt++) {
            try {
                $null = Invoke-RestMethod -Uri "http://127.0.0.1:11434/api/tags" -TimeoutSec 2
                $ollamaReady = $true
                break
            }
            catch {
                Start-Sleep -Seconds 1
            }
        }
        if (-not $ollamaReady) {
            throw "Ollama n'a pas démarré sur le port 11434."
        }
        $health = Invoke-RestMethod -Uri "http://127.0.0.1:$port/api/health" -TimeoutSec 10
        if (-not $health.available) {
            throw "JARVIS ne parvient toujours pas à joindre Ollama."
        }
    }

    $setup = Invoke-RestMethod -Uri "http://127.0.0.1:$port/api/me" -TimeoutSec 3
    if ($setup.setup_required) {
        throw "Créez d'abord le compte JARVIS en local avant d'activer l'accès Funnel."
    }

    $funnel = & $tailscale funnel status --json | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0) {
        throw "Impossible de lire la configuration Tailscale Funnel."
    }
    $routeReady = $false
    if ($funnel.Web) {
        foreach ($entry in $funnel.Web.PSObject.Properties) {
            $rootHandler = $entry.Value.Handlers.PSObject.Properties["/"]
            if ($rootHandler -and $rootHandler.Value.Proxy -match ":$port$") {
                $routeReady = $true
                break
            }
        }
    }
    if (-not $routeReady) {
        Write-Host "Configuration du Funnel permanent vers le port $port..."
        $null = & $tailscale funnel --bg --yes $port
        if ($LASTEXITCODE -ne 0) {
            throw "Tailscale Funnel n'a pas pu être activé. Vérifiez l'autorisation Funnel du tailnet."
        }
    } else {
        Write-Host "Funnel permanent déjà configuré vers le port $port."
    }

    Write-Host "Vérification de l'adresse HTTPS Tailscale..."
    $publicReady = $false
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        if ($backendStarted -and $backend.HasExited) {
            throw "Le serveur JARVIS s'est arrêté pendant le démarrage du Funnel."
        }
        try {
            $publicHealth = Invoke-RestMethod -Uri "$publicUrl/api/health" -TimeoutSec 5
            if ($publicHealth.available -and $publicHealth.ui_version -eq $health.ui_version) {
                $publicReady = $true
                break
            }
        }
        catch {
            Start-Sleep -Seconds 1
        }
        Start-Sleep -Seconds 1
    }
    if (-not $publicReady) {
        throw "L'adresse $publicUrl ne répond pas encore. Vérifiez le Funnel et l'accès HTTPS Tailscale."
    }

    Write-Host ""
    Write-Host "JARVIS est prêt à l'adresse permanente $publicUrl"
    Write-Host "Gardez cette fenêtre ouverte pendant l'utilisation de JARVIS."
    Start-Process -FilePath $publicUrl

    while ($backendStarted -and -not $backend.HasExited) {
        Start-Sleep -Seconds 1
    }
    if ($backendStarted -and $backend.ExitCode -ne 0) {
        try {
            $replacement = Invoke-RestMethod `
                -Uri "http://127.0.0.1:$port/api/health" -TimeoutSec 3
            if ($replacement.ui_version -and $replacement.ui_version -ne $uiVersion) {
                Write-Host "Cette instance a été remplacée par une version JARVIS plus récente."
                return
            }
        }
        catch {
            # Preserve the original failure when no replacement server is available.
        }
        throw "Le serveur JARVIS s'est arrêté avec le code $($backend.ExitCode)."
    }
    if (-not $backendStarted) {
        while ($true) {
            Start-Sleep -Seconds 2
        }
    }
}
finally {
    if ($backendStarted -and $backend -and -not $backend.HasExited) {
        Stop-Process -Id $backend.Id -ErrorAction SilentlyContinue
    }
}
