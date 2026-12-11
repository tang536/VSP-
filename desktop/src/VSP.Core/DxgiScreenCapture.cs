using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;
using System.Runtime.Versioning;
using Vortice.Direct3D;
using Vortice.Direct3D11;
using Vortice.DXGI;

namespace VSP.Core;

internal sealed record ScreenOutputInfo(
    int Index, string Name, int Width, int Height, int Left, int Top, bool Primary);

/// <summary>
/// 基于 DXGI Desktop Duplication 的屏幕采集。
///
/// 原来的 GDI CopyFromScreen 在部分机器上一次要 30~80ms，只够 12~20fps；
/// DXGI 直接从 GPU 取帧，复制到 staging 纹理后读回内存通常只要 1~4ms，
/// 剩下的时间留给缩放和 JPEG 编码，可以稳定跑满 60fps。
/// </summary>
[SupportedOSPlatform("windows")]
internal sealed class DxgiScreenCapture : IDisposable
{
    private readonly object _gate = new();
    private ID3D11Device? _device;
    private ID3D11DeviceContext? _context;
    private IDXGIOutputDuplication? _duplication;
    private ID3D11Texture2D? _staging;
    private Bitmap? _full;
    private Bitmap? _scaled;
    private Graphics? _scaledGraphics;
    private MemoryStream? _jpegBuffer;
    private ImageCodecInfo? _jpegCodec;
    private EncoderParameters? _jpegParams;
    private long _jpegQuality = 55;
    private int _screenW;
    private int _screenH;
    private long _nextFrameStamp;
    private int _pacingFps;
    private int _outputLeft;
    private int _outputTop;
    private bool _failed;

    public bool IsAvailable => !_failed && _duplication is not null;

    /// <summary>当前输出分辨率；分辨率变化时采集方法会刷新它并让上层重建缓冲。</summary>
    public bool GetScreenSize(out int width, out int height)
    {
        width = _screenW;
        height = _screenH;
        return width > 0 && height > 0;
    }

    /// <summary>创建失败（显卡/驱动不支持）时返回 null，调用方退回 GDI 截屏。</summary>
    public static DxgiScreenCapture? TryCreate(int outputIndex = 0)
    {
        var capture = new DxgiScreenCapture();
        try
        {
            capture.Initialize(outputIndex);
            return capture.IsAvailable ? capture : null;
        }
        catch
        {
            capture.Dispose();
            return null;
        }
    }

    /// <summary>枚举所有可复制的显示器，供主控端切换。</summary>
    public static IReadOnlyList<ScreenOutputInfo> EnumerateOutputs()
    {
        var list = new List<ScreenOutputInfo>();
        using var factory = DXGI.CreateDXGIFactory1<IDXGIFactory1>();
        var index = 0;
        for (uint a = 0; ; a++)
        {
            if (factory.EnumAdapters1(a, out var adapter).Failure) break;
            for (uint o = 0; ; o++)
            {
                if (adapter.EnumOutputs(o, out var output).Failure) break;
                try
                {
                    var desc = output.Description;
                    var w = desc.DesktopCoordinates.Right - desc.DesktopCoordinates.Left;
                    var h = desc.DesktopCoordinates.Bottom - desc.DesktopCoordinates.Top;
                    if (w > 0 && h > 0)
                    {
                        list.Add(new ScreenOutputInfo(index, desc.DeviceName,
                            w, h, desc.DesktopCoordinates.Left, desc.DesktopCoordinates.Top,
                            desc.DesktopCoordinates.Left == 0 && desc.DesktopCoordinates.Top == 0));
                    }
                }
                finally { output.Dispose(); }
                index++;
            }
            adapter.Dispose();
        }
        return list;
    }

    private void Initialize(int outputIndex)
    {
        using var factory = DXGI.CreateDXGIFactory1<IDXGIFactory1>();
        IDXGIAdapter1? chosenAdapter = null;
        IDXGIOutput? chosenOutput = null;

        // 先数一遍输出数量，再把请求的序号映射到“适配器 + 输出”上。
        var total = 0;
        for (uint a = 0; ; a++)
        {
            if (factory.EnumAdapters1(a, out var adapter).Failure) break;
            for (uint o = 0; ; o++)
            {
                if (adapter.EnumOutputs(o, out var output).Failure) break;
                output.Dispose();
                total++;
            }
            adapter.Dispose();
        }
        if (total == 0) throw new InvalidOperationException("no DXGI output");
        var target = Math.Clamp(outputIndex, 0, total - 1);

        var index = 0;
        for (uint a = 0; ; a++)
        {
            if (factory.EnumAdapters1(a, out var adapter).Failure) break;
            var keepAdapter = false;
            for (uint o = 0; ; o++)
            {
                if (adapter.EnumOutputs(o, out var output).Failure) break;
                if (index == target && chosenOutput is null)
                {
                    chosenAdapter = adapter;
                    chosenOutput = output;
                    keepAdapter = true;
                }
                else
                {
                    output.Dispose();
                }
                index++;
            }
            if (!keepAdapter) adapter.Dispose();
        }

        if (chosenAdapter is null || chosenOutput is null)
            throw new InvalidOperationException("no DXGI output");

        var desc2 = chosenOutput.Description;
        _outputLeft = desc2.DesktopCoordinates.Left;
        _outputTop = desc2.DesktopCoordinates.Top;
        _screenW = desc2.DesktopCoordinates.Right - desc2.DesktopCoordinates.Left;
        _screenH = desc2.DesktopCoordinates.Bottom - desc2.DesktopCoordinates.Top;

        var result = D3D11.D3D11CreateDevice(
            chosenAdapter, DriverType.Unknown, DeviceCreationFlags.BgraSupport,
            new[] { FeatureLevel.Level_11_0 }, out var device);
        chosenAdapter.Dispose();
        if (result.Failure || device is null)
        {
            chosenOutput.Dispose();
            throw new InvalidOperationException("D3D11 device creation failed");
        }
        _device = device;
        _context = device.ImmediateContext;

        using var output1 = chosenOutput.QueryInterface<IDXGIOutput1>();
        chosenOutput.Dispose();
        _duplication = output1.DuplicateOutput(device);

        _jpegCodec = ImageCodecInfo.GetImageEncoders().First(c => c.MimeType == "image/jpeg");
        _jpegParams = new EncoderParameters(1);
        _jpegParams.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, _jpegQuality);
        _jpegBuffer = new MemoryStream(256 * 1024);
    }

    /// <summary>
    /// 采集一帧到调用方提供的 Bitmap，不编码。供多线程 JPEG 流水线使用：
    /// 采集线程只负责 DXGI 取帧和内存拷贝，编码在线程池里并行完成。
    /// </summary>
    public bool TryCaptureInto(Bitmap target, Graphics graphics, int maxFps)
    {
        lock (_gate)
        {
            if (_failed || _duplication is null || _context is null || _device is null) return false;

            while (true)
            {
                IDXGIResource? resource = null;
                var acquired = false;
                try
                {
                    var result = _duplication.AcquireNextFrame(15, out _, out resource);
                    if (result == Vortice.DXGI.ResultCode.WaitTimeout) return false;
                    if (result.Failure)
                    {
                        _failed = true;
                        return false;
                    }
                    acquired = true;

                    var now = Stopwatch.GetTimestamp();
                    if (!AllowCapture(now, maxFps)) continue;

                    using var texture = resource.QueryInterface<ID3D11Texture2D>();
                    var desc = texture.Description;
                    var w = (int)desc.Width;
                    var h = (int)desc.Height;
                    if (w <= 0 || h <= 0) return false;
                    if (w != target.Width || h != target.Height)
                    {
                        // 分辨率变了：先刷新尺寸，让上层重建 FrameBuffer 后再回来。
                        _screenW = w;
                        _screenH = h;
                        _full?.Dispose();
                        _full = null;
                        _scaledGraphics?.Dispose();
                        _scaledGraphics = null;
                        _scaled?.Dispose();
                        _scaled = null;
                        return false;
                    }

                    if (_staging is null || _screenW != w || _screenH != h)
                    {
                        _staging?.Dispose();
                        var stagingDesc = desc;
                        stagingDesc.Usage = ResourceUsage.Staging;
                        stagingDesc.BindFlags = BindFlags.None;
                        stagingDesc.CPUAccessFlags = CpuAccessFlags.Read;
                        stagingDesc.MiscFlags = ResourceOptionFlags.None;
                        stagingDesc.ArraySize = 1;
                        stagingDesc.MipLevels = 1;
                        _staging = _device.CreateTexture2D(stagingDesc);
                        _screenW = w;
                        _screenH = h;
                    }

                    _context.CopyResource(_staging!, texture);
                    var mapped = _context.Map(_staging!, 0, MapMode.Read, Vortice.Direct3D11.MapFlags.None);
                    try
                    {
                        CopyMappedToBitmap(mapped.DataPointer, (int)mapped.RowPitch, target);
                        // 鼠标指针只画一次；缩放由编码线程按目标宽度处理。
                        DrawCursor(graphics, 1.0);
                        return true;
                    }
                    finally
                    {
                        _context.Unmap(_staging!, 0);
                    }
                }
                catch
                {
                    _failed = true;
                    return false;
                }
                finally
                {
                    resource?.Dispose();
                    if (acquired)
                    {
                        try { _duplication.ReleaseFrame(); } catch { }
                    }
                }
            }
        }
    }

    /// <summary>
    /// 等待并抓取一帧。没有新画面时返回 null（不重复编码静止画面）。
    /// 返回的字节是 JPEG，可直接推给主控端。jpegQuality 由主控端画质档位决定。
    /// </summary>
    public byte[]? TryCaptureJpeg(int maxWidth, int maxFps, long jpegQuality)
    {
        lock (_gate)
        {
            if (_failed || _duplication is null || _context is null || _device is null) return null;
            SetJpegQuality(jpegQuality);

            while (true)
            {
                IDXGIResource? resource = null;
                var acquired = false;
                try
                {
                    var result = _duplication.AcquireNextFrame(15, out _, out resource);
                    if (result == Vortice.DXGI.ResultCode.WaitTimeout) return null;
                    if (result.Failure)
                    {
                        _failed = true;
                        return null;
                    }
                    acquired = true;

                    // 高刷屏（120/144/165Hz）上按目标帧率节流：保持 60fps 以上，
                    // 又不会每 6ms 编码一次把 CPU 占满。低刷新率屏幕则每帧都编码。
                    var now = Stopwatch.GetTimestamp();
                    if (!AllowCapture(now, maxFps)) continue;

                    using var texture = resource.QueryInterface<ID3D11Texture2D>();
                    var desc = texture.Description;
                    var w = (int)desc.Width;
                    var h = (int)desc.Height;
                    if (w <= 0 || h <= 0) return null;

                    if (_staging is null || _screenW != w || _screenH != h)
                    {
                        _staging?.Dispose();
                        var stagingDesc = desc;
                        stagingDesc.Usage = ResourceUsage.Staging;
                        stagingDesc.BindFlags = BindFlags.None;
                        stagingDesc.CPUAccessFlags = CpuAccessFlags.Read;
                        stagingDesc.MiscFlags = ResourceOptionFlags.None;
                        stagingDesc.ArraySize = 1;
                        stagingDesc.MipLevels = 1;
                        _staging = _device.CreateTexture2D(stagingDesc);
                        _screenW = w;
                        _screenH = h;
                        _full?.Dispose();
                        _full = new Bitmap(w, h, PixelFormat.Format32bppRgb);
                        _scaledGraphics?.Dispose();
                        _scaled?.Dispose();
                        _scaled = null;
                        _scaledGraphics = null;
                    }

                    _context.CopyResource(_staging!, texture);
                    var mapped = _context.Map(_staging!, 0, MapMode.Read, Vortice.Direct3D11.MapFlags.None);
                    try
                    {
                        // 映射内存通常是写合并/不可缓存，GDI+ 直接缩放会慢 5ms 以上；
                        // 先整屏拷进普通 Bitmap，再从缓存内存缩放编码，整体更快。
                        CopyMappedToBitmap(mapped.DataPointer, (int)mapped.RowPitch, _full!);
                        var jpeg = EncodeJpeg(_full!, maxWidth);
                        return jpeg;
                    }
                    finally
                    {
                        _context.Unmap(_staging!, 0);
                    }
                }
                catch
                {
                    _failed = true;
                    return null;
                }
                finally
                {
                    resource?.Dispose();
                    if (acquired)
                    {
                        try { _duplication.ReleaseFrame(); } catch { }
                    }
                }
            }
        }
    }

    private static unsafe void CopyMappedToBitmap(IntPtr source, int sourceStride, Bitmap target)
    {
        var data = target.LockBits(new Rectangle(0, 0, target.Width, target.Height),
            ImageLockMode.WriteOnly, PixelFormat.Format32bppRgb);
        try
        {
            var dstStride = data.Stride;
            var rowBytes = target.Width * 4;
            if (sourceStride == dstStride)
            {
                Buffer.MemoryCopy((void*)source, (void*)data.Scan0,
                    (long)dstStride * target.Height, (long)sourceStride * target.Height);
            }
            else
            {
                for (var y = 0; y < target.Height; y++)
                {
                    Buffer.MemoryCopy(
                        (void*)IntPtr.Add(source, y * sourceStride),
                        (void*)IntPtr.Add(data.Scan0, y * dstStride),
                        rowBytes, rowBytes);
                }
            }
        }
        finally
        {
            target.UnlockBits(data);
        }
    }

    /// <summary>
    /// 按目标帧率决定这帧是否采集。关键点是使用“下一帧截止时间”而不是“距上一帧是否够久”：
    /// 165Hz 屏跑 120fps 时，165/120 不是整数，按上一帧时间判断会稳定跳过一半的帧，
    /// 实际只剩 82.5fps；按截止时间累积则会在 1 帧/2 帧之间交替，平均回到 120fps。
    /// </summary>
    private bool AllowCapture(long now, int maxFps)
    {
        maxFps = Math.Clamp(maxFps, 1, 240);
        if (_pacingFps != maxFps || _nextFrameStamp == 0)
        {
            _pacingFps = maxFps;
            _nextFrameStamp = now;
        }
        if (now < _nextFrameStamp) return false;
        var interval = (long)(Stopwatch.Frequency / (double)maxFps);
        _nextFrameStamp += interval;
        // 静止画面恢复时截止时间已经落后很多，重新对齐到现在，避免补帧式突发。
        if (_nextFrameStamp <= now) _nextFrameStamp = now + interval;
        return true;
    }

    private void SetJpegQuality(long quality)
    {
        quality = Math.Clamp(quality, 30, 95);
        if (quality == _jpegQuality || _jpegCodec is null || _jpegBuffer is null) return;
        var parameters = new EncoderParameters(1);
        parameters.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, quality);
        _jpegParams?.Dispose();
        _jpegParams = parameters;
        _jpegQuality = quality;
    }

    private byte[]? EncodeJpeg(Bitmap full, int maxWidth)
    {
        if (_jpegCodec is null || _jpegParams is null || _jpegBuffer is null) return null;
        var scale = Math.Min(1.0, (double)maxWidth / full.Width);
        var outW = Math.Max(2, (int)Math.Round(full.Width * scale));
        var outH = Math.Max(2, (int)Math.Round(full.Height * scale));

        if (_scaled is null || _scaled.Width != outW || _scaled.Height != outH)
        {
            _scaledGraphics?.Dispose();
            _scaled?.Dispose();
            _scaled = new Bitmap(outW, outH, PixelFormat.Format24bppRgb);
            _scaledGraphics = Graphics.FromImage(_scaled);
            // 远控画面文字很多，最近邻会把笔画切碎；双线性缩放多花 1~2ms，
            // 但 1920 宽下能明显保住小字和细线，是清晰度提升的关键。
            _scaledGraphics.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.HighQualityBilinear;
            _scaledGraphics.PixelOffsetMode = PixelOffsetMode.HighQuality;
            _scaledGraphics.CompositingMode = CompositingMode.SourceCopy;
            _scaledGraphics.CompositingQuality = CompositingQuality.HighSpeed;
        }

        _scaledGraphics!.DrawImage(full, new Rectangle(0, 0, outW, outH));
        DrawCursor(_scaledGraphics, scale);

        _jpegBuffer.SetLength(0);
        _scaled.Save(_jpegBuffer, _jpegCodec, _jpegParams);
        return _jpegBuffer.ToArray();
    }

    /// <summary>DXGI 桌面复制不包含鼠标指针，这里按真实光标位置补画到缩放后的画面上。</summary>
    private void DrawCursor(Graphics g, double scale)
    {
        try
        {
            var ci = new CURSORINFO { cbSize = Marshal.SizeOf<CURSORINFO>() };
            if (!GetCursorInfo(ref ci) || (ci.flags & CURSOR_SHOWING) == 0) return;
            if (ci.hCursor == IntPtr.Zero) return;

            // GetSystemMetrics 与 DXGI 输出尺寸在 DPI 感知进程里一致；不一致时按比例校正。
            var sysW = GetSystemMetrics(0);
            var sysH = GetSystemMetrics(1);
            var cx = (ci.ptScreenPos.X - _outputLeft) * (sysW > 0 ? (double)_screenW / sysW : 1);
            var cy = (ci.ptScreenPos.Y - _outputTop) * (sysH > 0 ? (double)_screenH / sysH : 1);
            cx *= scale;
            cy *= scale;

            var icon = new ICONINFO();
            var hasIcon = GetIconInfo(ci.hCursor, out icon);
            var hotspotX = hasIcon ? icon.xHotspot : 0;
            var hotspotY = hasIcon ? icon.yHotspot : 0;
            if (hasIcon)
            {
                if (icon.hbmMask != IntPtr.Zero) DeleteObject(icon.hbmMask);
                if (icon.hbmColor != IntPtr.Zero) DeleteObject(icon.hbmColor);
            }

            var size = (int)Math.Max(8, Math.Round(32 * scale));
            var hdc = g.GetHdc();
            try
            {
                DrawIconEx(hdc, (int)Math.Round(cx - hotspotX * scale), (int)Math.Round(cy - hotspotY * scale),
                    ci.hCursor, size, size, 0, IntPtr.Zero, DI_NORMAL);
            }
            finally
            {
                g.ReleaseHdc(hdc);
            }
        }
        catch { }
    }

    public void Dispose()
    {
        lock (_gate)
        {
            _failed = true;
            _scaledGraphics?.Dispose();
            _scaled?.Dispose();
            _full?.Dispose();
            _jpegBuffer?.Dispose();
            _jpegParams?.Dispose();
            _staging?.Dispose();
            _duplication?.Dispose();
            _context?.Dispose();
            _device?.Dispose();
            _scaledGraphics = null;
            _scaled = null;
            _full = null;
            _jpegBuffer = null;
            _jpegParams = null;
            _staging = null;
            _duplication = null;
            _context = null;
            _device = null;
        }
    }

    private const int CURSOR_SHOWING = 0x0001;
    private const int DI_NORMAL = 0x0003;

    [StructLayout(LayoutKind.Sequential)]
    private struct POINT
    {
        public int X;
        public int Y;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct CURSORINFO
    {
        public int cbSize;
        public int flags;
        public IntPtr hCursor;
        public POINT ptScreenPos;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct ICONINFO
    {
        public int fIcon;
        public int xHotspot;
        public int yHotspot;
        public IntPtr hbmMask;
        public IntPtr hbmColor;
    }

    [DllImport("user32.dll")]
    private static extern bool GetCursorInfo(ref CURSORINFO pci);

    [DllImport("user32.dll")]
    private static extern bool GetIconInfo(IntPtr hIcon, out ICONINFO piconinfo);

    [DllImport("user32.dll")]
    private static extern bool DrawIconEx(IntPtr hdc, int xLeft, int yTop, IntPtr hIcon,
        int cxWidth, int cyWidth, int istepIfAniCur, IntPtr hbrFlickerFreeDraw, int diFlags);

    [DllImport("user32.dll")]
    private static extern int GetSystemMetrics(int nIndex);

    [DllImport("gdi32.dll")]
    private static extern bool DeleteObject(IntPtr hObject);
}
