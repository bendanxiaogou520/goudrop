package com.litedrop.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;
import android.webkit.MimeTypeMap;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class LiteDropServer {

    private static final String TAG = "LiteDropServer";
    public static final int DROP_PORT = 53318;
    // Default LAN shared token. Change together with PC LITEDROP_TOKEN on untrusted networks.
    public static final String TOKEN = "litedrop-lan-v1";
    // Optional cross-subnet cloud beacon raw JSON URL (leave empty for pure LAN mode).
    // Example: "https://gist.githubusercontent.com/<user>/<gist-id>/raw/litedrop-pc-beacon.json"
    private static final String BEACON_RAW_URL = "";
    private static final String PREFS_NAME = "litedrop_prefs";
    private static final String KEY_LAST_PC_IP = "last_pc_ip";
    private static final String KEY_LAST_PC_IPS = "last_pc_ips";
    private static final String KEY_MANUAL_PC_IP = "manual_pc_ip";
    private static final int MAX_TEXT_BODY_BYTES = 2 * 1024 * 1024;

    private static final Set<String> IMAGE_EXTS = new HashSet<>(Arrays.asList(
            ".jpg", ".jpeg", ".png", ".webp", ".gif", ".heic", ".heif", ".bmp", ".dng", ".raw"
    ));
    private static final Set<String> VIDEO_EXTS = new HashSet<>(Arrays.asList(
            ".mp4", ".mov", ".mkv", ".avi", ".webm", ".3gp", ".m4v", ".ts"
    ));

    private static final Map<String, String> EXTRA_MIME_MAP = new HashMap<>();
    static {
        EXTRA_MIME_MAP.put(".jpg", "image/jpeg");
        EXTRA_MIME_MAP.put(".jpeg", "image/jpeg");
        EXTRA_MIME_MAP.put(".png", "image/png");
        EXTRA_MIME_MAP.put(".webp", "image/webp");
        EXTRA_MIME_MAP.put(".gif", "image/gif");
        EXTRA_MIME_MAP.put(".heic", "image/heic");
        EXTRA_MIME_MAP.put(".heif", "image/heif");
        EXTRA_MIME_MAP.put(".bmp", "image/bmp");
        EXTRA_MIME_MAP.put(".dng", "image/x-adobe-dng");
        EXTRA_MIME_MAP.put(".raw", "image/x-raw");
        EXTRA_MIME_MAP.put(".mp4", "video/mp4");
        EXTRA_MIME_MAP.put(".m4v", "video/x-m4v");
        EXTRA_MIME_MAP.put(".mov", "video/quicktime");
        EXTRA_MIME_MAP.put(".mkv", "video/x-matroska");
        EXTRA_MIME_MAP.put(".avi", "video/x-msvideo");
        EXTRA_MIME_MAP.put(".webm", "video/webm");
        EXTRA_MIME_MAP.put(".3gp", "video/3gpp");
        EXTRA_MIME_MAP.put(".ts", "video/mp2t");
        EXTRA_MIME_MAP.put(".pdf", "application/pdf");
        EXTRA_MIME_MAP.put(".zip", "application/zip");
        EXTRA_MIME_MAP.put(".7z", "application/x-7z-compressed");
        EXTRA_MIME_MAP.put(".rar", "application/vnd.rar");
        EXTRA_MIME_MAP.put(".apk", "application/vnd.android.package-archive");
        EXTRA_MIME_MAP.put(".txt", "text/plain");
        EXTRA_MIME_MAP.put(".md", "text/markdown");
        EXTRA_MIME_MAP.put(".json", "application/json");
        EXTRA_MIME_MAP.put(".mp3", "audio/mpeg");
        EXTRA_MIME_MAP.put(".wav", "audio/wav");
        EXTRA_MIME_MAP.put(".flac", "audio/flac");
        EXTRA_MIME_MAP.put(".m4a", "audio/mp4");
    }

    public interface Listener {
        void onPcStateChanged(boolean online, String pcIp, String pcName);
        void onReceivedFile(String kind, String name, long size, String locationLabel);
        void onReceivedText(String text);
    }

    private final Context context;
    private final Listener listener;
    private final SharedPreferences prefs;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final Object pcStateLock = new Object();

    private volatile boolean running = false;
    private volatile ServerSocket serverSocket;
    private volatile DatagramSocket udpSocket;
    private WifiManager.MulticastLock multicastLock;

    private volatile String pcIp = "";
    private volatile String pcName = "";
    private volatile long pcLastSeen = 0L;
    private volatile boolean reportedOnline = false;
    private volatile String reportedPcIp = "";
    private volatile long lastCloudBeaconAt = 0L;
    private volatile long lastAnnounceAt = 0L;
    private volatile String lastLocalIpsKey = "";

    public LiteDropServer(Context ctx, Listener listener) {
        this.context = ctx.getApplicationContext();
        this.listener = listener;
        this.prefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public void start() {
        if (running) return;
        running = true;
        acquireMulticastLock();
        pool.execute(this::runHttpServer);
        pool.execute(this::runUdpDiscovery);
        pool.execute(this::runUdpBeaconLoop);
        pool.execute(this::runProbeLoop);
    }

    public void stop() {
        running = false;
        ServerSocket ss = serverSocket;
        serverSocket = null;
        try { if (ss != null) ss.close(); } catch (Exception ignored) {}
        DatagramSocket ds = udpSocket;
        udpSocket = null;
        try { if (ds != null) ds.close(); } catch (Exception ignored) {}
        try {
            if (multicastLock != null && multicastLock.isHeld()) multicastLock.release();
        } catch (Exception ignored) {}
        pool.shutdownNow();
    }

    private void acquireMulticastLock() {
        try {
            WifiManager wm = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                multicastLock = wm.createMulticastLock("litedrop_udp");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
        } catch (Exception ignored) {}
    }

    public boolean isPcOnline() {
        return !pcIp.isEmpty() && (System.currentTimeMillis() - pcLastSeen) < 16000L;
    }

    public String getPcIp() {
        return pcIp;
    }

    public String getPcName() {
        return pcName;
    }

    public String getManualPcIp() {
        return prefs.getString(KEY_MANUAL_PC_IP, "");
    }

    public String getLastPcIp() {
        return prefs.getString(KEY_LAST_PC_IP, "");
    }

    private List<String> getSavedPcIps() {
        List<String> list = new ArrayList<>();
        try {
            String raw = prefs.getString(KEY_LAST_PC_IPS, "[]");
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                String ip = arr.optString(i, "");
                if (!ip.isEmpty() && !list.contains(ip)) list.add(ip);
            }
        } catch (Exception ignored) {}
        String single = getLastPcIp();
        if (!single.isEmpty() && !list.contains(single)) list.add(single);
        return list;
    }

    private void savePcIpHistory(String ip) {
        if (ip == null || ip.isEmpty()) return;
        List<String> prev = getSavedPcIps();
        List<String> merged = new ArrayList<>();
        merged.add(ip);
        for (String old : prev) {
            if (!old.equals(ip) && merged.size() < 10) {
                merged.add(old);
            }
        }
        prefs.edit()
                .putString(KEY_LAST_PC_IP, ip)
                .putString(KEY_LAST_PC_IPS, new JSONArray(merged).toString())
                .apply();
    }

    public boolean setManualPcIp(String rawIp) {
        String clean = rawIp == null ? "" : rawIp.trim().replaceFirst("^https?://", "").split(":")[0];
        if (!clean.isEmpty() && !clean.matches("^(\\d{1,3}\\.){3}\\d{1,3}$")) {
            return false;
        }
        prefs.edit().putString(KEY_MANUAL_PC_IP, clean).apply();
        if (!clean.isEmpty()) {
            pool.execute(() -> probeSingleIp(clean));
        }
        return true;
    }

    public void scanNow() {
        pool.execute(() -> {
            sendUdpBeacon();
            if (!probeCandidates()) {
                fetchCloudBeaconAndProbe(true);
            }
        });
    }

    private void markPcSeen(String ip, String name) {
        if (ip == null || ip.isEmpty() || "127.0.0.1".equals(ip)) return;
        boolean shouldNotify = false;
        String notifyIp;
        String notifyName;
        synchronized (pcStateLock) {
            pcIp = ip;
            if (name != null && !name.isEmpty()) {
                pcName = name;
            } else if (pcName.isEmpty()) {
                pcName = "我的电脑";
            }
            pcLastSeen = System.currentTimeMillis();
            if (!reportedOnline || !ip.equals(reportedPcIp)) {
                reportedOnline = true;
                reportedPcIp = ip;
                shouldNotify = true;
            }
            notifyIp = pcIp;
            notifyName = pcName;
        }
        savePcIpHistory(ip);
        if (shouldNotify) {
            listener.onPcStateChanged(true, notifyIp, notifyName);
            pool.execute(() -> announceToPc(ip));
        }
    }

    private void runHttpServer() {
        while (running) {
            ServerSocket ss = null;
            try {
                ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(DROP_PORT));
                serverSocket = ss;
                Log.i(TAG, "HTTP server bound on port " + DROP_PORT);
                while (running && !ss.isClosed()) {
                    Socket client = ss.accept();
                    pool.execute(() -> handleHttpClient(client));
                }
            } catch (Exception e) {
                if (running) {
                    Log.e(TAG, "HTTP server bind/accept failed on port " + DROP_PORT + ", retrying in 2s", e);
                }
            } finally {
                if (ss != null) {
                    try { ss.close(); } catch (Exception ignored) {}
                }
                if (serverSocket == ss) {
                    serverSocket = null;
                }
            }
            if (running) {
                try { Thread.sleep(2000); } catch (InterruptedException ie) { break; }
            }
        }
    }

    private void handleHttpClient(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(180000);
            BufferedInputStream in = new BufferedInputStream(s.getInputStream(), 65536);
            OutputStream out = s.getOutputStream();

            String headerBlock = readHeadersRaw(in);
            if (headerBlock == null || headerBlock.isEmpty()) return;

            String[] lines = headerBlock.split("\r\n");
            if (lines.length == 0) return;
            String[] reqParts = lines[0].split(" ");
            if (reqParts.length < 2) return;
            String method = reqParts[0].toUpperCase(Locale.ROOT);
            String path = reqParts[1];
            int qIdx = path.indexOf('?');
            if (qIdx >= 0) path = path.substring(0, qIdx);

            Map<String, String> headers = new HashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon > 0) {
                    String k = lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String v = lines[i].substring(colon + 1).trim();
                    headers.put(k, v);
                }
            }

            String remoteIp = s.getInetAddress() != null ? s.getInetAddress().getHostAddress() : "";

            if ("GET".equals(method) && "/litedrop/ping".equals(path)) {
                if (remoteIp != null && !remoteIp.isEmpty() && !"127.0.0.1".equals(remoteIp)) {
                    pool.execute(() -> probeSingleIp(remoteIp));
                }
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                resp.put("app", "litedrop");
                resp.put("role", "phone");
                resp.put("name", Build.MODEL);
                resp.put("port", DROP_PORT);
                writeJsonResponse(out, 200, resp.toString());
                return;
            }

            String token = headers.get("x-litedrop-token");
            if (!TOKEN.equals(token)) {
                writeJsonResponse(out, 403, "{\"ok\":false,\"error\":\"Forbidden\"}");
                return;
            }

            if (remoteIp != null && !remoteIp.isEmpty() && !"127.0.0.1".equals(remoteIp)) {
                markPcSeen(remoteIp, pcName);
            }

            String te = headers.get("transfer-encoding");
            boolean isChunked = te != null && te.toLowerCase(Locale.ROOT).contains("chunked");
            long contentLength = -1L;
            if (!isChunked && headers.containsKey("content-length")) {
                try {
                    contentLength = Long.parseLong(headers.get("content-length"));
                } catch (Exception ignored) {}
            }

            if ("POST".equals(method) && "/litedrop/upload".equals(path)) {
                String rawName = headers.get("x-file-name");
                String fileName = "file_" + System.currentTimeMillis();
                if (rawName != null && !rawName.isEmpty()) {
                    try {
                        fileName = URLDecoder.decode(rawName, "UTF-8");
                    } catch (Exception e) {
                        fileName = rawName;
                    }
                }
                fileName = sanitizeFileName(fileName);
                SaveResult res = saveIncomingFile(in, contentLength, isChunked, fileName);
                if (res.ok) {
                    JSONObject resp = new JSONObject();
                    resp.put("ok", true);
                    resp.put("name", res.name);
                    resp.put("size", res.size);
                    resp.put("locationLabel", res.locationLabel);
                    writeJsonResponse(out, 200, resp.toString());
                    listener.onReceivedFile(res.kind, res.name, res.size, res.locationLabel);
                } else {
                    try {
                        writeJsonResponse(out, 500, "{\"ok\":false,\"error\":\"Save failed\"}");
                    } catch (Exception ignored) {}
                }
                return;
            }

            if ("POST".equals(method) && "/litedrop/text".equals(path)) {
                byte[] buf;
                if (isChunked) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    try {
                        copyChunkedStream(in, baos, MAX_TEXT_BODY_BYTES);
                    } catch (IOException e) {
                        writeJsonResponse(out, 400, "{\"ok\":false,\"error\":\"Invalid chunked body\"}");
                        return;
                    }
                    buf = baos.toByteArray();
                } else {
                    if (contentLength <= 0 || contentLength > MAX_TEXT_BODY_BYTES) {
                        writeJsonResponse(out, 400, "{\"ok\":false,\"error\":\"Invalid length\"}");
                        return;
                    }
                    buf = readExactBytes(in, (int) contentLength);
                }
                if (buf.length == 0) {
                    writeJsonResponse(out, 400, "{\"ok\":false,\"error\":\"Empty body\"}");
                    return;
                }
                JSONObject body = new JSONObject(new String(buf, StandardCharsets.UTF_8));
                String text = body.optString("text", "");
                if (text.trim().isEmpty()) {
                    writeJsonResponse(out, 400, "{\"ok\":false,\"error\":\"Empty text\"}");
                    return;
                }
                listener.onReceivedText(text);
                writeJsonResponse(out, 200, "{\"ok\":true}");
                return;
            }

            writeJsonResponse(out, 404, "{\"ok\":false,\"error\":\"Not Found\"}");
        } catch (Exception e) {
            Log.d(TAG, "HTTP client closed/error: " + e.getMessage());
        }
    }

    private String readHeadersRaw(InputStream in) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int state = 0; // match \r\n\r\n
        while (baos.size() < 16384) {
            int b = in.read();
            if (b < 0) return null;
            baos.write(b);
            if (state == 0 && b == '\r') state = 1;
            else if (state == 1 && b == '\n') state = 2;
            else if (state == 2 && b == '\r') state = 3;
            else if (state == 3 && b == '\n') break;
            else state = (b == '\r') ? 1 : 0;
        }
        return baos.toString("UTF-8");
    }

    private String readAsciiLine(InputStream in, int maxLen) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int prev = -1;
        while (baos.size() < maxLen) {
            int b = in.read();
            if (b < 0) {
                if (baos.size() == 0) return null;
                throw new EOFException("Unexpected EOF while reading line");
            }
            if (b == '\n') {
                byte[] arr = baos.toByteArray();
                int len = arr.length;
                if (len > 0 && prev == '\r') len--;
                return new String(arr, 0, len, StandardCharsets.US_ASCII);
            }
            baos.write(b);
            prev = b;
        }
        throw new IOException("Chunk header line too long");
    }

    private byte[] readExactBytes(InputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) throw new EOFException("Unexpected EOF while reading exact bytes");
            off += n;
        }
        return buf;
    }

    private long copyChunkedStream(InputStream in, OutputStream out, long maxBytes) throws IOException {
        byte[] buf = new byte[65536];
        long total = 0L;
        while (true) {
            String sizeLine = readAsciiLine(in, 4096);
            if (sizeLine == null) {
                throw new EOFException("Unexpected EOF before chunk size");
            }
            int semi = sizeLine.indexOf(';');
            String hexPart = (semi >= 0 ? sizeLine.substring(0, semi) : sizeLine).trim();
            if (hexPart.isEmpty()) {
                throw new IOException("Empty chunk size");
            }
            long chunkSize;
            try {
                chunkSize = Long.parseLong(hexPart, 16);
            } catch (NumberFormatException nfe) {
                throw new IOException("Invalid chunk size: " + hexPart, nfe);
            }
            if (chunkSize < 0) {
                throw new IOException("Negative chunk size");
            }
            if (chunkSize == 0L) {
                while (true) {
                    String trailer = readAsciiLine(in, 4096);
                    if (trailer == null || trailer.isEmpty()) break;
                }
                return total;
            }
            long remaining = chunkSize;
            while (remaining > 0) {
                int toRead = (int) Math.min(buf.length, remaining);
                int n = in.read(buf, 0, toRead);
                if (n < 0) {
                    throw new EOFException("Unexpected EOF inside chunk data");
                }
                if (maxBytes > 0 && total + n > maxBytes) {
                    throw new IOException("Chunked payload exceeds maxBytes=" + maxBytes);
                }
                out.write(buf, 0, n);
                remaining -= n;
                total += n;
            }
            int c1 = in.read();
            if (c1 == '\r') {
                int c2 = in.read();
                if (c2 != '\n') throw new IOException("Malformed chunk CRLF");
            } else if (c1 != '\n') {
                throw new IOException("Missing chunk delimiter");
            }
        }
    }

    private void writeJsonResponse(OutputStream out, int code, String json) throws Exception {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        String statusText = code == 200 ? "OK" : (code == 403 ? "Forbidden" : "Error");
        String head = "HTTP/1.1 " + code + " " + statusText + "\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: " + body.length + "\r\n" +
                "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private static class SaveResult {
        boolean ok;
        String kind;
        String name;
        long size;
        String locationLabel;
    }

    private String inferMimeType(String ext, boolean isImg, boolean isVid) {
        if (ext != null && !ext.isEmpty()) {
            String mapped = EXTRA_MIME_MAP.get(ext);
            if (mapped != null) return mapped;
            String noDot = ext.startsWith(".") ? ext.substring(1) : ext;
            if (!noDot.isEmpty()) {
                String sysMime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(noDot);
                if (sysMime != null && !sysMime.isEmpty()) return sysMime;
            }
        }
        if (isImg) return "image/*";
        if (isVid) return "video/*";
        return "application/octet-stream";
    }

    private SaveResult saveIncomingFile(InputStream in, long contentLength, boolean isChunked, String fileName) {
        SaveResult res = new SaveResult();
        res.name = fileName;
        String ext = "";
        int dot = fileName.lastIndexOf('.');
        if (dot >= 0) ext = fileName.substring(dot).toLowerCase(Locale.ROOT);
        boolean isImg = IMAGE_EXTS.contains(ext);
        boolean isVid = VIDEO_EXTS.contains(ext);
        res.kind = isImg ? "image" : (isVid ? "video" : "file");
        String mimeType = inferMimeType(ext, isImg, isVid);

        ContentResolver resolver = context.getContentResolver();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Uri collection;
            String relPath;
            if (isImg) {
                collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                relPath = Environment.DIRECTORY_PICTURES + "/轻传";
                res.locationLabel = "手机相册 / 轻传";
            } else if (isVid) {
                collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                relPath = Environment.DIRECTORY_MOVIES + "/轻传";
                res.locationLabel = "手机相册 / 轻传";
            } else {
                collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                relPath = Environment.DIRECTORY_DOWNLOADS + "/轻传";
                res.locationLabel = "手机下载 / 轻传";
            }

            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, relPath);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);

            Uri itemUri = resolver.insert(collection, values);
            if (itemUri == null) {
                Log.e(TAG, "MediaStore insert returned null for " + fileName + " mime=" + mimeType);
                res.ok = false;
                return res;
            }

            boolean completed = false;
            try {
                long total;
                try (OutputStream out = resolver.openOutputStream(itemUri)) {
                    if (out == null) throw new IllegalStateException("openOutputStream null");
                    total = isChunked
                            ? copyChunkedStream(in, out, -1L)
                            : copyStreamExact(in, out, contentLength);
                    out.flush();
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                resolver.update(itemUri, done, null, null);
                res.size = total;
                res.ok = true;
                completed = true;
                return res;
            } catch (Exception e) {
                Log.w(TAG, "Incoming transfer interrupted/failed for " + fileName + ": " + e.getMessage());
                res.ok = false;
                return res;
            } finally {
                if (!completed) {
                    try {
                        resolver.delete(itemUri, null, null);
                    } catch (Exception delErr) {
                        Log.w(TAG, "Failed to delete incomplete MediaStore item: " + delErr.getMessage());
                    }
                }
            }
        } else {
            String dirType = isImg
                    ? Environment.DIRECTORY_PICTURES
                    : (isVid ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_DOWNLOADS);
            File dir = Environment.getExternalStoragePublicDirectory(dirType);
            File sub = new File(dir, "轻传");
            if (!sub.exists()) sub.mkdirs();
            File target = new File(sub, fileName);
            boolean completed = false;
            try {
                long total;
                try (FileOutputStream fos = new FileOutputStream(target)) {
                    total = isChunked
                            ? copyChunkedStream(in, fos, -1L)
                            : copyStreamExact(in, fos, contentLength);
                    fos.flush();
                }
                res.size = total;
                res.locationLabel = (isImg || isVid) ? "手机相册 / 轻传" : "手机下载 / 轻传";
                res.ok = true;
                completed = true;
                return res;
            } catch (Exception e) {
                Log.w(TAG, "Incoming transfer failed (legacy) for " + fileName + ": " + e.getMessage());
                res.ok = false;
                return res;
            } finally {
                if (!completed && target.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    target.delete();
                }
            }
        }
    }

    private long copyStreamExact(InputStream in, OutputStream out, long contentLength) throws IOException {
        byte[] buf = new byte[65536];
        long total = 0L;
        if (contentLength >= 0) {
            while (total < contentLength) {
                int toRead = (int) Math.min(buf.length, contentLength - total);
                int n = in.read(buf, 0, toRead);
                if (n < 0) throw new EOFException("Unexpected EOF: got " + total + " / " + contentLength);
                out.write(buf, 0, n);
                total += n;
            }
        } else {
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
                total += n;
            }
        }
        return total;
    }

    private String sanitizeFileName(String name) {
        String base = new File(name).getName().replaceAll("[<>:\"/\\\\|?*\\x00-\\x1f]", "_").trim();
        return base.isEmpty() ? ("file_" + System.currentTimeMillis()) : base;
    }

    private void runUdpBeaconLoop() {
        while (running) {
            sendUdpBeacon();
            try { Thread.sleep(3000); } catch (InterruptedException e) { break; }
        }
    }

    private void runUdpDiscovery() {
        byte[] buf = new byte[2048];
        while (running) {
            DatagramSocket ds = null;
            try {
                ds = new DatagramSocket(null);
                ds.setReuseAddress(true);
                ds.bind(new InetSocketAddress(DROP_PORT));
                ds.setBroadcast(true);
                udpSocket = ds;
                Log.i(TAG, "UDP discovery bound on port " + DROP_PORT);

                while (running && !ds.isClosed()) {
                    DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                    ds.receive(pkt);
                    String text = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), StandardCharsets.UTF_8);
                    try {
                        JSONObject msg = new JSONObject(text);
                        if ("litedrop".equals(msg.optString("app")) && "pc".equals(msg.optString("role"))) {
                            String remoteIp = pkt.getAddress() != null ? pkt.getAddress().getHostAddress() : "";
                            markPcSeen(remoteIp, msg.optString("name", "我的电脑"));
                        }
                    } catch (Exception ignored) {}
                }
            } catch (Exception e) {
                if (running) {
                    Log.e(TAG, "UDP discovery bind/receive failed on port " + DROP_PORT + ", retrying in 2s", e);
                }
            } finally {
                if (ds != null) {
                    try { ds.close(); } catch (Exception ignored) {}
                }
                if (udpSocket == ds) {
                    udpSocket = null;
                }
            }
            if (running) {
                try { Thread.sleep(2000); } catch (InterruptedException ie) { break; }
            }
        }
    }

    private void sendUdpBeacon() {
        try {
            DatagramSocket ds = udpSocket;
            if (ds == null || ds.isClosed()) return;
            JSONObject obj = new JSONObject();
            obj.put("app", "litedrop");
            obj.put("role", "phone");
            obj.put("name", Build.MODEL);
            obj.put("port", DROP_PORT);
            byte[] bytes = obj.toString().getBytes(StandardCharsets.UTF_8);

            Set<InetAddress> targets = new HashSet<>();
            targets.add(InetAddress.getByName("255.255.255.255"));
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            if (nis != null) {
                for (NetworkInterface ni : Collections.list(nis)) {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                    for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                        InetAddress bcast = ia.getBroadcast();
                        if (bcast != null) targets.add(bcast);
                    }
                }
            }
            for (InetAddress addr : targets) {
                try {
                    ds.send(new DatagramPacket(bytes, bytes.length, addr, DROP_PORT));
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    private void runProbeLoop() {
        while (running) {
            List<String> localIps = getLocalIps();
            String ipKey = String.join(",", localIps);
            boolean networkChanged = !ipKey.equals(lastLocalIpsKey);
            lastLocalIpsKey = ipKey;

            boolean hit = probeCandidates();
            if (!hit) {
                fetchCloudBeaconAndProbe(networkChanged);
            }
            boolean nowOnline = isPcOnline();
            if (nowOnline) {
                long now = System.currentTimeMillis();
                if (networkChanged || (now - lastAnnounceAt) >= 12000L) {
                    announceToPc(pcIp);
                }
            } else {
                boolean shouldNotifyOffline = false;
                synchronized (pcStateLock) {
                    if (reportedOnline) {
                        reportedOnline = false;
                        reportedPcIp = "";
                        shouldNotifyOffline = true;
                    }
                }
                if (shouldNotifyOffline) {
                    listener.onPcStateChanged(false, "", "");
                }
            }
            try { Thread.sleep(4000); } catch (InterruptedException e) { break; }
        }
    }

    private boolean probeCandidates() {
        List<String> ips = new ArrayList<>();
        String manual = getManualPcIp();
        if (!manual.isEmpty()) ips.add(manual);
        if (!pcIp.isEmpty() && !ips.contains(pcIp)) ips.add(pcIp);
        for (String hip : getSavedPcIps()) {
            if (!ips.contains(hip)) ips.add(hip);
        }

        for (String ip : ips) {
            if (probeSingleIp(ip)) return true;
        }
        return false;
    }

    private void fetchCloudBeaconAndProbe(boolean force) {
        if (BEACON_RAW_URL == null || BEACON_RAW_URL.isEmpty()) return;
        long now = System.currentTimeMillis();
        if (!force && (now - lastCloudBeaconAt) < 20000L) return;
        lastCloudBeaconAt = now;

        HttpURLConnection conn = null;
        try {
            URL url = new URL(BEACON_RAW_URL + "?t=" + now);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(3000);
            conn.setRequestMethod("GET");
            if (conn.getResponseCode() == 200) {
                try (InputStream in = conn.getInputStream()) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] b = new byte[1024];
                    int n;
                    while ((n = in.read(b)) >= 0) baos.write(b, 0, n);
                    JSONObject obj = new JSONObject(baos.toString("UTF-8"));
                    JSONArray arr = obj.optJSONArray("ips");
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            String cand = arr.optString(i, "").trim();
                            if (!cand.isEmpty() && probeSingleIp(cand)) {
                                announceToPc(cand);
                                return;
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void announceToPc(String targetPcIp) {
        if (targetPcIp == null || targetPcIp.isEmpty()) return;
        lastAnnounceAt = System.currentTimeMillis();
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://" + targetPcIp + ":" + DROP_PORT + "/litedrop/announce");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(3500);
            conn.setRequestProperty("X-LiteDrop-Token", TOKEN);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");

            JSONObject body = new JSONObject();
            body.put("name", Build.MODEL);
            body.put("port", DROP_PORT);
            body.put("ips", new JSONArray(getLocalIps()));
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
            conn.getResponseCode();
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private boolean probeSingleIp(String ip) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://" + ip + ":" + DROP_PORT + "/litedrop/ping");
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(1100);
            conn.setReadTimeout(1100);
            conn.setRequestMethod("GET");
            if (conn.getResponseCode() == 200) {
                try (InputStream in = conn.getInputStream()) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] b = new byte[1024];
                    int n;
                    while ((n = in.read(b)) >= 0) baos.write(b, 0, n);
                    JSONObject obj = new JSONObject(baos.toString("UTF-8"));
                    if (obj.optBoolean("ok") && "litedrop".equals(obj.optString("app")) && "pc".equals(obj.optString("role"))) {
                        markPcSeen(ip, obj.optString("name", "我的电脑"));
                        return true;
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return false;
    }

    public static List<String> getLocalIps() {
        List<String> res = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            if (nis != null) {
                for (NetworkInterface ni : Collections.list(nis)) {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                    String name = ni.getName().toLowerCase(Locale.ROOT);
                    if (name.contains("rmnet") || name.contains("ccmni") || name.contains("tun")) continue;
                    for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                        InetAddress addr = ia.getAddress();
                        if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                            String host = addr.getHostAddress();
                            if (host != null && !host.startsWith("169.254.") && !res.contains(host)) {
                                res.add(host);
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return res;
    }
}
