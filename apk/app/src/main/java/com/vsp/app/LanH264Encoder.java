package com.vsp.app;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;

/**
 * 远控 H.264 硬件编码器（MediaCodec Surface 输入）。
 *
 * 编码器直接接收 VirtualDisplay 的画面，输出按访问单元（AU）排队给 /screen-h264 长连接。
 * 队列满时只丢弃非关键帧并请求同步帧，绝不丢弃 P 帧后继续发送，避免主控端解码花屏。
 */
final class LanH264Encoder {

    private static final String TAG = "LanH264Encoder";
    /** 编码器输出的一帧 Annex-B 数据（关键帧前已补 SPS/PPS）。 */
    static final class Frame {
        final byte[] data;
        final int length;
        final boolean keyframe;
        final long ptsUs;

        Frame(byte[] data, int length, boolean keyframe, long ptsUs) {
            this.data = data;
            this.length = length;
            this.keyframe = keyframe;
            this.ptsUs = ptsUs;
        }
    }

    private final MediaCodec codec;
    private final Surface surface;
    private final int width;
    private final int height;
    private final int fps;
    private final int minBitrate;
    private final int maxBitrate;
    private int bitrate;

    private final Object lock = new Object();
    private final ArrayDeque<Frame> queue = new ArrayDeque<>();
    private volatile byte[] config;
    /** 配置就绪前先到的关键帧：拿到 SPS/PPS 后再补进去，避免首帧不可解码。 */
    private Frame pendingKeyframe;
    private boolean released;
    private Thread drainThread;

    /** 1 秒统计窗口：socket 实际阻塞时间和积压深度决定码率升降。 */
    private long windowStart;
    private long windowWriteNanos;
    private int windowFrames;
    private int lowPressureWindows;
    private long lastSyncRequestAt;
    private long droppedFrames;

    LanH264Encoder(int width, int height, int fps, int bitrate) throws IOException {
        this.width = width;
        this.height = height;
        this.fps = fps;
        this.bitrate = bitrate;
        this.minBitrate = Math.min(600_000, Math.max(300_000, bitrate / 4));
        this.maxBitrate = Math.max(bitrate, Math.min(12_000_000, bitrate * 3));

        MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
        // 静态画面时每秒补一帧，主控端看门狗和「画面没有变化」都不会误判断流。
        format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L);
        try {
            format.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps);
        } catch (Throwable ignored) {
            // 个别编码器不认这个提示键，忽略即可。
        }
        try {
            format.setInteger(MediaFormat.KEY_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
        } catch (Throwable ignored) {
        }

        MediaCodec created = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        Surface inputSurface = null;
        try {
            created.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            inputSurface = created.createInputSurface();
            created.start();
        } catch (Throwable t) {
            try { created.release(); } catch (Throwable ignored) { }
            if (inputSurface != null) {
                try { inputSurface.release(); } catch (Throwable ignored) { }
            }
            if (t instanceof IOException) throw (IOException) t;
            throw new IOException("H.264 编码器初始化失败", t);
        }
        codec = created;
        surface = inputSurface;

        drainThread = new Thread(this::drainLoop, "vsp-h264-drain");
        drainThread.setDaemon(true);
        drainThread.start();
    }

    Surface surface() { return surface; }

    int width() { return width; }

    int height() { return height; }

    /** 等待编码器给出 SPS/PPS；主控端必须拿到它才能建立解码器。 */
    byte[] awaitConfig(long timeoutMs) {
        long deadline = SystemClock.uptimeMillis() + Math.max(100, timeoutMs);
        synchronized (lock) {
            while (config == null && !released) {
                long wait = deadline - SystemClock.uptimeMillis();
                if (wait <= 0) break;
                try { lock.wait(Math.min(50, wait)); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return config;
        }
    }

    Frame poll(long timeoutMs) {
        long deadline = SystemClock.uptimeMillis() + Math.max(1, timeoutMs);
        synchronized (lock) {
            while (queue.isEmpty() && !released) {
                long wait = deadline - SystemClock.uptimeMillis();
                if (wait <= 0) break;
                try { lock.wait(wait); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return released ? null : queue.pollFirst();
        }
    }

    int queueDepth() {
        synchronized (lock) { return queue.size(); }
    }

    long droppedFrames() {
        synchronized (lock) { return droppedFrames; }
    }

    /**
     * 由网络线程每帧调用：阻塞得越久说明下行带宽不够，降低码率并请求同步帧。
     * 连续 3 秒发送顺畅才缓慢升码率，避免在临界点来回抖动。
     */
    void noteWrite(int bytes, long writeNanos) {
        int nextBitrate = 0;
        boolean needSync = false;
        long now = SystemClock.uptimeMillis();
        synchronized (lock) {
            if (released) return;
            if (windowStart == 0) windowStart = now;
            windowWriteNanos += Math.max(0, writeNanos);
            windowFrames++;
            if (now - windowStart < 1000) return;

            double blockedSeconds = windowWriteNanos / 1_000_000_000.0;
            int depth = queue.size();
            if (blockedSeconds > 0.25 || depth >= 8) {
                nextBitrate = Math.max(minBitrate, bitrate * 3 / 4);
                lowPressureWindows = 0;
                needSync = true;
            } else if (blockedSeconds < 0.10 && depth <= 2) {
                if (++lowPressureWindows >= 3) {
                    nextBitrate = Math.min(maxBitrate, bitrate + Math.max(80_000, bitrate / 10));
                    lowPressureWindows = 0;
                }
            } else {
                lowPressureWindows = 0;
            }
            windowStart = now;
            windowWriteNanos = 0;
            windowFrames = 0;
        }
        if (nextBitrate > 0 && nextBitrate != bitrate) {
            bitrate = nextBitrate;
            applyBitrate(nextBitrate, needSync);
        }
    }

    private void drainLoop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (true) {
            synchronized (lock) { if (released) return; }
            int index;
            try {
                index = codec.dequeueOutputBuffer(info, 10_000);
            } catch (Throwable t) {
                synchronized (lock) { if (released) return; }
                Log.w(TAG, "dequeue failed", t);
                return;
            }
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                captureFormat(codec.getOutputFormat());
                continue;
            }
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) continue;
            if (index < 0) continue;
            try {
                if (info.size > 0) {
                    ByteBuffer buffer = codec.getOutputBuffer(index);
                    if (buffer != null) {
                        buffer.position(info.offset);
                        buffer.limit(info.offset + info.size);
                        byte[] data = new byte[info.size];
                        buffer.get(data);
                        boolean configFrame = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                        boolean keyframe = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                        if (configFrame) {
                            setConfig(data);
                        } else if (keyframe && config == null) {
                            // 有些编码器先出关键帧、后出 csd；先压住，等 SPS/PPS 到了再发。
                            synchronized (lock) { if (!released) pendingKeyframe = new Frame(data, data.length, true, info.presentationTimeUs); }
                        } else {
                            if (keyframe) data = prependConfig(data);
                            enqueue(new Frame(data, data.length, keyframe, info.presentationTimeUs));
                        }
                    }
                }
            } catch (Throwable t) {
                synchronized (lock) { if (released) return; }
                Log.w(TAG, "output failed", t);
            } finally {
                try { codec.releaseOutputBuffer(index, false); } catch (Throwable ignored) { }
            }
        }
    }

    private void captureFormat(MediaFormat format) {
        try {
            byte[] merged = mergeConfig(format.getByteBuffer("csd-0"), format.getByteBuffer("csd-1"));
            if (merged != null && merged.length > 0) setConfig(merged);
        } catch (Throwable ignored) {
        }
    }

    private void setConfig(byte[] data) {
        if (data == null || data.length == 0) return;
        Frame held;
        synchronized (lock) {
            if (config == null || config.length < data.length) config = data;
            held = pendingKeyframe;
            pendingKeyframe = null;
            lock.notifyAll();
        }
        if (held != null) {
            byte[] merged = prependConfig(held.data);
            enqueue(new Frame(merged, merged.length, true, held.ptsUs));
        }
    }

    private byte[] prependConfig(byte[] accessUnit) {
        byte[] cfg;
        synchronized (lock) { cfg = config; }
        if (cfg == null || cfg.length == 0 || hasSps(accessUnit)) return accessUnit;
        byte[] out = new byte[cfg.length + accessUnit.length];
        System.arraycopy(cfg, 0, out, 0, cfg.length);
        System.arraycopy(accessUnit, 0, out, cfg.length, accessUnit.length);
        return out;
    }

    private void enqueue(Frame frame) {
        boolean overflow = false;
        synchronized (lock) {
            if (released) return;
            int max = fps >= 90 ? 24 : 12;
            if (queue.size() >= max) {
                if (!frame.keyframe) {
                    droppedFrames++;
                    overflow = true;
                } else {
                    queue.clear();
                }
            }
            if (!overflow) {
                queue.addLast(frame);
                lock.notifyAll();
            }
        }
        // 队列满后必须让编码器尽快给出关键帧，解码端才能从丢帧中恢复。
        if (overflow) requestSyncFrame();
    }

    private void requestSyncFrame() {
        long now = SystemClock.uptimeMillis();
        if (now - lastSyncRequestAt < 500) return;
        lastSyncRequestAt = now;
        Bundle params = new Bundle();
        params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
        try { codec.setParameters(params); } catch (Throwable ignored) { }
    }

    private void applyBitrate(int bps, boolean sync) {
        Bundle params = new Bundle();
        params.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bps);
        if (sync) params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
        try {
            codec.setParameters(params);
            lastSyncRequestAt = SystemClock.uptimeMillis();
        } catch (Throwable t) {
            Log.w(TAG, "setParameters failed", t);
        }
    }

    void release() {
        Thread t;
        synchronized (lock) {
            if (released) return;
            released = true;
            queue.clear();
            pendingKeyframe = null;
            lock.notifyAll();
            t = drainThread;
            drainThread = null;
        }
        // 先让取帧线程退出，再停编码器；否则 stop() 和 dequeueOutputBuffer()
        // 并发访问 MediaCodec，部分机型会直接抛 IllegalStateException 或崩溃。
        if (t != null && t != Thread.currentThread()) {
            t.interrupt();
            try { t.join(1_000); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        try { codec.stop(); } catch (Throwable ignored) { }
        try { codec.release(); } catch (Throwable ignored) { }
        try { surface.release(); } catch (Throwable ignored) { }
    }

    private static byte[] mergeConfig(ByteBuffer a, ByteBuffer b) {
        if (a == null && b == null) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        appendAnnexB(out, a);
        appendAnnexB(out, b);
        return out.size() == 0 ? null : out.toByteArray();
    }

    private static void appendAnnexB(ByteArrayOutputStream out, ByteBuffer buffer) {
        if (buffer == null || !buffer.hasRemaining()) return;
        ByteBuffer copy = buffer.duplicate();
        copy.position(0);
        int n = copy.remaining();
        if (n < 4) return;
        byte[] data = new byte[n];
        copy.get(data);
        // csd 有时带 4 字节起始码，有时只有裸 NAL；统一补成 Annex-B。
        if (data[0] == 0 && data[1] == 0 && (data[2] == 1
                || (data[2] == 0 && data[3] == 1))) {
            out.write(data, 0, data.length);
        } else {
            out.write(0); out.write(0); out.write(0); out.write(1);
            out.write(data, 0, data.length);
        }
    }

    private static boolean hasSps(byte[] data) {
        int limit = Math.min(data.length - 4, 64);
        for (int i = 0; i <= limit; i++) {
            if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 0 && data[i + 3] == 1) {
                if (i + 4 < data.length && (data[i + 4] & 0x1F) == 7) return true;
            } else if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1) {
                if (i + 3 < data.length && (data[i + 3] & 0x1F) == 7) return true;
            }
        }
        return false;
    }
}
