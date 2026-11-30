package com.jarvis.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

final class SpotifyIntegration {
    static final String REDIRECT_URI = "http://127.0.0.1";
    private static final String PREFERENCES = "jarvis_spotify";
    private static final String KEY_CLIENT_ID = "client_id";
    private static final String KEY_ACCESS_TOKEN = "access_token";
    private static final String KEY_REFRESH_TOKEN = "refresh_token";
    private static final String KEY_EXPIRES_AT = "expires_at";
    private static final String KEY_STATE = "pending_state";
    private static final String KEY_VERIFIER = "pending_verifier";
    private static final String KEY_REDIRECT_URI = "pending_redirect_uri";
    private static final String KEYSTORE_ALIAS = "jarvis.spotify.tokens";
    private static final String SCOPES =
            "user-read-playback-state user-modify-playback-state user-library-read";
    private static ServerSocket pendingServer;

    private SpotifyIntegration() { }

    static String clientId(Context context) {
        return preferences(context).getString(KEY_CLIENT_ID, "");
    }

    static void setClientId(Context context, String clientId) {
        String value = clientId == null ? "" : clientId.trim();
        if (value.isEmpty() || value.length() > 128 || value.contains(" ")) {
            throw new IllegalArgumentException("L’identifiant client Spotify n’est pas valide.");
        }
        SharedPreferences prefs = preferences(context);
        if (!prefs.getString(KEY_CLIENT_ID, "").equals(value)) disconnect(context);
        prefs.edit().putString(KEY_CLIENT_ID, value).apply();
    }

    static boolean isConnected(Context context) {
        return !preferences(context).getString(KEY_REFRESH_TOKEN, "").isEmpty();
    }

    static void disconnect(Context context) {
        synchronized (SpotifyIntegration.class) {
            closePendingServer();
        }
        preferences(context).edit()
                .remove(KEY_ACCESS_TOKEN)
                .remove(KEY_REFRESH_TOKEN)
                .remove(KEY_EXPIRES_AT)
                .apply();
        clearPendingAuthorization(preferences(context));
    }

    static Uri authorizationUri(Context context, Consumer<Uri> callback) throws Exception {
        SharedPreferences prefs = preferences(context);
        String clientId = clientId(context);
        if (clientId.isEmpty()) {
            throw new IllegalStateException("Saisissez d’abord l’identifiant de votre application Spotify.");
        }
        ServerSocket server = new ServerSocket(
                0, 1, InetAddress.getByName("127.0.0.1"));
        server.setSoTimeout(300_000);
        String redirectUri = REDIRECT_URI + ":" + server.getLocalPort();
        String verifier = randomString(64);
        String state = randomString(32);
        String challenge = Base64.encodeToString(
                MessageDigest.getInstance("SHA-256")
                        .digest(verifier.getBytes(StandardCharsets.US_ASCII)),
                Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
        prefs.edit()
                .putString(KEY_STATE, state)
                .putString(KEY_VERIFIER, verifier)
                .putString(KEY_REDIRECT_URI, redirectUri)
                .apply();
        synchronized (SpotifyIntegration.class) {
            closePendingServer();
            pendingServer = server;
        }
        Thread listener = new Thread(
                () -> waitForAuthorization(server, redirectUri, state, callback),
                "jarvis-spotify-oauth");
        listener.setDaemon(true);
        listener.start();
        return Uri.parse("https://accounts.spotify.com/authorize")
                .buildUpon()
                .appendQueryParameter("client_id", clientId)
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("redirect_uri", redirectUri)
                .appendQueryParameter("code_challenge_method", "S256")
                .appendQueryParameter("code_challenge", challenge)
                .appendQueryParameter("state", state)
                .appendQueryParameter("scope", SCOPES)
                .build();
    }

    static String completeAuthorization(Context context, Uri callback) throws Exception {
        SharedPreferences prefs = preferences(context);
        String expectedState = prefs.getString(KEY_STATE, "");
        String receivedState = callback.getQueryParameter("state");
        String redirectUri = prefs.getString(KEY_REDIRECT_URI, "");
        if (expectedState.isEmpty()
                || receivedState == null
                || !MessageDigest.isEqual(
                        expectedState.getBytes(StandardCharsets.US_ASCII),
                        receivedState.getBytes(StandardCharsets.US_ASCII))) {
            throw new SecurityException("Réponse Spotify obsolète ou invalide; recommencez la connexion.");
        }
        Uri expectedRedirect = Uri.parse(redirectUri);
        if (!"http".equals(callback.getScheme())
                || !"127.0.0.1".equals(callback.getHost())
                || callback.getPort() != expectedRedirect.getPort()) {
            clearPendingAuthorization(prefs);
            throw new SecurityException("Réponse Spotify invalide; recommencez la connexion.");
        }
        String error = callback.getQueryParameter("error");
        if (error != null) {
            clearPendingAuthorization(prefs);
            throw new IOException("Spotify a refusé la connexion : " + error);
        }
        String code = callback.getQueryParameter("code");
        String verifier = prefs.getString(KEY_VERIFIER, "");
        if (code == null || verifier.isEmpty()) {
            clearPendingAuthorization(prefs);
            throw new IOException("Spotify n’a pas renvoyé le code d’autorisation.");
        }
        JSONObject token = tokenRequest(
                "grant_type=authorization_code"
                        + "&code=" + form(code)
                        + "&redirect_uri=" + form(redirectUri)
                        + "&client_id=" + form(clientId(context))
                        + "&code_verifier=" + form(verifier));
        storeTokens(context, token, "");
        clearPendingAuthorization(prefs);
        return "Compte Spotify connecté.";
    }

    static void cancelAuthorization(Context context) {
        synchronized (SpotifyIntegration.class) {
            closePendingServer();
        }
        clearPendingAuthorization(preferences(context));
    }

    private static void waitForAuthorization(
            ServerSocket server, String redirectUri, String state, Consumer<Uri> callback) {
        try (ServerSocket listening = server; Socket socket = listening.accept()) {
            socket.setSoTimeout(10_000);
            BufferedReader reader = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.US_ASCII));
            String requestLine = reader.readLine();
            String header;
            while ((header = reader.readLine()) != null && !header.isEmpty()) {
                if (header.length() > 4096) throw new IOException("En-tête OAuth trop long.");
            }
            if (requestLine == null || !requestLine.startsWith("GET /?")) {
                writeBrowserResponse(socket, false);
                callback.accept(callbackErrorUri(redirectUri, state));
                return;
            }
            int queryStart = 6;
            int queryEnd = requestLine.indexOf(' ', queryStart);
            if (queryEnd <= queryStart) {
                writeBrowserResponse(socket, false);
                callback.accept(callbackErrorUri(redirectUri, state));
                return;
            }
            String query = requestLine.substring(queryStart, queryEnd);
            Uri callbackUri = Uri.parse(redirectUri + "/?" + query);
            writeBrowserResponse(socket, true);
            callback.accept(callbackUri);
        } catch (IOException exception) {
            if (cancelAuthorizationFromListener(server)) {
                callback.accept(callbackErrorUri(redirectUri, state));
            }
        } finally {
            synchronized (SpotifyIntegration.class) {
                if (pendingServer == server) pendingServer = null;
            }
        }
    }

    private static void writeBrowserResponse(Socket socket, boolean received) throws IOException {
        String body = received
                ? "<!doctype html><meta charset=utf-8><title>JARVIS</title>"
                        + "<p>Connexion terminée. Revenez dans JARVIS.</p>"
                : "<!doctype html><meta charset=utf-8><title>JARVIS</title>"
                        + "<p>Réponse Spotify invalide. Revenez dans JARVIS.</p>";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: text/html; charset=utf-8\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        OutputStream output = socket.getOutputStream();
        output.write(headers.getBytes(StandardCharsets.US_ASCII));
        output.write(bytes);
        output.flush();
    }

    private static Uri callbackErrorUri(String redirectUri, String state) {
        return Uri.parse(redirectUri + "/?error=callback_failed&state=" + state);
    }

    private static boolean cancelAuthorizationFromListener(ServerSocket server) {
        synchronized (SpotifyIntegration.class) {
            if (pendingServer != server) return false;
            pendingServer = null;
            return true;
        }
    }

    private static void closePendingServer() {
        if (pendingServer == null) return;
        try {
            pendingServer.close();
        } catch (IOException exception) {
            android.util.Log.w("JarvisSpotify", "Failed to close the local OAuth listener.", exception);
        }
        pendingServer = null;
    }

    static String play(Context context, String query) throws IOException, JSONException {
        if (!isConnected(context)) {
            throw new IllegalStateException(
                    "Liez d’abord votre compte Spotify dans Paramètres → Intégrations.");
        }
        JSONArray devices = apiRequest(context, "GET", "/me/player/devices", null)
                .optJSONArray("devices");
        String deviceId = null;
        if (devices != null) {
            for (int i = 0; i < devices.length(); i++) {
                JSONObject device = devices.optJSONObject(i);
                if (device == null) continue;
                if (device.optBoolean("is_active")) {
                    deviceId = device.optString("id", "");
                    break;
                }
                if (deviceId == null) deviceId = device.optString("id", "");
            }
        }
        if (deviceId == null || deviceId.isEmpty()) {
            throw new IllegalStateException(
                    "Aucun appareil Spotify disponible. Ouvrez Spotify sur ce téléphone puis réessayez.");
        }

        JSONObject request = new JSONObject();
        String cleanQuery = query == null ? "" : query.trim();
        String trackName;
        if (cleanQuery.isEmpty()) {
            JSONObject currentPlayback = apiRequest(context, "GET", "/me/player", null);
            JSONObject currentTrack = currentPlayback.optJSONObject("item");
            if (currentTrack != null && !currentTrack.optString("uri", "").isEmpty()) {
                if (currentPlayback.optBoolean("is_playing")) {
                    return "Spotify diffuse déjà « "
                            + currentTrack.optString("name", "un titre") + " ».";
                }
                apiRequest(
                        context,
                        "PUT",
                        "/me/player/play?device_id=" + form(deviceId),
                        new JSONObject());
                awaitPlayback(context);
                return "Lecture Spotify reprise : "
                        + currentTrack.optString("name", "votre titre") + ".";
            }
            JSONArray saved = apiRequest(context, "GET", "/me/tracks?limit=25", null)
                    .optJSONArray("items");
            List<String> uris = new ArrayList<>();
            if (saved != null) {
                for (int i = 0; i < saved.length(); i++) {
                    JSONObject item = saved.optJSONObject(i);
                    JSONObject track = item == null ? null : item.optJSONObject("track");
                    String uri = track == null ? "" : track.optString("uri", "");
                    if (!uri.isEmpty()) uris.add(uri);
                }
            }
            if (uris.isEmpty()) {
                request = new JSONObject();
                trackName = "votre lecture Spotify en pause";
            } else {
                request.put("uris", new JSONArray(uris));
                trackName = "vos titres enregistrés";
            }
        } else {
            JSONObject results = apiRequest(
                    context,
                    "GET",
                    "/search?type=track&limit=1&q=" + form(cleanQuery),
                    null);
            JSONArray tracks = results.optJSONObject("tracks") == null
                    ? null : results.optJSONObject("tracks").optJSONArray("items");
            JSONObject selected = tracks == null ? null : tracks.optJSONObject(0);
            String uri = selected == null ? "" : selected.optString("uri", "");
            if (uri.isEmpty()) {
                throw new IllegalStateException("Spotify n’a trouvé aucun titre pour « "
                        + cleanQuery + " ».");
            }
            request.put("uris", new JSONArray().put(uri));
            trackName = selected.optString("name", cleanQuery);
        }
        apiRequest(
                context,
                "PUT",
                "/me/player/play?device_id=" + form(deviceId),
                request);
        awaitPlayback(context);
        return "Lecture Spotify démarrée : " + trackName + ".";
    }

    private static void awaitPlayback(Context context) throws IOException, JSONException {
        long deadline = System.currentTimeMillis() + 5_000;
        do {
            JSONObject playback = apiRequest(context, "GET", "/me/player", null);
            if (playback.optBoolean("is_playing")) return;
            try {
                Thread.sleep(250);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IOException("La vérification de la lecture Spotify a été interrompue.");
            }
        } while (System.currentTimeMillis() < deadline);
        throw new IOException(
                "Spotify a accepté la demande, mais ne confirme pas que la lecture a démarré.");
    }

    private static JSONObject apiRequest(
            Context context, String method, String path, JSONObject body)
            throws IOException, JSONException {
        String accessToken = accessToken(context);
        HttpURLConnection connection = open(
                "https://api.spotify.com/v1" + path, method, "Bearer " + accessToken);
        if (body != null) {
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            try (OutputStream output = connection.getOutputStream()) {
                output.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
        }
        return readResponse(connection);
    }

    private static String accessToken(Context context) throws IOException, JSONException {
        SharedPreferences prefs = preferences(context);
        String access = readSecret(context, KEY_ACCESS_TOKEN);
        long expiresAt = prefs.getLong(KEY_EXPIRES_AT, 0);
        if (!access.isEmpty() && expiresAt > System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(60)) {
            return access;
        }
        String refreshToken = readSecret(context, KEY_REFRESH_TOKEN);
        if (refreshToken.isEmpty()) {
            throw new IllegalStateException("Reconnectez votre compte Spotify dans les paramètres.");
        }
        JSONObject token = tokenRequest(
                "grant_type=refresh_token"
                        + "&refresh_token=" + form(refreshToken)
                        + "&client_id=" + form(clientId(context)));
        storeTokens(context, token, refreshToken);
        String refreshed = readSecret(context, KEY_ACCESS_TOKEN);
        if (refreshed.isEmpty()) {
            throw new IOException("Spotify n’a pas renvoyé de jeton utilisable.");
        }
        return refreshed;
    }

    private static JSONObject tokenRequest(String formBody)
            throws IOException, JSONException {
        HttpURLConnection connection = open(
                "https://accounts.spotify.com/api/token", "POST", null);
        connection.setDoOutput(true);
        connection.setRequestProperty(
                "Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        try (OutputStream output = connection.getOutputStream()) {
            output.write(formBody.getBytes(StandardCharsets.UTF_8));
        }
        JSONObject token = readResponse(connection);
        if (token.optString("access_token").isEmpty()) {
            throw new IOException("Spotify n’a pas autorisé la connexion.");
        }
        return token;
    }

    private static void storeTokens(Context context, JSONObject token, String oldRefresh)
            throws IOException {
        SharedPreferences prefs = preferences(context);
        String access = token.optString("access_token", "");
        String refresh = token.optString("refresh_token", oldRefresh);
        if (access.isEmpty() || refresh.isEmpty()) {
            throw new IOException("Spotify n’a pas fourni les jetons requis.");
        }
        saveSecret(context, KEY_ACCESS_TOKEN, access);
        saveSecret(context, KEY_REFRESH_TOKEN, refresh);
        long expiresIn = Math.max(60, token.optLong("expires_in", 3600));
        prefs.edit().putLong(
                KEY_EXPIRES_AT,
                System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(expiresIn)).apply();
    }

    private static HttpURLConnection open(String url, String method, String authorization)
            throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setRequestMethod(method);
        connection.setConnectTimeout(12_000);
        connection.setReadTimeout(20_000);
        connection.setRequestProperty("Accept", "application/json");
        if (authorization != null) connection.setRequestProperty("Authorization", authorization);
        return connection;
    }

    private static JSONObject readResponse(HttpURLConnection connection)
            throws IOException, JSONException {
        try {
            int status = connection.getResponseCode();
            InputStream stream = status >= 400
                    ? connection.getErrorStream() : connection.getInputStream();
            String response = stream == null ? "" : readAll(stream);
            if (status < 200 || status >= 300) {
                String detail = response;
                try {
                    JSONObject error = new JSONObject(response);
                    JSONObject nested = error.optJSONObject("error");
                    if (nested != null) detail = nested.optString("message", detail);
                    else detail = error.optString("error_description", detail);
                } catch (JSONException ignored) {
                    // Preserve the HTTP body when Spotify does not return JSON.
                }
                if (status == 403) {
                    throw new IOException(
                            "Spotify refuse la lecture. La lecture par API nécessite Spotify Premium; "
                                    + detail);
                }
                throw new IOException("Spotify (HTTP " + status + ") : " + detail);
            }
            return response.isEmpty() ? new JSONObject() : new JSONObject(response);
        } finally {
            connection.disconnect();
        }
    }

    private static String readAll(InputStream input) throws IOException {
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = stream.read(buffer)) != -1) output.write(buffer, 0, read);
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static void saveSecret(Context context, String key, String value)
            throws IOException {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keystoreKey());
            byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            byte[] stored = new byte[cipher.getIV().length + encrypted.length];
            System.arraycopy(cipher.getIV(), 0, stored, 0, cipher.getIV().length);
            System.arraycopy(encrypted, 0, stored, cipher.getIV().length, encrypted.length);
            preferences(context).edit().putString(
                    key, Base64.encodeToString(stored, Base64.NO_WRAP)).apply();
        } catch (Exception exception) {
            throw new IOException("Impossible de protéger les jetons Spotify sur cet appareil.", exception);
        }
    }

    private static String readSecret(Context context, String key) throws IOException {
        String stored = preferences(context).getString(key, "");
        if (stored.isEmpty()) return "";
        try {
            byte[] bytes = Base64.decode(stored, Base64.NO_WRAP);
            int ivLength = 12;
            if (bytes.length <= ivLength) throw new IOException("Jeton Spotify chiffré invalide.");
            byte[] iv = new byte[ivLength];
            byte[] encrypted = new byte[bytes.length - ivLength];
            System.arraycopy(bytes, 0, iv, 0, ivLength);
            System.arraycopy(bytes, ivLength, encrypted, 0, encrypted.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, keystoreKey(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IOException("Impossible de déchiffrer le compte Spotify lié.", exception);
        }
    }

    private static SecretKey keystoreKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(KEYSTORE_ALIAS)) {
            return (SecretKey) store.getKey(KEYSTORE_ALIAS, null);
        }
        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build();
        generator.init(spec);
        return generator.generateKey();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    private static void clearPendingAuthorization(SharedPreferences prefs) {
        prefs.edit()
                .remove(KEY_STATE)
                .remove(KEY_VERIFIER)
                .remove(KEY_REDIRECT_URI)
                .apply();
    }

    private static String randomString(int length) {
        final char[] alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
                .toCharArray();
        SecureRandom random = new SecureRandom();
        StringBuilder value = new StringBuilder(length);
        for (int i = 0; i < length; i++) value.append(alphabet[random.nextInt(alphabet.length)]);
        return value.toString();
    }

    private static String form(String value) throws IOException {
        return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
    }
}
