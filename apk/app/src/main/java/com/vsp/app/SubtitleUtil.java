package com.vsp.app;

import android.content.Context;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 轻量字幕解析器。
 *
 * 播放器层不绑定 Media3 的 SubtitleConfiguration，而是把字幕解析成时间轴，
 * 由界面每 500ms 取一次当前文本叠在画面上。这样本地 VideoView 和网络 ExoPlayer
 * 都能显示字幕，也不用为了换字幕重建播放器。
 */
public final class SubtitleUtil {

    public static final class Cue {
        public final long start;
        public final long end;
        public final String text;

        Cue(long start, long end, String text) {
            this.start = start;
            this.end = end;
            this.text = text;
        }
    }

    private static final String[] SUBTITLE_EXTS = {".srt", ".vtt", ".ass", ".ssa", ".sub"};
    private static final Pattern ASS_TAG = Pattern.compile("\\{[^}]*\\}");
    private static final Pattern HTML_TAG = Pattern.compile("<[^>]+>");

    private SubtitleUtil() {
    }

    /** 同名视频旁的字幕：视频.mp4 + 视频.srt / 视频.zh.srt。 */
    public static String findSidecar(String mediaPath) {
        if (mediaPath == null || mediaPath.isEmpty()) return "";
        try {
            File media = new File(mediaPath);
            File dir = media.getParentFile();
            if (dir == null || !dir.isDirectory()) return "";
            String name = media.getName();
            int dot = name.lastIndexOf('.');
            String base = dot > 0 ? name.substring(0, dot) : name;

            // 先找完全同名的，再接受「视频.zh.srt」这类语言后缀。
            File[] files = dir.listFiles();
            if (files == null) return "";
            for (String ext : SUBTITLE_EXTS) {
                File exact = new File(dir, base + ext);
                if (exact.isFile()) return exact.getAbsolutePath();
            }
            for (File f : files) {
                if (!f.isFile()) continue;
                String n = f.getName().toLowerCase(Locale.ROOT);
                String prefix = (base + ".").toLowerCase(Locale.ROOT);
                if (!n.startsWith(prefix)) continue;
                for (String ext : SUBTITLE_EXTS) {
                    if (n.endsWith(ext)) return f.getAbsolutePath();
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /**
     * 按语言偏好选择同目录外挂字幕：同名无后缀优先，其次按 .zh / .en / .ja 等语言标记优先。
     * preferLang 为空时保持旧行为（遇到第一个候选即返回）。
     */
    public static String findSidecar(String mediaPath, String preferLang) {
        if (mediaPath == null || mediaPath.isEmpty()) return "";
        try {
            File media = new File(mediaPath);
            File dir = media.getParentFile();
            if (dir == null || !dir.isDirectory()) return "";
            String name = media.getName();
            int dot = name.lastIndexOf('.');
            String base = dot > 0 ? name.substring(0, dot) : name;
            File[] files = dir.listFiles();
            if (files == null) return "";
            for (String ext : SUBTITLE_EXTS) {
                File exact = new File(dir, base + ext);
                if (exact.isFile()) return exact.getAbsolutePath();
            }
            String lang = preferLang == null ? "" : preferLang.trim().toLowerCase(Locale.ROOT);
            String prefix = (base + ".").toLowerCase(Locale.ROOT);
            File fallback = null;
            File preferred = null;
            for (File f : files) {
                if (!f.isFile()) continue;
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (!n.startsWith(prefix)) continue;
                boolean sub = false;
                for (String ext : SUBTITLE_EXTS) if (n.endsWith(ext)) { sub = true; break; }
                if (!sub) continue;
                if (fallback == null) fallback = f;
                if (!lang.isEmpty()) {
                    String suffix = n.substring(prefix.length());
                    if (matchesSubtitleLang(suffix, lang)) {
                        preferred = f;
                        break;
                    }
                }
            }
            File chosen = preferred != null ? preferred : fallback;
            return chosen == null ? "" : chosen.getAbsolutePath();
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static boolean matchesSubtitleLang(String suffix, String lang) {
        if (suffix == null || lang == null) return false;
        if ("zh".equals(lang)) {
            return suffix.matches("(?s)^(zh|chi|chs|cht|cn|zho)([-._ ].*)?\\.(srt|vtt|ass|ssa|sub)$")
                    || suffix.contains("中文") || suffix.contains("简体") || suffix.contains("繁体");
        }
        if ("en".equals(lang)) {
            return suffix.matches("(?s)^(en|eng|english)([-._ ].*)?\\.(srt|vtt|ass|ssa|sub)$");
        }
        if ("ja".equals(lang)) {
            return suffix.matches("(?s)^(ja|jp|jpn|japanese)([-._ ].*)?\\.(srt|vtt|ass|ssa|sub)$")
                    || suffix.contains("日文") || suffix.contains("日语");
        }
        return suffix.startsWith(lang + ".") || suffix.startsWith(lang + "-")
                || suffix.startsWith(lang + "_") || suffix.startsWith(lang + " ");
    }

    public static List<Cue> loadFile(String path) {
        if (path == null || path.isEmpty()) return Collections.emptyList();
        try {
            File f = new File(path);
            if (!f.isFile() || f.length() <= 0 || f.length() > 12 * 1024 * 1024) {
                return Collections.emptyList();
            }
            byte[] data = new byte[(int) f.length()];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                int off = 0;
                while (off < data.length) {
                    int n = in.read(data, off, data.length - off);
                    if (n <= 0) break;
                    off += n;
                }
            }
            return parse(data, f.getName());
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    public static List<Cue> loadUri(Context context, Uri uri, String displayName) {
        if (context == null || uri == null) return Collections.emptyList();
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) return Collections.emptyList();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 12 * 1024 * 1024) return Collections.emptyList();
                out.write(buf, 0, n);
            }
            return parse(out.toByteArray(), displayName);
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    /** 当前时间点应显示的字幕；空字符串表示这个时刻没有字幕。 */
    public static String textAt(List<Cue> cues, long positionMs) {
        if (cues == null || cues.isEmpty()) return "";
        StringBuilder sb = null;
        for (Cue cue : cues) {
            if (positionMs < cue.start) break;
            if (positionMs >= cue.end || cue.text.isEmpty()) continue;
            if (sb == null) sb = new StringBuilder();
            if (sb.length() > 0) sb.append('\n');
            sb.append(cue.text);
        }
        return sb == null ? "" : sb.toString();
    }

    private static List<Cue> parse(byte[] data, String fileName) {
        if (data == null || data.length == 0) return Collections.emptyList();
        String text = new String(data, StandardCharsets.UTF_8);
        // 国内字幕常见 GBK/GB18030：UTF-8 解出替换字符时再试一次。
        if (text.indexOf('\uFFFD') >= 0) {
            try {
                text = new String(data, Charset.forName("GB18030"));
            } catch (Throwable ignored) {
            }
        }
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        text = text.replace("\r\n", "\n").replace('\r', '\n');

        String ext = "";
        int dot = fileName == null ? -1 : fileName.lastIndexOf('.');
        if (dot >= 0) ext = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);

        List<Cue> cues;
        if ("ass".equals(ext) || "ssa".equals(ext)) cues = parseAss(text);
        else cues = parseSrtVtt(text);
        cues.sort(Comparator.comparingLong(c -> c.start));
        return cues;
    }

    private static List<Cue> parseSrtVtt(String text) {
        List<Cue> out = new ArrayList<>();
        String[] blocks = text.split("\\n\\s*\\n");
        for (String block : blocks) {
            if (block == null) continue;
            String[] lines = block.split("\n");
            int timeLine = -1;
            for (int i = 0; i < lines.length; i++) {
                if (lines[i].contains("-->")) {
                    timeLine = i;
                    break;
                }
            }
            if (timeLine < 0) continue;
            String line = lines[timeLine].trim();
            int arrow = line.indexOf("-->");
            if (arrow < 0) continue;
            String left = line.substring(0, arrow).trim();
            String right = line.substring(arrow + 3).trim();
            int space = right.indexOf(' ');
            if (space > 0) right = right.substring(0, space);
            long start = parseTime(left);
            long end = parseTime(right);
            if (start < 0 || end <= start) continue;

            StringBuilder sb = new StringBuilder();
            for (int i = timeLine + 1; i < lines.length; i++) {
                String t = HTML_TAG.matcher(lines[i]).replaceAll("").trim();
                if (t.isEmpty()) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append(t);
            }
            if (sb.length() == 0) continue;
            out.add(new Cue(start, end, sb.toString()));
        }
        return out;
    }

    private static List<Cue> parseAss(String text) {
        List<Cue> out = new ArrayList<>();
        boolean inEvents = false;
        int textIndex = 9;
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("[")) {
                inEvents = line.equalsIgnoreCase("[Events]");
                continue;
            }
            if (!inEvents) continue;
            if (line.regionMatches(true, 0, "Format:", 0, 7)) {
                String[] fields = line.substring(7).split(",");
                for (int i = 0; i < fields.length; i++) {
                    if ("text".equalsIgnoreCase(fields[i].trim())) {
                        textIndex = i;
                        break;
                    }
                }
                continue;
            }
            if (!line.regionMatches(true, 0, "Dialogue:", 0, 9)) continue;
            String body = line.substring(9).trim();
            String[] fields = body.split(",", textIndex + 2);
            if (fields.length <= textIndex) continue;
            long start = parseTime(fields[1]);
            long end = parseTime(fields[2]);
            if (start < 0 || end <= start) continue;
            String content = fields[textIndex]
                    .replace("\\N", "\n")
                    .replace("\\n", "\n");
            content = ASS_TAG.matcher(content).replaceAll("").trim();
            if (content.isEmpty()) continue;
            out.add(new Cue(start, end, content));
        }
        return out;
    }

    private static long parseTime(String value) {
        if (value == null) return -1;
        String v = value.trim();
        if (v.isEmpty()) return -1;
        try {
            String[] parts = v.split(":");
            if (parts.length < 2 || parts.length > 3) return -1;
            double seconds;
            long hours = 0;
            long minutes;
            if (parts.length == 3) {
                hours = Long.parseLong(parts[0].trim());
                minutes = Long.parseLong(parts[1].trim());
                seconds = Double.parseDouble(parts[2].trim().replace(',', '.'));
            } else {
                minutes = Long.parseLong(parts[0].trim());
                seconds = Double.parseDouble(parts[1].trim().replace(',', '.'));
            }
            return Math.max(0, hours * 3600000L + minutes * 60000L + Math.round(seconds * 1000));
        } catch (Throwable ignored) {
            return -1;
        }
    }
}
