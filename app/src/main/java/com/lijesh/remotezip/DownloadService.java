package com.lijesh.remotezip;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import java.io.File;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;

public class DownloadService extends Service {
    public static final String CHANNEL_ID = "remote_zip_dl_channel";
    public static final int NOTIF_ID = 1001;

    public static final String ACTION_START = "com.lijesh.remotezip.START";
    public static final String ACTION_TOGGLE_PAUSE = "com.lijesh.remotezip.TOGGLE_PAUSE";
    public static final String ACTION_STOP = "com.lijesh.remotezip.STOP";

    public static volatile String pendingUrl;
    public static volatile File pendingDestDir;
    public static volatile List<ZipEntryInfo> pendingEntries = new ArrayList<>();
    public static volatile int pendingWorkers = ZipDownloadEngine.DEFAULT_WORKERS;
    public static volatile long pendingChunkSizeBytes = ZipDownloadEngine.DEFAULT_PART_SIZE;
    public static volatile boolean isRunning = false;
    public static volatile ZipDownloadEngine.ProgressState lastState;

public static class MultiDownloadBatch {
public final String url;
public final File destDir;
public final List<ZipEntryInfo> entries;

public MultiDownloadBatch(String url, File destDir, List<ZipEntryInfo> entries) {
this.url = url;
this.destDir = destDir;
this.entries = entries;
}
}

public static final ArrayDeque<MultiDownloadBatch> pendingBatchQueue = new ArrayDeque<>();
public static volatile int batchCompletedAccum = 0;

    private static volatile DownloadService activeInstance;
    private static volatile UiCallback uiCallback;

    public interface UiCallback {
        void onProgress(ZipDownloadEngine.ProgressState state);
        void onFileVerified(ZipEntryInfo info);
        void onComplete(int totalVerified);
        void onError(String message);
        void onCancelled();
    }

    public static void setUiCallback(UiCallback callback) {
        uiCallback = callback;
    }

    public static void updateActiveUrl(String newUrl) {
        pendingUrl = newUrl;
        DownloadService inst = activeInstance;
        if (inst != null && inst.engine != null) {
            inst.engine.updateUrl(newUrl);
            if (lastState != null) {
                lastState.expiredLink = false;
                lastState.paused = false;
                lastState.status = "Downloading";
                inst.notifManager.notify(NOTIF_ID, inst.buildNotification(lastState));
                UiCallback cb = uiCallback;
                if (cb != null) cb.onProgress(lastState);
            }
        }
    }

    private ZipDownloadEngine engine;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private NotificationManager notifManager;
    private SettingsStore settingsStore;

    @Override
    public void onCreate() {
        super.onCreate();
        activeInstance = this;
        settingsStore = new SettingsStore(this);
        notifManager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || intent.getAction() == null) return START_NOT_STICKY;

        String action = intent.getAction();
        if (ACTION_START.equals(action)) {
            if (!isRunning) {
                startDownloadTask();
            }
        } else if (ACTION_TOGGLE_PAUSE.equals(action)) {
            if (engine != null) {
                boolean nextPause = !engine.isPaused();
                engine.setPaused(nextPause);
                if (lastState != null) {
                    lastState.paused = nextPause;
                    if (!nextPause) lastState.expiredLink = false;
                    lastState.status = nextPause ? "Paused" : "Downloading";
                    if (nextPause) persistCurrentPartial(lastState, pendingDestDir);
                    notifManager.notify(NOTIF_ID, buildNotification(lastState));
                    UiCallback cb = uiCallback;
                    if (cb != null) cb.onProgress(lastState);
                }
            }
        } else if (ACTION_STOP.equals(action)) {
            pendingBatchQueue.clear();
            batchCompletedAccum = 0;
            if (engine != null) {
                engine.cancel();
            } else {
                stopSelfSafely();
            }
        }
        return START_NOT_STICKY;
    }

    private void startDownloadTask() {
        isRunning = true;
        acquireLocks();

        int workers = pendingWorkers;
        long chunkSize = pendingChunkSizeBytes;

        Notification initial = buildBasicNotification(
                "Starting download...", "Preparing " + workers + " workers", false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, initial);
        }
        launchEngineForCurrentPending();
    }

    private void launchEngineForCurrentPending() {
        int workers = pendingWorkers;
        long chunkSize = pendingChunkSizeBytes;

        final String url = pendingUrl;
        final File destDir = pendingDestDir;
        final String folderName = destDir != null ? destDir.getName() : "";
        final List<ZipEntryInfo> list = new ArrayList<>(pendingEntries);

        RemoteZipReader reader = new RemoteZipReader();
        engine = new ZipDownloadEngine(reader, workers, chunkSize);

        new Thread(() -> engine.downloadAll(url, destDir, list, new ZipDownloadEngine.Listener() {
            @Override
            public void onProgress(ZipDownloadEngine.ProgressState state) {
                lastState = state;
                if (state.expiredLink) {
                    persistCurrentPartial(state, destDir);
                }
                notifManager.notify(NOTIF_ID, buildNotification(state));
                UiCallback cb = uiCallback;
                if (cb != null) cb.onProgress(state);
            }

            @Override
            public void onFileVerified(ZipEntryInfo info) {
                settingsStore.addRecentCompleted(info.baseName, info.fileSize, folderName);
                UiCallback cb = uiCallback;
                if (cb != null) cb.onFileVerified(info);
            }

            @Override
            public void onComplete(int totalVerified) {
                settingsStore.clearPartialFile();
                MultiDownloadBatch next = pendingBatchQueue.pollFirst();
                if (next != null && next.entries != null && !next.entries.isEmpty()) {
                    batchCompletedAccum += totalVerified;
                    pendingUrl = next.url;
                    pendingDestDir = next.destDir;
                    pendingEntries = next.entries;
                    ZipDownloadEngine.ProgressState s = lastState != null ? lastState : new ZipDownloadEngine.ProgressState();
                    s.status = "Starting next archive (" + (pendingBatchQueue.size() + 1) + " left)...";
                    s.activeWorkers = 0;
                    s.speedBytesPerSec = 0;
                    lastState = s;
                    if (s.currentFilename != null) {
                        notifManager.notify(NOTIF_ID, buildNotification(s));
                    }
                    launchEngineForCurrentPending();
                    return;
                }
                int grandTotal = batchCompletedAccum + totalVerified;
                batchCompletedAccum = 0;
                ZipDownloadEngine.ProgressState s = lastState != null ? lastState : new ZipDownloadEngine.ProgressState();
                s.status = "COMPLETED";
                s.verifiedCount = grandTotal;
                if (s.totalFiles < grandTotal) s.totalFiles = grandTotal;
                s.activeWorkers = 0;
                s.speedBytesPerSec = 0;
                lastState = s;
                isRunning = false;
                releaseLocks();
                stopForeground(STOP_FOREGROUND_DETACH);
                notifManager.notify(NOTIF_ID, buildDoneNotification(
                        "Download Complete",
                        "All " + grandTotal + " file(s) verified (CRC32 OK)."
                ));
                UiCallback cb = uiCallback;
                if (cb != null) cb.onComplete(grandTotal);
                stopSelf();
            }

            @Override
            public void onError(String message) {
                persistCurrentPartial(lastState, destDir);
                pendingBatchQueue.clear();
                batchCompletedAccum = 0;
                ZipDownloadEngine.ProgressState s = lastState != null ? lastState : new ZipDownloadEngine.ProgressState();
                String msg = message != null ? message : "Unknown error";
                s.status = msg.toUpperCase(Locale.ROOT).startsWith("ERROR") ? msg : "ERROR: " + msg;
                s.activeWorkers = 0;
                s.speedBytesPerSec = 0;
                lastState = s;
                isRunning = false;
                releaseLocks();
                stopForeground(STOP_FOREGROUND_DETACH);
                notifManager.notify(NOTIF_ID, buildDoneNotification("Download Error", msg));
                UiCallback cb = uiCallback;
                if (cb != null) cb.onError(message);
                stopSelf();
            }

            @Override
            public void onCancelled() {
                persistCurrentPartial(lastState, destDir);
                pendingBatchQueue.clear();
                batchCompletedAccum = 0;
                ZipDownloadEngine.ProgressState s = lastState != null ? lastState : new ZipDownloadEngine.ProgressState();
                s.status = "CANCELLED";
                s.activeWorkers = 0;
                s.speedBytesPerSec = 0;
                lastState = s;
                isRunning = false;
                releaseLocks();
                stopForeground(STOP_FOREGROUND_REMOVE);
                UiCallback cb = uiCallback;
                if (cb != null) cb.onCancelled();
                stopSelf();
            }
        }), "ZipDownloadThread").start();
    }

    private void persistCurrentPartial(ZipDownloadEngine.ProgressState s, File destDir) {
        if (s != null && s.currentFilename != null && s.currentBytes > 0 && s.currentBytes < s.currentTotalBytes) {
            String folder = destDir != null ? destDir.getName() : "";
            settingsStore.savePartialFile(s.currentFilename, s.currentBytes, s.currentTotalBytes, folder);
        }
    }

    private void stopSelfSafely() {
        isRunning = false;
        releaseLocks();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void acquireLocks() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RemoteZip::DownloadWakeLock");
                wakeLock.acquire(6 * 60 * 60 * 1000L);
            }
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "RemoteZip::WifiLock");
                wifiLock.acquire();
            }
        } catch (Exception ignored) {
        }
    }

    private void releaseLocks() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) {}
        try {
            if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        } catch (Exception ignored) {}
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "ZIP Downloads", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Live progress for remote ZIP extraction");
            notifManager.createNotificationChannel(ch);
        }
    }

    private static String formatNotifBytes(long n) {
        if (n >= 1_000_000_000L) {
            return String.format(Locale.US, "%.2f GB", n / 1_000_000_000.0);
        }
        return String.format(Locale.US, "%.0f MB", n / 1_000_000.0);
    }

    private Notification buildNotification(ZipDownloadEngine.ProgressState s) {
        int pct = s.currentTotalBytes > 0
                ? (int) Math.min(100, (s.currentBytes * 100L) / s.currentTotalBytes) : 0;
        String speedStr = s.expiredLink ? "LINK EXPIRED"
                : (s.paused ? "PAUSED"
                : String.format(Locale.US, "%.2f MB/s", s.speedBytesPerSec / 1_000_000.0));
        String sizePart = formatNotifBytes(s.currentBytes) + " / " + formatNotifBytes(s.currentTotalBytes);
        String title = String.format(Locale.US, "[%d/%d] %s • %s",
                s.currentIndex, s.totalFiles, sizePart, speedStr);
        String text = String.format(Locale.US, "%d%% • %s • %s",
                pct, s.currentFilename, s.status);

        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Intent pauseIntent = new Intent(this, DownloadService.class).setAction(ACTION_TOGGLE_PAUSE);
        PendingIntent pausePi = PendingIntent.getService(
                this, 1, pauseIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Intent stopIntent = new Intent(this, DownloadService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(
                this, 2, stopIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(text)
                .setProgress(100, pct, false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPi)
                .addAction(s.paused ? android.R.drawable.ic_media_play : android.R.drawable.ic_media_pause,
                        s.paused ? "Resume" : "Pause", pausePi)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPi)
                .build();
    }

    private Notification buildBasicNotification(String title, String text, boolean done) {
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(done ? android.R.drawable.stat_sys_download_done : android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(!done)
                .setOnlyAlertOnce(true)
                .build();
    }

    private Notification buildDoneNotification(String title, String text) {
        return buildBasicNotification(title, text, true);
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        if (activeInstance == this) activeInstance = null;
        releaseLocks();
        super.onDestroy();
    }
}
