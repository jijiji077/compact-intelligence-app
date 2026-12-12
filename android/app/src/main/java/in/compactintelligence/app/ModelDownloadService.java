package in.compactintelligence.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.SocketFactory;

import okhttp3.ConnectionPool;
import okhttp3.Dispatcher;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

public class ModelDownloadService extends Service {
    private static final String TAG = "ModelDownloadService";

    public static final String ACTION_START = "in.compactintelligence.app.action.START_MODEL_DOWNLOAD";
    public static final String ACTION_CANCEL = "in.compactintelligence.app.action.CANCEL_MODEL_DOWNLOAD";
    public static final String EXTRA_URL = "url";
    public static final String EXTRA_FILE_NAME = "fileName";
    public static final String EXTRA_SHA256 = "sha256";
    public static final String EXTRA_EXPECTED_BYTES = "expectedBytes";

    private static final String CHANNEL_ID = "compact_model_downloads";
    private static final int NOTIFICATION_ID = 4102;
    private static final int COMPLETE_NOTIFICATION_ID = 4103;

    private static final int CHUNK_SIZE_BYTES = 2 * 1024 * 1024; // 2 MiB chunks
    private static final int WIFI_WORKERS = 20;
    private static final int CELLULAR_WORKERS = 12;
    private static final int IO_BUFFER_BYTES = 128 * 1024;
    private static final int META_MAGIC = 0x4349444C; // "CIDL"
    private static final int META_HEADER_BYTES = 24;
    private static final int MAX_CHUNK_RETRIES = 6;

    public static final class Snapshot {
        public final boolean isDownloading;
        public final String state; // idle | downloading | saving | completed | cancelled | error
        public final String fileName;
        public final int progress;
        public final long downloadedBytes;
        public final long totalBytes;
        public final long speedBps;
        public final int etaSeconds;
        public final String savedPath;
        public final String publicPath;
        public final String error;

        Snapshot(
            boolean isDownloading,
            String state,
            String fileName,
            int progress,
            long downloadedBytes,
            long totalBytes,
            long speedBps,
            int etaSeconds,
            String savedPath,
            String publicPath,
            String error
        ) {
            this.isDownloading = isDownloading;
            this.state = state;
            this.fileName = fileName;
            this.progress = progress;
            this.downloadedBytes = downloadedBytes;
            this.totalBytes = totalBytes;
            this.speedBps = speedBps;
            this.etaSeconds = etaSeconds;
            this.savedPath = savedPath;
            this.publicPath = publicPath;
            this.error = error;
        }
    }

    public interface DownloadListener {
        void onProgress(Snapshot snapshot);
    }

    private static final CopyOnWriteArraySet<DownloadListener> LISTENERS = new CopyOnWriteArraySet<>();
    private static volatile Snapshot currentSnapshot = new Snapshot(
        false, "idle", null, 0, 0L, 0L, 0L, -1, null, null, null
    );
    private static volatile ModelDownloadService activeInstance = null;

    private final ExecutorService managerExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean activeRun = new AtomicBoolean(false);
    private final AtomicBoolean cancelRequested = new AtomicBoolean(false);
    private volatile int latestStartId = 0;

    private static OkHttpClient sharedClient;

    public static void addListener(DownloadListener listener) {
        if (listener != null) LISTENERS.add(listener);
    }

    public static void removeListener(DownloadListener listener) {
        if (listener != null) LISTENERS.remove(listener);
    }

    public static Snapshot getSnapshot() {
        return currentSnapshot;
    }

    public static void requestStart(Context ctx, String url, String fileName) {
        requestStart(ctx, url, fileName, null, 0L);
    }

    public static void requestStart(Context ctx, String url, String fileName, String sha256, long expectedBytes) {
        Intent intent = new Intent(ctx.getApplicationContext(), ModelDownloadService.class);
        intent.setAction(ACTION_START);
        intent.putExtra(EXTRA_URL, url);
        intent.putExtra(EXTRA_FILE_NAME, fileName);
        intent.putExtra(EXTRA_SHA256, sha256);
        intent.putExtra(EXTRA_EXPECTED_BYTES, expectedBytes);
        ContextCompat.startForegroundService(ctx.getApplicationContext(), intent);
    }

    public static void requestCancel(Context ctx) {
        ModelDownloadService inst = activeInstance;
        if (inst != null) {
            inst.cancelRequested.set(true);
            try {
                getClient().dispatcher().cancelAll();
            } catch (Exception ignored) {}
        }
        Intent intent = new Intent(ctx.getApplicationContext(), ModelDownloadService.class);
        intent.setAction(ACTION_CANCEL);
        try {
            ctx.getApplicationContext().startService(intent);
        } catch (Exception ignored) {
            // If service is not running, emit clean cancelled state
            updateSnapshot(new Snapshot(false, "cancelled", currentSnapshot.fileName, 0, 0L, 0L, 0L, -1, null, null, null));
        }
    }

    private static void updateSnapshot(Snapshot snap) {
        currentSnapshot = snap;
        for (DownloadListener listener : LISTENERS) {
            try {
                listener.onProgress(snap);
            } catch (Exception ignored) {}
        }
    }

    private static synchronized OkHttpClient getClient() {
        if (sharedClient == null) {
            Dispatcher dispatcher = new Dispatcher();
            dispatcher.setMaxRequests(32);
            dispatcher.setMaxRequestsPerHost(24);
            sharedClient = new OkHttpClient.Builder()
                .socketFactory(new LargeBufferSocketFactory())
                .connectionPool(new ConnectionPool(24, 2, TimeUnit.MINUTES))
                .dispatcher(dispatcher)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .writeTimeout(25, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .build();
        }
        return sharedClient;
    }

    /**
     * Hint larger SO_RCVBUF before TCP connect() so Android advertises a larger
     * receive window scale factor across high-RTT links (e.g. US S3 -> mobile).
     */
    private static final class LargeBufferSocketFactory extends SocketFactory {
        private static final int RCV_BUF = 512 * 1024;
        private final SocketFactory base = SocketFactory.getDefault();

        private Socket configure(Socket s) {
            try {
                s.setReceiveBufferSize(RCV_BUF);
                s.setTcpNoDelay(true);
            } catch (Exception ignored) {}
            return s;
        }

        @Override public Socket createSocket() throws IOException {
            return configure(base.createSocket());
        }

        @Override public Socket createSocket(String host, int port) throws IOException {
            return configure(base.createSocket(host, port));
        }

        @Override public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return configure(base.createSocket(host, port, localHost, localPort));
        }

        @Override public Socket createSocket(InetAddress host, int port) throws IOException {
            return configure(base.createSocket(host, port));
        }

        @Override public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
            return configure(base.createSocket(address, port, localAddress, localPort));
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        activeInstance = this;
        createNotificationChannel();
    }

    @Override
    public void onDestroy() {
        if (activeInstance == this) {
            activeInstance = null;
        }
        managerExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onTimeout(int startId, int fgsType) {
        Log.w(TAG, "Foreground service timeout reached cleanly pausing download");
        cancelRequested.set(true);
        stopForegroundCompat(true);
        stopSelf(startId);
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        createNotificationChannel();
        latestStartId = startId;
        if (intent == null) {
            stopSelf(latestStartId);
            return START_NOT_STICKY;
        }

        String action = intent.getAction();
        if (ACTION_CANCEL.equals(action)) {
            cancelRequested.set(true);
            try {
                getClient().dispatcher().cancelAll();
            } catch (Exception ignored) {}
            if (!activeRun.get()) {
                updateSnapshot(new Snapshot(false, "cancelled", currentSnapshot.fileName, 0, 0L, 0L, 0L, -1, null, null, null));
                stopForegroundCompat(true);
                stopSelf(latestStartId);
            }
            return START_NOT_STICKY;
        }

        final String url = intent.getStringExtra(EXTRA_URL);
        final String safeName = ModelStorageHelper.sanitizeFileName(intent.getStringExtra(EXTRA_FILE_NAME));
        if (url == null || url.trim().isEmpty()) {
            stopForegroundCompat(true);
            stopSelf(latestStartId);
            return START_NOT_STICKY;
        }

        // Immediately enter foreground before doing any network work (required on Android 12+ / 16)
        promoteToForeground(buildProgressNotification(safeName, 0, 0L, 0L, 0L, -1, "Starting multi-stream download…"));

        if (!activeRun.compareAndSet(false, true)) {
            Log.i(TAG, "Download already active for " + currentSnapshot.fileName);
            return START_REDELIVER_INTENT;
        }

        cancelRequested.set(false);
        ModelStorageHelper.saveLastDownloadRequest(this, url.trim(), safeName);

        final String sha256 = intent.getStringExtra(EXTRA_SHA256);
        final long expectedBytes = intent.getLongExtra(EXTRA_EXPECTED_BYTES, 0L);
        managerExecutor.execute(() -> runDownload(url.trim(), safeName, sha256, expectedBytes));
        return START_REDELIVER_INTENT;
    }

    private void promoteToForeground(Notification notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void stopForegroundCompat(boolean removeNotification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(removeNotification ? STOP_FOREGROUND_REMOVE : STOP_FOREGROUND_DETACH);
        } else {
            @SuppressWarnings("deprecation")
            boolean r = removeNotification;
            stopForeground(r);
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                "Model Downloads",
                NotificationManager.IMPORTANCE_LOW
            );
            ch.setDescription("Background AI model weight downloads");
            ch.setShowBadge(false);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private PendingIntent mainActivityPendingIntent() {
        Intent launch = new Intent(this, MainActivity.class);
        launch.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(this, 100, launch, flags);
    }

    private PendingIntent cancelPendingIntent() {
        Intent cancel = new Intent(this, ModelDownloadService.class);
        cancel.setAction(ACTION_CANCEL);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getService(this, 101, cancel, flags);
    }

    private Notification buildProgressNotification(
        String fileName,
        int progress,
        long downloaded,
        long total,
        long speedBps,
        int etaSec,
        @Nullable String overrideText
    ) {
        String contentText = overrideText;
        if (contentText == null) {
            contentText = formatProgressSummary(progress, downloaded, total, speedBps, etaSec);
        }
        boolean indeterminate = total <= 0L;
        return new NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle("Downloading " + displayLabel(fileName))
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(100, Math.max(0, Math.min(100, progress)), indeterminate)
            .setContentIntent(mainActivityPendingIntent())
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelPendingIntent())
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build();
    }

    private void postDoneNotification(String title, String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        Notification n = new NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setSilent(true)
            .setContentIntent(mainActivityPendingIntent())
            .build();
        nm.notify(COMPLETE_NOTIFICATION_ID, n);
    }

    private void updateOngoingNotification(Notification notification) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTIFICATION_ID, notification);
    }

    private static String displayLabel(String fileName) {
        if (fileName == null) return "Terminus 1";
        String lower = fileName.toLowerCase(Locale.US);
        if (lower.contains("q4_0")) return "Terminus 1";
        if (lower.contains("q4_k_m")) return "Terminus 1 (Q4_K_M)";
        return fileName;
    }

    private static String formatMbOrGb(long bytes) {
        if (bytes >= 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
        }
        return String.format(Locale.US, "%d MB", Math.max(1L, Math.round(bytes / (1024.0 * 1024.0))));
    }

    private static String formatProgressSummary(int pct, long done, long total, long speedBps, int etaSec) {
        StringBuilder sb = new StringBuilder();
        sb.append(pct).append("% · ").append(formatMbOrGb(done));
        if (total > 0L) {
            sb.append(" / ").append(formatMbOrGb(total));
        }
        if (speedBps > 0L) {
            double mbps = speedBps / (1024.0 * 1024.0);
            sb.append(String.format(Locale.US, " · %.1f MB/s", mbps));
        }
        if (etaSec > 0) {
            if (etaSec >= 60) {
                sb.append(String.format(Locale.US, " · %dm %ds left", etaSec / 60, etaSec % 60));
            } else {
                sb.append(String.format(Locale.US, " · %ds left", etaSec));
            }
        }
        return sb.toString();
    }

    private int chooseWorkerCount() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                Network net = cm.getActiveNetwork();
                if (net != null) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(net);
                    if (caps != null && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) {
                        return CELLULAR_WORKERS;
                    }
                }
            }
        } catch (Exception ignored) {}
        return WIFI_WORKERS;
    }

    private static final class ProbeResult {
        final boolean supportsRanges;
        final long totalBytes;

        ProbeResult(boolean supportsRanges, long totalBytes) {
            this.supportsRanges = supportsRanges;
            this.totalBytes = totalBytes;
        }
    }

    private ProbeResult probeUrl(OkHttpClient client, String url) throws IOException {
        Request req = new Request.Builder()
            .url(url)
            .header("Range", "bytes=0-3")
            .header("Accept-Encoding", "identity")
            .header("User-Agent", "Compact-Android/1.0")
            .get()
            .build();

        try (Response resp = client.newCall(req).execute()) {
            int code = resp.code();
            if (code == 403 || code == 401 || code == 404) {
                throw new IllegalStateException("Download rejected by server (HTTP " + code + "). Check link expiry.");
            }
            if (code == 416) {
                return new ProbeResult(false, -1L);
            }
            if (!resp.isSuccessful()) {
                throw new IllegalStateException("HTTP " + code + " probing model download");
            }
            ResponseBody body = resp.body();
            byte[] headBytes = body != null ? readUpTo(body.byteStream(), 4) : new byte[0];
            if (!ModelStorageHelper.hasValidGgufMagic(headBytes)) {
                throw new IllegalStateException("Remote file does not start with valid GGUF header.");
            }

            if (code == 206) {
                String contentRange = resp.header("Content-Range");
                long total = parseTotalFromContentRange(contentRange);
                if (total > 0L) {
                    return new ProbeResult(true, total);
                }
            }

            long len = body != null ? body.contentLength() : -1L;
            return new ProbeResult(false, len);
        }
    }

    private static byte[] readUpTo(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(maxBytes);
        byte[] buf = new byte[maxBytes];
        int remaining = maxBytes;
        while (remaining > 0) {
            int r = in.read(buf, 0, remaining);
            if (r == -1) break;
            out.write(buf, 0, r);
            remaining -= r;
        }
        return out.toByteArray();
    }

    private static long parseTotalFromContentRange(@Nullable String cr) {
        if (cr == null) return -1L;
        int slash = cr.lastIndexOf('/');
        if (slash < 0 || slash + 1 >= cr.length()) return -1L;
        String tail = cr.substring(slash + 1).trim();
        if ("*".equals(tail)) return -1L;
        try {
            return Long.parseLong(tail);
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private void runDownload(String url, String safeName, String sha256, long expectedBytes) {
        PowerManager.WakeLock wakeLock = null;
        WifiManager.WifiLock wifiLock = null;
        File modelsDir = ModelStorageHelper.getModelsDir(this);
        File destFile = new File(modelsDir, safeName);
        File partFile = new File(modelsDir, safeName + ".part");
        File metaFile = new File(modelsDir, safeName + ".dlmeta");

        try {
            File existing = ModelStorageHelper.findInstalledModel(this, safeName);
            if (existing != null) {
                ModelIntegrity.verify(existing, sha256, expectedBytes);
                long sz = existing.length();
                String pub = ModelStorageHelper.exportToPublicDownloads(this, existing, safeName);
                ModelStorageHelper.saveCompletedModelRecord(this, safeName, existing.getAbsolutePath(), pub);
                updateSnapshot(new Snapshot(
                    false, "completed", safeName, 100, sz, sz, 0L, 0, existing.getAbsolutePath(), pub, null
                ));
                postDoneNotification(displayLabel(safeName) + " already saved", "Stored offline on phone (" + formatMbOrGb(sz) + ")");
                stopForegroundCompat(true);
                stopSelf(latestStartId);
                return;
            }

            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Compact:ModelDownloadWakeLock");
                wakeLock.acquire(2L * 60L * 60L * 1000L);
            }
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                int mode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    : WIFI_MODE_HIGH_PERF_COMPAT;
                wifiLock = wm.createWifiLock(mode, "Compact:ModelDownloadWifiLock");
                wifiLock.acquire();
            }

            OkHttpClient client = getClient();
            updateSnapshot(new Snapshot(true, "downloading", safeName, 0, 0L, 0L, 0L, -1, null, null, null));

            ProbeResult probe = probeUrl(client, url);
            if (probe.totalBytes > 0L) {
                long avail = ModelStorageHelper.getAvailableBytes(modelsDir);
                if (avail < probe.totalBytes + 128L * 1024L * 1024L) {
                    throw new IllegalStateException(String.format(
                        Locale.US,
                        "Not enough storage on phone: %s free, need %s",
                        formatMbOrGb(avail),
                        formatMbOrGb(probe.totalBytes)
                    ));
                }
            }

            if (probe.supportsRanges && probe.totalBytes > CHUNK_SIZE_BYTES) {
                downloadMultiStream(client, url, safeName, partFile, metaFile, probe.totalBytes);
            } else {
                downloadSingleStream(client, url, safeName, partFile, metaFile, probe.totalBytes);
            }

            if (cancelRequested.get()) {
                ModelStorageHelper.deleteQuietly(partFile);
                ModelStorageHelper.deleteQuietly(metaFile);
                updateSnapshot(new Snapshot(false, "cancelled", safeName, 0, 0L, 0L, 0L, -1, null, null, null));
                stopForegroundCompat(true);
                stopSelf(latestStartId);
                return;
            }

            if (!ModelStorageHelper.hasValidGgufMagic(partFile)) {
                ModelStorageHelper.deleteQuietly(partFile);
                ModelStorageHelper.deleteQuietly(metaFile);
                throw new IllegalStateException("Downloaded file failed GGUF verification.");
            }

            updateSnapshot(new Snapshot(true, "verifying", safeName, 99,
                partFile.length(), partFile.length(), 0L, -1, null, null, null));
            updateOngoingNotification(buildProgressNotification(safeName, 99,
                partFile.length(), partFile.length(), 0L, -1, "Verifying model…"));
            try {
                ModelIntegrity.verify(partFile, sha256, expectedBytes);
            } catch (IOException error) {
                ModelStorageHelper.deleteQuietly(partFile);
                ModelStorageHelper.deleteQuietly(metaFile);
                throw error;
            }

            if (destFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                destFile.delete();
            }
            if (!partFile.renameTo(destFile)) {
                throw new IllegalStateException("Failed to finalize model file in app storage.");
            }
            ModelStorageHelper.deleteQuietly(metaFile);

            long finalSize = destFile.length();
            updateSnapshot(new Snapshot(
                true, "saving", safeName, 99, finalSize, finalSize, 0L, 1, destFile.getAbsolutePath(), null, null
            ));
            updateOngoingNotification(buildProgressNotification(
                safeName, 99, finalSize, finalSize, 0L, 1, "Saving model to phone Downloads…"
            ));

            String publicPath = ModelStorageHelper.exportToPublicDownloads(this, destFile, safeName);
            ModelStorageHelper.saveCompletedModelRecord(this, safeName, destFile.getAbsolutePath(), publicPath);

            updateSnapshot(new Snapshot(
                false, "completed", safeName, 100, finalSize, finalSize, 0L, 0, destFile.getAbsolutePath(), publicPath, null
            ));

            String doneSub = publicPath != null
                ? "Saved in " + publicPath + " (" + formatMbOrGb(finalSize) + ")"
                : "Saved on phone (" + formatMbOrGb(finalSize) + ") · Ready offline";
            postDoneNotification(displayLabel(safeName) + " ready offline", doneSub);
            stopForegroundCompat(true);
            stopSelf(latestStartId);
        } catch (Exception e) {
            if (cancelRequested.get()) {
                ModelStorageHelper.deleteQuietly(partFile);
                ModelStorageHelper.deleteQuietly(metaFile);
                updateSnapshot(new Snapshot(false, "cancelled", safeName, 0, 0L, 0L, 0L, -1, null, null, null));
            } else {
                String msg = e.getMessage() != null ? e.getMessage() : e.toString();
                Log.e(TAG, "Background model download failed", e);
                updateSnapshot(new Snapshot(
                    false,
                    "error",
                    safeName,
                    currentSnapshot.progress,
                    currentSnapshot.downloadedBytes,
                    currentSnapshot.totalBytes,
                    0L,
                    -1,
                    null,
                    null,
                    msg
                ));
                postDoneNotification(displayLabel(safeName) + " download paused", msg);
            }
            stopForegroundCompat(true);
            stopSelf(latestStartId);
        } finally {
            activeRun.set(false);
            try {
                if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
            } catch (Exception ignored) {}
            try {
                if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
            } catch (Exception ignored) {}
        }
    }

    @SuppressWarnings("deprecation")
    private static final int WIFI_MODE_HIGH_PERF_COMPAT = WifiManager.WIFI_MODE_FULL_HIGH_PERF;

    private void downloadMultiStream(
        OkHttpClient client,
        String url,
        String safeName,
        File partFile,
        File metaFile,
        long totalBytes
    ) throws Exception {
        final int chunkSize = CHUNK_SIZE_BYTES;
        final int numChunks = (int) ((totalBytes + chunkSize - 1L) / chunkSize);
        final byte[] chunkStates = new byte[numChunks]; // 0 = pending, 1 = done, 2 = active
        boolean resumed = false;

        try (RandomAccessFile partRaf = new RandomAccessFile(partFile, "rw");
             RandomAccessFile metaRaf = new RandomAccessFile(metaFile, "rw")) {
            if (partFile.length() == totalBytes && metaFile.length() == META_HEADER_BYTES + (long) numChunks) {
                metaRaf.seek(0L);
                int magic = metaRaf.readInt();
                int version = metaRaf.readInt();
                long metaTotal = metaRaf.readLong();
                int metaChunk = metaRaf.readInt();
                int metaCount = metaRaf.readInt();
                if (magic == META_MAGIC && version == 1 && metaTotal == totalBytes && metaChunk == chunkSize && metaCount == numChunks) {
                    metaRaf.readFully(chunkStates);
                    resumed = true;
                }
            }

            if (!resumed) {
                partRaf.setLength(totalBytes);
                metaRaf.setLength(META_HEADER_BYTES + (long) numChunks);
                metaRaf.seek(0L);
                metaRaf.writeInt(META_MAGIC);
                metaRaf.writeInt(1);
                metaRaf.writeLong(totalBytes);
                metaRaf.writeInt(chunkSize);
                metaRaf.writeInt(numChunks);
                for (int i = 0; i < numChunks; i++) {
                    chunkStates[i] = 0;
                }
                metaRaf.write(chunkStates);
            } else {
                // Convert any crashed in-flight markers cleanly back to pending
                for (int i = 0; i < numChunks; i++) {
                    if (chunkStates[i] != 1) chunkStates[i] = 0;
                }
            }

            long initialDone = 0L;
            for (int i = 0; i < numChunks; i++) {
                if (chunkStates[i] == 1) {
                    long start = (long) i * chunkSize;
                    initialDone += Math.min(chunkSize, totalBytes - start);
                }
            }

            final int workerCount = chooseWorkerCount();
            final FileChannel channel = partRaf.getChannel();
            final AtomicLong completedBytes = new AtomicLong(initialDone);
            final AtomicLongArray workerInFlight = new AtomicLongArray(workerCount);
            final AtomicReference<Throwable> fatalError = new AtomicReference<>(null);
            final Object stateLock = new Object();
            final Object metaLock = new Object();

            emitMetrics(safeName, initialDone, totalBytes, 0L, -1);

            ExecutorService pool = Executors.newFixedThreadPool(workerCount);
            List<Future<Void>> futures = new ArrayList<>(workerCount);
            final long startMs = System.currentTimeMillis();
            final long[] lastEmitMs = new long[] { startMs };
            final long[] lastEmitBytes = new long[] { initialDone };
            final double[] emaSpeedBps = new double[] { 0.0 };

            for (int w = 0; w < workerCount; w++) {
                final int workerId = w;
                futures.add(pool.submit((Callable<Void>) () -> {
                    byte[] ioBuf = new byte[IO_BUFFER_BYTES];
                    while (!cancelRequested.get() && fatalError.get() == null) {
                        int chunkIdx = -1;
                        synchronized (stateLock) {
                            for (int i = 0; i < numChunks; i++) {
                                if (chunkStates[i] == 0) {
                                    chunkStates[i] = 2;
                                    chunkIdx = i;
                                    break;
                                }
                            }
                        }
                        if (chunkIdx < 0) {
                            break;
                        }

                        long rangeStart = (long) chunkIdx * chunkSize;
                        long rangeLen = Math.min(chunkSize, totalBytes - rangeStart);
                        long rangeEnd = rangeStart + rangeLen - 1L;

                        boolean chunkOk = false;
                        Exception lastEx = null;

                        for (int attempt = 1; attempt <= MAX_CHUNK_RETRIES; attempt++) {
                            if (cancelRequested.get() || fatalError.get() != null) break;
                            workerInFlight.set(workerId, 0L);

                            Request req = new Request.Builder()
                                .url(url)
                                .header("Range", "bytes=" + rangeStart + "-" + rangeEnd)
                                .header("Accept-Encoding", "identity")
                                .header("User-Agent", "Compact-Android/1.0")
                                .get()
                                .build();

                            try (Response resp = client.newCall(req).execute()) {
                                int code = resp.code();
                                if (code == 403 || code == 401 || code == 404) {
                                    throw new IllegalStateException("Download failed (HTTP " + code + ")");
                                }
                                if (code != 206 && !(code == 200 && numChunks == 1)) {
                                    throw new IOException("Unexpected HTTP " + code + " for range chunk " + chunkIdx);
                                }
                                ResponseBody body = resp.body();
                                if (body == null) {
                                    throw new IOException("Empty body for range chunk " + chunkIdx);
                                }

                                try (InputStream in = body.byteStream()) {
                                    long offset = rangeStart;
                                    long chunkWritten = 0L;
                                    while (chunkWritten < rangeLen) {
                                        if (cancelRequested.get() || fatalError.get() != null) {
                                            throw new InterruptedException("Cancelled");
                                        }
                                        int toRead = (int) Math.min(ioBuf.length, rangeLen - chunkWritten);
                                        int n = in.read(ioBuf, 0, toRead);
                                        if (n == -1) break;
                                        ByteBuffer bb = ByteBuffer.wrap(ioBuf, 0, n);
                                        while (bb.hasRemaining()) {
                                            offset += channel.write(bb, offset);
                                        }
                                        chunkWritten += n;
                                        workerInFlight.set(workerId, chunkWritten);
                                        maybeEmitProgress(
                                            safeName,
                                            totalBytes,
                                            completedBytes,
                                            workerInFlight,
                                            lastEmitMs,
                                            lastEmitBytes,
                                            emaSpeedBps,
                                            stateLock
                                        );
                                    }
                                    if (chunkWritten != rangeLen) {
                                        throw new IOException("Truncated chunk " + chunkIdx + ": " + chunkWritten + "/" + rangeLen);
                                    }
                                }

                                chunkOk = true;
                                break;
                            } catch (IllegalStateException nonRetryable) {
                                fatalError.compareAndSet(null, nonRetryable);
                                break;
                            } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                                break;
                            } catch (Exception ex) {
                                lastEx = ex;
                                workerInFlight.set(workerId, 0L);
                                if (attempt < MAX_CHUNK_RETRIES && !cancelRequested.get()) {
                                    try {
                                        Thread.sleep(Math.min(3000L, 350L * attempt));
                                    } catch (InterruptedException ie) {
                                        Thread.currentThread().interrupt();
                                        break;
                                    }
                                }
                            }
                        }

                        workerInFlight.set(workerId, 0L);

                        if (chunkOk) {
                            synchronized (stateLock) {
                                chunkStates[chunkIdx] = 1;
                            }
                            completedBytes.addAndGet(rangeLen);
                            synchronized (metaLock) {
                                metaRaf.seek(META_HEADER_BYTES + (long) chunkIdx);
                                metaRaf.write(1);
                            }
                            maybeEmitProgress(
                                safeName,
                                totalBytes,
                                completedBytes,
                                workerInFlight,
                                lastEmitMs,
                                lastEmitBytes,
                                emaSpeedBps,
                                stateLock
                            );
                        } else {
                            synchronized (stateLock) {
                                if (chunkStates[chunkIdx] == 2) chunkStates[chunkIdx] = 0;
                            }
                            if (lastEx != null && !cancelRequested.get()) {
                                fatalError.compareAndSet(null, lastEx);
                            }
                            break;
                        }
                    }
                    return null;
                }));
            }

            try {
                for (Future<Void> f : futures) {
                    f.get();
                }
            } finally {
                pool.shutdownNow();
            }

            if (fatalError.get() != null && !cancelRequested.get()) {
                Throwable t = fatalError.get();
                if (t instanceof Exception) throw (Exception) t;
                throw new RuntimeException(t);
            }
            if (!cancelRequested.get()) {
                channel.force(true);
            }
        }
    }

    private void maybeEmitProgress(
        String safeName,
        long totalBytes,
        AtomicLong completedBytes,
        AtomicLongArray workerInFlight,
        long[] lastEmitMs,
        long[] lastEmitBytes,
        double[] emaSpeedBps,
        Object lock
    ) {
        long now = System.currentTimeMillis();
        long inFlight = 0L;
        for (int i = 0; i < workerInFlight.length(); i++) {
            inFlight += workerInFlight.get(i);
        }
        long done = Math.min(totalBytes, completedBytes.get() + inFlight);
        long prevMs;
        long prevBytes;
        double speed;
        synchronized (lock) {
            if (now - lastEmitMs[0] < 300L && done < totalBytes) {
                return;
            }
            prevMs = lastEmitMs[0];
            prevBytes = lastEmitBytes[0];
            long dt = Math.max(1L, now - prevMs);
            long dBytes = Math.max(0L, done - prevBytes);
            double inst = (dBytes * 1000.0) / dt;
            if (emaSpeedBps[0] <= 0.0) {
                emaSpeedBps[0] = inst;
            } else {
                emaSpeedBps[0] = 0.7 * emaSpeedBps[0] + 0.3 * inst;
            }
            speed = emaSpeedBps[0];
            lastEmitMs[0] = now;
            lastEmitBytes[0] = done;
        }
        long speedBps = Math.round(speed);
        int eta = (speedBps > 0 && totalBytes > done) ? (int) ((totalBytes - done) / speedBps) : -1;
        emitMetrics(safeName, done, totalBytes, speedBps, eta);
    }

    private void emitMetrics(String safeName, long done, long totalBytes, long speedBps, int etaSec) {
        int pct = totalBytes > 0L ? (int) Math.min(99L, (done * 100L) / totalBytes) : 0;
        updateSnapshot(new Snapshot(
            true, "downloading", safeName, pct, done, totalBytes, speedBps, etaSec, null, null, null
        ));
        updateOngoingNotification(buildProgressNotification(safeName, pct, done, totalBytes, speedBps, etaSec, null));
    }

    private void downloadSingleStream(
        OkHttpClient client,
        String url,
        String safeName,
        File partFile,
        File metaFile,
        long knownTotal
    ) throws Exception {
        ModelStorageHelper.deleteQuietly(metaFile);
        long existing = partFile.exists() ? partFile.length() : 0L;

        Request.Builder rb = new Request.Builder()
            .url(url)
            .header("Accept-Encoding", "identity")
            .header("User-Agent", "Compact-Android/1.0")
            .get();
        if (existing > 0L && knownTotal > existing) {
            rb.header("Range", "bytes=" + existing + "-");
        }

        try (Response resp = client.newCall(rb.build()).execute()) {
            int code = resp.code();
            if (code == 416) {
                ModelStorageHelper.deleteQuietly(partFile);
                existing = 0L;
                try (Response retry = client.newCall(new Request.Builder()
                    .url(url)
                    .header("Accept-Encoding", "identity")
                    .header("User-Agent", "Compact-Android/1.0")
                    .get().build()).execute()) {
                    streamSingleResponse(retry, safeName, partFile, false, 0L);
                }
                return;
            }
            boolean append = (code == 206 && existing > 0L);
            if (!resp.isSuccessful() && !append) {
                throw new IllegalStateException("HTTP " + code + " downloading model");
            }
            streamSingleResponse(resp, safeName, partFile, append, append ? existing : 0L);
        }
    }

    private void streamSingleResponse(
        Response resp,
        String safeName,
        File partFile,
        boolean append,
        long initialDone
    ) throws Exception {
        ResponseBody body = resp.body();
        if (body == null) throw new IllegalStateException("Empty download response");
        long remLen = body.contentLength();
        long totalBytes = remLen > 0L ? (initialDone + remLen) : 0L;
        long done = initialDone;
        long lastEmitMs = System.currentTimeMillis();
        long lastBytes = done;
        double emaSpeed = 0.0;
        byte[] buf = new byte[IO_BUFFER_BYTES];

        emitMetrics(safeName, done, totalBytes, 0L, -1);
        try (InputStream in = body.byteStream();
             FileOutputStream out = new FileOutputStream(partFile, append)) {
            int r;
            while ((r = in.read(buf)) != -1) {
                if (cancelRequested.get()) break;
                out.write(buf, 0, r);
                done += r;
                long now = System.currentTimeMillis();
                long dt = now - lastEmitMs;
                if (dt >= 300L) {
                    double inst = ((done - lastBytes) * 1000.0) / Math.max(1L, dt);
                    emaSpeed = emaSpeed <= 0.0 ? inst : (0.7 * emaSpeed + 0.3 * inst);
                    long speedBps = Math.round(emaSpeed);
                    int eta = (speedBps > 0L && totalBytes > done) ? (int) ((totalBytes - done) / speedBps) : -1;
                    emitMetrics(safeName, done, totalBytes, speedBps, eta);
                    lastEmitMs = now;
                    lastBytes = done;
                }
            }
            if (!cancelRequested.get()) {
                out.getFD().sync();
            }
        }
    }
}
