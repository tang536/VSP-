using System.Collections.Concurrent;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;

namespace VSP.Core;

/// <summary>主控端当前请求的画质/帧率，采集线程每帧读取一次，切换档位无需重连。</summary>
internal readonly record struct ScreenStreamProfile(int MaxWidth, long JpegQuality, int TargetFps);

/// <summary>
/// 1080p 120fps 的采集/编码流水线。
///
/// 原实现把 DXGI 采集、缩放和 JPEG 编码串在同一个循环里，单帧编码约 11ms，
/// 帧率会被锁在 80~90fps。这里改成：
///   DXGI 采集线程 -> 3 个独立 JPEG 编码线程 -> 只发布最新序号
/// 每个编码线程有自己的 Bitmap/Graphics/EncoderParameters，避免 GDI+ 的对象争用。
/// 画面不缩放时直接编码原始帧，跳过 DrawImage 的整帧拷贝。
/// </summary>
internal sealed class ScreenFramePipeline : IDisposable
{
    private readonly DxgiScreenCapture _capture;
    private readonly Func<ScreenStreamProfile> _profile;
    private readonly Action<byte[], long> _publish;
    private readonly int _workerCount;
    private readonly Action? _onCaptured;
    private readonly Action? _onEncoded;
    private readonly BlockingCollection<FrameBuffer> _free;
    private readonly BlockingCollection<FrameBuffer> _work;
    private readonly int _width;
    private readonly int _height;
    private bool _disposed;

    public ScreenFramePipeline(DxgiScreenCapture capture,
        Func<ScreenStreamProfile> profile,
        Action<byte[], long> publish,
        int workerCount = 3,
        Action? onCaptured = null,
        Action? onEncoded = null)
    {
        _capture = capture;
        _profile = profile;
        _publish = publish;
        _workerCount = Math.Clamp(workerCount, 1, 4);
        _onCaptured = onCaptured;
        _onEncoded = onEncoded;

        if (!capture.GetScreenSize(out var width, out var height) || width <= 0 || height <= 0)
            throw new InvalidOperationException("DXGI screen size unavailable");
        _width = width;
        _height = height;

        // 采集线程手里最多一帧，工作队列再放 N 帧；缓冲数比编码线程多一个，
        // 这样 120fps 时采集线程不会因为等编码器而丢帧。
        _free = new BlockingCollection<FrameBuffer>(
            new ConcurrentQueue<FrameBuffer>(), _workerCount + 1);
        _work = new BlockingCollection<FrameBuffer>(
            new ConcurrentQueue<FrameBuffer>(), _workerCount);
        for (var i = 0; i < _workerCount + 1; i++)
            _free.Add(new FrameBuffer(width, height));
    }

    public async Task RunAsync(CancellationToken externalToken)
    {
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(externalToken);
        var ct = linked.Token;

        var captureTask = Task.Run(() =>
        {
            try { CaptureLoop(ct); }
            finally { linked.Cancel(); }
        }, CancellationToken.None);

        var encodeTasks = new Task[_workerCount];
        for (var i = 0; i < encodeTasks.Length; i++)
            encodeTasks[i] = Task.Run(() => EncodeLoop(ct), CancellationToken.None);

        try
        {
            await Task.WhenAll(encodeTasks.Append(captureTask)).ConfigureAwait(false);
        }
        catch (OperationCanceledException) { }
        finally
        {
            linked.Cancel();
        }
    }

    private void CaptureLoop(CancellationToken ct)
    {
        long sequence = 1;
        while (!ct.IsCancellationRequested)
        {
            var profile = _profile();
            var targetFps = Math.Clamp(profile.TargetFps, 1, 240);

            FrameBuffer? buffer;
            try
            {
                if (!_free.TryTake(out buffer, 25, ct)) continue;
            }
            catch (OperationCanceledException) { return; }

            var captured = false;
            try
            {
                captured = _capture.TryCaptureInto(
                    buffer.Full, buffer.FullGraphics, targetFps);
            }
            catch { captured = false; }

            if (!captured)
            {
                _free.TryAdd(buffer);
                // 屏幕分辨率变化时采集器会返回 false；让上层重建缓冲和会话。
                if (!_capture.GetScreenSize(out var w, out var h) || w != _width || h != _height)
                    return;
                continue;
            }

            buffer.Sequence = sequence++;
            buffer.MaxWidth = profile.MaxWidth;
            buffer.SetQuality(profile.JpegQuality);
            try { _onCaptured?.Invoke(); } catch { }

            // 队列满时丢掉最旧的一帧，永远保留最新画面；宁可掉帧也不堆积延迟。
            if (!_work.TryAdd(buffer))
            {
                if (_work.TryTake(out var stale)) _free.TryAdd(stale);
                if (!_work.TryAdd(buffer)) _free.TryAdd(buffer);
            }
        }
    }

    private void EncodeLoop(CancellationToken ct)
    {
        try
        {
            foreach (var buffer in _work.GetConsumingEnumerable(ct))
            {
                try
                {
                    var jpeg = buffer.Encode();
                    if (jpeg is not null)
                    {
                        try { _onEncoded?.Invoke(); } catch { }
                        _publish(jpeg, buffer.Sequence);
                    }
                }
                catch { }
                finally
                {
                    _free.TryAdd(buffer);
                }
            }
        }
        catch (OperationCanceledException) { }
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        try
        {
            foreach (var buffer in _free) buffer.Dispose();
            foreach (var buffer in _work) buffer.Dispose();
        }
        catch { }
    }

    /// <summary>每个编码线程独占一套 GDI+ 对象，避免 Bitmap/Graphics 跨线程争用。</summary>
    private sealed class FrameBuffer : IDisposable
    {
        public readonly Bitmap Full;
        public readonly Graphics FullGraphics;
        public long Sequence;
        public int MaxWidth;
        private readonly MemoryStream _jpeg = new(256 * 1024);
        private readonly ImageCodecInfo _codec;
        private EncoderParameters? _parameters;
        private long _quality = -1;
        private Bitmap? _scaled;
        private Graphics? _scaledGraphics;

        public FrameBuffer(int width, int height)
        {
            Full = new Bitmap(width, height, PixelFormat.Format32bppRgb);
            FullGraphics = Graphics.FromImage(Full);
            _codec = ImageCodecInfo.GetImageEncoders().First(c => c.MimeType == "image/jpeg");
        }

        public void SetQuality(long quality)
        {
            quality = Math.Clamp(quality, 30, 95);
            if (quality == _quality) return;
            _parameters?.Dispose();
            _parameters = new EncoderParameters(1);
            _parameters.Param[0] = new EncoderParameter(
                System.Drawing.Imaging.Encoder.Quality, quality);
            _quality = quality;
        }

        public byte[]? Encode()
        {
            if (_parameters is null) return null;
            var target = Full;
            if (MaxWidth > 0 && MaxWidth < Full.Width)
            {
                var outW = Math.Max(2, MaxWidth);
                var outH = Math.Max(2, (int)Math.Round(Full.Height * (outW / (double)Full.Width)));
                if (_scaled is null || _scaled.Width != outW || _scaled.Height != outH)
                {
                    _scaledGraphics?.Dispose();
                    _scaled?.Dispose();
                    _scaled = new Bitmap(outW, outH, PixelFormat.Format24bppRgb);
                    _scaledGraphics = Graphics.FromImage(_scaled);
                    _scaledGraphics.InterpolationMode = InterpolationMode.HighQualityBilinear;
                    _scaledGraphics.PixelOffsetMode = PixelOffsetMode.HighQuality;
                    _scaledGraphics.CompositingMode = CompositingMode.SourceCopy;
                    _scaledGraphics.CompositingQuality = CompositingQuality.HighSpeed;
                }
                _scaledGraphics!.DrawImage(Full, new Rectangle(0, 0, outW, outH));
                target = _scaled;
            }

            _jpeg.SetLength(0);
            target.Save(_jpeg, _codec, _parameters);
            return _jpeg.ToArray();
        }

        public void Dispose()
        {
            _scaledGraphics?.Dispose();
            _scaled?.Dispose();
            FullGraphics.Dispose();
            Full.Dispose();
            _jpeg.Dispose();
            _parameters?.Dispose();
            _scaledGraphics = null;
            _scaled = null;
            _parameters = null;
        }
    }
}
