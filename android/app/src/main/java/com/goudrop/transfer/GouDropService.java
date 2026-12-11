package com.goudrop.transfer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class GouDropService extends Service implements GouDropServer.Listener {

    public static final String ACTION_STOP = "com.goudrop.transfer.ACTION_STOP";
    private static final String CHANNEL_ID = "goudrop_bg_channel";
    private static final int NOTIF_ID = 53318;
    private static final String PREFS_HIST = "goudrop_history";

    public interface UiCallback {
        void onStateChanged();
        void onToast(String msg);
    }

    private static volatile GouDropService instance;
    private static volatile UiCallback uiCallback;

    private GouDropServer server;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<JSONObject> historyList = new ArrayList<>();
    private String lastNotifNote = "";

    public static GouDropService getInstance() {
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

        server = new GouDropServer(this, this);
        server.start();

        UiCallback cb = uiCallback;
        if (cb != null) cb.onStateChanged();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (instance == this) instance = null;
        if (server != null) server.stop();
        UiCallback cb = uiCallback;
        if (cb != null) cb.onStateChanged();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID,
                        "玽传后台接收服务",
                        NotificationManager.IMPORTANCE_LOW
                );
                ch.setDescription("保持后台可接收电脑发来的照片、文件和文字");
                ch.setShowBadge(false);
                ch.enableVibration(false);
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private void startAsForeground(String contentText) {
        Notification notif = buildNotification(contentText);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, notif);
        }
    }

    private void updateNotification(String contentText) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIF_ID, buildNotification(contentText));
            }
        } catch (Exception ignored) {}
    }

    private Notification buildNotification(String contentText) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Intent stopIntent = new Intent(this, GouDropService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(
                this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Notification.Builder b = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);

        b.setContentTitle("玽传后台接收中")
                .setContentText(contentText)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(null, "停止接收", stopPi).build());
        return b.build();
    }

    private void refreshNotifLine() {
        String base;
        if (server != null && server.isPcOnline()) {
            base = "已连电脑：" + server.getPcName() + "（" + server.getPcIp() + "）";
        } else {
            base = "等待电脑连接 · 后台随时接收";
        }
        String text = lastNotifNote.isEmpty() ? base : (lastNotifNote + " · " + base);
        updateNotification(text);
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

    public JSONObject buildStateJson() {
        JSONObject obj = new JSONObject();
        try {
            boolean online = isPcOnline();
            obj.put("pcOnline", online);
            obj.put("pcIp", online ? getPcIp() : "");
            obj.put("pcName", online ? getPcName() : "");
            obj.put("manualPcIp", getManualPcIp());
            obj.put("lastPcIp", getLastPcIp());
            obj.put("localIps", new JSONArray(GouDropServer.getLocalIps()));
            obj.put("dropPort", GouDropServer.DROP_PORT);
            JSONArray arr = new JSONArray();
            synchronized (historyList) {
                for (JSONObject item : historyList) arr.put(item);
            }
            obj.put("history", arr);
        } catch (Exception ignored) {}
        return obj;
    }

    // ---- GouDropServer.Listener ----
    @Override
    public void onPcStateChanged(boolean online, String pcIp, String pcName) {
        refreshNotifLine();
        UiCallback cb = uiCallback;
        if (cb != null) cb.onStateChanged();
    }

    @Override
    public void onReceivedFile(String kind, String name, long size, String locationLabel) {
        lastNotifNote = "刚收到：" + name;
        refreshNotifLine();
        addHistoryEntry("in", kind, name, size, null, "已存入" + locationLabel);
        UiCallback cb = uiCallback;
        if (cb != null) cb.onToast("收到文件：" + name);
    }

    @Override
    public void onReceivedText(String text) {
        mainHandler.post(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("GouDrop", text));
                }
            } catch (Exception ignored) {}
        });
        String preview = text.length() > 18 ? (text.substring(0, 18) + "...") : text;
        lastNotifNote = "刚收到文字：" + preview;
        refreshNotifLine();
        addHistoryEntry("in", "text", "来自电脑的文字", text.getBytes(StandardCharsets.UTF_8).length, text, "已自动复制到手机剪贴板");
        UiCallback cb = uiCallback;
        if (cb != null) cb.onToast("收到文字并已复制到剪贴板");
    }
}
