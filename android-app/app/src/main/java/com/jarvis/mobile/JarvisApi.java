package com.jarvis.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

final class JarvisApi {
    private static final String PREFERENCES = "jarvis_mobile";
    private static final String SERVER_KEY = "server_url";
    private static final String SERVER_CONFIRMED_KEY = "server_confirmed";
    private static final String SESSION_KEY = "session_token";
    private static final String ACTIVE_CONVERSATION_KEY = "active_conversation_id";
    private static final String MODEL_KEY = "selected_model";
    private static final String WAKE_ENABLED_KEY = "wake_word_enabled";
    private static final String COOKIE_NAME = "jarvis_session";

    interface StreamListener {
        void onChunk(String chunk);
    }

    private final SharedPreferences preferences;

    JarvisApi(Context context) {
        preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
        String oldServer = preferences.getString(SERVER_KEY, "");
        if (oldServer.toLowerCase(java.util.Locale.ROOT).endsWith(".trycloudflare.com")) {
            preferences.edit()
                    .putString(SERVER_KEY, BuildConfig.DEFAULT_SERVER_URL)
                    .putBoolean(SERVER_CONFIRMED_KEY, false)
                    .remove(SESSION_KEY)
                    .apply();
        }
    }

    String getServerUrl() {
        return preferences.getString(SERVER_KEY, BuildConfig.DEFAULT_SERVER_URL);
    }

    void setServerUrl(String value) {
        String oldUrl = getServerUrl();
        SharedPreferences.Editor editor = preferences.edit().putString(SERVER_KEY, value);
        if (!oldUrl.equals(value)) {
            editor.remove(SESSION_KEY).putBoolean(SERVER_CONFIRMED_KEY, false);
        }
        editor.apply();
    }

    boolean isServerConfirmed() {
        return preferences.getBoolean(SERVER_CONFIRMED_KEY, false);
    }

    void setServerConfirmed() {
        preferences.edit().putBoolean(SERVER_CONFIRMED_KEY, true).apply();
    }

    String getSessionToken() {
        return preferences.getString(SESSION_KEY, "");
    }

    void clearSession() {
        preferences.edit().remove(SESSION_KEY).apply();
    }

    void setActiveConversationId(String conversationId) {
        preferences.edit().putString(ACTIVE_CONVERSATION_KEY, conversationId).apply();
    }

    String getActiveConversationId() {
        return preferences.getString(ACTIVE_CONVERSATION_KEY, "");
    }

    void setSelectedModel(String model) {
        preferences.edit().putString(MODEL_KEY, model).apply();
    }

    String getSelectedModel() {
        return preferences.getString(MODEL_KEY, "");
    }

    void setWakeWordEnabled(boolean enabled) {
        preferences.edit().putBoolean(WAKE_ENABLED_KEY, enabled).apply();
    }

    boolean isWakeWordEnabled() {
        return preferences.getBoolean(WAKE_ENABLED_KEY, false);
    }

    static String normalizeServerUrl(String value) throws IllegalArgumentException {
        String candidate = value == null ? "" : value.trim().replaceAll("/+$", "");
        try {
            URI uri = new URI(candidate);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null
                    || uri.getUserInfo() != null
                    || uri.getQuery() != null
                    || uri.getFragment() != null) {
                throw new IllegalArgumentException(
                        "Saisissez une adresse HTTPS valide, sans identifiant ni paramètre.");
            }
            return candidate;
        } catch (URISyntaxException exception) {
            throw new IllegalArgumentException("Cette adresse n’est pas valide.");
        }
    }

    JSONObject getMe() throws IOException, JSONException {
        return request("GET", "/api/me", null);
    }

    JSONObject getHealth() throws IOException, JSONException {
        return request("GET", "/api/health", null);
    }

    JSONObject register(String email, String password, String confirmation)
            throws IOException, JSONException {
        JSONObject body = new JSONObject()
                .put("email", email)
                .put("password", password)
                .put("confirm_password", confirmation);
        return request("POST", "/api/register", body);
    }

    JSONObject login(String email, String password) throws IOException, JSONException {
        HttpURLConnection connection = open("POST", "/api/login", new JSONObject()
                .put("email", email)
                .put("password", password));
        try {
            JSONObject result = readJsonResponse(connection);
            String token = sessionToken(connection.getHeaderFields());
            if (token.isEmpty()) {
                throw new IOException("Le serveur n’a pas créé de session. Vérifiez l’URL HTTPS.");
            }
            preferences.edit().putString(SESSION_KEY, token).apply();
            return result;
        } finally {
            connection.disconnect();
        }
    }

    JSONObject logout() throws IOException, JSONException {
        try {
            return request("POST", "/api/logout", new JSONObject());
        } finally {
            clearSession();
        }
    }

    JSONObject getModels() throws IOException, JSONException {
        return request("GET", "/api/models", null);
    }

    JSONObject getSettings() throws IOException, JSONException {
        return request("GET", "/api/ai-settings", null);
    }

    JSONObject setModel(String model) throws IOException, JSONException {
        return request("PUT", "/api/ai-settings", new JSONObject().put("model", model));
    }

    JSONObject getStats() throws IOException, JSONException {
        return request("GET", "/api/system/stats", null);
    }

    JSONArray getConversations() throws IOException, JSONException {
        return request("GET", "/api/conversations", null).optJSONArray("conversations");
    }

    JSONObject createConversation() throws IOException, JSONException {
        return request("POST", "/api/conversations", new JSONObject());
    }

    JSONObject getConversation(String id) throws IOException, JSONException {
        return request("GET", "/api/conversations/" + Uri.encode(id), null);
    }

    JSONObject renameConversation(String id, String title) throws IOException, JSONException {
        return request(
                "PATCH",
                "/api/conversations/" + Uri.encode(id),
                new JSONObject().put("title", title));
    }

    JSONObject deleteConversation(String id) throws IOException, JSONException {
        return request("DELETE", "/api/conversations/" + Uri.encode(id), null);
    }

    void streamMessage(String conversationId, String message, String model, StreamListener listener)
            throws IOException, JSONException {
        JSONObject body = new JSONObject()
                .put("message", message)
                .put("model", model);
        HttpURLConnection connection = open(
                "POST",
                "/api/conversations/" + Uri.encode(conversationId) + "/messages",
                body);
        connection.setReadTimeout(0);
        try {
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                throw responseError(connection);
            }

            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    connection.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.startsWith("data:")) continue;
                    JSONObject event = new JSONObject(line.substring(5).trim());
                    String type = event.optString("type");
                    if ("chunk".equals(type)) {
                        listener.onChunk(event.optString("content"));
                    } else if ("error".equals(type)) {
                        throw new IOException(event.optString("message", "La génération a échoué."));
                    } else if ("done".equals(type)) {
                        return;
                    }
                }
            }
        } finally {
            connection.disconnect();
        }
    }

    private JSONObject request(String method, String path, JSONObject body)
            throws IOException, JSONException {
        HttpURLConnection connection = open(method, path, body);
        try {
            return readJsonResponse(connection);
        } finally {
            connection.disconnect();
        }
    }

    private HttpURLConnection open(String method, String path, JSONObject body)
            throws IOException {
        String url = getServerUrl() + path;
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setRequestMethod(method);
        connection.setConnectTimeout(20_000);
        connection.setReadTimeout(30_000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/json");
        String token = getSessionToken();
        if (!token.isEmpty()) {
            connection.setRequestProperty("Cookie", COOKIE_NAME + "=" + token);
        }
        if (body != null) {
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                    connection.getOutputStream(), StandardCharsets.UTF_8))) {
                writer.write(body.toString());
            }
        }
        return connection;
    }

    private JSONObject readJsonResponse(HttpURLConnection connection)
            throws IOException, JSONException {
        int status = connection.getResponseCode();
        InputStream stream = status >= 200 && status < 300
                ? connection.getInputStream()
                : connection.getErrorStream();
        String responseText = stream == null ? "" : readText(stream);
        JSONObject result;
        try {
            result = responseText.isEmpty() ? new JSONObject() : new JSONObject(responseText);
        } catch (JSONException exception) {
            if (status < 200 || status >= 300) throw new IOException("Erreur HTTP " + status);
            throw exception;
        }
        if (status < 200 || status >= 300) {
            String detail = result.optString("detail", "");
            if (detail.isEmpty()) detail = result.optString("message", "");
            if (detail.isEmpty()) detail = "Erreur HTTP " + status;
            throw new IOException(detail);
        }
        return result;
    }

    private IOException responseError(HttpURLConnection connection) throws IOException {
        int status = connection.getResponseCode();
        InputStream stream = connection.getErrorStream();
        String responseText = stream == null ? "" : readText(stream);
        try {
            JSONObject result = new JSONObject(responseText);
            String detail = result.optString("detail", "");
            if (detail.isEmpty()) detail = result.optString("message", "");
            if (!detail.isEmpty()) return new IOException(detail);
        } catch (JSONException ignored) {
            // Fall through to the HTTP status when the server did not return JSON.
        }
        return new IOException(responseText.isEmpty() ? "Erreur HTTP " + status : responseText);
    }

    private String readText(InputStream stream) throws IOException {
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (text.length() > 0) text.append('\n');
                text.append(line);
            }
        }
        return text.toString();
    }

    private String sessionToken(Map<String, List<String>> headers) {
        if (headers == null) return "";
        for (Map.Entry<String, List<String>> header : headers.entrySet()) {
            if (header.getKey() == null || !header.getKey().equalsIgnoreCase("Set-Cookie")) continue;
            for (String cookie : header.getValue()) {
                String prefix = COOKIE_NAME + "=";
                if (!cookie.startsWith(prefix)) continue;
                String value = cookie.substring(prefix.length()).split(";", 2)[0].trim();
                if (!value.isEmpty()) return value;
            }
        }
        return "";
    }
}
