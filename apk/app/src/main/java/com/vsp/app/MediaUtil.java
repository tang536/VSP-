package com.vsp.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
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

    // ---------------- 去水印（逐帧解码 → 区域填充 → 重新编码） ----------------

    public static final int WM_RIGHT_BOTTOM = 0;
    public static final int WM_LEFT_BOTTOM = 1;
    public static final int WM_RIGHT_TOP = 2;
    public static final int WM_LEFT_TOP = 3;
    public static final int WM_BOTTOM_BAND = 4;

    /**
     * 去水印：把视频逐帧解码，用水印边缘附近的画面把水印区域填平，再重新编码成 H.264，
     * 音频轨原样搬过去（-c copy）。不做 AI 修补，所以处理过程是可见的逐帧进度。
     *
     * @return 成功返回 1；没有视频轨、编解码器不支持或中途失败返回 0
     */
    public static int removeWatermark(Context ctx, String source, String outPath,
                                      int region, ProgressListener listener) {
        WmTranscoder job = new WmTranscoder(ctx, source, outPath, region, listener);
        return job.run();
    }

    /** 解码 / 编码都在这里，音频最后用 copyTrack 原样搬，避免二次压缩声音。 */
    private static final class WmTranscoder {
        private static final long DEQ_TIMEOUT_US = 10000;

        private final Context ctx;
        private final String source;
        private final String outPath;
        private final int region;
        private final ProgressListener listener;

        private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        private MediaCodec decoder;
        private MediaCodec encoder;
        private MediaExtractor vEx;
        private MediaExtractor aEx;
        private MediaMuxer muxer;
        private ImageReader reader;
        private boolean muxStarted;
        private int vOut = -1;
        private int aOut = -1;
        private long frames;
        private long totalFrames;
        private boolean encoderEos;
        private boolean encoderEnded;
        private long audioDurUs;

        WmTranscoder(Context ctx, String source, String outPath, int region, ProgressListener listener) {
            this.ctx = ctx;
            this.source = source;
            this.outPath = outPath;
            this.region = region;
            this.listener = listener;
        }

        int run() {
            boolean ok = false;
            try {
                notifyProgress(listener, 0, "正在读取视频信息…");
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
                vEx.selectTrack(vTrack);

                int rotation = 0;
                try {
                    if (vFmt.containsKey(MediaFormat.KEY_ROTATION)) {
                        rotation = vFmt.getInteger(MediaFormat.KEY_ROTATION);
                    }
                } catch (Throwable ignored) {
                }

                String mime = vFmt.getString(MediaFormat.KEY_MIME);
                int width = vFmt.getInteger(MediaFormat.KEY_WIDTH);
                int height = vFmt.getInteger(MediaFormat.KEY_HEIGHT);
                int fps = 30;
                try {
                    if (vFmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        int f = vFmt.getInteger(MediaFormat.KEY_FRAME_RATE);
                        if (f > 0 && f <= 120) fps = f;
                    }
                } catch (Throwable ignored) {
                }
                int bitRate = Math.max(6_000_000, width * height * 5);
                try {
                    if (vFmt.containsKey(MediaFormat.KEY_BIT_RATE)) {
                        int b = vFmt.getInteger(MediaFormat.KEY_BIT_RATE);
                        if (b > 0) bitRate = Math.max(b, width * height * 3);
                    }
                } catch (Throwable ignored) {
                }

                // 模拟器/部分机型上的硬件解码器只认 Surface 输出，直接吃 ByteBuffer 会报 error_14，
                // 这里统一走 ImageReader：解码器画到 Surface，我们再把 YUV 帧读出来。
                reader = ImageReader.newInstance(width, height,
                        android.graphics.ImageFormat.YUV_420_888, 4);
                decoder = createSoftwareDecoder(mime);
                decoder.configure(vFmt, reader.getSurface(), null, 0);
                decoder.start();

                MediaFormat eFmt = MediaFormat.createVideoFormat("video/avc", width, height);
                eFmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
                eFmt.setInteger(MediaFormat.KEY_BIT_RATE, bitRate);
                eFmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
                eFmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
                encoder = MediaCodec.createEncoderByType("video/avc");
                encoder.configure(eFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                encoder.start();

                muxer = new MediaMuxer(outPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                if (rotation != 0) {
                    try { muxer.setOrientationHint(rotation); } catch (Throwable ignored) { }
                }
                if (aTrack >= 0) {
                    try {
                        aEx = new MediaExtractor();
                        bindSource(aEx, ctx, source);
                        aTrack = -1;
                        for (int i = 0; i < aEx.getTrackCount(); i++) {
                            String am = mimeOf(aEx.getTrackFormat(i));
                            if (am != null && am.startsWith("audio/")) {
                                aTrack = i;
                                break;
                            }
                        }
                        if (aTrack >= 0) {
                            MediaFormat aFmt = aEx.getTrackFormat(aTrack);
                            aEx.selectTrack(aTrack);
                            aOut = muxer.addTrack(aFmt);
                            audioDurUs = durationUsOf(aFmt);
                        }
                    } catch (Throwable t) {
                        aOut = -1;
                        if (aEx != null) {
                            try { aEx.release(); } catch (Throwable ignored) { }
                        }
                        aEx = null;
                    }
                }

                long durUs = durationUsOf(vFmt);
                long frameUs = 1_000_000L / Math.max(1, fps);
                totalFrames = durUs > 0 ? Math.max(1, durUs / frameUs) : 0;

                notifyProgress(listener, 1, "正在逐帧去除水印…");
                transcode();

                if (!muxStarted) return 0;
                notifyProgress(listener, 92, "正在封装声音…");
                if (aOut >= 0 && aEx != null) {
                    ByteBuffer buf = ByteBuffer.allocate(BUF_SIZE);
                    copyTrack(aEx, aOut, buf, info, muxer, false, listener, 92, 99,
                            audioDurUs > 0 ? audioDurUs : durUs, "正在封装声音…");
                }
                notifyProgress(listener, 99, "正在完成…");
                muxer.stop();
                muxStarted = false;
                ok = new File(outPath).length() > 0;
                if (ok) notifyProgress(listener, 100, "已完成");
                return ok ? 1 : 0;
            } catch (Throwable t) {
                String diag = "";
                if (t instanceof MediaCodec.CodecException) {
                    diag = " diag=" + ((MediaCodec.CodecException) t).getDiagnosticInfo()
                            + " recoverable=" + ((MediaCodec.CodecException) t).isRecoverable();
                }
                android.util.Log.e("VSP-WM", "removeWatermark failed: " + t + diag, t);
                return 0;
            } finally {
                releaseQuietly(decoder);
                releaseQuietly(encoder);
                if (reader != null) {
                    try { reader.close(); } catch (Throwable ignored) { }
                }
                if (muxer != null) {
                    try {
                        if (muxStarted) muxer.stop();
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
                if (!ok) {
                    try { new File(outPath).delete(); } catch (Throwable ignored) { }
                }
            }
        }

        private void transcode() {
            boolean srcDone = false;
            boolean decDone = false;
            while (!encoderEnded) {
                if (!srcDone) {
                    int inIdx = decoder.dequeueInputBuffer(DEQ_TIMEOUT_US);
                    if (inIdx >= 0) {
                        ByteBuffer ib = decoder.getInputBuffer(inIdx);
                        int size = ib == null ? -1 : vEx.readSampleData(ib, 0);
                        if (size < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            srcDone = true;
                        } else {
                            long pts = vEx.getSampleTime();
                            decoder.queueInputBuffer(inIdx, 0, size, pts, 0);
                            vEx.advance();
                        }
                    }
                }

                if (!decDone) {
                    int outIdx = decoder.dequeueOutputBuffer(info, DEQ_TIMEOUT_US);
                    if (outIdx >= 0) {
                        boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                        if (info.size > 0) {
                            decoder.releaseOutputBuffer(outIdx, true);
                            pumpDecodedFrames();
                            frames++;
                            if (totalFrames > 0) {
                                int pct = (int) Math.min(90, 2 + frames * 88 / totalFrames);
                                notifyProgress(listener, pct, "正在逐帧去除水印…");
                            }
                        } else {
                            decoder.releaseOutputBuffer(outIdx, true);
                            pumpDecodedFrames();
                        }
                        if (eos) decDone = true;
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        // 解码器可能报出实际宽高，编码器仍按源尺寸走，无需处理
                    }
                }

                if (decDone && !encoderEos) {
                    queueEncoderEos();
                }
                drainEncoder();
            }
        }

        private void onEncoderFormat() {
            if (muxStarted || encoder == null) return;
            vOut = muxer.addTrack(encoder.getOutputFormat());
            muxer.start();
            muxStarted = true;
        }

        private void writeEncoderOutput(int idx) {
            if (idx < 0) return;
            ByteBuffer buf = encoder.getOutputBuffer(idx);
            if (buf != null && info.size > 0 && muxStarted
                    && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                try {
                    muxer.writeSampleData(vOut, buf, info);
                } catch (Throwable ignored) {
                }
            }
            try { encoder.releaseOutputBuffer(idx, false); } catch (Throwable ignored) { }
        }

        /** 编码器有输出就取干净：写封装、记录 EOS，输入缓冲才不会一直排队等着。 */
        private void drainEncoder() {
            while (true) {
                int idx = encoder.dequeueOutputBuffer(info, encoderEos ? DEQ_TIMEOUT_US : 0);
                if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    onEncoderFormat();
                    continue;
                }
                if (idx < 0) return;
                boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                writeEncoderOutput(idx);
                if (eos) {
                    encoderEnded = true;
                    return;
                }
            }
        }

        private void queueEncoderEos() {
            int idx;
            do {
                idx = encoder.dequeueInputBuffer(DEQ_TIMEOUT_US);
                if (idx < 0) drainEncoder();
            } while (idx < 0);
            encoder.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            encoderEos = true;
        }

        /** 解码器每画好一帧就从 ImageReader 取出并送进编码器。 */
        private void pumpDecodedFrames() {
            if (reader == null) return;
            while (true) {
                Image img = null;
                try {
                    img = reader.acquireNextImage();
                } catch (Throwable ignored) {
                }
                if (img == null) return;
                try {
                    feedEncoder(img, img.getTimestamp() / 1000L);
                } finally {
                    try { img.close(); } catch (Throwable ignored) { }
                }
            }
        }

        /** 把解码帧搬进编码器，并在编码器里把水印区域填平。 */
        private void feedEncoder(Image src, long ptsUs) {
            int idx;
            while (true) {
                idx = encoder.dequeueInputBuffer(DEQ_TIMEOUT_US);
                if (idx >= 0) break;
                if (encoderEnded) throw new IllegalStateException("encoder closed early");
                drainEncoder();
            }
            Image dst = encoder.getInputImage(idx);
            if (dst == null) throw new IllegalStateException("encoder input image unavailable");
            int outW;
            int outH;
            try {
                outW = dst.getWidth();
                outH = dst.getHeight();
                copyImage(src, dst);
                eraseWatermark(dst);
            } finally {
                try { dst.close(); } catch (Throwable ignored) { }
            }
            encoder.queueInputBuffer(idx, 0, outW * outH * 3 / 2, ptsUs, 0);
        }

        /** 逐平面拷贝，兼容 I420 / NV12 的 rowStride、pixelStride 差异。 */
        private static void copyImage(Image src, Image dst) {
            int planes = Math.min(src.getPlanes().length, dst.getPlanes().length);
            for (int p = 0; p < planes; p++) {
                Image.Plane sp = src.getPlanes()[p];
                Image.Plane dp = dst.getPlanes()[p];
                int sw = p == 0 ? src.getWidth() : (src.getWidth() + 1) / 2;
                int sh = p == 0 ? src.getHeight() : (src.getHeight() + 1) / 2;
                int dw = p == 0 ? dst.getWidth() : (dst.getWidth() + 1) / 2;
                int dh = p == 0 ? dst.getHeight() : (dst.getHeight() + 1) / 2;
                int w = Math.min(sw, dw);
                int h = Math.min(sh, dh);
                int sRow = sp.getRowStride();
                int sPix = sp.getPixelStride();
                int dRow = dp.getRowStride();
                int dPix = dp.getPixelStride();
                ByteBuffer sb = sp.getBuffer();
                ByteBuffer db = dp.getBuffer();
                for (int y = 0; y < h; y++) {
                    int so = y * sRow;
                    int dobj = y * dRow;
                    if (sPix == 1 && dPix == 1) {
                        for (int x = 0; x < w; x++) {
                            db.put(dobj + x, sb.get(so + x));
                        }
                    } else {
                        for (int x = 0; x < w; x++) {
                            db.put(dobj + x * dPix, sb.get(so + x * sPix));
                        }
                    }
                }
            }
        }

        /**
         * 水印区域填充：用区域上方一行的亮度与左侧一列混出一块柔和过渡，
         * 色度同样从上方复制，避免留下彩色色块。
         */
        private void eraseWatermark(Image img) {
            int w = img.getWidth();
            int h = img.getHeight();
            if (w <= 0 || h <= 0) return;
            int bw = Math.max(8, (int) (w * 0.26f));
            int bh = Math.max(6, (int) (h * 0.15f));
            int x0, y0;
            switch (region) {
                case WM_LEFT_BOTTOM:
                    x0 = 0;
                    y0 = h - bh;
                    break;
                case WM_RIGHT_TOP:
                    x0 = w - bw;
                    y0 = 0;
                    break;
                case WM_LEFT_TOP:
                    x0 = 0;
                    y0 = 0;
                    break;
                case WM_BOTTOM_BAND:
                    x0 = 0;
                    y0 = h - bh;
                    bw = w;
                    break;
                default:
                    x0 = w - bw;
                    y0 = h - bh;
                    break;
            }
            int x1 = Math.min(w, x0 + bw);
            int y1 = Math.min(h, y0 + bh);
            if (x1 <= x0 || y1 <= y0) return;

            Image.Plane yPlane = img.getPlanes()[0];
            ByteBuffer yBuf = yPlane.getBuffer();
            int yRow = yPlane.getRowStride();
            int yPix = yPlane.getPixelStride();
            int srcRowY = y0 - 2 >= 0 ? y0 - 2 : Math.min(h - 1, y1 + 2);
            int srcColX = x0 - 2 >= 0 ? x0 - 2 : Math.min(w - 1, x1 + 2);
            for (int y = y0; y < y1; y++) {
                int rowOff = y * yRow;
                int upOff = srcRowY * yRow;
                for (int x = x0; x < x1; x++) {
                    int off = rowOff + x * yPix;
                    int up = yBuf.get(upOff + x * yPix) & 0xff;
                    int side = yBuf.get(rowOff + srcColX * yPix) & 0xff;
                    yBuf.put(off, (byte) ((up * 3 + side) / 4));
                }
            }

            int cx0 = x0 / 2, cx1 = Math.max(cx0 + 1, x1 / 2);
            int cy0 = y0 / 2, cy1 = Math.max(cy0 + 1, y1 / 2);
            int csy = Math.max(0, cy0 - 1);
            for (int p = 1; p < img.getPlanes().length; p++) {
                Image.Plane plane = img.getPlanes()[p];
                ByteBuffer buf = plane.getBuffer();
                int rowStride = plane.getRowStride();
                int pixStride = plane.getPixelStride();
                int maxCx = p == 1 ? (w + 1) / 2 : (w + 1) / 2;
                int maxCy = (h + 1) / 2;
                for (int y = Math.min(cy0, maxCy - 1); y < Math.min(cy1, maxCy); y++) {
                    int rowOff = y * rowStride;
                    int srcOff = Math.min(csy, maxCy - 1) * rowStride;
                    for (int x = Math.min(cx0, maxCx - 1); x < Math.min(cx1, maxCx); x++) {
                        buf.put(rowOff + x * pixStride, buf.get(srcOff + x * pixStride));
                    }
                }
            }
        }
    }

    /** 优先挑软件解码器：模拟器的 goldfish 硬解和软件编码器同时开时会报 error_14。 */
    private static MediaCodec createSoftwareDecoder(String mime) throws java.io.IOException {
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo ci : list.getCodecInfos()) {
                if (ci.isEncoder()) continue;
                for (String type : ci.getSupportedTypes()) {
                    if (!type.equalsIgnoreCase(mime)) continue;
                    String name = ci.getName();
                    boolean software = name.startsWith("c2.android.")
                            || name.startsWith("OMX.google.");
                    if (!software) continue;
                    try {
                        return MediaCodec.createByCodecName(name);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return MediaCodec.createDecoderByType(mime);
    }

    /**
     * 自动判断水印位置：抽几帧缩略图，比对角落/底边条与画面中心的帧间变化，
     * 水印是贴死的，变化明显小于画面主体，就落在那一块。
     *
     * @return WM_* 常量；识别不出时返回 WM_RIGHT_BOTTOM
     */
    public static int detectWatermarkRegion(Context ctx, String source) {
        android.media.MediaMetadataRetriever retriever = new android.media.MediaMetadataRetriever();
        try {
            if (source.startsWith("content:")) {
                retriever.setDataSource(ctx, Uri.parse(source));
            } else {
                retriever.setDataSource(source);
            }
            long durMs = 0;
            try {
                String d = retriever.extractMetadata(
                        android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (d != null) durMs = Long.parseLong(d);
            } catch (Throwable ignored) {
            }
            if (durMs <= 0) return WM_RIGHT_BOTTOM;

            final int w = 240;
            final int h = 135;
            final int[] right = {w - (int) (w * 0.26f), (int) (h * 0.15f), w, h};
            final int[] left = {0, (int) (h * 0.15f), (int) (w * 0.26f), h};
            final int[] rTop = {w - (int) (w * 0.26f), 0, w, (int) (h * 0.15f)};
            final int[] lTop = {0, 0, (int) (w * 0.26f), (int) (h * 0.15f)};
            final int[] band = {0, h - (int) (h * 0.12f), w, h};
            final int[] center = {(int) (w * 0.3f), (int) (h * 0.3f),
                    (int) (w * 0.7f), (int) (h * 0.7f)};
            final int[][] boxes = {right, left, rTop, lTop, band};

            int[] minLum = null;
            int[] maxLum = null;
            int frames = 0;
            final int samples = 8;
            for (int i = 1; i <= samples; i++) {
                long tUs = durMs * 1000L * i / (samples + 1);
                android.graphics.Bitmap bm = null;
                try {
                    bm = android.os.Build.VERSION.SDK_INT >= 27
                            ? retriever.getScaledFrameAtTime(tUs,
                            android.media.MediaMetadataRetriever.OPTION_CLOSEST, w, h)
                            : retriever.getFrameAtTime(tUs,
                            android.media.MediaMetadataRetriever.OPTION_CLOSEST);
                } catch (Throwable ignored) {
                }
                if (bm == null) continue;
                if (bm.getWidth() != w || bm.getHeight() != h) {
                    android.graphics.Bitmap scaled = android.graphics.Bitmap.createScaledBitmap(bm, w, h, true);
                    if (scaled != bm) bm.recycle();
                    bm = scaled;
                }
                int[] px = new int[w * h];
                bm.getPixels(px, 0, w, 0, 0, w, h);
                bm.recycle();
                int[] lum = new int[w * h];
                for (int p = 0; p < lum.length; p++) {
                    int c = px[p];
                    lum[p] = ((c >> 16 & 0xff) * 77 + (c >> 8 & 0xff) * 150 + (c & 0xff) * 29) >> 8;
                }
                if (minLum == null) {
                    minLum = lum.clone();
                    maxLum = lum.clone();
                } else {
                    for (int p = 0; p < lum.length; p++) {
                        if (lum[p] < minLum[p]) minLum[p] = lum[p];
                        if (lum[p] > maxLum[p]) maxLum[p] = lum[p];
                    }
                }
                frames++;
            }
            if (frames < 3) return WM_RIGHT_BOTTOM;

            // 水印是贴死的像素：比较整段抽帧里的亮度波动，波动小的像素占比高的那块就是水印区
            double[] staticRatios = new double[boxes.length];
            for (int b = 0; b < boxes.length; b++) {
                staticRatios[b] = staticRatio(minLum, maxLum, w, boxes[b], 12);
            }
            double centerStatic = staticRatio(minLum, maxLum, w, center, 12);
            // 整段几乎不动（纯色/静止镜头）时判断不可靠，按最常见的右下角处理
            if (centerStatic > 0.6) return WM_RIGHT_BOTTOM;

            int best = 0;
            for (int i = 1; i < 4; i++) if (staticRatios[i] > staticRatios[best]) best = i;
            if (staticRatios[best] > centerStatic + 0.12 && staticRatios[best] > 0.12) {
                switch (best) {
                    case 1: return WM_LEFT_BOTTOM;
                    case 2: return WM_RIGHT_TOP;
                    case 3: return WM_LEFT_TOP;
                    default: return WM_RIGHT_BOTTOM;
                }
            }
            if (staticRatios[4] > centerStatic + 0.06) return WM_BOTTOM_BAND;
            return WM_RIGHT_BOTTOM;
        } catch (Throwable t) {
            return WM_RIGHT_BOTTOM;
        } finally {
            try { retriever.release(); } catch (Throwable ignored) { }
        }
    }

    private static double staticRatio(int[] min, int[] max, int width, int[] box, int tolerance) {
        int x0 = Math.max(0, box[0]), y0 = Math.max(0, box[1]);
        int x1 = Math.min(width, box[2]), y1 = Math.min(min.length / width, box[3]);
        if (x1 <= x0 || y1 <= y0) return 0;
        int still = 0, total = 0;
        for (int y = y0; y < y1; y++) {
            int row = y * width;
            for (int x = x0; x < x1; x++) {
                if (max[row + x] - min[row + x] <= tolerance) still++;
                total++;
            }
        }
        return total == 0 ? 0 : (double) still / total;
    }

    private static void releaseQuietly(MediaCodec codec) {
        if (codec == null) return;
        try { codec.stop(); } catch (Throwable ignored) { }
        try { codec.release(); } catch (Throwable ignored) { }
    }
}
