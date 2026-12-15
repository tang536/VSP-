using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;
using System.Runtime.Versioning;

namespace VSP.Core;

/// <summary>
/// 桌面被控端的 H.264 原始帧采集：DXGI 抓取整屏 BGRA（含鼠标指针），缩放后转成 NV12；
/// DXGI 不可用时退回 GDI StretchBlt。与 JPEG 流水线分开，但同一时刻只让一方持有屏幕复制。
/// </summary>
[SupportedOSPlatform("windows")]
internal sealed class ScreenH264Capture : IDisposable
{
    private DxgiScreenCapture? _dxgi;
    private int _monitor = -1;
    private long _lastDxgiAttempt;
    private Bitmap? _full;
    private Graphics? _fullGraphics;
    private Bitmap? _scaled;
    private Graphics? _scaledGraphics;
    private int _scaledW;
    private int _scaledH;
    private byte[] _nv12 = Array.Empty<byte>();
    private int _srcW;
    private int _srcH;
    private bool _hasFrame;
    private long _nextGdiTick;
    private int _gdiPacingFps;

    public int SourceWidth => _srcW;
    public int SourceHeight => _srcH;
    public bool HasFrame => _hasFrame;
    public byte[] Nv12 => _nv12;
    public bool UsesDxgi => _dxgi is not null && _dxgi.IsAvailable;

    /// <summary>准备当前显示器的采集源并刷新源分辨率；失败返回 false，调用方回 503 让主控端走 MJPEG。</summary>
    public bool Prepare(int monitor)
    {
        monitor = Math.Clamp(monitor, 0, 15);
        if (monitor != _monitor)
        {
            _monitor = monitor;
            DisposeDxgi();
            _lastDxgiAttempt = 0;
        }

        if (_dxgi is null &&
            Stopwatch.GetTimestamp() - _lastDxgiAttempt >= Stopwatch.Frequency * 30)
        {
            _lastDxgiAttempt = Stopwatch.GetTimestamp();
            var created = DxgiScreenCapture.TryCreate(monitor);
            if (created is not null)
            {
                if (created.GetScreenSize(out var w, out var h) && w > 0 && h > 0)
                {
                    _dxgi = created;
                    DisposeFull();
                    DisposeScaled();
                    _hasFrame = false;
                    _srcW = w;
                    _srcH = h;
                    return true;
                }
                created.Dispose();
                _lastDxgiAttempt = Stopwatch.GetTimestamp();
            }
        }

        if (_dxgi is not null && _dxgi.IsAvailable)
        {
            if (_dxgi.GetScreenSize(out var w, out var h) && w > 0 && h > 0)
            {
                _srcW = w;
                _srcH = h;
                return true;
            }
            DisposeDxgi();
            _lastDxgiAttempt = Stopwatch.GetTimestamp();
        }

        try
        {
            var w = GetSystemMetrics(0);
            var h = GetSystemMetrics(1);
            if (w > 0 && h > 0)
            {
                _srcW = w;
                _srcH = h;
                return true;
            }
        }
        catch { }
        return false;
    }

    /// <summary>抓取并转换一帧到 NV12；没有新画面时返回 false，Nv12 仍保留上一帧供定时补帧。</summary>
    public bool TryCapture(int outW, int outH, int maxFps)
    {
        outW = Math.Max(2, outW & ~1);
        outH = Math.Max(2, outH & ~1);

        if (_dxgi is not null && _dxgi.IsAvailable && _srcW > 0 && _srcH > 0)
        {
            if (_full is null || _full.Width != _srcW || _full.Height != _srcH)
            {
                DisposeFull();
                _full = new Bitmap(_srcW, _srcH, PixelFormat.Format32bppRgb);
                _fullGraphics = Graphics.FromImage(_full);
            }
            var captured = false;
            try { captured = _dxgi.TryCaptureInto(_full!, _fullGraphics!, maxFps); }
            catch { captured = false; }
            if (captured)
                return ScaleAndConvert(_full!, outW, outH);

            if (!_dxgi.GetScreenSize(out var w, out var h) || !_dxgi.IsAvailable)
            {
                DisposeDxgi();
                _lastDxgiAttempt = Stopwatch.GetTimestamp();
            }
            else if (w > 0 && h > 0 && (w != _srcW || h != _srcH))
            {
                // 桌面分辨率变化：外层下一轮会重查尺寸并重建编码器。
                _srcW = w;
                _srcH = h;
            }
            return false;
        }

        return CaptureGdi(outW, outH, maxFps);
    }

    private bool ScaleAndConvert(Bitmap source, int outW, int outH)
    {
        try
        {
            EnsureScaled(outW, outH);
            _scaledGraphics!.DrawImage(source, new Rectangle(0, 0, outW, outH));
            return ConvertBitmapToNv12(_scaled!, outW, outH);
        }
        catch
        {
            return false;
        }
    }

    private bool CaptureGdi(int outW, int outH, int maxFps)
    {
        try
        {
            var w = GetSystemMetrics(0);
            var h = GetSystemMetrics(1);
            if (w <= 0 || h <= 0) return false;
            _srcW = w;
            _srcH = h;

            var now = Stopwatch.GetTimestamp();
            var fps = Math.Clamp(maxFps, 1, 240);
            if (_gdiPacingFps != fps)
            {
                _gdiPacingFps = fps;
                _nextGdiTick = now;
            }
            if (now < _nextGdiTick) return false;
            var interval = (long)(Stopwatch.Frequency / (double)fps);
            _nextGdiTick += interval;
            if (_nextGdiTick <= now) _nextGdiTick = now + interval;

            EnsureScaled(outW, outH);
            var srcDc = GetDC(IntPtr.Zero);
            if (srcDc == IntPtr.Zero) return false;
            try
            {
                var destDc = _scaledGraphics!.GetHdc();
                try
                {
                    SetStretchBltMode(destDc, HALFTONE);
                    SetBrushOrgEx(destDc, 0, 0, IntPtr.Zero);
                    if (!StretchBlt(destDc, 0, 0, outW, outH, srcDc, 0, 0, w, h, SRCCOPY))
                        return false;
                }
                finally
                {
                    _scaledGraphics.ReleaseHdc(destDc);
                }
            }
            finally
            {
                ReleaseDC(IntPtr.Zero, srcDc);
            }
            return ConvertBitmapToNv12(_scaled!, outW, outH);
        }
        catch
        {
            return false;
        }
    }

    private void EnsureScaled(int outW, int outH)
    {
        if (_scaled is not null && _scaledW == outW && _scaledH == outH) return;
        DisposeScaled();
        _scaled = new Bitmap(outW, outH, PixelFormat.Format32bppRgb);
        _scaledGraphics = Graphics.FromImage(_scaled);
        _scaledGraphics.InterpolationMode = InterpolationMode.HighQualityBilinear;
        _scaledGraphics.PixelOffsetMode = PixelOffsetMode.HighQuality;
        _scaledGraphics.CompositingMode = CompositingMode.SourceCopy;
        _scaledGraphics.CompositingQuality = CompositingQuality.HighSpeed;
        _scaledW = outW;
        _scaledH = outH;
    }

    private bool ConvertBitmapToNv12(Bitmap bmp, int width, int height)
    {
        if (width <= 0 || height <= 0 || (width & 1) != 0 || (height & 1) != 0) return false;
        var needed = width * height * 3 / 2;
        if (_nv12.Length < needed) _nv12 = new byte[needed];
        BitmapData? data = null;
        try
        {
            data = bmp.LockBits(new Rectangle(0, 0, width, height),
                ImageLockMode.ReadOnly, PixelFormat.Format32bppRgb);
            var stride = data.Stride;
            var h = height;
            var w = width;
            unsafe
            {
                var srcBase = (byte*)data.Scan0;
                if (stride < 0)
                {
                    srcBase += (long)(h - 1) * stride;
                    stride = -stride;
                }
                fixed (byte* dst = _nv12)
                {
                    var yBase = dst;
                    var uvBase = dst + (long)w * h;
                    var src = srcBase;
                    var st = stride;
                    Parallel.For(0, h >> 1, py =>
                    {
                        var y0 = py * 2;
                        var row0 = src + (long)y0 * st;
                        var row1 = row0 + st;
                        var yo0 = yBase + (long)y0 * w;
                        var yo1 = yo0 + w;
                        for (var x = 0; x < w; x++)
                        {
                            var o = x * 4;
                            var b = row0[o];
                            var g = row0[o + 1];
                            var r = row0[o + 2];
                            yo0[x] = (byte)(((66 * r + 129 * g + 25 * b + 128) >> 8) + 16);
                            var b1 = row1[o];
                            var g1 = row1[o + 1];
                            var r1 = row1[o + 2];
                            yo1[x] = (byte)(((66 * r1 + 129 * g1 + 25 * b1 + 128) >> 8) + 16);
                        }
                        var uv = uvBase + (long)py * w;
                        for (var cx = 0; cx < w; cx += 2)
                        {
                            var o0 = cx * 4;
                            var o1 = o0 + 4;
                            var b = (row0[o0] + row0[o1] + row1[o0] + row1[o1] + 2) >> 2;
                            var g = (row0[o0 + 1] + row0[o1 + 1] + row1[o0 + 1] + row1[o1 + 1] + 2) >> 2;
                            var r = (row0[o0 + 2] + row0[o1 + 2] + row1[o0 + 2] + row1[o1 + 2] + 2) >> 2;
                            var u = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                            var v = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                            uv[cx] = (byte)(u < 0 ? 0 : u > 255 ? 255 : u);
                            uv[cx + 1] = (byte)(v < 0 ? 0 : v > 255 ? 255 : v);
                        }
                    });
                }
            }
            _hasFrame = true;
            return true;
        }
        catch
        {
            return false;
        }
        finally
        {
            if (data is not null)
            {
                try { bmp.UnlockBits(data); } catch { }
            }
        }
    }

    private void DisposeFull()
    {
        _fullGraphics?.Dispose();
        _full?.Dispose();
        _fullGraphics = null;
        _full = null;
    }

    private void DisposeScaled()
    {
        _scaledGraphics?.Dispose();
        _scaled?.Dispose();
        _scaledGraphics = null;
        _scaled = null;
        _scaledW = 0;
        _scaledH = 0;
    }

    private void DisposeDxgi()
    {
        _dxgi?.Dispose();
        _dxgi = null;
        DisposeFull();
        _hasFrame = false;
    }

    public void Dispose()
    {
        DisposeDxgi();
        DisposeScaled();
        _nv12 = Array.Empty<byte>();
    }

    private const int SRCCOPY = 0x00CC0020;
    private const int HALFTONE = 4;

    [DllImport("user32.dll")] private static extern int GetSystemMetrics(int nIndex);
    [DllImport("user32.dll")] private static extern IntPtr GetDC(IntPtr hWnd);
    [DllImport("user32.dll")] private static extern int ReleaseDC(IntPtr hWnd, IntPtr hDC);
    [DllImport("gdi32.dll")] private static extern bool StretchBlt(IntPtr hdcDest, int xDest, int yDest,
        int wDest, int hDest, IntPtr hdcSrc, int xSrc, int ySrc, int wSrc, int hSrc, int rop);
    [DllImport("gdi32.dll")] private static extern int SetStretchBltMode(IntPtr hdc, int mode);
    [DllImport("gdi32.dll")] private static extern bool SetBrushOrgEx(IntPtr hdc, int x, int y, IntPtr lppt);
}
