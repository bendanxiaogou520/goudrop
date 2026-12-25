package com.litedrop.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class LiteDropService extends Service implements LiteDropServer.Listener {

    private static final String TAG = "LiteDropService";
    public static final String ACTION_STOP = "com.litedrop.app.ACTION_STOP";
    public static final String ACTION_ENQUEUE_URIS = "com.litedrop.app.ACTION_ENQUEUE_URIS";
    public static final String ACTION_ENQUEUE_TEXT = "com.litedrop.app.ACTION_ENQUEUE_TEXT";
    public static final String EXTRA_URIS = "extra_uris";
    public static final String EXTRA_TEXT = "extra_text";
    public static final String EXTRA_FROM_SHARE = "extra_from_share";

    private static final String CHANNEL_ID = "litedrop_bg_channel";
    private static final int NOTIF_ID = 53318;
    private static final String PREFS_HIST = "litedrop_history";
    private static final long PENDING_EXPIRE_MS = 30_000L;
    private static final int MAX_UPLOAD_HISTORY = 20;

    public interface UiCallback {
        void onStateChanged();
        void onToast(String msg);
        void onUploadProgress(JSONObject progress);
    }

    private static class PendingItem {
        final Uri uri;
        final String text;
        final long createdAt;

        PendingItem(Uri uri, String text) {
            this.uri = uri;
            this.text = text;
            this.createdAt = System.currentTimeMillis();
        }
    }

    private static class UploadTask {
        final String id;
        final Uri uri;
        final String name;
        volatile long size;
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        volatile HttpURLConnection conn;
        volatile InputStream inputStream;
        volatile int pct;
        volatile String status; // queued, sending, ok, err, cancelled
        volatile String message;
        volatile String speedText;
        volatile double speedBps;
        volatile long updatedAt;

        UploadTask(String id, Uri uri, String name, long size) {
            this.id = id;
            this.uri = uri;
            this.name = name;
            this.size = size;
            this.pct = 0;
            this.status = "queued";
            this.message = "等待发送...";
            this.speedText = "";
            this.speedBps = 0;
            this.updatedAt = System.currentTimeMillis();
        }

        JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("id", id);
                obj.put("name", name);
                obj.put("size", size);
                obj.put("pct", pct);
                obj.put("status", status);
                obj.put("message", message);
                obj.put("speedText", speedText != null ? speedText : "");
                obj.put("speedBps", speedBps);
            } catch (Exception ignored) {}
            return obj;
        }
    }

    private static volatile LiteDropService instance;
    private static volatile UiCallback uiCallback;

    private LiteDropServer server;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService sendPool = Executors.newSingleThreadExecutor();
    private final ExecutorService probeWaitPool = Executors.newSingleThreadExecutor();
    private final ExecutorService cancelPool = Executors.newCachedThreadPool();

    private final List<JSONObject> historyList = new ArrayList<>();
    private final List<PendingItem> pendingQueue = new ArrayList<>();
    private final LinkedHashMap<String, UploadTask> uploadTasks = new LinkedHashMap<>();
    private final AtomicBoolean flushInFlight = new AtomicBoolean(false);
    private final Runnable pendingCleanupRunnable = this::pruneExpiredPending;

    private volatile String lastNotifNote = "";
    private volatile long lastProgressNotifAt = 0L;
    private volatile boolean hasActiveUploadNotif = false;

    public static LiteDropService getInstance() {
        return instance;
    }

    public static void setUiCallback(UiCallback cb) {
        uiCallback = cb;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        loadHistory();
        ensureNotificationChannel();
        startAsForeground("等待电脑连接 · 后台可随时接收");

        server = new LiteDropServer(this, this);
        server.start();

        UiCallback cb = uiCallback;
        if (cb != null) cb.onStateChanged();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String action = intent.getAction();
            if (ACTION_STOP.equals(action)) {
                cancelAllActiveUploads("服务已停止");
                stopForegroundCompat();
                stopSelf();
                return START_NOT_STICKY;
            } else if (ACTION_ENQUEUE_URIS.equals(action)) {
                List<Uri> uris = extractUrisFromIntent(intent);
                if (!uris.isEmpty()) {
                    enqueueUris(uris);
                }
            } else if (ACTION_ENQUEUE_TEXT.equals(action)) {
                String text = intent.getStringExtra(EXTRA_TEXT);
                boolean fromShare = intent.getBooleanExtra(EXTRA_FROM_SHARE, false);
                if (text != null && !text.trim().isEmpty()) {
                    if (fromShare) {
                        enqueueSharedText(text);
                    } else {
                        sendTextAsync(text);
                    }
                }
            }
        }
        return START_STICKY;
    }

    @Override
    public void onTimeout(int startId) {
        handleForegroundTimeout(startId);
    }

    // Android 15 (API 35) dataSync FGS timeout callback (kept without @Override for compileSdk 34)
    public void onTimeout(int startId, int fgsType) {
        handleForegroundTimeout(startId);
    }

    private void handleForegroundTimeout(int startId) {
        Log.w(TAG, "Foreground service dataSync timeout reached, stopping gracefully. startId=" + startId);
        cancelAllActiveUploads("后台服务超时已停止");
        stopForegroundCompat();
        stopSelf(startId);
    }

    private void stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacks(pendingCleanupRunnable);
        cancelAllActiveUploads("服务已关闭");
        if (instance == this) instance = null;
        if (server != null) server.stop();
        sendPool.shutdownNow();
        probeWaitPool.shutdownNow();
        cancelPool.shutdownNow();
        UiCallback cb = uiCallback;
        if (cb != null) cb.onStateChanged();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private List<Uri> extractUrisFromIntent(Intent intent) {
        List<Uri> out = new ArrayList<>();
        ArrayList<Uri> extraUris = intent.getParcelableArrayListExtra(EXTRA_URIS);
        if (extraUris != null) {
            for (Uri u : extraUris) {
                if (u != null) out.add(u);
            }
        }
        if (out.isEmpty()) {
            ClipData clip = intent.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri u = clip.getItemAt(i).getUri();
                    if (u != null) out.add(u);
                }
            }
        }
        return out;
    }

    private void ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID,
                        "轻传后台传输服务",
                        NotificationManager.IMPORTANCE_LOW
                );
                ch.setDescription("保持后台可稳定收发电脑照片、文件和文字");
                ch.setShowBadge(false);
                ch.enableVibration(false);
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private void startAsForeground(String contentText) {
        try {
            Notification notif = buildNotification("轻传后台运行中", contentText, -1);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIF_ID, notif);
            }
        } catch (Exception e) {
            Log.e(TAG, "startAsForeground failed: " + e.getMessage(), e);
        }
    }

    private void updateNotification(String title, String contentText, int progressPct) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIF_ID, buildNotification(title, contentText, progressPct));
            }
        } catch (Exception ignored) {}
    }

    private Notification buildNotification(String title, String contentText, int progressPct) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Intent stopIntent = new Intent(this, LiteDropService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(
                this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Notification.Builder b = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);

        b.setContentTitle(title)
                .setContentText(contentText)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(null, "停止服务", stopPi).build());
        if (progressPct >= 0) {
            b.setProgress(100, Math.min(100, progressPct), false);
        } else {
            b.setProgress(0, 0, false);
        }
        return b.build();
    }

    private void refreshNotifLine() {
        if (hasActiveUploadNotif) return;
        String base;
        if (server != null && server.isPcOnline()) {
            base = "已连电脑：" + server.getPcName() + "（" + server.getPcIp() + "）";
        } else {
            base = "等待电脑连接 · 后台随时接收";
        }
        String text = lastNotifNote.isEmpty() ? base : (lastNotifNote + " · " + base);
        updateNotification("轻传后台运行中", text, -1);
    }

    private void updateUploadNotification(String fileName, int pct, String speedText, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && (now - lastProgressNotifAt) < 500L) return;
        lastProgressNotifAt = now;
        hasActiveUploadNotif = true;
        String detail = pct + "%";
        if (speedText != null && !speedText.isEmpty()) {
            detail = detail + " · " + speedText;
        }
        updateNotification("正在发送：" + fileName, detail, pct);
    }

    private void finishUploadNotification() {
        hasActiveUploadNotif = false;
        refreshNotifLine();
    }

    // ---- Shared API for MainActivity ----
    public boolean isPcOnline() {
        return server != null && server.isPcOnline();
    }

    public String getPcIp() {
        return server != null ? server.getPcIp() : "";
    }

    public String getPcName() {
        return server != null ? server.getPcName() : "";
    }

    public String getManualPcIp() {
        return server != null ? server.getManualPcIp() : "";
    }

    public String getLastPcIp() {
        return server != null ? server.getLastPcIp() : "";
    }

    public boolean setManualPcIp(String ip) {
        return server != null && server.setManualPcIp(ip);
    }

    public void scanNow() {
        if (server != null) server.scanNow();
    }

    // ---- Background Upload Queue & Pending Management ----
    public void enqueueUris(List<Uri> uris) {
        if (uris == null || uris.isEmpty()) return;
        if (isPcOnline()) {
            submitUrisDirectly(uris);
            return;
        }
        synchronized (pendingQueue) {
            pruneExpiredPendingLocked();
            for (Uri u : uris) {
                if (u != null) pendingQueue.add(new PendingItem(u, null));
            }
        }
        schedulePendingExpiryCleanup();
        triggerFlushPending(true);
    }

    public void enqueueSharedText(String text) {
        if (text == null || text.trim().isEmpty()) return;
        if (isPcOnline()) {
            sendTextAsync(text);
            return;
        }
        synchronized (pendingQueue) {
            pruneExpiredPendingLocked();
            pendingQueue.add(new PendingItem(null, text));
        }
        schedulePendingExpiryCleanup();
        triggerFlushPending(true);
    }

    public void sendTextAsync(String text) {
        sendPool.execute(() -> sendTextInternal(text));
    }

    private void schedulePendingExpiryCleanup() {
        mainHandler.removeCallbacks(pendingCleanupRunnable);
        mainHandler.postDelayed(pendingCleanupRunnable, PENDING_EXPIRE_MS + 500L);
    }

    private void pruneExpiredPending() {
        synchronized (pendingQueue) {
            pruneExpiredPendingLocked();
        }
    }

    private void pruneExpiredPendingLocked() {
        long now = System.currentTimeMillis();
        Iterator<PendingItem> it = pendingQueue.iterator();
        while (it.hasNext()) {
            PendingItem item = it.next();
            if ((now - item.createdAt) > PENDING_EXPIRE_MS) {
                it.remove();
            }
        }
    }

    private void triggerFlushPending(boolean notifyIfOffline) {
        if (!flushInFlight.compareAndSet(false, true)) {
            return;
        }
        probeWaitPool.execute(() -> {
            try {
                if (!isPcOnline()) {
                    scanNow();
                    long deadline = System.currentTimeMillis() + 2500L;
                    while (System.currentTimeMillis() < deadline && !isPcOnline()) {
                        try { Thread.sleep(350); } catch (InterruptedException e) { break; }
                    }
                }

                List<PendingItem> ready = new ArrayList<>();
                synchronized (pendingQueue) {
                    pruneExpiredPendingLocked();
                    if (!isPcOnline()) {
                        if (notifyIfOffline && !pendingQueue.isEmpty()) {
                            emitToast("电脑未连接，请先打开电脑「轻传」或填写电脑 IP");
                        }
                        return;
                    }
                    ready.addAll(pendingQueue);
                    pendingQueue.clear();
                }

                List<Uri> uris = new ArrayList<>();
                List<String> texts = new ArrayList<>();
                for (PendingItem item : ready) {
                    if (item.uri != null) uris.add(item.uri);
                    if (item.text != null) texts.add(item.text);
                }
                for (String t : texts) {
                    sendTextAsync(t);
                }
                if (!uris.isEmpty()) {
                    submitUrisDirectly(uris);
                }
            } finally {
                flushInFlight.set(false);
                boolean stillHasFresh;
                synchronized (pendingQueue) {
                    pruneExpiredPendingLocked();
                    stillHasFresh = !pendingQueue.isEmpty() && isPcOnline();
                }
                if (stillHasFresh) {
                    triggerFlushPending(false);
                }
            }
        });
    }

    private void submitUrisDirectly(List<Uri> uris) {
        List<UploadTask> created = new ArrayList<>();
        for (Uri uri : uris) {
            if (uri == null) continue;
            FileMeta meta = resolveFileMeta(uri);
            String taskId = UUID.randomUUID().toString();
            UploadTask task = new UploadTask(taskId, uri, meta.name, meta.size);
            synchronized (uploadTasks) {
                uploadTasks.put(taskId, task);
                trimUploadTasksLocked();
            }
            created.add(task);
            emitUploadProgress(task);
        }
        for (UploadTask task : created) {
            sendPool.execute(() -> runUploadTask(task));
        }
    }

    private static class FileMeta {
        String name;
        long size;
    }

    private FileMeta resolveFileMeta(Uri uri) {
        FileMeta meta = new FileMeta();
        meta.name = "file_" + System.currentTimeMillis();
        meta.size = -1L;
        ContentResolver resolver = getContentResolver();
        try (Cursor c = resolver.query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (nameIdx >= 0) {
                    String n = c.getString(nameIdx);
                    if (n != null && !n.trim().isEmpty()) meta.name = n.trim();
                }
                int sizeIdx = c.getColumnIndex(OpenableColumns.SIZE);
                if (sizeIdx >= 0 && !c.isNull(sizeIdx)) {
                    meta.size = c.getLong(sizeIdx);
                }
            }
        } catch (Exception ignored) {}
        return meta;
    }

    public boolean cancelUpload(String taskId) {
        if (taskId == null || taskId.isEmpty()) return false;
        UploadTask task;
        synchronized (uploadTasks) {
            task = uploadTasks.get(taskId);
        }
        if (task == null) return false;
        String st = task.status;
        if (!"sending".equals(st) && !"queued".equals(st)) {
            return false;
        }
        task.cancelled.set(true);
        task.status = "cancelled";
        task.message = "已取消";
        task.speedText = "";
        task.speedBps = 0;
        task.updatedAt = System.currentTimeMillis();
        emitUploadProgress(task);

        final HttpURLConnection c = task.conn;
        final InputStream is = task.inputStream;
        cancelPool.execute(() -> {
            try { if (is != null) is.close(); } catch (Exception ignored) {}
            try { if (c != null) c.disconnect(); } catch (Exception ignored) {}
        });
        return true;
    }

    private void cancelAllActiveUploads(String reason) {
        List<UploadTask> active = new ArrayList<>();
        synchronized (uploadTasks) {
            for (UploadTask t : uploadTasks.values()) {
                if ("sending".equals(t.status) || "queued".equals(t.status)) {
                    t.cancelled.set(true);
                    t.status = "cancelled";
                    t.message = reason;
                    t.speedText = "";
                    t.speedBps = 0;
                    active.add(t);
                }
            }
        }
        for (UploadTask t : active) {
            emitUploadProgress(t);
            final HttpURLConnection c = t.conn;
            final InputStream is = t.inputStream;
            try { if (is != null) is.close(); } catch (Exception ignored) {}
            try { if (c != null) c.disconnect(); } catch (Exception ignored) {}
        }
        hasActiveUploadNotif = false;
    }

    public void clearCompletedUploads() {
        synchronized (uploadTasks) {
            Iterator<Map.Entry<String, UploadTask>> it = uploadTasks.entrySet().iterator();
            while (it.hasNext()) {
                UploadTask t = it.next().getValue();
                if (!"sending".equals(t.status) && !"queued".equals(t.status)) {
                    it.remove();
                }
            }
        }
        UiCallback cb = uiCallback;
        if (cb != null) cb.onStateChanged();
    }

    private void trimUploadTasksLocked() {
        while (uploadTasks.size() > MAX_UPLOAD_HISTORY) {
            String removableKey = null;
            for (Map.Entry<String, UploadTask> entry : uploadTasks.entrySet()) {
                String st = entry.getValue().status;
                if (!"sending".equals(st) && !"queued".equals(st)) {
                    removableKey = entry.getKey();
                    break;
                }
            }
            if (removableKey == null) break;
            uploadTasks.remove(removableKey);
        }
    }

    private void runUploadTask(UploadTask task) {
        if (task.cancelled.get()) {
            markTaskCancelled(task);
            return;
        }
        if (!isPcOnline()) {
            task.status = "err";
            task.message = "电脑未连接";
            task.speedText = "";
            task.speedBps = 0;
            task.updatedAt = System.currentTimeMillis();
            emitUploadProgress(task);
            return;
        }

        ContentResolver resolver = getContentResolver();
        HttpURLConnection conn = null;
        AssetFileDescriptor afd = null;
        InputStream in = null;
        long sent = 0L;
        long fileSize = task.size;

        try {
            try {
                afd = resolver.openAssetFileDescriptor(task.uri, "r");
                if (afd != null) {
                    long realLen = afd.getLength();
                    if (realLen >= 0) {
                        fileSize = realLen;
                        task.size = realLen;
                    }
                    in = afd.createInputStream();
                }
            } catch (Exception ignored) {}
            if (in == null) {
                in = resolver.openInputStream(task.uri);
            }
            if (in == null) throw new IllegalStateException("无法读取该文件");
            task.inputStream = in;

            if (task.cancelled.get()) {
                markTaskCancelled(task);
                return;
            }

            task.status = "sending";
            task.pct = 0;
            task.message = "正在连接电脑...";
            task.speedText = "";
            task.speedBps = 0;
            task.updatedAt = System.currentTimeMillis();
            emitUploadProgress(task);
            updateUploadNotification(task.name, 0, "", true);

            String pcIp = getPcIp();
            URL url = new URL("http://" + pcIp + ":" + LiteDropServer.DROP_PORT + "/litedrop/upload");
            conn = (HttpURLConnection) url.openConnection();
            task.conn = conn;
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(180000);
            conn.setRequestProperty("X-LiteDrop-Token", LiteDropServer.TOKEN);
            conn.setRequestProperty("X-File-Name", URLEncoder.encode(task.name, "UTF-8").replace("+", "%20"));
            conn.setChunkedStreamingMode(65536);

            byte[] buf = new byte[65536];
            long lastSampleMs = System.currentTimeMillis();
            long lastSampleBytes = 0L;
            double smoothBps = -1.0;

            try (OutputStream out = conn.getOutputStream()) {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (task.cancelled.get()) {
                        markTaskCancelled(task);
                        return;
                    }
                    if (n == 0) continue;
                    out.write(buf, 0, n);
                    sent += n;

                    long now = System.currentTimeMillis();
                    long elapsed = now - lastSampleMs;
                    if (elapsed >= 180L) {
                        long deltaBytes = sent - lastSampleBytes;
                        double instBps = (deltaBytes * 1000.0) / Math.max(1L, elapsed);
                        smoothBps = (smoothBps < 0) ? instBps : (smoothBps * 0.65 + instBps * 0.35);
                        lastSampleMs = now;
                        lastSampleBytes = sent;

                        long displayTotal = Math.max(fileSize, sent);
                        int pct = displayTotal > 0 ? (int) Math.min(99L, (sent * 100L) / displayTotal) : 50;
                        String speedStr = formatSpeed(smoothBps);
                        task.size = displayTotal;
                        task.pct = pct;
                        task.speedBps = smoothBps;
                        task.speedText = speedStr;
                        task.message = "正在发送...";
                        task.updatedAt = now;
                        emitUploadProgress(task);
                        updateUploadNotification(task.name, pct, speedStr, false);
                    }
                }
                if (task.cancelled.get()) {
                    markTaskCancelled(task);
                    return;
                }
                out.flush();
            }

            if (task.cancelled.get()) {
                markTaskCancelled(task);
                return;
            }

            int code = conn.getResponseCode();
            if (task.cancelled.get()) {
                markTaskCancelled(task);
                return;
            }
            if (code == 200) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                try (InputStream respIn = conn.getInputStream()) {
                    int n;
                    while ((n = respIn.read(buf)) >= 0) baos.write(buf, 0, n);
                }
                JSONObject resp = new JSONObject(baos.toString("UTF-8"));
                String loc = resp.optString("locationLabel", "电脑");
                long finalSize = resp.optLong("size", sent);
                if (finalSize <= 0) finalSize = sent > 0 ? sent : fileSize;

                task.size = finalSize;
                task.pct = 100;
                task.status = "ok";
                task.speedText = "";
                task.speedBps = 0;
                task.message = "已存至电脑「" + loc + "」";
                task.updatedAt = System.currentTimeMillis();
                emitUploadProgress(task);
                lastNotifNote = "已发送：" + task.name;
                addHistoryEntry("out", inferKind(task.name), task.name, finalSize, null, "已存入电脑「" + loc + "」");
            } else {
                task.size = Math.max(fileSize, sent);
                task.pct = 0;
                task.status = "err";
                task.speedText = "";
                task.speedBps = 0;
                task.message = "发送失败 HTTP " + code;
                task.updatedAt = System.currentTimeMillis();
                emitUploadProgress(task);
            }
        } catch (Exception e) {
            if (task.cancelled.get()) {
                markTaskCancelled(task);
            } else {
                task.size = Math.max(fileSize, sent);
                task.pct = 0;
                task.status = "err";
                task.speedText = "";
                task.speedBps = 0;
                String msg = e.getMessage();
                task.message = "失败：" + (msg != null && !msg.isEmpty() ? msg : "网络中断");
                task.updatedAt = System.currentTimeMillis();
                emitUploadProgress(task);
            }
        } finally {
            task.conn = null;
            task.inputStream = null;
            try { if (in != null) in.close(); } catch (Exception ignored) {}
            try { if (afd != null) afd.close(); } catch (Exception ignored) {}
            if (conn != null) {
                try { conn.disconnect(); } catch (Exception ignored) {}
            }
            finishUploadNotification();
        }
    }

    private void markTaskCancelled(UploadTask task) {
        task.status = "cancelled";
        task.message = "已取消";
        task.speedText = "";
        task.speedBps = 0;
        task.updatedAt = System.currentTimeMillis();
        emitUploadProgress(task);
    }

    private String formatSpeed(double bps) {
        if (bps <= 0 || Double.isNaN(bps) || Double.isInfinite(bps)) return "";
        if (bps < 1024.0) return String.format(Locale.US, "%.0f B/s", bps);
        if (bps < 1024.0 * 1024.0) return String.format(Locale.US, "%.1f KB/s", bps / 1024.0);
        return String.format(Locale.US, "%.1f MB/s", bps / (1024.0 * 1024.0));
    }

    private String inferKind(String name) {
        String low = name.toLowerCase(Locale.ROOT);
        if (low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".png") || low.endsWith(".webp")
                || low.endsWith(".gif") || low.endsWith(".heic") || low.endsWith(".heif") || low.endsWith(".bmp") || low.endsWith(".dng")) {
            return "image";
        }
        if (low.endsWith(".mp4") || low.endsWith(".mov") || low.endsWith(".mkv") || low.endsWith(".avi")
                || low.endsWith(".webm") || low.endsWith(".3gp") || low.endsWith(".m4v")) {
            return "video";
        }
        return "file";
    }

    private void sendTextInternal(String text) {
        if (text == null || text.trim().isEmpty()) {
            emitToast("内容不能为空");
            return;
        }
        if (!isPcOnline()) {
            emitToast("电脑未连接，请先确认电脑「轻传」已开启");
            return;
        }
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://" + getPcIp() + ":" + LiteDropServer.DROP_PORT + "/litedrop/text");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("X-LiteDrop-Token", LiteDropServer.TOKEN);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");

            JSONObject body = new JSONObject();
            body.put("text", text);
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
            int code = conn.getResponseCode();
            if (code == 200) {
                addHistoryEntry("out", "text", "发往电脑的文字", bytes.length, text, "已复制到电脑剪贴板");
                emitToast("已发到电脑剪贴板");
            } else {
                emitToast("发送失败 HTTP " + code);
            }
        } catch (Exception e) {
            emitToast("发送失败：" + e.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void emitUploadProgress(UploadTask task) {
        UiCallback cb = uiCallback;
        if (cb != null) {
            cb.onUploadProgress(task.toJson());
        }
    }

    private void emitToast(String msg) {
        UiCallback cb = uiCallback;
        if (cb != null) {
            cb.onToast(msg);
        }
    }

    private void loadHistory() {
        try {
            SharedPreferences sp = getSharedPreferences(PREFS_HIST, Context.MODE_PRIVATE);
            String raw = sp.getString("items", "[]");
            JSONArray arr = new JSONArray(raw);
            synchronized (historyList) {
                historyList.clear();
                for (int i = 0; i < arr.length() && i < 50; i++) {
                    historyList.add(arr.getJSONObject(i));
                }
            }
        } catch (Exception ignored) {}
    }

    private void saveHistory() {
        try {
            JSONArray arr = new JSONArray();
            synchronized (historyList) {
                for (int i = 0; i < historyList.size() && i < 50; i++) {
                    arr.put(historyList.get(i));
                }
            }
            getSharedPreferences(PREFS_HIST, Context.MODE_PRIVATE)
                    .edit()
                    .putString("items", arr.toString())
                    .apply();
        } catch (Exception ignored) {}
    }

    public void addHistoryEntry(String dir, String kind, String name, long size, String text, String locationLabel) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("id", UUID.randomUUID().toString());
            obj.put("ts", System.currentTimeMillis());
            obj.put("dir", dir);
            obj.put("kind", kind);
            obj.put("name", name);
            obj.put("size", size);
            if (text != null) obj.put("text", text);
            obj.put("locationLabel", locationLabel);
            synchronized (historyList) {
                historyList.add(0, obj);
                while (historyList.size() > 50) {
                    historyList.remove(historyList.size() - 1);
                }
            }
            saveHistory();
            UiCallback cb = uiCallback;
            if (cb != null) cb.onStateChanged();
        } catch (Exception ignored) {}
    }

    public void clearHistory() {
        synchronized (historyList) {
            historyList.clear();
        }
        saveHistory();
        UiCallback cb = uiCallback;
        if (cb != null) cb.onStateChanged();
    }

    public JSONArray getUploadTasksJson() {
        JSONArray arr = new JSONArray();
        synchronized (uploadTasks) {
            for (UploadTask t : uploadTasks.values()) {
                arr.put(t.toJson());
            }
        }
        return arr;
    }

    public JSONObject buildStateJson() {
        JSONObject obj = new JSONObject();
        try {
            boolean online = isPcOnline();
            obj.put("pcOnline", online);
            obj.put("pcIp", online ? getPcIp() : "");
            obj.put("pcName", online ? getPcName() : "");
            obj.put("manualPcIp", getManualPcIp());
            obj.put("lastPcIp", getLastPcIp());
            obj.put("localIps", new JSONArray(LiteDropServer.getLocalIps()));
            obj.put("dropPort", LiteDropServer.DROP_PORT);
            JSONArray arr = new JSONArray();
            synchronized (historyList) {
                for (JSONObject item : historyList) arr.put(item);
            }
            obj.put("history", arr);
            obj.put("uploadTasks", getUploadTasksJson());
        } catch (Exception ignored) {}
        return obj;
    }

    // ---- LiteDropServer.Listener ----
    @Override
    public void onPcStateChanged(boolean online, String pcIp, String pcName) {
        refreshNotifLine();
        if (online) {
            boolean hasFreshPending;
            synchronized (pendingQueue) {
                pruneExpiredPendingLocked();
                hasFreshPending = !pendingQueue.isEmpty();
            }
            if (hasFreshPending) {
                triggerFlushPending(false);
            }
        }
        UiCallback cb = uiCallback;
        if (cb != null) cb.onStateChanged();
    }

    @Override
    public void onReceivedFile(String kind, String name, long size, String locationLabel) {
        lastNotifNote = "刚收到：" + name;
        refreshNotifLine();
        addHistoryEntry("in", kind, name, size, null, "已存入" + locationLabel);
        emitToast("收到文件：" + name);
    }

    @Override
    public void onReceivedText(String text) {
        mainHandler.post(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("LiteDrop", text));
                }
            } catch (Exception ignored) {}
        });
        String preview = text.length() > 18 ? (text.substring(0, 18) + "...") : text;
        lastNotifNote = "刚收到文字：" + preview;
        refreshNotifLine();
        addHistoryEntry("in", "text", "来自电脑的文字", text.getBytes(StandardCharsets.UTF_8).length, text, "已自动复制到手机剪贴板");
        emitToast("收到文字并已复制到剪贴板");
    }
}
