package com.vsp.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;

import java.io.File;
import java.nio.ByteBuffer;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 音视频封装工具。

 * 用系统自带的 MediaExtractor + MediaMuxer 做「无损封装」：
 * 把两条轨道原样搬进同一个 mp4，不解码也不重编码，
 * 等价于 ffmpeg 的 -c copy，但不用把几十 MB 的 ffmpeg 打进安装包。
 */
public final class MediaUtil {

    // MediaCodec.BUFFER_FLAG_PARTIAL_FRAME 是 API 26 才公开，数值固定为 4，
    // 这里用本地常量避免 minSdk 24 的 InlinedApi 警告。
    private static final int BUFFER_FLAG_PARTIAL_FRAME = 4;

    private MediaUtil() {
    }

    private static final int BUF_SIZE = 4 * 1024 * 1024;

    /** 封装进度回调：percent 0-100，-1 表示时长未知（不定进度）；stage 为当前阶段说明。 */
    public interface ProgressListener {
        void onProgress(int percent, String stage);
    }

    private static void notifyProgress(ProgressListener listener, int percent, String stage) {
        if (listener == null) return;
        try {
            listener.onProgress(percent, stage);
        } catch (Throwable ignored) {
        }
    }

    private static long durationUsOf(MediaFormat format) {
        if (format == null) return 0;
        try {
            long d = format.getLong(MediaFormat.KEY_DURATION);
            return d > 0 ? d : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * 合并画面轨与音轨。
     *
     * @param videoPath 含画面（可能没有声音）的文件
     * @param audioPath 含音轨的文件
     * @param outPath   输出的 mp4
     * @return 成功返回 true；轨道不兼容（例如 opus 装不进 mp4）时返回 false
     */
    public static boolean merge(String videoPath, String audioPath, String outPath) {
        MediaExtractor vEx = null, aEx = null;
        MediaMuxer muxer = null;
        boolean started = false;
        try {
            vEx = new MediaExtractor();
            vEx.setDataSource(videoPath);
            aEx = new MediaExtractor();
            aEx.setDataSource(audioPath);

            int vTrack = -1, aTrack = -1;
            for (int i = 0; i < vEx.getTrackCount(); i++) {
                String mime = mimeOf(vEx.getTrackFormat(i));
                if (mime != null && mime.startsWith("video/")) {
                    vTrack = i;
                    break;
                }
            }
            for (int i = 0; i < aEx.getTrackCount(); i++) {
                String mime = mimeOf(aEx.getTrackFormat(i));
                if (mime != null && mime.startsWith("audio/")) {
                    aTrack = i;
                    break;
                }
            }
            if (vTrack < 0 || aTrack < 0) return false;

            vEx.selectTrack(vTrack);
            aEx.selectTrack(aTrack);

            muxer = new MediaMuxer(outPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int vOut = muxer.addTrack(vEx.getTrackFormat(vTrack));
            int aOut = muxer.addTrack(aEx.getTrackFormat(aTrack));
            muxer.start();
            started = true;

            ByteBuffer buf = ByteBuffer.allocate(BUF_SIZE);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            copyTrack(vEx, vOut, buf, info, muxer, true);
            copyTrack(aEx, aOut, buf, info, muxer, false);

            muxer.stop();
            started = false;
            aEx.release();
            aEx = null;
            vEx.release();
            vEx = null;
            muxer.release();
            muxer = null;
            return new File(outPath).length() > 0;
        } catch (Throwable t) {
            return false;
        } finally {
            if (muxer != null) {
                try {
                    if (started) muxer.stop();
                } catch (Throwable ignored) {
                }
                try {
                    muxer.release();
                } catch (Throwable ignored) {
                }
            }
            if (aEx != null) {
                try {
                    aEx.release();
                } catch (Throwable ignored) {
                }
            }
            if (vEx != null) {
                try {
                    vEx.release();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * 截取 [startUs, endUs] 片段：关键帧对齐，按时间戳偏移后重新封装，不重编码。
     */
    public static boolean clip(Context ctx, String source, String outPath, long startUs, long endUs) {
        MediaExtractor ex = null;
        MediaMuxer muxer = null;
        boolean started = false;
        try {
            ex = new MediaExtractor();
            if (source != null && source.startsWith("content://")) {
                ex.setDataSource(ctx, Uri.parse(source), null);
            } else {
                if (source != null) {
                    ex.setDataSource(source);
                }
            }
            int video = -1, audio = -1;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                String mime = mimeOf(ex.getTrackFormat(i));
                if (video < 0 && mime != null && mime.startsWith("video/")) video = i;
                if (audio < 0 && mime != null && mime.startsWith("audio/")) audio = i;
            }
            if (video < 0 && audio < 0) return false;

            muxer = new MediaMuxer(outPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int vOut = -1, aOut = -1;
            if (video >= 0) vOut = muxer.addTrack(ex.getTrackFormat(video));
            if (audio >= 0) aOut = muxer.addTrack(ex.getTrackFormat(audio));
            muxer.start();
            started = true;

            ByteBuffer buf = ByteBuffer.allocate(BUF_SIZE);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            if (video >= 0) {
                ex.selectTrack(video);
                ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                copyRange(ex, vOut, buf, info, muxer, startUs, endUs, true);
                ex.unselectTrack(video);
            }
            if (audio >= 0) {
                ex.selectTrack(audio);
                ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                copyRange(ex, aOut, buf, info, muxer, startUs, endUs, false);
            }
            muxer.stop();
            started = false;
            return new File(outPath).length() > 0;
        } catch (Throwable t) {
            return false;
        } finally {
            if (muxer != null) {
                try { if (started) muxer.stop(); } catch (Throwable ignored) { }
                try { muxer.release(); } catch (Throwable ignored) { }
            }
            if (ex != null) {
                try { ex.release(); } catch (Throwable ignored) { }
            }
        }
    }

    @SuppressLint("WrongConstant")
    private static void copyRange(MediaExtractor ex, int outTrack, ByteBuffer buf,
                                  MediaCodec.BufferInfo info, MediaMuxer muxer,
                                  long startUs, long endUs, boolean skipBeforeKey) {
        boolean first = true;
        while (true) {
            long t = ex.getSampleTime();
            if (t < 0 || t > endUs) break;
            int size = ex.readSampleData(buf, 0);
            if (size < 0) break;
            int flags = ex.getSampleFlags();
            int codecFlags = 0;
            if ((flags & MediaExtractor.SAMPLE_FLAG_SYNC) != 0)
                codecFlags |= MediaCodec.BUFFER_FLAG_KEY_FRAME;
            if ((flags & MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0)
                codecFlags |= BUFFER_FLAG_PARTIAL_FRAME;
            if (t < startUs) { ex.advance(); continue; }
            if (first && skipBeforeKey && (codecFlags & MediaCodec.BUFFER_FLAG_KEY_FRAME) == 0) {
                ex.advance();
                continue;
            }
            first = false;
            info.offset = 0;
            info.size = size;
            info.presentationTimeUs = t - startUs;
            info.flags = codecFlags;
            muxer.writeSampleData(outTrack, buf, info);
            ex.advance();
        }
    }

    private static String mimeOf(MediaFormat f) {
        try {
            return f.getString(MediaFormat.KEY_MIME);
        } catch (Throwable t) {
            return null;
        }
    }

    @SuppressLint("WrongConstant")
    private static void copyTrack(MediaExtractor ex, int outTrack, ByteBuffer buf,
                                  MediaCodec.BufferInfo info, MediaMuxer muxer,
                                  boolean skipUntilKeyFrame) {
        copyTrack(ex, outTrack, buf, info, muxer, skipUntilKeyFrame, null, 0, 100, 0, null);
    }

    @SuppressLint("WrongConstant")
    private static void copyTrack(MediaExtractor ex, int outTrack, ByteBuffer buf,
                                  MediaCodec.BufferInfo info, MediaMuxer muxer,
                                  boolean skipUntilKeyFrame, ProgressListener listener,
                                  int startPct, int endPct, long durationUs, String stage) {
        boolean first = true;
        int lastReported = Integer.MIN_VALUE;
        while (true) {
            int size = ex.readSampleData(buf, 0);
            if (size < 0) break;
            int flags = ex.getSampleFlags();
            int codecFlags = 0;
            if ((flags & MediaExtractor.SAMPLE_FLAG_SYNC) != 0)
                codecFlags |= MediaCodec.BUFFER_FLAG_KEY_FRAME;
            if ((flags & MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0)
                codecFlags |= BUFFER_FLAG_PARTIAL_FRAME;
            long sampleTimeUs = ex.getSampleTime();
            // mp4 要求画面第一帧是关键帧，否则部分播放器会黑屏
            if (first && skipUntilKeyFrame && (codecFlags & MediaCodec.BUFFER_FLAG_KEY_FRAME) == 0) {
                ex.advance();
                continue;
            }
            first = false;
            info.offset = 0;
            info.size = size;
            info.presentationTimeUs = sampleTimeUs;
            info.flags = codecFlags;
            muxer.writeSampleData(outTrack, buf, info);
            if (listener != null) {
                int pct = -1;
                if (durationUs > 0 && sampleTimeUs >= 0) {
                    long clamped = Math.min(sampleTimeUs, durationUs);
                    pct = startPct + (int) ((endPct - startPct) * clamped / durationUs);
                    if (pct < startPct) pct = startPct;
                    if (pct > endPct) pct = endPct;
                }
                if (pct != lastReported) {
                    lastReported = pct;
                    notifyProgress(listener, pct, stage);
                }
            }
            ex.advance();
        }
        if (listener != null && lastReported != endPct) {
            notifyProgress(listener, endPct, stage);
        }
    }

    /**
     * HLS AES-128-CBC 分片解密（无去填充，PKCS7 由 Python 侧统一处理）。
     *
     * Python 里 yt-dlp 的纯 Python AES 只有 ~65 KB/s，1.5MB 的分片要 20 多秒，
     * 手机上是 60 秒看门狗的几倍，加密 HLS 会一直失败；交给系统 javax.crypto
     * 走硬件加速后是毫秒级。
     */
    public static byte[] aesCbcDecrypt(byte[] data, byte[] key, byte[] iv) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        return cipher.doFinal(data);
    }

    private static void bindSource(MediaExtractor ex, Context ctx, String source) throws java.io.IOException {
        if (source != null && source.startsWith("content://")) {
            ex.setDataSource(ctx, Uri.parse(source), null);
        } else {
            ex.setDataSource(source);
        }
    }

    /**
     * 无损转换为标准 MP4：把视频轨和音频轨原样重新封装（等价 ffmpeg -c copy，不重编码）。
     * 适用于 HLS 下载得到的 .ts、.mkv、.flv、.mov 等容器；如果音频编码（如部分 Opus/Vorbis）
     * 无法装进 MP4，会退化为只封装画面轨的无声 MP4。
     *
     * @return 1 = 音视频完整封装；2 = 仅画面（原音频编码不兼容）；0 = 失败
     */
    public static int convertToMp4(Context ctx, String source, String outPath) {
        return convertToMp4(ctx, source, outPath, null);
    }

    public static int convertToMp4(Context ctx, String source, String outPath,
                                   ProgressListener listener) {
        MediaExtractor vEx = null, aEx = null;
        MediaMuxer muxer = null;
        boolean started = false;
        boolean success = false;
        try {
            notifyProgress(listener, 0, "正在准备…");
            vEx = new MediaExtractor();
            bindSource(vEx, ctx, source);
            int vTrack = -1, aTrack = -1;
            for (int i = 0; i < vEx.getTrackCount(); i++) {
                String mime = mimeOf(vEx.getTrackFormat(i));
                if (mime == null) continue;
                if (mime.startsWith("video/") && vTrack < 0) vTrack = i;
                else if (mime.startsWith("audio/") && aTrack < 0) aTrack = i;
            }
            if (vTrack < 0) return 0;

            MediaFormat vFmt = vEx.getTrackFormat(vTrack);
            int rotation = 0;
            try {
                if (vFmt.containsKey(MediaFormat.KEY_ROTATION)) {
                    rotation = vFmt.getInteger(MediaFormat.KEY_ROTATION);
                }
            } catch (Throwable ignored) {
            }
            vEx.selectTrack(vTrack);

            if (aTrack >= 0) {
                try {
                    aEx = new MediaExtractor();
                    bindSource(aEx, ctx, source);
                    aEx.selectTrack(aTrack);
                } catch (Throwable t) {
                    if (aEx != null) {
                        try { aEx.release(); } catch (Throwable ignored) { }
                    }
                    aEx = null;
                }
            }

            muxer = new MediaMuxer(outPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            if (rotation != 0) {
                try { muxer.setOrientationHint(rotation); } catch (Throwable ignored) { }
            }
            int vOut = muxer.addTrack(vFmt);
            int aOut = -1;
            int mode = 2;
            if (aEx != null) {
                try {
                    aOut = muxer.addTrack(aEx.getTrackFormat(aTrack));
                    mode = 1;
                } catch (Throwable t) {
                    aOut = -1;
                    mode = 2;
                }
            }
            muxer.start();
            started = true;

            ByteBuffer buf = ByteBuffer.allocate(BUF_SIZE);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long vDur = durationUsOf(vFmt);
            long aDur = 0;
            if (aOut >= 0) {
                try { aDur = durationUsOf(aEx.getTrackFormat(aTrack)); } catch (Throwable ignored) { }
            }
            int vEnd;
            if (aOut < 0) {
                vEnd = 99;
            } else if (vDur > 0 && aDur > 0) {
                double ratio = vDur / (double) (vDur + aDur);
                vEnd = (int) Math.round(95 * ratio);
                vEnd = Math.max(55, Math.min(88, vEnd));
            } else {
                vEnd = 82;
            }
            copyTrack(vEx, vOut, buf, info, muxer, true, listener,
                    1, vEnd, vDur, "正在处理画面…");
            if (aOut >= 0) {
                notifyProgress(listener, vEnd, "正在处理声音…");
                copyTrack(aEx, aOut, buf, info, muxer, false, listener,
                        vEnd, 99, aDur > 0 ? aDur : vDur, "正在处理声音…");
            }
            notifyProgress(listener, 99, "正在完成…");
            muxer.stop();
            started = false;
            success = new File(outPath).length() > 0;
            if (success) notifyProgress(listener, 100, "已完成");
            return success ? mode : 0;
        } catch (Throwable t) {
            return 0;
        } finally {
            if (muxer != null) {
                try {
                    if (started) muxer.stop();
                } catch (Throwable ignored) {
                }
                try { muxer.release(); } catch (Throwable ignored) { }
            }
            if (aEx != null) {
                try { aEx.release(); } catch (Throwable ignored) { }
            }
            if (vEx != null) {
                try { vEx.release(); } catch (Throwable ignored) { }
            }
            if (!success) {
                try { new File(outPath).delete(); } catch (Throwable ignored) { }
            }
        }
    }

    /**
     * 提取音轨：把视频里的音频单独导出成 m4a（同样是 -c copy）。
     *
     * @param source 文件路径或 content:// Uri
     */
    public static boolean extractAudio(Context ctx, String source, String outPath) {
        MediaExtractor ex = null;
        MediaMuxer muxer = null;
        boolean started = false;
        try {
            ex = new MediaExtractor();
            if (source != null && source.startsWith("content://")) {
                ex.setDataSource(ctx, Uri.parse(source), null);
            } else {
                if (source != null) {
                    ex.setDataSource(source);
                }
            }
            int track = -1;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                String mime = mimeOf(ex.getTrackFormat(i));
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    break;
                }
            }
            if (track < 0) return false;
            ex.selectTrack(track);

            muxer = new MediaMuxer(outPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int outTrack = muxer.addTrack(ex.getTrackFormat(track));
            muxer.start();
            started = true;

            ByteBuffer buf = ByteBuffer.allocate(BUF_SIZE);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            copyTrack(ex, outTrack, buf, info, muxer, false);

            muxer.stop();
            started = false;
            return new File(outPath).length() > 0;
        } catch (Throwable t) {
            return false;
        } finally {
            if (muxer != null) {
                try {
                    if (started) muxer.stop();
                } catch (Throwable ignored) {
                }
                try {
                    muxer.release();
                } catch (Throwable ignored) {
                }
            }
            if (ex != null) {
                try {
                    ex.release();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
