package in.compactintelligence.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.provider.MediaStore;
import android.util.Log;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class ModelStorageHelper {
    private static final String TAG = "ModelStorageHelper";
    private static final String PREFS_NAME = "compact_model_prefs";
    private static final String KEY_ACTIVE_DOWNLOAD_URL = "active_download_url";
    private static final String KEY_ACTIVE_DOWNLOAD_FILE = "active_download_file";
    private static final String KEY_PUBLIC_PATH_PREFIX = "public_path_";
    private static final String KEY_SAVED_MODEL_PATH = "saved_model_path";
    private static final String DOWNLOAD_SUBDIR = "CompactIntelligence";
    private static final int META_MAGIC = 0x4349444C; // "CIDL"
    private static final long MIN_VALID_GGUF_BYTES = 1024L * 1024L;
    private static final long MIN_PUBLIC_COPY_HEADROOM_BYTES = 512L * 1024L * 1024L;

    static final String DEFAULT_MODEL_URL =
        "https://sias-indic-pipeline.s3.us-east-1.amazonaws.com/scratch/site/opd-dense-v16-step1415/mobile-formats/gguf-q4_0/model.gguf?X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Credential=AKIAQLEBWJUKB4YPOOP4%2F20261204%2Fus-east-1%2Fs3%2Faws4_request&X-Amz-Date=20261204T094759Z&X-Amz-Expires=604800&X-Amz-SignedHeaders=host&X-Amz-Signature=04043f8f5b92d635e2c06c12901b4823ee22872b28bda808cabaeb69454225f4";
    static final String DEFAULT_MODEL_FILE = "opd-dense-v16-q4_0.gguf";
    static final String DEFAULT_ALIAS = "terminus-opd-v16:q4_0";

    private ModelStorageHelper() {}

    static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    static File getModelsDir(Context ctx) {
        File dir = new File(ctx.getApplicationContext().getFilesDir(), "models");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    static File getExternalModelsDir(Context ctx) {
        File dir = ctx.getApplicationContext().getExternalFilesDir("models");
        if (dir != null && !dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    static String sanitizeFileName(String rawName) {
        String base = rawName != null ? new File(rawName).getName() : DEFAULT_MODEL_FILE;
        String safe = base.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (safe.isEmpty() || ".".equals(safe) || "..".equals(safe)) {
            return DEFAULT_MODEL_FILE;
        }
        return safe;
    }

    static boolean hasValidGgufMagic(File file) {
        if (file == null || !file.isFile() || file.length() < MIN_VALID_GGUF_BYTES) {
            return false;
        }
        byte[] hdr = new byte[4];
        try (FileInputStream fis = new FileInputStream(file)) {
            int read = fis.read(hdr);
            return read == 4 && hdr[0] == 'G' && hdr[1] == 'G' && hdr[2] == 'U' && hdr[3] == 'F';
        } catch (Exception e) {
            return false;
        }
    }

    static boolean hasValidGgufMagic(byte[] hdr) {
        return hdr != null && hdr.length >= 4
            && hdr[0] == 'G' && hdr[1] == 'G' && hdr[2] == 'U' && hdr[3] == 'F';
    }

    static List<File> listInstalledModelFiles(Context ctx) {
        Map<String, File> byName = new LinkedHashMap<>();
        collectValidGguf(getModelsDir(ctx), byName);
        collectValidGguf(getExternalModelsDir(ctx), byName);
        return new ArrayList<>(byName.values());
    }

    private static void collectValidGguf(File dir, Map<String, File> out) {
        if (dir == null || !dir.isDirectory()) return;
        File[] files = dir.listFiles((d, name) -> name.toLowerCase().endsWith(".gguf"));
        if (files == null) return;
        Arrays.sort(files, Comparator.comparing(File::getName));
        for (File f : files) {
            if (!out.containsKey(f.getName()) && hasValidGgufMagic(f)) {
                out.put(f.getName(), f);
            }
        }
    }

    static File findInstalledModel(Context ctx, String safeName) {
        File primary = new File(getModelsDir(ctx), safeName);
        if (hasValidGgufMagic(primary)) return primary;
        File extDir = getExternalModelsDir(ctx);
        if (extDir != null) {
            File ext = new File(extDir, safeName);
            if (hasValidGgufMagic(ext)) return ext;
        }
        return null;
    }

    static long getAvailableBytes(File path) {
        try {
            File target = path;
            while (target != null && !target.exists()) {
                target = target.getParentFile();
            }
            if (target == null) return Long.MAX_VALUE;
            StatFs stat = new StatFs(target.getAbsolutePath());
            return stat.getAvailableBytes();
        } catch (Exception e) {
            return Long.MAX_VALUE;
        }
    }

    static void saveLastDownloadRequest(Context ctx, String url, String safeName) {
        prefs(ctx).edit()
            .putString(KEY_ACTIVE_DOWNLOAD_URL, url)
            .putString(KEY_ACTIVE_DOWNLOAD_FILE, safeName)
            .apply();
    }

    static void saveCompletedModelRecord(Context ctx, String safeName, String internalPath, String publicPath) {
        SharedPreferences.Editor ed = prefs(ctx).edit()
            .putString(KEY_SAVED_MODEL_PATH, internalPath);
        if (publicPath != null && !publicPath.isEmpty()) {
            ed.putString(KEY_PUBLIC_PATH_PREFIX + safeName, publicPath);
        }
        ed.apply();
    }

    static String getSavedPublicPath(Context ctx, String safeName, long sizeBytes) {
        String existing = queryPublicDownloadsCopy(ctx, safeName, sizeBytes);
        if (existing != null) return existing;
        return prefs(ctx).getString(KEY_PUBLIC_PATH_PREFIX + safeName, null);
    }

    static String queryPublicDownloadsCopy(Context ctx, String safeName, long expectedSize) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentResolver cr = ctx.getApplicationContext().getContentResolver();
            String[] proj = new String[] { MediaStore.Downloads._ID, MediaStore.Downloads.SIZE };
            String sel = MediaStore.Downloads.DISPLAY_NAME + "=? AND " + MediaStore.Downloads.RELATIVE_PATH + " LIKE ?";
            String[] args = new String[] { safeName, "%" + DOWNLOAD_SUBDIR + "%" };
            try (Cursor c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj, sel, args, null)) {
                if (c != null && c.moveToFirst()) {
                    long sz = c.getLong(c.getColumnIndexOrThrow(MediaStore.Downloads.SIZE));
                    if (expectedSize <= 0 || sz == expectedSize) {
                        return "Download/" + DOWNLOAD_SUBDIR + "/" + safeName;
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Failed querying MediaStore.Downloads", e);
            }
            return null;
        }
        @SuppressWarnings("deprecation")
        File pubDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), DOWNLOAD_SUBDIR);
        File f = new File(pubDir, safeName);
        if (f.isFile() && (expectedSize <= 0 || f.length() == expectedSize) && hasValidGgufMagic(f)) {
            return f.getAbsolutePath();
        }
        return null;
    }

    static String exportToPublicDownloads(Context ctx, File srcFile, String safeName) {
        if (!hasValidGgufMagic(srcFile)) return null;
        long srcSize = srcFile.length();
        String already = queryPublicDownloadsCopy(ctx, safeName, srcSize);
        if (already != null) {
            saveCompletedModelRecord(ctx, safeName, srcFile.getAbsolutePath(), already);
            return already;
        }

        File extRoot = Environment.getExternalStorageDirectory();
        if (getAvailableBytes(extRoot) < srcSize + MIN_PUBLIC_COPY_HEADROOM_BYTES) {
            Log.i(TAG, "Skipping duplicate copy to Downloads: limited shared storage headroom");
            return null;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentResolver cr = ctx.getApplicationContext().getContentResolver();
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
            cv.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + DOWNLOAD_SUBDIR);
            cv.put(MediaStore.Downloads.IS_PENDING, 1);

            Uri uri = null;
            try {
                // Remove stale same-name entries inside CompactIntelligence first so we don't accumulate "(1)" copies
                deletePublicDownloadsCopy(ctx, safeName);
                uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) return null;

                byte[] buf = new byte[1024 * 1024];
                try (InputStream in = new FileInputStream(srcFile);
                     OutputStream out = cr.openOutputStream(uri)) {
                    if (out == null) throw new IllegalStateException("Null MediaStore output stream");
                    int read;
                    while ((read = in.read(buf)) != -1) {
                        out.write(buf, 0, read);
                    }
                    out.flush();
                }

                ContentValues done = new ContentValues();
                done.put(MediaStore.Downloads.IS_PENDING, 0);
                cr.update(uri, done, null, null);

                String publicRel = "Download/" + DOWNLOAD_SUBDIR + "/" + safeName;
                saveCompletedModelRecord(ctx, safeName, srcFile.getAbsolutePath(), publicRel);
                return publicRel;
            } catch (Exception e) {
                Log.w(TAG, "Export to MediaStore Downloads failed", e);
                if (uri != null) {
                    try {
                        cr.delete(uri, null, null);
                    } catch (Exception ignored) {}
                }
                return null;
            }
        }

        try {
            @SuppressWarnings("deprecation")
            File pubDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), DOWNLOAD_SUBDIR);
            if (!pubDir.exists() && !pubDir.mkdirs()) {
                return null;
            }
            File dest = new File(pubDir, safeName);
            File tmp = new File(pubDir, safeName + ".tmp");
            byte[] buf = new byte[1024 * 1024];
            try (InputStream in = new FileInputStream(srcFile);
                 FileOutputStream out = new FileOutputStream(tmp)) {
                int read;
                while ((read = in.read(buf)) != -1) {
                    out.write(buf, 0, read);
                }
                out.getFD().sync();
            }
            if (dest.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dest.delete();
            }
            if (!tmp.renameTo(dest)) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return null;
            }
            saveCompletedModelRecord(ctx, safeName, srcFile.getAbsolutePath(), dest.getAbsolutePath());
            return dest.getAbsolutePath();
        } catch (Exception e) {
            Log.w(TAG, "Legacy public Downloads export failed", e);
            return null;
        }
    }

    static void deletePublicDownloadsCopy(Context ctx, String safeName) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentResolver cr = ctx.getApplicationContext().getContentResolver();
            String sel = MediaStore.Downloads.DISPLAY_NAME + "=? AND " + MediaStore.Downloads.RELATIVE_PATH + " LIKE ?";
            String[] args = new String[] { safeName, "%" + DOWNLOAD_SUBDIR + "%" };
            try {
                cr.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI, sel, args);
            } catch (Exception ignored) {}
        } else {
            @SuppressWarnings("deprecation")
            File pub = new File(new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), DOWNLOAD_SUBDIR), safeName);
            if (pub.exists()) {
                //noinspection ResultOfMethodCallIgnored
                pub.delete();
            }
        }
    }

    static void deleteModelFiles(Context ctx, String safeName) {
        File dir = getModelsDir(ctx);
        deleteQuietly(new File(dir, safeName));
        deleteQuietly(new File(dir, safeName + ".part"));
        deleteQuietly(new File(dir, safeName + ".dlmeta"));
        File extDir = getExternalModelsDir(ctx);
        if (extDir != null) {
            deleteQuietly(new File(extDir, safeName));
            deleteQuietly(new File(extDir, safeName + ".part"));
            deleteQuietly(new File(extDir, safeName + ".dlmeta"));
        }
        deletePublicDownloadsCopy(ctx, safeName);
        prefs(ctx).edit().remove(KEY_PUBLIC_PATH_PREFIX + safeName).apply();
    }

    static void deleteQuietly(File f) {
        if (f != null && f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    static long[] readPendingMetaSummary(Context ctx, String safeName) {
        if (safeName == null || safeName.isEmpty()) return null;
        File metaFile = new File(getModelsDir(ctx), safeName + ".dlmeta");
        File partFile = new File(getModelsDir(ctx), safeName + ".part");
        if (!metaFile.isFile() || !partFile.isFile()) return null;
        try (DataInputStream in = new DataInputStream(new FileInputStream(metaFile))) {
            int magic = in.readInt();
            int version = in.readInt();
            if (magic != META_MAGIC || version != 1) return null;
            long totalBytes = in.readLong();
            int chunkSize = in.readInt();
            int numChunks = in.readInt();
            if (totalBytes <= 0 || chunkSize <= 0 || numChunks <= 0 || partFile.length() != totalBytes) {
                return null;
            }
            byte[] states = new byte[numChunks];
            in.readFully(states);
            long done = 0L;
            for (int i = 0; i < numChunks; i++) {
                if (states[i] == 1) {
                    long start = (long) i * chunkSize;
                    long len = Math.min(chunkSize, totalBytes - start);
                    done += len;
                }
            }
            return new long[] { done, totalBytes };
        } catch (Exception ignored) {
            return null;
        }
    }
}
