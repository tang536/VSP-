using System.Runtime.InteropServices;
using Vortice.MediaFoundation;

namespace VSP.Core;

/// <summary>
/// Windows Media Foundation 的 H.264 低延迟解码器。
/// 只接收 Annex-B 访问单元，并且要求关键帧里自带 SPS/PPS（Android 端会补在 IDR 前）；
/// 这是实测微软解码器唯一稳定出帧的输入方式。解码输出 NV12，再转换成 BGRA 交给界面。
/// </summary>
public sealed class H264MfDecoder : IDisposable
{
    private const int NeedMoreInput = unchecked((int)0xC00D6D72);
    private const int StreamChange = unchecked((int)0xC00D6D61);

    private static readonly object MfLock = new();
    private static int _mfRefCount;

    private readonly int _fallbackWidth;
    private readonly int _fallbackHeight;
    private readonly int _fps;

    private IMFTransform? _transform;
    private int _width;
    private int _height;
    private int _stride;
    private long _timeUs;
    private byte[] _bgra = Array.Empty<byte>();
    private bool _disposed;

    public H264MfDecoder(int width, int height, int fps)
    {
        _fallbackWidth = Math.Max(2, width);
        _fallbackHeight = Math.Max(2, height);
        _fps = Math.Clamp(fps, 1, 240);
        lock (MfLock)
        {
            if (_mfRefCount++ == 0) MediaFactory.MFStartup(false);
        }
    }

    public bool IsStarted => _transform is not null;
    public long OutputCount { get; private set; }
    public long ConvertCount { get; private set; }

    /// <summary>
    /// 解一个访问单元。wantsFrame 返回 false 时仍会解码（维持参考帧），但跳过 NV12→BGRA 转换。
    /// 返回 false 表示解码器无法建立或输出异常，调用方应等待下一个关键帧重建。
    /// </summary>
    public bool Decode(byte[] accessUnit, int length, bool keyframe, Func<bool>? wantsFrame,
        Action<byte[], int, int, int>? onFrame)
    {
        if (_disposed || length <= 0) return false;
        if (_transform is null)
        {
            // 配置包（SPS/PPS）也可以提前把解码器建好；真正喂数据仍然从关键帧开始。
            if (!TryStart(accessUnit, length)) return true;
            if (!HasVcl(accessUnit, length)) return true;
        }

        try
        {
            if (!SubmitInput(accessUnit, length)) return false;
            return DrainOutput(wantsFrame, onFrame);
        }
        catch
        {
            Reset();
            return false;
        }
    }

    private bool TryStart(byte[] accessUnit, int length)
    {
        if (!TryFindNal(accessUnit, length, 7, out var spsStart, out var spsLength)) return false;
        if (!TryFindNal(accessUnit, length, 8, out var ppsStart, out var ppsLength)) return false;

        try
        {
            var sequence = new byte[spsLength + ppsLength + 8];
            var offset = 0;
            WriteStartCode(sequence, ref offset);
            Buffer.BlockCopy(accessUnit, spsStart, sequence, offset, spsLength);
            offset += spsLength;
            WriteStartCode(sequence, ref offset);
            Buffer.BlockCopy(accessUnit, ppsStart, sequence, offset, ppsLength);
            offset += ppsLength;
            if (offset != sequence.Length) Array.Resize(ref sequence, offset);

            var size = TryParseSpsSize(accessUnit.AsSpan(spsStart, spsLength))
                       ?? (_fallbackWidth, _fallbackHeight);
            _width = Math.Max(2, size.Item1);
            _height = Math.Max(2, size.Item2);

            var input = MediaFactory.MFCreateMediaType();
            try
            {
                input.Set(MediaTypeAttributeKeys.MajorType, MediaTypeGuids.Video);
                input.Set(MediaTypeAttributeKeys.Subtype, VideoFormatGuids.H264);
                MediaFactory.MFSetAttributeSize(input, MediaTypeAttributeKeys.FrameSize,
                    (uint)_width, (uint)_height);
                MediaFactory.MFSetAttributeRatio(input, MediaTypeAttributeKeys.FrameRate,
                    (uint)_fps, 1);
                input.Set(MediaTypeAttributeKeys.InterlaceMode, 2u);
                input.SetBlob(MediaTypeAttributeKeys.MpegSequenceHeader, sequence);

                var typeInfo = new RegisterTypeInfo
                {
                    GuidMajorType = MediaTypeGuids.Video,
                    GuidSubtype = VideoFormatGuids.H264
                };
                using var activates = MediaFactory.MFTEnumEx(TransformCategoryGuids.VideoDecoder,
                    (uint)EnumFlag.EnumFlagSyncmft, typeInfo, null);
                IMFTransform? transform = null;
                foreach (var activate in activates)
                {
                    transform = activate.ActivateObject<IMFTransform>();
                    if (transform is not null) break;
                }
                if (transform is null) return false;

                MfTransformLowLatency.Enable(transform);
                transform.SetInputType(0, input, 0);
                var output = PickOutputType(transform);
                if (output is null)
                {
                    transform.Dispose();
                    return false;
                }
                transform.SetOutputType(0, output, 0);
                output.Dispose();

                transform.ProcessMessage(TMessageType.MessageNotifyBeginStreaming, UIntPtr.Zero);
                transform.ProcessMessage(TMessageType.MessageNotifyStartOfStream, UIntPtr.Zero);

                _transform = transform;
                _stride = _width;
                _timeUs = 0;
                _bgra = new byte[_width * _height * 4];
                return true;
            }
            finally
            {
                input.Dispose();
            }
        }
        catch
        {
            Reset();
            return false;
        }
    }

    private static IMFMediaType? PickOutputType(IMFTransform transform)
    {
        for (var i = 0; ; i++)
        {
            IMFMediaType type;
            try { type = transform.GetOutputAvailableType(0, i); }
            catch { return null; }
            if (type.GetGUID(MediaTypeAttributeKeys.Subtype) == VideoFormatGuids.NV12)
                return type;
            type.Dispose();
        }
    }

    private bool SubmitInput(byte[] accessUnit, int length)
    {
        var transform = _transform;
        if (transform is null) return false;
        using var sample = MediaFactory.MFCreateSample();
        using var buffer = MediaFactory.MFCreateMemoryBuffer(length);
        buffer.Lock(out var pointer, out _, out _);
        Marshal.Copy(accessUnit, 0, pointer, length);
        buffer.Unlock();
        buffer.CurrentLength = length;
        sample.AddBuffer(buffer);
        sample.SampleTime = _timeUs;
        sample.SampleDuration = 1_000_000L / _fps;
        _timeUs += 1_000_000L / _fps;
        transform.ProcessInput(0, sample, 0);
        return true;
    }

    private bool DrainOutput(Func<bool>? wantsFrame, Action<byte[], int, int, int>? onFrame)
    {
        var transform = _transform;
        if (transform is null) return false;
        var info = transform.GetOutputStreamInfo(0);
        var providesSamples = (info.Flags & (int)OutputStreamInfoFlags.OutputStreamProvidesSamples) != 0;

        for (var guard = 0; guard < 8; guard++)
        {
            OutputDataBuffer output = default;
            IMFSample? owned = null;
            IMFMediaBuffer? ownedBuffer = null;
            if (!providesSamples)
            {
                owned = MediaFactory.MFCreateSample();
                ownedBuffer = MediaFactory.MFCreateMemoryBuffer(info.Size);
                owned.AddBuffer(ownedBuffer);
                output.Sample = owned;
            }
            var result = transform.ProcessOutput(ProcessOutputFlags.None, 1, ref output, out _);
            if (result.Code == NeedMoreInput)
            {
                ReleaseOutput(ref output, providesSamples);
                ownedBuffer?.Dispose();
                owned?.Dispose();
                return true;
            }
            if (result.Code == StreamChange)
            {
                ReleaseOutput(ref output, providesSamples);
                ownedBuffer?.Dispose();
                owned?.Dispose();
                if (!RenegotiateOutput()) return false;
                info = transform.GetOutputStreamInfo(0);
                providesSamples = (info.Flags & (int)OutputStreamInfoFlags.OutputStreamProvidesSamples) != 0;
                continue;
            }
            if (result.Failure)
            {
                ReleaseOutput(ref output, providesSamples);
                ownedBuffer?.Dispose();
                owned?.Dispose();
                return false;
            }

            var produced = output.Sample;
            if (produced is not null)
            {
                OutputCount++;
                try
                {
                    var wants = wantsFrame?.Invoke() ?? true;
                    if (wants && onFrame is not null && ConvertToBgra(produced, onFrame)) ConvertCount++;
                }
                finally
                {
                    ReleaseOutput(ref output, providesSamples);
                    ownedBuffer?.Dispose();
                    owned?.Dispose();
                }
            }
            else
            {
                ReleaseOutput(ref output, providesSamples);
                ownedBuffer?.Dispose();
                owned?.Dispose();
            }
            // 继续取下一帧，直到 NEED_MORE_INPUT；这样不会把旧帧留在解码器里。
        }
        return true;
    }

    /// <summary>
    /// 调用方提供样本时，解码器不会为返回的 pSample 增加引用；Vortice 的封送器却会把它
    /// 包成「拥有引用」的对象。直接 Dispose 会造成双重 Release（内存暴涨后原生 abort），
    /// 所以这里只摘掉借来的包装指针，真正的样本由调用方释放。
    /// </summary>
    private static void ReleaseOutput(ref OutputDataBuffer output, bool providesSamples)
    {
        var sample = output.Sample;
        output.Sample = null;
        if (sample is null) return;
        if (providesSamples)
        {
            sample.Dispose();
            return;
        }
        sample.NativePointer = IntPtr.Zero;
        GC.SuppressFinalize(sample);
    }

    private bool RenegotiateOutput()
    {
        var transform = _transform;
        if (transform is null) return false;
        var output = PickOutputType(transform);
        if (output is null) return false;
        try
        {
            transform.SetOutputType(0, output, 0);
            output.Dispose();
            return true;
        }
        catch
        {
            output.Dispose();
            return false;
        }
    }

    private bool ConvertToBgra(IMFSample sample, Action<byte[], int, int, int> onFrame)
    {
        using var contiguous = sample.ConvertToContiguousBuffer();
        contiguous.Lock(out var pointer, out _, out var currentLength);
        try
        {
            var ySize = currentLength * 2 / 3;
            var stride = _height > 0 ? ySize / _height : _width;
            if (stride < _width || ySize <= 0) return false;
            var needed = stride * _height * 3 / 2;
            if (currentLength < needed) return false;
            var bgraNeeded = stride * _height * 4;
            if (_bgra.Length < bgraNeeded) _bgra = new byte[bgraNeeded];
            unsafe
            {
                Nv12ToBgra((byte*)pointer, (byte*)(pointer + ySize), _bgra, _width, _height, stride);
            }
            onFrame(_bgra, _width, _height, stride * 4);
            return true;
        }
        finally
        {
            contiguous.Unlock();
        }
    }

    private static unsafe void Nv12ToBgra(byte* yPlane, byte* uvPlane, byte[] destination, int width, int height, int stride)
    {
        fixed (byte* dst = destination)
        {
            var yBase = (IntPtr)yPlane;
            var uvBase = (IntPtr)uvPlane;
            var dstBase = (IntPtr)dst;
            // 1080p 单线程转换一帧要 20ms 以上，根本跑不满 60fps；按行并行后 8 核约 2~4ms。
            Parallel.For(0, height, y =>
            {
                var yRow = (byte*)yBase + y * stride;
                var uvRow = (byte*)uvBase + (y >> 1) * stride;
                var outRow = (byte*)dstBase + y * stride * 4;
                for (var x = 0; x < width; x++)
                {
                    var c = Math.Max(0, yRow[x] - 16);
                    var u = uvRow[(x >> 1) << 1] - 128;
                    var v = uvRow[((x >> 1) << 1) + 1] - 128;
                    var r = (298 * c + 409 * v + 128) >> 8;
                    var g = (298 * c - 100 * u - 208 * v + 128) >> 8;
                    var b = (298 * c + 516 * u + 128) >> 8;
                    var o = x * 4;
                    outRow[o] = (byte)(b < 0 ? 0 : b > 255 ? 255 : b);
                    outRow[o + 1] = (byte)(g < 0 ? 0 : g > 255 ? 255 : g);
                    outRow[o + 2] = (byte)(r < 0 ? 0 : r > 255 ? 255 : r);
                    outRow[o + 3] = 255;
                }
            });
        }
    }

    private static bool HasVcl(byte[] data, int length)
    {
        for (var i = 0; i + 3 < length;)
        {
            var prefix = 0;
            if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1) prefix = 3;
            else if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 0 && data[i + 3] == 1) prefix = 4;
            if (prefix == 0)
            {
                i++;
                continue;
            }
            var type = data[i + prefix] & 0x1F;
            if (type is 1 or 5) return true;
            i += prefix + 1;
        }
        return false;
    }

    private static bool TryFindNal(byte[] data, int length, int nalType, out int start, out int size)
    {
        start = size = 0;
        for (var i = 0; i + 3 < length;)
        {
            var prefix = 0;
            if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1) prefix = 3;
            else if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 0 && data[i + 3] == 1) prefix = 4;
            if (prefix == 0)
            {
                i++;
                continue;
            }
            var nalStart = i + prefix;
            if (nalStart >= length) return false;
            var nalEnd = length;
            for (var j = nalStart + 1; j + 3 <= length; j++)
            {
                if (data[j] == 0 && data[j + 1] == 0 && (data[j + 2] == 1 ||
                    (data[j + 2] == 0 && j + 3 < length && data[j + 3] == 1)))
                {
                    nalEnd = j;
                    break;
                }
            }
            if ((data[nalStart] & 0x1F) == nalType)
            {
                start = nalStart;
                size = nalEnd - nalStart;
                return size > 0;
            }
            i = nalEnd;
        }
        return false;
    }

    private static void WriteStartCode(byte[] target, ref int offset)
    {
        target[offset++] = 0;
        target[offset++] = 0;
        target[offset++] = 0;
        target[offset++] = 1;
    }

    private static (int, int)? TryParseSpsSize(ReadOnlySpan<byte> sps)
    {
        try
        {
            var rbsp = new List<byte>(sps.Length);
            for (var i = 1; i < sps.Length; i++)
            {
                if (i >= 2 && sps[i] == 3 && sps[i - 1] == 0 && sps[i - 2] == 0) continue;
                rbsp.Add(sps[i]);
            }
            var reader = new BitReader(rbsp.ToArray());
            var profile = reader.Bits(8);
            reader.Bits(8);
            reader.Bits(8);
            reader.Ue();
            var chroma = 1;
            if (profile is 100 or 110 or 122 or 244 or 44 or 83 or 86 or 118 or 128 or 138 or 139 or 134)
            {
                chroma = reader.Ue();
                if (chroma == 3) reader.Bits(1);
                reader.Ue();
                reader.Ue();
                reader.Bits(1);
                if (reader.Bits(1) == 1)
                {
                    var count = chroma != 3 ? 8 : 12;
                    for (var i = 0; i < count; i++)
                    {
                        if (reader.Bits(1) != 1) continue;
                        var size = i < 6 ? 16 : 64;
                        var last = 8;
                        for (var j = 0; j < size; j++)
                            if (last != 0) last = (last + reader.Se() + 256) % 256;
                    }
                }
            }
            reader.Ue();
            var poc = reader.Ue();
            if (poc == 0) reader.Ue();
            else if (poc == 1)
            {
                reader.Bits(1);
                reader.Se();
                reader.Se();
                var count = reader.Ue();
                for (var i = 0; i < count; i++) reader.Se();
            }
            reader.Ue();
            reader.Bits(1);
            var widthMbs = reader.Ue() + 1;
            var heightMap = reader.Ue() + 1;
            var frameMbsOnly = reader.Bits(1);
            if (frameMbsOnly == 0) reader.Bits(1);
            reader.Bits(1);
            var crop = reader.Bits(1);
            var left = 0; var right = 0; var top = 0; var bottom = 0;
            if (crop == 1)
            {
                left = reader.Ue();
                right = reader.Ue();
                top = reader.Ue();
                bottom = reader.Ue();
            }
            var subWidth = chroma == 3 ? 1 : 2;
            var subHeight = chroma == 1 ? 2 : 1;
            var cropUnitX = chroma == 0 ? 1 : subWidth;
            var cropUnitY = (chroma == 0 ? 1 : subHeight) * (2 - frameMbsOnly);
            var width = widthMbs * 16 - cropUnitX * (left + right);
            var height = (int)((2 - frameMbsOnly) * heightMap * 16L - cropUnitY * (top + bottom));
            return ((int)width, height);
        }
        catch
        {
            return null;
        }
    }

    private sealed class BitReader(byte[] data)
    {
        private int _bit;

        public int Ue()
        {
            var zeros = 0;
            while (_bit < data.Length * 8 && Get() == 0) zeros++;
            long value = 1;
            for (var i = 0; i < zeros; i++) value = (value << 1) | Get();
            return (int)(value - 1);
        }

        public int Se()
        {
            var value = Ue();
            return (value & 1) == 1 ? (value + 1) / 2 : -(value / 2);
        }

        public uint Bits(int count)
        {
            uint value = 0;
            for (var i = 0; i < count; i++) value = (value << 1) | (uint)Get();
            return value;
        }

        private int Get()
        {
            if (_bit >= data.Length * 8) throw new InvalidOperationException();
            var value = (data[_bit >> 3] >> (7 - (_bit & 7))) & 1;
            _bit++;
            return value;
        }
    }

    private void Reset()
    {
        try { _transform?.ProcessMessage(TMessageType.MessageNotifyEndOfStream, UIntPtr.Zero); } catch { }
        _transform?.Dispose();
        _transform = null;
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        Reset();
        lock (MfLock)
        {
            if (--_mfRefCount == 0) MediaFactory.MFShutdown();
        }
    }
}
