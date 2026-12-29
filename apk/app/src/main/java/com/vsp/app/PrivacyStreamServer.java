package com.vsp.app;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

final class PrivacyStreamServer {
    private final PrivacyVault.Stream stream;
    private final String contentType;
    private final String token;
    private final ServerSocket serverSocket;
    private final int port;
    private volatile boolean running;

    PrivacyStreamServer(PrivacyVault.Stream stream, String fileName) throws IOException {
        this.stream = stream;
        this.contentType = guessMime(fileName);
        byte[] rnd = new byte[16];
        new java.security.SecureRandom().nextBytes(rnd);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : rnd) sb.append(String.format(Locale.ROOT, "%02x", b));
        this.token = sb.toString();
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 16);
        this.serverSocket = ss;
        this.port = ss.getLocalPort();
    }

    String url() {
        return "http://127.0.0.1:" + port + "/play?token=" + token;
    }

    synchronized void start() {
        if (running) return;
        running = true;
        Thread acceptThread = new Thread(this::acceptLoop, "vsp-privacy-http");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    void close() {
        running = false;
        try { serverSocket.close(); } catch (Throwable ignored) { }
        try { stream.close(); } catch (Throwable ignored) { }
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                Thread worker = new Thread(() -> serve(socket), "vsp-privacy-serve");
                worker.setDaemon(true);
                worker.start();
            } catch (Throwable t) {
                if (!running) break;
            }
        }
    }

    private void serve(Socket socket) {
        try {
            socket.setSoTimeout(20000);
            socket.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            String header = readHttpHeader(in);
            if (header == null) {
                closeSocket(socket);
                return;
            }
            String[] lines = header.split("\r\n|\n");
            if (lines.length == 0) {
                closeSocket(socket);
                return;
            }
            String[] req = lines[0].trim().split(" +");
            if (req.length < 2) {
                closeSocket(socket);
                return;
            }
            String method = req[0].toUpperCase(Locale.ROOT);
            String path = req[1];
            int qIdx = path.indexOf('?');
            String query = qIdx >= 0 ? path.substring(qIdx + 1) : "";
            if ((!method.equals("GET") && !method.equals("HEAD")) || !("token=" + token).equals(query)) {
                writeSimpleError(socket, 403, "Forbidden");
                return;
            }

            long total = stream.length();
            long start = 0;
            long end = total - 1;
            boolean partial = false;
            for (int i = 1; i < lines.length; i++) {
                String line = lines[i];
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                if (!name.equals("range")) continue;
                String val = line.substring(colon + 1).trim();
                if (!val.startsWith("bytes=")) continue;
                String spec = val.substring(6).trim();
                if (spec.startsWith("-")) {
                    long suffix = parseLongSafe(spec.substring(1), 0);
                    if (suffix > 0) {
                        start = Math.max(0L, total - suffix);
                        end = total - 1;
                        partial = true;
                    }
                } else {
                    int dash = spec.indexOf('-');
                    if (dash > 0) {
                        long s = parseLongSafe(spec.substring(0, dash).trim(), -1);
                        long e = parseLongSafe(spec.substring(dash + 1).trim(), total - 1);
                        if (s >= 0 && s < total && e >= s) {
                            start = s;
                            end = Math.min(total - 1, e);
                            partial = true;
                        } else {
                            writeSimpleError(socket, 416, "Range Not Satisfiable");
                            return;
                        }
                    }
                }
            }
            if (total <= 0) {
                writeSimpleError(socket, 200, "OK");
                return;
            }
            long count = end - start + 1;
            StringBuilder resp = new StringBuilder();
            resp.append("HTTP/1.1 ").append(partial ? "206 Partial Content" : "200 OK").append("\r\n");
            resp.append("Content-Type: ").append(contentType).append("\r\n");
            resp.append("Content-Length: ").append(count).append("\r\n");
            resp.append("Accept-Ranges: bytes\r\n");
            if (partial) {
                resp.append("Content-Range: bytes ").append(start).append('-').append(end)
                        .append('/').append(total).append("\r\n");
            }
            resp.append("Cache-Control: no-store\r\n");
            resp.append("Connection: close\r\n\r\n");
            OutputStream out = socket.getOutputStream();
            out.write(resp.toString().getBytes(StandardCharsets.US_ASCII));
            out.flush();

            if (!method.equals("HEAD")) {
                byte[] buf = new byte[64 * 1024];
                long pos = start;
                long remaining = count;
                while (remaining > 0 && running) {
                    int want = (int) Math.min(buf.length, remaining);
                    int n = stream.read(pos, buf, 0, want);
                    if (n <= 0) break;
                    out.write(buf, 0, n);
                    out.flush();
                    pos += n;
                    remaining -= n;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            closeSocket(socket);
        }
    }

    private static String readHttpHeader(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(1024);
        int state = 0;
        while (buf.size() < 16384) {
            int b = in.read();
            if (b < 0) return null;
            buf.write(b);
            if (b == '\r') {
                state = (state == 2) ? 3 : 1;
            } else if (b == '\n') {
                if (state == 3) return buf.toString(StandardCharsets.US_ASCII.name());
                state = 2;
            } else {
                state = 0;
            }
        }
        return null;
    }

    private static void writeSimpleError(Socket socket, int code, String msg) {
        try {
            String body = msg.getBytes(StandardCharsets.UTF_8).length + " " + msg;
            String resp = "HTTP/1.1 " + code + " " + msg + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
            OutputStream out = socket.getOutputStream();
            out.write(resp.getBytes(StandardCharsets.US_ASCII));
            out.flush();
        } catch (Throwable ignored) {
        }
    }

    private static long parseLongSafe(String s, long def) {
        try {
            return s.isEmpty() ? def : Long.parseLong(s);
        } catch (Throwable t) {
            return def;
        }
    }

    private static void closeSocket(Socket s) {
        try { s.close(); } catch (Throwable ignored) { }
    }

    private static String guessMime(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".mp4") || n.endsWith(".m4v")) return "video/mp4";
        if (n.endsWith(".mkv")) return "video/x-matroska";
        if (n.endsWith(".webm")) return "video/webm";
        if (n.endsWith(".mov")) return "video/quicktime";
        if (n.endsWith(".avi")) return "video/x-msvideo";
        if (n.endsWith(".flv")) return "video/x-flv";
        if (n.endsWith(".ts")) return "video/mp2t";
        if (n.endsWith(".3gp")) return "video/3gpp";
        if (n.endsWith(".mp3")) return "audio/mpeg";
        if (n.endsWith(".m4a")) return "audio/mp4";
        if (n.endsWith(".flac")) return "audio/flac";
        if (n.endsWith(".wav")) return "audio/wav";
        if (n.endsWith(".ogg")) return "audio/ogg";
        return "application/octet-stream";
    }
}
