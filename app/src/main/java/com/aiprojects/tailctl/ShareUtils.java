package com.aiprojects.tailctl;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Helper for staging SAF/Share content URIs into app cache with real display names
 * so root tailscale CLI can transmit them via Taildrop.
 */
public final class ShareUtils {

    public static String queryDisplayName(Context ctx, Uri uri) {
        String name = null;
        if ("content".equalsIgnoreCase(uri.getScheme())) {
            Cursor c = null;
            try {
                c = ctx.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
                if (c != null && c.moveToFirst()) {
                    int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0) name = c.getString(idx);
                }
            } catch (Throwable ignored) {
            } finally {
                if (c != null) c.close();
            }
        }
        if (name == null || name.trim().isEmpty()) {
            String last = uri.getLastPathSegment();
            if (last != null) {
                int slash = last.lastIndexOf('/');
                name = slash >= 0 ? last.substring(slash + 1) : last;
            }
        }
        if (name == null || name.trim().isEmpty()) {
            name = "file_" + System.currentTimeMillis();
        }
        // Sanitize path separators
        name = name.replace('/', '_').replace('\\', '_');
        return name;
    }

    public static List<File> stageUris(Context ctx, List<Uri> uris) throws Exception {
        File stageDir = new File(ctx.getCacheDir(), "send_" + System.currentTimeMillis());
        if (!stageDir.exists() && !stageDir.mkdirs()) {
            throw new IllegalStateException("无法创建缓存目录");
        }
        ContentResolver cr = ctx.getContentResolver();
        List<File> outFiles = new ArrayList<>();
        byte[] buf = new byte[65536];

        for (Uri uri : uris) {
            if (uri == null) continue;
            String name = queryDisplayName(ctx, uri);
            File target = uniqueFile(stageDir, name);
            InputStream in = cr.openInputStream(uri);
            if (in == null) {
                throw new IllegalStateException("无法读取文件：" + name);
            }
            try (InputStream is = in; FileOutputStream os = new FileOutputStream(target)) {
                int n;
                while ((n = is.read(buf)) != -1) {
                    os.write(buf, 0, n);
                }
                os.flush();
            }
            outFiles.add(target);
        }
        return outFiles;
    }

    public static File stagePlainText(Context ctx, String text) throws Exception {
        File stageDir = new File(ctx.getCacheDir(), "send_" + System.currentTimeMillis());
        stageDir.mkdirs();
        File target = new File(stageDir, "shared_text_" + System.currentTimeMillis() + ".txt");
        try (FileOutputStream os = new FileOutputStream(target)) {
            os.write(text.getBytes(StandardCharsets.UTF_8));
            os.flush();
        }
        return target;
    }

    public static void cleanupStage(List<File> files) {
        if (files == null || files.isEmpty()) return;
        File parent = files.get(0).getParentFile();
        for (File f : files) {
            try {
                f.delete();
            } catch (Throwable ignored) {
            }
        }
        if (parent != null && parent.getName().startsWith("send_")) {
            try {
                parent.delete();
            } catch (Throwable ignored) {
            }
        }
    }

    private static File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            File cand = new File(dir, base + "_" + i + ext);
            if (!cand.exists()) return cand;
        }
        return new File(dir, System.currentTimeMillis() + "_" + name);
    }
}
