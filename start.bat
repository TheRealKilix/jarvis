@echo off
setlocal
cd /d "%~dp0"

echo Starting JARVIS remote portal through Tailscale Funnel...
powershell -NoLogo -NoProfile -ExecutionPolicy Bypass -File "%~dp0start_remote.ps1"
if errorlevel 1 (
    echo.
    echo [ERROR] JARVIS remote startup failed. See the message above.
    pause
    exit /b 1
)

endlocal
