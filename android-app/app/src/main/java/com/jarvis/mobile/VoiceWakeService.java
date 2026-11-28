package com.jarvis.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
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
import android.speech.tts.Voice;

import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class VoiceWakeService extends Service {
    static final String ACTION_LISTEN_ONCE = "com.jarvis.mobile.action.LISTEN_ONCE";
    static final String ACTION_WAKE_ALWAYS = "com.jarvis.mobile.action.WAKE_ALWAYS";
    static final String ACTION_CANCEL_CAPTURE = "com.jarvis.mobile.action.CANCEL_CAPTURE";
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
    private static final String ALERT_CHANNEL_ID = "jarvis_voice_alerts";
    private static final int NOTIFICATION_ID = 4107;
    private static final int ALERT_NOTIFICATION_ID = 4108;
    private static final Pattern WAKE_PATTERN = Pattern.compile(
            "^\\s*(?:(?:ok|okay)[\\s,.:;!?-]+)?jarvis\\b[\\s,.:;!?-]*(.*)$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern END_SESSION_PATTERN = Pattern.compile(
            "^\\s*merci(?:\\s+beaucoup)?[\\s,.:;!?-]+jarvis[\\s,.:;!?-]*$",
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
    private boolean conversationActive;
    private boolean listening;
    private boolean stopped;
    private boolean onlineFallback;
    private boolean thinkingStateSent;
    private boolean wakePromptAnnounced;
    private boolean offlineRecognitionAvailable;
    private String partialWakeText = "";
    private long wakeRetryDelay = 1200;
    private String pendingConversationId;
    private String pendingModel;
    private String notificationText = "Dites « Ok Jarvis » pour parler.";
    private final Runnable commandTimeout = () -> {
        if (!awaitingCommand || stopped) return;
        awaitingCommand = false;
        wakePromptAnnounced = false;
        partialWakeText = "";
        updateNotification("Écoute active · dites « Ok Jarvis »");
        startRecognition(300);
    };
    private final Runnable wakePromptAfterPartial = () -> {
        if (stopped || !alwaysOn || !awaitingCommand || wakePromptAnnounced
                || partialWakeText.isEmpty()) return;
        Matcher wake = WAKE_PATTERN.matcher(partialWakeText);
        if (!wake.matches() || !wake.group(1).trim().isEmpty()) return;
        wakePromptAnnounced = true;
        announceListening();
    };

    @Override
    public void onCreate() {
        super.onCreate();
        api = new JarvisApi(this);
        createNotificationChannel();
        configureTextToSpeech();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? "" : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopListeningService(true);
            return START_NOT_STICKY;
        }
        if (ACTION_CANCEL_CAPTURE.equals(action)) {
            endCurrentCapture();
            return alwaysOn ? START_STICKY : START_NOT_STICKY;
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

        onlineFallback = false;
        notificationText = alwaysOn
                ? "Écoute active · dites « Ok Jarvis »"
                : "JARVIS va vous écouter.";
        startForegroundCompat(buildNotification());
        configureSpeech();
        if (recognizer == null) {
            fail("La reconnaissance vocale est indisponible sur cet appareil.");
            stopListeningService(true);
            return START_NOT_STICKY;
        }
        startRecognition(250);
        return alwaysOn ? START_STICKY : START_NOT_STICKY;
    }

    private void configureSpeech() {
        listening = false;
        if (recognizer != null) {
            try {
                recognizer.cancel();
                recognizer.destroy();
            } catch (RuntimeException ignored) {
                // The recognizer may already have released its audio session.
            }
            recognizer = null;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return;
        offlineRecognitionAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && SpeechRecognizer.isOnDeviceRecognitionAvailable(this);
        if (!onlineFallback && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
            recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(this);
        } else {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
        }
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override
            public void onReadyForSpeech(Bundle params) {
                listening = true;
                thinkingStateSent = false;
                String state = awaitingCommand || listenOnce
                        ? "JARVIS vous écoute…"
                        : "Écoute active · dites « Ok Jarvis »";
                updateNotification(state);
                sendState(state);
                if (listenOnce) showListeningAlert();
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
                if (listenOnce || awaitingCommand) {
                    thinkingStateSent = true;
                    updateNotification("JARVIS réfléchit…");
                    sendState("JARVIS réfléchit…");
                }
            }

            @Override
            public void onError(int error) {
                listening = false;
                if (stopped) return;
                if (!onlineFallback && isNetworkError(error)) {
                    onlineFallback = true;
                    configureSpeech();
                    if (alwaysOn) {
                        updateNotification("Service vocal Android · dites « Ok Jarvis »");
                    } else {
                        updateNotification("Reconnaissance vocale Android…");
                        sendState("Reconnaissance vocale Android…");
                    }
                    startRecognition(150);
                    return;
                }
                if (listenOnce) {
                    fail(speechError(error));
                } else {
                    wakeRetryDelay = Math.min(4000,
                            wakeRetryDelay + (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
                                    ? 900 : 500));
                    startRecognition(wakeRetryDelay);
                }
            }

            @Override
            public void onResults(Bundle results) {
                listening = false;
                main.removeCallbacks(wakePromptAfterPartial);
                partialWakeText = "";
                ArrayList<String> phrases = results == null
                        ? null : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                handleTranscript(phrases == null || phrases.isEmpty() ? "" : phrases.get(0));
            }

            @Override
            public void onPartialResults(Bundle partialResults) {
                if (stopped || !alwaysOn || wakePromptAnnounced) return;
                ArrayList<String> phrases = partialResults == null
                        ? null : partialResults.getStringArrayList(
                        SpeechRecognizer.RESULTS_RECOGNITION);
                String partial = phrases == null || phrases.isEmpty()
                        ? "" : phrases.get(0).trim();
                Matcher wake = WAKE_PATTERN.matcher(partial);
                if (wake.matches()) {
                    partialWakeText = partial;
                    if (!wakePromptAnnounced) {
                        awaitingCommand = true;
                        conversationActive = true;
                        main.removeCallbacks(commandTimeout);
                        main.postDelayed(commandTimeout, 18_000);
                        if (!wake.group(1).trim().isEmpty()) {
                            wakePromptAnnounced = true;
                            announceListening();
                        } else {
                            main.removeCallbacks(wakePromptAfterPartial);
                            main.postDelayed(wakePromptAfterPartial, 250);
                        }
                    }
                } else {
                    partialWakeText = "";
                    if (!wakePromptAnnounced) {
                        awaitingCommand = false;
                        main.removeCallbacks(commandTimeout);
                        main.removeCallbacks(wakePromptAfterPartial);
                    }
                }
            }

            @Override
            public void onEvent(int eventType, Bundle params) {
            }
        });
    }

    private void configureTextToSpeech() {
        textToSpeech = new TextToSpeech(this, status -> {
            if (status != TextToSpeech.SUCCESS) return;
            Voice bestFrenchVoice = bestFrenchVoice(textToSpeech.getVoices());
            int languageStatus;
            if (bestFrenchVoice != null) {
                textToSpeech.setVoice(bestFrenchVoice);
                languageStatus = textToSpeech.setLanguage(bestFrenchVoice.getLocale());
            } else {
                languageStatus = textToSpeech.setLanguage(Locale.FRANCE);
            }
            ttsReady = languageStatus != TextToSpeech.LANG_MISSING_DATA
                    && languageStatus != TextToSpeech.LANG_NOT_SUPPORTED;
            textToSpeech.setSpeechRate(1f);
            textToSpeech.setPitch(1f);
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

    private Voice bestFrenchVoice(Set<Voice> voices) {
        if (voices == null) return null;
        Voice best = null;
        int bestScore = Integer.MIN_VALUE;
        for (Voice voice : voices) {
            Locale locale = voice.getLocale();
            if (!"fr".equals(locale.getLanguage())) continue;
            int score = voice.getQuality() * 100 - voice.getLatency() * 10;
            if ("FR".equalsIgnoreCase(locale.getCountry())) score += 1000;
            if (voice.isNetworkConnectionRequired()) score += 10;
            if (score > bestScore) {
                best = voice;
                bestScore = score;
            }
        }
        return best;
    }

    private boolean isNetworkError(int error) {
        return error == SpeechRecognizer.ERROR_NETWORK
                || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT
                || error == SpeechRecognizer.ERROR_SERVER
                || error == SpeechRecognizer.ERROR_SERVER_DISCONNECTED;
    }

    private void startRecognition(long delayMillis) {
        if (stopped || recognizer == null || listening) return;
        main.postDelayed(() -> {
            if (stopped || recognizer == null || listening) return;
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.FRANCE.toLanguageTag());
            intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,
                    !onlineFallback && offlineRecognitionAvailable);
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, alwaysOn);
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                    awaitingCommand ? 1600 : alwaysOn ? 1400 : 1600);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                    awaitingCommand ? 800 : alwaysOn ? 700 : 800);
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
        if (conversationActive && END_SESSION_PATTERN.matcher(text).matches()) {
            endConversation();
            return;
        }
        if (listenOnce) {
            if (text.isEmpty()) {
                fail("Je n’ai pas entendu de phrase. Touchez le micro pour réessayer.");
            } else {
                processCommand(text);
            }
            return;
        }
        Matcher wake = WAKE_PATTERN.matcher(text);
        if (conversationActive) {
            if (text.isEmpty()) {
                startRecognition(300);
            } else if (wake.matches()) {
                String command = wake.group(1).trim();
                if (command.isEmpty()) {
                    requestCommand();
                    startRecognition(250);
                } else {
                    processCommand(command);
                }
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
            if (wake.matches()) {
                String command = wake.group(1).trim();
                if (command.isEmpty()) {
                    requestCommand();
                    startRecognition(250);
                } else {
                    processCommand(command);
                }
                return;
            }
            awaitingCommand = false;
            main.removeCallbacks(commandTimeout);
            processCommand(text);
            return;
        }

        if (!wake.matches()) {
            startRecognition(900);
            return;
        }
        String command = wake.group(1).trim();
        if (!command.isEmpty()) {
            processCommand(command);
            return;
        }
        requestCommand();
    }

    private void requestCommand() {
        awaitingCommand = true;
        conversationActive = true;
        main.removeCallbacks(commandTimeout);
        main.postDelayed(commandTimeout, 18_000);
        announceListening();
        wakePromptAnnounced = true;
    }

    private void announceListening() {
        updateNotification("JARVIS vous écoute…");
        sendState("JARVIS vous écoute…");
        showListeningAlert();
    }

    private void processCommand(String command) {
        awaitingCommand = false;
        main.removeCallbacks(commandTimeout);
        if (command.isEmpty()) {
            if (alwaysOn) startRecognition(250);
            else stopListeningService(false);
            return;
        }
        updateNotification("JARVIS réfléchit…");
        if (!thinkingStateSent) sendState("JARVIS réfléchit…");
        thinkingStateSent = true;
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
                updateNotification("JARVIS répond à voix haute…");
                sendEvent(EVENT_RESULT, "", result, finalConversationId);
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
            sendState("Réponse terminée");
            stopListeningService(false);
        } else {
            alwaysOn = api.isWakeWordEnabled();
            listenOnce = false;
            awaitingCommand = conversationActive;
            wakePromptAnnounced = false;
            partialWakeText = "";
            thinkingStateSent = false;
            updateNotification(conversationActive
                    ? "Dialogue actif · dites votre demande"
                    : "Écoute active · dites « Ok Jarvis »");
            sendState(conversationActive ? "JARVIS vous écoute…" : "Écoute activée");
            startRecognition(450);
        }
    }

    private void endConversation() {
        conversationActive = false;
        awaitingCommand = false;
        wakePromptAnnounced = false;
        partialWakeText = "";
        main.removeCallbacks(commandTimeout);
        sendState("Dialogue terminé");
        if (api.isWakeWordEnabled()) {
            alwaysOn = true;
            listenOnce = false;
            updateNotification("Écoute active · dites « Ok Jarvis »");
            startRecognition(300);
        } else {
            stopListeningService(false);
        }
    }

    private void endCurrentCapture() {
        conversationActive = false;
        awaitingCommand = false;
        wakePromptAnnounced = false;
        partialWakeText = "";
        main.removeCallbacks(commandTimeout);
        if (api.isWakeWordEnabled()) {
            alwaysOn = true;
            listenOnce = false;
            onlineFallback = false;
            configureSpeech();
            updateNotification("Écoute active · dites « Ok Jarvis »");
            sendState("Écoute active · dites « Ok Jarvis »");
            startRecognition(300);
        } else {
            sendState("Dialogue terminé");
            stopListeningService(false);
        }
    }

    private void fail(String message) {
        sendEvent(EVENT_ERROR, "", message, "");
        if (alwaysOn && recognizer != null) {
            updateNotification("Écoute active · dites « Ok Jarvis »");
            main.postDelayed(() -> startRecognition(1600), 1600);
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
        NotificationChannel alertChannel = new NotificationChannel(
                ALERT_CHANNEL_ID, "Alertes vocales JARVIS", NotificationManager.IMPORTANCE_DEFAULT);
        alertChannel.setDescription("Son de confirmation lorsque JARVIS commence à écouter.");
        alertChannel.setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build());
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.createNotificationChannel(channel);
            manager.createNotificationChannel(alertChannel);
        }
    }

    private void showListeningAlert() {
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, ALERT_CHANNEL_ID)
                : new Notification.Builder(this);
        builder.setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("JARVIS")
                .setContentText("Je vous écoute.")
                .setCategory(Notification.CATEGORY_SERVICE)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true);
        if (Build.VERSION.SDK_INT >= 26) builder.setTimeoutAfter(3000);
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) manager.notify(ALERT_NOTIFICATION_ID, builder.build());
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
                recognizer.cancel();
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
