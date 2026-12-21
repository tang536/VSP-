package com.vsp.app;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 下载文件直接落在公共 {@code Download/VSP解析} 目录里：系统媒体库 / 相册 / 视频 / 音乐 App
 * 可以直接看到，不再“私有目录一份 + 相册副本一份”。
 *
 * <p>Android 11+ 允许应用通过直接文件路径读写归属于自己的媒体文件，Download 目录对
 * 任意扩展名都放行（.part / 字幕 / 临时文件也能正常写入）；Android 10 及以下在授予存储
 * 权限后同样可写。目录不可写时由宿主回落到私有目录。</p>
 *
 * <p>升级迁移：旧版私有下载目录里的文件、旧版“同步到相册”复制到 Movies / Music / Pictures
 * 下的 VSP解析 副本，统一合并进 Download/VSP解析，同名同大小的只保留一份。</p>
 */
final class GalleryExporter {

    static final String ALBUM = "VSP解析";
    static final String ALBUM_VIDEO = "Movies/" + ALBUM;
    static final String ALBUM_AUDIO = "Music/" + ALBUM;
    static final String ALBUM_IMAGE = "Pictures/" + ALBUM;

    private static final String[] LEGACY_STATE_FILES = {
            "vsp_tasks.json", "vsp_control.json", "vsp_rules.json", "vsp_douyin.json"
    };

    private GalleryExporter() {
    }

    /** 相册可见的下载目录：公共 Download/VSP解析。 */
    static File publicDownloadDir() {
        return new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), ALBUM);
    }

    /** 按扩展名判断媒体类型；字幕、封面描述等文件返回 null，不进相册。 */
    static String mimeOf(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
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

    /** 目录可写探测；不可写（如旧系统未授权）返回 false，宿主回落到私有目录。 */
    static boolean ensureWritable(File dir) {
        if (dir == null) return false;
        try {
            if (!dir.exists() && !dir.mkdirs()) return false;
            File probe = new File(dir, ".vsp_write_test");
            try (FileOutputStream out = new FileOutputStream(probe)) {
                out.write(1);
            }
            //noinspection ResultOfMethodCallIgnored
            probe.delete();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 把一批公共目录里的媒体文件通知给系统媒体库（相册立即可见）。 */
    static void scanFiles(Context ctx, List<String> paths) {
        if (ctx == null || paths == null || paths.isEmpty()) return;
        List<String> media = new ArrayList<>();
        for (String p : paths) {
            if (p == null || p.isEmpty()) continue;
            if (mimeOf(new File(p).getName()) == null) continue;
            media.add(p);
        }
        if (media.isEmpty()) return;
        try {
            MediaScannerConnection.scanFile(ctx.getApplicationContext(),
                    media.toArray(new String[0]), null, null);
        } catch (Throwable t) {
            Log.w("VSP", "通知媒体库失败", t);
        }
    }

    static void scanFiles(Context ctx, String... paths) {
        if (paths == null) return;
        List<String> list = new ArrayList<>();
        for (String p : paths) if (p != null && !p.isEmpty()) list.add(p);
        scanFiles(ctx, list);
    }

    /**
     * 升级迁移：旧相册副本 + 旧私有下载合并到公共 Download/VSP解析，同名同大小去重。
     * 返回 true 表示没有遗留失败项，可以标记迁移完成。
     */
    static boolean migrateLegacy(Context ctx, File privateDir, File publicDir) {
        if (ctx == null || publicDir == null) return false;
        try {
            if (!ensureWritable(publicDir)) return false;
            boolean clean = true;
            List<String> scanTargets = new ArrayList<>();

            // 1) 旧版“同步到相册”复制到 Movies / Music / Pictures 的副本：搬回统一下载目录并清掉旧媒体库记录
            String[] legacyTypes = {
                    Environment.DIRECTORY_MOVIES,
                    Environment.DIRECTORY_MUSIC,
                    Environment.DIRECTORY_PICTURES
            };
            for (String type : legacyTypes) {
                File albumDir = new File(Environment.getExternalStoragePublicDirectory(type), ALBUM);
                if (!albumDir.isDirectory()) continue;
                if (!migrateLegacyAlbumDir(ctx, albumDir, publicDir, scanTargets)) clean = false;
                try {
                    File[] left = albumDir.listFiles();
                    if (left != null && left.length == 0) {
                        //noinspection ResultOfMethodCallIgnored
                        albumDir.delete();
                    }
                } catch (Throwable ignored) {
                }
            }

            // 2) 旧版私有下载目录（与引擎状态文件混在一起）：只搬用户文件，状态文件原地保留
            if (privateDir != null && privateDir.isDirectory()
                    && !samePath(privateDir, publicDir)) {
                if (!migratePrivateTree(ctx, privateDir, privateDir, publicDir, scanTargets)) clean = false;
            }

            scanFiles(ctx, scanTargets);
            return clean;
        } catch (Throwable t) {
            Log.w("VSP", "迁移旧下载目录失败", t);
            return false;
        }
    }

    private static boolean migrateLegacyAlbumDir(Context ctx, File dir, File publicDir,
                                                 List<String> scanTargets) {
        File[] fs = dir.listFiles();
        if (fs == null) return false;
        boolean clean = true;
        for (File f : fs) {
            if (f == null || f.getName().startsWith(".")) continue;
            if (f.isDirectory()) {
                if (!migrateLegacyAlbumDir(ctx, f, publicDir, scanTargets)) clean = false;
                try {
                    File[] left = f.listFiles();
                    if (left != null && left.length == 0) f.delete();
                } catch (Throwable ignored) {
                }
                continue;
            }
            if (!f.isFile() || f.length() <= 0) continue;
            String mime = mimeOf(f.getName());
            if (mime == null) continue;
            if (!migrateLegacyGalleryFile(ctx, f, publicDir, mime, scanTargets)) clean = false;
        }
        return clean;
    }

    private static boolean migrateLegacyGalleryFile(Context ctx, File src, File publicDir,
                                                    String mime, List<String> scanTargets) {
        File dest = new File(publicDir, src.getName());
        if (dest.exists() && dest.isFile() && dest.length() == src.length() && src.length() > 0) {
            boolean removed = deleteGallerySource(ctx, src, mime);
            if (removed) scanTargets.add(dest.getAbsolutePath());
            return removed;
        }
        if (dest.exists()) dest = uniqueFile(publicDir, src.getName());
        if (!copyFile(src, dest)) return false;
        boolean removed = deleteGallerySource(ctx, src, mime);
        if (!removed && src.exists()) {
            // 旧副本删不掉：回滚新文件，宁可保持原样也不要一式两份
            //noinspection ResultOfMethodCallIgnored
            dest.delete();
            return false;
        }
        scanTargets.add(dest.getAbsolutePath());
        return true;
    }

    /** 优先走 MediaStore 删除旧相册副本（同步清掉媒体库记录），失败再退回文件删除。 */
    private static boolean deleteGallerySource(Context ctx, File f, String mime) {
        if (!f.exists()) return true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                ContentResolver cr = ctx.getContentResolver();
                Uri collection = collectionOf(mime);
                if (collection != null) {
                    int deleted = cr.delete(collection,
                            MediaStore.MediaColumns.DISPLAY_NAME + "=? AND "
                                    + MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                            new String[]{f.getName(), relativeAlbumOf(mime) + "/"});
                    if (deleted > 0 && !f.exists()) return true;
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        } catch (Throwable ignored) {
        }
        if (!f.exists()) return true;
        // 最后留给 MediaScanner 清理旧记录（文件若已不存在会移除失效条目）
        try {
            MediaScannerConnection.scanFile(ctx.getApplicationContext(),
                    new String[]{f.getAbsolutePath()}, new String[]{mime}, null);
        } catch (Throwable ignored) {
        }
        return !f.exists();
    }

    private static boolean migratePrivateTree(Context ctx, File root, File dir, File publicDir,
                                              List<String> scanTargets) {
        File[] fs = dir.listFiles();
        if (fs == null) return false;
        boolean clean = true;
        for (File f : fs) {
            if (f == null) continue;
            String name = f.getName();
            if (name.startsWith(".")) continue;
            if (f.isDirectory()) {
                // hls_cache 是引擎分片缓存，继续留在私有目录；其余子目录（如归档子目录）跟着搬
                if ("hls_cache".equals(name) || "trash".equals(name)) continue;
                if (!migratePrivateTree(ctx, root, f, publicDir, scanTargets)) clean = false;
                try {
                    File[] left = f.listFiles();
                    if (left != null && left.length == 0) f.delete();
                } catch (Throwable ignored) {
                }
                continue;
            }
            if (!f.isFile()) continue;
            if (isLegacyStateFile(name)) continue;
            if (f.length() <= 0) {
                // 空文件没有保留价值（多为残留临时文件）
                if (!f.delete()) clean = false;
                continue;
            }
            if (legacyGalleryHasCopy(f)) {
                // 旧相册里已经有一份没搬走的同内容副本：删私有这份，避免两份
                if (!f.delete()) clean = false;
                continue;
            }
            String rel;
            try {
                rel = f.getAbsolutePath().substring(root.getAbsolutePath().length());
                if (rel.startsWith(File.separator)) rel = rel.substring(1);
            } catch (Throwable t) {
                rel = name;
            }
            File dest = new File(publicDir, rel);
            File parent = dest.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            if (dest.exists() && dest.isFile() && dest.length() == f.length()) {
                if (!f.delete()) clean = false;
                scanTargets.add(dest.getAbsolutePath());
                continue;
            }
            if (dest.exists()) dest = uniqueFile(parent != null ? parent : publicDir, dest.getName());
            if (moveFile(f, dest)) {
                scanTargets.add(dest.getAbsolutePath());
            } else {
                clean = false;
            }
        }
        return clean;
    }

    private static boolean legacyGalleryHasCopy(File f) {
        if (f == null) return false;
        String mime = mimeOf(f.getName());
        if (mime == null) return false;
        try {
            File old = new File(Environment.getExternalStoragePublicDirectory(
                    mime.startsWith("audio/") ? Environment.DIRECTORY_MUSIC
                            : mime.startsWith("image/") ? Environment.DIRECTORY_PICTURES
                            : Environment.DIRECTORY_MOVIES), ALBUM);
            File candidate = new File(old, f.getName());
            return candidate.isFile() && candidate.length() == f.length();
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isLegacyStateFile(String name) {
        if (name == null) return false;
        for (String s : LEGACY_STATE_FILES) {
            if (s.equals(name) || (name.startsWith(s) && name.endsWith(".tmp"))) return true;
        }
        return "vsp_tasks.json.tmp".equals(name);
    }

    private static boolean samePath(File a, File b) {
        try {
            return a.getCanonicalPath().equals(b.getCanonicalPath());
        } catch (Throwable t) {
            return a.getAbsolutePath().equals(b.getAbsolutePath());
        }
    }

    private static boolean moveFile(File src, File dest) {
        if (src == null || dest == null || !src.isFile()) return false;
        try {
            if (src.renameTo(dest) && dest.exists() && !src.exists()) return true;
        } catch (Throwable ignored) {
        }
        if (!copyFile(src, dest)) return false;
        if (!src.delete()) {
            //noinspection ResultOfMethodCallIgnored
            dest.delete();
            return false;
        }
        return true;
    }

    private static boolean copyFile(File src, File dest) {
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) return false;
        try (InputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[128 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            out.getFD().sync();
            return dest.length() == src.length();
        } catch (Throwable t) {
            try {
                //noinspection ResultOfMethodCallIgnored
                dest.delete();
            } catch (Throwable ignored) {
            }
            return false;
        }
    }

    private static Uri collectionOf(String mime) {
        if (mime == null) return null;
        if (mime.startsWith("audio/")) return MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        if (mime.startsWith("image/")) return MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        if (mime.startsWith("video/")) return MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        return null;
    }

    private static String relativeAlbumOf(String mime) {
        if (mime == null) return ALBUM_VIDEO;
        if (mime.startsWith("audio/")) return ALBUM_AUDIO;
        if (mime.startsWith("image/")) return ALBUM_IMAGE;
        return ALBUM_VIDEO;
    }

    static File uniqueFile(File dir, String name) {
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
        if (n.length() > 120) {
            int dot = n.lastIndexOf('.');
            String ext = (dot > 0 && n.length() - dot <= 12) ? n.substring(dot) : "";
            n = n.substring(0, 110) + ext;
        }
        return n;
    }
}