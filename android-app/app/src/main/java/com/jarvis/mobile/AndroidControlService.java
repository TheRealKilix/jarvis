package com.jarvis.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.SearchManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.media.AudioManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.os.StatFs;
import android.provider.ContactsContract;
import android.provider.CalendarContract;
import android.telephony.PhoneNumberUtils;
import android.text.TextUtils;
import android.util.Log;
import android.util.Patterns;
import android.view.KeyEvent;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.text.DateFormat;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class AndroidControlService extends Service {
    static final String ACTION_ENABLE = "com.jarvis.mobile.android_control.ENABLE";
    static final String ACTION_DISABLE = "com.jarvis.mobile.android_control.DISABLE";

    private static final String CHANNEL_ID = "jarvis_android_control";
    private static final String TAG = "JarvisAndroidControl";
    private static final int NOTIFICATION_ID = 2307;
    private static final long RETRY_DELAY_MS = 5_000;
    private static final Set<String> SEQUENCE_ACTIONS = Set.of(
            "OPEN_APP", "SMART_LAUNCH", "SET_VOLUME", "MEDIA_CONTROL", "PLAY_MUSIC",
            "DIAL_CONTACT", "PREPARE_MESSAGE", "OPEN_CHAT", "LOCK_SCREEN",
            "PREPARE_EMAIL", "APP_SEARCH", "SCREENSHOT", "DEVICE_INFO", "READ_CALENDAR", "SET_ALARM",
            "WEB_SEARCH", "OPEN_SETTING", "POWER_DIALOG");

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile boolean running;
    private JarvisApi api;

    @Override
    public void onCreate() {
        super.onCreate();
        api = new JarvisApi(this);
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_DISABLE.equals(intent.getAction())) {
            running = false;
            api.setAndroidDeviceControlEnabled(false);
            worker.execute(() -> {
                try {
                    updateDevice(false);
                } catch (Exception ignored) {
                    // The local switch is authoritative; the disabled state is retried at next sign-in.
                }
                stopSelf(startId);
            });
            return START_NOT_STICKY;
        }
        api.setAndroidDeviceControlEnabled(true);
        api.setAndroidDeviceControlStatus("Connexion au serveur JARVIS en cours.");
        startForeground(NOTIFICATION_ID, buildNotification("Connexion sécurisée au serveur JARVIS"));
        if (!running) {
            running = true;
            worker.execute(this::runCommandLoop);
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        worker.shutdownNow();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void runCommandLoop() {
        while (running) {
            try {
                updateDevice(true);
                JSONObject response = api.getNextAndroidCommand(api.getAndroidDeviceId());
                JSONObject command = response.optJSONObject("command");
                if (command != null) {
                    executeCommand(command);
                }
            } catch (Exception exception) {
                if (!running) break;
                String detail = exception.getMessage() == null
                        ? exception.getClass().getSimpleName() : exception.getMessage();
                api.setAndroidDeviceControlStatus("Connexion au serveur impossible : " + detail);
                updateNotification("Serveur indisponible — nouvelle tentative");
                Log.w(TAG, "Device heartbeat or command polling failed", exception);
                try {
                    Thread.sleep(RETRY_DELAY_MS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    private void updateDevice(boolean enabled) throws IOException, JSONException {
        int battery = Math.max(0, batteryPercent());
        JSONArray permissions = new JSONArray();
        if (checkSelfPermission(android.Manifest.permission.READ_CONTACTS)
                == PackageManager.PERMISSION_GRANTED) {
            permissions.put("READ_CONTACTS");
        }
        if (checkSelfPermission(android.Manifest.permission.READ_CALENDAR)
                == PackageManager.PERMISSION_GRANTED) {
            permissions.put("READ_CALENDAR");
        }
        if (MediaSessionControlService.hasAccess(this)) {
            permissions.put("MEDIA_SESSION_CONTROL");
        }
        if (Build.VERSION.SDK_INT < 33
                || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) {
            permissions.put("POST_NOTIFICATIONS");
        }
        api.updateAndroidDevice(
                api.getAndroidDeviceId(),
                Build.MANUFACTURER + " " + Build.MODEL,
                battery,
                permissions,
                enabled);
        api.setAndroidDeviceControlStatus(enabled
                ? "Connecté au serveur JARVIS."
                : "Contrôle Android désactivé.");
        updateNotification(enabled
                ? "Connecté — commandes du compte authentifié uniquement"
                : "Contrôle Android désactivé");
    }

    private int batteryPercent() {
        Intent status = registerReceiver(null, new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (status == null) return -1;
        int level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        return level < 0 || scale <= 0 ? -1 : Math.round(level * 100f / scale);
    }

    private void executeCommand(JSONObject command) {
        String id = command.optString("id", "");
        String action = command.optString("action", "");
        JSONObject parameters = command.optJSONObject("parameters");
        if (parameters == null) parameters = new JSONObject();
        try {
            ActionResult result = "SEQUENCE".equals(action)
                    ? executeSequence(parameters, id)
                    : executeAction(action, parameters, id);
            report(id, result.status, result.message);
        } catch (Exception exception) {
            report(id, "failed", exception.getMessage() == null
                    ? "L’action n’a pas pu être exécutée." : exception.getMessage());
        }
    }

    private ActionResult executeSequence(JSONObject parameters, String commandId) throws Exception {
        JSONArray steps = parameters.optJSONArray("steps");
        if (steps == null || steps.length() < 2 || steps.length() > 4) {
            throw new IllegalArgumentException("La séquence doit contenir de 2 à 4 actions.");
        }
        List<String> completed = new ArrayList<>();
        for (int i = 0; i < steps.length(); i++) {
            JSONObject step = steps.optJSONObject(i);
            String action = step == null ? "" : step.optString("action", "");
            if (!SEQUENCE_ACTIONS.contains(action)) {
                throw new IllegalArgumentException("Une étape de cette séquence n’est pas autorisée.");
            }
            JSONObject stepParameters = step.optJSONObject("parameters");
            if ("OPEN_APP".equals(action) && i + 1 < steps.length()
                    && launchesAppForMusic(
                            stepParameters == null ? new JSONObject() : stepParameters,
                            steps.optJSONObject(i + 1))) {
                continue;
            }
            ActionResult result;
            try {
                result = executeAction(
                        action,
                        stepParameters == null ? new JSONObject() : stepParameters,
                        commandId);
            } catch (Exception exception) {
                String detail = exception.getMessage() == null
                        ? "l’action n’a pas pu être exécutée" : exception.getMessage();
                return new ActionResult(
                        "failed",
                        "Étape " + (i + 1) + "/" + steps.length() + " : " + detail);
            }
            if (!"completed".equals(result.status)) {
                return new ActionResult(
                        result.status,
                        "Étape " + (i + 1) + "/" + steps.length() + " : " + result.message);
            }
            completed.add(result.message);
        }
        return new ActionResult("completed", TextUtils.join(" Puis, ", completed));
    }

    private boolean launchesAppForMusic(JSONObject openParameters, JSONObject nextStep) {
        if (nextStep == null || !"PLAY_MUSIC".equals(nextStep.optString("action", ""))) {
            return false;
        }
        JSONObject musicParameters = nextStep.optJSONObject("parameters");
        String appName = normalize(openParameters.optString("app_name", ""));
        String musicApp = normalize(
                musicParameters == null ? "" : musicParameters.optString("app", ""));
        return (appName.contains("spotify") && musicApp.contains("spotify"))
                || (appName.contains("youtube") && musicApp.contains("youtube"));
    }

    private ActionResult executeAction(String action, JSONObject parameters, String commandId)
            throws Exception {
        switch (action) {
            case "OPEN_APP":
                return openApp(parameters, commandId);
            case "SMART_LAUNCH":
                return smartLaunch(parameters, commandId);
            case "SET_VOLUME":
                setVolume(parameters);
                return completed("Volume du téléphone réglé.");
            case "MEDIA_CONTROL":
                return controlMedia(parameters);
            case "PLAY_MUSIC":
                return playMusic(parameters, commandId);
            case "APP_SEARCH":
                return searchInApp(parameters, commandId);
            case "DIAL_CONTACT":
                return prepareCall(parameters, commandId);
            case "PREPARE_MESSAGE":
                return prepareMessage(parameters, commandId);
            case "PREPARE_EMAIL":
                return prepareEmail(parameters, commandId);
            case "OPEN_CHAT":
                return openChat(parameters, commandId);
            case "SCREENSHOT":
                if (!JarvisAccessibilityService.takeScreenshot()) {
                    throw new SecurityException(
                            "Autorisez le service JARVIS dans Accessibilité pour demander une capture d’écran.");
                }
                return completed("Demande de capture d’écran transmise à Android.");
            case "DEVICE_INFO":
                return getDeviceInfo(parameters);
            case "READ_CALENDAR":
                return readCalendar(parameters);
            case "SET_ALARM":
                return setAlarm(parameters, commandId);
            case "LOCK_SCREEN":
                if (!JarvisAccessibilityService.lockScreen()) {
                    throw new SecurityException(
                            "Autorisez le service JARVIS dans Accessibilité pour verrouiller l’écran.");
                }
                return completed("Verrouillage de l’écran demandé à Android.");
            case "WEB_SEARCH":
                return webSearch(parameters, commandId);
            case "OPEN_SETTING":
                return openSetting(parameters, commandId);
            case "POWER_DIALOG":
                if (!JarvisAccessibilityService.showPowerDialog()) {
                    throw new SecurityException(
                            "Autorisez le service JARVIS dans Accessibilité pour afficher le menu d’alimentation.");
                }
                return new ActionResult(
                        "requires_confirmation",
                        "Le menu d’alimentation Android est affiché; choisissez vous-même l’action.");
            default:
                return new ActionResult(
                        "failed", "Cette action n’est pas autorisée par JARVIS.");
        }
    }

    private ActionResult openApp(JSONObject parameters, String commandId) throws Exception {
        String requested = parameters.optString("app_name", "").trim();
        if (requested.isEmpty()) throw new IllegalArgumentException("Nom d’application manquant.");
        String normalizedRequest = normalize(requested);
        Intent launch;
        if (normalizedRequest.equals("parametres")
                || normalizedRequest.equals("mes parametres")
                || normalizedRequest.equals("settings")) {
            launch = new Intent(android.provider.Settings.ACTION_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return openDestination(launch, "Paramètres", commandId);
        }
        if (normalizedRequest.equals("contacts") || normalizedRequest.equals("mes contacts")) {
            launch = new Intent(
                    Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return openDestination(launch, "Contacts", commandId);
        }
        ResolveInfo match = findBestLauncherMatch(requested);
        if (match == null) {
            throw new IllegalArgumentException(
                    "Aucune application installée ne correspond à « " + requested + " ».");
        }
        return openMatchedApp(match, commandId);
    }

    private ActionResult smartLaunch(JSONObject parameters, String commandId) throws Exception {
        String target = parameters.optString("target", "").trim();
        if (target.isEmpty()) throw new IllegalArgumentException("Nom d’application ou titre manquant.");
        ResolveInfo match = findBestLauncherMatch(target);
        if (match != null) return openMatchedApp(match, commandId);
        return playMusic(new JSONObject().put("query", cleanMusicTarget(target)), commandId);
    }

    private ActionResult openMatchedApp(ResolveInfo match, String commandId) throws Exception {
        Intent launch = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(match.activityInfo.packageName, match.activityInfo.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return openDestination(
                launch, match.loadLabel(getPackageManager()).toString(), commandId);
    }

    private ResolveInfo findBestLauncherMatch(String requested) {
        String needle = compact(requested);
        if (needle.isEmpty()) return null;
        Set<String> requestedAliases = appAliases(requested);
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = getPackageManager().queryIntentActivities(launcher, 0);
        ResolveInfo best = null;
        int bestScore = Integer.MAX_VALUE;
        boolean ambiguous = false;
        Set<String> packages = new java.util.HashSet<>();
        for (ResolveInfo app : apps) {
            if (!packages.add(app.activityInfo.packageName)) continue;
            CharSequence appLabel = app.loadLabel(getPackageManager());
            if (appLabel == null) continue;
            String candidate = compact(appLabel.toString());
            Set<String> candidateAliases = appAliases(appLabel.toString());
            if ("com.google.android.apps.photos".equals(app.activityInfo.packageName)) {
                candidateAliases.add("googlephotos");
            }
            int score;
            if (needle.equals(candidate)) {
                score = 0;
            } else if (!java.util.Collections.disjoint(requestedAliases, candidateAliases)) {
                score = 0;
            } else if (candidate.contains(needle) || needle.contains(candidate)) {
                score = 1 + Math.abs(candidate.length() - needle.length());
            } else {
                score = editDistance(needle, candidate);
                int threshold = Math.max(1, Math.min(3, Math.max(needle.length(), candidate.length()) / 5));
                if (score > threshold) continue;
            }
            if (score < bestScore) {
                best = app;
                bestScore = score;
                ambiguous = false;
            } else if (score == bestScore && best != null
                    && !best.activityInfo.packageName.equals(app.activityInfo.packageName)) {
                ambiguous = true;
            }
        }
        if (ambiguous) {
            throw new IllegalArgumentException(
                    "Plusieurs applications correspondent à « " + requested
                            + " ». Précisez le nom affiché dans l’onglet Applications.");
        }
        return best;
    }

    private int editDistance(String left, String right) {
        int[] previous = new int[right.length() + 1];
        int[] current = new int[right.length() + 1];
        for (int j = 0; j <= right.length(); j++) previous[j] = j;
        for (int i = 1; i <= left.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= right.length(); j++) {
                int substitution = previous[j - 1]
                        + (left.charAt(i - 1) == right.charAt(j - 1) ? 0 : 1);
                current[j] = Math.min(
                        Math.min(previous[j] + 1, current[j - 1] + 1), substitution);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[right.length()];
    }

    private String compact(String value) {
        return normalize(value).replace(" ", "");
    }

    private Set<String> appAliases(String value) {
        String normalized = normalize(value);
        Set<String> aliases = new HashSet<>();
        boolean googlePhotos = normalized.contains("google")
                && (normalized.contains("photo") || normalized.contains("galerie")
                || normalized.contains("gallery") || normalized.contains("image"));
        if (normalized.contains("mail") || normalized.contains("email")
                || normalized.contains("courriel") || normalized.contains("messagerie")
                || normalized.contains("boite") || normalized.contains("gmail")
                || normalized.contains("outlook") || normalized.contains("proton")) {
            aliases.addAll(Set.of("gmail", "outlook", "protonmail", "mail", "email"));
        }
        if (normalized.contains("reveil") || normalized.contains("alarme")
                || normalized.contains("horloge") || normalized.contains("clock")
                || normalized.contains("alarm")) {
            aliases.addAll(Set.of("reveil", "alarme", "horloge", "clock", "alarm"));
        }
        if (googlePhotos) {
            aliases.add("googlephotos");
        } else if (normalized.contains("photo") || normalized.contains("galerie")
                || normalized.contains("gallery") || normalized.contains("images")) {
            aliases.addAll(Set.of("photo", "photos", "galerie", "gallery", "images"));
        }
        return aliases;
    }

    private String cleanMusicTarget(String value) {
        return value.replaceFirst(
                "(?i)^(?:la\\s+)?(?:musique|chanson|titre|morceau|playlist)\\s+", "")
                .trim();
    }

    private ActionResult openDestination(Intent launch, String label, String commandId)
            throws Exception {
        if (MainActivity.isVisible()) {
            startActivity(launch);
            return completed(label + " ouvert.");
        }
        postActionNotification(
                "Ouvrir " + label,
                "Touchez pour ouvrir " + label + " sur ce téléphone.",
                launch,
                commandId);
        return new ActionResult(
                "requires_confirmation",
                "Touchez la notification du téléphone pour ouvrir " + label + ".");
    }

    private ActionResult webSearch(JSONObject parameters, String commandId) throws Exception {
        String query = parameters.optString("query", "").trim();
        if (query.isEmpty()) throw new IllegalArgumentException("Recherche vide.");
        Intent search = new Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://www.google.com/search?q="
                            + Uri.encode(query)))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        String linkedBrowser = api.getAndroidAppIntegration("search");
        if (!linkedBrowser.isEmpty()) {
            search.setPackage(linkedBrowser);
            if (search.resolveActivity(getPackageManager()) == null) {
                api.setAndroidAppIntegration("search", "");
                search.setPackage(null);
            }
        }
        if (search.getPackage() == null) {
            for (ResolveInfo app : getPackageManager().queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
                    0)) {
                CharSequence label = app.loadLabel(getPackageManager());
                if (label != null
                        && normalize(label.toString()).contains("chrome")) {
                    search.setPackage(app.activityInfo.packageName);
                    break;
                }
            }
        }
        String browser = search.getPackage() == null
                ? "votre navigateur par défaut"
                : String.valueOf(getPackageManager().getApplicationLabel(
                        getPackageManager().getApplicationInfo(search.getPackage(), 0)));
        if (MainActivity.isVisible()) {
            startActivity(search);
            return completed("Recherche de « " + query + " » ouverte dans " + browser + ".");
        }
        postActionNotification("Recherche Google", query, search, commandId);
        return new ActionResult(
                "requires_confirmation",
                "Touchez la notification pour ouvrir la recherche « " + query + " » dans "
                        + browser + ".");
    }

    private ActionResult searchInApp(JSONObject parameters, String commandId) throws Exception {
        String appName = normalize(parameters.optString("app_name", ""));
        String query = parameters.optString("query", "").trim();
        if (query.isEmpty()) {
            throw new IllegalArgumentException(
                    "Cette recherche dans une application n’est pas prise en charge.");
        }
        ResolveInfo app = findBestLauncherMatch(appName);
        if (app == null) {
            throw new IllegalArgumentException(
                    "Aucune application installée ne correspond à « " + appName + " ».");
        }
        String appLabel = String.valueOf(app.loadLabel(getPackageManager()));
        String appSearchUrl = null;
        if (appName.equals("amazon")) {
            appLabel = "Amazon";
            appSearchUrl = "https://www.amazon.fr/s?k=" + Uri.encode(query);
        } else if (appName.equals("youtube")) {
            appLabel = "YouTube";
            appSearchUrl = "https://www.youtube.com/results?search_query="
                    + Uri.encode(query);
        } else if (appName.equals("youtube music")) {
            appLabel = "YouTube Music";
            appSearchUrl = "https://music.youtube.com/search?q=" + Uri.encode(query);
        }
        Intent search;
        if (appSearchUrl != null) {
            search = new Intent(Intent.ACTION_VIEW, Uri.parse(appSearchUrl))
                    .setPackage(app.activityInfo.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        } else {
            search = new Intent(Intent.ACTION_SEARCH)
                    .setPackage(app.activityInfo.packageName)
                    .putExtra(SearchManager.QUERY, query)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (search.resolveActivity(getPackageManager()) == null) {
                ActionResult opened = openMatchedApp(app, commandId);
                return new ActionResult(
                        "requires_confirmation",
                        opened.message + " Android n’expose pas de recherche automatique "
                                + "pour cette application; recherchez-y manuellement.");
            }
        }
        return openDestination(
                search, "Recherche dans " + appLabel + " pour « " + query + " »", commandId);
    }

    private ActionResult setAlarm(JSONObject parameters, String commandId) throws Exception {
        int hour = parameters.optInt("hour", -1);
        int minute = parameters.optInt("minute", -1);
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
            throw new IllegalArgumentException("Heure de réveil invalide.");
        }
        Intent alarm = new Intent(android.provider.AlarmClock.ACTION_SET_ALARM)
                .putExtra(android.provider.AlarmClock.EXTRA_HOUR, hour)
                .putExtra(android.provider.AlarmClock.EXTRA_MINUTES, minute)
                .putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, false)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (alarm.resolveActivity(getPackageManager()) == null) {
            throw new IllegalArgumentException(
                    "Aucune application Horloge ne peut créer ce réveil.");
        }
        ActionResult opened = openDestination(
                alarm, String.format(Locale.FRANCE, "Réveil à %02d:%02d", hour, minute),
                commandId);
        return new ActionResult(
                "requires_confirmation",
                opened.message + " Confirmez l’heure dans l’application Horloge; "
                        + "JARVIS n’a pas enregistré le réveil.");
    }

    private ActionResult getDeviceInfo(JSONObject parameters) {
        String kind = parameters.optString("kind", "");
        if ("battery".equals(kind)) {
            int percent = batteryPercent();
            if (percent < 0 || percent > 100) {
                throw new IllegalStateException(
                        "Android n’a pas fourni une mesure de batterie valide.");
            }
            return completed("Android indique une batterie à " + percent + " %.");
        }
        if (!"storage".equals(kind)) {
            throw new IllegalArgumentException("Information du téléphone non prise en charge.");
        }
        StatFs storage = new StatFs(Environment.getDataDirectory().getAbsolutePath());
        long totalBytes = storage.getBlockCountLong() * storage.getBlockSizeLong();
        long freeBytes = storage.getAvailableBlocksLong() * storage.getBlockSizeLong();
        if (totalBytes <= 0 || freeBytes < 0 || freeBytes > totalBytes) {
            throw new IllegalStateException(
                    "Android n’a pas fourni une mesure de stockage valide.");
        }
        double gibibyte = 1024d * 1024d * 1024d;
        return completed(String.format(
                Locale.FRANCE,
                "Stockage interne mesuré par Android : %.1f Gio libres sur %.1f Gio.",
                freeBytes / gibibyte,
                totalBytes / gibibyte));
    }

    private ActionResult readCalendar(JSONObject parameters) {
        if (checkSelfPermission(android.Manifest.permission.READ_CALENDAR)
                != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException(
                    "Autorisez l’accès à l’agenda dans Paramètres → Intégrations pour lire vos événements.");
        }
        String period = parameters.optString("period", "THIS_WEEK");
        Calendar start = Calendar.getInstance();
        start.setFirstDayOfWeek(Calendar.MONDAY);
        if ("NEXT_WEEK".equals(period) || "THIS_WEEK".equals(period)) {
            start.set(Calendar.DAY_OF_WEEK, Calendar.MONDAY);
            start.set(Calendar.HOUR_OF_DAY, 0);
            start.set(Calendar.MINUTE, 0);
            start.set(Calendar.SECOND, 0);
            start.set(Calendar.MILLISECOND, 0);
            if ("NEXT_WEEK".equals(period)) start.add(Calendar.WEEK_OF_YEAR, 1);
        } else if ("TODAY".equals(period) || "TOMORROW".equals(period)) {
            start.set(Calendar.HOUR_OF_DAY, 0);
            start.set(Calendar.MINUTE, 0);
            start.set(Calendar.SECOND, 0);
            start.set(Calendar.MILLISECOND, 0);
            if ("TOMORROW".equals(period)) start.add(Calendar.DAY_OF_YEAR, 1);
        } else if (!"NEXT_7_DAYS".equals(period)) {
            throw new IllegalArgumentException("Période d’agenda non prise en charge.");
        }
        Calendar end = (Calendar) start.clone();
        if ("TODAY".equals(period) || "TOMORROW".equals(period)) {
            end.add(Calendar.DAY_OF_YEAR, 1);
        } else if ("NEXT_7_DAYS".equals(period)) {
            end.add(Calendar.DAY_OF_YEAR, 7);
        } else {
            end.add(Calendar.WEEK_OF_YEAR, 1);
        }

        Uri.Builder range = CalendarContract.Instances.CONTENT_URI.buildUpon()
                .appendPath(Long.toString(start.getTimeInMillis()))
                .appendPath(Long.toString(end.getTimeInMillis()));
        String[] columns = {
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.EVENT_LOCATION
        };
        DateFormat dateTime = DateFormat.getDateTimeInstance(
                DateFormat.MEDIUM, DateFormat.SHORT, Locale.getDefault());
        DateFormat date = DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault());
        StringBuilder summary = new StringBuilder("Événements de votre agenda :");
        int count = 0;
        try (Cursor cursor = getContentResolver().query(
                range.build(), columns, null, null,
                CalendarContract.Instances.BEGIN + " ASC")) {
            if (cursor == null) {
                throw new IllegalStateException("Android n’a pas pu lire les événements du calendrier.");
            }
            int titleColumn = cursor.getColumnIndexOrThrow(CalendarContract.Instances.TITLE);
            int beginColumn = cursor.getColumnIndexOrThrow(CalendarContract.Instances.BEGIN);
            int allDayColumn = cursor.getColumnIndexOrThrow(CalendarContract.Instances.ALL_DAY);
            int locationColumn = cursor.getColumnIndexOrThrow(
                    CalendarContract.Instances.EVENT_LOCATION);
            while (cursor.moveToNext() && count < 30) {
                String title = cursor.getString(titleColumn);
                boolean allDay = cursor.getInt(allDayColumn) != 0;
                long beginsAt = cursor.getLong(beginColumn);
                String location = cursor.getString(locationColumn);
                summary.append("\n• ");
                summary.append(allDay ? date.format(new Date(beginsAt))
                        : dateTime.format(new Date(beginsAt)));
                summary.append(" — ").append(TextUtils.isEmpty(title) ? "Événement sans titre" : title);
                if (!TextUtils.isEmpty(location)) summary.append(" (").append(location).append(')');
                count++;
            }
        } catch (SecurityException exception) {
            throw new SecurityException(
                    "Android a refusé la lecture de l’agenda. Vérifiez l’autorisation READ_CALENDAR.");
        }
        if (count == 0) return completed("Aucun événement trouvé pour cette période.");
        if (count == 30) summary.append("\nLa liste est limitée aux 30 premiers événements.");
        return completed(summary.toString());
    }

    private ActionResult openSetting(JSONObject parameters, String commandId) throws Exception {
        String setting = parameters.optString("setting", "").trim();
        String operation = parameters.optString("operation", "").trim();
        String action;
        switch (normalize(setting)) {
                case "wifi":
                case "wi fi":
                    action = android.provider.Settings.ACTION_WIFI_SETTINGS;
                    break;
                case "bluetooth":
                    action = android.provider.Settings.ACTION_BLUETOOTH_SETTINGS;
                    break;
                case "son":
                    action = android.provider.Settings.ACTION_SOUND_SETTINGS;
                    break;
                case "luminosite":
                case "luminosite ecran":
                case "ecran":
                case "luminosité":
                    action = android.provider.Settings.ACTION_DISPLAY_SETTINGS;
                    break;
                case "applications":
                    action = android.provider.Settings.ACTION_APPLICATION_SETTINGS;
                    break;
                case "batterie":
                    action = android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS;
                    break;
                case "localisation":
                case "gps":
                    action = android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS;
                    break;
                default:
                    action = android.provider.Settings.ACTION_SETTINGS;
        }
        Intent destination = new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ActionResult result = openDestination(
                destination, "Réglages " + setting, commandId);
        if (operation.isEmpty()) return result;
        String detail = operation.equals("scan")
                ? "Android doit lancer la recherche manuellement."
                : "Android exige que vous changiez l’état manuellement; JARVIS ne l’a pas modifié.";
        return new ActionResult(
                "requires_confirmation",
                result.message + " " + detail);
    }

    private void setVolume(JSONObject parameters) {
        int percent = parameters.optInt("percent", -1);
        if (percent < 0 || percent > 100) {
            throw new IllegalArgumentException("Le volume doit être compris entre 0 et 100 %.");
        }
        AudioManager audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        int maximum = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        audio.setStreamVolume(
                AudioManager.STREAM_MUSIC,
                Math.round(maximum * percent / 100f),
                0);
    }

    private ActionResult controlMedia(JSONObject parameters) {
        String command = parameters.optString("command", "");
        if (!command.equals("PLAY") && !command.equals("PAUSE") && !command.equals("NEXT")) {
            throw new IllegalArgumentException("Commande média inconnue.");
        }
        String app = normalize(parameters.optString("app", ""));
        String preferredPackage = "";
        if (app.contains("spotify")) {
            preferredPackage = "com.spotify.music";
        } else if (app.contains("youtube")) {
            preferredPackage = "com.google.android.apps.youtube.music";
        }
        String error = MediaSessionControlService.control(this, preferredPackage, command);
        if (error != null) throw new IllegalStateException(error);
        String confirmation = command.equals("PLAY")
                ? "Lecture confirmée par le lecteur multimédia actif."
                : command.equals("PAUSE")
                        ? "Pause confirmée par le lecteur multimédia actif."
                        : "Changement de piste confirmé par le lecteur multimédia actif.";
        return completed(confirmation);
    }

    private ActionResult playMusic(JSONObject parameters, String commandId) throws Exception {
        String query = parameters.optString("query", "").trim();
        String app = normalize(parameters.optString("app", ""));
        String musicPackage = app.contains("spotify")
                ? "com.spotify.music"
                : app.contains("youtube")
                        ? "com.google.android.apps.youtube.music"
                        : api.getAndroidAppIntegration("music");
        if (musicPackage.isEmpty()) {
            for (String candidate : new String[] {
                    "com.spotify.music", "com.google.android.apps.youtube.music"}) {
                if (getPackageManager().getLaunchIntentForPackage(candidate) != null) {
                    musicPackage = candidate;
                    break;
                }
            }
        }
        if (musicPackage.isEmpty()
                || getPackageManager().getLaunchIntentForPackage(musicPackage) == null) {
            throw new IllegalArgumentException(
                    "Aucun lecteur pris en charge n’est installé ou lié dans l’onglet Applications.");
        }
        String musicAppName = musicPackage.equals("com.spotify.music")
                ? "Spotify" : "YouTube Music";
        if ("com.spotify.music".equals(musicPackage)
                && SpotifyIntegration.isConnected(this)) {
            if (MainActivity.isVisible()) {
                Intent spotify = getPackageManager().getLaunchIntentForPackage(musicPackage);
                if (spotify != null) {
                    spotify.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(spotify);
                    Thread.sleep(1_000);
                }
            }
            Exception spotifyError = null;
            long deviceDeadline = android.os.SystemClock.elapsedRealtime() + 5_000;
            do {
                try {
                    return completed(SpotifyIntegration.play(this, query));
                } catch (IllegalStateException exception) {
                    if (exception.getMessage() == null
                            || !exception.getMessage().startsWith("Aucun appareil Spotify disponible")) {
                        spotifyError = exception;
                        break;
                    }
                    spotifyError = exception;
                }
                Thread.sleep(500);
            } while (android.os.SystemClock.elapsedRealtime() < deviceDeadline);
            if (query.isEmpty()) {
                String nativeError = MediaSessionControlService.control(
                        this, musicPackage, "PLAY");
                if (nativeError == null) {
                    return completed("Lecture confirmée par la session active de Spotify.");
                }
            }
            if (spotifyError != null) throw spotifyError;
            throw new IllegalStateException("Spotify n’a pas confirmé le démarrage de la lecture.");
        }
        if (query.isEmpty()) {
            String playbackError = MediaSessionControlService.control(
                    this, musicPackage, "PLAY");
            if (playbackError == null) {
                return completed("Lecture confirmée par la session active de "
                        + musicAppName + ".");
            }
            if (playbackError.startsWith("Pour contrôler réellement")) {
                throw new SecurityException(playbackError);
            }
        }
        Intent launch;
        if (!query.isEmpty()) {
            Uri searchUri = musicPackage.equals("com.spotify.music")
                    ? Uri.parse("spotify:search:" + Uri.encode(query))
                    : Uri.parse("https://music.youtube.com/search?q=" + Uri.encode(query));
            launch = new Intent(Intent.ACTION_VIEW, searchUri)
                    .setPackage(musicPackage)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        } else {
            launch = getPackageManager().getLaunchIntentForPackage(musicPackage);
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        if (!MainActivity.isVisible()) {
            postActionNotification(
                    query.isEmpty() ? "Ouvrir " + musicAppName : "Rechercher sur " + musicAppName,
                    query.isEmpty()
                            ? "Touchez pour ouvrir " + musicAppName + "."
                            : "Touchez pour afficher la recherche : " + query,
                    launch,
                    commandId);
            return new ActionResult(
                    "requires_confirmation",
                    query.isEmpty()
                            ? "Touchez la notification pour ouvrir " + musicAppName
                                    + "; le titre n’a pas été lancé."
                            : "Touchez la notification pour afficher les résultats de recherche.");
        }
        startActivity(launch);
        if (!query.isEmpty()) {
            return new ActionResult(
                    "requires_confirmation",
                    "Les résultats Spotify sont affichés pour « " + query
                            + " ». Android ne permet pas de sélectionner automatiquement un titre; "
                            + "touchez le résultat voulu.");
        }
        String playbackError = null;
        long deadline = android.os.SystemClock.elapsedRealtime() + 5_000;
        do {
            playbackError = MediaSessionControlService.control(
                    this, musicPackage, "PLAY");
            if (playbackError == null) {
                return completed("Lecture confirmée par la session active de "
                        + musicAppName + ".");
            }
            if (playbackError.startsWith("Pour contrôler réellement")) {
                throw new SecurityException(playbackError);
            }
            Thread.sleep(250);
        } while (android.os.SystemClock.elapsedRealtime() < deadline);
        if (playbackError != null) {
            throw new IllegalStateException(
                    musicAppName + " a été ouvert, mais aucune session active n’a confirmé la lecture. "
                            + playbackError);
        }
        throw new IllegalStateException(musicAppName + " n’a pas confirmé le démarrage de la lecture.");
    }

    private ActionResult prepareCall(JSONObject parameters, String commandId) throws Exception {
        String requested = parameters.optString("contact_name", "").trim();
        if (requested.isEmpty()) throw new IllegalArgumentException("Nom du contact manquant.");
        String number = findContactNumber(requested);
        Intent dial = new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ActionResult opened = openDestination(
                dial, "Appel à " + requested, commandId);
        return new ActionResult(
                "requires_confirmation",
                opened.message + " Vérifiez le numéro et touchez Appeler pour confirmer.");
    }

    private ActionResult openChat(JSONObject parameters, String commandId) throws Exception {
        String contact = parameters.optString("contact_name", "").trim();
        if (contact.isEmpty()) throw new IllegalArgumentException("Nom du contact manquant.");
        String number = normalizeWhatsAppNumber(findContactNumber(contact));
        String packageName = "com.whatsapp";
        if (getPackageManager().getLaunchIntentForPackage(packageName) == null) {
            packageName = "com.whatsapp.w4b";
        }
        if (getPackageManager().getLaunchIntentForPackage(packageName) == null) {
            throw new IllegalArgumentException("WhatsApp n’est pas installé sur ce téléphone.");
        }
        Uri destination = new Uri.Builder()
                .scheme("https")
                .authority("wa.me")
                .appendPath(number)
                .build();
        Intent chat = new Intent(Intent.ACTION_VIEW, destination)
                .setPackage(packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (chat.resolveActivity(getPackageManager()) == null) {
            throw new IllegalArgumentException(
                    "WhatsApp ne peut pas ouvrir ce contact avec le numéro enregistré.");
        }
        return openDestination(chat, "Conversation WhatsApp avec " + contact, commandId);
    }

    private ActionResult prepareMessage(JSONObject parameters, String commandId) throws Exception {
        String contact = parameters.optString("contact_name", "").trim();
        String message = parameters.optString("message", "").trim();
        String app = parameters.optString("app", "sms").trim();
        if (contact.isEmpty() || message.isEmpty()) {
            throw new IllegalArgumentException("Le contact et le texte du message sont obligatoires.");
        }
        String number = findContactNumber(contact);
        Intent composer;
        if ("whatsapp".equals(app)) {
            String packageName = "com.whatsapp";
            if (getPackageManager().getLaunchIntentForPackage(packageName) == null) {
                packageName = "com.whatsapp.w4b";
            }
            if (getPackageManager().getLaunchIntentForPackage(packageName) == null) {
                throw new IllegalArgumentException("WhatsApp n’est pas installé sur ce téléphone.");
            }
            String digits = normalizeWhatsAppNumber(number);
            Uri uri = new Uri.Builder()
                    .scheme("https")
                    .authority("wa.me")
                    .appendPath(digits)
                    .appendQueryParameter("text", message)
                    .build();
            composer = new Intent(Intent.ACTION_VIEW, uri)
                    .setPackage(packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (composer.resolveActivity(getPackageManager()) == null) {
                throw new IllegalArgumentException(
                        "WhatsApp ne peut pas préparer ce message pour le numéro enregistré.");
            }
        } else if ("sms".equals(app)) {
            composer = new Intent(
                    Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null))
                    .putExtra("sms_body", message)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (composer.resolveActivity(getPackageManager()) == null) {
                throw new IllegalArgumentException("Aucune application SMS n’est disponible.");
            }
        } else {
            throw new IllegalArgumentException("Application de messagerie non autorisée.");
        }

        ActionResult opened = openDestination(
                composer, "Message à " + contact, commandId);
        return new ActionResult(
                "requires_confirmation",
                opened.message + " Vérifiez le texte et appuyez vous-même sur Envoyer; "
                        + "JARVIS n’a pas envoyé le message.");
    }

    private String normalizeWhatsAppNumber(String number) {
        String compactNumber = number.trim().replaceAll("[^+0-9]", "");
        String international = compactNumber;
        if (compactNumber.startsWith("00")) {
            international = "+" + compactNumber.substring(2);
        } else if (!compactNumber.startsWith("+")) {
            String country = Locale.getDefault().getCountry();
            if (country.isEmpty()) {
                throw new IllegalArgumentException(
                        "Le numéro WhatsApp doit être enregistré avec son indicatif international.");
            }
            international = PhoneNumberUtils.formatNumberToE164(number, country);
        }
        String digits = international == null ? "" : international.replaceAll("[^0-9]", "");
        if (digits.length() < 8 || digits.length() > 15) {
            throw new IllegalArgumentException(
                    "Impossible de convertir ce numéro en format international WhatsApp. "
                            + "Ajoutez l’indicatif pays au contact.");
        }
        return digits;
    }

    private ActionResult prepareEmail(JSONObject parameters, String commandId) throws Exception {
        String address = parameters.optString("email_address", "").trim();
        String subject = parameters.optString("subject", "").trim();
        String message = parameters.optString("message", "").trim();
        String app = normalize(parameters.optString("app", ""));
        if (!Patterns.EMAIL_ADDRESS.matcher(address).matches()
                        || subject.isEmpty() || message.isEmpty()) {
            throw new IllegalArgumentException(
                            "L’adresse, l’objet et le contenu du courriel sont obligatoires.");
        }
        Intent composer = new Intent(
                        Intent.ACTION_SENDTO, Uri.fromParts("mailto", address, null))
                        .putExtra(Intent.EXTRA_SUBJECT, subject)
                        .putExtra(Intent.EXTRA_TEXT, message)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (app.equals("outlook")) {
            composer.setPackage("com.microsoft.office.outlook");
        } else if (app.equals("gmail")) {
            composer.setPackage("com.google.android.gm");
        } else if (!app.isEmpty()) {
            throw new IllegalArgumentException("Application e-mail non prise en charge.");
        }
        if (composer.resolveActivity(getPackageManager()) == null) {
            throw new IllegalArgumentException(
                            "Aucune application de messagerie ne peut préparer ce courriel.");
        }
        ActionResult opened = openDestination(
                        composer, "Courriel à " + address, commandId);
        return new ActionResult(
                        "requires_confirmation",
                        opened.message + " Vérifiez le destinataire, l’objet et le texte puis envoyez-le "
                                + "vous-même; JARVIS n’a pas envoyé le courriel.");
    }

    private String findContactNumber(String requested) throws Exception {
        if (checkSelfPermission(android.Manifest.permission.READ_CONTACTS)
                != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException(
                    "Autorisez l’accès aux contacts dans JARVIS pour trouver le numéro.");
        }
        String needle = compact(requested);
        Map<String, Integer> matches = new LinkedHashMap<>();
        try (Cursor cursor = getContentResolver().query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[] {
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER
                },
                null,
                null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    String name = cursor.getString(0);
                    String number = cursor.getString(1);
                    if (number == null || name == null) continue;
                    String candidate = compact(name);
                    int score = contactMatchScore(needle, candidate);
                    if (score >= 0) matches.put(number, Math.min(
                            score, matches.getOrDefault(number, Integer.MAX_VALUE)));
                }
            }
        }
        int bestScore = matches.values().stream().mapToInt(Integer::intValue)
                .min().orElse(Integer.MAX_VALUE);
        if (bestScore == Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "Aucun numéro trouvé pour « " + requested
                            + " ». Vérifiez le nom enregistré dans vos contacts.");
        }
        List<String> bestMatches = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : matches.entrySet()) {
            if (entry.getValue() == bestScore) bestMatches.add(entry.getKey());
        }
        if (bestMatches.size() != 1) {
            throw new IllegalArgumentException(
                    "Plusieurs numéros correspondent à « " + requested
                            + " ». Précisez le contact.");
        }
        return bestMatches.get(0);
    }

    private int contactMatchScore(String needle, String candidate) {
        if (needle.isEmpty() || candidate.isEmpty()) return -1;
        if (needle.equals(candidate)) return 0;
        if (Math.min(needle.length(), candidate.length()) >= 4
                && (needle.contains(candidate) || candidate.contains(needle))) {
            return 1 + Math.abs(needle.length() - candidate.length());
        }
        int distance = editDistance(needle, candidate);
        int threshold = Math.max(1, Math.min(3, Math.max(needle.length(), candidate.length()) / 5));
        return distance <= threshold ? distance : -1;
    }

    private void postActionNotification(
            String title, String text, Intent destination, String commandId) {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException(
                    "Autorisez les notifications JARVIS pour confirmer les actions en arrière-plan.");
        }
        PendingIntent open = PendingIntent.getActivity(
                this,
                commandId.hashCode(),
                destination,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_STATUS)
                .build();
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE))
                .notify(commandId.hashCode(), notification);
    }

    private void report(String id, String status, String message) {
        try {
            api.reportAndroidCommand(
                    api.getAndroidDeviceId(),
                    id,
                    status,
                    new JSONObject().put("message", message));
        } catch (Exception ignored) {
            api.setAndroidDeviceControlStatus(
                    "Action exécutée, mais son résultat n’a pas été confirmé au serveur.");
            updateNotification("Résultat de l’action non confirmé au serveur");
            Log.e(TAG, "Failed to report Android command result", ignored);
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "Contrôle Android JARVIS", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("État du lien sécurisé entre JARVIS et ce téléphone.");
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
        }
    }

    private Notification buildNotification(String status) {
        Intent openApp = new Intent(this, MainActivity.class);
        PendingIntent content = PendingIntent.getActivity(
                this,
                1,
                openApp,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, AndroidControlService.class).setAction(ACTION_DISABLE);
        PendingIntent stopAction = PendingIntent.getService(
                this,
                2,
                stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("JARVIS — contrôle Android actif")
                .setContentText(status)
                .setContentIntent(content)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_close_clear_cancel, "Désactiver", stopAction).build())
                .build();
    }

    private void updateNotification(String status) {
        if (!running) return;
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE))
                .notify(NOTIFICATION_ID, buildNotification(status));
    }

    private String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", " ")
                .trim();
    }

    private static ActionResult completed(String message) {
        return new ActionResult("completed", message);
    }

    private static final class ActionResult {
        final String status;
        final String message;

        ActionResult(String status, String message) {
            this.status = status;
            this.message = message;
        }
    }
}
