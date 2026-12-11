package com.goudrop.transfer;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements GouDropService.UiCallback {

    private static final int REQ_PICK_MEDIA = 1001;
    private static final int REQ_PICK_FILES = 1002;
    private static final int REQ_NOTIF_PERM = 1003;

    private WebView webView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService sendPool = Executors.newSingleThreadExecutor();
    private final List<Uri> pendingUris = new ArrayList<>();
    private String pendingText = null;
    private int safeTopPx = 0;
    private int safeBottomPx = 0;
    private boolean webReady = false;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setupEdgeToEdge();
        requestNotifPermissionIfNeeded();
        ensureBackgroundService();

        webView = new WebView(this);
        setContentView(webView);

        webView.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets sys = insets.getInsets(WindowInsets.Type.systemBars());
                safeTopPx = sys.top;
                safeBottomPx = sys.bottom;
            } else {
                safeTopPx = insets.getSystemWindowInsetTop();
                safeBottomPx = insets.getSystemWindowInsetBottom();
            }
            pushSafeInsets();
            return insets;
        });

        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        webView.setBackgroundColor(Color.TRANSPARENT);
        webView.addJavascriptInterface(new GouDropBridge(), "GouDropBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                webReady = true;
                pushSafeInsets();
                pushState();
            }
        });
        webView.loadUrl("file:///android_asset/index.html");

        GouDropService.setUiCallback(this);
        handleShareIntent(getIntent());
    }

    @Override
    protected void onResume() {
        super.onResume();
        ensureBackgroundService();
        GouDropService.setUiCallback(this);
        pushState();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        ensureBackgroundService();
        handleShareIntent(intent);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // Keep GouDropService alive in background; only detach UI callback
        GouDropService.setUiCallback(null);
        sendPool.shutdownNow();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        setupEdgeToEdge();
    }

    private void requestNotifPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF_PERM);
            }
        }
    }

    private void ensureBackgroundService() {
        Intent svcIntent = new Intent(this, GouDropService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svcIntent);
        } else {
            startService(svcIntent);
        }
    }

    private void setupEdgeToEdge() {
        Window window = getWindow();
        if (window == null) return;
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        window.getDecorView().setSystemUiVisibility(flags);
    }

    private void pushSafeInsets() {
        if (!webReady || webView == null) return;
        float density = getResources().getDisplayMetrics().density;
        int topDp = Math.round(safeTopPx / Math.max(1f, density));
        int botDp = Math.round(safeBottomPx / Math.max(1f, density));
        String js = "window.__setSafeInsets && window.__setSafeInsets(" + topDp + "," + botDp + ");";
        mainHandler.post(() -> webView.evaluateJavascript(js, null));
    }

    private JSONObject buildFallbackStateJson() {
        JSONObject obj = new JSONObject();
        try {
            obj.put("pcOnline", false);
            obj.put("pcIp", "");
            obj.put("pcName", "");
            obj.put("manualPcIp", "");
            obj.put("lastPcIp", "");
            obj.put("localIps", new JSONArray(GouDropServer.getLocalIps()));
            obj.put("dropPort", GouDropServer.DROP_PORT);
            obj.put("history", new JSONArray());
        } catch (Exception ignored) {}
        return obj;
    }

    private JSONObject getActiveStateJson() {
        GouDropService svc = GouDropService.getInstance();
        return svc != null ? svc.buildStateJson() : buildFallbackStateJson();
    }

    private void pushState() {
        if (!webReady || webView == null) return;
        String payload = getActiveStateJson().toString();
        mainHandler.post(() -> webView.evaluateJavascript("window.__onState && window.__onState(" + payload + ");", null));
    }

    private void pushUploadProgress(String taskId, String name, long size, int pct, String status, String message) {
        if (!webReady || webView == null) return;
        try {
            JSONObject obj = new JSONObject();
            obj.put("id", taskId);
            obj.put("name", name);
            obj.put("size", size);
            obj.put("pct", pct);
            obj.put("status", status);
            obj.put("message", message);
            String json = obj.toString();
            mainHandler.post(() -> webView.evaluateJavascript("window.__onUploadProgress && window.__onUploadProgress(" + json + ");", null));
        } catch (Exception ignored) {}
    }

    private void pushToast(String msg) {
        if (!webReady || webView == null) return;
        String q = JSONObject.quote(msg);
        mainHandler.post(() -> webView.evaluateJavascript("window.__onToast && window.__onToast(" + q + ");", null));
    }

    private void handleShareIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            String sharedText = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (stream != null) {
                enqueueUri(stream);
            } else if (sharedText != null && !sharedText.trim().isEmpty()) {
                synchronized (pendingUris) {
                    pendingText = sharedText;
                }
                flushPendingShares();
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (uris != null) {
                for (Uri u : uris) {
                    if (u != null) enqueueUri(u);
                }
            }
        }
    }

    private void enqueueUri(Uri uri) {
        synchronized (pendingUris) {
            pendingUris.add(uri);
        }
        flushPendingShares();
    }

    private void flushPendingShares() {
        sendPool.execute(() -> {
            long deadline = System.currentTimeMillis() + 6000L;
            while (System.currentTimeMillis() < deadline) {
                GouDropService svc = GouDropService.getInstance();
                if (svc != null && svc.isPcOnline()) break;
                if (svc != null) svc.scanNow();
                try { Thread.sleep(500); } catch (InterruptedException e) { break; }
            }

            GouDropService svc = GouDropService.getInstance();
            if (svc == null || !svc.isPcOnline()) {
                pushToast("电脑未在线，请在电脑上打开「玽传」或填写电脑 IP 后自动发送");
                return;
            }

            String textToSend;
            List<Uri> urisToSend;
            synchronized (pendingUris) {
                textToSend = pendingText;
                pendingText = null;
                urisToSend = new ArrayList<>(pendingUris);
                pendingUris.clear();
            }

            if (textToSend != null) {
                sendTextInternal(textToSend);
            }
            for (Uri u : urisToSend) {
                uploadUriToPc(u);
            }
        });
    }

    private void uploadUriToPc(Uri uri) {
        String taskId = UUID.randomUUID().toString();
        String fileName = "file_" + System.currentTimeMillis();
        long fileSize = -1L;

        ContentResolver resolver = getContentResolver();
        try (Cursor c = resolver.query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (nameIdx >= 0) {
                    String n = c.getString(nameIdx);
                    if (n != null && !n.trim().isEmpty()) fileName = n.trim();
                }
                int sizeIdx = c.getColumnIndex(OpenableColumns.SIZE);
                if (sizeIdx >= 0 && !c.isNull(sizeIdx)) {
                    fileSize = c.getLong(sizeIdx);
                }
            }
        } catch (Exception ignored) {}

        GouDropService svc = GouDropService.getInstance();
        if (svc == null || !svc.isPcOnline()) {
            pushUploadProgress(taskId, fileName, fileSize, 0, "err", "电脑未在线");
            return;
        }

        pushUploadProgress(taskId, fileName, fileSize, 0, "sending", "正在发送给电脑...");
        HttpURLConnection conn = null;
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) throw new IllegalStateException("无法读取该文件");
            String pcIp = svc.getPcIp();
            URL url = new URL("http://" + pcIp + ":" + GouDropServer.DROP_PORT + "/goudrop/upload");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(180000);
            conn.setRequestProperty("X-GouDrop-Token", GouDropServer.TOKEN);
            conn.setRequestProperty("X-File-Name", URLEncoder.encode(fileName, "UTF-8").replace("+", "%20"));
            if (fileSize >= 0) {
                conn.setFixedLengthStreamingMode(fileSize);
            } else {
                conn.setChunkedStreamingMode(65536);
            }

            byte[] buf = new byte[65536];
            long sent = 0L;
            long lastNotify = 0L;
            try (OutputStream out = conn.getOutputStream()) {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    out.write(buf, 0, n);
                    sent += n;
                    long now = System.currentTimeMillis();
                    if (now - lastNotify > 120) {
                        lastNotify = now;
                        int pct = fileSize > 0 ? (int) Math.min(99L, (sent * 100L) / fileSize) : 50;
                        pushUploadProgress(taskId, fileName, fileSize > 0 ? fileSize : sent, pct, "sending", "正在传输...");
                    }
                }
                out.flush();
            }

            int code = conn.getResponseCode();
            if (code == 200) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                try (InputStream respIn = conn.getInputStream()) {
                    int n;
                    while ((n = respIn.read(buf)) >= 0) baos.write(buf, 0, n);
                }
                JSONObject resp = new JSONObject(baos.toString("UTF-8"));
                String loc = resp.optString("locationLabel", "电脑");
                long finalSize = fileSize > 0 ? fileSize : sent;
                pushUploadProgress(taskId, fileName, finalSize, 100, "ok", "已存至电脑「" + loc + "」");
                svc.addHistoryEntry("out", inferKind(fileName), fileName, finalSize, null, "已存入电脑「" + loc + "」");
            } else {
                pushUploadProgress(taskId, fileName, fileSize, 0, "err", "发送失败 HTTP " + code);
            }
        } catch (Exception e) {
            pushUploadProgress(taskId, fileName, fileSize, 0, "err", "失败：" + e.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private String inferKind(String name) {
        String low = name.toLowerCase();
        if (low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".png") || low.endsWith(".webp")
                || low.endsWith(".gif") || low.endsWith(".heic") || low.endsWith(".bmp") || low.endsWith(".dng")) {
            return "image";
        }
        if (low.endsWith(".mp4") || low.endsWith(".mov") || low.endsWith(".mkv") || low.endsWith(".avi") || low.endsWith(".webm")) {
            return "video";
        }
        return "file";
    }

    private void sendTextInternal(String text) {
        if (text == null || text.trim().isEmpty()) {
            pushToast("内容不能为空");
            return;
        }
        GouDropService svc = GouDropService.getInstance();
        if (svc == null || !svc.isPcOnline()) {
            pushToast("电脑未在线，请先确认电脑「玽传」已开启");
            return;
        }
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://" + svc.getPcIp() + ":" + GouDropServer.DROP_PORT + "/goudrop/text");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("X-GouDrop-Token", GouDropServer.TOKEN);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");

            JSONObject body = new JSONObject();
            body.put("text", text);
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
            if (conn.getResponseCode() == 200) {
                svc.addHistoryEntry("out", "text", "发往电脑的文字", bytes.length, text, "已复制到电脑剪贴板");
                pushToast("已发到电脑剪贴板");
            } else {
                pushToast("发送失败 HTTP " + conn.getResponseCode());
            }
        } catch (Exception e) {
            pushToast("发送失败：" + e.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == REQ_PICK_MEDIA || requestCode == REQ_PICK_FILES) {
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri u = clip.getItemAt(i).getUri();
                    if (u != null) enqueueUri(u);
                }
            } else if (data.getData() != null) {
                enqueueUri(data.getData());
            }
        }
    }

    // ---- GouDropService.UiCallback ----
    @Override
    public void onStateChanged() {
        pushState();
        GouDropService svc = GouDropService.getInstance();
        if (svc != null && svc.isPcOnline()) {
            synchronized (pendingUris) {
                if (!pendingUris.isEmpty() || pendingText != null) {
                    flushPendingShares();
                }
            }
        }
    }

    @Override
    public void onToast(String msg) {
        pushToast(msg);
    }

    public class GouDropBridge {
        @JavascriptInterface
        public String getState() {
            return getActiveStateJson().toString();
        }

        @JavascriptInterface
        public void scanNow() {
            GouDropService svc = GouDropService.getInstance();
            if (svc != null) svc.scanNow();
            pushToast("正在搜索电脑...");
        }

        @JavascriptInterface
        public boolean setManualPcIp(String ip) {
            GouDropService svc = GouDropService.getInstance();
            boolean ok = svc != null && svc.setManualPcIp(ip);
            pushState();
            return ok;
        }

        @JavascriptInterface
        public void pickMedia() {
            mainHandler.post(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("image/*");
                i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                startActivityForResult(i, REQ_PICK_MEDIA);
            });
        }

        @JavascriptInterface
        public void pickFiles() {
            mainHandler.post(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                startActivityForResult(i, REQ_PICK_FILES);
            });
        }

        @JavascriptInterface
        public void sendText(String text) {
            sendPool.execute(() -> sendTextInternal(text));
        }

        @JavascriptInterface
        public String getClipboard() {
            final String[] holder = {""};
            final Object lock = new Object();
            mainHandler.post(() -> {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                        CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(MainActivity.this);
                        if (cs != null) holder[0] = cs.toString();
                    }
                } catch (Exception ignored) {}
                synchronized (lock) { lock.notifyAll(); }
            });
            synchronized (lock) {
                try { lock.wait(800); } catch (InterruptedException ignored) {}
            }
            return holder[0];
        }

        @JavascriptInterface
        public void copyText(String text) {
            mainHandler.post(() -> {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("GouDrop", text));
                    pushToast("已复制");
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void clearHistory() {
            GouDropService svc = GouDropService.getInstance();
            if (svc != null) svc.clearHistory();
        }
    }
}
