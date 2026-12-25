package com.litedrop.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.ForegroundServiceStartNotAllowedException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity implements LiteDropService.UiCallback {

    private static final String TAG = "MainActivity";
    private static final String PREFS_UI = "litedrop_ui_prefs";
    private static final String KEY_DARK_MODE = "dark_mode";

    private static final int REQ_PICK_MEDIA = 1001;
    private static final int REQ_PICK_FILES = 1002;
    private static final int REQ_NOTIF_PERM = 1003;

    private WebView webView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private int safeTopPx = 0;
    private int safeBottomPx = 0;
    private boolean webReady = false;
    private boolean isDarkMode = false;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SharedPreferences uiPrefs = getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE);
        isDarkMode = uiPrefs.getBoolean(KEY_DARK_MODE, false);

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
        webView.addJavascriptInterface(new LiteDropBridge(), "LiteDropBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                webReady = true;
                pushSafeInsets();
                pushState();
            }
        });
        webView.loadUrl("file:///android_asset/index.html");

        LiteDropService.setUiCallback(this);
        handleShareIntent(getIntent());
    }

    @Override
    protected void onResume() {
        super.onResume();
        applySystemBarsAppearance(isDarkMode);
        ensureBackgroundService();
        LiteDropService.setUiCallback(this);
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
        // Keep LiteDropService alive in background so large uploads never drop
        LiteDropService.setUiCallback(null);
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
        startServiceSafely(new Intent(this, LiteDropService.class));
    }

    private void startServiceSafely(Intent svcIntent) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (LiteDropService.getInstance() != null) {
                    startService(svcIntent);
                } else {
                    startForegroundService(svcIntent);
                }
            } else {
                startService(svcIntent);
            }
        } catch (Exception e) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    && e instanceof ForegroundServiceStartNotAllowedException) {
                Log.w(TAG, "ForegroundServiceStartNotAllowedException caught: " + e.getMessage());
            } else {
                Log.w(TAG, "startServiceSafely failed: " + e.getMessage(), e);
            }
            try {
                startService(svcIntent);
            } catch (Exception fallbackErr) {
                Log.w(TAG, "startService fallback failed: " + fallbackErr.getMessage());
            }
        }
    }

    private void setupEdgeToEdge() {
        Window window = getWindow();
        if (window == null) return;
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        applySystemBarsAppearance(isDarkMode);
    }

    private void applySystemBarsAppearance(boolean dark) {
        Window window = getWindow();
        if (window == null) return;
        View decor = window.getDecorView();
        decor.setBackgroundColor(dark ? Color.BLACK : 0xFFF2F2F7);

        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
        if (!dark) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
        }
        decor.setSystemUiVisibility(flags);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController ctrl = window.getInsetsController();
            if (ctrl != null) {
                int lightMask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(dark ? 0 : lightMask, lightMask);
            }
        }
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
            obj.put("localIps", new JSONArray(LiteDropServer.getLocalIps()));
            obj.put("dropPort", LiteDropServer.DROP_PORT);
            obj.put("history", new JSONArray());
            obj.put("uploadTasks", new JSONArray());
        } catch (Exception ignored) {}
        return obj;
    }

    private JSONObject getActiveStateJson() {
        LiteDropService svc = LiteDropService.getInstance();
        return svc != null ? svc.buildStateJson() : buildFallbackStateJson();
    }

    private void pushState() {
        if (!webReady || webView == null) return;
        String payload = getActiveStateJson().toString();
        mainHandler.post(() -> webView.evaluateJavascript("window.__onState && window.__onState(" + payload + ");", null));
    }

    private void pushUploadProgress(JSONObject progressObj) {
        if (!webReady || webView == null || progressObj == null) return;
        String json = progressObj.toString();
        mainHandler.post(() -> webView.evaluateJavascript("window.__onUploadProgress && window.__onUploadProgress(" + json + ");", null));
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
                ArrayList<Uri> list = new ArrayList<>();
                list.add(stream);
                dispatchUrisToService(list);
            } else if (sharedText != null && !sharedText.trim().isEmpty()) {
                dispatchTextToService(sharedText, true);
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (uris != null && !uris.isEmpty()) {
                ArrayList<Uri> cleaned = new ArrayList<>();
                for (Uri u : uris) {
                    if (u != null) cleaned.add(u);
                }
                if (!cleaned.isEmpty()) {
                    dispatchUrisToService(cleaned);
                }
            }
        }
    }

    private void dispatchUrisToService(ArrayList<Uri> uris) {
        if (uris == null || uris.isEmpty()) return;
        for (Uri u : uris) {
            try {
                getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {}
        }

        Intent svcIntent = new Intent(this, LiteDropService.class);
        svcIntent.setAction(LiteDropService.ACTION_ENQUEUE_URIS);
        svcIntent.putParcelableArrayListExtra(LiteDropService.EXTRA_URIS, uris);
        svcIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

        ClipData clip = ClipData.newRawUri("litedrop_upload", uris.get(0));
        for (int i = 1; i < uris.size(); i++) {
            clip.addItem(new ClipData.Item(uris.get(i)));
        }
        svcIntent.setClipData(clip);
        startServiceSafely(svcIntent);
    }

    private void dispatchTextToService(String text, boolean fromShare) {
        if (text == null || text.trim().isEmpty()) return;
        LiteDropService svc = LiteDropService.getInstance();
        if (svc != null) {
            if (fromShare) {
                svc.enqueueSharedText(text);
            } else {
                svc.sendTextAsync(text);
            }
            return;
        }
        Intent svcIntent = new Intent(this, LiteDropService.class);
        svcIntent.setAction(LiteDropService.ACTION_ENQUEUE_TEXT);
        svcIntent.putExtra(LiteDropService.EXTRA_TEXT, text);
        svcIntent.putExtra(LiteDropService.EXTRA_FROM_SHARE, fromShare);
        startServiceSafely(svcIntent);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == REQ_PICK_MEDIA || requestCode == REQ_PICK_FILES) {
            ArrayList<Uri> picked = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri u = clip.getItemAt(i).getUri();
                    if (u != null) picked.add(u);
                }
            } else if (data.getData() != null) {
                picked.add(data.getData());
            }
            if (!picked.isEmpty()) {
                dispatchUrisToService(picked);
            }
        }
    }

    // ---- LiteDropService.UiCallback ----
    @Override
    public void onStateChanged() {
        pushState();
    }

    @Override
    public void onToast(String msg) {
        pushToast(msg);
    }

    @Override
    public void onUploadProgress(JSONObject progress) {
        pushUploadProgress(progress);
    }

    public class LiteDropBridge {
        @JavascriptInterface
        public String getState() {
            return getActiveStateJson().toString();
        }

        @JavascriptInterface
        public void setDarkMode(boolean dark) {
            isDarkMode = dark;
            getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_DARK_MODE, dark)
                    .apply();
            mainHandler.post(() -> applySystemBarsAppearance(dark));
        }

        @JavascriptInterface
        public void scanNow() {
            LiteDropService svc = LiteDropService.getInstance();
            if (svc != null) svc.scanNow();
            pushToast("正在搜索电脑...");
        }

        @JavascriptInterface
        public boolean setManualPcIp(String ip) {
            LiteDropService svc = LiteDropService.getInstance();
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
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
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
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                startActivityForResult(i, REQ_PICK_FILES);
            });
        }

        @JavascriptInterface
        public boolean cancelUpload(String taskId) {
            LiteDropService svc = LiteDropService.getInstance();
            return svc != null && svc.cancelUpload(taskId);
        }

        @JavascriptInterface
        public void clearCompletedUploads() {
            LiteDropService svc = LiteDropService.getInstance();
            if (svc != null) svc.clearCompletedUploads();
        }

        @JavascriptInterface
        public void sendText(String text) {
            dispatchTextToService(text, false);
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
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("LiteDrop", text));
                    pushToast("已复制");
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void clearHistory() {
            LiteDropService svc = LiteDropService.getInstance();
            if (svc != null) svc.clearHistory();
        }
    }
}
