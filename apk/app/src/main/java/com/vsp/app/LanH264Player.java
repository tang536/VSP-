package com.vsp.app;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * 远控 H.264 硬件解码器：MediaCodec 直接把画面渲染到 TextureView 的 Surface。
 * 网络线程按访问单元喂入 Annex-B 数据，配置包或关键帧里的 SPS/PPS 用于建立解码器；
 * 失去显示层或解码失败后重置解码器并从下一个关键帧重新同步。
 *
 * 所有公开方法线程安全；Listener 回调在持有内部锁的调用线程（网络线程）触发，
 * 监听方只能投递到主线程或更新自己的线程安全计数，不能同步回调本类方法。
 */
final class LanH264Player {

    interface Listener {
        /** 解码并提交渲染到 Surface 后回调（网络线程）。bytes 为当前访问单元长度。 */
        void onFrame(int width, int height, int bytes);

        /** 解码器上报的输出尺寸变化（网络线程）。 */
        void onFormatChanged(int width, int height);
    }

    private final Object lock = new Object();
    private final Listener listener;
    private final int fps;
    private final int headerWidth;
    private final int headerHeight;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

    private MediaCodec codec;
    private Surface surface;
    private byte[] sps;
    private byte[] pps;
    private int outputWidth;
    private int outputHeight;
    private int lastInputBytes;
    private long ptsUs;
    private boolean needKeyframe = true;
    private volatile boolean decodedFrame;
    private volatile boolean released;

    LanH264Player(int width, int height, int fps, Listener listener) {
        this.headerWidth = Math.max(2, width);
        this.headerHeight = Math.max(2, height);
        this.fps = Math.max(1, Math.min(240, fps));
        this.listener = listener;
        this.outputWidth = headerWidth;
        this.outputHeight = headerHeight;
    }

    int width() {
        synchronized (lock) { return outputWidth; }
    }

    int height() {
        synchronized (lock) { return outputHeight; }
    }

    boolean hasDecodedFrame() {
        return decodedFrame;
    }

    /** 配置包（flags 含 2）里的 Annex-B SPS/PPS。 */
    boolean setConfig(byte[] data, int length) {
        if (data == null || length <= 0) return false;
        byte[][] cfg = extractSpsPps(data, Math.min(length, data.length));
        if (cfg == null) return false;
        synchronized (lock) {
            if (released) return false;
            sps = cfg[0];
            pps = cfg[1];
        }
        return true;
    }

    /** 切换输出 Surface；解码器已经在跑时直接 setOutputSurface，失败则等下一个关键帧重建。 */
    void setSurface(Surface s) {
        if (s == null) return;
        synchronized (lock) {
            if (released || surface == s) return;
            surface = s;
            MediaCodec c = codec;
            if (c != null) {
                try {
                    if (!s.isValid()) throw new IllegalStateException("surface invalid");
                    c.setOutputSurface(s);
                } catch (Throwable t) {
                    resetCodecLocked();
                    needKeyframe = true;
                }
            }
        }
    }

    /** Surface 即将销毁：如果解码器还在往它输出就拆掉，等新 Surface + 关键帧再重建。 */
    void clearSurface(Surface s) {
        if (s == null) return;
        synchronized (lock) {
            if (surface != s) return;
            surface = null;
            resetCodecLocked();
            needKeyframe = true;
        }
    }

    /**
     * 喂入一个访问单元。返回 false 表示解码器不可用/已释放；调用方应回退 MJPEG。
     * 还没拿到 SPS/PPS 或可用 Surface、或正在等关键帧时直接返回 true 并丢弃该包。
     */
    boolean feed(byte[] data, int length, boolean keyframe) {
        if (data == null || length <= 0) return true;
        synchronized (lock) {
            if (released) return false;
            // 即使还在等关键帧，也要把已解码的输出缓冲取走，否则输出缓冲耗尽后解码器会卡住。
            if (codec != null && !drainOutputLocked()) return false;
            if (keyframe && (sps == null || pps == null)) {
                byte[][] cfg = extractSpsPps(data, Math.min(length, data.length));
                if (cfg != null) {
                    sps = cfg[0];
                    pps = cfg[1];
                }
            }
            if (sps == null || pps == null) return true;
            if (surface == null || !surface.isValid()) {
                needKeyframe = true;
                return true;
            }
            try {
                if (codec == null) createCodecLocked();
                if (needKeyframe) {
                    if (!keyframe) return true;
                    needKeyframe = false;
                }
                if (released) return false;

                int inputLength = Math.min(length, data.length);
                byte[] inputData = data;
                if (keyframe && !hasNal(data, inputLength, 7)) {
                    // 少量旧编码器只把 SPS/PPS 放在配置包；关键帧前补一份，部分机型只认自带参数集的关键帧。
                    byte[] merged = new byte[sps.length + pps.length + inputLength];
                    System.arraycopy(sps, 0, merged, 0, sps.length);
                    System.arraycopy(pps, 0, merged, sps.length, pps.length);
                    System.arraycopy(data, 0, merged, sps.length + pps.length, inputLength);
                    inputData = merged;
                    inputLength = merged.length;
                }

                int inIndex = codec.dequeueInputBuffer(0);
                if (inIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!drainOutputLocked()) return false;
                    inIndex = codec.dequeueInputBuffer(8_000);
                }
                if (inIndex < 0) {
                    // 没有可用输入缓冲：丢掉这一帧后必须从下一个关键帧重新同步。
                    needKeyframe = true;
                    return true;
                }
                ByteBuffer input = codec.getInputBuffer(inIndex);
                if (input == null || inputLength > input.capacity()) {
                    codec.queueInputBuffer(inIndex, 0, 0, ptsUs, 0);
                    needKeyframe = true;
                    return true;
                }
                input.clear();
                input.put(inputData, 0, inputLength);
                codec.queueInputBuffer(inIndex, 0, inputLength, ptsUs, 0);
                lastInputBytes = inputLength;
                ptsUs += 1_000_000L / fps;
                return drainOutputLocked();
            } catch (Throwable t) {
                if (released) return false;
                resetCodecLocked();
                needKeyframe = true;
                return false;
            }
        }
    }

    private MediaFormat buildFormat(boolean lowLatency) {
        MediaFormat format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC, headerWidth, headerHeight);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        if (lowLatency) {
            try {
                format.setInteger("low-latency", 1);
            } catch (Throwable ignored) { }
        }
        format.setByteBuffer("csd-0", ByteBuffer.wrap(sps));
        format.setByteBuffer("csd-1", ByteBuffer.wrap(pps));
        return format;
    }

    private void createCodecLocked() throws IOException {
        boolean lowLatency = Build.VERSION.SDK_INT >= 30;
        MediaCodec created = null;
        Throwable lastError = null;
        for (int attempt = 0; attempt < (lowLatency ? 2 : 1); attempt++) {
            MediaFormat format = buildFormat(lowLatency && attempt == 0);
            MediaCodec candidate = null;
            try {
                candidate = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
                candidate.configure(format, surface, null, 0);
                candidate.start();
                created = candidate;
                break;
            } catch (Throwable t) {
                lastError = t;
                if (candidate != null) {
                    try { candidate.release(); } catch (Throwable ignored) { }
                }
            }
        }
        if (created == null) throw new IOException("video decoder configure failed", lastError);
        codec = created;
        outputWidth = headerWidth;
        outputHeight = headerHeight;
        ptsUs = 0;
        needKeyframe = true;
        lastInputBytes = 0;
    }

    private boolean drainOutputLocked() {
        MediaCodec c = codec;
        if (c == null) return true;
        for (int guard = 0; guard < 16; guard++) {
            if (released) return false;
            int outIndex;
            try {
                outIndex = c.dequeueOutputBuffer(info, 0);
            } catch (Throwable t) {
                if (released) return false;
                resetCodecLocked();
                needKeyframe = true;
                return false;
            }
            if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                handleFormatChangedLocked(c);
                continue;
            }
            if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) break;
            if (outIndex == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) continue;
            if (outIndex < 0) break;
            boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
            boolean render = !eos && !config;
            try {
                c.releaseOutputBuffer(outIndex, render);
            } catch (Throwable t) {
                if (released) return false;
                resetCodecLocked();
                needKeyframe = true;
                return false;
            }
            if (render) {
                decodedFrame = true;
                Listener l = listener;
                if (l != null) {
                    try {
                        l.onFrame(outputWidth, outputHeight, lastInputBytes);
                    } catch (Throwable ignored) { }
                }
            }
            if (eos) break;
        }
        return true;
    }

    private void handleFormatChangedLocked(MediaCodec c) {
        try {
            MediaFormat format = c.getOutputFormat();
            int w = outputWidth;
            int h = outputHeight;
            if (format.containsKey(MediaFormat.KEY_WIDTH)) w = format.getInteger(MediaFormat.KEY_WIDTH);
            if (format.containsKey(MediaFormat.KEY_HEIGHT)) h = format.getInteger(MediaFormat.KEY_HEIGHT);
            if (format.containsKey("crop-left") && format.containsKey("crop-right")) {
                w = format.getInteger("crop-right") - format.getInteger("crop-left") + 1;
            }
            if (format.containsKey("crop-top") && format.containsKey("crop-bottom")) {
                h = format.getInteger("crop-bottom") - format.getInteger("crop-top") + 1;
            }
            if (w > 0 && h > 0 && (w != outputWidth || h != outputHeight)) {
                outputWidth = w;
                outputHeight = h;
                Listener l = listener;
                if (l != null) {
                    try {
                        l.onFormatChanged(w, h);
                    } catch (Throwable ignored) { }
                }
            }
        } catch (Throwable ignored) { }
    }

    private void resetCodecLocked() {
        MediaCodec c = codec;
        codec = null;
        if (c == null) return;
        try { c.stop(); } catch (Throwable ignored) { }
        try { c.release(); } catch (Throwable ignored) { }
    }

    void release() {
        released = true;
        MediaCodec c;
        synchronized (lock) {
            c = codec;
            codec = null;
            surface = null;
            sps = null;
            pps = null;
        }
        if (c != null) {
            try { c.stop(); } catch (Throwable ignored) { }
            try { c.release(); } catch (Throwable ignored) { }
        }
    }

    private static byte[][] extractSpsPps(byte[] data, int length) {
        byte[] sps = findNal(data, length, 7);
        byte[] pps = findNal(data, length, 8);
        if (sps == null || pps == null) return null;
        return new byte[][]{withStartCode(sps), withStartCode(pps)};
    }

    private static boolean hasNal(byte[] data, int length, int type) {
        return findNal(data, length, type) != null;
    }

    private static byte[] withStartCode(byte[] nal) {
        byte[] out = new byte[4 + nal.length];
        out[0] = 0;
        out[1] = 0;
        out[2] = 0;
        out[3] = 1;
        System.arraycopy(nal, 0, out, 4, nal.length);
        return out;
    }

    private static byte[] findNal(byte[] data, int length, int type) {
        int max = Math.min(length, data.length);
        int i = 0;
        while (i + 2 < max) {
            int prefix = 0;
            if (data[i] == 0 && data[i + 1] == 0) {
                if (data[i + 2] == 1) {
                    prefix = 3;
                } else if (i + 3 < max && data[i + 2] == 0 && data[i + 3] == 1) {
                    prefix = 4;
                }
            }
            if (prefix == 0) {
                i++;
                continue;
            }
            int start = i + prefix;
            if (start >= max) break;
            int end = max;
            for (int j = start + 1; j + 2 < max; j++) {
                if (data[j] == 0 && data[j + 1] == 0) {
                    if (data[j + 2] == 1) {
                        end = j;
                        break;
                    }
                    if (j + 3 < max && data[j + 2] == 0 && data[j + 3] == 1) {
                        end = j;
                        break;
                    }
                }
            }
            if (end > start && (data[start] & 0x1f) == type) {
                byte[] nal = new byte[end - start];
                System.arraycopy(data, start, nal, 0, nal.length);
                return nal;
            }
            i = end > start ? end : start + 1;
        }
        return null;
    }
}
