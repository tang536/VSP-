package com.vsp.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 把应用私有目录里下好的媒体复制进系统媒体库。
 *
 * <p>下载目录位于 {@code Android/data/.../VSP解析}，Android 11+ 的媒体库
 * 不会索引这个目录，相册 / 视频 / 音乐 App 自然看不到刚下好的文件。
 * 这里主动写一份到公共媒体集合（Movies / Music / Pictures），系统相册立即可见。</p>
 *
 * <p>Android 10+ 走 MediaStore + RELATIVE_PATH + IS_PENDING，不需要任何存储权限；
 * Android 9 及以下没有分区存储，回退成“公共目录复制 + MediaScanner 通知”，
 * 需要 WRITE_EXTERNAL_STORAGE（调用方负责权限）。</p>
 */
final class GalleryExporter {

    private static final String ALBUM = "VSP解析";
    private static final String ALBUM_VIDEO = "Movies/" + ALBUM;
    private static final String ALBUM_AUDIO = "Music/" + ALBUM;
    private static final String ALBUM_IMAGE = "Pictures/" + ALBUM;

    private GalleryExporter() {
    }

    /** 按扩展名判断媒体类型；字幕、封面描述等文件返回 null，不进相册。 */
    static String mimeOf(String name) {
        String n = name == null ? "" : name.toLowerCase(java.util.Locale.ROOT);
        if (n.endsWith(".mp4") || n.endsWith(".m4v")) return "video/mp4";
        if (n.endsWith(".webm")) return "video/webm";
        if (n.endsWith(".mkv")) return "video/x-matroska";
        if (n.endsWith(".mov")) return "video/quicktime";
        if (n.endsWith(".avi")) return "video/x-msvideo";
        if (n.endsWith(".flv")) return "video/x-flv";
        if (n.endsWith(".3gp")) return "video/3gpp";
        if (n.endsWith(".ts")) return "video/mp2t";
        if (n.endsWith(".mp3")) return "audio/mpeg";
        if (n.endsWith(".m4a") || n.endsWith(".m4b")) return "audio/mp4";
        if (n.endsWith(".aac")) return "audio/aac";
        if (n.endsWith(".opus")) return "audio/opus";
        if (n.endsWith(".flac")) return "audio/flac";
        if (n.endsWith(".wav")) return "audio/wav";
        if (n.endsWith(".ogg")) return "audio/ogg";
        if (n.endsWith(".aiff")) return "audio/aiff";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".bmp")) return "image/bmp";
        return null;
    }

    /**
     * 复制一个文件到公共媒体库。成功返回媒体库 Uri（旧系统返回文件 Uri），
     * 失败抛异常，调用方决定是否重试 / 提示。
     */
    static Uri export(Context ctx, File src) throws Exception {
        if (src == null || !src.isFile() || src.length() <= 0) {
            throw new IOException("源文件不存在");
        }
        String mime = mimeOf(src.getName());
        if (mime == null) throw new IOException("不是可入库的媒体文件");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return exportViaMediaStore(ctx, src, mime);
        }
        return exportLegacy(ctx, src, mime);
    }

    private static Uri exportViaMediaStore(Context ctx, File src, String mime) throws Exception {
        ContentResolver cr = ctx.getContentResolver();
        Uri collection = collectionOf(mime);
        if (collection == null) throw new IOException("未知媒体类型");

        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, safeName(src.getName()));
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, albumOf(mime));
        // 复制完成前标记为 pending，相册里不会出现半截文件
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);

        Uri uri = cr.insert(collection, values);
        if (uri == null) throw new IOException("媒体库拒绝写入");
        try {
            try (InputStream in = new FileInputStream(src);
                 OutputStream out = openOutput(cr, uri)) {
                copy(in, out);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(uri, done, null, null);
            return uri;
        } catch (Exception e) {
            try {
                cr.delete(uri, null, null);
            } catch (Throwable ignored) {
            }
            throw e;
        }
    }

    private static Uri exportLegacy(Context ctx, File src, String mime) throws Exception {
        if (!Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) {
            throw new IOException("外部存储不可用");
        }
        File base;
        if (mime.startsWith("audio/")) {
            base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC);
        } else if (mime.startsWith("image/")) {
            base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES);
        } else {
            base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES);
        }
        File dir = new File(base, ALBUM);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建相册目录");
        File dst = uniqueFile(dir, safeName(src.getName()));
        long free = dst.getParentFile() == null ? 0 : dst.getParentFile().getUsableSpace();
        if (free > 0 && free < src.length() + 8L * 1024 * 1024) {
            throw new IOException("存储空间不足，无法同步相册");
        }
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            copy(in, out);
        } catch (Exception e) {
            try {
                //noinspection ResultOfMethodCallIgnored
                dst.delete();
            } catch (Throwable ignored) {
            }
            throw e;
        }
        MediaScannerConnection.scanFile(ctx, new String[]{dst.getAbsolutePath()},
                new String[]{mime}, null);
        return Uri.fromFile(dst);
    }

    private static OutputStream openOutput(ContentResolver cr, Uri uri) throws IOException {
        OutputStream out = cr.openOutputStream(uri);
        if (out == null) throw new IOException("无法打开媒体库文件");
        return out;
    }

    private static Uri collectionOf(String mime) {
        if (mime.startsWith("audio/")) return MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        if (mime.startsWith("image/")) return MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        return MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
    }

    private static String albumOf(String mime) {
        if (mime.startsWith("audio/")) return ALBUM_AUDIO;
        if (mime.startsWith("image/")) return ALBUM_IMAGE;
        return ALBUM_VIDEO;
    }

    private static File uniqueFile(File dir, String name) {
        String safe = safeName(name);
        File f = new File(dir, safe);
        if (!f.exists()) return f;
        int dot = safe.lastIndexOf('.');
        String stem = dot > 0 ? safe.substring(0, dot) : safe;
        String ext = dot > 0 ? safe.substring(dot) : "";
        int index = 2;
        while (true) {
            File candidate = new File(dir, stem + " (" + index + ")" + ext);
            if (!candidate.exists()) return candidate;
            index++;
        }
    }

    /** MediaStore 对 DISPLAY_NAME 里的路径分隔符 / 控制字符比较敏感，先清洗一遍。 */
    private static String safeName(String name) {
        String n = name == null ? "" : name.trim();
        n = n.replace('/', '_').replace('\\', '_').replace('\u0000', '_');
        if (n.isEmpty() || ".".equals(n) || "..".equals(n)) n = "VSP_" + System.currentTimeMillis();
        // 过长的文件名在部分文件系统上会直接失败，保留扩展名截断主体
        if (n.length() > 120) {
            int dot = n.lastIndexOf('.');
            String ext = (dot > 0 && n.length() - dot <= 12) ? n.substring(dot) : "";
            n = n.substring(0, 110) + ext;
        }
        return n;
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[128 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        out.flush();
    }
}
