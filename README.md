# JARVIS

Chat web privé, local, connecté à Ollama. Les commandes de contrôle Android sont une exception strictement limitée à une liste d'actions natives autorisées; JARVIS n'a aucun accès au terminal ni aux fichiers. La liste de modèles est récupérée directement depuis les modèles actuellement installés dans Ollama.

## Configuration initiale

1. Démarrez Ollama et vérifiez qu'au moins un modèle est installé.
2. Installez Python 3.12 ou plus récent.
3. Dans PowerShell, à la racine du projet :

   ```powershell
   python -m venv venv
   .\venv\Scripts\python.exe -m pip install -r requirements.txt
   .\venv\Scripts\python.exe -m app.main
   ```

4. Ouvrez <http://127.0.0.1:8000> et créez votre compte JARVIS. Le premier compte devient administrateur. Les inscriptions suivantes sont désactivées par défaut; activez-les explicitement avec `JARVIS_ALLOW_REGISTRATION=true` si vous souhaitez autoriser d'autres comptes sur une instance accessible publiquement.

Configuration facultative dans `.env` : `OLLAMA_URL`, `JARVIS_PORT`, `JARVIS_TEMPERATURE` et `JARVIS_ALLOW_REGISTRATION`. Le routage automatique utilise par défaut `JARVIS_TEXT_MODEL=qwen3:8b`, `JARVIS_CODE_MODEL=qwen2.5-coder:7b` et `JARVIS_VISION_MODEL=qwen2.5vl:3b`; ces modèles doivent déjà être présents dans Ollama. Le sélecteur du chat permet de choisir **Automatique** ou de forcer n’importe quel modèle installé. Les comptes administrateurs peuvent modifier les spécialistes dans **Paramètres IA**.

## Contrôle du téléphone Android

Dans l'application, ouvrez **Paramètres → Contrôle Android → Activer le contrôle Android**. Gardez la notification persistante active; elle permet d'arrêter le service à tout moment. Le téléphone doit être connecté à votre compte JARVIS. Les commandes circulent sur HTTPS avec la session de ce compte et ne sont envoyées qu'à son appareil enregistré.

Le chat prend en charge l'ouverture d'applications par rapprochement avec les applications installées (y compris les alias e-mail, réveil et galerie), les recherches Spotify/YouTube Music, les recherches de livres dans Amazon, le volume, les commandes média, les captures d'écran, l'espace de stockage, les réveils et l'ouverture d'une conversation WhatsApp. Les commandes lecture/pause/piste suivante sont ciblées sur le lecteur nommé et JARVIS attend la confirmation de l'état média avant d'annoncer un succès. Android exige d'activer **Accès aux notifications** pour JARVIS; cette permission sert uniquement au contrôle des sessions média et n'est pas utilisée pour lire ni transmettre le contenu des notifications. Une recherche de titre ou de playlist Spotify ouvre les résultats, mais JARVIS ne peut pas sélectionner ni démarrer automatiquement un résultat sans une intégration Spotify autorisée.

L'accès aux contacts est facultatif et demandé pour trouver un numéro. Appeler ouvre le composeur et nécessite votre confirmation. Les SMS/WhatsApp et les e-mails sont préparés dans l'application correspondante, mais jamais envoyés par JARVIS : vérifiez puis touchez vous-même **Envoyer**. JARVIS peut rédiger un brouillon SMS, mais ne lit pas les e-mails ni l'agenda et ne peut pas inspecter les photos de la galerie. Pour ces données, il demande de joindre l'image au chat ou d'utiliser l'application concernée, au lieu d'inventer un résultat. Le réveil doit être confirmé dans l'application Horloge. Les captures d'écran demandent l'activation du service Accessibilité; JARVIS peut demander la capture système mais ne peut pas la récupérer pour l'analyser.

Android impose également de modifier Wi-Fi/Bluetooth dans ses réglages et interdit à une application standard de forcer la fermeture des autres applications; JARVIS ouvre les réglages ou explique la limite, sans prétendre avoir effectué ces opérations.

Pour le verrouillage, le menu d'alimentation ou les captures, ouvrez **Paramètres → Contrôle Android → Configurer le verrouillage de l’écran**, puis activez manuellement le service JARVIS dans les réglages Android d'accessibilité. Ce service n'inspecte pas l'écran et n'effectue aucun clic; il demande uniquement les actions système correspondantes quand vous les commandez.

Android peut bloquer le lancement d'une application depuis l'arrière-plan : dans ce cas, JARVIS affiche une notification à toucher pour ouvrir l'application. Les commandes média et volume peuvent s'exécuter sans ouvrir l'interface. HyperOS/MIUI peut arrêter les services en arrière-plan; autorisez les notifications et le démarrage en arrière-plan, et retirez JARVIS de l'optimisation batterie si nécessaire. L'activation est révocable dans l'application ou depuis la notification persistante.

## Génération d’images et GPU

La génération d’images utilise ComfyUI en service local et le workflow API Stable Diffusion 1.5. Installez ComfyUI et un checkpoint SD 1.5 une fois, puis configurez `.env` :

```dotenv
COMFYUI_URL=http://127.0.0.1:8188
COMFYUI_DIRECTORY=C:\chemin\vers\ComfyUI
COMFYUI_PYTHON=C:\chemin\vers\ComfyUI\venv\Scripts\python.exe
JARVIS_IMAGE_CHECKPOINT=nom-du-checkpoint.safetensors
JARVIS_IMAGE_WIDTH=512
JARVIS_IMAGE_HEIGHT=512
JARVIS_IMAGE_STEPS=20
```

`COMFYUI_PYTHON` est facultatif si ComfyUI contient son propre environnement Python détectable. Au démarrage, JARVIS lance ComfyUI sans ouvrir son interface navigateur et l’arrête avec le serveur JARVIS. Un workflow API JSON personnalisé peut être sélectionné dans **Paramètres IA**; il peut utiliser `{{prompt}}`, `{{negative_prompt}}`, `{{seed}}`, `{{width}}`, `{{height}}` et `{{steps}}`.

JARVIS décharge les modèles Ollama avant une génération puis refuse explicitement le calcul si ComfyUI n’annonce pas CUDA/NVIDIA, si moins de 3,5 Gio de VRAM ou 1 Gio de RAM sont disponibles, ou si le workflow/checkpoint manque. Les modèles texte, code, vision et diffusion ne sont donc pas chargés ensemble volontairement. Les statistiques affichent les ressources disponibles et les temps réels des images réussies. Les réglages 512 × 512 et 20 étapes sont le point de départ recommandé pour 6 Gio de VRAM; les dimensions et le nombre d’étapes restent ajustables par l’administrateur.

## Accès à distance gratuit

JARVIS reste hébergé sur votre PC. Tailscale Funnel fournit une adresse HTTPS stable, utilisable hors de votre réseau local; aucun port du routeur n'est à ouvrir.

1. Connectez le PC à votre tailnet Tailscale et activez Funnel une première fois avec `tailscale funnel --bg 3000`; approuvez Funnel sur le tableau de bord Tailscale si demandé.
2. Vous pouvez installer Tailscale sur le téléphone et le connecter au même tailnet; l'adresse Funnel reste également accessible sans application Tailscale.
3. Lancez `start.bat`. Il démarre JARVIS sur le port 3000, vérifie le Funnel et ouvre `https://ideapadgaming.tailbc57c4.ts.net`.

L'adresse Funnel est stable tant que le nom de la machine et le tailnet ne changent pas. Le Funnel donne une adresse publique : l'accès à JARVIS reste protégé par le compte et la session HTTPS. Le PC, Ollama et Tailscale doivent rester allumés. L'app Android utilise cette même adresse.

Pour régler Ollama ou le port, définissez par exemple `OLLAMA_URL=http://127.0.0.1:11434` et `JARVIS_PORT=8000` dans `.env`.

## Application Android

L'application native se trouve dans `android-app`. Elle utilise directement l'API JARVIS en HTTPS : connexion/création de compte, conversations, modèles Ollama, statistiques en direct et réponses en streaming. L'interface et le logo sont natifs Android; aucun WebView n'est utilisé.

L'APK installable est `Jarvis.apk`. Pour reconstruire l'APK, lancez `.\android-app\gradlew.bat -p android-app assembleDebug`; le résultat est dans `android-app\app\build\outputs\apk\debug\app-debug.apk`. `.\publish_android_release.ps1` publie l'APK signé dans une GitHub Release après l'incrément de `versionCode` et `versionName` dans `android-app\app\build.gradle`.

Au premier lancement, l'app utilise l'URL Tailscale stable préconfigurée. Elle vérifie les GitHub Releases au démarrage et affiche une mise à jour disponible. Android vérifie encore la signature, demande l'autorisation d'installation si nécessaire, puis remplace l'app installée sans effacer ses données; aucune application Android standard ne peut installer une mise à jour silencieusement.

Le bouton microphone démarre un dialogue vocal continu avec interface plein écran. Pour empêcher JARVIS de se reconnaître lui-même, le microphone est coupé pendant la synthèse vocale puis réactivé après un court délai; il n'est donc pas possible d'interrompre une réponse en cours. **Terminer le dialogue** ferme l'écoute et la notification Android. L'accès au microphone est visible et reste soumis aux autorisations et au service de reconnaissance du téléphone; le wake word en arrière-plan n'est pas activé.

Dans **Paramètres → Intégrations**, JARVIS peut lire les événements des calendriers déjà synchronisés sur Android après autorisation explicite. Spotify se lie via PKCE : configurez un Client ID dans Spotify Developer et inscrivez `http://127.0.0.1` comme Redirect URI. Les jetons sont chiffrés avec Android Keystore; la lecture par Web API nécessite Spotify Premium et un appareil Spotify disponible.

Le compte administrateur dispose dans **Paramètres → Administration** d'un tableau de bord mobile actualisé toutes les cinq secondes : CPU, mémoire, GPU/VRAM, température, disque, durée de fonctionnement, latence HTTP et courbes d'historique.

Les demandes de prévisions météo utilisent le service Open-Meteo avec géolocalisation par ville. JARVIS demande une ville lorsqu'elle n'est pas précisée; le nom de ville est transmis à Open-Meteo. Pour ouvrir la galerie, les formulations telles que « ouvre ma galerie photos Google » ciblent Google Photos si l'application est installée.

Les mises à jour sont téléchargées depuis les GitHub Releases et la signature est comparée à celle de l'app installée avant de demander à Android l'installation. Android remplace l'APK de façon atomique et conserve les données; l'autorisation de sources inconnues peut être demandée une fois. Pour publier une nouvelle version, incrémentez `versionCode` et `versionName`, puis lancez `.\publish_android_release.ps1`. Conservez la clé debug Android de ce PC pour que les versions publiées puissent mettre à jour l'app déjà installée.
