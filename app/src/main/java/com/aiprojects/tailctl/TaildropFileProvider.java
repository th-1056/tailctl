package com.aiprojects.tailctl;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.Locale;

/**
 * Minimal zero-dependency ContentProvider for safely opening and sharing files
 * copied into getCacheDir()/preview/.
 */
public final class TaildropFileProvider extends ContentProvider {

    public static final String AUTHORITY = "com.aiprojects.tailctl.files";

    public static Uri uriForPreviewFile(String fileName) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("preview")
                .appendPath(fileName)
                .build();
    }

    public static String guessMimeType(String fileName) {
        if (fileName == null) return "*/*";
        int dot = fileName.lastIndexOf('.');
        if (dot >= 0 && dot < fileName.length() - 1) {
            String ext = fileName.substring(dot + 1).toLowerCase(Locale.US);
            String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (mime != null && !mime.isEmpty()) return mime;
            if ("md".equals(ext) || "log".equals(ext) || "json".equals(ext) || "yaml".equals(ext) || "yml".equals(ext)) {
                return "text/plain";
            }
        }
        return "*/*";
    }

    private File resolveFile(Uri uri) throws FileNotFoundException {
        if (getContext() == null) throw new FileNotFoundException("No context");
        java.util.List<String> segs = uri.getPathSegments();
        if (segs == null || segs.size() != 2 || !"preview".equals(segs.get(0))) {
            throw new FileNotFoundException("Invalid uri: " + uri);
        }
        String name = segs.get(1);
        if (name.contains("/") || name.contains("..")) {
            throw new FileNotFoundException("Unsafe filename");
        }
        File dir = new File(getContext().getCacheDir(), "preview");
        File f = new File(dir, name);
        if (!f.exists() || !f.isFile()) {
            throw new FileNotFoundException("Missing file: " + name);
        }
        return f;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        try {
            File f = resolveFile(uri);
            String[] cols = (projection != null && projection.length > 0)
                    ? projection
                    : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
            MatrixCursor cursor = new MatrixCursor(cols, 1);
            Object[] row = new Object[cols.length];
            for (int i = 0; i < cols.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                    row[i] = f.getName();
                } else if (OpenableColumns.SIZE.equals(cols[i])) {
                    row[i] = f.length();
                } else {
                    row[i] = null;
                }
            }
            cursor.addRow(row);
            return cursor;
        } catch (Throwable e) {
            return null;
        }
    }

    @Override
    public String getType(Uri uri) {
        java.util.List<String> segs = uri.getPathSegments();
        if (segs != null && segs.size() == 2) {
            return guessMimeType(segs.get(1));
        }
        return "*/*";
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = resolveFile(uri);
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
