package com.jarvis.mobile;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

final class AppUpdater {
    private static final String RELEASE_API =
            "https://api.github.com/repos/TheRealKilix/jarvis/releases/latest";
    private static final String APK_ASSET_NAME = "Jarvis.apk";
    private static final long MAX_APK_BYTES = 80L * 1024L * 1024L;

    static final class Update {
        final String version;
        final String tag;
        final String downloadUrl;
        final String notes;

        Update(String version, String tag, String downloadUrl, String notes) {
            this.version = version;
            this.tag = tag;
            this.downloadUrl = downloadUrl;
            this.notes = notes;
        }
    }

    private AppUpdater() {
    }

    static Update checkForUpdate() throws Exception {
        HttpURLConnection connection = open(RELEASE_API);
        try {
            int status = connection.getResponseCode();
            requireHttps(connection);
            if (status == HttpURLConnection.HTTP_NOT_FOUND) return null;
            if (status < 200 || status >= 300) {
                throw new IOException("GitHub a répondu HTTP " + status + ".");
            }
            JSONObject release = new JSONObject(readAll(connection.getInputStream(), 1_000_000));
            if (release.optBoolean("draft") || release.optBoolean("prerelease")) return null;
            String tag = release.optString("tag_name", "").trim();
            String version = normalizeVersion(tag);
            if (compareVersions(version, BuildConfig.VERSION_NAME) <= 0) return null;

            JSONArray assets = release.optJSONArray("assets");
            if (assets == null) throw new IOException("La version " + tag + " n’a pas d’APK.");
            String url = null;
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.optJSONObject(i);
                if (asset != null && APK_ASSET_NAME.equals(asset.optString("name"))
                        && "uploaded".equals(asset.optString("state"))
                        && asset.optLong("size", 0) > 0) {
                    url = asset.optString("browser_download_url", "");
                    break;
                }
            }
            if (url == null || !url.startsWith("https://")) {
                throw new IOException("L’APK de la version " + tag + " est introuvable.");
            }
            return new Update(version, tag, url, release.optString("body", ""));
        } finally {
            connection.disconnect();
        }
    }

    static File downloadAndVerify(Context context, Update update) throws Exception {
        File directory = new File(context.getFilesDir(), "updates");
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IOException("Impossible de préparer le téléchargement de la mise à jour.");
        }
        String safeVersion = update.version.replaceAll("[^A-Za-z0-9._-]", "_");
        File apk = new File(directory, "Jarvis-" + safeVersion + ".apk");
        File partial = new File(directory, "Jarvis-" + safeVersion + ".apk.part");
        if (apk.exists() && !apk.delete()) {
            throw new IOException("Impossible de remplacer un ancien téléchargement.");
        }
        HttpURLConnection connection = open(update.downloadUrl);
        try {
            int status = connection.getResponseCode();
            requireHttps(connection);
            if (status < 200 || status >= 300) {
                throw new IOException("Le téléchargement GitHub a échoué (HTTP " + status + ").");
            }
            long declaredSize = connection.getContentLengthLong();
            if (declaredSize > MAX_APK_BYTES) {
                throw new IOException("La taille de l’APK dépasse la limite autorisée.");
            }
            long written = 0;
            try (InputStream input = new BufferedInputStream(connection.getInputStream());
                 BufferedOutputStream output = new BufferedOutputStream(new FileOutputStream(partial))) {
                byte[] buffer = new byte[32 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    written += count;
                    if (written > MAX_APK_BYTES) {
                        throw new IOException("Le téléchargement dépasse la limite autorisée.");
                    }
                    output.write(buffer, 0, count);
                }
            }
            if (written == 0 || (declaredSize >= 0 && declaredSize != written)) {
                throw new IOException("Le téléchargement de l’APK est incomplet.");
            }
            if (!partial.renameTo(apk)) {
                throw new IOException("Impossible de finaliser le fichier APK.");
            }
            verifyPackageAndSignature(context, apk);
            return apk;
        } catch (Exception exception) {
            if (partial.exists()) partial.delete();
            if (apk.exists()) apk.delete();
            throw exception;
        } finally {
            connection.disconnect();
        }
    }

    static Uri contentUri(Context context, File apk) {
        Uri base = Uri.parse("content://" + context.getPackageName() + ".updates/");
        return base.buildUpon().appendPath(apk.getName()).build();
    }

    private static void verifyPackageAndSignature(Context context, File apk) throws Exception {
        PackageManager manager = context.getPackageManager();
        PackageInfo downloaded = packageInfoFromArchive(manager, apk);
        if (downloaded == null || downloaded.applicationInfo == null
                || !context.getPackageName().equals(downloaded.packageName)) {
            throw new IOException("Cet APK n’est pas l’application JARVIS officielle.");
        }
        long downloadedVersion = packageVersionCode(downloaded);
        if (downloadedVersion <= BuildConfig.VERSION_CODE) {
            throw new IOException("L’APK téléchargé n’est pas plus récent que cette version.");
        }
        PackageInfo installed = installedPackageInfo(manager, context.getPackageName());
        Signature[] expected = signatures(installed);
        Signature[] actual = signatures(downloaded);
        if (expected.length == 0 || expected.length != actual.length) {
            throw new IOException("La signature de l’APK ne correspond pas à cette installation.");
        }
        for (int i = 0; i < expected.length; i++) {
            if (!MessageDigest.isEqual(expected[i].toByteArray(), actual[i].toByteArray())) {
                throw new IOException("La signature de l’APK ne correspond pas à cette installation.");
            }
        }
    }

    private static PackageInfo packageInfoFromArchive(PackageManager manager, File apk) {
        if (Build.VERSION.SDK_INT >= 33) {
            return manager.getPackageArchiveInfo(
                    apk.getAbsolutePath(),
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES));
        }
        return manager.getPackageArchiveInfo(apk.getAbsolutePath(),
                Build.VERSION.SDK_INT >= 28
                        ? PackageManager.GET_SIGNING_CERTIFICATES
                        : PackageManager.GET_SIGNATURES);
    }

    private static PackageInfo installedPackageInfo(PackageManager manager, String packageName)
            throws PackageManager.NameNotFoundException {
        if (Build.VERSION.SDK_INT >= 33) {
            return manager.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES));
        }
        return manager.getPackageInfo(packageName, Build.VERSION.SDK_INT >= 28
                ? PackageManager.GET_SIGNING_CERTIFICATES
                : PackageManager.GET_SIGNATURES);
    }

    private static Signature[] signatures(PackageInfo info) {
        if (Build.VERSION.SDK_INT >= 28 && info.signingInfo != null) {
            return info.signingInfo.getApkContentsSigners();
        }
        return info.signatures == null ? new Signature[0] : info.signatures;
    }

    private static long packageVersionCode(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    private static HttpURLConnection open(String address) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(12_000);
        connection.setReadTimeout(20_000);
        connection.setInstanceFollowRedirects(true);
        connection.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream");
        connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        connection.setRequestProperty("User-Agent", "JARVIS-Android/" + BuildConfig.VERSION_NAME);
        return connection;
    }

    private static void requireHttps(HttpURLConnection connection) throws IOException {
        if (!"https".equalsIgnoreCase(connection.getURL().getProtocol())) {
            throw new IOException("GitHub a renvoyé une URL non chiffrée.");
        }
    }

    private static String normalizeVersion(String tag) throws IOException {
        String version = tag.replaceFirst("^[vV]", "");
        if (!version.matches("\\d+(?:\\.\\d+){1,3}")) {
            throw new IOException("Version GitHub invalide : " + tag);
        }
        return version;
    }

    private static int compareVersions(String first, String second) {
        String[] left = first.split("\\.");
        String[] right = second.split("\\.");
        for (int i = 0; i < Math.max(left.length, right.length); i++) {
            long a = i < left.length ? Long.parseLong(left[i]) : 0;
            long b = i < right.length ? Long.parseLong(right[i]) : 0;
            int comparison = Long.compare(a, b);
            if (comparison != 0) return comparison;
        }
        return 0;
    }

    private static String readAll(InputStream input, int maxBytes) throws IOException {
        try (InputStream stream = input;
             java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = stream.read(buffer)) != -1) {
                if (output.size() + count > maxBytes) {
                    throw new IOException("Réponse GitHub trop volumineuse.");
                }
                output.write(buffer, 0, count);
            }
            return new String(output.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }
}
