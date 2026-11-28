$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

$gradle = Join-Path $PSScriptRoot "android-app\gradlew.bat"
$apk = Join-Path $PSScriptRoot "android-app\app\build\outputs\apk\debug\app-debug.apk"
$buildFile = Join-Path $PSScriptRoot "android-app\app\build.gradle"
$release = Get-Content -LiteralPath $buildFile -Raw
$versionMatch = [regex]::Match($release, "versionName\s+['""]([^'""]+)['""]")
if (-not $versionMatch.Success) {
    throw "Impossible de déterminer versionName dans android-app\app\build.gradle."
}
$version = $versionMatch.Groups[1].Value
$tag = "v$version"

gh auth status | Out-Null
if ($LASTEXITCODE -ne 0) {
    throw "Connectez gh au compte GitHub propriétaire du dépôt avant de publier."
}
gh release view $tag --repo TheRealKilix/jarvis *> $null
if ($LASTEXITCODE -eq 0) {
    throw "La release $tag existe déjà. Incrémentez versionCode et versionName avant de publier."
}

& $gradle -p (Join-Path $PSScriptRoot "android-app") assembleDebug --no-daemon
if ($LASTEXITCODE -ne 0 -or -not (Test-Path $apk)) {
    throw "La compilation de l'APK a échoué."
}

Copy-Item -LiteralPath $apk -Destination (Join-Path $PSScriptRoot "Jarvis.apk") -Force
gh release create $tag $apk `
    --repo TheRealKilix/jarvis `
    --title "JARVIS Android $version" `
    --notes "Version $version de l’application Android JARVIS. Installez ou mettez à jour depuis l’APK signé joint." `
    --latest
if ($LASTEXITCODE -ne 0) {
    throw "La création de la release GitHub $tag a échoué."
}
Write-Host "Release publiée : https://github.com/TheRealKilix/jarvis/releases/tag/$tag"
