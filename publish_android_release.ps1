$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

$gradle = Join-Path $PSScriptRoot "android-app\gradlew.bat"
$apk = Join-Path $PSScriptRoot "android-app\app\build\outputs\apk\debug\app-debug.apk"
$releaseApk = Join-Path $PSScriptRoot "Jarvis.apk"
$previousApk = Join-Path $PSScriptRoot "Jarvis.apk"
$buildFile = Join-Path $PSScriptRoot "android-app\app\build.gradle"
$release = Get-Content -LiteralPath $buildFile -Raw
$versionMatch = [regex]::Match($release, "versionName\s+['""]([^'""]+)['""]")
if (-not $versionMatch.Success) {
    throw "Impossible de déterminer versionName dans android-app\app\build.gradle."
}
$version = $versionMatch.Groups[1].Value
$tag = "v$version"
$notes = @"
## Nouveautés
- Le sélecteur de modèles propose le routage automatique JARVIS en plus des modèles Ollama installés.
- Les messages peuvent inclure jusqu’à quatre images JPEG, PNG ou WebP, envoyées au modèle multimodal.
- Un onglet Administration est disponible pour l’admin : présence, statistiques, permissions et suppression de comptes.
- La présence d’un compte est mise à jour immédiatement après sa déconnexion.
- Les conversations continuent en mode automatique si l’application présente un ancien identifiant de modèle devenu indisponible.
- Le délai de lecture des réponses du chat mobile dépasse désormais le délai maximal Ollama configuré sur le serveur, évitant les timeouts prématurés.
- Ajoute un contrôle Android révocable avec notification persistante, routage Gemma 3 4B, lancement d’applications, volume et commandes média.
- La préparation d’un appel ouvre le composeur Android et exige confirmation; l’accès aux contacts est facultatif.
- Ajoute un onglet Applications listant les applications lançables et permettant de lier Spotify/YouTube Music et un navigateur aux actions JARVIS.
- Relance le service après connexion uniquement si le contrôle Android a déjà été activé explicitement; corrige le routage « ouvre/lance » et affiche les erreurs.
- Nettoie les noms de chansons et les requêtes Google; rapproche les noms demandés des applications réellement installées.
- Contrôle les sessions média Android avec autorisation explicite, ouvre les discussions WhatsApp et prépare SMS/WhatsApp sans jamais envoyer un message.
- Exécute les séquences autorisées étape par étape et indique les confirmations requises ou les limites imposées par Android.
- Confirme l’état média réel avant d’annoncer lecture/pause/suivant; cible Spotify ou YouTube Music explicitement.
- Prépare les e-mails sans les envoyer, cherche les livres dans l’application Amazon et traite les réveils, captures système et infos de stockage via Android.
- Bloque les lectures inventées d’e-mails, agendas ou photos; une intention Android non comprise ne retombe plus dans le chat libre.
- Permet de rédiger un brouillon de SMS, qui reste à vérifier et envoyer par l’utilisateur.
- Améliore les commandes vocales/texte pour lancer Chrome, Spotify, lancer une musique et reconnaître les noms de contacts avec accents ou emoji.
- Ajoute le verrouillage de l’écran via un service Accessibilité à autorisation explicite, sans lecture de l’écran ni clics.
- Ouvre le sélecteur photo Android natif et affiche les aperçus des images jointes avant leur envoi.
- Ajoute une interface vocale Android plein écran avec transcription partielle et états animés.
- Ajoute au tableau de bord administrateur les ressources du PC, la latence web et l’historique CPU/RAM/GPU.
- Ajoute dans l’application Android un tableau de bord admin mobile des métriques serveur et des courbes CPU/RAM/GPU.
- Permet un dialogue vocal continu lancé à la demande, avec écoute des tours suivants, interruption de la synthèse à la détection de la voix et arrêt explicite.
- Ajoute des prévisions Open-Meteo pour une ville, avec demande de localisation en suivi si elle manque.
- Reconnaît les salutations dans les commandes d’ouverture et choisit Google Photos pour les demandes naturelles de galerie; comprend les réponses « ouvre celle que tu veux ».
- Évite que la reconnaissance des mots courts de la voix synthétique n’interrompe JARVIS ou ne relance une réponse en boucle; masque les états d’écoute pendant la réflexion et la parole.
- Met en pause SpeechRecognizer pendant la synthèse vocale pour supprimer la boucle d’auto-écoute, puis reprend l’écoute après la réponse.
- Ajoute la lecture réelle de l’agenda Android avec autorisation explicite, ainsi que l’analyse de « planning de la semaine ».
- Ajoute la liaison Spotify PKCE depuis les paramètres et le démarrage/vérification de lecture via l’API Spotify; la lecture Web API exige Premium.
- Exécute de bout en bout « ouvre Spotify et lance ma musique » en ciblant Spotify et en confirmant le lecteur avant d’annoncer la lecture.
- Permet de modifier l’identifiant Client Spotify depuis les paramètres même après une configuration invalide et évite qu’un ancien retour OAuth annule une nouvelle liaison.
- Étend la recherche Android aux applications tierces qui déclarent l’intent de recherche Android; les autres peuvent toujours être ouvertes, sans prétendre les piloter.
"@

gh auth status | Out-Null
if ($LASTEXITCODE -ne 0) {
    throw "Connectez gh au compte GitHub propriétaire du dépôt avant de publier."
}
$releaseTags = gh release list --repo TheRealKilix/jarvis --limit 100 --json tagName --jq '.[].tagName'
if ($LASTEXITCODE -ne 0) {
    throw "Impossible de vérifier les releases existantes sur GitHub."
}
if ($releaseTags -contains $tag) {
    throw "La release $tag existe déjà. Incrémentez versionCode et versionName avant de publier."
}

& $gradle -p (Join-Path $PSScriptRoot "android-app") assembleDebug --no-daemon
if ($LASTEXITCODE -ne 0 -or -not (Test-Path $apk)) {
    throw "La compilation de l'APK a échoué."
}

if (Test-Path $previousApk) {
    $buildTools = Join-Path $env:LOCALAPPDATA "Android\Sdk\build-tools"
    $signer = Get-ChildItem -LiteralPath $buildTools -Directory |
        Sort-Object { [version]$_.Name } -Descending |
        ForEach-Object { Join-Path $_.FullName "apksigner.bat" } |
        Where-Object { Test-Path $_ } |
        Select-Object -First 1
    if (-not $signer) {
        throw "apksigner est introuvable; impossible de vérifier la clé de mise à jour."
    }
    $newCertificate = & $signer verify --print-certs $apk |
        Where-Object { $_ -match "Signer #1 certificate SHA-256 digest:" }
    $oldCertificate = & $signer verify --print-certs $previousApk |
        Where-Object { $_ -match "Signer #1 certificate SHA-256 digest:" }
    if (-not $newCertificate -or $newCertificate -ne $oldCertificate) {
        throw "La clé de signature a changé. La nouvelle APK ne mettrait pas à jour l'application installée."
    }
}

Copy-Item -LiteralPath $apk -Destination $releaseApk -Force
gh release create $tag $releaseApk `
    --repo TheRealKilix/jarvis `
    --title "JARVIS Android $version" `
    --notes $notes `
    --latest
if ($LASTEXITCODE -ne 0) {
    throw "La création de la release GitHub $tag a échoué."
}
Write-Host "Release publiée : https://github.com/TheRealKilix/jarvis/releases/tag/$tag"
