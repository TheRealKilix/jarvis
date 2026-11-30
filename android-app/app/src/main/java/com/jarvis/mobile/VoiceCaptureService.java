package com.jarvis.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;

public final class VoiceCaptureService extends Service {
    static final String ACTION_LISTEN_ONCE = "com.jarvis.mobile.action.LISTEN_ONCE";
    static final String ACTION_CONTINUOUS = "com.jarvis.mobile.action.CONTINUOUS_LISTEN";
    static final String ACTION_STOP = "com.jarvis.mobile.action.STOP_VOICE";
    static final String ACTION_SET_SPOKEN_TEXT = "com.jarvis.mobile.action.SET_SPOKEN_TEXT";
    static final String ACTION_SET_SPEECH_OUTPUT_ACTIVE =
            "com.jarvis.mobile.action.SET_SPEECH_OUTPUT_ACTIVE";
    static final String ACTION_VOICE_EVENT = "com.jarvis.mobile.action.VOICE_EVENT";
    static final String EXTRA_EVENT = "event";
    static final String EXTRA_TEXT = "text";
    static final String EXTRA_RESPONSE = "response";
    static final String EXTRA_SPOKEN_TEXT = "spoken_text";
    static final String EXTRA_SPEECH_OUTPUT_ACTIVE = "speech_output_active";

    static final String EVENT_STATE = "state";
    static final String EVENT_PARTIAL = "partial";
    static final String EVENT_TRANSCRIPT = "transcript";
    static final String EVENT_SPEECH_STARTED = "speech_started";
    static final String EVENT_ERROR = "error";

    private static final String CHANNEL_ID = "jarvis_voice_capture";
    private static final int NOTIFICATION_ID = 7101;
    private static final int START_TIMEOUT_MS = 30_000;
    private static final int RESULT_TIMEOUT_MS = 18_000;
    private static final int CAPTURE_TIMEOUT_MS = 60_000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private SpeechRecognizer recognizer;
    private boolean captureStarted;
    private boolean offlineRetryUsed;
    private boolean stopped;
    private boolean foregroundActive;
    private boolean continuous;
    private boolean speechOutputActive;
    private boolean speechStartEventSent;
    private int recognizerGeneration;
    private int noSpeechRetries;
    private String latestPartial = "";
    private String expectedSpokenText = "";

    private final Runnable startTimeout = () ->
            fail("La dictée Android met trop de temps à démarrer. Vérifiez le service vocal du téléphone.");
    private final Runnable resultTimeout = () ->
            finishWithoutFinalResult("La transcription a expiré.");
    private final Runnable captureTimeout = () ->
            fail("La dictée a dépassé 60 secondes. Appuie de nouveau sur le micro.");

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    private void notifySpeechStarted() {
        if (continuous && !speechStartEventSent) {
            speechStartEventSent = true;
            sendEvent(EVENT_SPEECH_STARTED, "", "");
            sendState("Je t’écoute…");
        }
    }

    private boolean resemblesCurrentSpeech(String transcript) {
        return resemblesCurrentSpeech(transcript, 1);
    }

    private boolean resemblesCurrentSpeech(String transcript, int minimumWords) {
        String expected = normalizeSpeech(expectedSpokenText);
        String observed = normalizeSpeech(transcript);
        if (expected.isEmpty() || observed.isEmpty()) return false;
        int words = observed.split("\\s+").length;
        return words >= minimumWords && expected.contains(observed);
    }

    private String normalizeSpeech(String text) {
        return java.text.Normalizer.normalize(
                        text == null ? "" : text, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .replaceAll("[^\\p{L}\\p{N}]+", " ")
                .trim()
                .toLowerCase(java.util.Locale.ROOT);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopCapture();
            return START_NOT_STICKY;
        }
        if (ACTION_SET_SPOKEN_TEXT.equals(action)) {
            expectedSpokenText = intent == null ? "" : intent.getStringExtra(EXTRA_SPOKEN_TEXT);
            return START_NOT_STICKY;
        }
        if (ACTION_SET_SPEECH_OUTPUT_ACTIVE.equals(action)) {
            setSpeechOutputActive(intent != null
                    && intent.getBooleanExtra(EXTRA_SPEECH_OUTPUT_ACTIVE, false));
            return START_NOT_STICKY;
        }
        if ((ACTION_LISTEN_ONCE.equals(action) || ACTION_CONTINUOUS.equals(action))
                && !captureStarted) {
            continuous = ACTION_CONTINUOUS.equals(action);
            captureStarted = true;
            startCapture();
        }
        return START_NOT_STICKY;
    }

    private void startCapture() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            fail("Aucun service de reconnaissance vocale Android n’est installé.");
            return;
        }
        try {
            startForegroundCompat(buildNotification("JARVIS prépare le microphone…"));
            if (!continuous) main.postDelayed(captureTimeout, CAPTURE_TIMEOUT_MS);
            startRecognizer(false);
        } catch (RuntimeException exception) {
            fail("Impossible d’activer le microphone : " + exception.getMessage());
        }
    }

    private void startRecognizer(boolean offline) {
        if (stopped || speechOutputActive) return;
        speechStartEventSent = false;
        if (Build.VERSION.SDK_INT >= 31 && offline
                && SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
            recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(this);
        } else {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
        }
        int generation = ++recognizerGeneration;
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override
            public void onReadyForSpeech(android.os.Bundle params) {
                if (!isCurrent(generation)) return;
                main.removeCallbacks(startTimeout);
                updateNotification("JARVIS vous écoute · parlez maintenant");
                sendState("Je vous écoute…");
            }

            @Override
            public void onBeginningOfSpeech() {
                if (!isCurrent(generation)) return;
                speechStartEventSent = false;
                updateNotification("JARVIS vous écoute");
            }

            @Override
            public void onRmsChanged(float rmsdB) {
            }

            @Override
            public void onBufferReceived(byte[] buffer) {
            }

            @Override
            public void onEndOfSpeech() {
                if (!isCurrent(generation)) return;
                if (!continuous) removeForegroundNotification();
                sendState("Transcription en cours…");
                main.removeCallbacks(resultTimeout);
                main.postDelayed(resultTimeout, RESULT_TIMEOUT_MS);
            }

            @Override
            public void onError(int error) {
                if (!isCurrent(generation)) return;
                if (error == SpeechRecognizer.ERROR_NO_MATCH
                        || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                    finishWithoutFinalResult(errorMessage(error));
                    return;
                }
                if (retryOffline(error)) return;
                fail(errorMessage(error));
            }

            @Override
            public void onResults(android.os.Bundle results) {
                if (!isCurrent(generation)) return;
                main.removeCallbacks(resultTimeout);
                ArrayList<String> matches = results == null ? null
                        : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                String transcript = matches == null || matches.isEmpty()
                        ? "" : matches.get(0).trim();
                if (transcript.isEmpty()) {
                    finishWithoutFinalResult("La dictée n’a pas fourni de résultat final.");
                    return;
                }
                submitTranscript(transcript);
            }

            @Override
            public void onPartialResults(android.os.Bundle partialResults) {
                if (!isCurrent(generation)) return;
                ArrayList<String> matches = partialResults == null ? null
                        : partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (matches != null && !matches.isEmpty()) {
                    latestPartial = matches.get(0).trim();
                    if (!latestPartial.isEmpty()) {
                        if (continuous && !resemblesCurrentSpeech(latestPartial, 2)) {
                            notifySpeechStarted();
                        }
                        sendEvent(EVENT_PARTIAL, latestPartial, "");
                    }
                }
            }

            @Override
            public void onEvent(int eventType, android.os.Bundle params) {
            }
        });

        Intent request = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR")
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "fr-FR")
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, offline)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        recognizer.startListening(request);
        main.removeCallbacks(startTimeout);
        main.postDelayed(startTimeout, START_TIMEOUT_MS);
    }

    private boolean retryOffline(int error) {
        if (error != SpeechRecognizer.ERROR_NETWORK
                && error != SpeechRecognizer.ERROR_NETWORK_TIMEOUT) {
            return false;
        }
        if (!latestPartial.isEmpty()) {
            submitTranscript(latestPartial);
            return true;
        }
        if (offlineRetryUsed
                || (Build.VERSION.SDK_INT >= 31
                && !SpeechRecognizer.isOnDeviceRecognitionAvailable(this))) {
            return false;
        }
        offlineRetryUsed = true;
        latestPartial = "";
        releaseRecognizer();
        startForegroundIfNeeded("JARVIS vous écoute…");
        sendState("Réseau indisponible · redis ta phrase, je t’écoute hors ligne…");
        try {
            startRecognizer(true);
            return true;
        } catch (RuntimeException exception) {
            fail("La reconnaissance hors ligne a échoué : " + exception.getMessage());
            return true;
        }
    }

    private void finishWithoutFinalResult(String reason) {
        if (stopped || speechOutputActive) return;
        if (!latestPartial.isEmpty()) {
            submitTranscript(latestPartial);
            return;
        }
        if (continuous) {
            noSpeechRetries = 0;
            restartContinuousListening();
            return;
        }
        if (noSpeechRetries < 2) {
            noSpeechRetries++;
            latestPartial = "";
            releaseRecognizer();
            startForegroundIfNeeded("JARVIS vous écoute…");
            sendState("Je reste à l’écoute · parle maintenant…");
            try {
                startRecognizer(offlineRetryUsed);
            } catch (RuntimeException exception) {
                fail("Impossible de relancer la dictée : " + exception.getMessage());
            }
            return;
        }
        fail(reason + " Aucune parole reçue après plusieurs essais.");
    }

    private void submitTranscript(String transcript) {
        if (speechOutputActive) return;
        String cleaned = transcript == null ? "" : transcript.trim();
        if (cleaned.isEmpty()) {
            fail("Aucun texte exploitable n’a été transcrit.");
            return;
        }
        if (continuous && resemblesCurrentSpeech(cleaned)) {
            restartContinuousListening();
            return;
        }
        notifySpeechStarted();
        sendEvent(EVENT_TRANSCRIPT, cleaned, "");
        if (continuous) {
            latestPartial = "";
            noSpeechRetries = 0;
            releaseRecognizer();
            startForegroundIfNeeded("Dialogue continu · JARVIS vous écoute");
            main.postDelayed(() -> {
                if (stopped) return;
                try {
                    startRecognizer(offlineRetryUsed);
                } catch (RuntimeException exception) {
                    fail("Impossible de reprendre l’écoute : " + exception.getMessage());
                }
            }, 350);
        } else {
            stopCapture();
        }
    }

    private void restartContinuousListening() {
        if (stopped || speechOutputActive) return;
        latestPartial = "";
        releaseRecognizer();
        startForegroundIfNeeded("Dialogue continu · dites votre demande");
        main.postDelayed(() -> {
            if (stopped) return;
            try {
                startRecognizer(offlineRetryUsed);
            } catch (RuntimeException exception) {
                fail("Impossible de reprendre l’écoute : " + exception.getMessage());
            }
        }, 500);
    }

    private boolean isCurrent(int generation) {
        return !stopped && generation == recognizerGeneration;
    }

    private String errorMessage(int error) {
        switch (error) {
            case SpeechRecognizer.ERROR_AUDIO:
                return "Le microphone n’a pas pu être lu. Vérifiez ses autorisations.";
            case SpeechRecognizer.ERROR_CLIENT:
                return "La reconnaissance vocale a été interrompue. Réessaie.";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                return "Autorisez le microphone dans les paramètres Android.";
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                return "Service de dictée indisponible. Vérifiez Internet ou installez un modèle vocal hors ligne.";
            case SpeechRecognizer.ERROR_NO_MATCH:
                return "Aucune parole reconnue. Réessaie en parlant plus distinctement.";
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                return "Le service de dictée est déjà utilisé. Réessaie dans un instant.";
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                return "Aucune parole détectée. Appuie sur le micro puis parle.";
            default:
                return "Erreur de reconnaissance vocale (code " + error + ").";
        }
    }

    private void fail(String message) {
        if (stopped) return;
        sendEvent(EVENT_ERROR, "", message);
        stopCapture();
    }

    private void sendState(String state) {
        sendEvent(EVENT_STATE, state, "");
    }

    private void sendEvent(String type, String text, String response) {
        Intent event = new Intent(ACTION_VOICE_EVENT);
        event.setPackage(getPackageName());
        event.putExtra(EXTRA_EVENT, type);
        event.putExtra(EXTRA_TEXT, text == null ? "" : text);
        event.putExtra(EXTRA_RESPONSE, response == null ? "" : response);
        sendBroadcast(event);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "Dictée vocale JARVIS", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Visible uniquement pendant la dictée vocale.");
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) manager.createNotificationChannel(channel);
    }

    private Notification buildNotification(String status) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent openPending = PendingIntent.getActivity(
                this, 1, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        builder.setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("JARVIS · dictée vocale")
                .setContentText(status)
                .setContentIntent(openPending)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE);
        return builder.build();
    }

    private void updateNotification(String status) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null && foregroundActive && !stopped) {
            manager.notify(NOTIFICATION_ID, buildNotification(status));
        }
    }

    private void startForegroundIfNeeded(String status) {
        if (!foregroundActive && !stopped) {
            startForegroundCompat(buildNotification(status));
        }
    }

    private void removeForegroundNotification() {
        if (!foregroundActive) return;
        stopForeground(STOP_FOREGROUND_REMOVE);
        foregroundActive = false;
    }

    private void startForegroundCompat(Notification notification) {
        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        foregroundActive = true;
    }

    private void releaseRecognizer() {
        main.removeCallbacks(startTimeout);
        main.removeCallbacks(resultTimeout);
        recognizerGeneration++;
        if (recognizer != null) {
            recognizer.cancel();
            recognizer.destroy();
            recognizer = null;
        }
    }

    private void setSpeechOutputActive(boolean active) {
        if (stopped || speechOutputActive == active) return;
        speechOutputActive = active;
        main.removeCallbacks(resumeAfterSpeech);
        if (active) {
            latestPartial = "";
            releaseRecognizer();
            updateNotification("JARVIS parle · microphone en pause");
            return;
        }
        if (!continuous || !captureStarted) return;
        main.postDelayed(resumeAfterSpeech, 700);
    }

    private final Runnable resumeAfterSpeech = () -> {
        if (stopped || speechOutputActive || !continuous || !captureStarted) return;
        try {
            startRecognizer(offlineRetryUsed);
        } catch (RuntimeException exception) {
            fail("Impossible de reprendre l’écoute : " + exception.getMessage());
        }
    };

    private void stopCapture() {
        if (stopped) return;
        stopped = true;
        main.removeCallbacks(captureTimeout);
        main.removeCallbacks(resumeAfterSpeech);
        releaseRecognizer();
        removeForegroundNotification();
        stopSelf();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        stopCapture();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        if (!stopped) {
            stopped = true;
            main.removeCallbacks(captureTimeout);
            main.removeCallbacks(resumeAfterSpeech);
            releaseRecognizer();
            removeForegroundNotification();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
