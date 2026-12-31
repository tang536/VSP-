package com.vsp.app;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.util.Log;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

 
                                 
                                                         
                                          
 
public final class DlnaCast {
    private static final String TAG = "DlnaCast";
    private static final String SSDP_ADDR = "239.255.255.250";
    private static final int SSDP_PORT = 1900;
    private static final String DEFAULT_AVT = "urn:schemas-upnp-org:service:AVTransport:1";

    private DlnaCast() { }

    public static final class Renderer {
        public final String name;
        public final String location;
        public final String controlUrl;
        public final String serviceType;
        public final String host;

        Renderer(String name, String location, String controlUrl, String serviceType, String host) {
            this.name = name;
            this.location = location;
            this.controlUrl = controlUrl;
            this.serviceType = serviceType;
            this.host = host;
        }
    }

    public interface DiscoverCallback {
        void onDone(List<Renderer> devices, String error);
    }

                                           
    public static void discover(Context ctx, DiscoverCallback callback) {
        new Thread(() -> {
            List<Renderer> result = new ArrayList<>();
            String error = "";
            DatagramSocket sock = null;
            WifiManager.MulticastLock lock = null;
            try {
                try {
                    WifiManager wm = (WifiManager) ctx.getApplicationContext()
                            .getSystemService(Context.WIFI_SERVICE);
                    if (wm != null) {
                        lock = wm.createMulticastLock("vsp-dlna");
                        lock.setReferenceCounted(false);
                        lock.acquire();
                    }
                } catch (Throwable ignored) { }

                sock = new DatagramSocket();
                sock.setSoTimeout(300);
                String msearch = "M-SEARCH * HTTP/1.1\r\n"
                        + "HOST: " + SSDP_ADDR + ":" + SSDP_PORT + "\r\n"
                        + "MAN: \"ssdp:discover\"\r\n"
                        + "MX: 2\r\n"
                        + "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n";
                byte[] req = msearch.getBytes(StandardCharsets.UTF_8);
                InetAddress multicast = InetAddress.getByName(SSDP_ADDR);
                InetAddress broadcast = InetAddress.getByName("255.255.255.255");

                long deadline = System.currentTimeMillis() + 3000;
                long nextSend = 0;
                Set<String> locations = new LinkedHashSet<>();
                while (System.currentTimeMillis() < deadline) {
                    long now = System.currentTimeMillis();
                    if (now >= nextSend) {
                        try { sock.send(new DatagramPacket(req, req.length, multicast, SSDP_PORT)); }
                        catch (Throwable ignored) { }
                        try { sock.send(new DatagramPacket(req, req.length, broadcast, SSDP_PORT)); }
                        catch (Throwable ignored) { }
                        nextSend = now + 900;
                    }
                    try {
                        DatagramPacket p = new DatagramPacket(new byte[4096], 4096);
                        sock.receive(p);
                        String text = new String(p.getData(), p.getOffset(), p.getLength(),
                                StandardCharsets.UTF_8);
                        String loc = ssdpHeader(text, "LOCATION");
                        if (loc != null && !loc.trim().isEmpty()) locations.add(loc.trim());
                    } catch (SocketTimeoutException ignored) {
                    } catch (Throwable ignored) {
                        break;
                    }
                }

                Map<String, Renderer> dedup = new LinkedHashMap<>();
                for (String loc : locations) {
                    Renderer r = parseDescription(loc);
                    if (r == null) continue;
                    String key = r.name + "|" + r.host;
                    if (!dedup.containsKey(key)) dedup.put(key, r);
                }
                result.addAll(dedup.values());
            } catch (Throwable t) {
                error = t.getMessage() == null ? "搜索失败" : t.getMessage();
            } finally {
                try { if (sock != null) sock.close(); } catch (Throwable ignored) { }
                try { if (lock != null && lock.isHeld()) lock.release(); } catch (Throwable ignored) { }
            }
            if (callback != null) callback.onDone(result, error);
        }, "vsp-dlna-discover").start();
    }

    private static String ssdpHeader(String message, String name) {
        if (message == null) return null;
        String[] lines = message.split("\r?\n");
        for (String line : lines) {
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            if (line.substring(0, colon).trim().equalsIgnoreCase(name))
                return line.substring(colon + 1).trim();
        }
        return null;
    }

    private static Renderer parseDescription(String location) {
        HttpURLConnection conn = null;
        try {
            URL locUrl = new URL(location);
            conn = (HttpURLConnection) locUrl.openConnection();
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(3500);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "VSP/1.0 UPnP/1.0 DlnaCast/1.0");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;
            String friendlyName = "", urlBase = "", modelName = "";
            String avControl = "", avType = "", currentControl = "", currentType = "";
            boolean inService = false;
            try (InputStream in = conn.getInputStream()) {
                XmlPullParser parser = Xml.newPullParser();
                parser.setInput(in, "UTF-8");
                int event = parser.getEventType();
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG) {
                        String tag = parser.getName();
                        if ("service".equalsIgnoreCase(tag)) {
                            inService = true;
                            currentControl = "";
                            currentType = "";
                        } else if ("friendlyName".equalsIgnoreCase(tag) && friendlyName.isEmpty()) {
                            friendlyName = readText(parser);
                        } else if ("modelName".equalsIgnoreCase(tag) && modelName.isEmpty()) {
                            modelName = readText(parser);
                        } else if ("URLBase".equalsIgnoreCase(tag)) {
                            urlBase = readText(parser);
                        } else if (inService && "serviceType".equalsIgnoreCase(tag)) {
                            currentType = readText(parser);
                        } else if (inService && "controlURL".equalsIgnoreCase(tag)) {
                            currentControl = readText(parser);
                        }
                    } else if (event == XmlPullParser.END_TAG) {
                        String tag = parser.getName();
                        if ("service".equalsIgnoreCase(tag)) {
                            inService = false;
                            if (!currentControl.isEmpty() && avControl.isEmpty()
                                    && currentType.contains("AVTransport")) {
                                avControl = currentControl;
                                avType = currentType;
                            }
                        }
                    }
                    event = parser.next();
                }
            }
            if (avControl.isEmpty()) return null;
            String base = urlBase.isEmpty() ? locUrl.toString() : urlBase;
            String resolved = new URL(new URL(base), avControl).toString();
            if (friendlyName.isEmpty()) friendlyName = modelName.isEmpty() ? locUrl.getHost() : modelName;
            if (avType.isEmpty()) avType = DEFAULT_AVT;
            return new Renderer(friendlyName, location, resolved, avType, locUrl.getHost());
        } catch (Throwable t) {
            Log.w(TAG, "parse description failed: " + t.getMessage());
            return null;
        } finally {
            try { if (conn != null) conn.disconnect(); } catch (Throwable ignored) { }
        }
    }

    private static String readText(XmlPullParser parser) throws Exception {
        String text = parser.nextText();
        return text == null ? "" : text.trim();
    }

    private static String xmlEscape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

                                  
    public static final class Controller {
        private final Renderer renderer;

        public Controller(Renderer renderer) {
            this.renderer = renderer;
        }

        public String name() { return renderer.name; }

        private boolean soap(String action, String inner) {
            HttpURLConnection conn = null;
            try {
                String body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                        + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                        + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">"
                        + "<s:Body><u:" + action + " xmlns:u=\"" + renderer.serviceType + "\">"
                        + inner + "</u:" + action + "></s:Body></s:Envelope>";
                conn = (HttpURLConnection) new URL(renderer.controlUrl).openConnection();
                conn.setConnectTimeout(4000);
                conn.setReadTimeout(5000);
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
                conn.setRequestProperty("SOAPACTION", "\"" + renderer.serviceType + "#" + action + "\"");
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                conn.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(bytes);
                    out.flush();
                }
                int code = conn.getResponseCode();
                if (code >= 200 && code < 300) return true;
                Log.w(TAG, "SOAP " + action + " -> " + code);
                try {
                    InputStream err = conn.getErrorStream();
                    if (err != null) {
                        try (InputStream ignored = err) { while (ignored.read() >= 0) { } }
                    }
                } catch (Throwable ignored) { }
                return false;
            } catch (Throwable t) {
                Log.w(TAG, "SOAP " + action + " failed: " + t.getMessage());
                return false;
            } finally {
                try { if (conn != null) conn.disconnect(); } catch (Throwable ignored) { }
            }
        }

        public boolean cast(String mediaUrl, String title, String mime) {
            String type = mime == null || mime.isEmpty() ? "video/mp4" : mime;
            String cls = type.startsWith("audio/") ? "object.item.audioItem.musicTrack"
                    : type.startsWith("image/") ? "object.item.imageItem.photo"
                    : "object.item.videoItem";
            String didl = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" "
                    + "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" "
                    + "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
                    + "<item id=\"0\" parentID=\"-1\" restricted=\"1\">"
                    + "<dc:title>" + xmlEscape(title == null ? "VSP" : title) + "</dc:title>"
                    + "<upnp:class>" + cls + "</upnp:class>"
                    + "<res protocolInfo=\"http-get:*:" + xmlEscape(type) + ":*\">"
                    + xmlEscape(mediaUrl) + "</res></item></DIDL-Lite>";
            boolean ok = soap("SetAVTransportURI",
                    "<InstanceID>0</InstanceID><CurrentURI>" + xmlEscape(mediaUrl)
                            + "</CurrentURI><CurrentURIMetaData>" + xmlEscape(didl)
                            + "</CurrentURIMetaData>");
            if (!ok) return false;
            return play();
        }

        public boolean play() {
            return soap("Play", "<InstanceID>0</InstanceID><Speed>1</Speed>");
        }

        public boolean pause() {
            return soap("Pause", "<InstanceID>0</InstanceID>");
        }

        public boolean stop() {
            return soap("Stop", "<InstanceID>0</InstanceID>");
        }
    }

                                                         
    public static final class MediaServer {
        private ServerSocket server;
        private Thread acceptThread;
        private ExecutorService pool;
        private volatile boolean running;
        private final Context ctx;
        private final String source;
        private final String referer;
        private final String mimeHint;
        private String url = "";
        private String contentType = "video/mp4";
        private File tempFile;

        private MediaServer(Context ctx, String source, String referer, String mimeHint) {
            this.ctx = ctx.getApplicationContext();
            this.source = source == null ? "" : source.trim();
            this.referer = referer == null ? "" : referer.trim();
            this.mimeHint = mimeHint == null ? "" : mimeHint.trim();
        }

        public static MediaServer start(Context ctx, String source, String referer) throws IOException {
            return start(ctx, source, referer, "");
        }

        public static MediaServer start(Context ctx, String source, String referer, String mimeHint)
                throws IOException {
            MediaServer s = new MediaServer(ctx, source, referer, mimeHint);
            s.open();
            return s;
        }

        private void open() throws IOException {
            if (source.isEmpty()) throw new IOException("没有可投屏的媒体");
            if (source.startsWith("content://") || source.startsWith("http://")
                    || source.startsWith("https://")) {
                
            } else {
                String path = source;
                if (path.startsWith("file://")) path = Uri.parse(path).getPath();
                if (path == null || path.isEmpty() || !new File(path).exists())
                    throw new IOException("本地文件不存在");
            }
            String ip = LanCore.previewLocalIp();
            if (ip == null || ip.isEmpty() || "127.0.0.1".equals(ip))
                throw new IOException("未连接局域网");
            contentType = !mimeHint.isEmpty() ? mimeHint : "";
            if (contentType.isEmpty() && source.startsWith("content://")) {
                try {
                    String detected = ctx.getContentResolver().getType(Uri.parse(source));
                    if (detected != null && !detected.isEmpty()) contentType = detected;
                } catch (Throwable ignored) { }
            }
            if (contentType.isEmpty()) contentType = guessMime(source);
            server = new ServerSocket(0);
            url = "http://" + ip + ":" + server.getLocalPort() + "/media";
            running = true;
            pool = Executors.newCachedThreadPool();
            acceptThread = new Thread(() -> {
                while (running) {
                    try {
                        final Socket s = server.accept();
                        if (pool != null) pool.execute(() -> handle(s));
                        else try { s.close(); } catch (Throwable ignored) { }
                    } catch (Throwable t) {
                        if (running) Log.w(TAG, "accept: " + t.getMessage());
                        break;
                    }
                }
            }, "vsp-dlna-media");
            acceptThread.setDaemon(true);
            acceptThread.start();
        }

        public String url() { return url; }
        public String contentType() { return contentType; }

        public void stop() {
            running = false;
            try { if (server != null) server.close(); } catch (Throwable ignored) { }
            try { if (pool != null) pool.shutdownNow(); } catch (Throwable ignored) { }
            pool = null;
            if (tempFile != null) {
                try { if (tempFile.exists()) tempFile.delete(); } catch (Throwable ignored) { }
                tempFile = null;
            }
        }

        private void handle(Socket sock) {
            try (Socket s = sock) {
                s.setSoTimeout(15000);
                BufferedReader reader = new BufferedReader(new InputStreamReader(
                        s.getInputStream(), StandardCharsets.ISO_8859_1));
                String reqLine = reader.readLine();
                if (reqLine == null || reqLine.isEmpty()) return;
                String[] parts = reqLine.split(" ");
                String method = parts.length > 0 ? parts[0] : "GET";
                String rangeHeader = null;
                String line;
                while ((line = reader.readLine()) != null && !line.isEmpty()) {
                    int colon = line.indexOf(':');
                    if (colon <= 0) continue;
                    if ("range".equalsIgnoreCase(line.substring(0, colon).trim()))
                        rangeHeader = line.substring(colon + 1).trim();
                }
                OutputStream out = s.getOutputStream();
                if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)) {
                    sendStatus(out, 405, "Method Not Allowed", "text/plain", 0, null, null);
                    return;
                }
                if (source.startsWith("http://") || source.startsWith("https://")) {
                    serveRemote(out, method, rangeHeader);
                } else if (source.startsWith("content://")) {
                    serveContent(out, method, rangeHeader);
                } else {
                    String path = source.startsWith("file://")
                            ? Uri.parse(source).getPath() : source;
                    serveFile(new File(path == null ? "" : path), out, method, rangeHeader);
                }
            } catch (Throwable t) {
                Log.w(TAG, "serve failed: " + t.getMessage());
            }
        }

        private void serveFile(File file, OutputStream out, String method, String rangeHeader)
                throws IOException {
            if (file == null || !file.exists()) {
                sendStatus(out, 404, "Not Found", "text/plain", 0, null, null);
                return;
            }
            long total = file.length();
            long[] span = parseRange(rangeHeader, total);
            long start = span[0], end = span[1];
            if (span[2] < 0) {
                sendStatus(out, 416, "Range Not Satisfiable", "text/plain", 0,
                        "bytes */" + total, null);
                return;
            }
            long length = end - start + 1;
            boolean partial = rangeHeader != null;
            int code = partial ? 206 : 200;
            try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                raf.seek(start);
                Map<String, String> extra = new LinkedHashMap<>();
                if (partial) extra.put("Content-Range", "bytes " + start + "-" + end + "/" + total);
                sendHead(out, code, partial ? "Partial Content" : "OK", contentType, length, extra);
                if ("HEAD".equalsIgnoreCase(method)) return;
                byte[] buf = new byte[64 * 1024];
                long left = length;
                while (left > 0) {
                    int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n <= 0) break;
                    out.write(buf, 0, n);
                    left -= n;
                }
                out.flush();
            }
        }

        private void serveContent(OutputStream out, String method, String rangeHeader)
                throws IOException {
            Uri uri = Uri.parse(source);
            AssetFileDescriptor afd = null;
            try {
                afd = ctx.getContentResolver().openAssetFileDescriptor(uri, "r");
            } catch (Throwable ignored) { }
            if (afd != null && afd.getLength() >= 0) {
                long total = afd.getLength();
                long[] span = parseRange(rangeHeader, total);
                if (span[2] < 0) {
                    try { afd.close(); } catch (Throwable ignored) { }
                    sendStatus(out, 416, "Range Not Satisfiable", "text/plain", 0,
                            "bytes */" + total, null);
                    return;
                }
                long start = span[0], end = span[1];
                long length = end - start + 1;
                boolean partial = rangeHeader != null;
                int code = partial ? 206 : 200;
                try (AssetFileDescriptor fd = afd;
                     InputStream in = fd.createInputStream()) {
                    skipFully(in, start);
                    Map<String, String> extra = new LinkedHashMap<>();
                    if (partial) extra.put("Content-Range", "bytes " + start + "-" + end + "/" + total);
                    sendHead(out, code, partial ? "Partial Content" : "OK", contentType, length, extra);
                    if ("HEAD".equalsIgnoreCase(method)) return;
                    copyLimited(in, out, length);
                }
                return;
            }
            if (afd != null) {
                try { afd.close(); } catch (Throwable ignored) { }
            }
            
            if (tempFile == null) {
                File tmp = new File(ctx.getCacheDir(),
                        "dlna-" + System.currentTimeMillis() + guessExt(source));
                try (InputStream in = ctx.getContentResolver().openInputStream(uri);
                     FileOutputStream fos = new FileOutputStream(tmp)) {
                    if (in == null) throw new IOException("无法读取本地媒体");
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                }
                tempFile = tmp;
            }
            serveFile(tempFile, out, method, rangeHeader);
        }

        private void serveRemote(OutputStream out, String method, String rangeHeader)
                throws IOException {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(source).openConnection();
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(20000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", "VSP/1.0");
                if (!referer.isEmpty()) conn.setRequestProperty("Referer", referer);
                if (rangeHeader != null) conn.setRequestProperty("Range", rangeHeader);
                int code = conn.getResponseCode();
                if (code < 200 || code >= 400) {
                    sendStatus(out, code, "Bad Gateway", "text/plain", 0, null, null);
                    return;
                }
                String ct = conn.getContentType();
                if (ct != null && !ct.isEmpty()) contentType = ct.split(";")[0].trim();
                long len = conn.getContentLengthLong();
                Map<String, String> extra = new LinkedHashMap<>();
                String cr = conn.getHeaderField("Content-Range");
                if (cr != null) extra.put("Content-Range", cr);
                else if (code == 206) {
                    String ourRange = conn.getHeaderField("Content-Range");
                    if (ourRange != null) extra.put("Content-Range", ourRange);
                }
                extra.put("Accept-Ranges", "bytes");
                sendHead(out, code, code == 206 ? "Partial Content" : "OK", contentType,
                        len, extra);
                if ("HEAD".equalsIgnoreCase(method)) return;
                try (InputStream in = conn.getInputStream()) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                }
                out.flush();
            } finally {
                try { if (conn != null) conn.disconnect(); } catch (Throwable ignored) { }
            }
        }

        private static void skipFully(InputStream in, long bytes) throws IOException {
            long left = bytes;
            while (left > 0) {
                long skipped = in.skip(left);
                if (skipped <= 0) {
                    if (in.read() < 0) break;
                    skipped = 1;
                }
                left -= skipped;
            }
        }

        private static void copyLimited(InputStream in, OutputStream out, long length)
                throws IOException {
            byte[] buf = new byte[64 * 1024];
            long left = length;
            while (left > 0) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                if (n <= 0) break;
                out.write(buf, 0, n);
                left -= n;
            }
            out.flush();
        }

                                             
        private static long[] parseRange(String header, long total) {
            if (header == null || total <= 0) return new long[]{0, Math.max(0, total - 1), 0};
            try {
                String h = header.trim();
                if (h.toLowerCase(Locale.ROOT).startsWith("bytes=")) h = h.substring(6).trim();
                int comma = h.indexOf(',');
                if (comma >= 0) h = h.substring(0, comma).trim();
                int dash = h.indexOf('-');
                if (dash < 0) return new long[]{0, total - 1, -1};
                String a = h.substring(0, dash).trim();
                String b = h.substring(dash + 1).trim();
                long start, end;
                if (a.isEmpty()) {
                    long suffix = b.isEmpty() ? 0 : Long.parseLong(b);
                    if (suffix <= 0) return new long[]{0, total - 1, -1};
                    start = Math.max(0, total - suffix);
                    end = total - 1;
                } else {
                    start = Long.parseLong(a);
                    end = b.isEmpty() ? total - 1 : Long.parseLong(b);
                }
                if (start < 0 || start >= total || end < start) return new long[]{0, total - 1, -1};
                if (end >= total) end = total - 1;
                return new long[]{start, end, 0};
            } catch (Throwable t) {
                return new long[]{0, total - 1, 0};
            }
        }

        private static void sendHead(OutputStream out, int code, String reason, String mime,
                                     long length, Map<String, String> extra) throws IOException {
            StringBuilder sb = new StringBuilder();
            sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
            sb.append("Content-Type: ").append(mime == null ? "application/octet-stream" : mime)
                    .append("\r\n");
            if (length >= 0) sb.append("Content-Length: ").append(length).append("\r\n");
            if (extra != null) {
                for (Map.Entry<String, String> e : extra.entrySet())
                    sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
            sb.append("Accept-Ranges: bytes\r\n");
            sb.append("Connection: close\r\n\r\n");
            out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
        }

        private static void sendStatus(OutputStream out, int code, String reason, String mime,
                                       long length, String contentRange, Map<String, String> extra)
                throws IOException {
            Map<String, String> h = extra == null ? new LinkedHashMap<>() : extra;
            if (contentRange != null) h.put("Content-Range", contentRange);
            sendHead(out, code, reason, mime, length, h);
        }

        private static String guessMime(String src) {
            String path = src == null ? "" : src;
            if (path.startsWith("content://")) {
                try {
                    String type = null;
                    return "video/mp4";
                } catch (Throwable ignored) { }
            }
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);
            int hash = path.indexOf('#');
            if (hash >= 0) path = path.substring(0, hash);
            String lower = path.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".mp4") || lower.endsWith(".m4v")) return "video/mp4";
            if (lower.endsWith(".mkv")) return "video/x-matroska";
            if (lower.endsWith(".webm")) return "video/webm";
            if (lower.endsWith(".mov")) return "video/quicktime";
            if (lower.endsWith(".avi")) return "video/x-msvideo";
            if (lower.endsWith(".ts")) return "video/mp2t";
            if (lower.endsWith(".m3u8")) return "application/vnd.apple.mpegurl";
            if (lower.endsWith(".mp3")) return "audio/mpeg";
            if (lower.endsWith(".m4a") || lower.endsWith(".aac")) return "audio/mp4";
            if (lower.endsWith(".flac")) return "audio/flac";
            if (lower.endsWith(".wav")) return "audio/wav";
            if (lower.endsWith(".ogg") || lower.endsWith(".opus")) return "audio/ogg";
            if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
            if (lower.endsWith(".png")) return "image/png";
            if (lower.endsWith(".gif")) return "image/gif";
            if (lower.endsWith(".webp")) return "image/webp";
            return "video/mp4";
        }

        private static String guessExt(String src) {
            String path = src == null ? "" : src;
            int dot = path.lastIndexOf('.');
            if (dot >= 0 && dot < path.length() - 1) {
                String ext = path.substring(dot + 1);
                if (ext.length() <= 5 && ext.matches("[a-zA-Z0-9]+")) return "." + ext;
            }
            return ".bin";
        }
    }
}
