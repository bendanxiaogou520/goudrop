package com.goudrop.transfer;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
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

public class GouDropServer {

    public static final int DROP_PORT = 53318;
    public static final String TOKEN = "goudrop-v1-change-me";
    // Optional: fill with your own private GitHub Gist raw URL for cross-subnet discovery
    private static final String BEACON_RAW_URL = "";
    private static final String PREFS_NAME = "goudrop_prefs";
    private static final String KEY_LAST_PC_IP = "last_pc_ip";
    private static final String KEY_LAST_PC_IPS = "last_pc_ips";
    private static final String KEY_MANUAL_PC_IP = "manual_pc_ip";

    private static final Set<String> IMAGE_EXTS = new HashSet<>(Arrays.asList(
            ".jpg", ".jpeg", ".png", ".webp", ".gif", ".heic", ".heif", ".bmp", ".dng", ".raw"
    ));
    private static final Set<String> VIDEO_EXTS = new HashSet<>(Arrays.asList(
            ".mp4", ".mov", ".mkv", ".avi", ".webm", ".3gp"
    ));

    public interface Listener {
        void onPcStateChanged(boolean online, String pcIp, String pcName);
        void onReceivedFile(String kind, String name, long size, String locationLabel);
        void onReceivedText(String text);
    }

    private final Context context;
    private final Listener listener;
    private final SharedPreferences prefs;
    private final ExecutorService pool = Executors.newCachedThreadPool();

    private volatile boolean running = false;
    private ServerSocket serverSocket;
    private DatagramSocket udpSocket;
    private WifiManager.MulticastLock multicastLock;

    private volatile String pcIp = "";
    private volatile String pcName = "";
    private volatile long pcLastSeen = 0L;
    private volatile long lastCloudBeaconAt = 0L;
    private volatile long lastAnnounceAt = 0L;
    private volatile String lastLocalIpsKey = "";

    public GouDropServer(Context ctx, Listener listener) {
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
        pool.execute(this::runProbeLoop);
    }

    public void stop() {
        running = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
        try { if (udpSocket != null) udpSocket.close(); } catch (Exception ignored) {}
        try {
            if (multicastLock != null && multicastLock.isHeld()) multicastLock.release();
        } catch (Exception ignored) {}
        pool.shutdownNow();
    }

    private void acquireMulticastLock() {
        try {
            WifiManager wm = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                multicastLock = wm.createMulticastLock("goudrop_udp");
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
        boolean wasOnline = isPcOnline();
        String prevIp = pcIp;
        pcIp = ip;
        if (name != null && !name.isEmpty()) {
            pcName = name;
        } else if (pcName.isEmpty()) {
            pcName = "我的电脑";
        }
        pcLastSeen = System.currentTimeMillis();
        savePcIpHistory(ip);
        if (!wasOnline || !ip.equals(prevIp)) {
            listener.onPcStateChanged(true, pcIp, pcName);
            pool.execute(() -> announceToPc(ip));
        }
    }

    private void runHttpServer() {
        try {
            serverSocket = new ServerSocket(DROP_PORT);
            while (running) {
                Socket client = serverSocket.accept();
                pool.execute(() -> handleHttpClient(client));
            }
        } catch (Exception ignored) {}
    }

    private void handleHttpClient(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(180000);
            InputStream in = s.getInputStream();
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

            if ("GET".equals(method) && "/goudrop/ping".equals(path)) {
                if (remoteIp != null && !remoteIp.isEmpty() && !"127.0.0.1".equals(remoteIp)) {
                    pool.execute(() -> probeSingleIp(remoteIp));
                }
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                resp.put("app", "goudrop");
                resp.put("role", "phone");
                resp.put("name", Build.MODEL);
                resp.put("port", DROP_PORT);
                writeJsonResponse(out, 200, resp.toString());
                return;
            }

            String token = headers.get("x-goudrop-token");
            if (!TOKEN.equals(token)) {
                writeJsonResponse(out, 403, "{\"ok\":false,\"error\":\"Forbidden\"}");
                return;
            }

            if (remoteIp != null && !remoteIp.isEmpty() && !"127.0.0.1".equals(remoteIp)) {
                markPcSeen(remoteIp, pcName);
            }

            long contentLength = -1L;
            if (headers.containsKey("content-length")) {
                try {
                    contentLength = Long.parseLong(headers.get("content-length"));
                } catch (Exception ignored) {}
            }

            if ("POST".equals(method) && "/goudrop/upload".equals(path)) {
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
                SaveResult res = saveIncomingFile(in, contentLength, fileName);
                if (res.ok) {
                    JSONObject resp = new JSONObject();
                    resp.put("ok", true);
                    resp.put("name", res.name);
                    resp.put("size", res.size);
                    resp.put("locationLabel", res.locationLabel);
                    writeJsonResponse(out, 200, resp.toString());
                    listener.onReceivedFile(res.kind, res.name, res.size, res.locationLabel);
                } else {
                    writeJsonResponse(out, 500, "{\"ok\":false,\"error\":\"Save failed\"}");
                }
                return;
            }

            if ("POST".equals(method) && "/goudrop/text".equals(path)) {
                if (contentLength <= 0 || contentLength > 2 * 1024 * 1024) {
                    writeJsonResponse(out, 400, "{\"ok\":false,\"error\":\"Invalid length\"}");
                    return;
                }
                byte[] buf = readExactBytes(in, (int) contentLength);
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
        } catch (Exception ignored) {}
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

    private byte[] readExactBytes(InputStream in, int len) throws Exception {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) break;
            off += n;
        }
        return off == len ? buf : Arrays.copyOf(buf, off);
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

    private SaveResult saveIncomingFile(InputStream in, long contentLength, String fileName) {
        SaveResult res = new SaveResult();
        res.name = fileName;
        String ext = "";
        int dot = fileName.lastIndexOf('.');
        if (dot >= 0) ext = fileName.substring(dot).toLowerCase(Locale.ROOT);
        boolean isImg = IMAGE_EXTS.contains(ext);
        boolean isVid = VIDEO_EXTS.contains(ext);
        res.kind = isImg ? "image" : (isVid ? "video" : "file");

        ContentResolver resolver = context.getContentResolver();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Uri collection;
            String relPath;
            if (isImg) {
                collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                relPath = Environment.DIRECTORY_PICTURES + "/玽传";
                res.locationLabel = "手机相册 / 玽传";
            } else if (isVid) {
                collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                relPath = Environment.DIRECTORY_PICTURES + "/玽传";
                res.locationLabel = "手机相册 / 玽传";
            } else {
                collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                relPath = Environment.DIRECTORY_DOWNLOADS + "/玽传";
                res.locationLabel = "手机下载 / 玽传";
            }

            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, relPath);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);

            Uri itemUri = resolver.insert(collection, values);
            if (itemUri == null) {
                res.ok = false;
                return res;
            }

            try (OutputStream out = resolver.openOutputStream(itemUri)) {
                if (out == null) throw new IllegalStateException("openOutputStream null");
                long total = copyStreamExact(in, out, contentLength);
                out.flush();
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                resolver.update(itemUri, done, null, null);
                res.size = total;
                res.ok = true;
                return res;
            } catch (Exception e) {
                try { resolver.delete(itemUri, null, null); } catch (Exception ignored) {}
                res.ok = false;
                return res;
            }
        } else {
            File dir = Environment.getExternalStoragePublicDirectory(
                    (isImg || isVid) ? Environment.DIRECTORY_PICTURES : Environment.DIRECTORY_DOWNLOADS
            );
            File sub = new File(dir, "玽传");
            if (!sub.exists()) sub.mkdirs();
            File target = new File(sub, fileName);
            try (FileOutputStream fos = new FileOutputStream(target)) {
                res.size = copyStreamExact(in, fos, contentLength);
                res.locationLabel = (isImg || isVid) ? "手机相册 / 玽传" : "手机下载 / 玽传";
                res.ok = true;
                return res;
            } catch (Exception e) {
                res.ok = false;
                return res;
            }
        }
    }

    private long copyStreamExact(InputStream in, OutputStream out, long contentLength) throws Exception {
        byte[] buf = new byte[65536];
        long total = 0L;
        if (contentLength >= 0) {
            while (total < contentLength) {
                int toRead = (int) Math.min(buf.length, contentLength - total);
                int n = in.read(buf, 0, toRead);
                if (n < 0) throw new IllegalStateException("Unexpected EOF");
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

    private void runUdpDiscovery() {
        try {
            udpSocket = new DatagramSocket(DROP_PORT);
            udpSocket.setBroadcast(true);

            pool.execute(() -> {
                while (running) {
                    sendUdpBeacon();
                    try { Thread.sleep(3000); } catch (InterruptedException e) { break; }
                }
            });

            byte[] buf = new byte[2048];
            while (running) {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                udpSocket.receive(pkt);
                String text = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), StandardCharsets.UTF_8);
                try {
                    JSONObject msg = new JSONObject(text);
                    if ("goudrop".equals(msg.optString("app")) && "pc".equals(msg.optString("role"))) {
                        String remoteIp = pkt.getAddress() != null ? pkt.getAddress().getHostAddress() : "";
                        markPcSeen(remoteIp, msg.optString("name", "我的电脑"));
                    }
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    private void sendUdpBeacon() {
        try {
            if (udpSocket == null || udpSocket.isClosed()) return;
            JSONObject obj = new JSONObject();
            obj.put("app", "goudrop");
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
                    udpSocket.send(new DatagramPacket(bytes, bytes.length, addr, DROP_PORT));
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
            if (!hit || networkChanged) {
                if (!hit) {
                    fetchCloudBeaconAndProbe(networkChanged);
                }
            }
            if (isPcOnline()) {
                long now = System.currentTimeMillis();
                if (networkChanged || (now - lastAnnounceAt) >= 12000L) {
                    announceToPc(pcIp);
                }
            } else if (!pcIp.isEmpty()) {
                listener.onPcStateChanged(false, "", "");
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
            URL url = new URL("http://" + targetPcIp + ":" + DROP_PORT + "/goudrop/announce");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(3500);
            conn.setRequestProperty("X-GouDrop-Token", TOKEN);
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
            URL url = new URL("http://" + ip + ":" + DROP_PORT + "/goudrop/ping");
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
                    if (obj.optBoolean("ok") && "goudrop".equals(obj.optString("app")) && "pc".equals(obj.optString("role"))) {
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
