package com.vsp.app;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import android.net.Uri;

 
                    
                                                       
                                      
                              
 
@android.annotation.SuppressLint("AccessibilityServiceUsage")
public final class LanCore {

    public static final int UDP_PORT = 45320;
    public static final int HTTP_PORT = 45321;
    public static final String TOKEN = "TBOX2026";
    private static final String TAG = "LanCore";

                                               
    public static final String QUALITY_LOW = "480p";
    public static final String QUALITY_MEDIUM = "720p";
    public static final String QUALITY_HIGH = "1080p";
    public static final String QUALITY_2K = "2k";

    public static final int FPS_30 = 30;
    public static final int FPS_60 = 60;
    public static final int FPS_90 = 90;
    public static final int FPS_120 = 120;

    public static String normalizeQuality(String quality) {
        if (QUALITY_LOW.equals(quality) || "low".equals(quality)) return QUALITY_LOW;
        if (QUALITY_HIGH.equals(quality) || "high".equals(quality)) return QUALITY_HIGH;
        if (QUALITY_2K.equals(quality) || "2k".equalsIgnoreCase(quality)) return QUALITY_2K;
        if (QUALITY_MEDIUM.equals(quality) || "medium".equals(quality)) return QUALITY_MEDIUM;
        return QUALITY_MEDIUM;
    }

    public static int normalizeFps(int fps) {
        if (fps >= FPS_120) return FPS_120;
        if (fps >= FPS_90) return FPS_90;
        if (fps >= FPS_60) return FPS_60;
        return FPS_30;
    }

                                          
    public static int maxSideForQuality(String quality) {
        switch (normalizeQuality(quality)) {
            case QUALITY_LOW: return 854;
            case QUALITY_HIGH: return 1920;
            case QUALITY_2K: return 2560;
            default: return 1280;
        }
    }

    public static final class Device {
        
        public String id, name, kind, ip;
        public int port;
        public long lastSeen;
        public volatile boolean connected;
        public Device(String id, String name, String kind, String ip, int port) {
            this.id = id; this.name = name; this.kind = kind; this.ip = ip; this.port = port;
            this.lastSeen = System.currentTimeMillis();
        }
        public boolean isAndroid() { return "android".equalsIgnoreCase(kind); }
        public String getName() { return name; }
    }

    @SuppressWarnings("ClassCanBeRecord")
    public static final class FileEntry {
        public final String name, path;
        public final boolean dir;
        public final long size;
        public FileEntry(String name, String path, boolean dir, long size) {
            this.name = name; this.path = path; this.dir = dir; this.size = size;
        }
    }

    public static final class PairRequest {
        public final String id, name, kind, ip;
        public final int port;
        public final long time;
        public PairRequest(String id, String name, String kind, String ip, int port) {
            this.id = id; this.name = name; this.kind = kind; this.ip = ip; this.port = port;
            this.time = System.currentTimeMillis();
        }
    }

                                     
    public static final class ControlRequest {
        public final String cid, id, name, kind, ip;
        public final int port;
        public final long time;
        public ControlRequest(String cid, String id, String name, String kind, String ip, int port) {
            this.cid = cid; this.id = id; this.name = name; this.kind = kind;
            this.ip = ip; this.port = port; this.time = System.currentTimeMillis();
        }
    }

     
                                                        
     
        public record ControlSession(String cid, String result) {
    }

    public interface Callback {
        void onDevicesChanged();
        void onStatus(String text);
                                    
        default void onPairRequest(PairRequest req) { }
                                       
        default void onControlRequest(ControlRequest req) { }
                                       
        default void onConnectionChanged() { }
                                             
        default void onFileIncoming(String name, long received, long total) { }
                                        
        default void onFileReceived(String name, long total) { }
                                      
        default void onTextReceived(String text) { }
         
                                                                
                                           
         
        default String onSyncSnapshot(String snapshotJson) { return null; }
    }

    private final Context ctx;
    private final File shareDir;
    private final String deviceId;
    private final String deviceName;
    private final Callback callback;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newFixedThreadPool(8);
    private final Map<String, Device> devices = new ConcurrentHashMap<>();
    private final java.util.Set<String> localIps = new java.util.HashSet<>();
    private final Map<String, PairRequest> pairRequests = new ConcurrentHashMap<>();
    private final Map<String, Boolean> pairAnswers = new ConcurrentHashMap<>();
    private final Map<String, Long> pairAnswerTimes = new ConcurrentHashMap<>();
    private final Map<String, ControlRequest> controlRequests = new ConcurrentHashMap<>();
    private final Map<String, Boolean> controlAnswers = new ConcurrentHashMap<>();
    private volatile String activeControlCid;
    private volatile String activeControllerId;
    private final Map<String, String> sessionKeys = new ConcurrentHashMap<>();
    private final Map<String, Long> seenNonces = new ConcurrentHashMap<>();
    
    private final Map<String, String> pairAnswerIps = new ConcurrentHashMap<>();
    private final Map<String, long[]> pairRate = new ConcurrentHashMap<>();
    
    private volatile boolean transferEnabled = true;
    private volatile boolean remoteEnabled = true;
    private volatile boolean transferCancelled = false;
    private final Object connLock = new Object();
    private volatile String connectedPeerId;
    private volatile Device connectedPeer;
    
    private volatile long peerClaimsMeAt;
    private android.net.wifi.WifiManager.MulticastLock multicastLock;

    private volatile boolean running = false;
    private DatagramSocket udp;
    private ServerSocket http;
    private String localIp = "";

    

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    private static String sha256Hex(byte[] bytes) {
        try { return hex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (Throwable t) { return ""; }
    }

    private static String canonicalFromMap(Map<String, String> qs) {
        java.util.List<String> keys = new ArrayList<>(qs.keySet());
        keys.sort(null);
        StringBuilder sb = new StringBuilder();
        for (String k : keys) {
            if ("k".equalsIgnoreCase(k) || "s".equalsIgnoreCase(k)) continue;
            if (!sb.toString().isEmpty()) sb.append('&');
            sb.append(k).append('=').append(nullToEmpty(qs.get(k)));
        }
        return sb.toString();
    }

    private String canonical(Uri uri) {
        Map<String, String> qs = new HashMap<>();
        for (String p : uri.getQueryParameterNames()) qs.put(p, nullToEmpty(uri.getQueryParameter(p)));
        return canonicalFromMap(qs);
    }

    private String sign(String peerId, String method, String path, String canonical, byte[] body,
                        String keyOverride) {
        String key = keyOverride != null ? keyOverride : sessionKeys.getOrDefault(peerId, TOKEN);
        if (key == null) key = TOKEN;
        String data = method + "\n" + path + "\n" + canonical + "\n" + sha256Hex(body == null ? new byte[0] : body);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return hex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Throwable t) { return ""; }
    }

    private boolean verify(Uri uri, String method, String path, byte[] body) {
        
        if (!"2".equals(nullToEmpty(uri.getQueryParameter("v")))) return false;
        String sig = uri.getQueryParameter("s"), nonce = uri.getQueryParameter("n");
        if (sig == null || nonce == null) return false;
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Long> e : new ArrayList<>(seenNonces.entrySet()))
            if (now - e.getValue() > 5 * 60 * 1000) seenNonces.remove(e.getKey());
        if (seenNonces.putIfAbsent(nonce, now) != null) return false;
        String peer = nullToEmpty(uri.getQueryParameter("id"));
        String p = nullToEmpty(path);
        
        boolean bootstrap = "/hello".equals(p) || "/pair".equals(p) || "/pair-result".equals(p)
                || "/ping".equals(p);
        boolean hasSession = sessionKeys.containsKey(peer);
        if (!bootstrap && !hasSession) return false;
        String canon = canonical(uri);
        String key = hasSession ? sessionKeys.get(peer) : TOKEN;
        if (sign(peer, method, path, canon, body, key).equalsIgnoreCase(sig)) return true;
        if (bootstrap && hasSession) {
            return sign(peer, method, path, canon, body, TOKEN).equalsIgnoreCase(sig);
        }
        return false;
    }

    private String signedUrl(Device d, String path, Map<String, String> params, String method, byte[] body) {
        Map<String, String> all = params == null ? new HashMap<>() : new HashMap<>(params);
        all.put("id", deviceId);
        all.put("n", java.util.UUID.randomUUID().toString().replace("-", ""));
        all.put("v", "2");
        String p = nullToEmpty(path);
        
        boolean bootstrap = "/pair".equals(p) || "/pair-result".equals(p) || "/ping".equals(p);
        all.put("s", sign(d.id, method, path, canonicalFromMap(all), body, bootstrap ? TOKEN : null));
        Uri.Builder b = Uri.parse(base(d) + path).buildUpon().appendQueryParameter("k", TOKEN);
        for (Map.Entry<String, String> e : all.entrySet()) b.appendQueryParameter(e.getKey(), e.getValue());
        return b.toString();
    }

    
    

    public LanCore(Context ctx, File shareDir, String deviceName, Callback callback) {
        this.ctx = ctx.getApplicationContext();
        this.shareDir = shareDir;
        this.deviceName = deviceName;
        this.callback = callback;
        this.deviceId = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        if (!shareDir.exists() && !shareDir.mkdirs()) Log.w(TAG, "共享目录创建失败：" + shareDir);
    }

    public String getLocalIp() { return localIp; }

                                            
    public static String previewLocalIp() { return findPrivateIp(); }

                                                                 
    @SuppressWarnings("deprecation")
    public static void fillRealDisplayMetrics(Context ctx, DisplayMetrics dm) {
        WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return;
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Rect bounds = wm.getMaximumWindowMetrics().getBounds();
            dm.widthPixels = bounds.width();
            dm.heightPixels = bounds.height();
        } else {
            wm.getDefaultDisplay().getRealMetrics(dm);
        }
    }
    public List<Device> getDevices() {
        List<Device> list = new ArrayList<>(devices.values());
        list.sort(Comparator.comparing(Device::isAndroid).thenComparing(Device::getName));
        return list;
    }
    public Device getConnectedDevice() { return connectedPeer; }
    public boolean isConnectedTo(String id) { return id != null && id.equals(connectedPeerId); }

                                        
    public void setFeatures(boolean transfer, boolean control) {
        transferEnabled = transfer;
        boolean wasRemote = remoteEnabled;
        remoteEnabled = control;
        if (!control && wasRemote) {
            clearControlState();
            stopProjectionService();
        }
    }

                                           
    public boolean sendText(String text) {
        Device d = connectedPeer;
        if (d == null || text == null || text.trim().isEmpty()) return false;
        String bodyText = text.length() > 200000 ? text.substring(0, 200000) : text;
        byte[] body = bodyText.getBytes(StandardCharsets.UTF_8);
        try {
            return httpPostUrl(signedUrl(d, "/clip", null, "POST", body), body);
        } catch (Throwable t) {
            return false;
        }
    }

                                   
    public boolean enqueueOnDesktop(String url, String title) {
        Device d = connectedPeer;
        if (d == null || d.isAndroid()) return false;
        if (url == null) return false;
        String u = url.trim();
        if (u.length() < 8 || u.length() > 4096) return false;
        if (!u.startsWith("http://") && !u.startsWith("https://")) return false;
        try {
            JSONObject o = new JSONObject();
            o.put("url", u);
            o.put("title", title == null ? "" : title);
            byte[] body = o.toString().getBytes(StandardCharsets.UTF_8);
            return httpPostUrl(signedUrl(d, "/enqueue", null, "POST", body), body);
        } catch (Throwable t) {
            return false;
        }
    }

                                   
    public boolean hasConnectedDesktop() {
        Device d = connectedPeer;
        return d != null && !d.isAndroid();
    }

                                  
    public boolean isRemoteTextFocused(Device d) {
        if (d == null) return false;
        try {
            String r = nullToEmpty(httpGetRaw(signedUrl(d, "/text-focus", null, "GET", null)));
            return "1".equals(r.trim());
        } catch (Throwable t) {
            return false;
        }
    }

    public void start() {
        if (running) return;
        running = true;
        localIp = findPrivateIp();
        collectLocalIps();
        
        
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                    ctx.getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                multicastLock = wm.createMulticastLock("toolbox-lan");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
        } catch (Throwable ignored) { }
        startLanThread("lan-discover", this::discoverLoop);
        startLanThread("lan-http", this::httpLoop);
        
        LanScreenService.onStopped = () -> {
            if (activeControlCid != null) {
                clearControlState();
                status("屏幕共享已停止");
            }
        };
        LanScreenService.onError = message -> {
            status("屏幕共享失败：" + message);
            
            
            String cid = activeControlCid;
            String controllerId = activeControllerId;
            if (cid != null && controllerId != null) {
                clearControlState();
                Device dev = devices.get(controllerId);
                final String stopCid = cid;
                if (dev != null) pool.execute(() -> stopControl(dev, stopCid));
            }
        };
    }

    public void stop() {
        running = false;
        try { if (udp != null) udp.close(); } catch (Throwable ignored) { }
        try { if (http != null) http.close(); } catch (Throwable ignored) { }
        try { if (multicastLock != null && multicastLock.isHeld()) multicastLock.release(); } catch (Throwable ignored) { }
        LanScreenService.onStopped = null;
        LanScreenService.onError = null;
        clearControlState();
        stopPrepareService();
        stopProjectionService();
        pool.shutdownNow();
    }

    

    private void discoverLoop() {
        DatagramSocket sock = null;
        try {
            for (int attempt = 0; attempt < 5; attempt++) {
                try {
                    sock = new DatagramSocket(null);
                    sock.setReuseAddress(true);
                    sock.setBroadcast(true);
                    
                    
                    sock.bind(new InetSocketAddress(InetAddress.getByName("0.0.0.0"), UDP_PORT));
                    break;
                } catch (Throwable t) {
                    if (sock != null) { try { sock.close(); } catch (Throwable ignored) { } sock = null; }
                    sleep(1000);
                }
            }
            if (sock == null) { status("发现服务启动失败：端口不可用"); return; }
            
            if (!running) { try { sock.close(); } catch (Throwable ignored) { } return; }
            udp = sock;

            
            
            
            final java.util.List<InetAddress> broadcastTargets = broadcastAddresses();
            pool.execute(() -> {
                int round = 0;
                while (running) {
                    
                    byte[] hello = helloJson().getBytes(StandardCharsets.UTF_8);
                    for (InetAddress target : broadcastTargets) {
                        try {
                            udp.send(new DatagramPacket(hello, hello.length, target, UDP_PORT));
                        } catch (Throwable ignored) { }
                    }
                    
                    for (Device d : new ArrayList<>(devices.values())) {
                        try {
                            udp.send(new DatagramPacket(hello, hello.length,
                                    InetAddress.getByName(d.ip), UDP_PORT));
                        } catch (Throwable ignored) { }
                    }
                    
                    
                    if ((++round % 6 == 0) && devices.isEmpty()) sweepSubnet(hello);
                    sleep(2000);
                }
            });

            
            pool.execute(() -> {
                while (running) {
                    sleep(3000);
                    long cutoff = System.currentTimeMillis() - 30000;
                    boolean removed = false;
                    Iterator<Map.Entry<String, Device>> it = devices.entrySet().iterator();
                    while (it.hasNext()) {
                        Map.Entry<String, Device> e = it.next();
                        if (e.getValue().lastSeen < cutoff) {
                            
                            it.remove(); removed = true;
                        }
                    }
                    if (removed) changed();
                    if (connectedPeerId != null) {
                        long last = peerClaimsMeAt;
                        if (last == 0) peerClaimsMeAt = System.currentTimeMillis();
                        
                        else if (System.currentTimeMillis() - last > 30000) {
                            status("对方已断开连接");
                            clearConnected();
                        }
                    }
                }
            });

            byte[] buf = new byte[4096];
            while (running) {
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    udp.receive(p);
                    String ip = hostOf(p.getAddress());
                    
                    
                    
                    if (isEmulator() && "10.0.2.3".equals(ip)) ip = "10.0.2.2";
                    if (!isPrivate(ip) || localIps.contains(ip)) continue;
                    JSONObject o = new JSONObject(new String(p.getData(), p.getOffset(), p.getLength(), StandardCharsets.UTF_8));
                    if (!TOKEN.equals(o.optString("k"))) continue;
                    String id = o.optString("id");
                    if (id.isEmpty() || id.equals(deviceId)) continue;
                    String peerConnectedTo = o.optString("c", "");
                    
                    
                    Device d = devices.get(id);
                    if (d == null) {
                        d = new Device(id, o.optString("n", "设备"), o.optString("t", "pc"),
                                ip, o.optInt("p", HTTP_PORT));
                        devices.put(id, d);
                        
                        
                        try {
                            byte[] reply = helloJson().getBytes(StandardCharsets.UTF_8);
                            udp.send(new DatagramPacket(reply, reply.length, p.getAddress(), UDP_PORT));
                        } catch (Throwable ignored) { }
                    } else {
                        d.name = o.optString("n", "设备");
                        d.kind = o.optString("t", "pc");
                        d.ip = ip;
                        d.port = o.optInt("p", HTTP_PORT);
                    }
                    d.lastSeen = System.currentTimeMillis();
                    if (peerConnectedTo.equals(deviceId)) {
                        
                        peerClaimsMeAt = System.currentTimeMillis();
                        if (!isConnectedTo(id)) setConnected(d);
                    }
                    syncDeviceFlags();
                    changed();
                } catch (Throwable ignored) { }
            }
        } catch (Throwable t) {
            status("发现服务运行失败：" + t.getMessage());
        } finally {
            
            DatagramSocket old = udp;
            udp = null;
            try { if (old != null) old.close(); } catch (Throwable ignored) { }
        }
    }

                                     
    private java.util.List<InetAddress> broadcastAddresses() {
        java.util.List<InetAddress> list = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        try {
            java.util.Enumeration<java.net.NetworkInterface> nis =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                java.net.NetworkInterface ni = nis.nextElement();
                if (ni.isLoopback() || !ni.isUp()) continue;
                for (java.net.InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress addr = ia.getAddress();
                    if (!(addr instanceof java.net.Inet4Address)) continue;
                    if (!isPrivate(hostOf(addr))) continue;
                    InetAddress bc = ia.getBroadcast();
                    if (bc != null && seen.add(hostOf(bc))) list.add(bc);
                }
            }
        } catch (Throwable ignored) { }
        
        try {
            InetAddress all = InetAddress.getByName("255.255.255.255");
            if (seen.add(hostOf(all))) list.add(all);
        } catch (Throwable ignored) { }
        if (isPrivate(localIp)) {
            String[] b = localIp.split("\\.");
            try {
                InetAddress bc = InetAddress.getByName(b[0] + "." + b[1] + "." + b[2] + ".255");
                if (seen.add(hostOf(bc))) list.add(bc);
            } catch (Throwable ignored) { }
        }
        return list;
    }

                                                           
    private void sweepSubnet(byte[] hello) {
        if (!isPrivate(localIp)) return;
        int dot = localIp.lastIndexOf('.');
        if (dot < 0) return;
        String prefix = localIp.substring(0, dot + 1);
        for (int i = 1; i < 255; i++) {
            String ip = prefix + i;
            if (ip.equals(localIp) || localIps.contains(ip)) continue;
            try {
                udp.send(new DatagramPacket(hello, hello.length,
                        InetAddress.getByName(ip), UDP_PORT));
            } catch (Throwable ignored) { }
        }
    }

    private String helloJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("id", deviceId); o.put("n", deviceName); o.put("t", "android");
            o.put("p", HTTP_PORT); o.put("k", TOKEN);
            o.put("c", connectedPeerId == null ? "" : connectedPeerId);
            return o.toString();
        } catch (Throwable t) { return "{}"; }
    }

    

    private void httpLoop() {
        try {
            http = new ServerSocket();
            http.setReuseAddress(true);
            http.bind(new InetSocketAddress(InetAddress.getByName("0.0.0.0"), HTTP_PORT));
        } catch (Throwable t) { status("HTTP 服务启动失败：" + t.getMessage()); return; }
        if (!running) { try { http.close(); } catch (Throwable ignored) { } return; }
        while (running) {
            try {
                Socket s = http.accept();
                
                
                pool.execute(() -> {
                    try { handle(s); }
                    catch (Throwable t) { Log.e(TAG, "request failed", t); }
                });
            } catch (Throwable ignored) { }
        }
    }

    private void handle(Socket s) {
        
        try (Socket socket = s) {
            socket.setSoTimeout(15000);
            
            socket.setTcpNoDelay(true);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) { socket.close(); return; }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) { socket.close(); return; }
            String method = parts[0];
            String target = parts[1];

            Uri uri = Uri.parse("http://x" + target);
            String k = uri.getQueryParameter("k");
            if (!TOKEN.equals(k)) { respond(out, 403, "text/plain", "forbidden".getBytes()); socket.close(); return; }

            int len = 0;
            String range = null;
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String key = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String val = line.substring(colon + 1).trim();
                if ("content-length".equals(key)) {
                    try { len = Integer.parseInt(val); } catch (Throwable ignored) { }
                } else if ("range".equals(key)) {
                    range = val;
                }
            }
            if (len < 0 || len > 64 * 1024 * 1024) {
                respond(out, 413, "text/plain", "too large".getBytes());
                return;
            }
            byte[] body = new byte[len];
            if (len > 0) {
                int off = 0;
                while (off < len) {
                    int n = in.read(body, off, len - off);
                    if (n < 0) break;
                    off += n;
                }
                if (off < len) { respond(out, 400, "text/plain", "bad request".getBytes()); return; }
            }

            if (!verify(uri, method, nullToEmpty(uri.getPath()), body)) {
                respond(out, 403, "text/plain", "bad signature".getBytes());
                return;
            }

            String path = uri.getPath();
            if ("/ping".equals(path)) {
                respond(out, 200, "text/plain; charset=utf-8", "pong".getBytes(StandardCharsets.UTF_8));
            } else if ("/hello".equals(path)) {
                
                
                if ("1".equals(uri.getQueryParameter("full"))) {
                    org.json.JSONObject hello = new org.json.JSONObject();
                    try {
                        hello.put("id", deviceId);
                        hello.put("n", deviceName);
                        hello.put("t", "android");
                        hello.put("p", HTTP_PORT);
                        hello.put("c", connectedPeerId == null ? "" : connectedPeerId);
                    } catch (Throwable ignored) { }
                    respond(out, 200, "application/json; charset=utf-8",
                            hello.toString().getBytes(StandardCharsets.UTF_8));
                } else {
                    respond(out, 200, "text/plain; charset=utf-8", (deviceName + "|android").getBytes(StandardCharsets.UTF_8));
                }
            } else if ("/sync".equals(path)) {
                
                String requester = uri.getQueryParameter("id");
                if (!isConnectedTo(requester)) {
                    respond(out, 403, "text/plain", "not connected".getBytes());
                    return;
                }
                if (body.length == 0) {
                    respond(out, 400, "text/plain", "empty snapshot".getBytes());
                    return;
                }
                String incoming = new String(body, StandardCharsets.UTF_8);
                String merged = null;
                try { merged = callback.onSyncSnapshot(incoming); }
                catch (Throwable ignored) { }
                if (merged == null) {
                    respond(out, 403, "text/plain", "sync disabled".getBytes());
                } else {
                    respond(out, 200, "application/json; charset=utf-8",
                            merged.getBytes(StandardCharsets.UTF_8));
                }
            } else if ("/files".equals(path)) {
                if (!transferEnabled || !isConnectedTo(uri.getQueryParameter("id"))) {
                    respond(out, 403, "text/plain", "transfer disabled".getBytes());
                    return;
                }
                String dir = decode(uri.getQueryParameter("dir"));
                JSONArray files = listFiles(dir);
                if (files == null) {
                    
                    respond(out, 500, "text/plain", "read failed".getBytes(StandardCharsets.UTF_8));
                } else {
                    respond(out, 200, "application/json; charset=utf-8", files.toString().getBytes(StandardCharsets.UTF_8));
                }
            } else if ("/dl".equals(path)) {
                if (!transferEnabled || !isConnectedTo(uri.getQueryParameter("id"))) {
                    respond(out, 403, "text/plain", "transfer disabled".getBytes());
                    return;
                }
                serveDownload(out, decode(uri.getQueryParameter("path")), range);
            } else if ("/ul-stat".equals(path)) {
                
                if (!transferEnabled || !isConnectedTo(uri.getQueryParameter("id"))) {
                    respond(out, 403, "text/plain", "transfer disabled".getBytes());
                    return;
                }
                File uploadDest = uploadTarget(decode(uri.getQueryParameter("name")));
                long have = uploadDest != null && uploadDest.isFile() ? uploadDest.length() : 0;
                respond(out, 200, "text/plain", String.valueOf(have).getBytes(StandardCharsets.UTF_8));
            } else if ("/ul".equals(path)) {
                if (!transferEnabled || !isConnectedTo(uri.getQueryParameter("id"))) {
                    respond(out, 403, "text/plain", "transfer disabled".getBytes());
                    return;
                }
                long off = parseLong(uri.getQueryParameter("off"));
                long total = parseLong(uri.getQueryParameter("size"));
                boolean last = "1".equals(uri.getQueryParameter("last"));
                receiveUpload(decode(uri.getQueryParameter("name")), body, off, total, last);
                respond(out, 200, "text/plain", "ok".getBytes());
            } else if ("/screen".equals(path)) {
                
                if (!remoteEnabled || !isControlActiveFor(uri.getQueryParameter("id"))) {
                    respond(out, 403, "text/plain", "control not allowed".getBytes());
                    return;
                }
                String quality = uri.getQueryParameter("q");
                LanScreenService.setProfile(quality,
                        parseInt(uri.getQueryParameter("fps"), LanCore.FPS_60));
                notePeerAlive(uri.getQueryParameter("id"));
                LanScreenService.Frame shot = LanScreenService.isProjecting()
                        ? LanScreenService.acquireFrame() : null;
                if (shot == null) respond(out, 503, "text/plain", "no projection".getBytes());
                else {
                    try { respond(out, 200, "image/jpeg", shot.data, shot.length); }
                    finally { LanScreenService.releaseFrame(); }
                }
            } else if ("/screen-stream".equals(path)) {
                
                if (!remoteEnabled || !isControlActiveFor(uri.getQueryParameter("id"))) {
                    respond(out, 403, "text/plain", "control not allowed".getBytes());
                    return;
                }
                serveScreenStream(out, uri.getQueryParameter("id"), uri.getQueryParameter("q"),
                        uri.getQueryParameter("fps"));
            } else if ("/screen-h264".equals(path)) {
                
                if (!remoteEnabled || !isControlActiveFor(uri.getQueryParameter("id"))) {
                    respond(out, 403, "text/plain", "control not allowed".getBytes());
                    return;
                }
                if (!serveScreenH264(out, uri.getQueryParameter("id"), uri.getQueryParameter("q"),
                        uri.getQueryParameter("fps"))) {
                    
                    respond(out, 503, "text/plain", "h264 unavailable".getBytes());
                }
            } else if ("/pair".equals(path)) {
                
                
                String rid = nullToEmpty(uri.getQueryParameter("id"));
                String remoteIp = hostOf(socket.getInetAddress());
                String rip = nullToEmpty(uri.getQueryParameter("ip"));
                
                
                String ip;
                if (isPrivate(remoteIp) && !isLoopback(remoteIp)) ip = remoteIp;
                else if (isPrivate(rip)) ip = rip;
                else ip = remoteIp;
                if (!pairRateAllowed(remoteIp)) {
                    respond(out, 429, "text/plain", "too many requests".getBytes());
                    return;
                }
                if (!transferEnabled && !remoteEnabled) {
                    respond(out, 200, "text/plain", "no".getBytes());
                    return;
                }
                if (rid.isEmpty() || !isPrivate(ip)) {
                    respond(out, 400, "text/plain", "bad request".getBytes());
                } else if (isConnectedTo(rid)) {
                    respond(out, 200, "text/plain", "ok".getBytes());
                } else {
                    
                    PairRequest old = pairRequests.get(rid);
                    if (old != null && System.currentTimeMillis() - old.time > 30000) {
                        pairRequests.remove(rid);
                        old = null;
                    }
                    Long answeredAt = pairAnswerTimes.get(rid);
                    if (answeredAt != null && System.currentTimeMillis() - answeredAt > 60000) {
                        pairAnswers.remove(rid);
                        pairAnswerTimes.remove(rid);
                        pairAnswerIps.remove(rid);
                    }
                    if (old != null || pairAnswers.containsKey(rid)) {
                        respond(out, 200, "text/plain", "wait".getBytes());
                    } else {
                        PairRequest req = new PairRequest(rid, nullToEmpty(uri.getQueryParameter("dn")),
                                nullToEmpty(uri.getQueryParameter("t")), ip,
                                parseInt(uri.getQueryParameter("p"), HTTP_PORT));
                        pairRequests.put(rid, req);
                        pairAnswerIps.put(rid, remoteIp);
                        pairAnswers.remove(rid);
                        pairAnswerTimes.remove(rid);
                        try { callback.onPairRequest(req); } catch (Throwable ignored) { }
                        respond(out, 200, "text/plain", "ok".getBytes());
                    }
                }
            } else if ("/pair-result".equals(path)) {
                
                String rid = nullToEmpty(uri.getQueryParameter("id"));
                String remoteIp = hostOf(socket.getInetAddress());
                String expectedIp = pairAnswerIps.get(rid);
                if (expectedIp != null && !expectedIp.equals(remoteIp)) {
                    respond(out, 403, "text/plain", "wrong peer".getBytes());
                    return;
                }
                Boolean ans = pairAnswers.get(rid);
                String result = isConnectedTo(rid) ? "ok" : (ans == null ? "wait" : (ans ? "ok" : "no"));
                if ("ok".equals(result) && sessionKeys.containsKey(rid)) result += ":" + sessionKeys.get(rid);
                respond(out, 200, "text/plain", result.getBytes(StandardCharsets.UTF_8));
                if (!"wait".equals(result) && !isConnectedTo(rid)) {
                    pairAnswers.remove(rid); pairAnswerTimes.remove(rid);
                    pairAnswerIps.remove(rid); pairRequests.remove(rid);
                }
            } else if ("/unpair".equals(path)) {
                
                String rid = nullToEmpty(uri.getQueryParameter("id"));
                if (!isConnectedTo(rid)) {
                    respond(out, 403, "text/plain", "not connected".getBytes());
                    return;
                }
                
                clearConnected(true);
                respond(out, 200, "text/plain", "ok".getBytes());
            } else if ("/control-request".equals(path)) {
                String cid = nullToEmpty(uri.getQueryParameter("cid"));
                String requester = nullToEmpty(uri.getQueryParameter("id"));
                if (!remoteEnabled) {
                    respond(out, 200, "text/plain", "no".getBytes());
                    return;
                }
                if (cid.isEmpty()) {
                    respond(out, 403, "text/plain", "bad request".getBytes());
                } else {
                    if (!isConnectedTo(requester)) {
                        
                        Device known = devices.get(requester);
                        if (known == null || !sessionKeys.containsKey(requester)) {
                            respond(out, 403, "text/plain", "not connected".getBytes());
                            return;
                        }
                        setConnected(known);
                    }
                    if (isControlActiveFor(requester)) {
                        
                        respond(out, 200, "text/plain", "ok".getBytes());
                    } else if (activeControllerId != null || !controlRequests.isEmpty()) {
                        respond(out, 200, "text/plain", "busy".getBytes());
                    } else {
                        Device dev = devices.get(requester);
                        String dn = nullToEmpty(uri.getQueryParameter("dn"));
                        if (dn.isEmpty() && dev != null) dn = dev.name;
                        String kind = nullToEmpty(uri.getQueryParameter("t"));
                        if (kind.isEmpty() && dev != null) kind = dev.kind;
                        String ip = nullToEmpty(uri.getQueryParameter("ip"));
                        if (ip.isEmpty() && dev != null) ip = dev.ip;
                        ControlRequest req = new ControlRequest(cid, requester, dn, kind, ip,
                                parseInt(uri.getQueryParameter("p"), HTTP_PORT));
                        controlRequests.put(cid, req);
                        controlAnswers.remove(cid);
                        try { callback.onControlRequest(req); } catch (Throwable ignored) { }
                        
                        
                        respond(out, 200, "text/plain", "wait".getBytes(StandardCharsets.UTF_8));
                    }
                }
            } else if ("/control-result".equals(path)) {
                String cid = nullToEmpty(uri.getQueryParameter("cid"));
                String requester = nullToEmpty(uri.getQueryParameter("id"));
                if (!isConnectedTo(requester)) {
                    respond(out, 403, "text/plain", "not connected".getBytes());
                } else if (!remoteEnabled) {
                    respond(out, 200, "text/plain", "no".getBytes());
                } else {
                    String result;
                    if (activeControlCid != null && requester.equals(activeControllerId)) {
                        result = "ok";
                    } else if (controlAnswers.containsKey(cid)) {
                        
                        result = Boolean.TRUE.equals(controlAnswers.get(cid)) ? "wait" : "no";
                    } else if (controlRequests.containsKey(cid)) {
                        ControlRequest req = controlRequests.get(cid);
                        if (req != null && System.currentTimeMillis() - req.time > 60000) {
                            controlRequests.remove(cid);
                            result = "no";
                        } else {
                            result = "wait";
                        }
                    } else {
                        result = "no";
                    }
                    respond(out, 200, "text/plain", result.getBytes(StandardCharsets.UTF_8));
                    if (!"wait".equals(result)) {
                        controlAnswers.remove(cid);
                        controlRequests.remove(cid);
                    }
                }
            } else if ("/control-stop".equals(path)) {
                String cid = nullToEmpty(uri.getQueryParameter("cid"));
                String requester = nullToEmpty(uri.getQueryParameter("id"));
                if (!isConnectedTo(requester)) {
                    respond(out, 403, "text/plain", "not connected".getBytes());
                } else {
                    controlRequests.remove(cid);
                    controlAnswers.remove(cid);
                    if (activeControlCid != null && requester.equals(activeControllerId)) {
                        clearControlState();
                        stopProjectionService();
                        status("远控已结束");
                    }
                    respond(out, 200, "text/plain", "ok".getBytes());
                }
            } else if ("/input".equals(path)) {
                if (!remoteEnabled || !isControlActiveFor(uri.getQueryParameter("id"))) {
                    respond(out, 403, "text/plain", "control not allowed".getBytes());
                    return;
                }
                boolean ok = applyInput(body);
                respond(out, ok ? 200 : 503, "text/plain", (ok ? "ok" : "no accessibility").getBytes());
            } else if ("/clip".equals(path)) {
                
                if (!transferEnabled || !isConnectedTo(uri.getQueryParameter("id"))) {
                    respond(out, 403, "text/plain", "not connected".getBytes());
                } else {
                    String text = new String(body, StandardCharsets.UTF_8);
                    if (text.length() > 200000) text = text.substring(0, 200000);
                    final String received = text;
                    try {
                        main.post(() -> {
                            try {
                                android.content.ClipboardManager cm =
                                        (android.content.ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                                if (cm != null)
                                    cm.setPrimaryClip(android.content.ClipData.newPlainText("VSP", received));
                            } catch (Throwable ignored) { }
                            try { callback.onTextReceived(received); } catch (Throwable ignored) { }
                        });
                    } catch (Throwable ignored) { }
                    respond(out, 200, "text/plain", "ok".getBytes(StandardCharsets.UTF_8));
                }
            } else if ("/text-focus".equals(path)) {
                
                if (!remoteEnabled || !isControlActiveFor(uri.getQueryParameter("id"))) {
                    respond(out, 403, "text/plain", "control not allowed".getBytes());
                    return;
                }
                LanAccessibilityService acc = LanAccessibilityService.getInstance();
                boolean focused = acc != null && acc.hasEditableFocus();
                respond(out, 200, "text/plain", (focused ? "1" : "0").getBytes());
            } else {
                respond(out, 404, "text/plain", "not found".getBytes());
            }
        } catch (Throwable t) {
            Log.w(TAG, "handle: " + t.getMessage());
        }
    }

                                           
    private JSONArray listFiles(String dir) {
        JSONArray arr = new JSONArray();
        try {
            File base = canonical(shareDir);
            File target = (dir == null || dir.isEmpty()) ? base : canonical(new File(shareDir, dir));
            if (isUnder(target, base)) return null;
            File[] files = target.listFiles();
            if (files == null) return null;
            List<File> dirs = new ArrayList<>(), regular = new ArrayList<>();
            for (File f : files) (f.isDirectory() ? dirs : regular).add(f);
            dirs.sort(Comparator.comparing(File::getName));
            regular.sort(Comparator.comparing(File::getName));
            for (File f : dirs) {
                JSONObject o = new JSONObject();
                o.put("name", f.getName()); o.put("path", encode(rel(f))); o.put("dir", true); o.put("size", 0);
                arr.put(o);
            }
            for (File f : regular) {
                JSONObject o = new JSONObject();
                o.put("name", f.getName()); o.put("path", encode(rel(f))); o.put("dir", false); o.put("size", f.length());
                arr.put(o);
            }
        } catch (Throwable ignored) { return null; }
        return arr;
    }

    private void serveDownload(OutputStream out, String rel, String range) throws java.io.IOException {
        
        File f = serveFile(rel);
        long len = f.length();
        long start = 0;
        if (range != null && range.toLowerCase(Locale.ROOT).startsWith("bytes=")) {
            String part = range.substring(6).split("-")[0].trim();
            long parsed = parseInt(part, 0);
            if (parsed > 0 && parsed < len) start = parsed;
        }
        try (InputStream in = new FileInputStream(f)) {
            if (start > 0) {
                long skipped = 0;
                while (skipped < start) {
                    long s = in.skip(start - skipped);
                    if (s <= 0) break;
                    skipped += s;
                }
            }
            long remain = len - start;
            String head = "HTTP/1.1 " + (start > 0 ? "206 Partial Content" : "200 OK")
                    + "\r\nContent-Type: application/octet-stream\r\nContent-Length: " + remain
                    + (start > 0 ? "\r\nContent-Range: bytes " + start + "-" + (len - 1) + "/" + len : "")
                    + "\r\nAccept-Ranges: bytes\r\nConnection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.ISO_8859_1));
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
            out.flush();
        } catch (Throwable ignored) { }
    }

                                          
    private File serveFile(String rel) throws java.io.IOException {
        if (rel == null) throw new IllegalArgumentException("missing");
        File f = canonical(new File(shareDir, rel));
        if (isUnder(f, canonical(shareDir)) || !f.exists() || !f.isFile()) {
            throw new IllegalArgumentException("missing");
        }
        return f;
    }

                                        
    private File uploadTarget(String rel) {
        if (rel == null) return null;
        String cleaned = rel.replace('\\', '/').trim();
        while (cleaned.startsWith("/")) cleaned = cleaned.substring(1);
        if (cleaned.isEmpty() || cleaned.contains("..")) return null;
        try {
            File base = canonical(shareDir);
            File f = canonical(new File(base, cleaned));
            if (isUnder(f, base)) return null;
            return f;
        } catch (Throwable t) {
            return null;
        }
    }

    private void receiveUpload(String rel, byte[] body, long offset, long total, boolean last) {
        try {
            File f = uploadTarget(rel);
            if (f == null) return;
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            boolean append = offset > 0 && f.exists();
            try (FileOutputStream fos = new FileOutputStream(f, append)) { fos.write(body); }
            final long received = f.length();
            final String fileName = f.getName();
            final String relPath = rel == null ? fileName : rel.replace('\\', '/');
            main.post(() -> {
                status("正在接收：" + relPath + " · " + formatBytes(received)
                        + (total > 0 ? " / " + formatBytes(total) : ""));
                try { callback.onFileIncoming(relPath, received, total); } catch (Throwable ignored) { }
                
                if (last || (offset == 0 && body.length < 4 * 1024 * 1024)) {
                    try { callback.onFileReceived(relPath, total > 0 ? total : received); }
                    catch (Throwable ignored) { }
                }
            });
        } catch (Throwable ignored) { }
    }

    private static String formatBytes(long n) {
        if (n < 1024) return n + " B";
        if (n < 1024 * 1024) return String.format(Locale.CHINA, "%.1f KB", n / 1024.0);
        return String.format(Locale.CHINA, "%.1f MB", n / 1024.0 / 1024.0);
    }

    

                                        
    public void startPrepareService() {
        try {
            Intent i = new Intent(ctx, LanPrepareService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Throwable ignored) { }
    }

    public void stopPrepareService() {
        try { ctx.stopService(new Intent(ctx, LanPrepareService.class)); } catch (Throwable ignored) { }
    }

                                                                      
    public boolean startProjection(int resultCode, Intent data) {
        try {
            Intent i = new Intent(ctx, LanScreenService.class);
            i.putExtra(LanScreenService.EXTRA_CODE, resultCode);
            i.putExtra(LanScreenService.EXTRA_DATA, data);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i);
            else ctx.startService(i);
            status("屏幕共享已开启，电脑可查看并控制本手机");
            return true;
        } catch (Throwable t) {
            stopPrepareService();
            status("屏幕共享开启失败：" + t.getMessage());
            return false;
        }
    }

    public void stopProjectionService() {
        try { ctx.stopService(new Intent(ctx, LanScreenService.class)); } catch (Throwable ignored) { }
    }

                                
    public boolean isControlActiveFor(String id) {
        return id != null && !id.isEmpty() && id.equals(activeControllerId) && activeControlCid != null;
    }

                                         
    public boolean hasControlRequest(String cid) {
        return cid != null && controlRequests.containsKey(cid);
    }

                                  
    public void decideControl(String cid, boolean accept) {
        ControlRequest req = controlRequests.get(cid);
        if (req == null) return;
        controlAnswers.put(cid, accept);
        if (!accept) {
            controlRequests.remove(cid);
            status("已拒绝 " + req.name + " 的远控申请");
        }
    }

                                 
    public boolean approveControl(String cid) {
        ControlRequest req = controlRequests.remove(cid);
        if (req == null) return false;
        controlAnswers.put(cid, true);
        activeControlCid = cid;
        activeControllerId = req.id;
        status("已允许 " + req.name + " 查看并控制本机");
        return true;
    }

    private void clearControlState() {
        activeControlCid = null;
        activeControllerId = null;
        controlRequests.clear();
        controlAnswers.clear();
    }

                                    
    private synchronized boolean pairRateAllowed(String ip) {
        if (ip == null || ip.isEmpty()) return false;
        long now = System.currentTimeMillis();
        long[] old = pairRate.get(ip);
        if (old == null || now - old[1] > 10000) {
            pairRate.put(ip, new long[]{1, now});
            return true;
        }
        old[0]++;
        return old[0] <= 6;
    }

                                                           
    private void notePeerAlive(String peerId) {
        if (peerId != null && peerId.equals(connectedPeerId))
            peerClaimsMeAt = System.currentTimeMillis();
    }

     
                                                   
                                            
                                                                
     
    private void serveScreenStream(OutputStream out, String controllerId, String quality, String fpsParam) {
        LanScreenService.beginStream();
        try {
            
            int fps = LanCore.normalizeFps(parseInt(fpsParam, LanCore.FPS_60));
            LanScreenService.setProfile(quality, fps);
            String head = """
                    HTTP/1.1 200 OK\r
                    Content-Type: application/octet-stream\r
                    Cache-Control: no-store\r
                    Connection: close\r
                    \r
                    """;
            out.write(head.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            long lastSeq = -1;
            long lastSentAt = 0;
            byte[] lenBuf = new byte[4];
            int frameInterval = Math.max(4, 1000 / fps);
            long pollMs = Math.max(2, Math.min(8, frameInterval / 4));
            while (running && remoteEnabled && isControlActiveFor(controllerId)) {
                notePeerAlive(controllerId);
                LanScreenService.Frame frame = LanScreenService.isProjecting()
                        ? LanScreenService.acquireFrame() : null;
                if (frame != null) {
                    try {
                        long now = System.currentTimeMillis();
                        boolean fresh = frame.seq != lastSeq;
                        boolean keepAlive = now - lastSentAt >= 1000;
                        boolean paced = lastSentAt == 0 || now - lastSentAt >= frameInterval;
                        if ((fresh || keepAlive) && paced) {
                            int n = frame.length;
                            lenBuf[0] = (byte) (n >>> 24);
                            lenBuf[1] = (byte) (n >>> 16);
                            lenBuf[2] = (byte) (n >>> 8);
                            lenBuf[3] = (byte) n;
                            out.write(lenBuf);
                            out.write(frame.data, 0, n);
                            out.flush();
                            lastSeq = frame.seq;
                            lastSentAt = now;
                        }
                    } finally {
                        LanScreenService.releaseFrame();
                    }
                }
                sleep(pollMs);
            }
        } catch (Throwable ignored) {
        } finally {
            LanScreenService.endStream();
        }
    }

     
                                                             
                                                               
     
    private boolean serveScreenH264(OutputStream out, String controllerId, String quality, String fpsParam) {
        LanScreenService.beginStream();
        LanH264Encoder encoder = null;
        boolean started = false;
        try {
            int fps = LanCore.normalizeFps(parseInt(fpsParam, LanCore.FPS_60));
            encoder = LanScreenService.startH264(quality, fps);
            if (encoder == null) return false;
            byte[] cfg = encoder.awaitConfig(100);
            int w = encoder.width();
            int h = encoder.height();
            String head = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: application/octet-stream\r\n"
                    + "X-VSP-Codec: h264\r\n"
                    + "X-VSP-Width: " + w + "\r\n"
                    + "X-VSP-Height: " + h + "\r\n"
                    + "Cache-Control: no-store\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            started = true;

            byte[] lenBuf = new byte[4];
            if (cfg != null && cfg.length > 0)
                writeH264Packet(out, lenBuf, 2, cfg, cfg.length);

            while (running && remoteEnabled && isControlActiveFor(controllerId)) {
                notePeerAlive(controllerId);
                LanH264Encoder.Frame frame = encoder.poll(8);
                if (frame == null) continue;
                int flags = frame.keyframe ? 1 : 0;
                long before = System.nanoTime();
                writeH264Packet(out, lenBuf, flags, frame.data, frame.length);
                long elapsed = System.nanoTime() - before;
                encoder.noteWrite(frame.length, elapsed);
            }
        } catch (Throwable ignored) {
        } finally {
            if (encoder != null) {
                try { LanScreenService.stopH264(encoder); } catch (Throwable ignored) { }
            }
            LanScreenService.endStream();
        }
        return started;
    }

    private static void writeH264Packet(OutputStream out, byte[] lenBuf, int flags, byte[] data, int length)
            throws java.io.IOException {
        lenBuf[0] = (byte) (length >>> 24);
        lenBuf[1] = (byte) (length >>> 16);
        lenBuf[2] = (byte) (length >>> 8);
        lenBuf[3] = (byte) length;
        out.write(lenBuf);
        out.write(flags);
        out.write(data, 0, length);
        out.flush();
    }

    
    private volatile float inputDownX, inputDownY;
    private volatile boolean inputDown;

    private boolean applyInput(byte[] body) {
        LanAccessibilityService acc = LanAccessibilityService.getInstance();
        if (acc == null) return false;
        try {
            JSONObject o = new JSONObject(new String(body, StandardCharsets.UTF_8));
            String a = o.optString("a");
            DisplayMetrics dm = new DisplayMetrics();
            LanCore.fillRealDisplayMetrics(ctx, dm);
            switch (a) {
                case "tap" -> {
                    float x = (float) (o.getDouble("x") * dm.widthPixels);
                    float y = (float) (o.getDouble("y") * dm.heightPixels);
                    return acc.tap(x, y);
                }
                case "swipe" -> {
                    float x1 = (float) (o.getDouble("x1") * dm.widthPixels);
                    float y1 = (float) (o.getDouble("y1") * dm.heightPixels);
                    float x2 = (float) (o.getDouble("x2") * dm.widthPixels);
                    float y2 = (float) (o.getDouble("y2") * dm.heightPixels);
                    return acc.swipe(x1, y1, x2, y2);
                }
                case "down" -> {
                    inputDownX = (float) (o.getDouble("x") * dm.widthPixels);
                    inputDownY = (float) (o.getDouble("y") * dm.heightPixels);
                    inputDown = true;
                    return true;
                }
                case "move" -> {
                    
                    return true;
                    
                }
                case "up" -> {
                    float x = (float) (o.getDouble("x") * dm.widthPixels);
                    float y = (float) (o.getDouble("y") * dm.heightPixels);
                    boolean wasDown = inputDown;
                    inputDown = false;
                    if (!wasDown) return true;
                    float dx = x - inputDownX, dy = y - inputDownY;
                    float threshold = dm.widthPixels * 0.02f;
                    if (dx * dx + dy * dy > threshold * threshold)
                        return acc.swipe(inputDownX, inputDownY, x, y);
                    return acc.tap(x, y);
                }
                case "key" -> {
                    return acc.key(o.optString("k"));
                }
                case "text" -> {
                    return acc.typeText(o.optString("t"));
                }
            }
        } catch (Throwable ignored) { }
        return false;
    }

    

    

                                    
    public boolean requestPair(Device d) {
        try {
            Map<String, String> p = new HashMap<>();
            p.put("dn", deviceName); p.put("t", "android");
            p.put("p", String.valueOf(HTTP_PORT));
            String myIp = preferredLocalIp();
            
            if (myIp != null) p.put("ip", myIp);
            for (int i = 0; i < 3; i++) {
                String r = nullToEmpty(httpGetRaw(signedUrl(d, "/pair", p, "GET", null))).trim();
                if (r.startsWith("ok:")) sessionKeys.put(d.id, r.substring(3).trim());
                
                if (r.equals("ok") || r.startsWith("ok:") || r.equals("wait")) return true;
                sleep(500);
            }
            return false;
        } catch (Throwable t) { return false; }
    }

                                                  
    public String pollPair(Device d) {
        try {
            String r = nullToEmpty(httpGetRaw(signedUrl(d, "/pair-result", null, "GET", null))).trim();
            if (r.startsWith("ok:")) sessionKeys.put(d.id, r.substring(3).trim());
            if ((r.equals("ok") || r.startsWith("ok:")) && !isConnectedTo(d.id)) setConnected(d);
            return r.startsWith("ok:") ? "ok" : r;
        } catch (Throwable t) { return "wait"; }
    }

                                  
    public void decidePair(String reqId, boolean accept) {
        PairRequest req = pairRequests.get(reqId);
        if (req == null) return;
        pairRequests.remove(reqId);
        pairAnswers.put(reqId, accept);
        pairAnswerTimes.put(reqId, System.currentTimeMillis());
        if (accept) {
            sessionKeys.put(reqId, java.util.UUID.randomUUID().toString().replace("-", ""));
            String display = req.name.isEmpty() ? req.ip : req.name;
            Device d = devices.get(req.id);
            if (d == null) {
                d = new Device(req.id, display, req.kind, req.ip, req.port);
                devices.put(req.id, d);
            } else {
                d.name = display;
                d.kind = req.kind; d.ip = req.ip; d.port = req.port;
                d.lastSeen = System.currentTimeMillis();
            }
            setConnected(d);
            changed();
        }
    }

                            
    public void disconnect() {
        Device d = connectedPeer;
        final String oldId = connectedPeerId;
        if (d == null && connectedPeerId != null) d = devices.get(connectedPeerId);
        
        
        clearConnected();
        final Device target = d;
        pool.execute(() -> {
            if (target != null) {
                
                for (int i = 0; i < 3; i++) {
                    try {
                        httpGetRaw(signedUrl(target, "/unpair", null, "GET", null));
                        break;
                    } catch (Throwable ignored) {
                        sleep(300);
                    }
                }
            }
            if (oldId != null) revokePeerSession(oldId);
        });
    }

    private void setConnected(Device d) {
        boolean peerChanged;
        synchronized (connLock) {
            peerChanged = connectedPeerId != null && !connectedPeerId.equals(d.id);
            connectedPeerId = d.id; connectedPeer = d;
        }
        peerClaimsMeAt = System.currentTimeMillis();
        
        if (peerChanged) {
            boolean wasControlling = activeControlCid != null;
            clearControlState();
            if (wasControlling) stopProjectionService();
        }
        syncDeviceFlags();
        try { callback.onConnectionChanged(); } catch (Throwable ignored) { }
    }

    private void clearConnected() { clearConnected(false); }

    private void clearConnected(boolean revoke) {
        boolean changed;
        String oldPeerId;
        synchronized (connLock) {
            oldPeerId = connectedPeerId;
            changed = oldPeerId != null;
            connectedPeerId = null;
            connectedPeer = null;
        }
        peerClaimsMeAt = 0;
        
        
        if (oldPeerId != null) {
            pairAnswers.remove(oldPeerId);
            pairAnswerTimes.remove(oldPeerId);
            pairAnswerIps.remove(oldPeerId);
            pairRequests.remove(oldPeerId);
            
            
            if (revoke) sessionKeys.remove(oldPeerId);
        }
        
        boolean wasControlling = activeControlCid != null;
        clearControlState();
        if (wasControlling) stopProjectionService();
        syncDeviceFlags();
        if (changed) { try { callback.onConnectionChanged(); } catch (Throwable ignored) { } }
    }

    private void revokePeerSession(String peerId) {
        sessionKeys.remove(peerId);
        pairAnswers.remove(peerId);
        pairAnswerTimes.remove(peerId);
        pairAnswerIps.remove(peerId);
        pairRequests.remove(peerId);
        controlRequests.clear();
        controlAnswers.clear();
    }

    private void syncDeviceFlags() {
        for (Device d : devices.values()) d.connected = d.id.equals(connectedPeerId);
        Device peer = connectedPeer;
        if (peer != null) peer.connected = true;
        try { callback.onDevicesChanged(); } catch (Throwable ignored) { }
    }

                                                    
    public void cancelTransfer() { transferCancelled = true; }

    public void resetTransferCancel() { transferCancelled = false; }

    public boolean isTransferCancelled() { return transferCancelled; }

                                       
    public long ping(Device d) {
        if (d == null) return -1;
        long start = System.nanoTime();
        try {
            String r = httpGetRaw(signedUrl(d, "/ping", null, "GET", null));
            if (r != null && r.trim().startsWith("pong")) {
                return Math.max(1L, (System.nanoTime() - start) / 1000000L);
            }
        } catch (Throwable ignored) { }
        return -1;
    }

                                         
    public List<FileEntry> listRemote(Device d, String dirB64) {
        try {
            List<FileEntry> list = new ArrayList<>();
            Map<String, String> p = new HashMap<>();
            p.put("dir", nullToEmpty(dirB64));
            String json = httpGetRaw(signedUrl(d, "/files", p, "GET", null));
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                list.add(new FileEntry(o.getString("name"), o.getString("path"),
                        o.getBoolean("dir"), o.optLong("size")));
            }
            return list;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public boolean download(Device d, FileEntry e, File local, ProgressListener progress) {
        RawHttpResponse r = null;
        try {
            Map<String, String> p = new HashMap<>();
            p.put("path", e.path);
            long have = local.exists() ? local.length() : 0;
            Map<String, String> headers = new HashMap<>();
            if (have > 0) headers.put("Range", "bytes=" + have + "-");
            r = rawHttpRequest(signedUrl(d, "/dl", p, "GET", null), "GET", null, headers, 15000, 30000);
            if (r == null || (r.code != 200 && r.code != 206)) return false;
            boolean append = have > 0 && r.code == 206;
            long total = (r.contentLength >= 0 ? r.contentLength : 0) + (append ? have : 0);
            try (InputStream in = r.body; FileOutputStream fos = new FileOutputStream(local, append)) {
                byte[] buf = new byte[16384];
                long read = append ? have : 0; int n;
                while ((n = in.read(buf)) > 0) {
                    if (transferCancelled) return false;
                    fos.write(buf, 0, n); read += n;
                    if (progress != null && total > 0) progress.onProgress((double) read / total);
                }
            }
            return true;
        } catch (Throwable ignored) { return false; }
        finally { if (r != null) r.close(); }
    }

                                       
    public boolean upload(Device d, File local, final ProgressListener progress) {
        return upload(d, local, null, progress);
    }

                                     
    public boolean upload(Device d, File local, String remoteRel, final ProgressListener progress) {
        java.io.InputStream in = null;
        try {
            final String rel = uploadRel(remoteRel, local);
            final long size = local.length();
            long have = remoteUploaded(d, rel);
            if (have < 0 || have > size) have = 0;
            if (size > 0 && have == size) {
                if (progress != null) progress.onProgress(1.0);
                return true;
            }
            final int chunk = 4 * 1024 * 1024;
            
            if (size == 0) {
                byte[] empty = new byte[0];
                Map<String, String> p = new HashMap<>();
                p.put("name", encode(rel));
                p.put("off", "0");
                p.put("size", "0");
                p.put("last", "1");
                boolean ok = httpPostUrl(signedUrl(d, "/ul", p, "POST", empty), empty);
                if (ok && progress != null) progress.onProgress(1.0);
                return ok;
            }
            in = new java.io.FileInputStream(local);
            long off = 0;
            while (off < have) {
                long skipped = in.skip(have - off);
                if (skipped <= 0) break;
                off += skipped;
            }
            long done = off;
            byte[] buf = new byte[chunk];
            int n;
            while (done < size) {
                if (transferCancelled) return false;
                n = in.read(buf);
                if (n <= 0) break;
                byte[] piece = new byte[n];
                System.arraycopy(buf, 0, piece, 0, n);
                boolean last = done + n >= size;
                Map<String, String> p = new HashMap<>();
                p.put("name", encode(rel));
                p.put("off", String.valueOf(done));
                p.put("size", String.valueOf(size));
                if (last) p.put("last", "1");
                if (!httpPostUrl(signedUrl(d, "/ul", p, "POST", piece), piece)) return false;
                done += n;
                if (progress != null) progress.onProgress(size > 0 ? (double) done / size : 1.0);
            }
            return done >= size;
        } catch (Throwable ignored) { return false; }
        finally { if (in != null) try { in.close(); } catch (Throwable ignored) { } }
    }

                                     
    private static String uploadRel(String remoteRel, File local) {
        String rel = remoteRel == null ? "" : remoteRel.trim();
        if (rel.isEmpty()) return local.getName();
        rel = rel.replace('\\', '/');
        while (rel.startsWith("/")) rel = rel.substring(1);
        if (rel.isEmpty() || rel.contains("..")) return local.getName();
        return rel;
    }

                                         
    private long remoteUploaded(Device d, String rel) {
        try {
            Map<String, String> p = new HashMap<>();
            p.put("name", encode(rel));
            String r = nullToEmpty(httpGetRaw(signedUrl(d, "/ul-stat", p, "GET", null))).trim();
            return parseLong(r);
        } catch (Throwable t) { return 0; }
    }

                                     
    public ControlSession requestControl(Device d) {
        try {
            String cid = java.util.UUID.randomUUID().toString().replace("-", "");
            Map<String, String> p = new HashMap<>();
            p.put("cid", cid); p.put("dn", deviceName); p.put("t", "android");
            String myIp = preferredLocalIp();
            if (myIp != null) p.put("ip", myIp);
            p.put("p", String.valueOf(HTTP_PORT));
            String r = nullToEmpty(httpGetRaw(signedUrl(d, "/control-request", p, "GET", null))).trim();
            if (r.isEmpty()) return null;
            return new ControlSession(cid, r);
        } catch (Throwable t) { return null; }
    }

                             
    public String pollControl(Device d, String cid) {
        try {
            Map<String, String> p = new HashMap<>();
            p.put("cid", cid);
            String r = nullToEmpty(httpGetRaw(signedUrl(d, "/control-result", p, "GET", null))).trim();
            return r.isEmpty() ? "wait" : r;
        } catch (Throwable t) { return "wait"; }
    }

                             
    public void stopControl(Device d, String cid) {
        if (d == null || cid == null) return;
        try {
            Map<String, String> p = new HashMap<>();
            p.put("cid", cid);
            httpGetRaw(signedUrl(d, "/control-stop", p, "GET", null));
        } catch (Throwable ignored) { }
    }

    public byte[] screen(Device d) {
        return screen(d, QUALITY_MEDIUM, FPS_60);
    }

                                                   
    public String requestSync(Device d, String snapshotJson) {
        if (d == null || snapshotJson == null || !isConnectedTo(d.id)) return null;
        try {
            byte[] body = snapshotJson.getBytes(StandardCharsets.UTF_8);
            return httpPostRaw(signedUrl(d, "/sync", null, "POST", body), body);
        } catch (Throwable t) { return null; }
    }

                              
    public String screens(Device d) {
        try {
            return nullToEmpty(httpGetRaw(signedUrl(d, "/screens", null, "GET", null)));
        } catch (Throwable t) { return ""; }
    }

    public byte[] screen(Device d, String quality) {
        return screen(d, quality, FPS_60);
    }

    public byte[] screen(Device d, String quality, int fps) {
        try {
            Map<String, String> p = new HashMap<>();
            p.put("q", normalizeQuality(quality));
            p.put("fps", String.valueOf(normalizeFps(fps)));
            return httpGetBytes(signedUrl(d, "/screen", p, "GET", null));
        } catch (Throwable t) { return null; }
    }

                                                    
    public static final class AudioStream {
        private final Socket socket;
        private final InputStream in;
        private final int rate;
        private final int channels;
        private final int frameSamples;
        private final Runnable onPacket;

        AudioStream(Socket socket, InputStream in, int rate, int channels, int frameSamples,
                    Runnable onPacket) {
            this.socket = socket;
            this.in = in;
            this.rate = rate;
            this.channels = channels;
            this.frameSamples = frameSamples;
            this.onPacket = onPacket;
        }

        public int sampleRate() { return rate; }

        public int channels() { return channels; }

        public int frameSamples() { return frameSamples; }

        public byte[] readFrame() {
            try {
                byte[] len = new byte[4];
                if (!readFully(in, len)) return null;
                int n = ((len[0] & 0xff) << 24) | ((len[1] & 0xff) << 16)
                        | ((len[2] & 0xff) << 8) | (len[3] & 0xff);
                if (n <= 0 || n > 8192) return null;
                byte[] frame = new byte[n];
                if (!readFully(in, frame)) return null;
                Runnable cb = onPacket;
                if (cb != null) { try { cb.run(); } catch (Throwable ignored) { } }
                return frame;
            } catch (Throwable t) {
                return null;
            }
        }

        public void close() {
            try { socket.close(); } catch (Throwable ignored) { }
        }
    }

                                             
    public static final class ScreenStream {
        private final Socket socket;
        private final InputStream in;
        private final Runnable onFrame;
        ScreenStream(Socket socket, InputStream in, Runnable onFrame) {
            this.socket = socket;
            this.in = in;
            this.onFrame = onFrame;
        }

                                        
        public byte[] readFrame() {
            try {
                byte[] len = new byte[4];
                if (!readFully(in, len)) return null;
                int n = ((len[0] & 0xff) << 24) | ((len[1] & 0xff) << 16)
                        | ((len[2] & 0xff) << 8) | (len[3] & 0xff);
                if (n <= 0 || n > 8 * 1024 * 1024) return null;
                byte[] frame = new byte[n];
                if (!readFully(in, frame)) return null;
                Runnable cb = onFrame;
                if (cb != null) { try { cb.run(); } catch (Throwable ignored) { } }
                return frame;
            } catch (Throwable t) {
                return null;
            }
        }

        public void close() {
            try { socket.close(); } catch (Throwable ignored) { }
        }
    }

                                                                 
    public static final class ScreenH264Stream {
        private final Socket socket;
        private final InputStream in;
        private final int width;
        private final int height;
        private final Runnable onAlive;
        private final H264Packet packet = new H264Packet();
        private final byte[] head = new byte[5];
        private byte[] payload = new byte[128 * 1024];

        ScreenH264Stream(Socket socket, InputStream in, int width, int height, Runnable onAlive) {
            this.socket = socket;
            this.in = in;
            this.width = width;
            this.height = height;
            this.onAlive = onAlive;
        }

        public int width() { return width; }

        public int height() { return height; }

         
                                                    
                                           
                                                        
         
        public H264Packet readPacket() {
            try {
                if (!readFully(in, head, 5)) return null;
                int n = ((head[0] & 0xff) << 24) | ((head[1] & 0xff) << 16)
                        | ((head[2] & 0xff) << 8) | (head[3] & 0xff);
                if (n <= 0 || n > 16 * 1024 * 1024) return null;
                if (payload.length < n) {
                    payload = new byte[Math.max(n, Math.min(16 * 1024 * 1024, payload.length * 2))];
                }
                if (!readFully(in, payload, n)) return null;
                Runnable cb = onAlive;
                if (cb != null) { try { cb.run(); } catch (Throwable ignored) { } }
                packet.data = payload;
                packet.length = n;
                packet.flags = head[4] & 0xff;
                packet.keyframe = (packet.flags & 1) != 0;
                packet.config = (packet.flags & 2) != 0;
                return packet;
            } catch (Throwable t) {
                return null;
            }
        }

        public void close() {
            try { socket.close(); } catch (Throwable ignored) { }
        }
    }

    public static final class H264Packet {
        public byte[] data;
        public int length;
        public int flags;
        public boolean keyframe;
        public boolean config;
    }

    public ScreenH264Stream openScreenH264Stream(Device d) {
        return openScreenH264Stream(d, QUALITY_MEDIUM, FPS_60);
    }

    public ScreenH264Stream openScreenH264Stream(Device d, String quality, int fps) {
        Socket s = null;
        try {
            Map<String, String> p = new HashMap<>();
            p.put("q", normalizeQuality(quality));
            p.put("fps", String.valueOf(normalizeFps(fps)));
            java.net.URL u = new java.net.URL(signedUrl(d, "/screen-h264", p, "GET", null));
            int port = u.getPort() > 0 ? u.getPort() : 80;
            s = new Socket();
            s.setTcpNoDelay(true);
            
            try { s.setReceiveBufferSize(1024 * 1024); } catch (Throwable ignored) { }
            s.connect(new java.net.InetSocketAddress(u.getHost(), port), 5000);
            s.setSoTimeout(15000);
            String req = "GET " + u.getFile() + " HTTP/1.1\r\nHost: " + u.getHost()
                    + "\r\nConnection: close\r\n\r\n";
            OutputStream os = s.getOutputStream();
            os.write(req.getBytes(StandardCharsets.ISO_8859_1));
            os.flush();
            InputStream in = s.getInputStream();
            String status = readLine(in);
            if (status == null || !status.contains(" 200")) {
                try { s.close(); } catch (Throwable ignored) { }
                return null;
            }
            int w = 0, h = 0;
            boolean codecH264 = false;
            while (true) {
                String line = readLine(in);
                if (line == null || line.isEmpty()) break;
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String key = line.substring(0, colon).trim();
                String val = line.substring(colon + 1).trim();
                if ("X-VSP-Width".equalsIgnoreCase(key)) w = parseInt(val, 0);
                else if ("X-VSP-Height".equalsIgnoreCase(key)) h = parseInt(val, 0);
                else if ("X-VSP-Codec".equalsIgnoreCase(key))
                    codecH264 = "h264".equalsIgnoreCase(val);
            }
            if (!codecH264 || w <= 0 || h <= 0) {
                try { s.close(); } catch (Throwable ignored) { }
                return null;
            }
            return new ScreenH264Stream(s, in, w, h, () -> notePeerAlive(d.id));
        } catch (Throwable t) {
            try { if (s != null) s.close(); } catch (Throwable ignored) { }
            return null;
        }
    }

    public ScreenStream openScreenStream(Device d) {
        return openScreenStream(d, QUALITY_MEDIUM, FPS_60);
    }

    public ScreenStream openScreenStream(Device d, String quality) {
        return openScreenStream(d, quality, FPS_60);
    }

    public ScreenStream openScreenStream(Device d, String quality, int fps) {
        Socket s = null;
        try {
            Map<String, String> p = new HashMap<>();
            p.put("q", normalizeQuality(quality));
            p.put("fps", String.valueOf(normalizeFps(fps)));
            java.net.URL u = new java.net.URL(signedUrl(d, "/screen-stream", p, "GET", null));
            int port = u.getPort() > 0 ? u.getPort() : 80;
            s = new Socket();
            s.setTcpNoDelay(true);
            
            try { s.setReceiveBufferSize(1024 * 1024); } catch (Throwable ignored) { }
            s.connect(new java.net.InetSocketAddress(u.getHost(), port), 5000);
            s.setSoTimeout(15000);
            String req = "GET " + u.getFile() + " HTTP/1.1\r\nHost: " + u.getHost()
                    + "\r\nConnection: close\r\n\r\n";
            OutputStream os = s.getOutputStream();
            os.write(req.getBytes(StandardCharsets.ISO_8859_1));
            os.flush();
            InputStream in = s.getInputStream();
            String status = readLine(in);
            if (status == null || !status.contains(" 200")) {
                try { s.close(); } catch (Throwable ignored) { }
                return null;
            }
            
            while (true) {
                String line = readLine(in);
                if (line == null || line.isEmpty()) break;
            }
            return new ScreenStream(s, in, () -> notePeerAlive(d.id));
        } catch (Throwable t) {
            try { if (s != null) s.close(); } catch (Throwable ignored) { }
            return null;
        }
    }

    public AudioStream openAudioStream(Device d) {
        Socket s = null;
        try {
            java.net.URL u = new java.net.URL(signedUrl(d, "/audio-stream", null, "GET", null));
            int port = u.getPort() > 0 ? u.getPort() : 80;
            s = new Socket();
            s.setTcpNoDelay(true);
            try { s.setReceiveBufferSize(256 * 1024); } catch (Throwable ignored) { }
            s.connect(new java.net.InetSocketAddress(u.getHost(), port), 5000);
            s.setSoTimeout(8000);
            String req = "GET " + u.getFile() + " HTTP/1.1\r\nHost: " + u.getHost()
                    + "\r\nConnection: close\r\n\r\n";
            OutputStream os = s.getOutputStream();
            os.write(req.getBytes(StandardCharsets.ISO_8859_1));
            os.flush();
            InputStream in = s.getInputStream();
            String status = readLine(in);
            if (status == null || !status.contains(" 200")) {
                try { s.close(); } catch (Throwable ignored) { }
                return null;
            }
            String codec = "";
            int rate = 48000, channels = 2, frame = 960;
            while (true) {
                String line = readLine(in);
                if (line == null || line.isEmpty()) break;
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String key = line.substring(0, colon).trim();
                String val = line.substring(colon + 1).trim();
                if ("X-VSP-Audio-Codec".equalsIgnoreCase(key)) codec = val;
                else if ("X-VSP-Audio-Rate".equalsIgnoreCase(key)) rate = parseInt(val, 48000);
                else if ("X-VSP-Audio-Channels".equalsIgnoreCase(key)) channels = parseInt(val, 2);
                else if ("X-VSP-Audio-Frame".equalsIgnoreCase(key)) frame = parseInt(val, 960);
            }
            if (!"opus".equalsIgnoreCase(codec) || rate <= 0 || channels <= 0 || frame <= 0) {
                try { s.close(); } catch (Throwable ignored) { }
                return null;
            }
            s.setSoTimeout(15000);
            return new AudioStream(s, in, rate, channels, frame, () -> notePeerAlive(d.id));
        } catch (Throwable t) {
            try { if (s != null) s.close(); } catch (Throwable ignored) { }
            return null;
        }
    }

    private static boolean readFully(InputStream in, byte[] buf) throws java.io.IOException {
        return readFully(in, buf, buf.length);
    }

    private static boolean readFully(InputStream in, byte[] buf, int length) throws java.io.IOException {
        int off = 0;
        while (off < length) {
            int n = in.read(buf, off, length - off);
            if (n <= 0) return false;
            off += n;
        }
        return true;
    }

    public boolean input(Device d, JSONObject payload) {
        byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
        
        return httpPostUrl(signedUrl(d, "/input", null, "POST", body), body, 4000);
    }

    public interface ProgressListener { void onProgress(double p); }

    private String base(Device d) { return "http://" + d.ip + ":" + d.port; }

    
                                
                                                                 
                                             
                                                   
                                                  
     
    private static final class RawHttpResponse {
        final int code;
        final InputStream body;
        final long contentLength;
        private final Socket socket;

        RawHttpResponse(Socket socket, int code, InputStream body, long contentLength) {
            this.socket = socket;
            this.code = code;
            this.body = body;
            this.contentLength = contentLength;
        }

        void close() {
            try { socket.close(); } catch (Throwable ignored) { }
        }
    }

    private static final class LimitedInputStream extends InputStream {
        private final InputStream in;
        private long remaining;
        LimitedInputStream(InputStream in, long limit) { this.in = in; this.remaining = limit; }
        @Override public int read() throws java.io.IOException {
            if (remaining <= 0) return -1;
            int b = in.read();
            if (b >= 0) remaining--;
            return b;
        }
        @Override public int read(byte[] b, int off, int len) throws java.io.IOException {
            if (remaining <= 0) return -1;
            int n = in.read(b, off, (int) Math.min(len, remaining));
            if (n > 0) remaining -= n;
            return n;
        }
    }

    private static final class ChunkedInputStream extends InputStream {
        private final InputStream in;
        private long remaining;
        private boolean eof;
        ChunkedInputStream(InputStream in) { this.in = in; }
        private void ensureChunk() throws java.io.IOException {
            if (eof || remaining > 0) return;
            String line = readLine(in);
            if (line == null) { eof = true; return; }
            int semi = line.indexOf(';');
            String hex = (semi >= 0 ? line.substring(0, semi) : line).trim();
            try {
                remaining = Long.parseLong(hex, 16);
            } catch (Throwable t) {
                throw new java.io.IOException("bad chunk size");
            }
            if (remaining <= 0) {
                eof = true;
                
                while (true) {
                    String trailer = readLine(in);
                    if (trailer == null || trailer.isEmpty()) break;
                }
            }
        }
        @Override public int read() throws java.io.IOException {
            ensureChunk();
            if (eof) return -1;
            int b = in.read();
            if (b >= 0) {
                remaining--;
                if (remaining == 0) { readLine(in); }
            }
            return b;
        }
        @Override public int read(byte[] b, int off, int len) throws java.io.IOException {
            ensureChunk();
            if (eof) return -1;
            int n = in.read(b, off, (int) Math.min(len, remaining));
            if (n > 0) {
                remaining -= n;
                if (remaining == 0) { readLine(in); }
            }
            return n;
        }
    }

    private static RawHttpResponse rawHttpRequest(String url, String method, byte[] body,
                                                  Map<String, String> headers,
                                                  int connectTimeout, int readTimeout) throws Exception {
        java.net.URL u = new java.net.URL(url);
        if (!"http".equalsIgnoreCase(u.getProtocol())) return null;
        String host = u.getHost();
        if (host == null || !(isPrivate(host) || isLoopback(host) || "localhost".equalsIgnoreCase(host)))
            return null;
        int port = u.getPort() > 0 ? u.getPort() : 80;
        String path = u.getFile();
        if (path == null || path.isEmpty()) path = "/";
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), Math.max(1, connectTimeout));
            s.setSoTimeout(Math.max(1, readTimeout));
            OutputStream out = s.getOutputStream();
            StringBuilder req = new StringBuilder();
            req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(host).append(':').append(port).append("\r\n");
            req.append("Connection: close\r\n");
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet())
                    req.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
            if (body != null)
                req.append("Content-Length: ").append(body.length).append("\r\n");
            req.append("\r\n");
            out.write(req.toString().getBytes(StandardCharsets.ISO_8859_1));
            if (body != null && body.length > 0) out.write(body);
            out.flush();

            InputStream in = s.getInputStream();
            String status = readLine(in);
            if (status == null) throw new java.io.IOException("empty response");
            int sp = status.indexOf(' ');
            int code = 0;
            if (sp >= 0) {
                String rest = status.substring(sp + 1).trim();
                int sp2 = rest.indexOf(' ');
                code = parseInt(sp2 >= 0 ? rest.substring(0, sp2) : rest, 0);
            }
            long contentLength = -1L;
            boolean chunked = false;
            while (true) {
                String line = readLine(in);
                if (line == null || line.isEmpty()) break;
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String key = line.substring(0, colon).trim();
                String val = line.substring(colon + 1).trim();
                if ("Content-Length".equalsIgnoreCase(key)) {
                    try { contentLength = Long.parseLong(val); } catch (Throwable ignored) { }
                } else if ("Transfer-Encoding".equalsIgnoreCase(key)
                        && val.toLowerCase(Locale.ROOT).contains("chunked")) {
                    chunked = true;
                }
            }
            InputStream bodyStream = in;
            if (chunked) bodyStream = new ChunkedInputStream(in);
            else if (contentLength >= 0) bodyStream = new LimitedInputStream(in, contentLength);
            return new RawHttpResponse(s, code, bodyStream, contentLength);
        } catch (Throwable t) {
            try { s.close(); } catch (Throwable ignored) { }
            throw t;
        }
    }

    private String httpGetRaw(String url) {
        RawHttpResponse r = null;
        try {
            r = rawHttpRequest(url, "GET", null, null, 8000, 8000);
            if (r == null || r.code < 200 || r.code >= 300) return "";
            return new String(readAll(r.body), StandardCharsets.UTF_8);
        } catch (Throwable ignored) { return ""; }
        finally { if (r != null) r.close(); }
    }

    private byte[] httpGetBytes(String url) {
        RawHttpResponse r = null;
        try {
            r = rawHttpRequest(url, "GET", null, null, 8000, 8000);
            if (r == null || r.code < 200 || r.code >= 300) return null;
            return readAll(r.body);
        } catch (Throwable ignored) { return null; }
        finally { if (r != null) r.close(); }
    }

    private boolean httpPostUrl(String url, byte[] body) {
        return httpPostUrl(url, body, 30000);
    }

    private boolean httpPostUrl(String url, byte[] body, int readTimeout) {
        RawHttpResponse r = null;
        try {
            Map<String, String> headers = new HashMap<>();
            headers.put("Content-Type", "application/octet-stream");
            r = rawHttpRequest(url, "POST", body, headers, 8000, readTimeout);
            if (r == null) return false;
            
            try { readAll(r.body); } catch (Throwable ignored) { }
            return r.code == 200;
        } catch (Throwable ignored) { return false; }
        finally { if (r != null) r.close(); }
    }

                                               
    private String httpPostRaw(String url, byte[] body) {
        RawHttpResponse r = null;
        try {
            Map<String, String> headers = new HashMap<>();
            headers.put("Content-Type", "application/json; charset=utf-8");
            r = rawHttpRequest(url, "POST", body, headers, 8000, 15000);
            if (r == null || r.code != 200) return null;
            return new String(readAll(r.body), StandardCharsets.UTF_8);
        } catch (Throwable ignored) { return null; }
        finally { if (r != null) r.close(); }
    }

    

    private void status(String s) { if (callback != null) main.post(() -> callback.onStatus(s)); }
    private void changed() { if (callback != null) main.post(callback::onDevicesChanged); }

     
                                                       
                                                  
     
    private void startLanThread(String name, Runnable body) {
        Thread t = new Thread(() -> {
            try {
                body.run();
            } catch (Throwable e) {
                Log.e(TAG, name + " stopped", e);
            }
        }, name);
        t.setDaemon(true);
        t.start();
    }

    private static void sleep(long ms) { try { Thread.sleep(ms); } catch (Throwable ignored) { } }

    private static String readLine(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        boolean any = false;
        while ((c = in.read()) != -1) {
            any = true;
            if (c == '\n') break;
            if (c != '\r') b.write(c);
        }
        
        if (!any) return null;
        
        
        return new String(b.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384]; int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return b.toByteArray();
    }

    private static void respond(OutputStream out, int code, String type, byte[] body) throws java.io.IOException {
        respond(out, code, type, body, body.length);
    }

                                                  
    private static void respond(OutputStream out, int code, String type, byte[] body, int length)
            throws java.io.IOException {
        String reason = code == 200 ? "OK" : code == 403 ? "Forbidden" : code == 503 ? "Service Unavailable" : "Not Found";
        String head = "HTTP/1.1 " + code + " " + reason + "\r\nContent-Type: " + type
                + "\r\nContent-Length: " + length + "\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body, 0, length); out.flush();
    }

    private static boolean isEmulator() {
        return Build.FINGERPRINT.startsWith("generic")
                || Build.FINGERPRINT.contains("emulator")
                || Build.MODEL.contains("Emulator")
                || Build.MODEL.contains("sdk_gphone")
                || Build.HARDWARE.contains("goldfish")
                || Build.HARDWARE.contains("ranchu");
    }

    private static boolean isPrivate(String ip) {
        String[] b = ip.split("\\.");
        if (b.length != 4) return false;
        try {
            int a = Integer.parseInt(b[0]), c = Integer.parseInt(b[1]);
            if (a == 192 && c == 168) return true;
            if (a == 10) return true;
            if (a == 172 && c >= 16 && c <= 31) return true;
        } catch (Throwable ignored) { }
        return false;
    }

    private static boolean isLoopback(String ip) {
        return "127.0.0.1".equals(ip) || ip.startsWith("127.");
    }

    private void collectLocalIps() {
        localIps.clear();
        try {
            java.util.Enumeration<java.net.NetworkInterface> nis =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                java.util.Enumeration<InetAddress> addrs = nis.nextElement().getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    String host = hostOf(a);
                    if (a instanceof java.net.Inet4Address && isPrivate(host))
                        localIps.add(host);
                }
            }
        } catch (Throwable ignored) { }
        if (!"0.0.0.0".equals(localIp)) localIps.add(localIp);
    }

                                                     
    private String preferredLocalIp() {
        for (String ip : localIps) if (isPrivate(ip)) return ip;
        if (isPrivate(nullToEmpty(localIp))) return localIp;
        String fresh = findPrivateIp();
        return isPrivate(fresh) ? fresh : null;
    }

    private static String findPrivateIp() {
        try {
            java.util.Enumeration<java.net.NetworkInterface> nis = java.net.NetworkInterface.getNetworkInterfaces();
            while (nis.hasMoreElements()) {
                java.net.NetworkInterface ni = nis.nextElement();
                java.util.Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    String host = hostOf(a);
                    if (a instanceof java.net.Inet4Address && isPrivate(host))
                        return host;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "findPrivateIp: " + t.getMessage());
        }
        return "0.0.0.0";
    }

    private static File canonical(File f) throws java.io.IOException { return f.getCanonicalFile(); }
    private static boolean isUnder(File f, File root) {
        String fp = f.getAbsolutePath(), rp = root.getAbsolutePath();
        return !fp.equals(rp) && !fp.startsWith(rp + File.separator);
    }
    private String rel(File f) {
        String base = canonicalQuiet(shareDir).getAbsolutePath();
        String full = f.getAbsolutePath();
        return full.startsWith(base + File.separator) ? full.substring(base.length() + 1) : f.getName();
    }
    private static File canonicalQuiet(File f) { try { return f.getCanonicalFile(); } catch (Throwable t) { return f; } }

    private static String encode(String s) { return Base64.encodeToString(s.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP); }
    private static String decode(String s) {
        if (s == null || s.isEmpty()) return null;
        try { return new String(Base64.decode(s, Base64.DEFAULT), StandardCharsets.UTF_8); } catch (Throwable t) { return null; }
    }
    private static String nullToEmpty(String s) { return s == null ? "" : s; }
    private static String hostOf(java.net.InetAddress a) {
        return a == null ? "" : nullToEmpty(a.getHostAddress());
    }
    private static int parseInt(String s, int def) {
        try { return Integer.parseInt(s); } catch (Throwable t) { return def; }
    }

    private static long parseLong(String s) {
        try { return Long.parseLong(s); } catch (Throwable t) { return 0; }
    }
}
