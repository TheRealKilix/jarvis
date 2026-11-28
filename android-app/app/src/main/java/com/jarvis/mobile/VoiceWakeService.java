package com.jarvis.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class VoiceWakeService extends Service {
    static final String ACTION_LISTEN_ONCE = "com.jarvis.mobile.action.LISTEN_ONCE";
    static final String ACTION_WAKE_ALWAYS = "com.jarvis.mobile.action.WAKE_ALWAYS";
    static final String ACTION_STOP = "com.jarvis.mobile.action.STOP_VOICE";
    static final String ACTION_VOICE_EVENT = "com.jarvis.mobile.action.VOICE_EVENT";
    static final String EXTRA_CONVERSATION_ID = "conversation_id";
    static final String EXTRA_MODEL = "model";
    static final String EXTRA_EVENT = "event";
    static final String EXTRA_TEXT = "text";
    static final String EXTRA_RESPONSE = "response";
    static final String EVENT_STATE = "state";
    static final String EVENT_RESULT = "result";
    static final String EVENT_ERROR = "error";

    private static final String CHANNEL_ID = "jarvis_voice_listener";
    private static final int NOTIFICATION_ID = 4107;
    private static final Pattern WAKE_PATTERN = Pattern.compile(
            "^\\s*(?:(?:ok|okay)\\s+)?jarvis\\b[\\s,.:;!?-]*(.*)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern MARKDOWN_CODE = Pattern.compile("```[\\s\\S]*?```|`[^`]*`");

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService requests = Executors.newSingleThreadExecutor();
    private JarvisApi api;
    private SpeechRecognizer recognizer;
    private TextToSpeech textToSpeech;
    private boolean ttsReady;
    private boolean alwaysOn;
    private boolean listenOnce;
    private boolean awaitingCommand;
    private boolean listening;
    private boolean stopped;
    private String pendingConversationId;
    private String pendingModel;
    private String notificationText = "Dites « Jarvis » pour parler.";

    private final Runnable commandTimeout = () -> {
        if (!awaitingCommand || stopped) return;
        awaitingCommand = false;
        updateNotification("Écoute active · dites « Jarvis »");
        startRecognition(300);
    };

    @Override
    public void onCreate() {
        super.onCreate();
        api = new JarvisApi(this);
        createNotificationChannel();
        configureSpeech();
        configureTextToSpeech();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? "" : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopListeningService(true);
            return START_NOT_STICKY;
        }
        if (ACTION_WAKE_ALWAYS.equals(action)) {
            alwaysOn = true;
            listenOnce = false;
            api.setWakeWordEnabled(true);
            pendingConversationId = valueOrEmpty(intent.getStringExtra(EXTRA_CONVERSATION_ID));
            pendingModel = valueOrEmpty(intent.getStringExtra(EXTRA_MODEL));
        } else if (ACTION_LISTEN_ONCE.equals(action)) {
            alwaysOn = false;
            listenOnce = true;
            pendingConversationId = valueOrEmpty(intent.getStringExtra(EXTRA_CONVERSATION_ID));
            pendingModel = valueOrEmpty(intent.getStringExtra(EXTRA_MODEL));
        } else if (intent == null && api.isWakeWordEnabled()) {
            alwaysOn = true;
            listenOnce = false;
        } else if (action.isEmpty()) {
            stopSelf();
            return START_NOT_STICKY;
        }

        notificationText = alwaysOn
                ? "Micro actif sur l’appareil · dites « Jarvis »"
                : "Touchez pour parler à JARVIS";
        startForegroundCompat(buildNotification());
        if (recognizer == null) {
            fail("La reconnaissance vocale est indisponible sur cet appareil.");
            stopListeningService(true);
            return START_NOT_STICKY;
        }
        startRecognition(250);
        return alwaysOn ? START_STICKY : START_NOT_STICKY;
    }

    private void configureSpeech() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) return;
            recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(this);
        } else if (!api.isWakeWordEnabled()) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
        } else {
            return;
        }
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override
            public void onReadyForSpeech(Bundle params) {
                listening = true;
                updateNotification(awaitingCommand
                        ? "Je vous écoute…"
                        : alwaysOn ? "Micro actif · dites « Jarvis »" : "Parlez maintenant…");
                sendState(awaitingCommand ? "Je vous écoute…" : "Micro ouvert…");
            }

            @Override
            public void onBeginningOfSpeech() {
            }

            @Override
            public void onRmsChanged(float rmsdB) {
            }

            @Override
            public void onBufferReceived(byte[] buffer) {
            }

            @Override
            public void onEndOfSpeech() {
                listening = false;
                updateNotification("Transcription…");
                sendState("Transcription…");
            }

            @Override
            public void onError(int error) {
                listening = false;
                if (stopped) return;
                if (listenOnce) {
                    fail(speechError(error));
                } else {
                    startRecognition(error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ? 1400 : 800);
                }
            }

            @Override
            public void onResults(Bundle results) {
                listening = false;
                ArrayList<String> phrases = results == null
                        ? null : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                handleTranscript(phrases == null || phrases.isEmpty() ? "" : phrases.get(0));
            }

            @Override
            public void onPartialResults(Bundle partialResults) {
            }

            @Override
            public void onEvent(int eventType, Bundle params) {
            }
        });
    }

    private void configureTextToSpeech() {
        textToSpeech = new TextToSpeech(this, status -> {
            if (status != TextToSpeech.SUCCESS) return;
            int languageStatus = textToSpeech.setLanguage(Locale.FRANCE);
            ttsReady = languageStatus != TextToSpeech.LANG_MISSING_DATA
                    && languageStatus != TextToSpeech.LANG_NOT_SUPPORTED;
            textToSpeech.setSpeechRate(0.96f);
            textToSpeech.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override
                public void onStart(String utteranceId) {
                }

                @Override
                public void onDone(String utteranceId) {
                    if ("jarvis-reply".equals(utteranceId)) {
                        main.post(() -> afterReply());
                    } else if ("jarvis-prompt".equals(utteranceId)) {
                        main.post(() -> startRecognition(200));
                    }
                }

                @Override
                public void onError(String utteranceId) {
                    if ("jarvis-reply".equals(utteranceId)) {
                        main.post(() -> afterReply());
                    } else if ("jarvis-prompt".equals(utteranceId)) {
                        main.post(() -> startRecognition(200));
                    }
                }
            });
        });
    }

    private void startRecognition(long delayMillis) {
        if (stopped || recognizer == null || listening) return;
        main.postDelayed(() -> {
            if (stopped || recognizer == null || listening) return;
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.FRANCE.toLanguageTag());
            intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false);
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
            if (alwaysOn || awaitingCommand) {
                intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                        awaitingCommand ? 3500 : 1400);
                intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                        awaitingCommand ? 1800 : 800);
            }
            try {
                recognizer.startListening(intent);
            } catch (RuntimeException exception) {
                if (alwaysOn) main.postDelayed(() -> startRecognition(900), 900);
                else fail("Impossible de démarrer le microphone : " + exception.getMessage());
            }
        }, delayMillis);
    }

    private void handleTranscript(String transcript) {
        if (stopped) return;
        String text = transcript == null ? "" : transcript.trim();
        if (listenOnce) {
            if (text.isEmpty()) {
                fail("Je n’ai pas entendu de phrase. Réessayez.");
            } else {
                processCommand(text);
            }
            return;
        }
        if (awaitingCommand) {
            if (text.isEmpty()) {
                startRecognition(300);
                return;
            }
            awaitingCommand = false;
            main.removeCallbacks(commandTimeout);
            processCommand(text);
            return;
        }

        Matcher wake = WAKE_PATTERN.matcher(text);
        if (!wake.matches()) {
            startRecognition(250);
            return;
        }
        String command = wake.group(1).trim();
        if (!command.isEmpty()) {
            processCommand(command);
            return;
        }
        awaitingCommand = true;
        main.removeCallbacks(commandTimeout);
        main.postDelayed(commandTimeout, 18_000);
        speak("Je vous écoute.", false);
    }

    private void processCommand(String command) {
        if (command.isEmpty()) {
            if (alwaysOn) startRecognition(250);
            else stopListeningService(false);
            return;
        }
        updateNotification("JARVIS prépare une réponse…");
        sendState("Vous : " + command);
        requests.execute(() -> {
            String error = null;
            String conversationId = api.getActiveConversationId();
            if (conversationId.isEmpty()) conversationId = pendingConversationId;
            String model = api.getSelectedModel();
            if (model.isEmpty()) model = pendingModel;
            StringBuilder answer = new StringBuilder();
            try {
                if (conversationId == null || conversationId.isEmpty()) {
                    JSONObject conversation = api.createConversation();
                    conversationId = conversation.getString("id");
                    api.setActiveConversationId(conversationId);
                }
                if (model == null || model.isEmpty()) model = api.getSelectedModel();
                api.streamMessage(conversationId, command, model, answer::append);
            } catch (Exception exception) {
                error = exception.getMessage();
            }
            String result = answer.toString().trim();
            String finalConversationId = conversationId;
            String finalError = error;
            main.post(() -> {
                if (finalError != null || result.isEmpty()) {
                    String message = finalError == null
                            ? "JARVIS n’a pas renvoyé de réponse." : finalError;
                    sendEvent(EVENT_ERROR, command, message, finalConversationId);
                    speak("Je n’ai pas pu obtenir de réponse. " + message, true);
                    return;
                }
                sendEvent(EVENT_RESULT, command, result, finalConversationId);
                speak(result, true);
            });
        });
    }

    private void speak(String text, boolean isReply) {
        if (!ttsReady || textToSpeech == null) {
            if (isReply) afterReply();
            else startRecognition(250);
            return;
        }
        String speech = cleanForSpeech(text);
        if (speech.isEmpty()) {
            if (isReply) afterReply();
            else startRecognition(250);
            return;
        }
        ArrayList<String> chunks = splitSpeech(speech);
        for (int i = 0; i < chunks.size(); i++) {
            boolean last = i == chunks.size() - 1;
            textToSpeech.speak(
                    chunks.get(i),
                    i == 0 ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD,
                    null,
                    last && isReply ? "jarvis-reply"
                            : last ? "jarvis-prompt" : "jarvis-part-" + i);
        }
    }

    private String cleanForSpeech(String value) {
        String text = MARKDOWN_CODE.matcher(value).replaceAll(" code omis ");
        text = text.replaceAll("(?m)^\\s{0,3}#{1,6}\\s*", "")
                .replaceAll("\\*\\*(.*?)\\*\\*", "$1")
                .replaceAll("__(.*?)__", "$1")
                .replaceAll("(?<!\\*)\\*(?!\\s)(.*?)(?<!\\s)\\*(?!\\*)", "$1")
                .replaceAll("(?m)^\\s*[-*+]\\s+", "")
                .replaceAll("\\[(.*?)\\]\\(https?://[^)]+\\)", "$1")
                .replaceAll("https?://\\S+", "lien web")
                .replaceAll("[`*_>#|]", " ")
                .replaceAll("\\s+", " ")
                .trim();
        return text.length() <= 8000 ? text : text.substring(0, 8000);
    }

    private ArrayList<String> splitSpeech(String text) {
        ArrayList<String> chunks = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + 3500, text.length());
            if (end < text.length()) {
                int sentence = Math.max(text.lastIndexOf(". ", end), text.lastIndexOf("? ", end));
                sentence = Math.max(sentence, text.lastIndexOf("! ", end));
                if (sentence > start + 1200) {
                    end = sentence + 1;
                } else {
                    int space = text.lastIndexOf(' ', end);
                    if (space > start) end = space;
                }
            }
            String chunk = text.substring(start, end).trim();
            if (!chunk.isEmpty()) chunks.add(chunk);
            start = end;
            while (start < text.length() && Character.isWhitespace(text.charAt(start))) start++;
        }
        return chunks;
    }

    private void afterReply() {
        if (stopped) return;
        if (listenOnce && !api.isWakeWordEnabled()) {
            stopListeningService(false);
        } else {
            alwaysOn = api.isWakeWordEnabled();
            listenOnce = false;
            awaitingCommand = false;
            updateNotification("Micro actif · dites « Jarvis »");
            sendState("Écoute activée");
            startRecognition(450);
        }
    }

    private void fail(String message) {
        sendEvent(EVENT_ERROR, "", message, "");
        if (alwaysOn && recognizer != null) {
            updateNotification("Reconnaissance vocale indisponible");
            main.postDelayed(() -> startRecognition(2000), 2000);
        } else {
            stopListeningService(false);
        }
    }

    private String speechError(int error) {
        return switch (error) {
            case SpeechRecognizer.ERROR_AUDIO -> "Erreur d’accès au microphone.";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "L’autorisation du microphone est requise.";
            case SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                    "La reconnaissance vocale hors ligne n’est pas disponible.";
            case SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                    "Aucune parole reconnue. Réessayez.";
            default -> "La reconnaissance vocale a échoué (" + error + ").";
        };
    }

    private void sendState(String message) {
        sendEvent(EVENT_STATE, "", message, "");
    }

    private void sendEvent(String type, String transcript, String response, String conversationId) {
        Intent event = new Intent(ACTION_VOICE_EVENT);
        event.setPackage(getPackageName());
        event.putExtra(EXTRA_EVENT, type);
        event.putExtra(EXTRA_TEXT, transcript == null ? "" : transcript);
        event.putExtra(EXTRA_RESPONSE, response == null ? "" : response);
        event.putExtra(EXTRA_CONVERSATION_ID, conversationId == null ? "" : conversationId);
        sendBroadcast(event);
    }

    private void updateNotification(String text) {
        notificationText = text;
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null && !stopped) manager.notify(NOTIFICATION_ID, buildNotification());
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent openPending = PendingIntent.getActivity(
                this, 1, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, VoiceWakeService.class).setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(
                this, 2, stop, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        builder.setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.voice_notification_title))
                .setContentText(notificationText)
                .setContentIntent(openPending)
                .setOngoing(alwaysOn)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .addAction(0, getString(R.string.voice_notification_stop), stopPending);
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return builder.build();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "Écoute vocale JARVIS", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Indique lorsque le microphone écoute la phrase de réveil.");
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) manager.createNotificationChannel(channel);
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
    }

    private void stopListeningService(boolean userRequested) {
        if (stopped) return;
        if (userRequested) {
            api.setWakeWordEnabled(false);
            sendState("Écoute désactivée");
        }
        stopped = true;
        main.removeCallbacksAndMessages(null);
        if (recognizer != null) {
            try {
                recognizer.cancel();
                recognizer.destroy();
            } catch (RuntimeException ignored) {
                // The recognizer may already have released its audio session.
            }
            recognizer = null;
        }
        if (textToSpeech != null) {
            textToSpeech.stop();
            textToSpeech.shutdown();
            textToSpeech = null;
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private String valueOrEmpty(String value) {
        return value == null ? "" : value;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (!alwaysOn) stopListeningService(false);
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        stopped = true;
        main.removeCallbacksAndMessages(null);
        if (recognizer != null) {
            try {
                recognizer.destroy();
            } catch (RuntimeException ignored) {
                // The speech service can already have disconnected.
            }
        }
        if (textToSpeech != null) textToSpeech.shutdown();
        requests.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
