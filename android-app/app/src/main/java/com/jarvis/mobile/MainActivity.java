package com.jarvis.mobile;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.content.res.ColorStateList;
import android.annotation.SuppressLint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.Editable;
import android.speech.SpeechRecognizer;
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
import java.util.ArrayList;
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

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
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
    private TextView settingsVersionStatus;
    private FrameLayout customModal;
    private TextView customModalError;
    private boolean settingsOpen;

    private final List<String> installedModels = new ArrayList<>();
    private JSONArray conversations = new JSONArray();
    private String currentEmail = "";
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
    private boolean pendingWakeWordEnable;
    private boolean receiverRegistered;
    private boolean updateCheckRunning;
    private boolean waitingForInstallPermission;
    private boolean voiceCaptureActive;
    private AppUpdater.Update availableUpdate;
    private File pendingUpdateFile;
    private String conversationActionsId;
    private final BroadcastReceiver voiceReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String type = intent.getStringExtra(VoiceWakeService.EXTRA_EVENT);
            String text = intent.getStringExtra(VoiceWakeService.EXTRA_TEXT);
            String response = intent.getStringExtra(VoiceWakeService.EXTRA_RESPONSE);
            String conversationId = intent.getStringExtra(VoiceWakeService.EXTRA_CONVERSATION_ID);
            if (VoiceWakeService.EVENT_STATE.equals(type)) {
                if (text != null && text.equals("Réponse terminée")) {
                    voiceCaptureActive = false;
                    hideVoiceStatus();
                } else if (text != null && text.equals("Dialogue terminé")) {
                    voiceCaptureActive = false;
                    showVoiceStatus(api.isWakeWordEnabled()
                            ? "Écoute active · dites « Ok Jarvis »"
                            : "Dialogue vocal terminé.", api.isWakeWordEnabled());
                } else if (text != null && text.equals("Écoute désactivée")) {
                    voiceCaptureActive = false;
                    showVoiceStatus(text, false);
                } else if (text != null && text.equals("Écoute activée")) {
                    voiceCaptureActive = false;
                    showVoiceStatus(text, true);
                } else if (text != null && !text.isEmpty()) {
                    boolean active = text.contains("écoute")
                            || text.contains("réfléchit")
                            || text.contains("répond")
                            || text.contains("Reconnaissance vocale Android");
                    showVoiceStatus(text, active);
                }
            } else if (VoiceWakeService.EVENT_RESULT.equals(type)) {
                showVoiceStatus("JARVIS répond à voix haute…", true);
                if (conversationId != null && !conversationId.isEmpty()) {
                    activeConversationId = conversationId;
                    api.setActiveConversationId(conversationId);
                    selectConversation(conversationId);
                    loadConversationList();
                }
            } else if (VoiceWakeService.EVENT_ERROR.equals(type)) {
                voiceCaptureActive = false;
                showVoiceStatus(response == null
                        ? "La reconnaissance vocale a échoué." : response, false);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(BACKGROUND);
        getWindow().setNavigationBarColor(BACKGROUND);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        api = new JarvisApi(this);
        registerVoiceReceiver();
        checkForUpdate(false);
        if (api.isServerConfirmed()) {
            showSplash("Connexion sécurisée à JARVIS…");
            verifySavedServer();
        } else {
            showServerSetup("");
        }
    }

    private void verifySavedServer() {
        network.execute(() -> {
            try {
                api.getHealth();
                JSONObject session = api.getMe();
                runOnMain(() -> {
                    if (session.optBoolean("authenticated")) {
                        startChat(session.optString("email"));
                    } else {
                        setupRequired = session.optBoolean("setup_required");
                        showAuth(setupRequired, "");
                    }
                });
            } catch (Exception exception) {
                runOnMain(() -> showServerSetup(
                        "JARVIS est inaccessible. Vérifiez le tunnel ou remplacez l’adresse Cloudflare."));
            }
        });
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
                        startChat(session.optString("email"));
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
                runOnMain(() -> startChat(account));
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

    private void startChat(String email) {
        currentEmail = email;
        activeConversationId = null;
        activeConversationTitle = "Nouvelle conversation";
        chatOpen = true;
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
                    if (api.isWakeWordEnabled() && hasVoicePermissions()) {
                        startVoiceService(true);
                    }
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

    private void sendMessage() {
        if (sending || composer == null) return;
        String message = composer.getText().toString().trim();
        if (message.isEmpty()) return;

        sending = true;
        composer.setText("");
        sendButton.setEnabled(false);
        sendButton.setAlpha(0.45f);
        addMessage("user", message);
        MessageHandle thinking = addThinkingMessage();
        String conversationId = activeConversationId;
        String model = selectedModel;
        StringBuilder answer = new StringBuilder();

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
                api.streamMessage(finalTargetId, message, model, chunk -> {
                    answer.append(chunk);
                    String current = answer.toString();
                    runOnMain(() -> updateStreamingMessage(thinking, current));
                });
                String result = answer.toString();
                runOnMain(() -> {
                    finishStreamingMessage(thinking, result);
                    sending = false;
                    sendButton.setEnabled(true);
                    sendButton.setAlpha(1f);
                    composer.requestFocus();
                    loadConversationList();
                });
            } catch (Exception exception) {
                String partial = answer.toString();
                runOnMain(() -> {
                    finishStreamingMessage(thinking, partial);
                    sending = false;
                    sendButton.setEnabled(true);
                    sendButton.setAlpha(1f);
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
        String[] names = installedModels.toArray(new String[0]);
        Runnable[] actions = new Runnable[names.length];
        for (int i = 0; i < names.length; i++) {
            String chosen = names[i];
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

    private void toggleWakeWord() {
        if (api.isWakeWordEnabled()) {
            api.setWakeWordEnabled(false);
            stopService(new Intent(this, VoiceWakeService.class));
            showVoiceStatus("Écoute permanente désactivée.", false);
            if (settingsOpen) buildSettingsScreen();
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            showVoiceStatus("Aucun service de reconnaissance vocale Android n’est installé.", false);
            return;
        }
        pendingWakeWordEnable = true;
        requestVoicePermissions();
    }

    private void startVoiceCapture() {
        pendingWakeWordEnable = false;
        requestVoicePermissions();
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
        startVoiceService(pendingWakeWordEnable);
    }

    private boolean hasVoicePermissions() {
        return checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void startVoiceService(boolean keepListening) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            api.setWakeWordEnabled(false);
            showVoiceStatus("Aucun service de reconnaissance vocale Android n’est installé.", false);
            return;
        }
        Intent service = new Intent(this, VoiceWakeService.class)
                .setAction(keepListening
                        ? VoiceWakeService.ACTION_WAKE_ALWAYS
                        : VoiceWakeService.ACTION_LISTEN_ONCE)
                .putExtra(VoiceWakeService.EXTRA_CONVERSATION_ID,
                        activeConversationId == null ? "" : activeConversationId)
                .putExtra(VoiceWakeService.EXTRA_MODEL, selectedModel);
        if (keepListening) api.setWakeWordEnabled(true);
        voiceCaptureActive = !keepListening;
        showVoiceStatus(keepListening
                ? "Écoute active · dites « Ok Jarvis »"
                : "JARVIS vous écoute…", true);
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(service);
            else startService(service);
            if (settingsOpen && keepListening) buildSettingsScreen();
        } catch (RuntimeException exception) {
            if (keepListening) api.setWakeWordEnabled(false);
            showVoiceStatus("Impossible de démarrer le service vocal : "
                    + exception.getMessage(), false);
        }
    }

    private void showVoiceStatus(String status, boolean active) {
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
        if (settingsVoiceStatus != null) {
            settingsVoiceStatus.setText(api.isWakeWordEnabled()
                    ? "Écoute active · dites « Ok Jarvis »" : "Mode vocal inactif");
        }
    }

    private void stopVoiceInteraction() {
        if (voiceCaptureActive) {
            Intent cancel = new Intent(this, VoiceWakeService.class)
                    .setAction(VoiceWakeService.ACTION_CANCEL_CAPTURE);
            try {
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(cancel);
                else startService(cancel);
            } catch (RuntimeException exception) {
                showVoiceStatus("Impossible d’arrêter le dialogue : "
                        + exception.getMessage(), false);
            }
            voiceCaptureActive = false;
            showVoiceStatus(api.isWakeWordEnabled()
                    ? "Écoute active · dites « Ok Jarvis »"
                    : "Écoute arrêtée.", api.isWakeWordEnabled());
        } else {
            boolean wakeEnabled = api.isWakeWordEnabled();
            if (wakeEnabled) api.setWakeWordEnabled(false);
            stopService(new Intent(this, VoiceWakeService.class));
            showVoiceStatus(wakeEnabled
                    ? "Écoute permanente désactivée."
                    : "Écoute arrêtée.", false);
        }
        if (settingsOpen) buildSettingsScreen();
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private void registerVoiceReceiver() {
        IntentFilter filter = new IntentFilter(VoiceWakeService.ACTION_VOICE_EVENT);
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
                    showUpdatePrompt(found, notifyWhenCurrent);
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

    private void showUpdatePrompt(AppUpdater.Update update, boolean automatic) {
        String notes = update.notes == null ? "" : update.notes.trim();
        if (notes.length() > 900) notes = notes.substring(0, 900) + "…";
        String message = "Nouvelle version " + update.version + " disponible."
                + (notes.isEmpty() ? "" : "\n\n" + notes)
                + "\n\nAndroid remplacera l’application après votre confirmation. Vos données restent conservées.";
        showCustomConfirmation(automatic ? "Mise à jour JARVIS" : "Version disponible",
                message, "Télécharger et installer", () -> downloadUpdate(update), false);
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
        if (requestCode != REQUEST_VOICE_PERMISSIONS || !voicePermissionPending) return;
        voicePermissionPending = false;
        if (!hasVoicePermissions()) {
            pendingWakeWordEnable = false;
            showVoiceStatus("Le microphone est nécessaire. Autorisez-le dans les paramètres de l’application.",
                    false);
            if (settingsPermissionStatus != null) {
                settingsPermissionStatus.setText(permissionSummary());
            }
            return;
        }
        startVoiceService(pendingWakeWordEnable);
        pendingWakeWordEnable = false;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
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
        if (settingsOpen && settingsPermissionStatus != null) {
            settingsPermissionStatus.setText(permissionSummary());
        }
        if (waitingForInstallPermission && Build.VERSION.SDK_INT >= 26
                && getPackageManager().canRequestPackageInstalls()) {
            waitingForInstallPermission = false;
            installDownloadedUpdate();
        }
    }

    private void showSettings() {
        settingsOpen = true;
        chatOpen = false;
        mainHandler.removeCallbacks(statsRefresh);
        buildSettingsScreen();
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

        addSettingsHeading(content, "CONNEXION");
        LinearLayout server = settingsCard();
        server.addView(label("Serveur JARVIS", 15, TEXT, Typeface.BOLD));
        TextView serverAddress = label(api.getServerUrl(), 12, MUTED, Typeface.NORMAL);
        serverAddress.setTextIsSelectable(true);
        serverAddress.setPadding(0, dp(6), 0, dp(2));
        server.addView(serverAddress, fullWidth());
        addSettingsAction(server, "Modifier l’adresse du serveur", view -> showServerSetup(""), false);
        content.addView(server, fullWidth());

        addSettingsHeading(content, "VOIX");
        LinearLayout voice = settingsCard();
        voice.addView(label("Écoute « Ok Jarvis »", 15, TEXT, Typeface.BOLD));
        settingsVoiceStatus = label(api.isWakeWordEnabled()
                        ? "Écoute active en arrière-plan"
                        : "Écoute permanente désactivée",
                12, MUTED, Typeface.NORMAL);
        LinearLayout.LayoutParams voiceStatusParams = fullWidth();
        voiceStatusParams.topMargin = dp(5);
        voice.addView(settingsVoiceStatus, voiceStatusParams);
        TextView wakeButton = primaryButton(api.isWakeWordEnabled()
                ? "Désactiver l’écoute permanente"
                : "Activer l’écoute permanente");
        LinearLayout.LayoutParams wakeParams = fullWidth();
        wakeParams.topMargin = dp(13);
        voice.addView(wakeButton, wakeParams);
        wakeButton.setOnClickListener(view -> toggleWakeWord());
        addSettingsAction(voice, "Tester le micro", view -> startVoiceCapture(), false);
        TextView voiceNote = label(
                "L’écoute en arrière-plan utilise le service vocal disponible sur Android. "
                        + "La disponibilité hors ligne dépend du téléphone.",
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
        return microphone + "\n" + notifications;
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
        api.setWakeWordEnabled(false);
        api.setActiveConversationId("");
        stopService(new Intent(this, VoiceWakeService.class));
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
        modelButton.setText((selectedModel.isEmpty() ? "Choisir un modèle" : selectedModel) + "  ⌄");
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
        network.shutdownNow();
        if (receiverRegistered) {
            unregisterReceiver(voiceReceiver);
            receiverRegistered = false;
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
