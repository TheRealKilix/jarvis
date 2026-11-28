package com.jarvis.mobile;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.regex.Pattern;

public final class UpdateFileProvider extends ContentProvider {
    private static final Pattern APK_NAME = Pattern.compile("Jarvis-[A-Za-z0-9._-]+\\.apk");

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(
            Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File apk = resolve(uri);
        if (apk == null) return null;
        String[] columns = projection == null
                ? new String[]{android.provider.OpenableColumns.DISPLAY_NAME,
                android.provider.OpenableColumns.SIZE}
                : projection;
        MatrixCursor cursor = new MatrixCursor(columns);
        Object[] values = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (android.provider.OpenableColumns.DISPLAY_NAME.equals(columns[i])) {
                values[i] = apk.getName();
            } else if (android.provider.OpenableColumns.SIZE.equals(columns[i])) {
                values[i] = apk.length();
            }
        }
        cursor.addRow(values);
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return resolve(uri) == null ? null : "application/vnd.android.package-archive";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Updates are read-only.");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Updates are read-only.");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Updates are read-only.");
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File apk = resolve(uri);
        if (apk == null || !"r".equals(mode)) {
            throw new FileNotFoundException("APK de mise à jour indisponible.");
        }
        return ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    private File resolve(Uri uri) {
        if (getContext() == null) return null;
        String name = uri.getLastPathSegment();
        if (name == null || !APK_NAME.matcher(name).matches()) return null;
        File directory = new File(getContext().getFilesDir(), "updates");
        File candidate = new File(directory, name);
        try {
            if (!candidate.getCanonicalFile().getParentFile().equals(directory.getCanonicalFile())
                    || !candidate.isFile()) {
                return null;
            }
            return candidate;
        } catch (java.io.IOException exception) {
            return null;
        }
    }
}
