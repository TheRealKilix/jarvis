package com.jarvis.mobile;

import android.animation.ObjectAnimator;
import android.animation.AnimatorSet;
import android.app.Dialog;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.provider.MediaStore;
import android.content.res.ColorStateList;
import android.annotation.SuppressLint;
import android.graphics.Typeface;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.Editable;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.File;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int BACKGROUND = 0xff0a0c0f;
    private static final int SURFACE = 0xff11151b;
    private static final int SURFACE_RAISED = 0xff171c24;
    private static final int BORDER = 0xff252c35;
    private static final int TEXT = 0xfff3f5f7;
    private static final int MUTED = 0xff8e99a8;
    private static final int ACCENT = 0xffb7e5ff;
    private static final int ERROR = 0xffff8c8c;
    private static final int REQUEST_VOICE_PERMISSIONS = 41;
    private static final int REQUEST_INSTALL_PERMISSION = 42;
    private static final int REQUEST_ATTACH_IMAGES = 43;
    private static final int REQUEST_ANDROID_CONTROL_NOTIFICATIONS = 44;
    private static final int REQUEST_ANDROID_CONTROL_CONTACTS = 45;
    private static final int REQUEST_ANDROID_CALENDAR = 46;
    private static final int MAX_IMAGE_BYTES = 8 * 1024 * 1024;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable clearExpectedVoiceText =
            () -> sendExpectedVoiceTextNow("");
    private final ExecutorService network = Executors.newCachedThreadPool();
    private final Runnable statsRefresh = new Runnable() {
        @Override
        public void run() {
            if (!chatOpen || destroyed) return;
            network.execute(() -> {
                try {
                    JSONObject stats = api.getStats();
                    runOnMain(() -> updateStats(stats));
                } catch (Exception exception) {
                    runOnMain(() -> {
                        setConnectionState("Serveur injoignable", false);
                        if (isAuthenticationError(exception)) {
                            api.clearSession();
                            mainHandler.removeCallbacks(statsRefresh);
                            showAuth(false, "Votre session a expiré. Reconnectez-vous.");
                        }
                    });
                }
            });
            mainHandler.postDelayed(this, 2500);
        }

    };
    private final Runnable adminMetricsRefresh = new Runnable() {
        @Override
        public void run() {
            if (!adminScreenOpen || destroyed) return;
            network.execute(() -> {
                long startedAt = SystemClock.elapsedRealtime();
                try {
                    JSONObject response = api.getAdminServerMetrics();
                    long roundTripMs = SystemClock.elapsedRealtime() - startedAt;
                    runOnMain(() -> updateAdminMetrics(response, roundTripMs));
                } catch (Exception exception) {
                    runOnMain(() -> {
                        if (adminScreenOpen && adminServerStatus != null) {
                            adminServerStatus.setText("Actualisation impossible · "
                                    + exception.getMessage());
                            adminServerStatus.setTextColor(ERROR);
                        }
                    });
                }
            });
            mainHandler.postDelayed(this, 5_000);
        }
    };

    private JarvisApi api;
    private FrameLayout root;
    private LinearLayout shell;
    private LinearLayout messages;
    private ScrollView messageScroll;
    private LinearLayout conversationList;
    private LinearLayout drawer;
    private View drawerScrim;
    private EditText composer;
    private FrameLayout sendButton;
    private TextView modelButton;
    private TextView conversationTitleView;
    private TextView connectionLabel;
    private TextView cpuValue;
    private TextView cpuDetail;
    private TextView ramValue;
    private TextView ramDetail;
    private TextView gpuValue;
    private TextView gpuDetail;
    private TextView authError;
    private TextView authSubmit;
    private EditText emailInput;
    private EditText passwordInput;
    private EditText confirmInput;
    private EditText serverInput;
    private TextView serverError;
    private ProgressBar serverProgress;
    private LinearLayout voiceStatusPanel;
    private TextView voiceStatusText;
    private ProgressBar voiceStatusProgress;
    private TextView settingsVoiceStatus;
    private TextView settingsPermissionStatus;
    private TextView androidDeviceStatus;
    private boolean androidControlPermissionPending;
    private TextView settingsVersionStatus;
    private TextView adminServerStatus;
    private TextView adminServerIdentity;
    private TextView adminCpuValue;
    private TextView adminRamValue;
    private TextView adminGpuValue;
    private TextView adminVramValue;
    private TextView adminDiskValue;
    private TextView adminTemperatureValue;
    private TextView adminUptimeValue;
    private TextView adminPingValue;
    private ServerHistoryGraph adminHistoryGraph;
    private TextView attachmentStatus;
    private LinearLayout attachmentPreviews;
    private ProgressBar attachmentProgress;
    private Dialog immersiveVoiceDialog;
    private TextView immersiveVoiceStatus;
    private TextView immersiveVoiceTranscript;
    private View immersiveVoiceOrb;
    private AnimatorSet immersiveVoiceAnimation;
    private FrameLayout customModal;
    private TextView customModalError;
    private boolean settingsOpen;
    private boolean adminScreenOpen;

    private final List<String> installedModels = new ArrayList<>();
    private final ArrayDeque<ServerSample> adminHistory = new ArrayDeque<>();
    private JSONArray conversations = new JSONArray();
    private JSONArray pendingImages = new JSONArray();
    private String currentEmail = "";
    private String currentRole = "user";
    private int currentUserId = -1;
    private String activeConversationId;
    private String activeConversationTitle = "Nouvelle conversation";
    private String selectedModel = "";
    private boolean setupRequired;
    private boolean registering;
    private boolean sending;
    private boolean chatOpen;
    private boolean destroyed;
    private boolean returnToChatAfterSetup;
    private boolean voicePermissionPending;
    private boolean receiverRegistered;
    private boolean updateCheckRunning;
    private boolean waitingForInstallPermission;
    private boolean voiceCaptureActive;
    private boolean voiceConversationActive;
    private boolean voiceSpeechSpeaking;
    private String pendingVoiceTranscript = "";
    private boolean imagePicking;
    private int pendingImageBytes;
    private boolean speakNextResponse;
    private boolean initialScreenReady;
    private AppUpdater.Update availableUpdate;
    private File pendingUpdateFile;
    private String conversationActionsId;
    private FrameLayout screenBeforeUpdate;
    private TextToSpeech responseTts;
    private boolean responseTtsReady;
    private boolean responseTtsInitialized;
    private final ArrayDeque<String> pendingSpeechSegments = new ArrayDeque<>();
    private final StringBuilder expectedVoiceSpeech = new StringBuilder();
    private VoiceSpeechChunker voiceSpeechChunker;
    private boolean voiceSpeechStreamComplete;
    private boolean voiceSpeechActive;
    private boolean voiceSpeechUnavailableReported;
    private boolean lastVoiceUtteranceDone;
    private int voiceUtteranceSequence;
    private String lastVoiceUtteranceId;
    private final BroadcastReceiver voiceReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String type = intent.getStringExtra(VoiceCaptureService.EXTRA_EVENT);
            String text = intent.getStringExtra(VoiceCaptureService.EXTRA_TEXT);
            String response = intent.getStringExtra(VoiceCaptureService.EXTRA_RESPONSE);
            if (VoiceCaptureService.EVENT_STATE.equals(type)) {
                if (text != null && !text.isEmpty()
                        && !sending && !voiceSpeechActive && !voiceSpeechSpeaking) {
                    showVoiceStatus(text, !text.toLowerCase(Locale.ROOT).contains("erreur"));
                }
            } else if (VoiceCaptureService.EVENT_PARTIAL.equals(type)) {
                if (text != null && !text.isEmpty()
                        && !sending && !voiceSpeechActive && !voiceSpeechSpeaking) {
                    updateImmersiveVoiceTranscript(text);
                    showVoiceStatus("Reconnu : " + text, true);
                }
            } else if (VoiceCaptureService.EVENT_SPEECH_STARTED.equals(type)) {
                if (voiceConversationActive && voiceSpeechSpeaking) {
                    voiceSpeechSpeaking = false;
                    if (responseTts != null) responseTts.stop();
                    voiceSpeechActive = false;
                    voiceSpeechChunker = null;
                    pendingSpeechSegments.clear();
                    expectedVoiceSpeech.setLength(0);
                    showVoiceStatus("Je t’écoute…", true);
                }
            } else if (VoiceCaptureService.EVENT_TRANSCRIPT.equals(type)) {
                if (text == null || text.trim().isEmpty()) {
                    if (!voiceConversationActive) {
                        voiceCaptureActive = false;
                        showVoiceStatus("Aucun texte reconnu. Réessaie en parlant plus près du micro.",
                                false);
                    }
                } else if (composer == null) {
                    showVoiceStatus("Texte reconnu, mais un autre message est déjà en cours.",
                            false);
                } else {
                    updateImmersiveVoiceTranscript(text);
                    if (sending) {
                        pendingVoiceTranscript = text;
                        if (responseTts != null && voiceSpeechSpeaking) responseTts.stop();
                        voiceSpeechSpeaking = false;
                        voiceSpeechActive = false;
                        voiceSpeechChunker = null;
                        pendingSpeechSegments.clear();
                        expectedVoiceSpeech.setLength(0);
                        clearExpectedVoiceTextNow();
                        showVoiceStatus("Demande reçue · je termine l’échange…", true);
                    } else {
                        sendVoiceTranscript(text);
                    }
                }
            } else if (VoiceCaptureService.EVENT_ERROR.equals(type)) {
                voiceCaptureActive = false;
                voiceConversationActive = false;
                voiceSpeechSpeaking = false;
                speakNextResponse = false;
                showVoiceStatus(response == null
                        ? "La reconnaissance vocale a échoué." : response, false);
            }
        }
    };

    static boolean isVisible() {
        return activityVisible;
    }

    private static volatile boolean activityVisible;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(BACKGROUND);
        getWindow().setNavigationBarColor(BACKGROUND);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        api = new JarvisApi(this);
        stopService(new Intent(this, VoiceCaptureService.class));
        initResponseSpeech();
        registerVoiceReceiver();
        checkForUpdate(false);
        if (api.isServerConfirmed()) {
            showSplash("Connexion sécurisée à JARVIS…");
            verifySavedServer();
        } else {
            showServerSetup("");
            completeInitialNavigation();
        }
    }

    private void finishSpotifyAuthorization(Uri callback) {
        network.execute(() -> {
            try {
                String result = SpotifyIntegration.completeAuthorization(this, callback);
                runOnMain(() -> {
                    showToast(result);
                    if (settingsOpen) buildSettingsScreen();
                });
            } catch (Exception exception) {
                runOnMain(() -> showToast("Connexion Spotify impossible : "
                        + exception.getMessage()));
            }
        });
    }

    private void verifySavedServer() {
        network.execute(() -> {
            try {
                api.getHealth();
                JSONObject session = api.getMe();
                runOnMain(() -> {
                    if (session.optBoolean("authenticated")) {
                        startChat(
                                session.optString("email"),
                                session.optString("role", "user"),
                                session.optInt("id", -1));
                    } else {
                        setupRequired = session.optBoolean("setup_required");
                        showAuth(setupRequired, "");
                    }
                    completeInitialNavigation();
                });
            } catch (Exception exception) {
                runOnMain(() -> {
                    showServerSetup(
                            "JARVIS est inaccessible. Vérifiez le tunnel ou remplacez l’adresse Cloudflare.");
                    completeInitialNavigation();
                });
            }
        });
    }

    private void completeInitialNavigation() {
        initialScreenReady = true;
        if (availableUpdate != null && screenBeforeUpdate == null) {
            showUpdatePrompt(availableUpdate);
        }
    }

    private void showSplash(String message) {
        chatOpen = false;
        root = new FrameLayout(this);
        root.setBackgroundColor(BACKGROUND);
        LinearLayout center = vertical();
        center.setGravity(Gravity.CENTER);
        ImageView logo = logo(82);
        center.addView(logo, centered(82, 82));
        TextView title = label("JARVIS", 22, TEXT, Typeface.BOLD);
        title.setLetterSpacing(0.18f);
        LinearLayout.LayoutParams titleParams = centered(-2, -2);
        titleParams.topMargin = dp(18);
        center.addView(title, titleParams);
        ProgressBar progress = new ProgressBar(this);
        progress.setIndeterminateTintList(ColorStateList.valueOf(ACCENT));
        LinearLayout.LayoutParams progressParams = centered(dp(32), dp(32));
        progressParams.topMargin = dp(25);
        center.addView(progress, progressParams);
        TextView status = label(message, 13, MUTED, Typeface.NORMAL);
        LinearLayout.LayoutParams statusParams = centered(-2, -2);
        statusParams.topMargin = dp(12);
        center.addView(status, statusParams);
        root.addView(center, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
    }

    private void showServerSetup(String error) {
        returnToChatAfterSetup = chatOpen || settingsOpen;
        settingsOpen = false;
        chatOpen = false;
        root = new FrameLayout(this);
        root.setBackgroundColor(BACKGROUND);

        LinearLayout page = vertical();
        page.addView(brandBar(returnToChatAfterSetup ? "close" : null,
                returnToChatAfterSetup ? this::returnToChat : null));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout content = vertical();
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        content.setPadding(dp(24), dp(24), dp(24), dp(36));

        ImageView logo = logo(74);
        content.addView(logo, centered(74, 74));
        TextView title = label("Connectez JARVIS", 28, TEXT, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleParams = centered(-1, -2);
        titleParams.topMargin = dp(19);
        content.addView(title, titleParams);
        TextView intro = label(
                "L’interface et les réponses restent sur votre téléphone. L’app communique directement avec votre serveur JARVIS.",
                14, MUTED, Typeface.NORMAL);
        intro.setGravity(Gravity.CENTER);
        intro.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams introParams = centered(-1, -2);
        introParams.topMargin = dp(10);
        content.addView(intro, introParams);

        LinearLayout card = vertical();
        card.setPadding(dp(17), dp(17), dp(17), dp(17));
        card.setBackground(roundRect(SURFACE, BORDER, 18));
        LinearLayout.LayoutParams cardParams = centered(-1, -2);
        cardParams.topMargin = dp(28);
        content.addView(card, cardParams);

        TextView serverLabel = label("ADRESSE HTTPS DE JARVIS", 11, MUTED, Typeface.BOLD);
        serverLabel.setLetterSpacing(0.08f);
        card.addView(serverLabel);
        serverInput = editField("https://…trycloudflare.com", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI);
        serverInput.setSingleLine(true);
        serverInput.setText(api.getServerUrl());
        LinearLayout.LayoutParams urlParams = fullWidth();
        urlParams.topMargin = dp(9);
        card.addView(serverInput, urlParams);

        TextView help = label(
                "Collez l’adresse affichée par start.bat. Pour Tailscale, utilisez l’URL HTTPS de Serve.",
                12, MUTED, Typeface.NORMAL);
        help.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams helpParams = fullWidth();
        helpParams.topMargin = dp(10);
        card.addView(help, helpParams);

        serverError = label(error, 13, ERROR, Typeface.NORMAL);
        serverError.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams errorParams = fullWidth();
        errorParams.topMargin = dp(12);
        serverError.setVisibility(error.isEmpty() ? View.GONE : View.VISIBLE);
        card.addView(serverError, errorParams);

        serverProgress = new ProgressBar(this);
        serverProgress.setIndeterminateTintList(ColorStateList.valueOf(ACCENT));
        LinearLayout.LayoutParams spinnerParams = centered(dp(28), dp(28));
        spinnerParams.topMargin = dp(14);
        serverProgress.setVisibility(View.GONE);
        card.addView(serverProgress, spinnerParams);

        TextView connect = primaryButton("Se connecter au serveur");
        LinearLayout.LayoutParams connectParams = fullWidth();
        connectParams.topMargin = dp(18);
        card.addView(connect, connectParams);
        connect.setOnClickListener(view -> connectToServer());

        TextView privacy = label(
                "Connexion chiffrée HTTPS · aucune commande n’est exécutée depuis l’app",
                11, MUTED, Typeface.NORMAL);
        privacy.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams privacyParams = centered(-1, -2);
        privacyParams.topMargin = dp(20);
        content.addView(privacy, privacyParams);

        scroll.addView(content);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(page, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
    }

    private void connectToServer() {
        final String normalized;
        try {
            normalized = JarvisApi.normalizeServerUrl(serverInput.getText().toString());
        } catch (IllegalArgumentException exception) {
            if (serverError != null) {
                serverError.setText(exception.getMessage());
                serverError.setVisibility(View.VISIBLE);
            }
            return;
        }
        api.setServerUrl(normalized);
        serverInput.setEnabled(false);
        serverProgress.setVisibility(View.VISIBLE);
        serverError.setVisibility(View.GONE);
        network.execute(() -> {
            try {
                JSONObject health = api.getHealth();
                api.setServerConfirmed();
                JSONObject session = api.getMe();
                runOnMain(() -> {
                    if (session.optBoolean("authenticated")) {
                        startChat(
                                session.optString("email"),
                                session.optString("role", "user"),
                                session.optInt("id", -1));
                    } else {
                        setupRequired = session.optBoolean("setup_required");
                        String note = health.optBoolean("available", true)
                                ? "" : "Serveur trouvé, mais Ollama ne répond pas encore.";
                        showAuth(setupRequired, note);
                    }
                });
            } catch (Exception exception) {
                runOnMain(() -> {
                    if (serverError != null) {
                        serverError.setText("Connexion impossible : " + exception.getMessage()
                                + "\nVérifiez que le PC et le tunnel sont actifs.");
                        serverError.setVisibility(View.VISIBLE);
                    }
                    if (serverInput != null) serverInput.setEnabled(true);
                    if (serverProgress != null) serverProgress.setVisibility(View.GONE);
                });
            }
        });
    }

    private void showAuth(boolean createAccount, String message) {
        chatOpen = false;
        registering = createAccount;
        root = new FrameLayout(this);
        root.setBackgroundColor(BACKGROUND);
        LinearLayout page = vertical();

        page.addView(brandBar("settings", view -> showServerSetup("")));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout center = vertical();
        center.setGravity(Gravity.CENTER_HORIZONTAL);
        center.setPadding(dp(27), dp(20), dp(27), dp(30));

        ImageView logo = logo(72);
        center.addView(logo, centered(72, 72));
        TextView title = label(registering ? "Votre assistant, JARVIS" : "Bon retour", 27,
                TEXT, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleParams = centered(-1, -2);
        titleParams.topMargin = dp(17);
        center.addView(title, titleParams);
        TextView subtitle = label(registering
                        ? "Créez le compte privé qui protège vos conversations."
                        : "Connectez-vous pour retrouver vos conversations.",
                14, MUTED, Typeface.NORMAL);
        subtitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subtitleParams = centered(-1, -2);
        subtitleParams.topMargin = dp(8);
        center.addView(subtitle, subtitleParams);

        LinearLayout form = vertical();
        form.setPadding(dp(18), dp(18), dp(18), dp(18));
        form.setBackground(roundRect(SURFACE, BORDER, 18));
        LinearLayout.LayoutParams formParams = centered(-1, -2);
        formParams.topMargin = dp(27);
        center.addView(form, formParams);

        addFieldLabel(form, "ADRESSE E-MAIL");
        emailInput = editField("vous@exemple.com",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        emailInput.setSingleLine(true);
        LinearLayout.LayoutParams emailParams = fullWidth();
        emailParams.topMargin = dp(8);
        form.addView(emailInput, emailParams);

        addFieldLabel(form, "MOT DE PASSE");
        passwordInput = editField("Votre mot de passe",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        passwordInput.setSingleLine(true);
        LinearLayout.LayoutParams passwordParams = fullWidth();
        passwordParams.topMargin = dp(8);
        form.addView(passwordInput, passwordParams);

        confirmInput = editField("Confirmer le mot de passe",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        confirmInput.setSingleLine(true);
        LinearLayout.LayoutParams confirmParams = fullWidth();
        confirmParams.topMargin = dp(10);
        if (registering) {
            addFieldLabel(form, "CONFIRMER LE MOT DE PASSE");
            form.addView(confirmInput, confirmParams);
        }

        authError = label(message, 13, ERROR, Typeface.NORMAL);
        authError.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams errorParams = fullWidth();
        errorParams.topMargin = dp(13);
        authError.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
        form.addView(authError, errorParams);

        authSubmit = primaryButton(registering ? "Créer mon compte" : "Se connecter");
        LinearLayout.LayoutParams submitParams = fullWidth();
        submitParams.topMargin = dp(17);
        form.addView(authSubmit, submitParams);
        authSubmit.setOnClickListener(view -> submitAuth());

        TextView toggle = textButton(registering
                ? (setupRequired ? "J’ai déjà un compte" : "J’ai déjà un compte")
                : (setupRequired ? "Créer le premier compte" : "Créer un compte"));
        LinearLayout.LayoutParams toggleParams = centered(-1, dp(46));
        toggleParams.topMargin = dp(6);
        center.addView(toggle, toggleParams);
        toggle.setOnClickListener(view -> showAuth(!registering, ""));

        TextView footer = label("SESSION CHIFFRÉE  ·  MODÈLES OLLAMA DU PC", 10,
                MUTED, Typeface.BOLD);
        footer.setGravity(Gravity.CENTER);
        footer.setLetterSpacing(0.06f);
        LinearLayout.LayoutParams footerParams = centered(-1, -2);
        footerParams.topMargin = dp(23);
        center.addView(footer, footerParams);

        scroll.addView(center);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(page, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
    }

    private void submitAuth() {
        String email = emailInput.getText().toString().trim();
        String password = passwordInput.getText().toString();
        String confirmation = confirmInput.getText().toString();
        if (email.isEmpty() || password.isEmpty()) {
            authError.setText("Saisissez votre e-mail et votre mot de passe.");
            authError.setVisibility(View.VISIBLE);
            return;
        }
        authSubmit.setEnabled(false);
        authSubmit.setText(registering ? "Création…" : "Connexion…");
        network.execute(() -> {
            try {
                if (registering) {
                    api.register(email, password, confirmation);
                    runOnMain(() -> {
                        setupRequired = false;
                        showAuth(false, "Compte créé. Connectez-vous avec vos identifiants.");
                        emailInput.setText(email);
                    });
                    return;
                }
                JSONObject result = api.login(email, password);
                JSONObject session = api.getMe();
                if (!session.optBoolean("authenticated")) {
                    api.clearSession();
                    throw new IOException("Session non conservée. Vérifiez l’adresse HTTPS du serveur.");
                }
                String account = session.optString("email", result.optString("email", email));
                String role = session.optString("role", "user");
                int userId = session.optInt("id", -1);
                runOnMain(() -> startChat(account, role, userId));
            } catch (Exception exception) {
                runOnMain(() -> {
                    if (authError != null) {
                        authError.setText(exception.getMessage());
                        authError.setVisibility(View.VISIBLE);
                    }
                    if (authSubmit != null) {
                        authSubmit.setEnabled(true);
                        authSubmit.setText(registering ? "Créer mon compte" : "Se connecter");
                    }
                });
            }
        });
    }

    private void startChat(String email, String role, int userId) {
        currentEmail = email;
        currentRole = role;
        currentUserId = userId;
        activeConversationId = null;
        activeConversationTitle = "Nouvelle conversation";
        chatOpen = true;
        ensureAndroidControlStarted();
        buildChatScreen();
        setConnectionState("Chargement de vos conversations…", true);
        network.execute(() -> {
            try {
                JSONObject modelsResponse = api.getModels();
                JSONObject settings = api.getSettings();
                JSONArray list = api.getConversations();
                JSONObject active = list != null && list.length() > 0
                        ? api.getConversation(list.getJSONObject(0).optString("id")) : null;
                runOnMain(() -> {
                    installedModels.clear();
                    JSONArray modelArray = modelsResponse.optJSONArray("models");
                    if (modelArray != null) {
                        for (int i = 0; i < modelArray.length(); i++) {
                            installedModels.add(modelArray.optString(i));
                        }
                    }
                    selectedModel = settings.optString("model",
                            modelsResponse.optString("current"));
                    api.setSelectedModel(selectedModel);
                    updateModelButton();
                    conversations = list == null ? new JSONArray() : list;
                    if (active != null) displayConversation(active);
                    else {
                        activeConversationId = null;
                        api.setActiveConversationId("");
                        showEmptyState();
                    }
                    renderConversationList();
                    setConnectionState("Connecté", true);
                    startStats();
                });
            } catch (Exception exception) {
                runOnMain(() -> {
                    setConnectionState("Connexion interrompue", false);
                    showToast(exception.getMessage());
                    if (isAuthenticationError(exception)) {
                        api.clearSession();
                        showAuth(false, "Votre session a expiré. Reconnectez-vous.");
                    }
                });
            }
        });
    }

    private void ensureAndroidControlStarted() {
        if (!api.isAndroidDeviceControlEnabled()) return;
        Intent start = new Intent(this, AndroidControlService.class)
                .setAction(AndroidControlService.ACTION_ENABLE);
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(start);
            else startService(start);
            api.setAndroidDeviceControlEnabled(true);
        } catch (RuntimeException exception) {
            api.setAndroidDeviceControlEnabled(false);
            showToast("Contrôle Android indisponible : " + exception.getMessage());
        }
    }

    private void buildChatScreen() {
        settingsOpen = false;
        root = new FrameLayout(this);
        root.setBackgroundColor(BACKGROUND);
        shell = vertical();

        LinearLayout toolbar = horizontal();
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(9), 0, dp(12), 0);
        addIcon(toolbar, "menu", "Ouvrir les conversations", 44,
                view -> openDrawer());
        ImageView smallLogo = logo(31);
        LinearLayout.LayoutParams logoParams = new LinearLayout.LayoutParams(dp(31), dp(31));
        logoParams.leftMargin = dp(5);
        toolbar.addView(smallLogo, logoParams);

        LinearLayout titleBox = vertical();
        titleBox.setPadding(dp(9), 0, 0, 0);
        TextView title = label(activeConversationId == null ? "JARVIS" : activeConversationTitle,
                14, TEXT, Typeface.BOLD);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        conversationTitleView = title;
        title.setLetterSpacing(0.12f);
        titleBox.addView(title);
        connectionLabel = label("Connexion…", 10, MUTED, Typeface.NORMAL);
        LinearLayout.LayoutParams connectionParams = fullWidth();
        connectionParams.topMargin = dp(2);
        titleBox.addView(connectionLabel, connectionParams);
        toolbar.addView(titleBox, new LinearLayout.LayoutParams(0, -2, 1));
        addIcon(toolbar, "plus", "Nouvelle conversation", 42, view -> createConversation());
        addIcon(toolbar, "settings", "Paramètres", 44, view -> showSettings());
        shell.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(58)));

        HorizontalScrollView statsScroll = new HorizontalScrollView(this);
        statsScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout statsRow = horizontal();
        statsRow.setPadding(dp(14), dp(2), dp(14), dp(11));
        MetricCard cpu = metricCard("CPU", "—", "Utilisation");
        MetricCard ram = metricCard("RAM", "—", "Mémoire");
        MetricCard gpu = metricCard("GPU", "—", "Graphiques");
        cpuValue = cpu.value;
        cpuDetail = cpu.detail;
        ramValue = ram.value;
        ramDetail = ram.detail;
        gpuValue = gpu.value;
        gpuDetail = gpu.detail;
        statsRow.addView(cpu.card);
        statsRow.addView(ram.card);
        statsRow.addView(gpu.card);
        statsScroll.addView(statsRow);
        shell.addView(statsScroll, new LinearLayout.LayoutParams(-1, dp(76)));
        addDivider(shell);

        messageScroll = new ScrollView(this);
        messageScroll.setFillViewport(true);
        messageScroll.setClipToPadding(false);
        messages = vertical();
        messages.setPadding(dp(17), dp(16), dp(17), dp(25));
        messageScroll.addView(messages, new ScrollView.LayoutParams(-1, -2));
        shell.addView(messageScroll, new LinearLayout.LayoutParams(-1, 0, 1));

        shell.addView(buildComposer(), new LinearLayout.LayoutParams(-1, -2));
        root.addView(shell, new FrameLayout.LayoutParams(-1, -1));
        buildDrawer();
        setContentView(root);
        showEmptyState();
    }

    private View buildComposer() {
        LinearLayout dock = vertical();
        dock.setPadding(dp(13), dp(9), dp(13), dp(13));
        dock.setBackgroundColor(BACKGROUND);

        attachmentStatus = label("", 12, ACCENT, Typeface.NORMAL);
        attachmentStatus.setPadding(dp(8), dp(4), dp(8), dp(8));
        attachmentStatus.setVisibility(View.GONE);
        attachmentStatus.setContentDescription("Retirer les images jointes");
        attachmentStatus.setOnClickListener(view -> clearPendingImages());
        dock.addView(attachmentStatus, fullWidth());
        attachmentPreviews = horizontal();
        attachmentPreviews.setGravity(Gravity.CENTER_VERTICAL);
        attachmentPreviews.setVisibility(View.GONE);
        HorizontalScrollView attachmentScroll = new HorizontalScrollView(this);
        attachmentScroll.setHorizontalScrollBarEnabled(false);
        attachmentScroll.setVerticalScrollBarEnabled(false);
        attachmentScroll.addView(attachmentPreviews,
                new HorizontalScrollView.LayoutParams(-2, dp(64)));
        dock.addView(attachmentScroll, fullWidth());
        attachmentProgress = new ProgressBar(this);
        attachmentProgress.setIndeterminate(true);
        attachmentProgress.setIndeterminateTintList(ColorStateList.valueOf(ACCENT));
        attachmentProgress.setVisibility(View.GONE);
        LinearLayout.LayoutParams attachmentProgressParams = new LinearLayout.LayoutParams(
                dp(20), dp(20));
        attachmentProgressParams.leftMargin = dp(8);
        attachmentProgressParams.bottomMargin = dp(6);
        dock.addView(attachmentProgress, attachmentProgressParams);
        updateAttachmentStatus();

        voiceStatusPanel = horizontal();
        voiceStatusPanel.setGravity(Gravity.CENTER_VERTICAL);
        voiceStatusPanel.setPadding(dp(13), dp(10), dp(8), dp(10));
        voiceStatusPanel.setBackground(roundRect(SURFACE, BORDER, 14));
        voiceStatusProgress = new ProgressBar(this);
        voiceStatusProgress.setIndeterminate(true);
        voiceStatusProgress.setIndeterminateTintList(ColorStateList.valueOf(ACCENT));
        voiceStatusPanel.addView(voiceStatusProgress,
                new LinearLayout.LayoutParams(dp(18), dp(18)));
        voiceStatusText = label("JARVIS vous écoute…", 13, ACCENT, Typeface.BOLD);
        voiceStatusText.setMaxLines(2);
        voiceStatusText.setPadding(dp(9), 0, dp(6), 0);
        voiceStatusPanel.addView(voiceStatusText, new LinearLayout.LayoutParams(0, -2, 1));
        TextView stopVoice = textButton("Arrêter");
        stopVoice.setTextColor(MUTED);
        voiceStatusPanel.addView(stopVoice, new LinearLayout.LayoutParams(-2, dp(36)));
        stopVoice.setOnClickListener(view -> stopVoiceInteraction());
        LinearLayout.LayoutParams voiceStatusParams = fullWidth();
        voiceStatusParams.bottomMargin = dp(8);
        voiceStatusPanel.setVisibility(View.GONE);
        dock.addView(voiceStatusPanel, voiceStatusParams);

        modelButton = textButton("Choisir un modèle  ⌄");
        modelButton.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        modelButton.setPadding(dp(12), 0, dp(12), 0);
        modelButton.setBackground(roundRect(SURFACE_RAISED, BORDER, 15));
        modelButton.setTextSize(12);
        modelButton.setTextColor(0xffcbd3de);
        modelButton.setSingleLine(true);
        modelButton.setEllipsize(android.text.TextUtils.TruncateAt.END);
        modelButton.setMaxWidth(getResources().getDisplayMetrics().widthPixels - dp(34));
        modelButton.setOnClickListener(view -> showModelPicker());
        LinearLayout.LayoutParams modelParams = new LinearLayout.LayoutParams(-2, dp(34));
        modelParams.bottomMargin = dp(8);
        dock.addView(modelButton, modelParams);

        LinearLayout card = vertical();
        card.setPadding(dp(12), dp(8), dp(8), dp(8));
        card.setBackground(roundRect(SURFACE_RAISED, BORDER, 20));
        LinearLayout row = horizontal();
        row.setGravity(Gravity.BOTTOM);

        composer = new EditText(this);
        composer.setTextColor(TEXT);
        composer.setHintTextColor(0xff7c8795);
        composer.setHint("Écrivez à JARVIS…");
        composer.setTextSize(15);
        composer.setGravity(Gravity.TOP | Gravity.START);
        composer.setPadding(dp(3), dp(10), dp(7), dp(9));
        composer.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        composer.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        composer.setMinHeight(dp(43));
        composer.setMaxLines(5);
        composer.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        composer.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND) {
                sendMessage();
                return true;
            }
            return false;
        });
        composer.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence value, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence value, int start, int before, int count) {
                if (sendButton != null && !sending) {
                    sendButton.setAlpha(value.toString().trim().isEmpty() ? 0.55f : 1f);
                }
            }

            @Override
            public void afterTextChanged(Editable value) {
            }
        });
        row.addView(composer, new LinearLayout.LayoutParams(0, -2, 1));

        addIcon(row, "image", "Joindre une image", 42, view -> {
            if (sending) {
                showToast("Attendez la fin de la réponse avant de joindre une image.");
            } else {
                chooseImages();
            }
        });
        addIcon(row, "mic", "Mode vocal", 42, view -> startVoiceCapture());
        sendButton = primaryIconButton("send", 46);
        sendButton.setContentDescription("Envoyer le message");
        sendButton.setOnClickListener(view -> sendMessage());
        LinearLayout.LayoutParams sendParams = new LinearLayout.LayoutParams(dp(46), dp(46));
        sendParams.leftMargin = dp(6);
        row.addView(sendButton, sendParams);
        card.addView(row);
        dock.addView(card, fullWidth());
        return dock;
    }

    private void buildDrawer() {
        drawerScrim = new View(this);
        drawerScrim.setBackgroundColor(0xb9000000);
        drawerScrim.setVisibility(View.GONE);
        drawerScrim.setOnClickListener(view -> closeDrawer());
        root.addView(drawerScrim, new FrameLayout.LayoutParams(-1, -1));

        int drawerWidth = Math.min(dp(330), getResources().getDisplayMetrics().widthPixels - dp(54));
        drawer = vertical();
        drawer.setBackground(roundRect(SURFACE, BORDER, 0));
        drawer.setElevation(dp(18));
        drawer.setPadding(dp(15), dp(14), dp(12), dp(12));
        drawer.setTranslationX(-drawerWidth);
        drawer.setVisibility(View.GONE);

        LinearLayout drawerHeader = horizontal();
        drawerHeader.setGravity(Gravity.CENTER_VERTICAL);
        ImageView mark = logo(32);
        drawerHeader.addView(mark, new LinearLayout.LayoutParams(dp(32), dp(32)));
        TextView name = label("JARVIS", 13, TEXT, Typeface.BOLD);
        name.setLetterSpacing(0.12f);
        LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(0, -2, 1);
        nameParams.leftMargin = dp(8);
        drawerHeader.addView(name, nameParams);
        addIcon(drawerHeader, "close", "Fermer le menu", 38, view -> closeDrawer());
        drawer.addView(drawerHeader, new LinearLayout.LayoutParams(-1, dp(43)));

        TextView newChat = drawerAction("Nouvelle conversation");
        LinearLayout.LayoutParams newParams = new LinearLayout.LayoutParams(-1, dp(47));
        newParams.topMargin = dp(18);
        drawer.addView(newChat, newParams);
        newChat.setOnClickListener(view -> createConversation());

        TextView section = label("RÉCENT", 10, MUTED, Typeface.BOLD);
        section.setLetterSpacing(0.12f);
        LinearLayout.LayoutParams sectionParams = fullWidth();
        sectionParams.topMargin = dp(25);
        sectionParams.bottomMargin = dp(8);
        drawer.addView(section, sectionParams);

        ScrollView listScroll = new ScrollView(this);
        listScroll.setFillViewport(false);
        conversationList = vertical();
        listScroll.addView(conversationList);
        drawer.addView(listScroll, new LinearLayout.LayoutParams(-1, 0, 1));

        if ("admin".equals(currentRole)) {
            TextView administration = drawerAction("Administration");
            LinearLayout.LayoutParams adminParams = new LinearLayout.LayoutParams(-1, dp(44));
            adminParams.topMargin = dp(8);
            drawer.addView(administration, adminParams);
            administration.setOnClickListener(view -> {
                closeDrawer();
                showAdminScreen();
            });
        }

        addDivider(drawer);
        LinearLayout account = horizontal();
        account.setGravity(Gravity.CENTER_VERTICAL);
        account.setPadding(dp(4), dp(10), dp(2), dp(2));
        TextView accountName = label(currentEmail, 12, MUTED, Typeface.NORMAL);
        accountName.setSingleLine(true);
        accountName.setEllipsize(android.text.TextUtils.TruncateAt.END);
        account.addView(accountName, new LinearLayout.LayoutParams(0, -2, 1));
        TextView logout = textButton("Quitter");
        logout.setTextColor(0xffd5dbe3);
        account.addView(logout, new LinearLayout.LayoutParams(-2, dp(40)));
        logout.setOnClickListener(view -> logout());
        drawer.addView(account);

        FrameLayout.LayoutParams drawerParams = new FrameLayout.LayoutParams(
                drawerWidth, -1, Gravity.START | Gravity.TOP);
        root.addView(drawer, drawerParams);
        renderConversationList();
    }

    private void showEmptyState() {
        messages.removeAllViews();
        LinearLayout empty = vertical();
        empty.setGravity(Gravity.CENTER_HORIZONTAL);
        empty.setPadding(dp(20), dp(42), dp(20), dp(25));
        empty.setTag("empty");
        ImageView mark = logo(62);
        empty.addView(mark, centered(62, 62));
        TextView title = label("Que faisons-nous aujourd’hui ?", 21, TEXT, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleParams = centered(-1, -2);
        titleParams.topMargin = dp(18);
        empty.addView(title, titleParams);
        TextView detail = label("Posez votre question. JARVIS vous répond ici.", 14, MUTED,
                Typeface.NORMAL);
        detail.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams detailParams = centered(-1, -2);
        detailParams.topMargin = dp(8);
        empty.addView(detail, detailParams);
        messages.addView(empty, fullWidth());
    }

    private void displayConversation(JSONObject conversation) {
        activeConversationId = conversation.optString("id", null);
        api.setActiveConversationId(activeConversationId == null ? "" : activeConversationId);
        activeConversationTitle = conversation.optString("title", "Nouvelle conversation");
        if (conversationTitleView != null) conversationTitleView.setText(activeConversationTitle);
        JSONArray history = conversation.optJSONArray("messages");
        messages.removeAllViews();
        if (history == null || history.length() == 0) {
            showEmptyState();
        } else {
            for (int i = 0; i < history.length(); i++) {
                JSONObject item = history.optJSONObject(i);
                if (item != null) addMessage(item.optString("role"), item.optString("content"));
            }
        }
        renderConversationList();
        scrollToBottom();
    }

    private void addMessage(String role, String content) {
        clearEmptyState();

        boolean user = "user".equals(role);
        LinearLayout row = horizontal();
        row.setGravity(user ? Gravity.END : Gravity.START);
        LinearLayout.LayoutParams rowParams = fullWidth();
        rowParams.topMargin = dp(user ? 12 : 16);

        if (!user) {
            ImageView avatar = logo(27);
            LinearLayout.LayoutParams avatarParams = new LinearLayout.LayoutParams(dp(27), dp(27));
            avatarParams.rightMargin = dp(10);
            row.addView(avatar, avatarParams);
        }

        LinearLayout body = vertical();
        int maxWidth = Math.max(dp(190), getResources().getDisplayMetrics().widthPixels - dp(user ? 68 : 78));
        body.setLayoutParams(new LinearLayout.LayoutParams(maxWidth, -2));
        if (user) {
            body.setPadding(dp(14), dp(11), dp(14), dp(11));
            body.setBackground(roundRect(SURFACE_RAISED, BORDER, 18));
        } else {
            TextView speaker = label("JARVIS", 10, MUTED, Typeface.BOLD);
            speaker.setLetterSpacing(0.09f);
            LinearLayout.LayoutParams speakerParams = fullWidth();
            speakerParams.bottomMargin = dp(4);
            body.addView(speaker, speakerParams);
        }
        body.addView(MessageRenderer.render(this, content), fullWidth());
        row.addView(body);
        messages.addView(row, rowParams);
        scrollToBottom();
    }

    private MessageHandle addThinkingMessage() {
        LinearLayout row = horizontal();
        row.setGravity(Gravity.TOP | Gravity.START);
        LinearLayout.LayoutParams rowParams = fullWidth();
        rowParams.topMargin = dp(17);
        ImageView avatar = logo(27);
        LinearLayout.LayoutParams avatarParams = new LinearLayout.LayoutParams(dp(27), dp(27));
        avatarParams.rightMargin = dp(10);
        row.addView(avatar, avatarParams);

        LinearLayout body = vertical();
        body.setLayoutParams(new LinearLayout.LayoutParams(
                Math.max(dp(190), getResources().getDisplayMetrics().widthPixels - dp(78)), -2));
        TextView speaker = label("JARVIS", 10, MUTED, Typeface.BOLD);
        speaker.setLetterSpacing(0.09f);
        LinearLayout.LayoutParams speakerParams = fullWidth();
        speakerParams.bottomMargin = dp(7);
        body.addView(speaker, speakerParams);

        LinearLayout thinking = horizontal();
        List<ObjectAnimator> animations = new ArrayList<>();
        thinking.setGravity(Gravity.CENTER_VERTICAL);
        TextView status = label("JARVIS réfléchit", 14, MUTED, Typeface.NORMAL);
        thinking.addView(status);
        for (int i = 0; i < 3; i++) {
            TextView dot = label("•", 15, ACCENT, Typeface.BOLD);
            LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(-2, -2);
            dotParams.leftMargin = dp(3);
            thinking.addView(dot, dotParams);
            ObjectAnimator animator = ObjectAnimator.ofFloat(dot, View.ALPHA, 0.25f, 1f);
            animator.setDuration(500);
            animator.setStartDelay(i * 140L);
            animator.setRepeatCount(ObjectAnimator.INFINITE);
            animator.setRepeatMode(ObjectAnimator.REVERSE);
            animator.setInterpolator(new LinearInterpolator());
            animator.start();
            animations.add(animator);
        }
        body.addView(thinking);
        row.addView(body);
        messages.addView(row, rowParams);
        scrollToBottom();
        return new MessageHandle(row, body, thinking, animations);
    }

    private void updateStreamingMessage(MessageHandle handle, String text) {
        if (handle.firstChunk) {
            handle.body.removeView(handle.thinking);
            handle.streamText = label("", 15, TEXT, Typeface.NORMAL);
            handle.streamText.setLineSpacing(dp(3), 1f);
            handle.body.addView(handle.streamText);
            handle.firstChunk = false;
        }
        handle.streamText.setText(text);
        scrollToBottom();
    }

    private void finishStreamingMessage(MessageHandle handle, String text) {
        for (ObjectAnimator animation : handle.animations) animation.cancel();
        if (text.isEmpty()) {
            messages.removeView(handle.row);
            return;
        }
        handle.body.removeAllViews();
        TextView speaker = label("JARVIS", 10, MUTED, Typeface.BOLD);
        speaker.setLetterSpacing(0.09f);
        LinearLayout.LayoutParams speakerParams = fullWidth();
        speakerParams.bottomMargin = dp(4);
        handle.body.addView(speaker, speakerParams);
        handle.body.addView(MessageRenderer.render(this, text), fullWidth());
        scrollToBottom();
    }

    private void initResponseSpeech() {
        responseTts = new TextToSpeech(this, status -> runOnUiThread(() -> {
            responseTtsInitialized = true;
            if (status == TextToSpeech.SUCCESS && responseTts != null) {
                int languageStatus = responseTts.setLanguage(Locale.FRENCH);
                responseTtsReady = languageStatus != TextToSpeech.LANG_MISSING_DATA
                        && languageStatus != TextToSpeech.LANG_NOT_SUPPORTED;
                if (responseTtsReady) {
                    responseTts.setSpeechRate(0.96f);
                    responseTts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                        @Override
                        public void onStart(String utteranceId) {
                            runOnMain(() -> {
                                voiceSpeechSpeaking = true;
                                showVoiceStatus("JARVIS parle…", true);
                            });
                        }

                        @Override
                        public void onDone(String utteranceId) {
                            runOnMain(() -> {
                                if (voiceSpeechStreamComplete
                                        && utteranceId.equals(lastVoiceUtteranceId)) {
                                    lastVoiceUtteranceDone = true;
                                    voiceSpeechActive = false;
                                    voiceSpeechSpeaking = false;
                                    clearExpectedVoiceTextNow();
                                    setVoiceSpeechOutputActive(false);
                                    if (voiceConversationActive) {
                                        showVoiceStatus("Réponse terminée · reprise de l’écoute…", true);
                                        updateImmersiveVoiceTranscript("");
                                    } else {
                                        showVoiceStatus("Réponse vocale terminée.", false);
                                        closeImmersiveVoice();
                                    }
                                } else if (utteranceId.equals(lastVoiceUtteranceId)) {
                                    lastVoiceUtteranceDone = true;
                                }
                            });
                        }

                        @Override
                        public void onError(String utteranceId) {
                            runOnMain(() -> {
                                voiceSpeechSpeaking = false;
                                voiceSpeechActive = false;
                                if (responseTts != null) responseTts.stop();
                                setVoiceSpeechOutputActive(false);
                                showVoiceStatus("La synthèse vocale a échoué.", false);
                            });
                        }
                    });
                }
            }
            if (!responseTtsReady) {
                pendingSpeechSegments.clear();
                expectedVoiceSpeech.setLength(0);
                if (voiceSpeechActive) reportVoiceSpeechUnavailable();
                return;
            }
            while (!pendingSpeechSegments.isEmpty()) {
                enqueueSpeechSegment(pendingSpeechSegments.removeFirst());
            }
        }));
    }

    private void startVoiceSpeechStream() {
        voiceSpeechChunker = new VoiceSpeechChunker();
        pendingSpeechSegments.clear();
        expectedVoiceSpeech.setLength(0);
        voiceSpeechStreamComplete = false;
        voiceSpeechActive = true;
        voiceSpeechSpeaking = false;
        voiceSpeechUnavailableReported = false;
        lastVoiceUtteranceDone = false;
        lastVoiceUtteranceId = null;
    }

    private void queueVoiceSpeech(String chunk) {
        if (!voiceSpeechActive || voiceSpeechChunker == null) return;
        for (String segment : voiceSpeechChunker.append(chunk)) {
            queueSpeechSegment(segment);
        }
    }

    private void setExpectedVoiceText(String text) {
        if (!voiceConversationActive) return;
        mainHandler.removeCallbacks(clearExpectedVoiceText);
        if (text == null || text.isEmpty()) {
            mainHandler.postDelayed(clearExpectedVoiceText, 1_500);
            return;
        }
        sendExpectedVoiceTextNow(text);
    }

    private void clearExpectedVoiceTextNow() {
        mainHandler.removeCallbacks(clearExpectedVoiceText);
        sendExpectedVoiceTextNow("");
    }

    private void sendExpectedVoiceTextNow(String text) {
        if (!voiceConversationActive) return;
        Intent update = new Intent(this, VoiceCaptureService.class)
                .setAction(VoiceCaptureService.ACTION_SET_SPOKEN_TEXT)
                .putExtra(VoiceCaptureService.EXTRA_SPOKEN_TEXT, text);
        startService(update);
    }

    private void finishVoiceSpeechStream() {
        if (!voiceSpeechActive && voiceSpeechChunker == null) return;
        if (voiceSpeechChunker != null) {
            for (String segment : voiceSpeechChunker.finish()) {
                queueSpeechSegment(segment);
            }
            voiceSpeechChunker = null;
        }
        voiceSpeechStreamComplete = true;
        if (!responseTtsInitialized) {
            showVoiceStatus("JARVIS termine sa réponse · préparation de la voix…", true);
        } else if (lastVoiceUtteranceId == null) {
            voiceSpeechActive = false;
            setExpectedVoiceText("");
            if (voiceConversationActive) {
                showVoiceStatus("Je t’écoute…", true);
                updateImmersiveVoiceTranscript("");
            } else {
                showVoiceStatus("Réponse reçue.", false);
                closeImmersiveVoice();
            }
        } else if (lastVoiceUtteranceDone) {
            voiceSpeechActive = false;
            voiceSpeechSpeaking = false;
            setExpectedVoiceText("");
            if (voiceConversationActive) {
                showVoiceStatus("Je t’écoute…", true);
                updateImmersiveVoiceTranscript("");
            } else {
                showVoiceStatus("Réponse vocale terminée.", false);
                closeImmersiveVoice();
            }
        }
    }

    private void queueSpeechSegment(String text) {
        String cleaned = cleanSpeechText(text);
        if (cleaned.isEmpty()) return;
        if (voiceConversationActive) {
            if (expectedVoiceSpeech.length() > 0) expectedVoiceSpeech.append(' ');
            expectedVoiceSpeech.append(cleaned);
            setExpectedVoiceText(expectedVoiceSpeech.toString());
        }
        if (!responseTtsInitialized) {
            pendingSpeechSegments.addLast(cleaned);
            return;
        }
        if (!responseTtsReady || responseTts == null) {
            reportVoiceSpeechUnavailable();
            return;
        }
        enqueueSpeechSegment(cleaned);
    }

    private void enqueueSpeechSegment(String text) {
        if (!responseTtsReady || responseTts == null) return;
        String utteranceId = "jarvis-response-" + ++voiceUtteranceSequence;
        lastVoiceUtteranceId = utteranceId;
        lastVoiceUtteranceDone = false;
        setVoiceSpeechOutputActive(true);
        if (responseTts.speak(text, TextToSpeech.QUEUE_ADD, null, utteranceId)
                == TextToSpeech.ERROR) {
            if (responseTts != null) responseTts.stop();
            voiceSpeechSpeaking = false;
            setVoiceSpeechOutputActive(false);
            showVoiceStatus("Impossible de lire la réponse à voix haute.", false);
        }
    }

    private void setVoiceSpeechOutputActive(boolean active) {
        if (!voiceConversationActive) return;
        Intent update = new Intent(this, VoiceCaptureService.class)
                .setAction(VoiceCaptureService.ACTION_SET_SPEECH_OUTPUT_ACTIVE)
                .putExtra(VoiceCaptureService.EXTRA_SPEECH_OUTPUT_ACTIVE, active);
        startService(update);
    }

    private void reportVoiceSpeechUnavailable() {
        if (voiceSpeechUnavailableReported) return;
        voiceSpeechUnavailableReported = true;
        showVoiceStatus(
                "La voix française n’est pas disponible sur ce téléphone. La réponse reste affichée.",
                false);
    }

    private String cleanSpeechText(String text) {
        return text.replaceAll("(?m)^\\s*[-*+]\\s+", "")
                .replaceAll("\\[([^]]+)]\\([^)]*\\)", "$1")
                .replaceAll("[*_#>]", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private void chooseImages() {
        int remaining = 4 - pendingImages.length();
        if (remaining <= 0) {
            showToast("Vous avez déjà joint le maximum de quatre images.");
            return;
        }

        Intent picker;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            picker = new Intent(MediaStore.ACTION_PICK_IMAGES);
            picker.setType("image/*");
            picker.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, remaining);
        } else {
            picker = new Intent(Intent.ACTION_GET_CONTENT);
            picker.addCategory(Intent.CATEGORY_OPENABLE);
            picker.setType("image/*");
            picker.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        try {
            startActivityForResult(picker, REQUEST_ATTACH_IMAGES);
        } catch (android.content.ActivityNotFoundException exception) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) throw exception;
            Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
            fallback.addCategory(Intent.CATEGORY_OPENABLE);
            fallback.setType("image/*");
            fallback.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(fallback, REQUEST_ATTACH_IMAGES);
        }
    }

    private void receivePickedImages(Intent data) {
        if (imagePicking) return;
        List<Uri> selected = new ArrayList<>();
        ClipData clips = data.getClipData();
        if (clips != null) {
            for (int index = 0; index < clips.getItemCount(); index++) {
                selected.add(clips.getItemAt(index).getUri());
            }
        } else if (data.getData() != null) {
            selected.add(data.getData());
        }
        if (selected.isEmpty()) return;
        if (pendingImages.length() + selected.size() > 4) {
            showToast("Joignez au maximum quatre images.");
            return;
        }

        int existingBytes = pendingImageBytes;
        JSONArray existingImages = copyImages(pendingImages);
        imagePicking = true;
        if (attachmentProgress != null) attachmentProgress.setVisibility(View.VISIBLE);
        network.execute(() -> {
            JSONArray combined = existingImages;
            int totalBytes = existingBytes;
            try {
                for (Uri uri : selected) {
                    String mimeType = getContentResolver().getType(uri);
                    if ("image/jpg".equalsIgnoreCase(mimeType)) mimeType = "image/jpeg";
                    if (!Arrays.asList("image/jpeg", "image/png", "image/webp")
                            .contains(mimeType)) {
                        throw new IOException("Formats acceptés : JPEG, PNG et WebP.");
                    }
                    byte[] imageBytes = readImage(uri, MAX_IMAGE_BYTES - totalBytes);
                    totalBytes += imageBytes.length;
                    combined.put(new JSONObject()
                            .put("mime_type", mimeType)
                            .put("data", Base64.encodeToString(imageBytes, Base64.NO_WRAP)));
                }
                JSONArray result = combined;
                int imageBytes = totalBytes;
                runOnMain(() -> {
                    imagePicking = false;
                    if (attachmentProgress != null) {
                        attachmentProgress.setVisibility(View.GONE);
                    }
                    pendingImages = result;
                    pendingImageBytes = imageBytes;
                    updateAttachmentStatus();
                });
            } catch (Exception exception) {
                runOnMain(() -> {
                    imagePicking = false;
                    if (attachmentProgress != null) {
                        attachmentProgress.setVisibility(View.GONE);
                    }
                    showToast(exception.getMessage());
                });
            }
        });
    }

    private byte[] readImage(Uri uri, int maximumBytes) throws IOException {
        if (maximumBytes <= 0) throw new IOException("La taille totale des images dépasse 8 Mo.");
        InputStream input = getContentResolver().openInputStream(uri);
        if (input == null) throw new IOException("Impossible de lire l’image sélectionnée.");
        try (InputStream source = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16 * 1024];
            int count;
            while ((count = source.read(buffer)) != -1) {
                if (output.size() + count > maximumBytes) {
                    throw new IOException("La taille totale des images dépasse 8 Mo.");
                }
                output.write(buffer, 0, count);
            }
            if (output.size() == 0) throw new IOException("L’image sélectionnée est vide.");
            return output.toByteArray();
        }
    }

    private JSONArray copyImages(JSONArray source) {
        JSONArray copy = new JSONArray();
        for (int index = 0; index < source.length(); index++) {
            JSONObject image = source.optJSONObject(index);
            if (image != null) copy.put(image);
        }
        return copy;
    }

    private void updateAttachmentStatus() {
        if (attachmentStatus == null) return;
        int count = pendingImages.length();
        attachmentStatus.setVisibility(count == 0 ? View.GONE : View.VISIBLE);
        attachmentStatus.setText(
                count + " image" + (count == 1 ? "" : "s") + " jointe"
                        + (count == 1 ? "" : "s"));
        if (attachmentPreviews == null) return;
        attachmentPreviews.removeAllViews();
        attachmentPreviews.setVisibility(count == 0 ? View.GONE : View.VISIBLE);
        for (int index = 0; index < count; index++) {
            JSONObject image = pendingImages.optJSONObject(index);
            if (image == null) continue;
            byte[] data = Base64.decode(image.optString("data", ""), Base64.DEFAULT);
            FrameLayout preview = new FrameLayout(this);
            LinearLayout.LayoutParams previewParams = new LinearLayout.LayoutParams(dp(56), dp(56));
            previewParams.rightMargin = dp(7);
            ImageView thumbnail = new ImageView(this);
            thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumbnail.setImageBitmap(decodeThumbnail(data));
            thumbnail.setContentDescription("Image jointe " + (index + 1));
            preview.addView(thumbnail, new FrameLayout.LayoutParams(-1, -1));
            TextView remove = label("×", 16, TEXT, Typeface.BOLD);
            remove.setGravity(Gravity.CENTER);
            remove.setBackground(roundRect(0xdd11151b, BORDER, 10));
            remove.setContentDescription("Retirer l’image " + (index + 1));
            FrameLayout.LayoutParams removeParams = new FrameLayout.LayoutParams(dp(22), dp(22),
                    Gravity.TOP | Gravity.END);
            preview.addView(remove, removeParams);
            int imageIndex = index;
            remove.setOnClickListener(view -> removePendingImage(imageIndex));
            attachmentPreviews.addView(preview, previewParams);
        }
    }

    private android.graphics.Bitmap decodeThumbnail(byte[] image) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(image, 0, image.length, bounds);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = Math.max(
                1, Math.max(bounds.outWidth, bounds.outHeight) / 112);
        return BitmapFactory.decodeByteArray(image, 0, image.length, options);
    }

    private void removePendingImage(int index) {
        JSONArray remaining = new JSONArray();
        pendingImageBytes = 0;
        for (int imageIndex = 0; imageIndex < pendingImages.length(); imageIndex++) {
            JSONObject image = pendingImages.optJSONObject(imageIndex);
            if (image == null || imageIndex == index) continue;
            remaining.put(image);
            pendingImageBytes += image.optString("data", "").length() * 3 / 4;
        }
        pendingImages = remaining;
        updateAttachmentStatus();
    }

    private void clearPendingImages() {
        pendingImages = new JSONArray();
        pendingImageBytes = 0;
        updateAttachmentStatus();
    }

    private void sendMessage() {
        if (sending || composer == null) return;
        String message = composer.getText().toString().trim();
        JSONArray images = copyImages(pendingImages);
        if (message.isEmpty() && images.length() > 0) message = "Décris cette image.";
        if (message.isEmpty()) return;

        boolean voiceResponse = speakNextResponse;
        speakNextResponse = false;
        String finalMessage = message;
        if (voiceResponse) startVoiceSpeechStream();
        sending = true;
        composer.setText("");
        sendButton.setEnabled(false);
        sendButton.setAlpha(0.45f);
        addMessage(
                "user",
                images.length() == 0
                        ? message
                        : message + "\n\nImage(s) jointe(s) : " + images.length());
        MessageHandle thinking = addThinkingMessage();
        String conversationId = activeConversationId;
        String model = selectedModel;
        StringBuilder answer = new StringBuilder();
        if (voiceResponse) showVoiceStatus("JARVIS réfléchit…", true);

        network.execute(() -> {
            try {
                String targetId = conversationId;
                if (targetId == null || targetId.isEmpty()) {
                    JSONObject created = api.createConversation();
                    targetId = created.getString("id");
                    String newId = targetId;
                    runOnMain(() -> {
                        activeConversationId = newId;
                        api.setActiveConversationId(newId);
                        activeConversationTitle = created.optString("title", "Nouvelle conversation");
                        if (conversationTitleView != null) {
                            conversationTitleView.setText(activeConversationTitle);
                        }
                        loadConversationList();
                    });
                }
                String finalTargetId = targetId;
                api.streamMessage(finalTargetId, finalMessage, model, images, chunk -> {
                    answer.append(chunk);
                    String current = answer.toString();
                    runOnMain(() -> {
                        updateStreamingMessage(thinking, current);
                        if (voiceResponse) queueVoiceSpeech(chunk);
                        if (voiceResponse && current.length() == chunk.length()) {
                            showVoiceStatus("JARVIS rédige sa réponse…", true);
                        }
                    });
                });
                String result = answer.toString();
                runOnMain(() -> {
                    finishStreamingMessage(thinking, result);
                    clearPendingImages();
                    sending = false;
                    sendButton.setEnabled(true);
                    sendButton.setAlpha(1f);
                    composer.requestFocus();
                    loadConversationList();
                    if (voiceResponse) finishVoiceSpeechStream();
                    if (voiceResponse && result.isEmpty()) {
                        showVoiceStatus("JARVIS n’a renvoyé aucune réponse.", false);
                    }
                    dispatchPendingVoiceTranscript();
                });
            } catch (Exception exception) {
                String partial = answer.toString();
                runOnMain(() -> {
                    finishStreamingMessage(thinking, partial);
                    sending = false;
                    sendButton.setEnabled(true);
                    sendButton.setAlpha(1f);
                    if (voiceResponse) {
                        finishVoiceSpeechStream();
                        showVoiceStatus("Échec de la réponse JARVIS : "
                                + exception.getMessage(), false);
                    }
                    dispatchPendingVoiceTranscript();
                    showToast(exception.getMessage());
                });
            }
        });
    }

    private void createConversation() {
        if (sending) {
            showToast("Attendez la fin de la réponse en cours.");
            return;
        }
        conversationActionsId = null;
        closeDrawer();
        network.execute(() -> {
            try {
                JSONObject created = api.createConversation();
                JSONArray list = api.getConversations();
                runOnMain(() -> {
                    activeConversationId = created.optString("id");
                    api.setActiveConversationId(activeConversationId);
                    activeConversationTitle = created.optString("title", "Nouvelle conversation");
                    if (conversationTitleView != null) conversationTitleView.setText("JARVIS");
                    conversations = list == null ? new JSONArray() : list;
                    showEmptyState();
                    renderConversationList();
                });
            } catch (Exception exception) {
                runOnMain(() -> showToast(exception.getMessage()));
            }
        });
    }

    private void selectConversation(String id) {
        if (sending) {
            showToast("Attendez la fin de la réponse en cours.");
            return;
        }
        conversationActionsId = null;
        closeDrawer();
        network.execute(() -> {
            try {
                JSONObject conversation = api.getConversation(id);
                runOnMain(() -> displayConversation(conversation));
            } catch (Exception exception) {
                runOnMain(() -> showToast(exception.getMessage()));
            }
        });
    }

    private void loadConversationList() {
        network.execute(() -> {
            try {
                JSONArray list = api.getConversations();
                runOnMain(() -> {
                    conversations = list == null ? new JSONArray() : list;
                    updateActiveTitle();
                    renderConversationList();
                });
            } catch (Exception exception) {
                runOnMain(() -> showToast(exception.getMessage()));
            }
        });
    }

    private void updateActiveTitle() {
        if (activeConversationId == null) return;
        for (int i = 0; i < conversations.length(); i++) {
            JSONObject item = conversations.optJSONObject(i);
            if (item != null && activeConversationId.equals(item.optString("id"))) {
                activeConversationTitle = item.optString("title", activeConversationTitle);
                if (conversationTitleView != null) {
                    conversationTitleView.setText(activeConversationTitle);
                }
                return;
            }
        }
    }

    private void renderConversationList() {
        if (conversationList == null) return;
        conversationList.removeAllViews();
        if (conversations.length() == 0) {
            TextView empty = label("Aucune conversation", 13, MUTED, Typeface.NORMAL);
            empty.setPadding(dp(10), dp(13), dp(10), dp(13));
            conversationList.addView(empty);
            return;
        }
        for (int i = 0; i < conversations.length(); i++) {
            JSONObject item = conversations.optJSONObject(i);
            if (item == null) continue;
            String id = item.optString("id");
            String title = item.optString("title", "Nouvelle conversation");
            LinearLayout row = horizontal();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(roundRect(id.equals(activeConversationId)
                    || id.equals(conversationActionsId)
                    ? SURFACE_RAISED : android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT, 11));
            TextView titleView = label(title, 13, id.equals(activeConversationId) ? TEXT : 0xffc1c8d1,
                    Typeface.NORMAL);
            titleView.setSingleLine(true);
            titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            titleView.setPadding(dp(10), dp(11), dp(3), dp(11));
            row.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1));
            if (id.equals(conversationActionsId)) {
                addConversationActionIcon(row, "edit", "Renommer la conversation",
                        view -> renameConversation(id, title));
                addConversationActionIcon(row, "close", "Supprimer la conversation",
                        view -> confirmDeleteConversation(id, title));
            }
            row.setOnClickListener(view -> selectConversation(id));
            row.setOnLongClickListener(view -> {
                conversationActionsId = id.equals(conversationActionsId) ? null : id;
                renderConversationList();
                return true;
            });
            LinearLayout.LayoutParams params = fullWidth();
            params.bottomMargin = dp(3);
            conversationList.addView(row, params);
        }
    }

    private void addConversationActionIcon(
            LinearLayout parent, String icon, String description, View.OnClickListener action) {
        FrameLayout button = new FrameLayout(this);
        button.setContentDescription(description);
        button.setClickable(true);
        button.setFocusable(true);
        button.setBackground(ripple());
        int color = icon.equals("close") ? ERROR : MUTED;
        IconView glyph = new IconView(this, icon, color);
        button.addView(glyph, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        button.setOnClickListener(view -> {
            conversationActionsId = null;
            action.onClick(view);
        });
        parent.addView(button, new LinearLayout.LayoutParams(dp(38), dp(42)));
    }

    private void renameConversation(String id, String oldTitle) {
        EditText input = editField("Nom de la conversation",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setSingleLine(true);
        input.setText(oldTitle);
        showCustomEditor("Renommer la conversation", input, "Enregistrer", () -> {
                    String title = input.getText().toString().trim();
                    if (title.isEmpty()) {
                        showCustomEditorError("Le titre ne peut pas être vide.");
                        return;
                    }
                    dismissCustomModal();
                    network.execute(() -> {
                        try {
                            api.renameConversation(id, title);
                            JSONArray list = api.getConversations();
                            runOnMain(() -> {
                                conversations = list == null ? new JSONArray() : list;
                                if (id.equals(activeConversationId)) activeConversationTitle = title;
                                if (id.equals(activeConversationId) && conversationTitleView != null) {
                                    conversationTitleView.setText(title);
                                }
                                renderConversationList();
                            });
                        } catch (Exception exception) {
                            runOnMain(() -> showToast(exception.getMessage()));
                        }
                    });
                });
    }

    private void confirmDeleteConversation(String id, String title) {
        showCustomConfirmation("Supprimer cette conversation ?",
                "« " + title + " » sera supprimée définitivement.",
                "Supprimer", () -> deleteConversation(id), true);
    }

    private void deleteConversation(String id) {
        network.execute(() -> {
            try {
                api.deleteConversation(id);
                JSONArray list = api.getConversations();
                JSONObject next = list != null && list.length() > 0
                        ? api.getConversation(list.getJSONObject(0).optString("id")) : null;
                runOnMain(() -> {
                    conversations = list == null ? new JSONArray() : list;
                    if (id.equals(activeConversationId)) {
                        if (next != null) displayConversation(next);
                        else {
                            activeConversationId = null;
                            activeConversationTitle = "Nouvelle conversation";
                            if (conversationTitleView != null) conversationTitleView.setText("JARVIS");
                            showEmptyState();
                        }
                    } else {
                        renderConversationList();
                    }
                });
            } catch (Exception exception) {
                runOnMain(() -> showToast(exception.getMessage()));
            }
        });
    }

    private void showModelPicker() {
        if (installedModels.isEmpty()) {
            showToast("Aucun modèle Ollama disponible.");
            return;
        }
        String[] names = new String[installedModels.size() + 1];
        names[0] = "Automatique · JARVIS choisit";
        Runnable[] actions = new Runnable[names.length];
        for (int i = 1; i < names.length; i++) {
            names[i] = installedModels.get(i - 1);
        }
        for (int i = 0; i < actions.length; i++) {
            String chosen = i == 0 ? "auto" : names[i];
            actions[i] = () -> {
                network.execute(() -> {
                    try {
                        api.setModel(chosen);
                        api.setSelectedModel(chosen);
                        runOnMain(() -> {
                            selectedModel = chosen;
                            api.setSelectedModel(chosen);
                            updateModelButton();
                        });
                    } catch (Exception exception) {
                        runOnMain(() -> showToast(exception.getMessage()));
                    }
                });
            };
        }
        showCustomMenu("Choisir un modèle", names, actions);
    }

    private void startVoiceCapture() {
        if (voiceConversationActive) {
            stopVoiceInteraction();
            return;
        }
        requestVoicePermissions();
    }

    private void sendVoiceTranscript(String transcript) {
        if (composer == null || sending) {
            pendingVoiceTranscript = transcript;
            return;
        }
        voiceCaptureActive = true;
        updateImmersiveVoiceTranscript(transcript);
        showVoiceStatus("JARVIS réfléchit à votre demande…", true);
        speakNextResponse = true;
        composer.setText(transcript);
        sendMessage();
    }

    private void dispatchPendingVoiceTranscript() {
        if (!voiceConversationActive || sending || pendingVoiceTranscript.isEmpty()) return;
        String transcript = pendingVoiceTranscript;
        pendingVoiceTranscript = "";
        sendVoiceTranscript(transcript);
    }

    private void requestVoicePermissions() {
        ArrayList<String> missing = new ArrayList<>();
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            missing.add(android.Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            missing.add(android.Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!missing.isEmpty()) {
            voicePermissionPending = true;
            showVoiceStatus("Autorisation du microphone requise…", true);
            requestPermissions(missing.toArray(new String[0]), REQUEST_VOICE_PERMISSIONS);
            return;
        }
        startVoiceService();
    }

    private boolean hasVoicePermissions() {
        return checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void startVoiceService() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            showVoiceStatus("Aucun service de reconnaissance vocale Android n’est installé.", false);
            return;
        }
        Intent service = new Intent(this, VoiceCaptureService.class)
                .setAction(VoiceCaptureService.ACTION_CONTINUOUS);
        voiceCaptureActive = true;
        voiceConversationActive = true;
        showVoiceStatus("Activation du microphone…", true);
        showImmersiveVoice();
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(service);
            else startService(service);
        } catch (RuntimeException exception) {
            voiceCaptureActive = false;
            voiceConversationActive = false;
            closeImmersiveVoice();
            showVoiceStatus("Impossible de démarrer le service vocal : "
                    + exception.getMessage(), false);
        }
    }

    private void showImmersiveVoice() {
        if (isFinishing() || isDestroyed()) return;
        if (immersiveVoiceDialog != null && immersiveVoiceDialog.isShowing()) return;

        Dialog dialog = new Dialog(this);
        LinearLayout content = vertical();
        content.setGravity(Gravity.CENTER);
        content.setPadding(dp(28), dp(28), dp(28), dp(24));
        content.setBackgroundColor(BACKGROUND);

        TextView title = label("JARVIS", 18, TEXT, Typeface.BOLD);
        title.setLetterSpacing(0.18f);
        title.setGravity(Gravity.CENTER);
        content.addView(title, centered(-1, dp(36)));

        FrameLayout orb = new FrameLayout(this);
        GradientDrawable glow = new GradientDrawable();
        glow.setShape(GradientDrawable.OVAL);
        glow.setColor(0xff223d50);
        glow.setStroke(dp(1), 0xff7acfff);
        orb.setBackground(glow);
        orb.setElevation(dp(20));
        TextView core = label("J", 66, ACCENT, Typeface.BOLD);
        core.setGravity(Gravity.CENTER);
        orb.addView(core, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams orbParams = centered(dp(190), dp(190));
        orbParams.topMargin = dp(62);
        orbParams.bottomMargin = dp(42);
        content.addView(orb, orbParams);

        immersiveVoiceStatus = label("JARVIS vous écoute…", 17, ACCENT, Typeface.BOLD);
        immersiveVoiceStatus.setGravity(Gravity.CENTER);
        content.addView(immersiveVoiceStatus, fullWidth());
        immersiveVoiceTranscript = label("Parlez naturellement", 14, MUTED, Typeface.NORMAL);
        immersiveVoiceTranscript.setGravity(Gravity.CENTER);
        immersiveVoiceTranscript.setMinHeight(dp(56));
        immersiveVoiceTranscript.setPadding(0, dp(10), 0, dp(10));
        content.addView(immersiveVoiceTranscript, fullWidth());

        TextView close = textButton("Terminer le dialogue");
        close.setTextColor(TEXT);
        close.setBackground(roundRect(SURFACE_RAISED, BORDER, 18));
        LinearLayout.LayoutParams closeParams = centered(-1, dp(50));
        closeParams.topMargin = dp(42);
        content.addView(close, closeParams);
        close.setOnClickListener(view -> stopVoiceInteraction());

        dialog.setContentView(content);
        dialog.setCancelable(false);
        dialog.setOnDismissListener(ignored -> {
            if (immersiveVoiceAnimation != null) {
                immersiveVoiceAnimation.cancel();
                immersiveVoiceAnimation = null;
            }
            immersiveVoiceDialog = null;
            immersiveVoiceStatus = null;
            immersiveVoiceTranscript = null;
            immersiveVoiceOrb = null;
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT);
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dialog.getWindow().setStatusBarColor(BACKGROUND);
            dialog.getWindow().setNavigationBarColor(BACKGROUND);
        }
        immersiveVoiceDialog = dialog;
        immersiveVoiceOrb = orb;
        animateImmersiveVoice(1200);
    }

    private void animateImmersiveVoice(long durationMs) {
        if (immersiveVoiceOrb == null) return;
        if (immersiveVoiceAnimation != null) immersiveVoiceAnimation.cancel();
        ObjectAnimator scaleX = ObjectAnimator.ofFloat(
                immersiveVoiceOrb, View.SCALE_X, 0.96f, 1.04f);
        ObjectAnimator scaleY = ObjectAnimator.ofFloat(
                immersiveVoiceOrb, View.SCALE_Y, 0.96f, 1.04f);
        for (ObjectAnimator animator : Arrays.asList(scaleX, scaleY)) {
            animator.setDuration(durationMs);
            animator.setRepeatCount(ObjectAnimator.INFINITE);
            animator.setRepeatMode(ObjectAnimator.REVERSE);
        }
        immersiveVoiceAnimation = new AnimatorSet();
        immersiveVoiceAnimation.playTogether(scaleX, scaleY);
        immersiveVoiceAnimation.start();
    }

    private void updateImmersiveVoiceTranscript(String text) {
        if (immersiveVoiceTranscript != null) {
            immersiveVoiceTranscript.setText(text == null || text.isEmpty()
                    ? "Parlez naturellement" : text);
        }
    }

    private void closeImmersiveVoice() {
        if (immersiveVoiceDialog != null && immersiveVoiceDialog.isShowing()) {
            immersiveVoiceDialog.dismiss();
        }
    }

    private void showVoiceStatus(String status, boolean active) {
        if (immersiveVoiceStatus != null) {
            immersiveVoiceStatus.setText(status);
            immersiveVoiceStatus.setTextColor(active ? ACCENT : MUTED);
            animateImmersiveVoice(status.contains("parle") ? 800
                    : status.contains("réfléchit") ? 650 : 1200);
        }
        if (voiceStatusPanel != null && voiceStatusText != null) {
            voiceStatusText.setText(status);
            voiceStatusText.setTextColor(active ? ACCENT : ERROR);
            voiceStatusProgress.setVisibility(active ? View.VISIBLE : View.GONE);
            voiceStatusPanel.setVisibility(View.VISIBLE);
        }
        if (settingsVoiceStatus != null) settingsVoiceStatus.setText(status);
        if (settingsPermissionStatus != null) {
            settingsPermissionStatus.setText(permissionSummary());
        }
    }

    private void hideVoiceStatus() {
        if (voiceStatusPanel != null) voiceStatusPanel.setVisibility(View.GONE);
        if (settingsVoiceStatus != null) settingsVoiceStatus.setText("Mode vocal à la demande");
    }

    private void stopVoiceInteraction() {
        stopService(new Intent(this, VoiceCaptureService.class));
        voiceCaptureActive = false;
        voiceConversationActive = false;
        voiceSpeechSpeaking = false;
        pendingVoiceTranscript = "";
        mainHandler.removeCallbacks(clearExpectedVoiceText);
        speakNextResponse = false;
        voiceSpeechActive = false;
        voiceSpeechChunker = null;
        pendingSpeechSegments.clear();
        expectedVoiceSpeech.setLength(0);
        if (responseTts != null) responseTts.stop();
        closeImmersiveVoice();
        showVoiceStatus("Écoute arrêtée.", false);
        if (settingsOpen) buildSettingsScreen();
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private void registerVoiceReceiver() {
        IntentFilter filter = new IntentFilter(VoiceCaptureService.ACTION_VOICE_EVENT);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(voiceReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(voiceReceiver, filter);
        }
        receiverRegistered = true;
    }

    private void checkForUpdate(boolean notifyWhenCurrent) {
        if (updateCheckRunning) {
            if (notifyWhenCurrent) showToast("Vérification des mises à jour en cours…");
            return;
        }
        updateCheckRunning = true;
        network.execute(() -> {
            AppUpdater.Update update = null;
            Exception failure = null;
            try {
                update = AppUpdater.checkForUpdate();
            } catch (Exception exception) {
                failure = exception;
            }
            AppUpdater.Update found = update;
            Exception error = failure;
            runOnMain(() -> {
                updateCheckRunning = false;
                availableUpdate = found;
                if (found != null) {
                    if (settingsVersionStatus != null) {
                        settingsVersionStatus.setText("Version " + found.version + " disponible.");
                    }
                    if (initialScreenReady) showUpdatePrompt(found);
                } else {
                    if (settingsVersionStatus != null) {
                        settingsVersionStatus.setText(error == null
                                ? "JARVIS est à jour (" + BuildConfig.VERSION_NAME + ")."
                                : "Vérification impossible : " + error.getMessage());
                    }
                    if (notifyWhenCurrent) {
                        showToast(error == null
                                ? "JARVIS est à jour (" + BuildConfig.VERSION_NAME + ")."
                                : "Vérification GitHub impossible : " + error.getMessage());
                    }
                }
            });
        });
    }

    private void showVersionInfo() {
        if (settingsVersionStatus != null) {
            settingsVersionStatus.setText("Vérification des mises à jour…");
        }
        checkForUpdate(false);
    }

    private void showUpdatePrompt(AppUpdater.Update update) {
        String notes = update.notes == null ? "" : update.notes.trim();
        screenBeforeUpdate = root;
        root = new FrameLayout(this);
        root.setBackgroundColor(BACKGROUND);
        LinearLayout page = vertical();
        page.addView(brandBar("back", view -> dismissUpdateScreen()));

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = vertical();
        content.setPadding(dp(22), dp(28), dp(22), dp(18));

        TextView eyebrow = label("MISE À JOUR DISPONIBLE", 11, ACCENT, Typeface.BOLD);
        eyebrow.setLetterSpacing(0.1f);
        content.addView(eyebrow);
        TextView title = label("JARVIS évolue", 30, TEXT, Typeface.BOLD);
        LinearLayout.LayoutParams titleParams = fullWidth();
        titleParams.topMargin = dp(8);
        content.addView(title, titleParams);
        TextView version = label("Version " + update.version, 15, ACCENT, Typeface.BOLD);
        LinearLayout.LayoutParams versionParams = fullWidth();
        versionParams.topMargin = dp(10);
        content.addView(version, versionParams);
        TextView installed = label("Version installée : " + BuildConfig.VERSION_NAME,
                12, MUTED, Typeface.NORMAL);
        LinearLayout.LayoutParams installedParams = fullWidth();
        installedParams.topMargin = dp(5);
        content.addView(installed, installedParams);

        LinearLayout notesCard = settingsCard();
        LinearLayout.LayoutParams notesCardParams = fullWidth();
        notesCardParams.topMargin = dp(24);
        notesCard.addView(label("Nouveautés et corrections", 15, TEXT, Typeface.BOLD));
        View releaseNotes = MessageRenderer.render(this,
                notes.isEmpty() ? "Améliorations et corrections de stabilité." : notes);
        LinearLayout.LayoutParams notesParams = fullWidth();
        notesParams.topMargin = dp(12);
        notesCard.addView(releaseNotes, notesParams);
        content.addView(notesCard, notesCardParams);

        TextView install = primaryButton("Télécharger et installer");
        LinearLayout.LayoutParams installParams = fullWidth();
        installParams.topMargin = dp(22);
        content.addView(install, installParams);
        install.setOnClickListener(view -> downloadUpdate(update));
        TextView later = textButton("Plus tard");
        later.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams laterParams = fullWidth();
        laterParams.topMargin = dp(10);
        content.addView(later, laterParams);
        later.setOnClickListener(view -> dismissUpdateScreen());
        TextView installNote = label(
                "Android vous demandera de confirmer l’installation. Vos conversations et paramètres restent conservés.",
                11, MUTED, Typeface.NORMAL);
        installNote.setGravity(Gravity.CENTER);
        installNote.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams noteParams = fullWidth();
        noteParams.topMargin = dp(12);
        content.addView(installNote, noteParams);

        scroll.addView(content);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(page, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
    }

    private void dismissUpdateScreen() {
        if (screenBeforeUpdate == null) return;
        root = screenBeforeUpdate;
        screenBeforeUpdate = null;
        setContentView(root);
    }

    private void downloadUpdate(AppUpdater.Update update) {
        showCustomProgress("Mise à jour JARVIS",
                "Téléchargement et vérification de la signature…");
        network.execute(() -> {
            File apk = null;
            Exception failure = null;
            try {
                apk = AppUpdater.downloadAndVerify(this, update);
            } catch (Exception exception) {
                failure = exception;
            }
            File file = apk;
            Exception error = failure;
            runOnMain(() -> {
                dismissCustomModal();
                if (error != null) {
                    showCustomConfirmation("Mise à jour refusée",
                            error.getMessage(), "Fermer", () -> {
                            }, false);
                } else {
                    pendingUpdateFile = file;
                    requestInstallPermissionOrInstall();
                }
            });
        });
    }

    private void requestInstallPermissionOrInstall() {
        if (pendingUpdateFile == null) return;
        if (Build.VERSION.SDK_INT >= 26
                && !getPackageManager().canRequestPackageInstalls()) {
            waitingForInstallPermission = true;
            Intent settings = new Intent(
                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName()));
            startActivityForResult(settings, REQUEST_INSTALL_PERMISSION);
            return;
        }
        installDownloadedUpdate();
    }

    private void installDownloadedUpdate() {
        if (pendingUpdateFile == null || !pendingUpdateFile.isFile()) {
            showToast("Le fichier de mise à jour est introuvable.");
            return;
        }
        try {
            Uri apkUri = AppUpdater.contentUri(this, pendingUpdateFile);
            Intent install = new Intent(Intent.ACTION_INSTALL_PACKAGE)
                    .setData(apkUri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra(Intent.EXTRA_RETURN_RESULT, true);
            startActivityForResult(install, REQUEST_INSTALL_PERMISSION + 1);
        } catch (RuntimeException exception) {
            showToast("Android n’a pas pu ouvrir l’installateur : " + exception.getMessage());
        }
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_ANDROID_CONTROL_NOTIFICATIONS
                && androidControlPermissionPending) {
            androidControlPermissionPending = false;
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                showToast("Autorisez les notifications pour activer le contrôle Android.");
            } else {
                startAndroidControl();
            }
            return;
        }
        if (requestCode == REQUEST_ANDROID_CONTROL_CONTACTS) {
            if (settingsOpen && settingsPermissionStatus != null) {
                settingsPermissionStatus.setText(permissionSummary());
            }
            showToast(grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED
                    ? "Accès aux contacts autorisé."
                    : "L’accès aux contacts reste désactivé.");
            return;
        }
        if (requestCode == REQUEST_ANDROID_CALENDAR) {
            if (settingsOpen && settingsPermissionStatus != null) {
                settingsPermissionStatus.setText(permissionSummary());
            }
            showToast(grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED
                    ? "Accès à l’agenda autorisé. Les comptes synchronisés sur Android sont disponibles."
                    : "L’accès à l’agenda reste désactivé.");
            if (settingsOpen) buildSettingsScreen();
            return;
        }
        if (requestCode != REQUEST_VOICE_PERMISSIONS || !voicePermissionPending) return;
        voicePermissionPending = false;
        if (!hasVoicePermissions()) {
            showVoiceStatus("Le microphone est nécessaire. Autorisez-le dans les paramètres de l’application.",
                    false);
            if (settingsPermissionStatus != null) {
                settingsPermissionStatus.setText(permissionSummary());
            }
            return;
        }
        startVoiceService();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_ATTACH_IMAGES) {
            if (resultCode == RESULT_OK && data != null) receivePickedImages(data);
            return;
        }
        if (requestCode == REQUEST_INSTALL_PERMISSION && waitingForInstallPermission) {
            waitingForInstallPermission = false;
            if (Build.VERSION.SDK_INT >= 26
                    && getPackageManager().canRequestPackageInstalls()) {
                installDownloadedUpdate();
            } else {
                showToast("Autorisez l’installation pour cette application afin de continuer.");
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityVisible = true;
        if (settingsOpen && settingsPermissionStatus != null) {
            settingsPermissionStatus.setText(permissionSummary());
        }
        if (waitingForInstallPermission && Build.VERSION.SDK_INT >= 26
                && getPackageManager().canRequestPackageInstalls()) {
            waitingForInstallPermission = false;
            installDownloadedUpdate();
        }
    }

    @Override
    protected void onPause() {
        activityVisible = false;
        super.onPause();
    }

    private void showSettings() {
        settingsOpen = true;
        chatOpen = false;
        adminScreenOpen = false;
        mainHandler.removeCallbacks(adminMetricsRefresh);
        mainHandler.removeCallbacks(statsRefresh);
        buildSettingsScreen();
    }

    private void showAdminScreen() {
        if (!"admin".equals(currentRole)) {
            showToast("Accès réservé à l’administrateur.");
            return;
        }
        settingsOpen = true;
        chatOpen = false;
        adminScreenOpen = true;
        mainHandler.removeCallbacks(adminMetricsRefresh);
        mainHandler.removeCallbacks(statsRefresh);
        root = new FrameLayout(this);
        root.setBackgroundColor(BACKGROUND);
        LinearLayout page = vertical();
        page.addView(brandBar("close", view -> showSettings()));
        TextView loading = label("Chargement du serveur…", 14, MUTED, Typeface.NORMAL);
        loading.setGravity(Gravity.CENTER);
        page.addView(loading, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(page, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        network.execute(() -> {
            try {
                JSONArray users = api.getAdminUsers();
                JSONObject metrics = api.getAdminServerMetrics();
                runOnMain(() -> {
                    if (!adminScreenOpen) return;
                    buildAdminScreen(users, metrics);
                    mainHandler.postDelayed(adminMetricsRefresh, 5_000);
                });
            } catch (Exception exception) {
                runOnMain(() -> {
                    adminScreenOpen = false;
                    showSettings();
                    showToast(exception.getMessage());
                });
            }
        });
    }

    private void buildAdminScreen(JSONArray users, JSONObject metrics) {
        root = new FrameLayout(this);
        root.setBackgroundColor(BACKGROUND);
        LinearLayout page = vertical();
        adminServerStatus = null;
        adminServerIdentity = null;
        adminCpuValue = null;
        adminRamValue = null;
        adminGpuValue = null;
        adminVramValue = null;
        adminDiskValue = null;
        adminTemperatureValue = null;
        adminUptimeValue = null;
        adminPingValue = null;
        adminHistoryGraph = null;
        page.addView(brandBar("close", view -> showSettings()));
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = vertical();
        content.setPadding(dp(20), dp(15), dp(20), dp(28));

        TextView title = label("Administration", 27, TEXT, Typeface.BOLD);
        content.addView(title);
        addServerDashboard(content, metrics);
        TextView subtitle = label(
                users.length() + " compte" + (users.length() == 1 ? "" : "s") + " JARVIS",
                13, MUTED, Typeface.NORMAL);
        LinearLayout.LayoutParams subtitleParams = fullWidth();
        subtitleParams.topMargin = dp(5);
        content.addView(subtitle, subtitleParams);

        if (users.length() == 0) {
            TextView empty = label("Aucun compte disponible.", 13, MUTED, Typeface.NORMAL);
            LinearLayout.LayoutParams emptyParams = fullWidth();
            emptyParams.topMargin = dp(20);
            content.addView(empty, emptyParams);
        }
        for (int index = 0; index < users.length(); index++) {
            JSONObject user = users.optJSONObject(index);
            if (user == null) continue;
            int userId = user.optInt("id", -1);
            String email = user.optString("email", "Compte");
            String role = user.optString("role", "user");
            boolean online = user.optBoolean("is_online");
            LinearLayout card = settingsCard();
            LinearLayout.LayoutParams cardParams = fullWidth();
            cardParams.topMargin = dp(12);
            content.addView(card, cardParams);

            TextView identity = label(
                    (online ? "●  " : "○  ") + email,
                    14, online ? 0xff70dc9c : TEXT, Typeface.BOLD);
            card.addView(identity);
            TextView stats = label(
                    (role.equals("admin") ? "Administrateur" : "Utilisateur")
                            + " · " + user.optInt("conversation_count") + " conversations"
                            + " · " + user.optInt("message_count") + " messages",
                    12, MUTED, Typeface.NORMAL);
            LinearLayout.LayoutParams statsParams = fullWidth();
            statsParams.topMargin = dp(5);
            card.addView(stats, statsParams);

            if (userId != currentUserId) {
                String nextRole = role.equals("admin") ? "user" : "admin";
                addSettingsAction(
                        card,
                        role.equals("admin") ? "Rétrograder en utilisateur" : "Donner les droits admin",
                        view -> changeAdminRole(userId, nextRole),
                        false);
                addSettingsAction(
                        card,
                        "Supprimer le compte",
                        view -> showCustomConfirmation(
                                "Supprimer ce compte ?",
                                email + " et ses conversations seront supprimés.",
                                "Supprimer",
                                () -> deleteAdminUser(userId),
                                true),
                        true);
            }
        }

        scroll.addView(content);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(page, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
    }

    private void addServerDashboard(LinearLayout content, JSONObject response) {
        addSettingsHeading(content, "SERVEUR JARVIS · ACTUALISATION EN DIRECT");
        LinearLayout dashboard = settingsCard();
        LinearLayout.LayoutParams cardParams = fullWidth();
        cardParams.topMargin = dp(8);
        content.addView(dashboard, cardParams);

        adminServerIdentity = label("Connexion au serveur…", 13, MUTED, Typeface.NORMAL);
        dashboard.addView(adminServerIdentity);
        LinearLayout firstRow = new LinearLayout(this);
        firstRow.setOrientation(LinearLayout.HORIZONTAL);
        firstRow.setPadding(0, dp(18), 0, 0);
        dashboard.addView(firstRow, fullWidth());
        adminCpuValue = addServerMetricCell(firstRow, "CPU", "--");
        adminRamValue = addServerMetricCell(firstRow, "MÉMOIRE", "--");

        LinearLayout secondRow = new LinearLayout(this);
        secondRow.setOrientation(LinearLayout.HORIZONTAL);
        secondRow.setPadding(0, dp(14), 0, 0);
        dashboard.addView(secondRow, fullWidth());
        adminGpuValue = addServerMetricCell(secondRow, "GPU", "--");
        adminVramValue = addServerMetricCell(secondRow, "VRAM", "--");

        LinearLayout thirdRow = new LinearLayout(this);
        thirdRow.setOrientation(LinearLayout.HORIZONTAL);
        thirdRow.setPadding(0, dp(14), 0, 0);
        dashboard.addView(thirdRow, fullWidth());
        adminDiskValue = addServerMetricCell(thirdRow, "DISQUE", "--");
        adminTemperatureValue = addServerMetricCell(thirdRow, "TEMPÉRATURE GPU", "--");

        LinearLayout fourthRow = new LinearLayout(this);
        fourthRow.setOrientation(LinearLayout.HORIZONTAL);
        fourthRow.setPadding(0, dp(14), 0, 0);
        dashboard.addView(fourthRow, fullWidth());
        adminUptimeValue = addServerMetricCell(fourthRow, "DISPONIBILITÉ", "--");
        adminPingValue = addServerMetricCell(fourthRow, "LATENCE HTTP", "--");

        TextView chartTitle = label("Charge du serveur · dernières mesures", 13, TEXT,
                Typeface.BOLD);
        LinearLayout.LayoutParams chartTitleParams = fullWidth();
        chartTitleParams.topMargin = dp(22);
        dashboard.addView(chartTitle, chartTitleParams);
        adminHistoryGraph = new ServerHistoryGraph(this, adminHistory);
        LinearLayout.LayoutParams graphParams = fullWidth();
        graphParams.height = dp(150);
        dashboard.addView(adminHistoryGraph, graphParams);
        LinearLayout legend = horizontal();
        legend.setGravity(Gravity.CENTER_VERTICAL);
        addServerLegendItem(legend, "CPU", 0xff70d6ff);
        addServerLegendItem(legend, "RAM", 0xffb796ff);
        addServerLegendItem(legend, "GPU", 0xffffb86b);
        dashboard.addView(legend, fullWidth());
        adminServerStatus = label("Connexion sécurisée · métriques protégées par le rôle admin",
                11, MUTED, Typeface.NORMAL);
        LinearLayout.LayoutParams statusParams = fullWidth();
        statusParams.topMargin = dp(12);
        dashboard.addView(adminServerStatus, statusParams);
        updateAdminMetrics(response, 0);
    }

    private void addServerLegendItem(LinearLayout row, String name, int color) {
        View dot = new View(this);
        GradientDrawable marker = new GradientDrawable();
        marker.setShape(GradientDrawable.OVAL);
        marker.setColor(color);
        dot.setBackground(marker);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(7), dp(7));
        dotParams.rightMargin = dp(5);
        row.addView(dot, dotParams);
        TextView label = label(name, 10, MUTED, Typeface.NORMAL);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(-2, -2);
        labelParams.rightMargin = dp(16);
        row.addView(label, labelParams);
    }

    private TextView addServerMetricCell(LinearLayout row, String title, String initialValue) {
        LinearLayout cell = vertical();
        TextView caption = label(title, 9, MUTED, Typeface.BOLD);
        caption.setLetterSpacing(0.06f);
        cell.addView(caption, fullWidth());
        TextView value = label(initialValue, 18, TEXT, Typeface.BOLD);
        LinearLayout.LayoutParams valueParams = fullWidth();
        valueParams.topMargin = dp(4);
        cell.addView(value, valueParams);
        LinearLayout.LayoutParams cellParams = new LinearLayout.LayoutParams(0, -2, 1);
        row.addView(cell, cellParams);
        return value;
    }

    private void updateAdminMetrics(JSONObject response, long roundTripMs) {
        if (response == null || !adminScreenOpen) return;
        JSONObject metrics = response.optJSONObject("metrics");
        if (metrics == null) return;
        String hostname = metrics.optString("hostname", "JARVIS");
        String os = metrics.optString("operating_system", "Système inconnu");
        if (adminServerIdentity != null) {
            adminServerIdentity.setText(hostname + " · " + os + " · "
                    + metrics.optInt("cpu_logical_cores") + " cœurs logiques");
        }
        setAdminMetric(adminCpuValue, metricPercent(metrics, "cpu_percent"));
        setAdminMetric(adminRamValue, metricPercent(metrics, "ram_percent"),
                metricSize(metrics, "ram_used_gb") + " / " + metricSize(metrics, "ram_total_gb"));
        String gpuName = metrics.optString("gpu_name", "");
        setAdminMetric(adminGpuValue, gpuName.isEmpty() || "null".equals(gpuName)
                ? "Non détecté" : gpuName);
        setAdminMetric(adminVramValue,
                metricSize(metrics, "vram_used_gb") + " / " + metricSize(metrics, "vram_total_gb"));
        setAdminMetric(adminDiskValue, metricPercent(metrics, "disk_percent"),
                metricSize(metrics, "disk_used_gb") + " / " + metricSize(metrics, "disk_total_gb"));
        setAdminMetric(adminTemperatureValue, metrics.isNull("gpu_temperature_c")
                ? "—" : String.format(Locale.getDefault(), "%.0f °C",
                        metrics.optDouble("gpu_temperature_c")));
        setAdminMetric(adminUptimeValue, formatUptime(metrics.optLong("uptime_seconds")));
        setAdminMetric(adminPingValue, roundTripMs <= 0 ? "—" : roundTripMs + " ms");
        double gpuLoad = metrics.isNull("gpu_percent") ? -1 : metrics.optDouble("gpu_percent", -1);
        adminHistory.addLast(new ServerSample(
                metrics.optDouble("cpu_percent", 0),
                metrics.optDouble("ram_percent", 0),
                gpuLoad));
        while (adminHistory.size() > 60) adminHistory.removeFirst();
        if (adminHistoryGraph != null) adminHistoryGraph.invalidate();
        if (adminServerStatus != null) {
            String sampledAt = new java.text.SimpleDateFormat(
                    "HH:mm", Locale.getDefault()).format(new java.util.Date());
            adminServerStatus.setText("En direct · mesuré à "
                    + sampledAt);
            adminServerStatus.setTextColor(0xff70dc9c);
        }
    }

    private void setAdminMetric(TextView view, String value) {
        setAdminMetric(view, value, null);
    }

    private void setAdminMetric(TextView view, String value, String detail) {
        if (view == null) return;
        view.setText(value + (detail == null || detail.isEmpty() ? "" : "\n" + detail));
    }

    private String metricPercent(JSONObject metrics, String key) {
        return metrics.isNull(key) ? "—" : String.format(
                Locale.getDefault(), "%.0f%%", metrics.optDouble(key));
    }

    private String metricSize(JSONObject metrics, String key) {
        return metrics.isNull(key) ? "—" : String.format(
                Locale.getDefault(), "%.1f GB", metrics.optDouble(key));
    }

    private String formatUptime(long seconds) {
        long days = seconds / 86_400;
        long hours = (seconds % 86_400) / 3_600;
        long minutes = (seconds % 3_600) / 60;
        return days > 0 ? days + " j " + hours + " h"
                : hours > 0 ? hours + " h " + minutes + " min" : minutes + " min";
    }

    private void changeAdminRole(int userId, String role) {
        network.execute(() -> {
            try {
                api.updateUserRole(userId, role);
                JSONArray users = api.getAdminUsers();
                JSONObject metrics = api.getAdminServerMetrics();
                runOnMain(() -> buildAdminScreen(users, metrics));
            } catch (Exception exception) {
                runOnMain(() -> showToast(exception.getMessage()));
            }
        });
    }

    private void deleteAdminUser(int userId) {
        network.execute(() -> {
            try {
                api.deleteUserAccount(userId);
                JSONArray users = api.getAdminUsers();
                JSONObject metrics = api.getAdminServerMetrics();
                runOnMain(() -> buildAdminScreen(users, metrics));
            } catch (Exception exception) {
                runOnMain(() -> showToast(exception.getMessage()));
            }
        });
    }

    private void buildSettingsScreen() {
        settingsOpen = true;
        chatOpen = false;
        root = new FrameLayout(this);
        root.setBackgroundColor(BACKGROUND);
        LinearLayout page = vertical();
        page.addView(brandBar("close", view -> returnToChat(view)));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        LinearLayout content = vertical();
        content.setPadding(dp(20), dp(15), dp(20), dp(30));

        TextView title = label("Paramètres", 28, TEXT, Typeface.BOLD);
        content.addView(title);
        TextView subtitle = label("Votre compte, votre connexion et votre expérience JARVIS.",
                13, MUTED, Typeface.NORMAL);
        LinearLayout.LayoutParams subtitleParams = fullWidth();
        subtitleParams.topMargin = dp(6);
        content.addView(subtitle, subtitleParams);

        if ("admin".equals(currentRole)) {
            addSettingsHeading(content, "ADMINISTRATION");
            LinearLayout adminCard = settingsCard();
            adminCard.addView(label("État du serveur JARVIS", 15, TEXT, Typeface.BOLD));
            TextView adminDescription = label(
                    "CPU, mémoire, GPU, stockage, latence et historique en direct.",
                    12, MUTED, Typeface.NORMAL);
            LinearLayout.LayoutParams adminDescriptionParams = fullWidth();
            adminDescriptionParams.topMargin = dp(5);
            adminCard.addView(adminDescription, adminDescriptionParams);
            addSettingsAction(adminCard, "Ouvrir le tableau de bord",
                    view -> showAdminScreen(), false);
            content.addView(adminCard, fullWidth());
        }

        addSettingsHeading(content, "APPLICATIONS DU TÉLÉPHONE");
        LinearLayout apps = settingsCard();
        apps.addView(label("Applications installées", 15, TEXT, Typeface.BOLD));
        TextView appsDescription = label(
                "Parcourez et ouvrez les applications installées. Les actions dans une app "
                        + "dépendent de ses intents Android ou de son API officielle.",
                12, MUTED, Typeface.NORMAL);
        LinearLayout.LayoutParams appsDescriptionParams = fullWidth();
        appsDescriptionParams.topMargin = dp(5);
        apps.addView(appsDescription, appsDescriptionParams);
        addSettingsAction(
                apps, "Ouvrir les applications", view -> showAndroidAppsScreen(), false);
        content.addView(apps, fullWidth());

        addSettingsHeading(content, "COMPTE");
        LinearLayout account = settingsCard();
        account.addView(label(currentEmail.isEmpty() ? "Compte JARVIS" : currentEmail,
                15, TEXT, Typeface.BOLD));
        TextView accountDescription = label("Compte utilisé pour synchroniser vos conversations.",
                12, MUTED, Typeface.NORMAL);
        LinearLayout.LayoutParams accountDescriptionParams = fullWidth();
        accountDescriptionParams.topMargin = dp(5);
        account.addView(accountDescription, accountDescriptionParams);
        addSettingsAction(account, "Se déconnecter", view -> logout(), true);
        content.addView(account, fullWidth());

        addSettingsHeading(content, "INTÉGRATIONS");
        LinearLayout integrations = settingsCard();
        integrations.addView(label("Agenda du téléphone", 15, TEXT, Typeface.BOLD));
        TextView calendarDescription = label(
                "Utilise les calendriers déjà synchronisés sur Android. Les événements ne sont "
                        + "lus qu’après votre autorisation; le résultat est transmis au serveur "
                        + "JARVIS via HTTPS pour répondre.",
                12, MUTED, Typeface.NORMAL);
        LinearLayout.LayoutParams calendarDescriptionParams = fullWidth();
        calendarDescriptionParams.topMargin = dp(5);
        integrations.addView(calendarDescription, calendarDescriptionParams);
        addSettingsAction(
                integrations,
                checkSelfPermission(android.Manifest.permission.READ_CALENDAR)
                        == PackageManager.PERMISSION_GRANTED
                        ? "Accès à l’agenda autorisé"
                        : "Lier l’agenda Android",
                view -> requestAndroidCalendarPermission(),
                false);
        TextView spotifyHeading = label("Compte Spotify", 15, TEXT, Typeface.BOLD);
        LinearLayout.LayoutParams spotifyHeadingParams = fullWidth();
        spotifyHeadingParams.topMargin = dp(15);
        integrations.addView(spotifyHeading, spotifyHeadingParams);
        String spotifyDescription = "L’API Spotify peut démarrer un titre ou vos titres enregistrés. "
                + "La lecture distante nécessite Spotify Premium et un identifiant client Spotify.";
        TextView spotifyNote = label(spotifyDescription, 12, MUTED, Typeface.NORMAL);
        LinearLayout.LayoutParams spotifyNoteParams = fullWidth();
        spotifyNoteParams.topMargin = dp(5);
        integrations.addView(spotifyNote, spotifyNoteParams);
        boolean spotifyConnected = SpotifyIntegration.isConnected(this);
        String spotifyClientId = SpotifyIntegration.clientId(this);
        if (spotifyConnected) {
            TextView accountStatus = label(
                    "Compte Spotify connecté",
                    12, ACCENT, Typeface.NORMAL);
            LinearLayout.LayoutParams accountStatusParams = fullWidth();
            accountStatusParams.topMargin = dp(8);
            integrations.addView(accountStatus, accountStatusParams);
            addSettingsAction(
                    integrations, "Dissocier Spotify",
                    view -> showSpotifyDisconnectConfirmation(), true);
        }
        addSettingsAction(
                integrations,
                spotifyClientId.isEmpty()
                        ? "Configurer le Client ID Spotify"
                        : "Modifier le Client ID Spotify",
                view -> showSpotifyClientIdEditor(),
                false);
        if (!spotifyConnected && !spotifyClientId.isEmpty()) {
            addSettingsAction(
                    integrations,
                    "Lier mon compte Spotify",
                    view -> beginSpotifyAuthorization(),
                    true);
        }
        if (!spotifyClientId.isEmpty() || !spotifyConnected) {
            TextView redirect = label(
                    "Dans votre application Spotify Developer, ajoutez cette Redirect URI "
                            + "de boucle locale : " + SpotifyIntegration.REDIRECT_URI
                            + " (JARVIS choisit le port local au moment de la connexion).",
                    11, MUTED, Typeface.NORMAL);
            redirect.setTextIsSelectable(true);
            LinearLayout.LayoutParams redirectParams = fullWidth();
            redirectParams.topMargin = dp(7);
            integrations.addView(redirect, redirectParams);
        }
        content.addView(integrations, fullWidth());

        addSettingsHeading(content, "CONNEXION");
        LinearLayout server = settingsCard();
        server.addView(label("Serveur JARVIS", 15, TEXT, Typeface.BOLD));
        TextView serverAddress = label(api.getServerUrl(), 12, MUTED, Typeface.NORMAL);
        serverAddress.setTextIsSelectable(true);
        serverAddress.setPadding(0, dp(6), 0, dp(2));
        server.addView(serverAddress, fullWidth());
        addSettingsAction(server, "Modifier l’adresse du serveur", view -> showServerSetup(""), false);
        content.addView(server, fullWidth());

        addSettingsHeading(content, "CONTRÔLE ANDROID");
        LinearLayout deviceControl = settingsCard();
        deviceControl.addView(label(
                "Commandes à distance autorisées", 15, TEXT, Typeface.BOLD));
        androidDeviceStatus = label(
                api.isAndroidDeviceControlEnabled()
                        ? "Connexion au téléphone…"
                        : "Désactivé · les commandes ne sont pas exécutées en arrière-plan.",
                12, MUTED, Typeface.NORMAL);
        LinearLayout.LayoutParams deviceStatusParams = fullWidth();
        deviceStatusParams.topMargin = dp(6);
        deviceControl.addView(androidDeviceStatus, deviceStatusParams);
        TextView mediaAccessNote = label(
                "L’accès aux notifications est requis par Android pour piloter une session "
                        + "multimédia active. JARVIS ne transmet pas le contenu de vos notifications.",
                11, MUTED, Typeface.NORMAL);
        LinearLayout.LayoutParams mediaAccessNoteParams = fullWidth();
        mediaAccessNoteParams.topMargin = dp(8);
        deviceControl.addView(mediaAccessNote, mediaAccessNoteParams);
        addSettingsAction(
                deviceControl,
                api.isAndroidDeviceControlEnabled()
                        ? "Désactiver le contrôle Android"
                        : "Activer le contrôle Android",
                view -> toggleAndroidControl(),
                api.isAndroidDeviceControlEnabled());
        addSettingsAction(
                deviceControl,
                MediaSessionControlService.hasAccess(this)
                        ? "Accès au contrôle multimédia activé"
                        : "Autoriser le contrôle réel du lecteur multimédia",
                view -> openMediaControlSettings(),
                false);
        addSettingsAction(
                deviceControl,
                checkSelfPermission(android.Manifest.permission.READ_CONTACTS)
                        == PackageManager.PERMISSION_GRANTED
                        ? "Autorisation Contacts activée"
                        : "Autoriser Contacts pour préparer un appel",
                view -> requestAndroidContactsPermission(),
                false);
        addSettingsAction(
                deviceControl,
                "Configurer Accessibilité (verrouillage/capture)",
                view -> requestAndroidLockPermission(),
                false);
        content.addView(deviceControl, fullWidth());
        refreshAndroidDeviceStatus();

        addSettingsHeading(content, "VOIX");
        LinearLayout voice = settingsCard();
        voice.addView(label("Dialogue vocal continu", 15, TEXT, Typeface.BOLD));
        settingsVoiceStatus = label("Démarrage à la demande · micro visible en continu",
                12, MUTED, Typeface.NORMAL);
        LinearLayout.LayoutParams voiceStatusParams = fullWidth();
        voiceStatusParams.topMargin = dp(5);
        voice.addView(settingsVoiceStatus, voiceStatusParams);
        TextView voiceNote = label(
                "Touchez le micro une fois pour démarrer. Le microphone se met en pause pendant "
                        + "la réponse vocale afin que JARVIS ne s’entende pas lui-même; parlez "
                        + "après la fin de sa réponse. « Terminer le dialogue » arrête l’écoute.",
                11, MUTED, Typeface.NORMAL);
        voiceNote.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams voiceNoteParams = fullWidth();
        voiceNoteParams.topMargin = dp(9);
        voice.addView(voiceNote, voiceNoteParams);
        content.addView(voice, fullWidth());

        addSettingsHeading(content, "AUTORISATIONS");
        LinearLayout permissions = settingsCard();
        settingsPermissionStatus = label(permissionSummary(), 12, MUTED, Typeface.NORMAL);
        settingsPermissionStatus.setLineSpacing(dp(3), 1f);
        permissions.addView(settingsPermissionStatus, fullWidth());
        addSettingsAction(permissions, "Gérer les autorisations", view -> openAppPermissions(), false);
        content.addView(permissions, fullWidth());

        addSettingsHeading(content, "APPLICATION");
        LinearLayout version = settingsCard();
        version.addView(label("JARVIS Android " + BuildConfig.VERSION_NAME, 15, TEXT, Typeface.BOLD));
        settingsVersionStatus = label(availableUpdate == null
                        ? "Mise à jour automatique vérifiée au démarrage."
                        : "Version " + availableUpdate.version + " disponible.",
                12, MUTED, Typeface.NORMAL);
        LinearLayout.LayoutParams versionStatusParams = fullWidth();
        versionStatusParams.topMargin = dp(5);
        version.addView(settingsVersionStatus, versionStatusParams);
        addSettingsAction(version, "Vérifier les mises à jour", view -> showVersionInfo(), false);
        if (availableUpdate != null) {
            addSettingsAction(version, "Installer " + availableUpdate.version,
                    view -> downloadUpdate(availableUpdate), true);
        }
        content.addView(version, fullWidth());

        scroll.addView(content);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(page, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
    }

    private void showAndroidAppsScreen() {
        settingsOpen = true;
        chatOpen = false;
        mainHandler.removeCallbacks(statsRefresh);
        buildAndroidAppsScreen();
    }

    private void buildAndroidAppsScreen() {
        root = new FrameLayout(this);
        root.setBackgroundColor(BACKGROUND);
        LinearLayout page = vertical();
        page.addView(brandBar("close", view -> showSettings()));

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = vertical();
        content.setPadding(dp(20), dp(12), dp(20), dp(30));
        content.addView(label("Applications", 28, TEXT, Typeface.BOLD));
        TextView explanation = label(
                "JARVIS peut ouvrir les applications lançables. Une recherche ou une action "
                        + "dans une app n’est possible que si celle-ci expose une intégration "
                        + "Android; les actions sensibles restent à confirmer.",
                13, MUTED, Typeface.NORMAL);
        LinearLayout.LayoutParams explanationParams = fullWidth();
        explanationParams.topMargin = dp(6);
        content.addView(explanation, explanationParams);

        EditText search = new EditText(this);
        search.setSingleLine(true);
        search.setHint("Rechercher une application");
        search.setTextColor(TEXT);
        search.setHintTextColor(MUTED);
        search.setPadding(dp(14), 0, dp(14), 0);
        search.setBackground(roundRect(SURFACE, BORDER, 14));
        LinearLayout.LayoutParams searchParams = fullWidth();
        searchParams.topMargin = dp(16);
        searchParams.height = dp(50);
        content.addView(search, searchParams);

        LinearLayout appList = vertical();
        LinearLayout.LayoutParams listParams = fullWidth();
        listParams.topMargin = dp(12);
        content.addView(appList, listParams);
        List<AndroidAppEntry> installedApps = getInstalledAndroidApps();
        Runnable renderApps = () -> renderAndroidApps(appList, installedApps, search.getText().toString());
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence value, int start, int count, int after) { }

            @Override
            public void onTextChanged(CharSequence value, int start, int before, int count) {
                renderApps.run();
            }

            @Override
            public void afterTextChanged(Editable value) { }
        });
        renderApps.run();
        scroll.addView(content);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(page, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
    }

    private List<AndroidAppEntry> getInstalledAndroidApps() {
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        LinkedHashMap<String, AndroidAppEntry> uniqueApps = new LinkedHashMap<>();
        for (ResolveInfo resolved : getPackageManager().queryIntentActivities(launcher, 0)) {
            String packageName = resolved.activityInfo.packageName;
            if (uniqueApps.containsKey(packageName)) continue;
            CharSequence appLabel = resolved.loadLabel(getPackageManager());
            uniqueApps.put(packageName, new AndroidAppEntry(
                    packageName,
                    appLabel == null ? packageName : appLabel.toString(),
                    resolved.loadIcon(getPackageManager())));
        }
        ArrayList<AndroidAppEntry> apps = new ArrayList<>(uniqueApps.values());
        apps.sort((left, right) -> left.label.compareToIgnoreCase(right.label));
        return apps;
    }

    private void renderAndroidApps(
            LinearLayout container, List<AndroidAppEntry> apps, String filter) {
        container.removeAllViews();
        String normalizedFilter = filter.trim().toLowerCase(Locale.ROOT);
        int shown = 0;
        for (AndroidAppEntry app : apps) {
            if (!app.label.toLowerCase(Locale.ROOT).contains(normalizedFilter)
                    && !app.packageName.toLowerCase(Locale.ROOT).contains(normalizedFilter)) {
                continue;
            }
            shown++;
            String capability = app.integrationCapability();
            String selectedPackage = capability.isEmpty()
                    ? "" : api.getAndroidAppIntegration(capability);
            boolean linked = app.packageName.equals(selectedPackage);
            LinearLayout card = settingsCard();
            LinearLayout heading = horizontal();
            heading.setGravity(Gravity.CENTER_VERTICAL);
            ImageView icon = new ImageView(this);
            icon.setImageDrawable(app.icon);
            heading.addView(icon, new LinearLayout.LayoutParams(dp(42), dp(42)));
            LinearLayout nameBox = vertical();
            nameBox.setPadding(dp(12), 0, 0, 0);
            nameBox.addView(label(app.label, 15, TEXT, Typeface.BOLD));
            TextView packageLabel = label(app.packageName, 10, MUTED, Typeface.NORMAL);
            packageLabel.setSingleLine(true);
            packageLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
            nameBox.addView(packageLabel, fullWidth());
            heading.addView(nameBox, new LinearLayout.LayoutParams(0, -2, 1));
            card.addView(heading, fullWidth());

            TextView feature = label(
                    capability.isEmpty() ? "Ouverture de l’application"
                            : "Intégration " + (capability.equals("music")
                                    ? "lecteur musical" : "recherche Web")
                                    + (linked ? " · liée à JARVIS" : ""),
                    11, linked ? ACCENT : MUTED, Typeface.NORMAL);
            LinearLayout.LayoutParams featureParams = fullWidth();
            featureParams.topMargin = dp(7);
            card.addView(feature, featureParams);
            addSettingsAction(card, "Ouvrir", view -> openInstalledApp(app), false);
            if (!capability.isEmpty()) {
                addSettingsAction(
                        card,
                        linked ? "Délier de JARVIS"
                                : "Lier comme " + (capability.equals("music")
                                        ? "lecteur musical" : "navigateur de recherche"),
                        view -> {
                            api.setAndroidAppIntegration(
                                    capability, linked ? "" : app.packageName);
                            renderAndroidApps(container, apps, filter);
                        },
                        linked);
            }
            LinearLayout.LayoutParams cardParams = fullWidth();
            cardParams.bottomMargin = dp(9);
            container.addView(card, cardParams);
        }
        if (shown == 0) {
            container.addView(label(
                    apps.isEmpty()
                            ? "Aucune application lançable n’a été trouvée."
                            : "Aucune application ne correspond à cette recherche.",
                    13, MUTED, Typeface.NORMAL));
        }
    }

    private void openInstalledApp(AndroidAppEntry app) {
        Intent launch = getPackageManager().getLaunchIntentForPackage(app.packageName);
        if (launch == null) {
            showToast("Android ne fournit pas de lancement pour " + app.label + ".");
            return;
        }
        try {
            startActivity(launch);
        } catch (RuntimeException exception) {
            showToast("Impossible d’ouvrir " + app.label + " : " + exception.getMessage());
        }
    }

    private static final class AndroidAppEntry {
        final String packageName;
        final String label;
        final android.graphics.drawable.Drawable icon;

        AndroidAppEntry(
                String packageName, String label, android.graphics.drawable.Drawable icon) {
            this.packageName = packageName;
            this.label = label;
            this.icon = icon;
        }

        String integrationCapability() {
            if (packageName.equals("com.spotify.music")
                    || packageName.equals("com.google.android.apps.youtube.music")) {
                return "music";
            }
            if (packageName.equals("com.android.chrome")
                    || packageName.equals("com.chrome.beta")
                    || packageName.equals("org.mozilla.firefox")
                    || packageName.equals("com.microsoft.emmx")
                    || packageName.equals("com.brave.browser")) {
                return "search";
            }
            return "";
        }
    }

    private void addSettingsHeading(LinearLayout parent, String value) {
        TextView heading = label(value, 10, MUTED, Typeface.BOLD);
        heading.setLetterSpacing(0.1f);
        LinearLayout.LayoutParams params = fullWidth();
        params.topMargin = dp(24);
        params.bottomMargin = dp(8);
        parent.addView(heading, params);
    }

    private LinearLayout settingsCard() {
        LinearLayout card = vertical();
        card.setPadding(dp(15), dp(14), dp(15), dp(14));
        card.setBackground(roundRect(SURFACE, BORDER, 16));
        return card;
    }

    private void addSettingsAction(
            LinearLayout parent, String title, View.OnClickListener action, boolean destructive) {
        TextView button = textButton(title);
        button.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        button.setPadding(dp(2), 0, dp(2), 0);
        button.setTextColor(destructive ? ERROR : ACCENT);
        LinearLayout.LayoutParams params = fullWidth();
        params.topMargin = dp(10);
        parent.addView(button, params);
        button.setOnClickListener(action);
    }

    private String permissionSummary() {
        String microphone = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED ? "Microphone : autorisé" : "Microphone : refusé";
        String notifications = Build.VERSION.SDK_INT < 33
                || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED
                ? "Notifications : autorisées" : "Notifications : refusées";
        String contacts = checkSelfPermission(android.Manifest.permission.READ_CONTACTS)
                == PackageManager.PERMISSION_GRANTED
                ? "Contacts : autorisés" : "Contacts : non autorisés";
        String calendar = checkSelfPermission(android.Manifest.permission.READ_CALENDAR)
                == PackageManager.PERMISSION_GRANTED
                ? "Agenda : autorisé" : "Agenda : non autorisé";
        return microphone + "\n" + notifications + "\n" + contacts + "\n" + calendar;
    }

    private void requestAndroidCalendarPermission() {
        if (checkSelfPermission(android.Manifest.permission.READ_CALENDAR)
                == PackageManager.PERMISSION_GRANTED) {
            showToast("L’accès à l’agenda est déjà autorisé.");
            return;
        }
        showCustomConfirmation(
                "Lier l’agenda Android",
                "JARVIS lira les événements des calendriers synchronisés sur ce téléphone "
                        + "uniquement lorsque vous posez une question sur votre planning. "
                        + "Le résultat sera transmis au serveur JARVIS via HTTPS; aucune "
                        + "modification ne sera effectuée.",
                "Autoriser",
                () -> requestPermissions(
                        new String[] {android.Manifest.permission.READ_CALENDAR},
                        REQUEST_ANDROID_CALENDAR),
                false);
    }

    private void showSpotifyClientIdEditor() {
        EditText editor = editField(
                "Identifiant client Spotify",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        editor.setSingleLine(true);
        String current = SpotifyIntegration.clientId(this);
        if (!current.isEmpty()) editor.setText(current);
        showCustomEditor("Identifiant client Spotify", editor, "Enregistrer", () -> {
            try {
                SpotifyIntegration.setClientId(this, editor.getText().toString());
                dismissCustomModal();
                buildSettingsScreen();
                showToast("Client ID Spotify enregistré. Vous pouvez maintenant lier votre compte.");
            } catch (IllegalArgumentException exception) {
                if (customModalError != null) {
                    customModalError.setText(exception.getMessage());
                    customModalError.setVisibility(View.VISIBLE);
                }
            }
        });
    }

    private void beginSpotifyAuthorization() {
        try {
            Uri authorization = SpotifyIntegration.authorizationUri(
                    this, this::finishSpotifyAuthorization);
            startActivity(new Intent(Intent.ACTION_VIEW, authorization));
        } catch (Exception exception) {
            SpotifyIntegration.cancelAuthorization(this);
            showToast("Impossible d’ouvrir l’autorisation Spotify : "
                    + exception.getMessage());
        }
    }

    private void showSpotifyDisconnectConfirmation() {
        showCustomConfirmation(
                "Dissocier Spotify",
                "JARVIS supprimera les jetons chiffrés de cet appareil. Votre compte Spotify "
                        + "et vos playlists ne seront pas modifiés.",
                "Dissocier",
                () -> {
                    SpotifyIntegration.disconnect(this);
                    buildSettingsScreen();
                },
                true);
    }

    private void toggleAndroidControl() {
        if (api.isAndroidDeviceControlEnabled()) {
            Intent stop = new Intent(this, AndroidControlService.class)
                    .setAction(AndroidControlService.ACTION_DISABLE);
            startService(stop);
            api.setAndroidDeviceControlEnabled(false);
            api.setAndroidDeviceControlStatus("Contrôle Android désactivé.");
            showSettings();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            androidControlPermissionPending = true;
            requestPermissions(
                    new String[] {android.Manifest.permission.POST_NOTIFICATIONS},
                    REQUEST_ANDROID_CONTROL_NOTIFICATIONS);
            return;
        }
        startAndroidControl();
    }

    private void startAndroidControl() {
        Intent start = new Intent(this, AndroidControlService.class)
                .setAction(AndroidControlService.ACTION_ENABLE);
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(start);
            else startService(start);
            api.setAndroidDeviceControlEnabled(true);
            api.setAndroidDeviceControlStatus("Connexion au serveur JARVIS en cours.");
            showSettings();
            showToast("Contrôle Android activé. La notification JARVIS reste visible.");
        } catch (RuntimeException exception) {
            api.setAndroidDeviceControlEnabled(false);
            showToast("Android a refusé le service en arrière-plan : " + exception.getMessage());
        }
    }

    private void requestAndroidContactsPermission() {
        if (checkSelfPermission(android.Manifest.permission.READ_CONTACTS)
                == PackageManager.PERMISSION_GRANTED) {
            showToast("L’accès aux contacts est déjà autorisé.");
            return;
        }
        showCustomConfirmation(
                "Autoriser les contacts",
                "JARVIS utilise cette autorisation uniquement pour trouver un numéro demandé "
                        + "et ouvrir le composeur. L’appel nécessite toujours votre confirmation.",
                "Continuer",
                () -> requestPermissions(
                        new String[] {android.Manifest.permission.READ_CONTACTS},
                        REQUEST_ANDROID_CONTROL_CONTACTS),
                false);
    }

    private void requestAndroidLockPermission() {
        showCustomConfirmation(
                "Actions système Android",
                "Android exige d’activer manuellement le service JARVIS dans Accessibilité. "
                        + "Il n’inspecte pas les fenêtres et ne fait aucun clic; il demande uniquement "
                        + "à Android les actions système que vous commandez, comme verrouiller l’écran "
                        + "ou prendre une capture.",
                "Ouvrir les réglages",
                () -> {
                    try {
                        startActivity(new Intent(
                                android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    } catch (RuntimeException exception) {
                        showToast("Impossible d’ouvrir les réglages d’accessibilité : "
                                + exception.getMessage());
                    }
                },
                false);
    }

    private void openMediaControlSettings() {
        try {
            startActivity(new Intent(
                    android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        } catch (RuntimeException exception) {
            showToast("Impossible d’ouvrir les réglages d’accès aux notifications : "
                    + exception.getMessage());
        }
    }

    private void refreshAndroidDeviceStatus() {
        TextView status = androidDeviceStatus;
        if (status == null) return;
        network.execute(() -> {
            try {
                JSONArray devices = api.getAndroidDevices();
                JSONObject ownDevice = null;
                String deviceId = api.getAndroidDeviceId();
                if (devices != null) {
                    for (int i = 0; i < devices.length(); i++) {
                        JSONObject device = devices.optJSONObject(i);
                        if (device != null && deviceId.equals(device.optString("device_id"))) {
                            ownDevice = device;
                            break;
                        }
                    }
                }
                JSONObject finalDevice = ownDevice;
                runOnMain(() -> {
                    if (androidDeviceStatus != status) return;
                    if (finalDevice == null) {
                        status.setText(api.isAndroidDeviceControlEnabled()
                                ? api.getAndroidDeviceControlStatus()
                                        + " Aucun téléphone actif n’est encore enregistré sur le serveur."
                                : "Désactivé · les commandes ne sont pas exécutées en arrière-plan.");
                        return;
                    }
                    String connected = finalDevice.optBoolean("connected")
                            ? "Connecté" : "Hors ligne";
                    int battery = finalDevice.optInt("battery_percent", -1);
                    status.setText(connected + " · " + finalDevice.optString("device_name")
                            + (battery >= 0 ? " · Batterie " + battery + "%" : ""));
                });
            } catch (Exception exception) {
                runOnMain(() -> {
                    if (androidDeviceStatus == status) {
                        status.setText("État du téléphone indisponible : " + exception.getMessage());
                    }
                });
            }
        });
    }

    private void openAppPermissions() {
        Intent settings = new Intent(
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName()));
        startActivity(settings);
    }

    private void logout() {
        closeDrawer();
        mainHandler.removeCallbacks(statsRefresh);
        api.setActiveConversationId("");
        clearPendingImages();
        stopService(new Intent(this, VoiceCaptureService.class));
        Intent stopAndroidControl = new Intent(this, AndroidControlService.class)
                .setAction(AndroidControlService.ACTION_DISABLE);
        startService(stopAndroidControl);
        network.execute(() -> {
            String error = null;
            try {
                api.logout();
            } catch (Exception exception) {
                error = exception.getMessage();
                api.clearSession();
            }
            String finalError = error;
            runOnMain(() -> showAuth(false, ""));
            if (finalError != null) runOnMain(() -> showToast("Déconnexion locale : " + finalError));
        });
    }

    private FrameLayout customModalCard(String title) {
        dismissCustomModal();
        customModalError = null;
        customModal = new FrameLayout(this);
        customModal.setBackgroundColor(0xc9000000);
        customModal.setClickable(true);
        customModal.setElevation(dp(32));
        LinearLayout card = vertical();
        card.setPadding(dp(20), dp(18), dp(20), dp(16));
        card.setBackground(roundRect(SURFACE, BORDER, 20));
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                Math.min(getResources().getDisplayMetrics().widthPixels - dp(40), dp(410)), -2);
        cardParams.gravity = Gravity.CENTER;
        customModal.addView(card, cardParams);
        TextView heading = label(title, 19, TEXT, Typeface.BOLD);
        card.addView(heading, fullWidth());
        root.addView(customModal, new FrameLayout.LayoutParams(-1, -1));
        customModal.bringToFront();
        return customModal;
    }

    private LinearLayout customModalContent(String title) {
        customModalCard(title);
        return (LinearLayout) customModal.getChildAt(0);
    }

    private void showCustomConfirmation(
            String title, String message, String confirm, Runnable action, boolean destructive) {
        LinearLayout card = customModalContent(title);
        TextView body = label(message, 13, MUTED, Typeface.NORMAL);
        body.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams bodyParams = fullWidth();
        bodyParams.topMargin = dp(11);
        card.addView(body, bodyParams);
        LinearLayout buttons = horizontal();
        buttons.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        LinearLayout.LayoutParams buttonsParams = fullWidth();
        buttonsParams.topMargin = dp(16);
        card.addView(buttons, buttonsParams);
        TextView cancel = modalButton("Annuler", false);
        buttons.addView(cancel, new LinearLayout.LayoutParams(0, dp(46), 1));
        TextView accept = modalButton(confirm, true);
        accept.setTextColor(destructive ? ERROR : android.graphics.Color.BLACK);
        LinearLayout.LayoutParams acceptParams = new LinearLayout.LayoutParams(0, dp(46), 1);
        acceptParams.leftMargin = dp(8);
        buttons.addView(accept, acceptParams);
        cancel.setOnClickListener(view -> dismissCustomModal());
        accept.setOnClickListener(view -> {
            dismissCustomModal();
            action.run();
        });
    }

    private void showCustomEditor(
            String title, EditText editor, String confirm, Runnable action) {
        LinearLayout card = customModalContent(title);
        LinearLayout.LayoutParams editorParams = fullWidth();
        editorParams.topMargin = dp(14);
        card.addView(editor, editorParams);
        customModalError = label("", 12, ERROR, Typeface.NORMAL);
        customModalError.setVisibility(View.GONE);
        LinearLayout.LayoutParams errorParams = fullWidth();
        errorParams.topMargin = dp(6);
        card.addView(customModalError, errorParams);
        LinearLayout buttons = horizontal();
        buttons.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        LinearLayout.LayoutParams buttonsParams = fullWidth();
        buttonsParams.topMargin = dp(15);
        card.addView(buttons, buttonsParams);
        TextView cancel = modalButton("Annuler", false);
        buttons.addView(cancel, new LinearLayout.LayoutParams(0, dp(46), 1));
        TextView save = modalButton(confirm, true);
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(0, dp(46), 1);
        saveParams.leftMargin = dp(8);
        buttons.addView(save, saveParams);
        cancel.setOnClickListener(view -> dismissCustomModal());
        save.setOnClickListener(view -> action.run());
        editor.requestFocus();
    }

    private void showCustomMenu(String title, String[] choices, Runnable[] actions) {
        LinearLayout card = customModalContent(title);
        for (int i = 0; i < choices.length; i++) {
            final Runnable action = actions[i];
            TextView choice = textButton(choices[i]);
            choice.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            choice.setPadding(dp(12), 0, dp(12), 0);
            choice.setBackground(roundRect(SURFACE_RAISED, BORDER, 12));
            LinearLayout.LayoutParams params = fullWidth();
            params.topMargin = dp(9);
            card.addView(choice, params);
            choice.setOnClickListener(view -> {
                dismissCustomModal();
                action.run();
            });
        }
    }

    private void showCustomProgress(String title, String message) {
        LinearLayout card = customModalContent(title);
        ProgressBar progress = new ProgressBar(this);
        progress.setIndeterminateTintList(ColorStateList.valueOf(ACCENT));
        LinearLayout.LayoutParams progressParams = centered(dp(40), dp(40));
        progressParams.topMargin = dp(17);
        card.addView(progress, progressParams);
        TextView status = label(message, 13, MUTED, Typeface.NORMAL);
        status.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams statusParams = fullWidth();
        statusParams.topMargin = dp(10);
        card.addView(status, statusParams);
    }

    private TextView modalButton(String title, boolean primary) {
        TextView button = textButton(title);
        button.setGravity(Gravity.CENTER);
        button.setTextColor(primary ? android.graphics.Color.BLACK : TEXT);
        button.setBackground(primary
                ? roundRect(ACCENT, android.graphics.Color.TRANSPARENT, 13)
                : roundRect(SURFACE_RAISED, BORDER, 13));
        return button;
    }

    private void dismissCustomModal() {
        if (customModal == null) return;
        if (customModal.getParent() instanceof ViewGroup parent) parent.removeView(customModal);
        customModal = null;
        customModalError = null;
    }

    private void showCustomEditorError(String message) {
        if (customModalError == null) return;
        customModalError.setText(message);
        customModalError.setVisibility(View.VISIBLE);
    }

    private void updateModelButton() {
        if (modelButton == null) return;
        String label = selectedModel.isEmpty()
                ? "Choisir un modèle"
                : "auto".equals(selectedModel)
                        ? "Automatique · JARVIS choisit"
                        : selectedModel;
        modelButton.setText(label + "  ⌄");
    }

    private void startStats() {
        mainHandler.removeCallbacks(statsRefresh);
        statsRefresh.run();
    }

    private void updateStats(JSONObject stats) {
        double cpu = stats.optDouble("cpu_percent", Double.NaN);
        double ram = stats.optDouble("ram_percent", Double.NaN);
        double gpu = stats.optDouble("gpu_percent", Double.NaN);
        cpuValue.setText(percent(cpu));
        ramValue.setText(percent(ram));
        gpuValue.setText(percent(gpu));
        cpuDetail.setText("Processeur");
        ramDetail.setText(decimal(stats.optDouble("ram_used_gb", Double.NaN)) + " / "
                + decimal(stats.optDouble("ram_total_gb", Double.NaN)) + " Go");
        String gpuName = stats.isNull("gpu_name") || !stats.has("gpu_name")
                ? "GPU non détecté" : stats.optString("gpu_name");
        double temp = stats.optDouble("gpu_temperature_c", Double.NaN);
        String tempText = Double.isNaN(temp) ? "" : " · " + Math.round(temp) + "°";
        gpuDetail.setText(gpuName + tempText);
        setConnectionState("Connecté", true);
    }

    private void setConnectionState(String message, boolean online) {
        if (connectionLabel == null) return;
        connectionLabel.setText(message);
        connectionLabel.setTextColor(online ? 0xff8bd5b0 : ERROR);
    }

    private void openDrawer() {
        if (drawer == null || sending) return;
        drawerScrim.setVisibility(View.VISIBLE);
        drawerScrim.setAlpha(0f);
        drawer.setVisibility(View.VISIBLE);
        drawerScrim.animate().alpha(1f).setDuration(180).start();
        drawer.animate().translationX(0).setDuration(220).start();
    }

    private void closeDrawer() {
        if (drawer == null || drawer.getVisibility() != View.VISIBLE) return;
        drawerScrim.animate().alpha(0f).setDuration(160).withEndAction(
                () -> drawerScrim.setVisibility(View.GONE)).start();
        drawer.animate().translationX(-drawer.getWidth()).setDuration(180)
                .withEndAction(() -> drawer.setVisibility(View.GONE)).start();
    }

    private void returnToChat(View view) {
        settingsOpen = false;
        adminScreenOpen = false;
        mainHandler.removeCallbacks(adminMetricsRefresh);
        settingsVoiceStatus = null;
        settingsPermissionStatus = null;
        settingsVersionStatus = null;
        chatOpen = true;
        buildChatScreen();
        if (activeConversationId != null) selectConversation(activeConversationId);
        else showEmptyState();
        startStats();
    }

    private LinearLayout brandBar(String action, View.OnClickListener listener) {
        LinearLayout bar = horizontal();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(15), 0, dp(12), 0);
        ImageView mark = logo(34);
        bar.addView(mark, new LinearLayout.LayoutParams(dp(34), dp(34)));
        TextView title = label("JARVIS", 14, TEXT, Typeface.BOLD);
        title.setLetterSpacing(0.13f);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, -2, 1);
        titleParams.leftMargin = dp(9);
        bar.addView(title, titleParams);
        if (action != null) {
            addIcon(bar, action, "Configurer le serveur", 44, listener);
        }
        return bar;
    }

    private TextView addFieldLabel(LinearLayout parent, String value) {
        TextView fieldLabel = label(value, 10, MUTED, Typeface.BOLD);
        fieldLabel.setLetterSpacing(0.09f);
        LinearLayout.LayoutParams params = fullWidth();
        if (parent.getChildCount() > 0) params.topMargin = dp(15);
        parent.addView(fieldLabel, params);
        return fieldLabel;
    }

    private EditText editField(String hint, int inputType) {
        EditText input = new EditText(this);
        input.setSingleLine(false);
        input.setTextColor(TEXT);
        input.setHintTextColor(0xff75808e);
        input.setHint(hint);
        input.setTextSize(14);
        input.setInputType(inputType);
        input.setPadding(dp(13), dp(11), dp(13), dp(11));
        input.setBackground(roundRect(0xff0e1218, BORDER, 12));
        return input;
    }

    private TextView primaryButton(String value) {
        TextView button = label(value, 14, BACKGROUND, Typeface.BOLD);
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(16), 0, dp(16), 0);
        button.setMinHeight(dp(49));
        button.setBackground(roundRect(0xffe6f4ff, 0xffe6f4ff, 14));
        button.setClickable(true);
        button.setFocusable(true);
        return button;
    }

    private FrameLayout primaryIconButton(String icon, int size) {
        FrameLayout button = new FrameLayout(this);
        button.setBackground(roundRect(0xffe6f4ff, 0xffe6f4ff, size / 2));
        button.setClickable(true);
        button.setFocusable(true);
        IconView image = new IconView(this, icon, BACKGROUND);
        button.addView(image, new FrameLayout.LayoutParams(dp(23), dp(23), Gravity.CENTER));
        return button;
    }

    private TextView textButton(String value) {
        TextView button = label(value, 13, 0xffcbd3de, Typeface.BOLD);
        button.setGravity(Gravity.CENTER);
        button.setClickable(true);
        button.setFocusable(true);
        return button;
    }

    private void addIcon(
            LinearLayout parent, String kind, String description, int size, View.OnClickListener listener) {
        FrameLayout button = new FrameLayout(this);
        button.setContentDescription(description);
        button.setClickable(true);
        button.setFocusable(true);
        button.setBackground(ripple());
        IconView icon = new IconView(this, kind, 0xffd4dbe4);
        button.addView(icon, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        button.setOnClickListener(listener);
        parent.addView(button, new LinearLayout.LayoutParams(dp(size), dp(size)));
    }

    private TextView drawerAction(String value) {
        TextView text = label("＋   " + value, 13, TEXT, Typeface.BOLD);
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setPadding(dp(12), 0, dp(12), 0);
        text.setBackground(roundRect(SURFACE_RAISED, BORDER, 12));
        return text;
    }

    private TextView metricValue(String value) {
        TextView text = label(value, 15, TEXT, Typeface.BOLD);
        return text;
    }

    private MetricCard metricCard(String title, String value, String detail) {
        LinearLayout card = vertical();
        card.setPadding(dp(12), dp(8), dp(12), dp(7));
        card.setBackground(roundRect(SURFACE, BORDER, 13));
        TextView heading = label(title, 9, MUTED, Typeface.BOLD);
        heading.setLetterSpacing(0.12f);
        card.addView(heading);
        TextView number = metricValue(value);
        LinearLayout.LayoutParams numberParams = fullWidth();
        numberParams.topMargin = dp(1);
        card.addView(number, numberParams);
        TextView detailText = label(detail, 9, MUTED, Typeface.NORMAL);
        detailText.setSingleLine(true);
        detailText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams detailParams = fullWidth();
        detailParams.topMargin = dp(1);
        card.addView(detailText, detailParams);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(124), dp(63));
        params.rightMargin = dp(8);
        card.setLayoutParams(params);
        return new MetricCard(card, number, detailText);
    }

    private ImageView logo(int size) {
        ImageView image = new ImageView(this);
        image.setImageResource(R.drawable.jarvis_logo);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setContentDescription("Logo JARVIS");
        return image;
    }

    private TextView label(String value, float size, int color, int style) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setTypeface(Typeface.DEFAULT, style);
        return text;
    }

    private LinearLayout vertical() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout horizontal() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        return layout;
    }

    private void addDivider(LinearLayout parent) {
        View divider = new View(this);
        divider.setBackgroundColor(BORDER);
        parent.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
    }

    private GradientDrawable roundRect(int fill, int stroke, int radiusDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radiusDp));
        if (stroke != android.graphics.Color.TRANSPARENT) {
            shape.setStroke(dp(1), stroke);
        }
        return shape;
    }

    private android.graphics.drawable.Drawable ripple() {
        return new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(0x33ffffff),
                roundRect(0x00000000, android.graphics.Color.TRANSPARENT, 12),
                roundRect(0xffffffff, android.graphics.Color.WHITE, 12));
    }

    private LinearLayout.LayoutParams fullWidth() {
        return new LinearLayout.LayoutParams(-1, -2);
    }

    private LinearLayout.LayoutParams centered(int width, int height) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height);
        params.gravity = Gravity.CENTER_HORIZONTAL;
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private String percent(double value) {
        return Double.isNaN(value) ? "N/A" : Math.round(value) + "%";
    }

    private String decimal(double value) {
        return Double.isNaN(value) ? "N/A" : String.format(Locale.FRANCE, "%.1f", value);
    }

    private void scrollToBottom() {
        if (messageScroll != null) {
            messageScroll.post(() -> messageScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    private void showToast(String message) {
        if (message == null || message.trim().isEmpty() || destroyed) return;
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private boolean isAuthenticationError(Exception exception) {
        String message = exception.getMessage();
        if (message == null) return false;
        String normalized = message.toLowerCase(Locale.ROOT);
        return normalized.contains("authentication") || normalized.contains("session")
                || normalized.contains("connectez-vous");
    }

    private void runOnMain(Runnable action) {
        if (!destroyed) mainHandler.post(() -> {
            if (!destroyed && !isFinishing()) action.run();
        });
    }

    @Override
    public void onBackPressed() {
        if (customModal != null) {
            dismissCustomModal();
        } else if (screenBeforeUpdate != null) {
            dismissUpdateScreen();
        } else if (drawer != null && drawer.getVisibility() == View.VISIBLE) {
            closeDrawer();
        } else if (settingsOpen) {
            returnToChat(null);
        } else if (chatOpen) {
            finish();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        mainHandler.removeCallbacksAndMessages(null);
        stopService(new Intent(this, VoiceCaptureService.class));
        network.shutdownNow();
        if (receiverRegistered) {
            unregisterReceiver(voiceReceiver);
            receiverRegistered = false;
        }
        if (responseTts != null) {
            responseTts.stop();
            responseTts.shutdown();
            responseTts = null;
        }
        super.onDestroy();
    }

    private static final class MetricCard {
        final LinearLayout card;
        final TextView value;
        final TextView detail;

        MetricCard(LinearLayout card, TextView value, TextView detail) {
            this.card = card;
            this.value = value;
            this.detail = detail;
        }
    }

    private static final class ServerSample {
        final float cpu;
        final float ram;
        final float gpu;

        ServerSample(double cpu, double ram, double gpu) {
            this.cpu = (float) Math.max(0, Math.min(100, cpu));
            this.ram = (float) Math.max(0, Math.min(100, ram));
            this.gpu = gpu < 0 ? -1 : (float) Math.max(0, Math.min(100, gpu));
        }
    }

    private final class ServerHistoryGraph extends View {
        private static final int CPU_COLOR = 0xff70d6ff;
        private static final int RAM_COLOR = 0xffb796ff;
        private static final int GPU_COLOR = 0xffffb86b;
        private final ArrayDeque<ServerSample> samples;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        ServerHistoryGraph(Context context, ArrayDeque<ServerSample> samples) {
            super(context);
            this.samples = samples;
            setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float left = dp(30);
            float right = getWidth() - dp(8);
            float top = dp(10);
            float bottom = getHeight() - dp(18);
            if (right <= left || bottom <= top) return;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
            paint.setColor(0xff29313d);
            for (int line = 0; line <= 4; line++) {
                float y = top + (bottom - top) * line / 4f;
                canvas.drawLine(left, y, right, y, paint);
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setTextSize(dp(9));
            paint.setColor(0xff788494);
            for (int line = 0; line <= 4; line++) {
                float value = 100 - line * 25;
                float y = top + (bottom - top) * line / 4f + dp(3);
                canvas.drawText(String.format(Locale.getDefault(), "%.0f", value),
                        0, y, paint);
            }
            if (samples.size() < 2) {
                paint.setColor(0xff9aa6b5);
                paint.setTextSize(dp(11));
                canvas.drawText("Collecte des mesures…", left + dp(6),
                        top + (bottom - top) / 2f, paint);
                return;
            }
            drawSeries(canvas, left, right, top, bottom, CPU_COLOR, 0);
            drawSeries(canvas, left, right, top, bottom, RAM_COLOR, 1);
            drawSeries(canvas, left, right, top, bottom, GPU_COLOR, 2);
        }

        private void drawSeries(
                Canvas canvas, float left, float right, float top, float bottom,
                int color, int series) {
            Path path = new Path();
            int index = 0;
            int count = samples.size();
            boolean started = false;
            for (ServerSample sample : samples) {
                float value = series == 0 ? sample.cpu : series == 1 ? sample.ram : sample.gpu;
                if (series == 2 && value < 0) {
                    index++;
                    continue;
                }
                float x = left + (right - left) * index / Math.max(1, count - 1);
                float y = bottom - (bottom - top) * value / 100f;
                if (!started) {
                    path.moveTo(x, y);
                    started = true;
                } else {
                    path.lineTo(x, y);
                }
                index++;
            }
            if (!started) return;
            paint.setColor(color);
            paint.setStrokeWidth(dp(2));
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawPath(path, paint);
        }
    }

    private static final class VoiceSpeechChunker {
        private final StringBuilder segment = new StringBuilder();
        private boolean insideCodeBlock;
        private int pendingBackticks;

        List<String> append(String chunk) {
            ArrayList<String> completed = new ArrayList<>();
            if (chunk == null) return completed;
            for (int i = 0; i < chunk.length(); i++) {
                char character = chunk.charAt(i);
                if (character == '`') {
                    pendingBackticks++;
                    if (pendingBackticks == 3) {
                        if (!insideCodeBlock) flushSegment(completed);
                        insideCodeBlock = !insideCodeBlock;
                        pendingBackticks = 0;
                    }
                    continue;
                }
                pendingBackticks = 0;
                if (insideCodeBlock) continue;
                segment.append(character);
                if (character == '.' || character == '!' || character == '?'
                        || character == '\n') {
                    flushSegment(completed);
                } else if (segment.length() >= 180) {
                    int boundary = segment.lastIndexOf(" ");
                    if (boundary >= 120) {
                        completed.add(segment.substring(0, boundary));
                        segment.delete(0, boundary + 1);
                    }
                }
            }
            return completed;
        }

        List<String> finish() {
            ArrayList<String> completed = new ArrayList<>();
            if (!insideCodeBlock) flushSegment(completed);
            pendingBackticks = 0;
            return completed;
        }

        private void flushSegment(List<String> completed) {
            if (segment.length() == 0) return;
            completed.add(segment.toString());
            segment.setLength(0);
        }
    }

    private static final class MessageHandle {
        final LinearLayout row;
        final LinearLayout body;
        final LinearLayout thinking;
        final List<ObjectAnimator> animations;
        TextView streamText;
        boolean firstChunk = true;

        MessageHandle(
                LinearLayout row,
                LinearLayout body,
                LinearLayout thinking,
                List<ObjectAnimator> animations) {
            this.row = row;
            this.body = body;
            this.thinking = thinking;
            this.animations = animations;
        }
    }

    private void clearEmptyState() {
        if (messages.getChildCount() > 0 && "empty".equals(messages.getChildAt(0).getTag())) {
            messages.removeAllViews();
        }
    }
}
