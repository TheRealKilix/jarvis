# ==========================================
# JARVIS - Local-First AI Personal Assistant
# 100% Functional Launcher (PowerShell)
# ==========================================

param(
    [switch]$SkipOllamaCheck = $false
)

$ErrorActionPreference = "Stop"
$PSDefaultParameterValues['*:Encoding'] = 'UTF8'

# Set location to script directory
Set-Location $PSScriptRoot

# Display banner
Clear-Host
Write-Host ""
Write-Host "=========================================`n" -ForegroundColor Cyan
Write-Host "JARVIS - Personal AI Assistant" -ForegroundColor Cyan
Write-Host "`n=========================================" -ForegroundColor Cyan
Write-Host ""

function Test-CommandExists {
    param($command)
    $null = Get-Command $command -ErrorAction SilentlyContinue
    return $?
}

# ========== CHECK REQUIREMENTS ==========
Write-Host "[*] Checking requirements..." -ForegroundColor Yellow

# Check Python
if (-not (Test-CommandExists "python")) {
    Write-Host "[ERROR] Python not found" -ForegroundColor Red
    Write-Host "Please install Python 3.12+ from https://www.python.org" -ForegroundColor Red
    Write-Host "Make sure to add Python to PATH during installation" -ForegroundColor Red
    Read-Host "Press Enter to exit"
    exit 1
}

$pythonVersion = & python --version 2>&1
Write-Host "[OK] $pythonVersion found" -ForegroundColor Green

# Check if main.py exists
if (-not (Test-Path "app\main.py")) {
    Write-Host "[ERROR] app\main.py not found" -ForegroundColor Red
    Write-Host "Please run this script from the JARVIS root directory" -ForegroundColor Red
    Read-Host "Press Enter to exit"
    exit 1
}
Write-Host "[OK] JARVIS project structure found" -ForegroundColor Green

# ========== VIRTUAL ENVIRONMENT ==========
if (-not (Test-Path "venv\Scripts\Activate.ps1")) {
    Write-Host "[*] Creating Python virtual environment..." -ForegroundColor Yellow
    & python -m venv venv 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) {
        Write-Host "[ERROR] Failed to create virtual environment" -ForegroundColor Red
        Write-Host "Try running: python -m venv venv" -ForegroundColor Red
        Read-Host "Press Enter to exit"
        exit 1
    }
    Write-Host "[OK] Virtual environment created" -ForegroundColor Green
}

Write-Host "[*] Activating virtual environment..." -ForegroundColor Yellow
try {
    & .\venv\Scripts\Activate.ps1 -ErrorAction Stop | Out-Null
    Write-Host "[OK] Virtual environment activated" -ForegroundColor Green
}
catch {
    Write-Host "[ERROR] Failed to activate virtual environment" -ForegroundColor Red
    Write-Host $_.Exception.Message -ForegroundColor Red
    
    Write-Host ""
    Write-Host "If you see 'cannot be loaded because running scripts is disabled'" -ForegroundColor Yellow
    Write-Host "Run this in PowerShell as Administrator:" -ForegroundColor Yellow
    Write-Host "Set-ExecutionPolicy -ExecutionPolicy RemoteSigned -Scope CurrentUser" -ForegroundColor Cyan
    Write-Host ""
    
    Read-Host "Press Enter to exit"
    exit 1
}

# ========== INSTALL DEPENDENCIES ==========
Write-Host "[*] Checking and installing dependencies..." -ForegroundColor Yellow
& pip install -q --upgrade pip setuptools wheel 2>$null
$output = & pip install -q -r requirements.txt 2>&1
if ($LASTEXITCODE -ne 0) {
    Write-Host "[ERROR] Failed to install dependencies" -ForegroundColor Red
    Write-Host "Run: pip install -r requirements.txt" -ForegroundColor Red
    Write-Host $output -ForegroundColor Red
    Read-Host "Press Enter to exit"
    exit 1
}
Write-Host "[OK] Dependencies installed" -ForegroundColor Green

# ========== CHECK OLLAMA ==========
Write-Host ""
Write-Host "[*] Checking Ollama setup..." -ForegroundColor Yellow

if (-not $SkipOllamaCheck) {
    $ollamaRunning = $false
    try {
        $socket = New-Object System.Net.Sockets.TcpClient
        $socket.SendTimeout = 2000
        $socket.ReceiveTimeout = 2000
        $socket.Connect("127.0.0.1", 11434)
        $ollamaRunning = $true
        $socket.Close()
    }
    catch {
        $ollamaRunning = $false
    }

    if (-not $ollamaRunning) {
        Write-Host "[!] WARNING: Ollama does not appear to be running" -ForegroundColor Magenta
        Write-Host "[!] Start Ollama with: ollama serve" -ForegroundColor Magenta
        Write-Host ""
        Write-Host "[!] You can install Ollama from: https://ollama.ai" -ForegroundColor Magenta
        Write-Host "[!] Then run: ollama pull llama3.2:3b" -ForegroundColor Magenta
        Write-Host ""
        
        $response = Read-Host "Do you want to continue anyway? (Y/N)"
        if ($response -ne "Y" -and $response -ne "y") {
            exit 1
        }
    }
    else {
        Write-Host "[OK] Ollama is running" -ForegroundColor Green
    }
}

# ========== CREATE REQUIRED DIRECTORIES ==========
Write-Host "[*] Creating required directories..." -ForegroundColor Yellow
$dirs = @("data", "logs", "agents\generated")
foreach ($dir in $dirs) {
    if (-not (Test-Path $dir)) {
        New-Item -ItemType Directory -Path $dir -Force | Out-Null
    }
}
Write-Host "[OK] Directories ready" -ForegroundColor Green

# ========== LAUNCH JARVIS ==========
Write-Host ""
Write-Host "=========================================`n" -ForegroundColor Cyan
Write-Host "[OK] All checks passed! Starting JARVIS...`n" -ForegroundColor Green
Write-Host "=========================================`n" -ForegroundColor Cyan

Write-Host "[*] Launching JARVIS Web UI..." -ForegroundColor Yellow
Write-Host "[*] Please wait while the server starts..." -ForegroundColor Yellow
Write-Host ""

# Open browser
Start-Process "http://localhost:8000" -ErrorAction SilentlyContinue

# Start JARVIS
& python -m app.main web
$EXITCODE = $LASTEXITCODE

Write-Host ""
if ($EXITCODE -eq 0) {
    Write-Host "[OK] JARVIS closed gracefully" -ForegroundColor Green
}
else {
    Write-Host "[ERROR] JARVIS exited with code $EXITCODE" -ForegroundColor Red
    Write-Host ""
    Write-Host "Common issues:" -ForegroundColor Yellow
    Write-Host "- Ollama not running: Start with 'ollama serve'" -ForegroundColor Yellow
    Write-Host "- Model not installed: Run 'ollama pull llama3.2:3b'" -ForegroundColor Yellow
    Write-Host "- Python version: Must be 3.12 or higher" -ForegroundColor Yellow
    Write-Host "- Port 8000 in use: Change WEB_PORT in .env" -ForegroundColor Yellow
    Write-Host ""
    Read-Host "Press Enter to exit"
}

exit $EXITCODE
