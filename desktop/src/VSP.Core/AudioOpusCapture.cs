using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Threading;
using Concentus;
using Concentus.Enums;
using NAudio.Wave;
using NAudio.Wave.SampleProviders;

namespace VSP.Core;

/// <summary>
/// 桌面端系统声音采集：WASAPI loopback（默认扬声器）→ 48kHz 立体声 →
/// 20ms Opus 帧。主控端只拿到 Opus 包，不传输未压缩 PCM，局域网带宽约 96kbps。
/// </summary>
internal sealed class AudioOpusCapture : IDisposable
{
    public const int SampleRate = 48000;
    public const int Channels = 2;
    public const int FrameSamples = 960; // 20ms
    private const int MaxQueuedFrames = 10; // 200ms，网络抖动超过这个就直接丢最旧的

    private readonly object _queueLock = new();
    private readonly Queue<byte[]> _frames = new();
    private readonly object _captureLock = new();

    private WasapiLoopbackCapture? _capture;
    private BufferedWaveProvider? _buffered;
    private ISampleProvider? _samples;
    private Thread? _worker;
    private volatile bool _running;
    private bool _started;
    private string? _error;

    public bool IsRunning => _running;

    public string? Error => _error;

    /// <summary>开始采集并编码；没有可用输出设备或编码器时返回 false 且不抛异常。</summary>
    public bool Start()
    {
        lock (_captureLock)
        {
            if (_started) return _running;
            _started = true;
            _running = false;
            try
            {
                _capture = new WasapiLoopbackCapture();
                var format = _capture.WaveFormat;
                if (format.Channels <= 0 || format.SampleRate <= 0)
                    throw new InvalidOperationException("系统声音格式不可用");

                _buffered = new BufferedWaveProvider(format)
                {
                    BufferDuration = TimeSpan.FromMilliseconds(600),
                    DiscardOnBufferOverflow = true,
                    ReadFully = false,
                };
                _capture.DataAvailable += (_, e) =>
                {
                    if (e.BytesRecorded <= 0) return;
                    try { _buffered?.AddSamples(e.Buffer, 0, e.BytesRecorded); } catch { }
                };
                _capture.RecordingStopped += (_, e) =>
                {
                    // 设备被拔掉/切换时不要让上层永远等不到数据
                    if (e.Exception is not null) _error ??= e.Exception.Message;
                    _running = false;
                    lock (_queueLock) Monitor.PulseAll(_queueLock);
                };

                ISampleProvider samples = _buffered.ToSampleProvider();
                if (format.Channels == 1)
                {
                    samples = new MonoToStereoSampleProvider(samples);
                }
                else if (format.Channels > 2)
                {
                    var mux = new MultiplexingSampleProvider(new[] { samples }, Channels);
                    mux.ConnectInputToOutput(0, 0);
                    mux.ConnectInputToOutput(1, 1);
                    samples = mux;
                }
                if (format.SampleRate != SampleRate)
                    samples = new WdlResamplingSampleProvider(samples, SampleRate);
                _samples = samples;

                _capture.StartRecording();
                _running = true;
                _worker = new Thread(EncodeLoop)
                {
                    IsBackground = true,
                    Name = "vsp-audio-opus",
                    Priority = ThreadPriority.AboveNormal,
                };
                _worker.Start();
                return true;
            }
            catch (Exception ex)
            {
                _error = ex.Message;
                StopLocked();
                return false;
            }
        }
    }

    private void EncodeLoop()
    {
        IOpusEncoder? encoder = null;
        try
        {
            encoder = OpusCodecFactory.CreateEncoder(SampleRate, Channels,
                OpusApplication.OPUS_APPLICATION_AUDIO, TextWriter.Null);
            encoder.Bitrate = 96000;
            encoder.Complexity = 5;
        }
        catch (Exception ex)
        {
            _error = ex.Message;
            _running = false;
            lock (_queueLock) Monitor.PulseAll(_queueLock);
            return;
        }

        var floats = new float[FrameSamples * Channels];
        var pcm = new short[FrameSamples * Channels];
        var packet = new byte[1500];
        var pending = 0;
        var lastFrameAt = Stopwatch.GetTimestamp();
        try
        {
            while (_running)
            {
                if (pending < floats.Length)
                {
                    var n = _samples?.Read(floats, pending, floats.Length - pending) ?? 0;
                    if (n > 0) pending += n;
                }

                var frameDue = Stopwatch.GetElapsedTime(lastFrameAt).TotalMilliseconds >= 20;
                if (pending < floats.Length && !frameDue)
                {
                    Thread.Sleep(1);
                    continue;
                }

                // 不足一帧时补静音：WASAPI 在没有声音播放时可能整段不回调，
                // 主控端仍需要稳定的 20ms 节拍来维持 jitter buffer。
                if (pending < floats.Length)
                    Array.Clear(floats, pending, floats.Length - pending);
                pending = 0;
                lastFrameAt = Stopwatch.GetTimestamp();

                for (var i = 0; i < pcm.Length; i++)
                {
                    var v = (int)MathF.Round(floats[i] * 32767f);
                    pcm[i] = (short)Math.Clamp(v, short.MinValue, short.MaxValue);
                }

                int len;
                try
                {
                    len = encoder.Encode(pcm, FrameSamples, packet, packet.Length);
                }
                catch
                {
                    continue;
                }
                if (len <= 0) continue;

                var frame = new byte[len];
                Buffer.BlockCopy(packet, 0, frame, 0, len);
                lock (_queueLock)
                {
                    if (_frames.Count >= MaxQueuedFrames) _frames.Dequeue();
                    _frames.Enqueue(frame);
                    Monitor.PulseAll(_queueLock);
                }
            }
        }
        catch
        {
            // 采集/编码异常只结束音频，不影响视频远控
        }
        finally
        {
            _running = false;
            lock (_queueLock) Monitor.PulseAll(_queueLock);
        }
    }

    /// <summary>
    /// 取下一个 Opus 包；等待最多 timeoutMs。返回 null 表示超时或采集已停止。
    /// 连接断开时调用方用 CancellationToken 结束等待。
    /// </summary>
    public byte[]? ReadFrame(int timeoutMs, CancellationToken ct)
    {
        var deadline = Environment.TickCount64 + Math.Max(0, timeoutMs);
        lock (_queueLock)
        {
            while (_frames.Count == 0 && _running && !ct.IsCancellationRequested)
            {
                var left = deadline - Environment.TickCount64;
                if (left <= 0) return null;
                Monitor.Wait(_queueLock, (int)Math.Min(left, 200));
            }
            if (ct.IsCancellationRequested) return null;
            return _frames.Count > 0 ? _frames.Dequeue() : null;
        }
    }

    public void Stop()
    {
        lock (_captureLock) StopLocked();
    }

    private void StopLocked()
    {
        _running = false;
        lock (_queueLock)
        {
            _frames.Clear();
            Monitor.PulseAll(_queueLock);
        }
        try { _capture?.StopRecording(); } catch { }
        try { _capture?.Dispose(); } catch { }
        _capture = null;
        _buffered = null;
        _samples = null;
        var worker = _worker;
        _worker = null;
        if (worker is not null && worker != Thread.CurrentThread)
        {
            try { worker.Join(800); } catch { }
        }
        _started = false;
    }

    public void Dispose() => Stop();
}
