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
import java.util.ArrayList;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

 
           

                                              
                             
                                                 
 
public final class MediaUtil {

    
    
    private static final int BUFFER_FLAG_PARTIAL_FRAME = 4;

    private MediaUtil() {
    }

    private static final int BUF_SIZE = 4 * 1024 * 1024;

                                                          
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

     
                                                          
                                                                   
                                  
      
                                                   
     
    public static int convertToMp4(Context ctx, String source, String outPath) {
        return convertToMp4(ctx, source, outPath, null);
    }

    public static int convertToMp4(Context ctx, String source, String outPath,
                                   ProgressListener listener) {
        int mode = convertToMp4Once(ctx, source, outPath, listener, true);
        if (mode <= 0) {
            mode = convertToMp4Once(ctx, source, outPath, listener, false);
        }
        return mode;
    }

    private static int convertToMp4Once(Context ctx, String source, String outPath,
                                        ProgressListener listener, boolean includeAudio) {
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

            if (includeAudio && aTrack >= 0) {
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

     
                                          
      
                                         
     
    public static boolean extractAudio(Context ctx, String source, String outPath) {
        MediaExtractor ex = null;
        MediaMuxer muxer = null;
        boolean started = false;
        boolean success = false;
        boolean touchedOutput = false;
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

            touchedOutput = true;
            muxer = new MediaMuxer(outPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int outTrack = muxer.addTrack(ex.getTrackFormat(track));
            muxer.start();
            started = true;

            ByteBuffer buf = ByteBuffer.allocate(BUF_SIZE);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            copyTrack(ex, outTrack, buf, info, muxer, false);

            muxer.stop();
            started = false;
            success = new File(outPath).length() > 0;
            return success;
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
            if (!success && touchedOutput) {
                try {
                    new File(outPath).delete();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    


     
                                                  
                                                 
      
                                            
     
    public static int removeWatermark(Context ctx, String source, String outPath,
                                      float[][] normRects, ProgressListener listener) {
        WmTranscoder job = new WmTranscoder(ctx, source, outPath, normRects, listener);
        return job.run();
    }

    private static int[][] toEncodedPixelRects(float[][] normRects, int rotation, int w, int h) {
        if (normRects == null || normRects.length == 0 || w <= 0 || h <= 0) return new int[0][];
        int rot = ((rotation % 360) + 360) % 360;
        int maxW = w & ~1, maxH = h & ~1;
        List<int[]> out = new ArrayList<>();
        for (float[] r : normRects) {
            if (r == null || r.length < 4) continue;
            float u0 = Math.max(0f, Math.min(1f, r[0])), v0 = Math.max(0f, Math.min(1f, r[1]));
            float u1 = Math.max(u0, Math.min(1f, r[2])), v1 = Math.max(v0, Math.min(1f, r[3]));
            float[][] corners = {{u0, v0}, {u1, v0}, {u0, v1}, {u1, v1}};
            float minX = 1f, maxX = 0f, minY = 1f, maxY = 0f;
            for (float[] c : corners) {
                float u = c[0], v = c[1], X, Y;
                if (rot == 90) { X = v; Y = 1f - u; }
                else if (rot == 180) { X = 1f - u; Y = 1f - v; }
                else if (rot == 270) { X = 1f - v; Y = u; }
                else { X = u; Y = v; }
                if (X < minX) minX = X;
                if (X > maxX) maxX = X;
                if (Y < minY) minY = Y;
                if (Y > maxY) maxY = Y;
            }
            int x0 = Math.max(0, Math.min(maxW - 2, Math.round(minX * maxW) & ~1));
            int x1 = Math.min(maxW, Math.max(x0 + 2, (Math.round(maxX * maxW) + 1) & ~1));
            int y0 = Math.max(0, Math.min(maxH - 2, Math.round(minY * maxH) & ~1));
            int y1 = Math.min(maxH, Math.max(y0 + 2, (Math.round(maxY * maxH) + 1) & ~1));
            if (x1 - x0 >= 4 && y1 - y0 >= 4) out.add(new int[]{x0, y0, x1, y1});
        }
        return out.toArray(new int[0][]);
    }

                                                
    private static final class WmTranscoder {
        private static final long DEQ_TIMEOUT_US = 10000;

        private final Context ctx;
        private final String source;
        private final String outPath;
        private final float[][] normRects;
        private int[][] pixelRects;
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

        WmTranscoder(Context ctx, String source, String outPath, float[][] normRects, ProgressListener listener) {
            this.ctx = ctx;
            this.source = source;
            this.outPath = outPath;
            this.normRects = normRects;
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
                int bitRate = Math.max(2_000_000, Math.min(12_000_000, (int) (width * (long) height * 2)));
                try {
                    if (vFmt.containsKey(MediaFormat.KEY_BIT_RATE)) {
                        int b = vFmt.getInteger(MediaFormat.KEY_BIT_RATE);
                        if (b > 0) bitRate = Math.max(1_200_000, Math.min(b, 16_000_000));
                    }
                } catch (Throwable ignored) {
                }

                
                
                pixelRects = toEncodedPixelRects(normRects, rotation, width, height);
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
                    try {
                        ByteBuffer buf = ByteBuffer.allocate(BUF_SIZE);
                        copyTrack(aEx, aOut, buf, info, muxer, false, listener, 92, 99,
                                audioDurUs > 0 ? audioDurUs : durUs, "正在封装声音…");
                    } catch (Throwable audioErr) {
                        android.util.Log.w("VSP-WM", "audio mux skipped: " + audioErr);
                    }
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

         
                                          
                              
         
        private static final int TPL_STEP = 2;
        private int trackScale = 2;
        private int thumbW, thumbH;
        private int[] thumbLum, thumbHp;
        private int[][] trackRects;
        private boolean[] trackActive, trackOk;
        private float[] trackPx, trackPy;
        private int[] trackLost;
        private float[][] trackNumT;
        private double[] trackNt;
        private int[] trackSxn, trackSyn;
        private int[] trackBwPx, trackBhPx;
        private boolean trackTplReady = false;
        private int trackFrame = 0;
        private double hpBestR;
        private int hpBestX, hpBestY;

        private void eraseWatermark(Image img) {
            if (pixelRects == null || pixelRects.length == 0) return;
            final int w = img.getWidth(), h = img.getHeight();
            Image.Plane yPlane = img.getPlanes()[0];
            if (yPlane == null || yPlane.getBuffer() == null) return;

            if (thumbLum == null) {
                trackScale = w >= 1800 ? 3 : 2;
                thumbW = Math.max(32, w / trackScale);
                thumbH = Math.max(32, h / trackScale);
                thumbLum = new int[thumbW * thumbH];
                thumbHp = new int[thumbW * thumbH];
                int n = pixelRects.length;
                trackRects = new int[n][4];
                trackActive = new boolean[n];
                trackOk = new boolean[n];
                trackPx = new float[n];
                trackPy = new float[n];
                trackLost = new int[n];
                trackNumT = new float[n][];
                trackNt = new double[n];
                trackSxn = new int[n];
                trackSyn = new int[n];
                trackBwPx = new int[n];
                trackBhPx = new int[n];
                for (int i = 0; i < n; i++) {
                    int[] r = pixelRects[i];
                    trackRects[i] = new int[]{r[0], r[1], r[2], r[3]};
                    trackBwPx[i] = Math.max(4, Math.min(w & ~1, (r[2] - r[0]) & ~1));
                    trackBhPx[i] = Math.max(4, Math.min(h & ~1, (r[3] - r[1]) & ~1));
                    int tw = Math.max(16, Math.min(thumbW - 2, Math.round(trackBwPx[i] / (float) trackScale)));
                    int th = Math.max(12, Math.min(thumbH - 2, Math.round(trackBhPx[i] / (float) trackScale)));
                    trackSxn[i] = tw / TPL_STEP;
                    trackSyn[i] = th / TPL_STEP;
                    trackPx[i] = Math.max(0, Math.min(thumbW - tw, r[0] / (float) trackScale));
                    trackPy[i] = Math.max(0, Math.min(thumbH - th, r[1] / (float) trackScale));
                    trackActive[i] = false;
                }
            }

            buildThumbHp(yPlane, w, h);
            if (!trackTplReady) {
                buildTemplatesFromPreview(w, h);
                trackTplReady = true;
            }

            for (int i = 0; i < trackRects.length; i++) {
                if (!trackOk[i]) continue;
                if (trackFrame == 0) {
                    searchHpWindow(trackNumT[i], trackNt[i], trackSxn[i], trackSyn[i], 0, 0, thumbW - trackSxn[i]*TPL_STEP - 2, thumbH - trackSyn[i]*TPL_STEP - 2, 2);
                    int gx = hpBestX, gy = hpBestY;
                    double gr = hpBestR;
                    searchHpWindow(trackNumT[i], trackNt[i], trackSxn[i], trackSyn[i], gx - 3, gy - 3, gx + 3, gy + 3, 1);
                    if (gr > hpBestR) { hpBestR = gr; hpBestX = gx; hpBestY = gy; }
                    if (hpBestR > 0.42) {
                        trackActive[i] = true;
                        trackPx[i] = hpBestX;
                        trackPy[i] = hpBestY;
                    } else {
                        trackActive[i] = false;
                    }
                } else if (trackActive[i]) {
                    int cx = Math.round(trackPx[i]), cy = Math.round(trackPy[i]);
                    searchHpWindow(trackNumT[i], trackNt[i], trackSxn[i], trackSyn[i], cx - 10, cy - 10, cx + 10, cy + 10, 1);
                    if (hpBestR > 0.36) {
                        trackPx[i] = hpBestX;
                        trackPy[i] = hpBestY;
                        trackLost[i] = 0;
                    } else {
                        trackLost[i]++;
                        if (trackLost[i] >= 2) trackActive[i] = false;
                    }
                } else if (trackFrame % 4 == i % 4) {
                    searchHpWindow(trackNumT[i], trackNt[i], trackSxn[i], trackSyn[i], 0, 0, thumbW - trackSxn[i]*TPL_STEP - 2, thumbH - trackSyn[i]*TPL_STEP - 2, 2);
                    if (hpBestR > 0.40) {
                        int gx = hpBestX, gy = hpBestY;
                        searchHpWindow(trackNumT[i], trackNt[i], trackSxn[i], trackSyn[i], gx - 4, gy - 4, gx + 4, gy + 4, 1);
                        if (hpBestR > 0.50) {
                            trackActive[i] = true;
                            trackPx[i] = hpBestX;
                            trackPy[i] = hpBestY;
                            trackLost[i] = 0;
                        }
                    }
                }
            }
            trackFrame++;

            for (int i = 0; i < trackRects.length; i++) {
                int nx0, ny0, nx1, ny1;
                if (trackOk[i]) {
                    if (!trackActive[i]) continue;
                    int maxW = w & ~1, maxH = h & ~1;
                    int px0 = Math.round(trackPx[i] * trackScale) & ~1;
                    int py0 = Math.round(trackPy[i] * trackScale) & ~1;
                    nx0 = Math.max(0, px0 - 4) & ~1;
                    ny0 = Math.max(0, py0 - 4) & ~1;
                    nx1 = Math.min(maxW, px0 + trackBwPx[i] + 4) & ~1;
                    ny1 = Math.min(maxH, py0 + trackBhPx[i] + 4) & ~1;
                } else {
                    nx0 = pixelRects[i][0]; ny0 = pixelRects[i][1];
                    nx1 = pixelRects[i][2]; ny1 = pixelRects[i][3];
                }
                trackRects[i][0] = nx0; trackRects[i][1] = ny0;
                trackRects[i][2] = nx1; trackRects[i][3] = ny1;
                erasePlaneRect(yPlane, w, h, nx0, ny0, nx1, ny1);
                for (int p = 1; p < img.getPlanes().length; p++) {
                    erasePlaneRect(img.getPlanes()[p], (w + 1) / 2, (h + 1) / 2,
                            nx0 / 2, ny0 / 2, nx1 / 2, ny1 / 2);
                }
            }
        }

        private static void applyHighPass(int[] lum, int[] hp, int w, int h) {
            for (int y = 0; y < h; y++) {
                int row = y * w;
                hp[row] = 0; hp[row+1] = 0; hp[row+w-2] = 0; hp[row+w-1] = 0;
                for (int x = 2; x < w - 2; x++) {
                    if (x >= 3 && x < w - 3) {
                        hp[row + x] = lum[row + x] - (lum[row + x - 3] + lum[row + x + 3]) / 2;
                    } else {
                        hp[row + x] = 0;
                    }
                }
            }
        }

        private void buildTemplatesFromPreview(int encW, int encH) {
            android.graphics.Bitmap pv = decodePreviewFrame(ctx, source);
            try {
                if (pv != null) {
                    int rot = 0;
                    android.media.MediaMetadataRetriever r2 = new android.media.MediaMetadataRetriever();
                    try {
                        if (source.startsWith("content:")) r2.setDataSource(ctx, Uri.parse(source));
                        else r2.setDataSource(source);
                        String rs = r2.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
                        if (rs != null) rot = Integer.parseInt(rs);
                    } catch (Throwable ignored) {
                    } finally {
                        try { r2.release(); } catch (Throwable ignored) { }
                    }
                    rot = ((rot % 360) + 360) % 360;
                    android.graphics.Bitmap visRef = pv;
                    if (rot != 0) {
                        android.graphics.Matrix mat = new android.graphics.Matrix();
                        mat.postRotate(-rot);
                        android.graphics.Bitmap rotatedBack = android.graphics.Bitmap.createBitmap(pv, 0, 0, pv.getWidth(), pv.getHeight(), mat, true);
                        if (rotatedBack != pv) visRef = rotatedBack;
                    }
                    int pw = visRef.getWidth(), ph = visRef.getHeight();
                    int[] px = new int[pw * ph];
                    visRef.getPixels(px, 0, pw, 0, 0, pw, ph);
                    int[] refLum = new int[thumbW * thumbH];
                    int[] refHp = new int[thumbW * thumbH];
                    for (int y = 0; y < thumbH; y++) {
                        int py = Math.min(ph - 1, Math.round(y * (ph / (float) thumbH)));
                        for (int x = 0; x < thumbW; x++) {
                            int xx = Math.min(pw - 1, Math.round(x * (pw / (float) thumbW)));
                            int c = px[py * pw + xx];
                            refLum[y * thumbW + x] = ((c >> 16 & 0xff) * 77 + (c >> 8 & 0xff) * 150 + (c & 0xff) * 29) >> 8;
                        }
                    }
                    applyHighPass(refLum, refHp, thumbW, thumbH);
                    if (visRef != pv) visRef.recycle();

                    for (int i = 0; i < trackRects.length; i++) {
                        int ox = Math.max(0, Math.min(thumbW - trackSxn[i]*TPL_STEP - 1, Math.round(trackPx[i])));
                        int oy = Math.max(0, Math.min(thumbH - trackSyn[i]*TPL_STEP - 1, Math.round(trackPy[i])));
                        trackPx[i] = ox;
                        trackPy[i] = oy;
                        int n = trackSxn[i] * trackSyn[i];
                        if (n < 32) { trackOk[i] = false; continue; }
                        float[] tp = new float[n];
                        double mt = 0;
                        int k = 0;
                        for (int yy = 0; yy < trackSyn[i]; yy++) {
                            int b = (oy + yy * TPL_STEP) * thumbW + ox;
                            for (int xx = 0; xx < trackSxn[i]; xx++) {
                                float v = refHp[b + xx * TPL_STEP];
                                tp[k++] = v;
                                mt += v;
                            }
                        }
                        mt /= n;
                        float[] numT = new float[n];
                        double nt2 = 0;
                        for (int j = 0; j < n; j++) {
                            numT[j] = (float) (tp[j] - mt);
                            nt2 += numT[j] * numT[j];
                        }
                        double nt = Math.sqrt(nt2);
                        trackNumT[i] = numT;
                        trackNt[i] = nt;
                        trackOk[i] = nt > 30;
                    }
                } else {
                    for (int i = 0; i < trackRects.length; i++) trackOk[i] = false;
                }
            } catch (Throwable t) {
                android.util.Log.e("VSP-WM", "buildTemplates err", t);
                for (int i = 0; i < trackRects.length; i++) trackOk[i] = false;
            } finally {
                if (pv != null && !pv.isRecycled()) pv.recycle();
            }
        }

        private void buildThumbHp(Image.Plane yp, int w, int h) {
            ByteBuffer buf = yp.getBuffer();
            final int rs = yp.getRowStride(), ps = yp.getPixelStride(), lim = buf.limit();
            for (int y = 0; y < thumbH; y++) {
                int sy = Math.min(h - 1, y * trackScale);
                int rowBase = sy * rs;
                int dst = y * thumbW;
                for (int x = 0; x < thumbW; x++) {
                    int sx = Math.min(w - 1, x * trackScale);
                    int pos = rowBase + sx * ps;
                    thumbLum[dst + x] = pos >= 0 && pos < lim ? (buf.get(pos) & 0xff) : 0;
                }
            }
            applyHighPass(thumbLum, thumbHp, thumbW, thumbH);
        }

        private void searchHpWindow(float[] numT, double nt, int sxn, int syn, int x0, int y0, int x1, int y1, int step) {
            double best = -2;
            int bx = x0, by = y0;
            final int maxX = thumbW - (sxn - 1) * TPL_STEP - 1;
            final int maxY = thumbH - (syn - 1) * TPL_STEP - 1;
            x0 = Math.max(0, x0); y0 = Math.max(0, y0);
            x1 = Math.min(maxX, x1); y1 = Math.min(maxY, y1);
            final int n = sxn * syn;
            final int st = TPL_STEP, tw = thumbW;
            final int[] wm = thumbHp;
            for (int ty = y0; ty <= y1; ty += step) {
                for (int tx = x0; tx <= x1; tx += step) {
                    double dot = 0, s1 = 0, s2 = 0;
                    int idx = 0;
                    for (int yy = 0; yy < syn; yy++) {
                        int b = (ty + yy * st) * tw + tx;
                        for (int xx = 0; xx < sxn; xx++) {
                            double v = wm[b + xx * st];
                            dot += numT[idx++] * v;
                            s1 += v;
                            s2 += v * v;
                        }
                    }
                    double sVar = s2 - s1 * s1 / n;
                    double r = sVar < 50 ? -1 : dot / (nt * Math.sqrt(sVar));
                    if (r > best) { best = r; bx = tx; by = ty; }
                }
            }
            hpBestR = best; hpBestX = bx; hpBestY = by;
        }

        private void erasePlaneRect(Image.Plane plane, int planeW, int planeH,
                                    int rx0, int ry0, int rx1, int ry1) {
            if (plane == null || planeW < 2 || planeH < 2) return;
            ByteBuffer buf = plane.getBuffer();
            if (buf == null) return;
            final int rowStride = plane.getRowStride(), pixStride = plane.getPixelStride();
            final int limit = buf.limit();
            int x0 = Math.max(0, Math.min(planeW - 2, rx0));
            int x1 = Math.max(x0 + 1, Math.min(planeW, rx1));
            int y0 = Math.max(0, Math.min(planeH - 2, ry0));
            int y1 = Math.max(y0 + 1, Math.min(planeH, ry1));

            final int yt = y0 >= 5 ? y0 - 4 : -1;
            final int yb = y1 + 4 < planeH ? y1 + 4 : -1;
            final int xl = x0 >= 5 ? x0 - 4 : -1;
            final int xr = x1 + 4 < planeW ? x1 + 4 : -1;
            if (yt < 0 && yb < 0 && xl < 0 && xr < 0) return;

            final int bw = x1 - x0, bh = y1 - y0;
            float[] topArr = yt >= 0 ? new float[bw] : null;
            float[] botArr = yb >= 0 ? new float[bw] : null;
            float[] leftArr = xl >= 0 ? new float[bh] : null;
            float[] rightArr = xr >= 0 ? new float[bh] : null;

            for (int x = x0; x < x1; x++) {
                if (topArr != null) topArr[x - x0] = rowMean(buf, limit, yt, x, rowStride, pixStride, true, planeW, 1);
                if (botArr != null) botArr[x - x0] = rowMean(buf, limit, yb, x, rowStride, pixStride, true, planeW, 1);
            }
            if (yt < 0 || yb < 0) {
                for (int y = y0; y < y1; y++) {
                    if (xl >= 0) leftArr[y - y0] = rowMean(buf, limit, y, xl, rowStride, pixStride, false, planeH, 4);
                    if (xr >= 0) rightArr[y - y0] = rowMean(buf, limit, y, xr, rowStride, pixStride, false, planeH, 4);
                }
            }

            final float[] wTable = new float[Math.max(bw, bh) + 16];
            for (int d = 0; d < wTable.length; d++) wTable[d] = (float) (1.0 / Math.pow(d + 1, 1.2));

            for (int y = y0; y < y1; y++) {
                int rowBase = y * rowStride;
                for (int x = x0; x < x1; x++) {
                    int pos = rowBase + x * pixStride;
                    if (pos < 0 || pos >= limit) continue;
                    float num = 0f, den = 0f;
                    if (yt >= 0) {
                        float w = wTable[y - yt];
                        num += w * topArr[x - x0]; den += w;
                    }
                    if (yb >= 0) {
                        float w = wTable[yb - y];
                        num += w * botArr[x - x0]; den += w;
                    }
                    if (den == 0f && leftArr != null) {
                        float w = wTable[x - xl];
                        num += w * leftArr[y - y0]; den += w;
                    }
                    if (den == 0f && rightArr != null) {
                        float w = wTable[xr - x];
                        num += w * rightArr[y - y0]; den += w;
                    }
                    if (den > 0f) buf.put(pos, (byte) Math.max(0, Math.min(255, Math.round(num / den))));
                }
            }
        }

        private float rowMean(ByteBuffer buf, int limit, int fixedA, int b, int rowStride, int pixStride,
                              boolean horizontal, int planeSize, int rad) {
            float sum = 0f;
            int count = 0;
            for (int k = b - rad; k <= b + rad; k++) {
                if (k < 0 || k >= planeSize) continue;
                int pos = horizontal ? (fixedA * rowStride + k * pixStride) : (k * rowStride + fixedA * pixStride);
                if (pos >= 0 && pos < limit) { sum += (buf.get(pos) & 0xff); count++; }
            }
            return count > 0 ? sum / count : 128f;
        }
    }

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

     
                                          
                                
      
                                              
     
    public static final class WatermarkPreview {
        public final android.graphics.Bitmap frame;
        public final float[][] boxes;

        WatermarkPreview(android.graphics.Bitmap frame, float[][] boxes) {
            this.frame = frame;
            this.boxes = boxes;
        }
    }

    public static WatermarkPreview analyzeWatermarkPreview(Context ctx, String source) {
        android.graphics.Bitmap bm = decodePreviewFrame(ctx, source);
        float[][] boxes = new float[0][];
        if (bm != null) {
            try {
                boxes = detectTextBoxesInFrame(bm);
            } catch (Throwable t) {
                android.util.Log.w("VSP-WM", "detect boxes err: " + t);
            }
        }
        return new WatermarkPreview(bm, boxes);
    }

    private static android.graphics.Bitmap decodePreviewFrame(Context ctx, String source) {
        android.media.MediaMetadataRetriever retriever = new android.media.MediaMetadataRetriever();
        try {
            android.os.ParcelFileDescriptor pfd = null;
            try {
                if (source.startsWith("content:")) {
                    pfd = ctx.getContentResolver().openFileDescriptor(Uri.parse(source), "r");
                } else {
                    pfd = android.os.ParcelFileDescriptor.open(new java.io.File(source), android.os.ParcelFileDescriptor.MODE_READ_ONLY);
                }
                if (pfd != null) retriever.setDataSource(pfd.getFileDescriptor());
                else if (source.startsWith("content:")) retriever.setDataSource(ctx, Uri.parse(source));
                else retriever.setDataSource(source);
            } finally {
                if (pfd != null) { try { pfd.close(); } catch (Throwable ignored) { } }
            }
            long durMs = 0;
            try {
                String d = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (d != null) durMs = Long.parseLong(d);
            } catch (Throwable ignored) {
            }
            int rotation = 0, vw = 0, vh = 0;
            try {
                String r = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
                if (r != null) rotation = Integer.parseInt(r);
                String w = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                String h = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                if (w != null) vw = Integer.parseInt(w);
                if (h != null) vh = Integer.parseInt(h);
            } catch (Throwable ignored) {
            }
            if (rotation % 180 != 0) { int t = vw; vw = vh; vh = t; }
            if (vw <= 0 || vh <= 0) { vw = 360; vh = 640; }
            final int tw = vw >= vh ? 640 : 360;
            final int th = Math.max(120, Math.round(tw * (float) vh / vw));

            android.graphics.Bitmap bm = null;
            long[] candidates = durMs > 0
                    ? new long[]{durMs * 1000L / 8, durMs * 1000L / 4, 1_000_000L, durMs * 1000L / 2, 0L}
                    : new long[]{1_000_000L, 500_000L, 0L};
            for (long tUs : candidates) {
                try {
                    bm = retriever.getFrameAtTime(tUs, android.media.MediaMetadataRetriever.OPTION_CLOSEST);
                    if (bm != null) break;
                } catch (Throwable ignored) {
                }
                try {
                    bm = retriever.getFrameAtTime(tUs, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    if (bm != null) break;
                } catch (Throwable ignored) {
                }
            }
            if (bm == null) {
                try { bm = retriever.getFrameAtTime(0L, android.media.MediaMetadataRetriever.OPTION_CLOSEST); } catch (Throwable ignored) { }
            }
            if (bm == null) return null;
            if (android.os.Build.VERSION.SDK_INT >= 26 && bm.getConfig() == android.graphics.Bitmap.Config.HARDWARE) {
                android.graphics.Bitmap soft = bm.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
                if (soft != null) { bm.recycle(); bm = soft; }
            } else if (bm.getConfig() == null) {
                android.graphics.Bitmap soft = bm.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
                if (soft != null) { bm.recycle(); bm = soft; }
            }
            if (bm.getWidth() != tw || bm.getHeight() != th) {
                try {
                    boolean aspectMismatch = (bm.getWidth() > bm.getHeight()) != (tw > th)
                            && Math.abs((double) bm.getWidth() / bm.getHeight() - (double) tw / th) > 0.12;
                    if (aspectMismatch) {
                        android.graphics.Matrix mat = new android.graphics.Matrix();
                        mat.postRotate(rotation != 0 ? rotation : 90);
                        android.graphics.Bitmap rotated = android.graphics.Bitmap.createBitmap(bm, 0, 0, bm.getWidth(), bm.getHeight(), mat, true);
                        if (rotated != bm) { bm.recycle(); bm = rotated; }
                    }
                    android.graphics.Bitmap norm = android.graphics.Bitmap.createScaledBitmap(bm, tw, th, true);
                    if (norm != null && norm != bm) { bm.recycle(); bm = norm; }
                } catch (Throwable t) {
                    android.util.Log.w("VSP-WM", "preview scale err: " + t);
                }
            }
            return bm;
        } catch (Throwable t) {
            android.util.Log.w("VSP-WM", "preview frame decode err: " + t);
            return null;
        } finally {
            try { retriever.release(); } catch (Throwable ignored) { }
        }
    }

    private static float[][] detectTextBoxesInFrame(android.graphics.Bitmap src) {
        int dw = 240;
        int dh = Math.max(32, Math.round(dw * (float) src.getHeight() / src.getWidth()));
        android.graphics.Bitmap scaled = src.getWidth() == dw ? src
                : android.graphics.Bitmap.createScaledBitmap(src, dw, dh, true);
        final int w = scaled.getWidth(), h = scaled.getHeight();
        android.graphics.Bitmap bm = scaled;
        if (w < 32 || h < 32) return new float[0][];
        int[] px = new int[w * h];
        bm.getPixels(px, 0, w, 0, 0, w, h);
        int[] lum = new int[w * h];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            lum[i] = ((c >> 16 & 0xff) * 77 + (c >> 8 & 0xff) * 150 + (c & 0xff) * 29) >> 8;
        }
        boolean[] glyph = new boolean[w * h];
        for (int y = 7; y < h - 7; y++) {
            for (int x = 1; x < w - 1; x++) {
                int i = y * w + x;
                int l = lum[i];
                if (l >= 188 && (l - lum[i + 6 * w] >= 24 || l - lum[i - 6 * w] >= 24)) glyph[i] = true;
            }
        }
        final int gw = Math.max(1, w / 3), gh = Math.max(1, h / 3);
        boolean[] cell = new boolean[gw * gh];
        for (int cy = 0; cy < gh; cy++) {
            for (int cx = 0; cx < gw; cx++) {
                boolean found = false;
                for (int yy = cy * 3; yy < Math.min(h, cy * 3 + 3) && !found; yy++) {
                    for (int xx = cx * 3; xx < Math.min(w, cx * 3 + 3); xx++) {
                        if (glyph[yy * w + xx]) { found = true; break; }
                    }
                }
                cell[cy * gw + cx] = found;
            }
        }
        boolean[] dil = new boolean[gw * gh];
        for (int cy = 0; cy < gh; cy++) {
            for (int cx = 0; cx < gw; cx++) {
                if (!cell[cy * gw + cx]) continue;
                for (int dy = -1; dy <= 1; dy++) {
                    int ny = cy + dy;
                    if (ny < 0 || ny >= gh) continue;
                    for (int dx = -2; dx <= 2; dx++) {
                        int nx = cx + dx;
                        if (nx >= 0 && nx < gw) dil[ny * gw + nx] = true;
                    }
                }
            }
        }
        boolean[] vis = new boolean[gw * gh];
        List<float[]> comps = new ArrayList<>();
        int[] queue = new int[gw * gh];
        List<Integer> ox = new ArrayList<>(), oy = new ArrayList<>();
        for (int idx = 0; idx < gw * gh; idx++) {
            if (!dil[idx] || vis[idx]) continue;
            int qh = 0, qt = 0;
            queue[qt++] = idx;
            vis[idx] = true;
            ox.clear(); oy.clear();
            while (qh < qt) {
                int cur = queue[qh++];
                int cx = cur % gw, cy = cur / gw;
                for (int yy = Math.max(0, cy * 3); yy < Math.min(h, cy * 3 + 3); yy++) {
                    for (int xx = Math.max(0, cx * 3); xx < Math.min(w, cx * 3 + 3); xx++) {
                        if (glyph[yy * w + xx]) { ox.add(xx); oy.add(yy); }
                    }
                }
                int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                for (int[] d : dirs) {
                    int nx = cx + d[0], ny = cy + d[1];
                    if (nx < 0 || ny < 0 || nx >= gw || ny >= gh) continue;
                    int ni = ny * gw + nx;
                    if (dil[ni] && !vis[ni]) { vis[ni] = true; queue[qt++] = ni; }
                }
            }
            if (ox.size() < 10) continue;
            int minX = w, maxX = 0, minY = h, maxY = 0;
            for (int k = 0; k < ox.size(); k++) {
                int x = ox.get(k), y = oy.get(k);
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
            }
            float bx0 = minX / (float) w, bx1 = maxX / (float) w;
            float by0 = minY / (float) h, by1 = maxY / (float) h;
            float bw = bx1 - bx0, bh = by1 - by0;
            if (!(by0 < 0.13f || by1 > 0.85f)) continue;
            if (bw < 0.04f || bw > 0.58f || bh < 0.01f || bh > 0.10f || bw / bh < 2.0f) continue;
            float x0 = bx0 < 0.16f ? 0f : Math.max(0f, bx0 - 0.045f);
            float x1 = bx1 > 0.84f ? 1f : Math.min(1f, bx1 + 0.045f);
            float y0 = by0 < 0.05f ? 0f : Math.max(0f, by0 - 0.028f);
            float y1 = by1 > 0.92f ? 1f : Math.min(1f, by1 + 0.024f);
            comps.add(new float[]{x0, y0, x1, y1});
        }
        boolean merged = true;
        while (merged) {
            merged = false;
            for (int i = 0; i < comps.size() && !merged; i++) {
                for (int j = i + 1; j < comps.size(); j++) {
                    float[] a = comps.get(i), b = comps.get(j);
                    if (a[0] < b[2] + 0.02f && b[0] < a[2] + 0.02f
                            && a[1] < b[3] + 0.005f && b[1] < a[3] + 0.005f) {
                        comps.set(i, new float[]{
                                Math.min(a[0], b[0]), Math.min(a[1], b[1]),
                                Math.max(a[2], b[2]), Math.max(a[3], b[3])});
                        comps.remove(j);
                        merged = true;
                        break;
                    }
                }
            }
        }
        java.util.Collections.sort(comps, (a, b) -> Float.compare(
                (b[2] - b[0]) * (b[3] - b[1]), (a[2] - a[0]) * (a[3] - a[1])));
        int n = Math.min(4, comps.size());
        return comps.subList(0, n).toArray(new float[0][]);
    }

    private static void releaseQuietly(MediaCodec codec) {
        if (codec == null) return;
        try { codec.stop(); } catch (Throwable ignored) { }
        try { codec.release(); } catch (Throwable ignored) { }
    }
}
