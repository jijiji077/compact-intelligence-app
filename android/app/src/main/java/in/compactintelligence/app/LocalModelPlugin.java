package in.compactintelligence.app;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.OpenableColumns;
import android.util.Log;

import androidx.activity.result.ActivityResult;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

@CapacitorPlugin(
    name = "LocalModel",
    permissions = {
        @Permission(
            strings = { Manifest.permission.POST_NOTIFICATIONS },
            alias = "notifications"
        )
    }
)
public class LocalModelPlugin extends Plugin {
    private static final String TAG = "LocalModelPlugin";
    private static final int DEFAULT_PORT = 11434;

    private static volatile boolean nativeLoaded = false;

    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final AtomicBoolean isImporting = new AtomicBoolean(false);
    private final AtomicBoolean isStartingServer = new AtomicBoolean(false);

    private volatile String activeModelPath = null;
    private volatile String activeModelName = null;
    private volatile String activeAlias = ModelStorageHelper.DEFAULT_ALIAS;
    private volatile String serverState = "stopped"; // stopped | loading | ready | error
    private volatile String lastError = null;
    private volatile String importFileName = null;
    private volatile long importDownloadedBytes = 0L;
    private volatile long importTotalBytes = 0L;
    private volatile int importProgress = 0;

    private final ModelDownloadService.DownloadListener downloadListener = snap -> {
        if ("error".equals(snap.state) && snap.error != null) {
            lastError = snap.error;
        } else if ("downloading".equals(snap.state) || "completed".equals(snap.state) || "cancelled".equals(snap.state)) {
            lastError = null;
        }
        emitDownloadSnapshot(snap);
        if ("completed".equals(snap.state) || "error".equals(snap.state)) {
            emitServerState();
        }
    };

    private static native boolean nativeStartServer(
        String modelPath,
        String alias,
        String nativeLibDir,
        int port,
        int ctxSize,
        int threads
    );

    private static native void nativeStopServer();

    private static native boolean nativeIsRunning();

    private static synchronized void ensureNativeLoaded() {
        if (!nativeLoaded) {
            String[] libs = new String[] {
                "c++_shared",
                "ggml-base",
                "ggml",
                "llama",
                "mtmd",
                "llama-common",
                "llama-server-impl",
                "compact_llm",
            };
            for (String lib : libs) {
                try {
                    System.loadLibrary(lib);
                } catch (UnsatisfiedLinkError e) {
                    if ("compact_llm".equals(lib)) {
                        throw e;
                    }
                    Log.w(TAG, "Preload optional/dep library warning for " + lib + ": " + e.getMessage());
                }
            }
            nativeLoaded = true;
        }
    }

    @Override
    public void load() {
        super.load();
        ModelDownloadService.addListener(downloadListener);
    }

    private int probeHealthHttp(int port) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://127.0.0.1:" + port + "/health");
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(600);
            conn.setReadTimeout(600);
            conn.setRequestMethod("GET");
            return conn.getResponseCode();
        } catch (Exception ignored) {
            return -1;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private long getTotalRamMb() {
        try {
            ActivityManager am = (ActivityManager) getContext().getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                return mi.totalMem / (1024L * 1024L);
            }
        } catch (Exception ignored) {
            // fallback
        }
        return 6144L;
    }

    private JSObject buildStatusObject() {
        Context ctx = getContext();
        List<File> installed = ModelStorageHelper.listInstalledModelFiles(ctx);
        JSArray modelsArr = new JSArray();
        for (File f : installed) {
            JSObject item = new JSObject();
            item.put("fileName", f.getName());
            item.put("path", f.getAbsolutePath());
            item.put("sizeBytes", f.length());
            String pub = ModelStorageHelper.getSavedPublicPath(ctx, f.getName(), f.length());
            if (pub != null) {
                item.put("publicPath", pub);
            }
            modelsArr.put(item);
        }

        if (nativeLoaded && nativeIsRunning()) {
            int healthCode = probeHealthHttp(DEFAULT_PORT);
            if (healthCode == 200) {
                serverState = "ready";
            } else if ("stopped".equals(serverState) || healthCode == 503) {
                serverState = "loading";
            }
        } else if (!isStartingServer.get() && !"error".equals(serverState)) {
            serverState = "stopped";
        }

        ModelDownloadService.Snapshot snap = ModelDownloadService.getSnapshot();
        boolean downloading = isImporting.get() || snap.isDownloading;

        JSObject out = new JSObject();
        out.put("serverState", serverState);
        out.put("serverUrl", "http://127.0.0.1:" + DEFAULT_PORT + "/v1/chat/completions");
        out.put("modelId", activeAlias != null ? activeAlias : ModelStorageHelper.DEFAULT_ALIAS);
        out.put("activeModelPath", activeModelPath);
        out.put("activeModelName", activeModelName);
        out.put("installedModels", modelsArr);
        out.put("isDownloading", downloading);

        if (isImporting.get()) {
            out.put("downloadState", "importing");
            out.put("downloadProgress", importProgress);
            out.put("downloadedBytes", importDownloadedBytes);
            out.put("totalBytes", importTotalBytes);
            out.put("downloadSpeedBps", 0L);
            out.put("downloadEtaSeconds", -1);
            out.put("activeDownloadName", importFileName);
        } else {
            out.put("downloadState", snap.state);
            out.put("downloadProgress", snap.progress);
            out.put("downloadedBytes", snap.downloadedBytes);
            out.put("totalBytes", snap.totalBytes);
            out.put("downloadSpeedBps", snap.speedBps);
            out.put("downloadEtaSeconds", snap.etaSeconds);
            out.put("activeDownloadName", snap.fileName);
        }

        String[] knownCandidates = new String[] {
            ModelStorageHelper.DEFAULT_MODEL_FILE,
            "opd-dense-v16-q4_k_m.gguf"
        };
        for (String cand : knownCandidates) {
            if (ModelStorageHelper.findInstalledModel(ctx, cand) == null) {
                long[] partial = ModelStorageHelper.readPendingMetaSummary(ctx, cand);
                if (partial != null && partial[0] > 0L) {
                    out.put("resumableFileName", cand);
                    out.put("resumableBytes", partial[0]);
                    out.put("resumableTotalBytes", partial[1]);
                    break;
                }
            }
        }

        out.put("totalRamMb", getTotalRamMb());
        out.put("error", snap.error != null ? snap.error : lastError);
        return out;
    }

    private void emitServerState() {
        notifyListeners("serverState", buildStatusObject());
    }

    private void emitDownloadSnapshot(ModelDownloadService.Snapshot snap) {
        JSObject data = new JSObject();
        data.put("fileName", snap.fileName);
        data.put("state", snap.state);
        data.put("progress", snap.progress);
        data.put("downloadedBytes", snap.downloadedBytes);
        data.put("totalBytes", snap.totalBytes);
        data.put("speedBps", snap.speedBps);
        data.put("etaSeconds", snap.etaSeconds);
        if (snap.savedPath != null) data.put("path", snap.savedPath);
        if (snap.publicPath != null) data.put("publicPath", snap.publicPath);
        if (snap.error != null) data.put("error", snap.error);
        notifyListeners("downloadProgress", data);
    }

    private void emitImportProgress(String fileName, String state, String savedPath, String publicPath, String err) {
        JSObject data = new JSObject();
        data.put("fileName", fileName);
        data.put("state", state);
        data.put("progress", importProgress);
        data.put("downloadedBytes", importDownloadedBytes);
        data.put("totalBytes", importTotalBytes);
        data.put("speedBps", 0L);
        data.put("etaSeconds", -1);
        if (savedPath != null) data.put("path", savedPath);
        if (publicPath != null) data.put("publicPath", publicPath);
        if (err != null) data.put("error", err);
        notifyListeners("downloadProgress", data);
    }

    @PluginMethod
    public void getStatus(PluginCall call) {
        executor.execute(() -> call.resolve(buildStatusObject()));
    }

    @PluginMethod
    public void downloadModel(PluginCall call) {
        final String rawName = call.getString("fileName", ModelStorageHelper.DEFAULT_MODEL_FILE);
        final String safeName = ModelStorageHelper.sanitizeFileName(rawName);

        File existing = ModelStorageHelper.findInstalledModel(getContext(), safeName);
        if (existing != null) {
            executor.execute(() -> {
                try {
                    ModelIntegrity.verify(existing, call.getString("sha256"), call.getLong("expectedBytes", 0L));
                } catch (Exception error) {
                    call.reject("The saved model failed verification. Remove it in Settings and download again.", error);
                    return;
                }
                String pub = ModelStorageHelper.exportToPublicDownloads(getContext(), existing, safeName);
                JSObject res = new JSObject();
                res.put("ok", true);
                res.put("alreadyInstalled", true);
                res.put("started", false);
                res.put("path", existing.getAbsolutePath());
                if (pub != null) res.put("publicPath", pub);
                res.put("fileName", safeName);
                res.put("sizeBytes", existing.length());
                call.resolve(res);
            });
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            && getPermissionState("notifications") == PermissionState.PROMPT) {
            requestPermissionForAlias("notifications", call, "handleNotificationsPermission");
            return;
        }

        startBackgroundDownload(call);
    }

    @PermissionCallback
    private void handleNotificationsPermission(PluginCall call) {
        startBackgroundDownload(call);
    }

    private void startBackgroundDownload(PluginCall call) {
        final String url = call.getString("url", ModelStorageHelper.DEFAULT_MODEL_URL);
        final String rawName = call.getString("fileName", ModelStorageHelper.DEFAULT_MODEL_FILE);
        final String safeName = ModelStorageHelper.sanitizeFileName(rawName);
        lastError = null;

        try {
            ModelDownloadService.requestStart(getContext(), url, safeName, call.getString("sha256"), call.getLong("expectedBytes", 0L));
            JSObject res = new JSObject();
            res.put("ok", true);
            res.put("alreadyInstalled", false);
            res.put("started", true);
            res.put("fileName", safeName);
            call.resolve(res);
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage() : e.toString();
            lastError = msg;
            Log.e(TAG, "Failed starting ModelDownloadService", e);
            call.reject(msg, e);
        }
    }

    @PluginMethod
    public void cancelDownload(PluginCall call) {
        ModelDownloadService.requestCancel(getContext());
        JSObject res = new JSObject();
        res.put("ok", true);
        call.resolve(res);
    }

    @PluginMethod
    public void exportModelToDownloads(PluginCall call) {
        final String rawName = call.getString("fileName", ModelStorageHelper.DEFAULT_MODEL_FILE);
        final String safeName = ModelStorageHelper.sanitizeFileName(rawName);
        executor.execute(() -> {
            File target = ModelStorageHelper.findInstalledModel(getContext(), safeName);
            if (target == null) {
                call.reject("Model file not found on device: " + safeName);
                return;
            }
            String pub = ModelStorageHelper.exportToPublicDownloads(getContext(), target, safeName);
            if (pub == null) {
                call.reject("Unable to save copy in Downloads/CompactIntelligence (check free storage).");
                return;
            }
            JSObject res = buildStatusObject();
            res.put("ok", true);
            res.put("publicPath", pub);
            call.resolve(res);
        });
    }

    @PluginMethod
    public void importModel(PluginCall call) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(call, intent, "handleImportResult");
    }

    @ActivityCallback
    private void handleImportResult(PluginCall call, ActivityResult result) {
        if (call == null) return;
        if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null) {
            call.reject("Import cancelled");
            return;
        }
        Uri uri = result.getData().getData();
        if (uri == null) {
            call.reject("No file selected");
            return;
        }

        executor.execute(() -> {
            long[] meta = queryDisplayMeta(uri);
            String fileName = queryDisplayName(uri);
            if (!fileName.toLowerCase().endsWith(".gguf")) {
                fileName = fileName + ".gguf";
            }
            String safeName = ModelStorageHelper.sanitizeFileName(fileName);
            File modelsDir = ModelStorageHelper.getModelsDir(getContext());
            File destFile = new File(modelsDir, safeName);
            File partFile = new File(modelsDir, safeName + ".part");

            isImporting.set(true);
            importFileName = safeName;
            importTotalBytes = meta[0];
            importDownloadedBytes = 0L;
            importProgress = 0;

            try (InputStream rawIn = getContext().getContentResolver().openInputStream(uri)) {
                if (rawIn == null) {
                    call.reject("Unable to read selected file");
                    return;
                }
                byte[] magic = new byte[4];
                int mRead = rawIn.read(magic);
                if (mRead != 4 || !ModelStorageHelper.hasValidGgufMagic(magic)) {
                    call.reject("Selected file is not a valid GGUF model (bad magic header).");
                    return;
                }

                importDownloadedBytes = 4L;
                emitImportProgress(safeName, "importing", null, null, null);

                try (FileOutputStream out = new FileOutputStream(partFile)) {
                    out.write(magic, 0, 4);
                    byte[] buf = new byte[1024 * 1024];
                    int read;
                    long lastEmit = System.currentTimeMillis();
                    while ((read = rawIn.read(buf)) != -1) {
                        out.write(buf, 0, read);
                        importDownloadedBytes += read;
                        if (importTotalBytes > 0L) {
                            importProgress = (int) Math.min(99L, (importDownloadedBytes * 100L) / importTotalBytes);
                        }
                        long now = System.currentTimeMillis();
                        if (now - lastEmit >= 250L) {
                            lastEmit = now;
                            emitImportProgress(safeName, "importing", null, null, null);
                        }
                    }
                    out.getFD().sync();
                }

                if (destFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    destFile.delete();
                }
                if (!partFile.renameTo(destFile)) {
                    throw new IllegalStateException("Failed to save imported model.");
                }

                importTotalBytes = destFile.length();
                importDownloadedBytes = importTotalBytes;
                importProgress = 100;
                ModelStorageHelper.saveCompletedModelRecord(getContext(), safeName, destFile.getAbsolutePath(), null);
                emitImportProgress(safeName, "completed", destFile.getAbsolutePath(), null, null);
                emitServerState();

                JSObject res = new JSObject();
                res.put("ok", true);
                res.put("path", destFile.getAbsolutePath());
                res.put("fileName", safeName);
                res.put("sizeBytes", destFile.length());
                call.resolve(res);
            } catch (Exception e) {
                ModelStorageHelper.deleteQuietly(partFile);
                String msg = e.getMessage() != null ? e.getMessage() : e.toString();
                lastError = msg;
                emitImportProgress(safeName, "error", null, null, msg);
                call.reject(msg, e);
            } finally {
                isImporting.set(false);
            }
        });
    }

    private long[] queryDisplayMeta(Uri uri) {
        long size = 0L;
        try (Cursor cursor = getContext().getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int sIdx = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (sIdx >= 0 && !cursor.isNull(sIdx)) {
                    size = cursor.getLong(sIdx);
                }
            }
        } catch (Exception ignored) {}
        return new long[] { size };
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor cursor = getContext().getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String name = cursor.getString(idx);
                    if (name != null && !name.isBlank()) return name;
                }
            }
        } catch (Exception ignored) {
            // fallback
        }
        return ModelStorageHelper.DEFAULT_MODEL_FILE;
    }

    @PluginMethod
    public void startServer(PluginCall call) {
        final String requestedPath = call.getString("modelPath");
        final int port = call.getInt("port", DEFAULT_PORT);

        executor.execute(() -> {
            if (!isStartingServer.compareAndSet(false, true)) {
                call.reject("Model server startup already in progress.");
                return;
            }
            try {
                File target = null;
                if (requestedPath != null && !requestedPath.isEmpty()) {
                    File candidate = new File(requestedPath);
                    if (ModelStorageHelper.hasValidGgufMagic(candidate)) {
                        target = candidate;
                    }
                }
                if (target == null) {
                    List<File> installed = ModelStorageHelper.listInstalledModelFiles(getContext());
                    if (!installed.isEmpty()) {
                        target = installed.get(0);
                    }
                }
                if (target == null) {
                    serverState = "stopped";
                    emitServerState();
                    call.reject("No GGUF model installed on device yet.");
                    return;
                }

                if (nativeLoaded && nativeIsRunning()
                    && target.getAbsolutePath().equals(activeModelPath)
                    && probeHealthHttp(port) == 200) {
                    serverState = "ready";
                    emitServerState();
                    call.resolve(buildStatusObject());
                    return;
                }

                lastError = null;
                serverState = "loading";
                activeModelPath = target.getAbsolutePath();
                activeModelName = target.getName();
                String lowerName = activeModelName.toLowerCase();
                if (lowerName.contains("q4_0") && !lowerName.contains("lfm3")) {
                    activeAlias = "terminus-opd-v16:q4_0";
                } else if (lowerName.contains("q4_k_m") && !lowerName.contains("lfm3")) {
                    activeAlias = "terminus-opd-v16:q4_k_m";
                } else if (lowerName.contains("lfm3")) {
                    activeAlias = "lfm3:latest";
                } else {
                    activeAlias = ModelStorageHelper.DEFAULT_ALIAS;
                }
                emitServerState();

                ensureNativeLoaded();

                long ramMb = getTotalRamMb();
                int defaultCtx = ramMb <= 9000L ? 4096 : 6144;
                Integer reqCtx = call.getInt("ctxSize");
                int ctxSize = reqCtx != null && reqCtx > 0 ? reqCtx : defaultCtx;

                int cores = Runtime.getRuntime().availableProcessors();
                int defaultThreads = cores >= 8 ? 4 : Math.max(2, cores);
                Integer reqThreads = call.getInt("threads");
                int threads = reqThreads != null && reqThreads > 0 ? reqThreads : defaultThreads;

                String nativeLibDir = getContext().getApplicationInfo().nativeLibraryDir;
                boolean started = nativeStartServer(
                    target.getAbsolutePath(),
                    activeAlias,
                    nativeLibDir,
                    port,
                    ctxSize,
                    threads
                );
                if (!started) {
                    serverState = "error";
                    lastError = "Failed to launch native model inference thread.";
                    emitServerState();
                    call.reject(lastError);
                    return;
                }

                long deadline = System.currentTimeMillis() + 90_000L;
                while (System.currentTimeMillis() < deadline) {
                    if (!nativeIsRunning()) {
                        serverState = "error";
                        lastError = "Native runtime stopped unexpectedly while loading weights.";
                        emitServerState();
                        call.reject(lastError);
                        return;
                    }
                    int code = probeHealthHttp(port);
                    if (code == 200) {
                        serverState = "ready";
                        emitServerState();
                        call.resolve(buildStatusObject());
                        return;
                    }
                    Thread.sleep(300L);
                }

                serverState = "error";
                lastError = "Timed out waiting for local engine to become ready.";
                emitServerState();
                call.reject(lastError);
            } catch (Throwable t) {
                serverState = "error";
                lastError = t.getMessage() != null ? t.getMessage() : t.toString();
                Log.e(TAG, "startServer failed", t);
                emitServerState();
                call.reject(lastError, t instanceof Exception ? (Exception) t : new RuntimeException(t));
            } finally {
                isStartingServer.set(false);
            }
        });
    }

    @PluginMethod
    public void stopServer(PluginCall call) {
        executor.execute(() -> {
            if (nativeLoaded) {
                nativeStopServer();
            }
            serverState = "stopped";
            emitServerState();
            call.resolve(buildStatusObject());
        });
    }

    @PluginMethod
    public void deleteModel(PluginCall call) {
        final String fileName = call.getString("fileName");
        if (fileName == null || fileName.isBlank()) {
            call.reject("fileName required");
            return;
        }
        final String safeName = ModelStorageHelper.sanitizeFileName(fileName);
        executor.execute(() -> {
            File target = ModelStorageHelper.findInstalledModel(getContext(), safeName);
            if (target != null && target.getAbsolutePath().equals(activeModelPath) && nativeLoaded && nativeIsRunning()) {
                nativeStopServer();
                activeModelPath = null;
                activeModelName = null;
                serverState = "stopped";
                emitServerState();
            }
            ModelStorageHelper.deleteModelFiles(getContext(), safeName);
            call.resolve(buildStatusObject());
        });
    }

    @Override
    protected void handleOnDestroy() {
        ModelDownloadService.removeListener(downloadListener);
        // NOTE: Do NOT cancel ModelDownloadService here — background downloads continue
        // across screen-off, app switching, and Activity destruction via foreground service.
        if (nativeLoaded && nativeIsRunning()) {
            nativeStopServer();
        }
        executor.shutdownNow();
        super.handleOnDestroy();
    }
}
