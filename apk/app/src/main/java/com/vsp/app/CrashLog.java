package com.vsp.app;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 轻量崩溃记录与脱敏日志：把未捕获异常、更新失败等写到应用私有 files/vsp_crash.log，
 * 上限约 200KB，超出后保留最近一半内容；所有写入都吞掉异常，绝不影响主流程。
 */
final class CrashLog {
    private static final String FILE_NAME = "vsp_crash.log";
    private static final long MAX_BYTES = 200L * 1024L;
    private static final long KEEP_BYTES = 100L * 1024L;
    private static final String CRASH_MARK = "===== CRASH ";
    private static final Object LOCK = new Object();
    private static volatile boolean installed = false;

    private static final Pattern URL_CREDENTIALS =
            Pattern.compile("(?i)(://)([^\\s/@:]+):([^\\s/@]*)@");
    private static final Pattern PARAM_SECRET = Pattern.compile(
            "(?i)(^|[?&;,\\s])((?:access_)?token|api[_-]?key|key|sign|signature|cookie|set-cookie|authorization|password|passwd|pwd|secret)=([^&\\s;,\"'<>]+)");
    private static final Pattern HEADER_SECRET = Pattern.compile(
            "(?i)\\b(cookie|set-cookie|authorization|proxy-authorization)\\s*:\\s*[^\\r\\n]+");
    private static final Pattern JSON_SECRET = Pattern.compile(
            "(?i)(\"(?:access_)?token\"|\"api[_-]?key\"|\"key\"|\"sign\"|\"signature\"|\"cookie\"|\"authorization\"|\"password\"|\"secret\")\\s*:\\s*\"[^\"]*\"");

    private CrashLog() {
    }

    static void install(Context context) {
        if (context == null || installed) return;
        installed = true;
        final Context app = context.getApplicationContext();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                appendCrash(app, thread, throwable);
            } catch (Throwable ignored) {
            }
            try {
                if (previous != null) {
                    previous.uncaughtException(thread, throwable);
                } else {
                    android.os.Process.killProcess(android.os.Process.myPid());
                    System.exit(10);
                }
            } catch (Throwable ignored) {
                android.os.Process.killProcess(android.os.Process.myPid());
                System.exit(10);
            }
        });
    }

    private static void appendCrash(Context context, Thread thread, Throwable throwable) {
        StringBuilder sb = new StringBuilder();
        sb.append('\n').append(CRASH_MARK).append(now()).append(" =====\n");
        sb.append("time: ").append(now()).append('\n');
        sb.append("version: ").append(versionName(context)).append('\n');
        sb.append("device: ").append(deviceLine()).append('\n');
        sb.append("thread: ").append(thread == null ? "?" : thread.getName()).append('\n');
        try {
            StringWriter sw = new StringWriter();
            PrintWriter pw = new PrintWriter(sw);
            if (throwable != null) throwable.printStackTrace(pw);
            pw.flush();
            sb.append(redact(sw.toString()));
        } catch (Throwable t) {
            sb.append(throwable == null ? "unknown" : String.valueOf(throwable));
        }
        sb.append('\n');
        appendCapped(context.getApplicationContext(), sb.toString());
    }

    /** 记录非崩溃类事件（例如更新/下载失败），同样脱敏、限长，不影响调用方。 */
    static void logEvent(Context context, String tag, String message) {
        if (context == null) return;
        try {
            String line = "\n[" + now() + "] EVENT " + (tag == null ? "" : tag) + ": "
                    + redact(message == null ? "" : message) + "\n";
            appendCapped(context.getApplicationContext(), line);
        } catch (Throwable ignored) {
        }
    }

    private static void appendCapped(Context context, String text) {
        if (context == null || text == null) return;
        File file = new File(context.getApplicationContext().getFilesDir(), FILE_NAME);
        synchronized (LOCK) {
            try {
                byte[] add = text.getBytes(StandardCharsets.UTF_8);
                if (add.length > MAX_BYTES) {
                    // 单条超长（罕见）只保留尾部，避免一条记录把文件撑爆
                    byte[] trimmed = new byte[(int) KEEP_BYTES];
                    System.arraycopy(add, add.length - trimmed.length, trimmed, 0, trimmed.length);
                    add = trimmed;
                }
                boolean rotate = file.length() + add.length > MAX_BYTES;
                if (!rotate) {
                    try (FileOutputStream out = new FileOutputStream(file, true)) {
                        out.write(add);
                    }
                    return;
                }
                // 超出上限：读取旧内容 + 新内容，保留末尾约 100KB（尽量从行首开始）
                byte[] old;
                try (FileInputStream in = new FileInputStream(file)) {
                    ByteArrayOutputStream buf = new ByteArrayOutputStream();
                    byte[] chunk = new byte[8192];
                    int n;
                    while ((n = in.read(chunk)) > 0) buf.write(chunk, 0, n);
                    old = buf.toByteArray();
                } catch (Throwable t) {
                    old = new byte[0];
                }
                byte[] combined = new byte[Math.min((int) KEEP_BYTES, old.length + add.length)];
                int total = old.length + add.length;
                int start = total - combined.length;
                int copied = 0;
                if (start < old.length) {
                    int fromOld = Math.min(old.length - start, combined.length);
                    System.arraycopy(old, start, combined, 0, fromOld);
                    copied = fromOld;
                }
                int fromAddStart = Math.max(0, start - old.length);
                int fromAddLen = add.length - fromAddStart;
                if (fromAddLen > 0) {
                    System.arraycopy(add, fromAddStart, combined, copied, Math.min(fromAddLen, combined.length - copied));
                }
                // 让内容尽量从一行开头（保留的 CRASH 标记完整），方便读取最近一次崩溃
                int begin = 0;
                for (int i = 0; i < combined.length && i < 2048; i++) {
                    if (combined[i] == '\n') {
                        begin = i + 1;
                        break;
                    }
                }
                if (begin > 0 && begin < combined.length) {
                    byte[] shifted = new byte[combined.length - begin];
                    System.arraycopy(combined, begin, shifted, 0, shifted.length);
                    combined = shifted;
                }
                File tmp = new File(file.getAbsolutePath() + ".tmp");
                try (FileOutputStream out = new FileOutputStream(tmp, false)) {
                    out.write(combined);
                }
                if (file.exists()) file.delete();
                if (!tmp.renameTo(file)) {
                    // 极端情况 rename 失败：直接覆盖原文件
                    try (FileOutputStream out = new FileOutputStream(file, false)) {
                        out.write(combined);
                    }
                    tmp.delete();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    static String readAll(Context context) {
        if (context == null) return "";
        synchronized (LOCK) {
            try {
                File file = new File(context.getApplicationContext().getFilesDir(), FILE_NAME);
                if (!file.isFile()) return "";
                byte[] data;
                try (FileInputStream in = new FileInputStream(file)) {
                    ByteArrayOutputStream buf = new ByteArrayOutputStream();
                    byte[] chunk = new byte[8192];
                    int n;
                    while ((n = in.read(chunk)) > 0) buf.write(chunk, 0, n);
                    data = buf.toByteArray();
                }
                return new String(data, StandardCharsets.UTF_8);
            } catch (Throwable t) {
                return "";
            }
        }
    }

    static String readTail(Context context, int maxChars) {
        String all = readAll(context);
        if (maxChars <= 0 || all.length() <= maxChars) return all;
        return all.substring(all.length() - maxChars);
    }

    static String lastCrashSummary(Context context) {
        String all = readAll(context);
        if (all.isEmpty()) return "暂无崩溃记录";
        int idx = all.lastIndexOf(CRASH_MARK);
        if (idx < 0) return "暂无崩溃记录";
        String tail = all.substring(idx).trim();
        if (tail.length() > 900) tail = tail.substring(0, 900) + "…";
        return tail;
    }

    static String latestEventSummary(Context context) {
        String all = readAll(context);
        int idx = all.lastIndexOf("] EVENT ");
        if (idx < 0) return "";
        int start = all.lastIndexOf('\n', idx);
        String line = start >= 0 ? all.substring(start + 1) : all.substring(idx);
        int nl = line.indexOf('\n');
        if (nl >= 0) line = line.substring(0, nl);
        return line.trim();
    }

    static String redact(String input) {
        if (input == null || input.isEmpty()) return "";
        try {
            String out = URL_CREDENTIALS.matcher(input).replaceAll("$1***:***@");
            out = HEADER_SECRET.matcher(out).replaceAll("$1: ***");
            out = PARAM_SECRET.matcher(out).replaceAll("$1$2=***");
            out = JSON_SECRET.matcher(out).replaceAll("$1:\"***\"");
            return out;
        } catch (Throwable t) {
            return input;
        }
    }

    private static String versionName(Context context) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return pi.versionName == null ? "?" : pi.versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String deviceLine() {
        String manufacturer = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER;
        String model = Build.MODEL == null ? "" : Build.MODEL;
        return manufacturer + " " + model + " (Android " + Build.VERSION.RELEASE
                + ", SDK " + Build.VERSION.SDK_INT + ")";
    }

    private static String now() {
        try {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        } catch (Throwable t) {
            return String.valueOf(System.currentTimeMillis());
        }
    }
}
