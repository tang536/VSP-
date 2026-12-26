using System.Runtime.InteropServices;
using Vortice.MediaFoundation;

namespace VSP.Core;







public sealed class H264MfEncoder : IDisposable
{
    private const int NeedMoreInput = unchecked((int)0xC00D6D72);
    private const int StreamChange = unchecked((int)0xC00D6D61);

    private static readonly object MfLock = new();
    private static int _mfRefCount;

    private readonly int _fps;
    private IMFTransform? _transform;
    private readonly bool _providesSamples;
    private readonly int _outputSize;
    private byte[] _sendBuffer;
    private byte[]? _config;
    private long _timeUs;
    private bool _disposed;

    public int Width { get; }
    public int Height { get; }
    public int Fps => _fps;
    public int Bitrate { get; }
    public int InputSize => Width * Height * 3 / 2;

    
    public byte[]? Config => _config;

    public H264MfEncoder(int width, int height, int fps, int bitrate)
    {
        
        Width = Math.Max(16, (Math.Max(16, width) + 1) & ~1);
        Height = Math.Max(16, (Math.Max(16, height) + 1) & ~1);
        _fps = Math.Clamp(fps, 1, 240);
        Bitrate = Math.Clamp(bitrate, 200_000, 60_000_000);
        _sendBuffer = new byte[Math.Max(64 * 1024, Width * Height / 2)];

        lock (MfLock)
        {
            if (_mfRefCount++ == 0) MediaFactory.MFStartup(false);
        }

        try
        {
            var input = MediaFactory.MFCreateMediaType();
            var output = MediaFactory.MFCreateMediaType();
            try
            {
                input.Set(MediaTypeAttributeKeys.MajorType, MediaTypeGuids.Video);
                input.Set(MediaTypeAttributeKeys.Subtype, VideoFormatGuids.NV12);
                MediaFactory.MFSetAttributeSize(input, MediaTypeAttributeKeys.FrameSize,
                    (uint)Width, (uint)Height);
                MediaFactory.MFSetAttributeRatio(input, MediaTypeAttributeKeys.FrameRate,
                    (uint)_fps, 1);
                MediaFactory.MFSetAttributeRatio(input, MediaTypeAttributeKeys.PixelAspectRatio, 1, 1);
                input.Set(MediaTypeAttributeKeys.InterlaceMode, 2u);

                output.Set(MediaTypeAttributeKeys.MajorType, MediaTypeGuids.Video);
                output.Set(MediaTypeAttributeKeys.Subtype, VideoFormatGuids.H264);
                MediaFactory.MFSetAttributeSize(output, MediaTypeAttributeKeys.FrameSize,
                    (uint)Width, (uint)Height);
                MediaFactory.MFSetAttributeRatio(output, MediaTypeAttributeKeys.FrameRate,
                    (uint)_fps, 1);
                MediaFactory.MFSetAttributeRatio(output, MediaTypeAttributeKeys.PixelAspectRatio, 1, 1);
                output.Set(MediaTypeAttributeKeys.InterlaceMode, 2u);
                output.Set(MediaTypeAttributeKeys.AvgBitrate, (uint)Bitrate);
                output.Set(MediaTypeAttributeKeys.MaxKeyframeSpacing, (uint)Math.Max(1, _fps));

                var inInfo = new RegisterTypeInfo
                {
                    GuidMajorType = MediaTypeGuids.Video,
                    GuidSubtype = VideoFormatGuids.NV12
                };
                var outInfo = new RegisterTypeInfo
                {
                    GuidMajorType = MediaTypeGuids.Video,
                    GuidSubtype = VideoFormatGuids.H264
                };

                IMFTransform? transform = null;
                using (var activates = MediaFactory.MFTEnumEx(TransformCategoryGuids.VideoEncoder,
                    (uint)EnumFlag.EnumFlagSyncmft, inInfo, outInfo))
                {
                    foreach (var activate in activates)
                    {
                        var candidate = activate.ActivateObject<IMFTransform>();
                        if (candidate is null) continue;
                        try
                        {
                            MfTransformLowLatency.Enable(candidate);
                            
                            
                            candidate.SetOutputType(0, output, 0);
                            candidate.SetInputType(0, input, 0);
                            transform = candidate;
                            break;
                        }
                        catch
                        {
                            candidate.Dispose();
                        }
                    }
                }
                if (transform is null)
                    throw new InvalidOperationException("no H.264 MF encoder available");

                _transform = transform;
                var outStreamInfo = transform.GetOutputStreamInfo(0);
                _providesSamples =
                    (outStreamInfo.Flags & (int)OutputStreamInfoFlags.OutputStreamProvidesSamples) != 0;
                _outputSize = Math.Max(outStreamInfo.Size, Width * Height * 2);
                TryReadCurrentConfig();
                transform.ProcessMessage(TMessageType.MessageNotifyBeginStreaming, UIntPtr.Zero);
                transform.ProcessMessage(TMessageType.MessageNotifyStartOfStream, UIntPtr.Zero);
            }
            finally
            {
                input.Dispose();
                output.Dispose();
            }
        }
        catch
        {
            try { _transform?.Dispose(); } catch { }
            _transform = null;
            lock (MfLock)
            {
                if (--_mfRefCount == 0) MediaFactory.MFShutdown();
            }
            throw;
        }
    }

    private void TryReadCurrentConfig()
    {
        var transform = _transform;
        if (transform is null) return;
        try
        {
            using var current = transform.GetOutputCurrentType(0);
            if (current is null) return;
            var blob = current.GetBlob(MediaTypeAttributeKeys.MpegSequenceHeader);
            if (blob is null || blob.Length < 8) return;
            if (!HasByteNal(blob, 7) || !HasByteNal(blob, 8)) return;
            _config = blob;
        }
        catch { }
    }

    
    
    
    
    public bool Encode(byte[] nv12, Action<byte[], int, bool> onSample)
    {
        if (_disposed) return false;
        var transform = _transform;
        if (transform is null || nv12 is null || nv12.Length < InputSize) return false;
        using var inputSample = MediaFactory.MFCreateSample();
        using var inputBuffer = MediaFactory.MFCreateMemoryBuffer(InputSize);
        inputBuffer.Lock(out var inputPtr, out _, out _);
        Marshal.Copy(nv12, 0, inputPtr, InputSize);
        inputBuffer.Unlock();
        inputBuffer.CurrentLength = InputSize;
        inputSample.AddBuffer(inputBuffer);
        inputSample.SampleTime = _timeUs;
        inputSample.SampleDuration = 1_000_000L / _fps;
        _timeUs += 1_000_000L / _fps;
        transform.ProcessInput(0, inputSample, 0);

        for (var guard = 0; guard < 8; guard++)
        {
            OutputDataBuffer output = default;
            IMFSample? owned = null;
            IMFMediaBuffer? ownedBuffer = null;
            if (!_providesSamples)
            {
                owned = MediaFactory.MFCreateSample();
                ownedBuffer = MediaFactory.MFCreateMemoryBuffer(_outputSize);
                owned.AddBuffer(ownedBuffer);
                output.Sample = owned;
            }
            var result = transform.ProcessOutput(ProcessOutputFlags.None, 1, ref output, out _);
            if (result.Code == NeedMoreInput)
            {
                ReleaseOutput(ref output, _providesSamples);
                ownedBuffer?.Dispose();
                owned?.Dispose();
                break;
            }
            if (result.Code == StreamChange)
            {
                ReleaseOutput(ref output, _providesSamples);
                ownedBuffer?.Dispose();
                owned?.Dispose();
                TryReadCurrentConfig();
                continue;
            }
            if (result.Failure)
            {
                ReleaseOutput(ref output, _providesSamples);
                ownedBuffer?.Dispose();
                owned?.Dispose();
                throw new InvalidOperationException($"H.264 encode failed: 0x{result.Code:X8}");
            }

            var produced = _providesSamples ? output.Sample : owned;
            byte[]? frameData = null;
            var frameLength = 0;
            var keyframe = false;
            if (produced is not null)
            {
                try
                {
                    using var contiguous = produced.ConvertToContiguousBuffer();
                    contiguous.Lock(out var ptr, out _, out var len);
                    try
                    {
                        if (len > 0)
                        {
                            if (_config is null)
                            {
                                var extracted = TryExtractConfig(ptr, len);
                                if (extracted is not null) _config = extracted;
                            }
                            keyframe = HasNal(ptr, len, 5);
                            if (keyframe || HasNal(ptr, len, 1))
                            {
                                var hasSps = HasNal(ptr, len, 7);
                                var prefix = keyframe && !hasSps && _config is { Length: > 0 } cfg
                                    ? cfg.Length : 0;
                                EnsureSendCapacity(prefix + len);
                                if (prefix > 0) Buffer.BlockCopy(_config!, 0, _sendBuffer, 0, prefix);
                                Marshal.Copy(ptr, _sendBuffer, prefix, len);
                                frameData = _sendBuffer;
                                frameLength = prefix + len;
                            }
                        }
                    }
                    finally
                    {
                        contiguous.Unlock();
                    }
                }
                finally
                {
                    ReleaseOutput(ref output, _providesSamples);
                    ownedBuffer?.Dispose();
                    owned?.Dispose();
                }
                if (frameData is not null && frameLength > 0 && onSample is not null)
                    onSample(frameData, frameLength, keyframe);
            }
            else
            {
                ReleaseOutput(ref output, _providesSamples);
                ownedBuffer?.Dispose();
                owned?.Dispose();
            }
        }
        return true;
    }

    private void EnsureSendCapacity(int size)
    {
        if (_sendBuffer.Length >= size) return;
        var grown = new byte[Math.Max(size, _sendBuffer.Length * 2)];
        _sendBuffer = grown;
    }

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

    private static unsafe bool HasNal(IntPtr data, int length, int nalType)
    {
        var span = new ReadOnlySpan<byte>(data.ToPointer(), length);
        return HasByteNal(span, nalType);
    }

    private static bool HasByteNal(ReadOnlySpan<byte> data, int nalType)
    {
        for (var i = 0; i + 3 < data.Length;)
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
            if (nalStart < data.Length && (data[nalStart] & 0x1F) == nalType) return true;
            i = nalStart + 1;
        }
        return false;
    }

    private static unsafe byte[]? TryExtractConfig(IntPtr data, int length)
    {
        var span = new ReadOnlySpan<byte>(data.ToPointer(), length);
        var sps = FindNal(span, 7);
        var pps = FindNal(span, 8);
        if (sps is null || pps is null) return null;
        var result = new byte[4 + sps.Length + 4 + pps.Length];
        var offset = 0;
        result[offset++] = 0; result[offset++] = 0; result[offset++] = 0; result[offset++] = 1;
        sps.CopyTo(result.AsSpan(offset));
        offset += sps.Length;
        result[offset++] = 0; result[offset++] = 0; result[offset++] = 0; result[offset++] = 1;
        pps.CopyTo(result.AsSpan(offset));
        return result;
    }

    private static byte[]? FindNal(ReadOnlySpan<byte> data, int nalType)
    {
        for (var i = 0; i + 3 < data.Length;)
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
            if (nalStart >= data.Length) return null;
            var nalEnd = data.Length;
            for (var j = nalStart + 1; j + 3 <= data.Length; j++)
            {
                if (data[j] == 0 && data[j + 1] == 0 && (data[j + 2] == 1 ||
                    (data[j + 2] == 0 && j + 3 < data.Length && data[j + 3] == 1)))
                {
                    nalEnd = j;
                    break;
                }
            }
            if ((data[nalStart] & 0x1F) == nalType && nalEnd > nalStart)
                return data.Slice(nalStart, nalEnd - nalStart).ToArray();
            i = nalEnd;
        }
        return null;
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        var transform = _transform;
        _transform = null;
        if (transform is not null)
        {
            try { transform.ProcessMessage(TMessageType.MessageNotifyEndOfStream, UIntPtr.Zero); } catch { }
            try { transform.Dispose(); } catch { }
        }
        lock (MfLock)
        {
            if (--_mfRefCount == 0) MediaFactory.MFShutdown();
        }
    }
}
