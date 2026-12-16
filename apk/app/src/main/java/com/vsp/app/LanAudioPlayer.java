package com.vsp.app;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.util.Log;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;

/**
 * 远程桌面声音：读取 Opus 包 → MediaCodec 解码 → AudioTrack 播放。
 * 独立于视频连接和本机媒体播放器，静音只影响这条远程音频。
 */
final class LanAudioPlayer {
    private static final String TAG = "LanAudio";
    private static final int MAX_QUEUE = 12;   // 240ms 上限，超过就丢最旧的包
    private static final int TARGET_QUEUE = 3; // 先攒 60ms，抵抗 Wi-Fi 抖动

    private final LanCore.AudioStream stream;
    private final Object lock = new Object();
    private final ArrayDeque<byte[]> queue = new ArrayDeque<>();
    private final Runnable onEnd;
    private volatile boolean running;
    private volatile boolean muted;
    private volatile boolean ended;
    private Thread reader;
    private Thread renderer;
    private MediaCodec codec;
    private AudioTrack track;
    private long ptsUs;

    LanAudioPlayer(LanCore.AudioStream stream, boolean muted, Runnable onEnd) {
        this.stream = stream;
        this.muted = muted;
        this.onEnd = onEnd;
    }

    boolean start() {
        if (running) return true;
        final int rate = stream.sampleRate();
        final int channels = stream.channels();
        if (rate <= 0 || channels <= 0) return false;
        // MediaCodec 的 Opus 解码器从 Android 10 (API 29) 起随系统提供；旧系统静默退回无声音远控。
        if (Build.VERSION.SDK_INT < 29) return false;
        try {
            MediaFormat fmt = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_OPUS, rate, channels);
            fmt.setByteBuffer("csd-0", ByteBuffer.wrap(opusHead(channels, rate)));
            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS);
            codec.configure(fmt, null, null, 0);
            codec.start();

            int channelMask = channels == 1
                    ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
            int min = AudioTrack.getMinBufferSize(rate, channelMask,
                    AudioFormat.ENCODING_PCM_16BIT);
            int bufferBytes = Math.max(min, rate / 50 * channels * 2 * 2); // 40ms 起步
            if (Build.VERSION.SDK_INT >= 23) {
                track = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                                .build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(rate)
                                .setChannelMask(channelMask)
                                .build())
                        .setBufferSizeInBytes(bufferBytes)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build();
            } else {
                track = new AudioTrack(AudioManager.STREAM_MUSIC, rate, channelMask,
                        AudioFormat.ENCODING_PCM_16BIT, bufferBytes, AudioTrack.MODE_STREAM);
            }
            track.setVolume(muted ? 0f : 1f);
            track.play();
        } catch (Throwable t) {
            Log.w(TAG, "audio init failed", t);
            releaseCodecAndTrack();
            return false;
        }

        running = true;
        reader = new Thread(this::readLoop, "lan-audio-read");
        renderer = new Thread(this::renderLoop, "lan-audio-play");
        reader.start();
        renderer.start();
        return true;
    }

    private void readLoop() {
        try {
            while (running) {
                byte[] packet = stream.readFrame();
                if (packet == null) break;
                synchronized (lock) {
                    // TCP 不会乱序；积压说明本机解码/播放跟不上，直接丢掉最旧的包压延迟。
                    while (queue.size() >= MAX_QUEUE) queue.pollFirst();
                    queue.addLast(packet);
                    lock.notifyAll();
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "read failed", t);
        }
        ended = true;
        synchronized (lock) {
            lock.notifyAll();
        }
        Runnable cb = onEnd;
        if (cb != null) { try { cb.run(); } catch (Throwable ignored) { } }
    }

    private void renderLoop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (running) {
            byte[] packet;
            synchronized (lock) {
                long deadline = System.currentTimeMillis() + 300;
                while (running && queue.size() < TARGET_QUEUE && !ended) {
                    long left = deadline - System.currentTimeMillis();
                    if (left <= 0) break;
                    try { lock.wait(Math.min(left, 80)); } catch (InterruptedException e) { return; }
                }
                if (!running) return;
                if (queue.isEmpty()) {
                    if (ended) return;
                    continue;
                }
                packet = queue.pollFirst();
            }
            if (!decodeAndWrite(packet, info)) {
                // 解码器暂时没有输入缓冲：把包放回队首，先排空输出再重试，避免直接丢音。
                synchronized (lock) {
                    if (queue.size() < MAX_QUEUE) queue.addFirst(packet);
                }
                drainOutput(info);
                try { Thread.sleep(2); } catch (InterruptedException e) { return; }
            }
        }
    }

    /** 返回 false 表示输入缓冲暂时不可用，调用方应先 drain 再继续。 */
    private boolean decodeAndWrite(byte[] packet, MediaCodec.BufferInfo info) {
        MediaCodec c = codec;
        if (c == null || !running) return true;
        int inIndex;
        try {
            inIndex = c.dequeueInputBuffer(4000);
        } catch (Throwable t) {
            return true;
        }
        if (inIndex < 0) return false;
        try {
            ByteBuffer input = c.getInputBuffer(inIndex);
            if (input == null) return false;
            input.clear();
            input.put(packet);
            c.queueInputBuffer(inIndex, 0, packet.length, ptsUs, 0);
            ptsUs += stream.frameSamples() * 1_000_000L / Math.max(1, stream.sampleRate());
        } catch (Throwable t) {
            return true;
        }
        drainOutput(info);
        return true;
    }

    private void drainOutput(MediaCodec.BufferInfo info) {
        MediaCodec c = codec;
        AudioTrack t = track;
        if (c == null) return;
        while (running) {
            int outIndex;
            try {
                outIndex = c.dequeueOutputBuffer(info, 0);
            } catch (Throwable e) {
                return;
            }
            if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue;
            if (outIndex < 0) return;
            try {
                ByteBuffer out = c.getOutputBuffer(outIndex);
                if (out != null && info.size > 0 && t != null) {
                    out.position(info.offset);
                    out.limit(info.offset + info.size);
                    byte[] pcm = new byte[info.size];
                    out.get(pcm);
                    // 静音也照常写入：AudioTrack 的写阻塞是整条音频链的节拍器
                    if (t.getPlayState() == AudioTrack.PLAYSTATE_PLAYING)
                        t.write(pcm, 0, pcm.length);
                }
            } catch (Throwable ignored) {
            } finally {
                try { c.releaseOutputBuffer(outIndex, false); } catch (Throwable ignored) { }
            }
        }
    }

    void setMuted(boolean value) {
        muted = value;
        try {
            AudioTrack t = track;
            if (t != null) t.setVolume(value ? 0f : 1f);
        } catch (Throwable ignored) { }
    }

    boolean isMuted() {
        return muted;
    }

    boolean isEnded() {
        return ended;
    }

    void stop() {
        if (!running && codec == null && track == null) return;
        running = false;
        synchronized (lock) {
            queue.clear();
            lock.notifyAll();
        }
        try { stream.close(); } catch (Throwable ignored) { }
        Thread r = reader;
        if (r != null && r != Thread.currentThread()) {
            try { r.interrupt(); r.join(400); } catch (Throwable ignored) { }
        }
        Thread p = renderer;
        if (p != null && p != Thread.currentThread()) {
            try { p.join(500); } catch (Throwable ignored) { }
        }
        reader = null;
        renderer = null;
        releaseCodecAndTrack();
    }

    private void releaseCodecAndTrack() {
        MediaCodec c = codec;
        codec = null;
        if (c != null) {
            try { c.stop(); } catch (Throwable ignored) { }
            try { c.release(); } catch (Throwable ignored) { }
        }
        AudioTrack t = track;
        track = null;
        if (t != null) {
            try { t.pause(); } catch (Throwable ignored) { }
            try { t.flush(); } catch (Throwable ignored) { }
            try { t.stop(); } catch (Throwable ignored) { }
            try { t.release(); } catch (Throwable ignored) { }
        }
    }

    /** MediaCodec 的 Opus 解码器要求 csd-0 是 RFC 7845 的 OpusHead 标识头。 */
    private static byte[] opusHead(int channels, int sampleRate) {
        byte[] h = new byte[19];
        byte[] magic = {'O', 'p', 'u', 's', 'H', 'e', 'a', 'd'};
        System.arraycopy(magic, 0, h, 0, magic.length);
        h[8] = 1; // version
        h[9] = (byte) channels;
        putLe16(h, 10, 312); // encoder lookahead，约 6.5ms
        putLe32(h, 12, sampleRate);
        putLe16(h, 16, 0); // output gain
        h[18] = 0; // channel mapping family 0
        return h;
    }

    private static void putLe16(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xff);
        b[off + 1] = (byte) ((v >> 8) & 0xff);
    }

    private static void putLe32(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xff);
        b[off + 1] = (byte) ((v >> 8) & 0xff);
        b[off + 2] = (byte) ((v >> 16) & 0xff);
        b[off + 3] = (byte) ((v >> 24) & 0xff);
    }
}
