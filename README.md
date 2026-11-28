# JARVIS

Chat web privé, local, connecté à Ollama. JARVIS n'a aucun outil, agent ou accès au terminal : il envoie et reçoit uniquement des messages de chat. La liste de modèles est récupérée directement depuis les modèles actuellement installés dans Ollama.

## Configuration initiale

1. Démarrez Ollama et vérifiez qu'au moins un modèle est installé.
2. Installez Python 3.12 ou plus récent.
3. Dans PowerShell, à la racine du projet :

   ```powershell
   python -m venv venv
   .\venv\Scripts\python.exe -m pip install -r requirements.txt
   .\venv\Scripts\python.exe -m app.main
   ```

4. Pour la première configuration uniquement, ouvrez <http://127.0.0.1:8000> et créez le compte JARVIS. Cette première inscription devient le compte personnel; les suivantes sont désactivées par défaut.

Configuration facultative dans `.env` : `OLLAMA_URL`, `OLLAMA_MODEL`, `JARVIS_PORT`, `JARVIS_TEMPERATURE` et `JARVIS_ALLOW_REGISTRATION=true`.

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

La saisie vocale à la demande est disponible avec le bouton microphone. L'écoute du mot-clé « Jarvis » est facultative et doit être activée dans **Paramètres** : Android exige la permission micro, une notification permanente et la reconnaissance vocale hors ligne de l'appareil (Android 12+). Le mot-clé est détecté localement; seule la phrase reconnue après activation est envoyée au serveur JARVIS. Le micro reste alors ouvert jusqu'à désactivation. L'économie d'énergie du fabricant ou un redémarrage du téléphone peuvent interrompre ce service; relancez JARVIS pour le réactiver.

Les mises à jour sont téléchargées depuis les GitHub Releases et la signature est comparée à celle de l'app installée avant de demander à Android l'installation. Android remplace l'APK de façon atomique et conserve les données; l'autorisation de sources inconnues peut être demandée une fois. Pour publier une nouvelle version, incrémentez `versionCode` et `versionName`, puis lancez `.\publish_android_release.ps1`. Conservez la clé debug Android de ce PC pour que les versions publiées puissent mettre à jour l'app déjà installée.
