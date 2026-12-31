using System.Buffers.Binary;
using System.Collections.Concurrent;
using System.ComponentModel;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace VSP.Core;


public sealed class LanDevice : INotifyPropertyChanged
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string Kind { get; set; } = "pc"; 
    public string Ip { get; set; } = "";
    public int Port { get; set; }
    public DateTime LastSeen { get; set; }
    public bool IsAndroid => string.Equals(Kind, "android", StringComparison.OrdinalIgnoreCase);

    private bool _isConnected;
    
    public bool IsConnected
    {
        get => _isConnected;
        set { if (_isConnected != value) { _isConnected = value; PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(IsConnected))); } }
    }
    public event PropertyChangedEventHandler? PropertyChanged;
}

public sealed class LanFileEntry
{
    [JsonPropertyName("name")]
    public string Name { get; set; } = "";
    [JsonPropertyName("path")]
    public string Path { get; set; } = "";   
    [JsonPropertyName("dir")]
    public bool IsDir { get; set; }
    [JsonPropertyName("size")]
    public long Size { get; set; }
    
    [JsonIgnore]
    public string LocalPath { get; set; } = "";
    [JsonIgnore]
    public bool HasLocalPath => !string.IsNullOrEmpty(LocalPath);
    [JsonIgnore]
    public string SizeText => Size < 1024 ? $"{Size} B"
        : Size < 1024 * 1024 ? $"{Size / 1024.0:0.0} KB"
        : $"{Size / 1024.0 / 1024.0:0.0} MB";
}


public sealed class LanPairRequest
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string Kind { get; set; } = "android";
    public string Ip { get; set; } = "";
    public int Port { get; set; }
    public DateTime Time { get; set; } = DateTime.Now;
}


public sealed class LanControlRequest
{
    public string RequestId { get; set; } = "";
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string Kind { get; set; } = "android";
    public string Ip { get; set; } = "";
    public int Port { get; set; }
    public DateTime Time { get; set; } = DateTime.Now;
}


public sealed record LanControlStart(string Cid, string Result);


public sealed record LanEnqueueRequest(string Url, string Title);


public sealed record LanScreenStats(
    double CaptureFps,
    double EncodeFps,
    double SendFps,
    int BytesPerSecond,
    bool Dxgi,
    int Clients,
    int TargetFps);











public sealed class LanService : IDisposable
{
    public const int UdpPort = 45320;
    public const int HttpPort = 45321;
    
    private const int PollCaptureFps = 25;
    public const string Token = "TBOX2026";

    private readonly string _deviceId = Guid.NewGuid().ToString("N")[..10];
    private readonly string _deviceName;
    private readonly string _shareRoot;
    private readonly ConcurrentDictionary<string, LanDevice> _devices = new();
    private readonly HashSet<string> _localIps = new(StringComparer.OrdinalIgnoreCase);
    private readonly ConcurrentDictionary<string, LanPairRequest> _pairRequests = new();
    private readonly ConcurrentDictionary<string, bool> _pairAnswers = new();
    private readonly ConcurrentDictionary<string, DateTime> _pairAnswerTimes = new();
    private readonly ConcurrentDictionary<string, LanControlRequest> _controlRequests = new();
    private readonly ConcurrentDictionary<string, bool> _controlAnswers = new();
    private string? _activeControlCid;
    private string? _activeControllerId;
    
    
    
    private long _controlAuthorizedTicks;
    private long _lastScreenStreamTicks;
    
    private long _peerClaimsMeAt;
    
    private readonly ConcurrentDictionary<string, string> _sessionKeys = new(StringComparer.OrdinalIgnoreCase);
    private readonly ConcurrentDictionary<string, long> _seenNonces = new(StringComparer.OrdinalIgnoreCase);
    
    
    private readonly ConcurrentDictionary<string, string> _pairAnswerIps = new(StringComparer.OrdinalIgnoreCase);
    
    private readonly ConcurrentDictionary<string, (int Count, long Start)> _pairRate = new(StringComparer.OrdinalIgnoreCase);
    
    private volatile bool _transferEnabled = true;
    private volatile bool _remoteEnabled = true;
    private readonly HttpClient _client = new() { Timeout = TimeSpan.FromSeconds(8) };
    
    
    private static readonly HttpClient ProbeClient = new(new SocketsHttpHandler
    {
        UseProxy = false,
        ConnectTimeout = TimeSpan.FromMilliseconds(700),
    })
    { Timeout = TimeSpan.FromMilliseconds(1200) };
    
    private readonly HttpClient _streamClient = new(new SocketsHttpHandler
    {
        ConnectTimeout = TimeSpan.FromSeconds(8),
        PooledConnectionIdleTimeout = TimeSpan.FromSeconds(30),
    })
    { Timeout = Timeout.InfiniteTimeSpan };
    private readonly object _screenCaptureLock = new();
    private CancellationTokenSource? _screenCaptureCts;
    private volatile byte[]? _screenFrame;
    private long _screenFrameStamp;
    private long _screenFrameSeq;
    private readonly object _screenPublishLock = new();
    private string? _screenQuality;
    private int _screenStreamClients;
    private int _screenH264Clients;
    private readonly SemaphoreSlim _screenH264Gate = new(1, 1);
    private int _screenFps = 120;
    private int _screenMonitorIndex;
    private volatile bool _screenCaptureRestart;
    
    
    private long _statCapture;
    private long _statEncode;
    private long _statSend;
    private long _statBytes;
    private long _statWindowStart = Stopwatch.GetTimestamp();
    private readonly object _statsLock = new();
    private double _captureFps;
    private double _encodeFps;
    private double _sendFps;
    private int _bytesPerSecond;
    private volatile bool _dxgiCaptureActive;
    
    private readonly object _frameSignalLock = new();
    private TaskCompletionSource _frameSignal = CreateFrameSignal();

    
    
    private Bitmap? _gdiScaled;
    private Graphics? _gdiScaledGraphics;
    private MemoryStream? _gdiJpegBuffer;
    private ImageCodecInfo? _gdiJpegCodec;
    private EncoderParameters? _gdiJpegParams;
    private long _gdiJpegQuality = -1;
    private int _gdiScaledWidth;
    private int _gdiScaledHeight;

    private static TaskCompletionSource CreateFrameSignal() =>
        new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly object _connLock = new();
    private string? _connectedPeerId;
    private LanDevice? _connectedPeer;
    private UdpClient? _udp;
    private TcpListener? _tcp;
    private CancellationTokenSource? _cts;
    private int _probeBusy;
    private string DeviceId => _deviceId;

    private static string CanonicalQuery(IEnumerable<KeyValuePair<string, string>> qs) =>
        string.Join("&", qs
            .Where(x => !string.Equals(x.Key, "k", StringComparison.OrdinalIgnoreCase)
                     && !string.Equals(x.Key, "s", StringComparison.OrdinalIgnoreCase))
            .OrderBy(x => x.Key, StringComparer.Ordinal)
            .Select(x => $"{x.Key}={x.Value}"));

    private string Sign(string peerId, string method, string path, string canonical, byte[] body,
                        string? keyOverride = null)
    {
        
        var key = keyOverride ?? (_sessionKeys.TryGetValue(peerId, out var k) ? k : Token);
        
        var bodyHash = Convert.ToHexString(SHA256.HashData(body)).ToLowerInvariant();
        var data = $"{method}\n{path}\n{canonical}\n{bodyHash}";
        using var hmac = new HMACSHA256(Encoding.UTF8.GetBytes(key));
        return Convert.ToHexString(hmac.ComputeHash(Encoding.UTF8.GetBytes(data))).ToLowerInvariant();
    }

    private bool Verify(IReadOnlyDictionary<string, string> qs, string method, string path, byte[] body)
    {
        
        
        if (!qs.TryGetValue("v", out var v) || v != "2") return false;
        if (!qs.TryGetValue("s", out var sig) || string.IsNullOrEmpty(sig)) return false;
        if (!qs.TryGetValue("n", out var nonce) || string.IsNullOrEmpty(nonce)) return false;

        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        foreach (var (key, seen) in _seenNonces)
            if (now - seen > 5 * 60 * 1000) _seenNonces.TryRemove(key, out _);
        if (!_seenNonces.TryAdd(nonce, now)) return false;

        var peer = qs.GetValueOrDefault("id") ?? "";
        
        
        var bootstrap = path is "/hello" or "/pair" or "/pair-result";
        var hasSession = _sessionKeys.TryGetValue(peer, out var sessionKey);
        if (!bootstrap && !hasSession) return false;
        var canonical = CanonicalQuery(qs);
        var verifyKey = hasSession ? sessionKey : Token;
        var expected = Sign(peer, method, path, canonical, body, verifyKey);
        if (CryptographicOperations.FixedTimeEquals(
                Encoding.UTF8.GetBytes(expected), Encoding.UTF8.GetBytes(sig.ToLowerInvariant())))
            return true;
        
        if (bootstrap && hasSession)
        {
            var fallback = Sign(peer, method, path, canonical, body, Token);
            return CryptographicOperations.FixedTimeEquals(
                Encoding.UTF8.GetBytes(fallback), Encoding.UTF8.GetBytes(sig.ToLowerInvariant()));
        }
        return false;
    }

    private string SignedUrl(LanDevice dev, string path, Dictionary<string, string>? query = null,
                             string method = "GET", byte[]? body = null)
    {
        query ??= [];
        query["id"] = DeviceId;
        query["n"] = Guid.NewGuid().ToString("N");
        query["v"] = "2";
        
        var bootstrap = path is "/pair" or "/pair-result";
        query["s"] = Sign(dev.Id, method, path, CanonicalQuery(query), body ?? [],
            bootstrap ? Token : null);
        var text = string.Join("&", query.Select(x => $"{x.Key}={Uri.EscapeDataString(x.Value)}"));
        return $"http://{dev.Ip}:{dev.Port}{path}?k={Token}&{text}";
    }

    public string LocalIp { get; private set; } = "127.0.0.1";
    public string ShareRoot => _shareRoot;
    
    public bool TransferEnabled { get => _transferEnabled; set => _transferEnabled = value; }
    
    public bool RemoteEnabled
    {
        get => _remoteEnabled;
        set
        {
            _remoteEnabled = value;
            if (!value) ClearControlState();
        }
    }
    
    public string SelfId => _deviceId;
    
    public string? ServiceError { get; private set; }
    public IReadOnlyList<LanDevice> Devices => _devices.Values
        .OrderBy(d => d.IsAndroid).ThenBy(d => d.Name).ToList();
    public event Action? DevicesChanged;
    
    public event Action<string, long, long>? FileIncoming;
    
    public event Action<string, long>? FileReceived;
    
    public event Action<string>? TextReceived;
    public event Action<LanEnqueueRequest>? EnqueueRequested;
    
    public event Action<LanPairRequest>? PairRequested;
    
    public event Action<LanControlRequest>? ControlRequested;
    
    public event Action? ConnectionChanged;
    
    public Func<SyncSnapshot, SyncSnapshot?>? SyncMerge { get; set; }

    
    public string? ConnectedPeerId { get { lock (_connLock) return _connectedPeerId; } }
    
    public LanDevice? ConnectedPeer { get { lock (_connLock) return _connectedPeer; } }
    public bool IsConnectedTo(string id) => !string.IsNullOrEmpty(id) && id == ConnectedPeerId;

    public LanService(string deviceName, string shareRoot)
    {
        _deviceName = string.IsNullOrWhiteSpace(deviceName) ? "电脑" : deviceName;
        _shareRoot = shareRoot;
        try { Directory.CreateDirectory(_shareRoot); } catch { }
    }

    public void Start()
    {
        _cts = new CancellationTokenSource();
        StartDiscovery(_cts.Token);
        StartHttp();
    }

    

    private void StartDiscovery(CancellationToken ct)
    {
        try
        {
            _udp = new UdpClient { EnableBroadcast = true };
            
            
            _udp.Client.Bind(new IPEndPoint(IPAddress.Any, UdpPort));

            
            byte[] HelloBytes() => Encoding.UTF8.GetBytes(JsonSerializer.Serialize(new
            {
                id = _deviceId, n = _deviceName, t = "pc", p = HttpPort, k = Token,
                c = ConnectedPeerId ?? ""
            }));
            var targets = BroadcastAddresses();
            foreach (var ip in GetLocalPrivateIps()) _localIps.Add(ip);
            LocalIp = _localIps.FirstOrDefault() ?? "127.0.0.1";

            _ = Task.Run(async () =>
            {
                var round = 0;
                while (!ct.IsCancellationRequested)
                {
                    var helloBytes = HelloBytes();
                    foreach (var t in targets)
                    {
                        try { await _udp!.SendAsync(helloBytes, new IPEndPoint(t, UdpPort), ct); }
                        catch { }
                    }
                    
                    
                    foreach (var dev in _devices.Values.ToArray())
                    {
                        if (!IPAddress.TryParse(dev.Ip, out var ip)) continue;
                        try { await _udp!.SendAsync(helloBytes, new IPEndPoint(ip, UdpPort), ct); }
                        catch { }
                    }
                    
                    if (++round % 6 == 0 && _devices.IsEmpty) await SweepSubnetAsync(helloBytes, ct);
                    
                    
                    
                    if ((round == 1 || round % 6 == 0) && !_devices.Values.Any(d => d.IsAndroid))
                        KickPhoneProbe(ct);
                    try { await Task.Delay(2000, ct); } catch { break; }
                }
            }, ct);

            _ = Task.Run(async () =>
            {
                while (!ct.IsCancellationRequested)
                {
                    try
                    {
                        var r = await _udp!.ReceiveAsync(ct);
                        var ip = r.RemoteEndPoint.Address;
                        if (!IsLanAddress(ip.ToString()) || _localIps.Contains(ip.ToString())) continue;
                        using var doc = JsonDocument.Parse(Encoding.UTF8.GetString(r.Buffer));
                        var root = doc.RootElement;
                        if (!root.TryGetProperty("k", out var k) || k.GetString() != Token) continue;
                        var id = root.GetProperty("id").GetString() ?? "";
                        if (string.IsNullOrEmpty(id) || id == _deviceId) continue;
                        var peerConnectedTo = root.TryGetProperty("c", out var c) ? c.GetString() ?? "" : "";
                        var name = root.TryGetProperty("n", out var n) ? n.GetString() ?? "设备" : "设备";
                        var kind = root.TryGetProperty("t", out var t) ? t.GetString() ?? "pc" : "pc";
                        var port = root.TryGetProperty("p", out var p) ? p.GetInt32() : HttpPort;
                        
                        LanDevice dev;
                        if (_devices.TryGetValue(id, out var existing))
                        {
                            dev = existing;
                            dev.Name = name; dev.Kind = kind; dev.Ip = ip.ToString();
                            dev.Port = port; dev.LastSeen = DateTime.Now;
                        }
                        else
                        {
                            dev = new LanDevice
                            {
                                Id = id, Name = name, Kind = kind, Ip = ip.ToString(),
                                Port = port, LastSeen = DateTime.Now,
                            };
                            _devices[id] = dev;
                        }
                        
                        
                        if (peerConnectedTo == _deviceId)
                        {
                            Interlocked.Exchange(ref _peerClaimsMeAt, DateTime.UtcNow.Ticks);
                            if (!IsConnectedTo(id)) SetConnected(dev);
                        }
                        SyncDeviceFlags();
                        DevicesChanged?.Invoke();
                    }
                    catch (OperationCanceledException) { break; }
                    catch { }
                }
            }, ct);

            
            _ = Task.Run(async () =>
            {
                while (!ct.IsCancellationRequested)
                {
                    try
                    {
                        await Task.Delay(3000, ct);
                        var cutoff = DateTime.Now.AddSeconds(-30);
                        var dead = _devices.Values.Where(d => d.LastSeen < cutoff).Select(d => d.Id).ToList();
                        if (dead.Count > 0)
                        {
                            foreach (var id in dead) _devices.TryRemove(id, out _);
                            
                            DevicesChanged?.Invoke();
                        }
                        
                        
                        if (ConnectedPeerId is not null)
                        {
                            var last = Interlocked.Read(ref _peerClaimsMeAt);
                            if (last == 0) Interlocked.Exchange(ref _peerClaimsMeAt, DateTime.UtcNow.Ticks);
                            else if (DateTime.UtcNow.Ticks - last > TimeSpan.FromSeconds(30).Ticks)
                                ClearConnected();
                        }
                    }
                    catch (OperationCanceledException) { break; }
                    catch { }
                }
            }, ct);
        }
        catch (Exception ex)
        {
            ServiceError = "局域网发现启动失败：" + ex.Message;
            try { DevicesChanged?.Invoke(); } catch { }
        }
    }

    
    private static List<IPAddress> BroadcastAddresses()
    {
        var list = new List<IPAddress>();
        var seen = new HashSet<string>();
        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork || !IsPrivate(ua.Address)) continue;
                    var ip = ua.Address.GetAddressBytes();
                    var mask = ua.IPv4Mask?.GetAddressBytes();
                    byte[] bc;
                    if (mask != null && mask.Length == 4)
                    {
                        bc = new byte[4];
                        for (var i = 0; i < 4; i++) bc[i] = (byte)(ip[i] | (~mask[i] & 0xFF));
                    }
                    else bc = new[] { ip[0], ip[1], ip[2], (byte)255 };
                    var addr = new IPAddress(bc);
                    if (seen.Add(addr.ToString())) list.Add(addr);
                }
            }
        }
        catch { }
        if (seen.Add(IPAddress.Broadcast.ToString())) list.Add(IPAddress.Broadcast);
        return list;
    }

    
    private async Task SweepSubnetAsync(byte[] hello, CancellationToken ct)
    {
        if (!IPAddress.TryParse(LocalIp, out var local) || !IsPrivate(local)) return;
        var b = local.GetAddressBytes();
        for (var i = 1; i < 255; i++)
        {
            if (ct.IsCancellationRequested) return;
            var target = new IPAddress(new[] { b[0], b[1], b[2], (byte)i });
            if (target.Equals(local) || _localIps.Contains(target.ToString())) continue;
            try { await _udp!.SendAsync(hello, new IPEndPoint(target, UdpPort), ct); }
            catch { }
        }
    }

    
    
    
    
    private void KickPhoneProbe(CancellationToken ct)
    {
        if (Interlocked.CompareExchange(ref _probeBusy, 1, 0) != 0) return;
        _ = Task.Run(async () =>
        {
            try { await ProbePhonesHttpAsync(ct); }
            catch { }
            finally { Interlocked.Exchange(ref _probeBusy, 0); }
        }, ct);
    }

    
    
    
    
    
    private async Task ProbePhonesHttpAsync(CancellationToken ct)
    {
        var prefixes = new HashSet<string>(StringComparer.Ordinal);
        foreach (var text in GetLocalPrivateIps())
        {
            if (!IPAddress.TryParse(text, out var addr) || !IsPrivate(addr)) continue;
            var b = addr.GetAddressBytes();
            prefixes.Add($"{b[0]}.{b[1]}.{b[2]}");
        }
        if (prefixes.Count == 0 && IPAddress.TryParse(LocalIp, out var only) && IsPrivate(only))
        {
            var b = only.GetAddressBytes();
            prefixes.Add($"{b[0]}.{b[1]}.{b[2]}");
        }

        var targets = new List<string>();
        foreach (var prefix in prefixes)
        {
            for (var i = 1; i < 255; i++)
            {
                var ip = $"{prefix}.{i}";
                if (ip == LocalIp || _localIps.Contains(ip)) continue;
                targets.Add(ip);
            }
        }
        if (targets.Count == 0) return;

        using var gate = new SemaphoreSlim(24);
        var tasks = new List<Task>();
        foreach (var ip in targets)
        {
            if (ct.IsCancellationRequested) break;
            if (_devices.Values.Any(d => d.IsAndroid)) break;
            await gate.WaitAsync(ct);
            var target = ip;
            tasks.Add(Task.Run(async () =>
            {
                try { await ProbeOneAsync(target, ct); }
                catch { }
                finally { gate.Release(); }
            }, ct));
        }
        try { await Task.WhenAll(tasks); } catch { }
    }

    private async Task ProbeOneAsync(string ip, CancellationToken ct)
    {
        
        var stub = new LanDevice { Id = "", Ip = ip, Port = HttpPort };
        var q = new Dictionary<string, string> { ["full"] = "1", ["probe"] = "1" };
        var url = SignedUrl(stub, "/hello", q);
        using var resp = await ProbeClient.GetAsync(url, ct);
        if (!resp.IsSuccessStatusCode) return;
        var text = (await resp.Content.ReadAsStringAsync(ct)).Trim();
        if (!text.StartsWith('{')) return;
        using var doc = JsonDocument.Parse(text);
        var root = doc.RootElement;
        var id = root.TryGetProperty("id", out var idEl) ? idEl.GetString() ?? "" : "";
        if (string.IsNullOrEmpty(id) || id == _deviceId) return;
        var name = root.TryGetProperty("n", out var nEl) ? nEl.GetString() ?? "手机" : "手机";
        var kind = root.TryGetProperty("t", out var tEl) ? tEl.GetString() ?? "android" : "android";
        var port = root.TryGetProperty("p", out var pEl) && pEl.TryGetInt32(out var pv) ? pv : HttpPort;
        if (_devices.TryGetValue(id, out var existing))
        {
            existing.Name = name; existing.Kind = kind; existing.Ip = ip;
            existing.Port = port; existing.LastSeen = DateTime.Now;
        }
        else
        {
            _devices[id] = new LanDevice
            {
                Id = id, Name = name, Kind = kind, Ip = ip, Port = port, LastSeen = DateTime.Now,
            };
        }
        SyncDeviceFlags();
        DevicesChanged?.Invoke();
    }

    

    private void StartHttp()
    {
        try
        {
            _tcp = new TcpListener(IPAddress.Any, HttpPort);
            _tcp.Start();
            _ = Task.Run(async () =>
            {
                while (_tcp is not null)
                {
                    TcpClient client;
                    try { client = await _tcp.AcceptTcpClientAsync(); }
                    catch { break; }
                    _ = Task.Run(() => HandleClientAsync(client));
                }
            });
        }
        catch (Exception ex)
        {
            ServiceError = "局域网服务启动失败：" + ex.Message;
            try { DevicesChanged?.Invoke(); } catch { }
        }
    }

    private async Task HandleClientAsync(TcpClient client)
    {
        try
        {
            client.ReceiveTimeout = 20000;
            client.SendTimeout = 20000;
            
            client.NoDelay = true;
            
            try { client.SendBufferSize = 1024 * 1024; } catch { }
            var stream = client.GetStream();

            var requestLine = await ReadLineAsync(stream);
            if (string.IsNullOrEmpty(requestLine)) return;
            var parts = requestLine.Split(' ');
            if (parts.Length < 2) { Respond(stream, 400, "bad request"); return; }
            var target = parts[1];

            var qi = target.IndexOf('?');
            var path = qi >= 0 ? target[..qi] : target;
            var qs = ParseQuery(qi >= 0 ? target[(qi + 1)..] : "");
            if (!qs.TryGetValue("k", out var token) || token != Token)
            {
                Respond(stream, 403, "forbidden");
                return;
            }

            const long maxBody = 64L * 1024L * 1024L;
            long contentLen = 0;
            var headers = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            string? line;
            while (!string.IsNullOrEmpty(line = await ReadLineAsync(stream)))
            {
                var colon = line.IndexOf(':');
                if (colon <= 0) continue;
                var key = line[..colon].Trim();
                var val = line[(colon + 1)..].Trim();
                headers[key] = val;
                if (key.Equals("Content-Length", StringComparison.OrdinalIgnoreCase)
                    && long.TryParse(val, out var cl)) contentLen = cl;
            }
            if (contentLen < 0 || contentLen > maxBody)
            {
                Respond(stream, 413, "too large");
                return;
            }
            var body = Array.Empty<byte>();
            if (contentLen > 0)
            {
                body = new byte[contentLen];
                var off = 0;
                while (off < contentLen)
                {
                    var n = await stream.ReadAsync(body.AsMemory(off, (int)contentLen - off));
                    if (n <= 0) break;
                    off += n;
                }
            }

            if (!Verify(qs, parts[0], path, body))
            {
                Respond(stream, 403, "bad signature");
                return;
            }

            switch (path)
            {
                case "/hello":
                    if (qs.GetValueOrDefault("full") == "1")
                    {
                        var hello = new
                        {
                            id = _deviceId,
                            n = _deviceName,
                            t = "pc",
                            p = HttpPort,
                            c = ConnectedPeerId ?? "",
                        };
                        await RespondBytesAsync(stream, 200, "application/json; charset=utf-8",
                            Encoding.UTF8.GetBytes(JsonSerializer.Serialize(hello)));
                    }
                    else Respond(stream, 200, $"{_deviceName}|pc");
                    break;
                case "/sync":
                    {
                        
                        if (!IsConnectedTo(qs.GetValueOrDefault("id") ?? ""))
                        { Respond(stream, 403, "not connected"); break; }
                        var merge = SyncMerge;
                        if (merge is null)
                        { Respond(stream, 503, "sync disabled"); break; }
                        SyncSnapshot? remote;
                        try
                        {
                            if (body.Length == 0) { Respond(stream, 400, "empty snapshot"); break; }
                            remote = JsonSerializer.Deserialize<SyncSnapshot>(
                                Encoding.UTF8.GetString(body), SyncRules.JsonOptions);
                        }
                        catch { Respond(stream, 400, "bad snapshot"); break; }
                        if (remote is null) { Respond(stream, 400, "bad snapshot"); break; }
                        var merged = merge(remote);
                        if (merged is null) { Respond(stream, 403, "sync disabled"); break; }
                        var json = JsonSerializer.Serialize(merged, SyncRules.JsonOptions);
                        await RespondBytesAsync(stream, 200, "application/json; charset=utf-8",
                            Encoding.UTF8.GetBytes(json));
                        break;
                    }
                case "/screens":
                    
                    if (!_remoteEnabled || !IsConnectedTo(qs.GetValueOrDefault("id") ?? ""))
                    { Respond(stream, 403, "remote disabled"); break; }
                    await RespondJsonAsync(stream, DxgiScreenCapture.EnumerateOutputs());
                    break;
                case "/files":
                    {
                        
                        if (!_transferEnabled || !IsConnectedTo(qs.GetValueOrDefault("id") ?? ""))
                        { Respond(stream, 403, "transfer disabled"); break; }
                        var files = ListFiles(qs.GetValueOrDefault("dir"));
                        if (files is null) Respond(stream, 500, "read failed");
                        else await RespondJsonAsync(stream, files);
                        break;
                    }
                case "/dl":
                    if (!_transferEnabled || !IsConnectedTo(qs.GetValueOrDefault("id") ?? ""))
                    { Respond(stream, 403, "transfer disabled"); break; }
                    await ServeDownloadAsync(stream, qs.GetValueOrDefault("path"), headers.GetValueOrDefault("Range"));
                    break;
                case "/ul":
                    if (!_transferEnabled || !IsConnectedTo(qs.GetValueOrDefault("id") ?? ""))
                    { Respond(stream, 403, "transfer disabled"); break; }
                    await ReceiveUploadAsync(stream, qs.GetValueOrDefault("name"), body,
                               long.TryParse(qs.GetValueOrDefault("off"), out var off) ? off : 0,
                               long.TryParse(qs.GetValueOrDefault("size"), out var total) ? total : 0,
                               qs.GetValueOrDefault("last") == "1");
                    break;
                case "/screen":
                    
                    if (!_remoteEnabled || !IsControlActiveFor(qs.GetValueOrDefault("id")))
                    { Respond(stream, 403, "control not allowed"); break; }
                    await ServeScreenAsync(stream, qs.GetValueOrDefault("q"));
                    break;
                case "/screen-stream":
                    
                    
                    
                    if (!_remoteEnabled || !IsControlActiveFor(qs.GetValueOrDefault("id")))
                    { Respond(stream, 403, "control not allowed"); break; }
                    await ServeScreenStreamAsync(stream, qs.GetValueOrDefault("id") ?? "",
                        qs.GetValueOrDefault("q"), qs.GetValueOrDefault("fps"));
                    break;
                case "/screen-h264":
                    if (!_remoteEnabled || !IsControlActiveFor(qs.GetValueOrDefault("id")))
                    { Respond(stream, 403, "control not allowed"); break; }
                    await ServeScreenH264Async(stream, qs.GetValueOrDefault("id") ?? "",
                        qs.GetValueOrDefault("q"), qs.GetValueOrDefault("fps"));
                    break;
                case "/audio-stream":
                    
                    if (!_remoteEnabled || !IsControlActiveFor(qs.GetValueOrDefault("id")))
                    { Respond(stream, 403, "control not allowed"); break; }
                    await ServeAudioStreamAsync(stream, qs.GetValueOrDefault("id") ?? "");
                    break;
                case "/input":
                    if (!_remoteEnabled || !IsControlActiveFor(qs.GetValueOrDefault("id")))
                    { Respond(stream, 403, "control not allowed"); break; }
                    await ReceiveInputAsync(stream, body);
                    break;
                case "/text-focus":
                    
                    if (!_remoteEnabled || !IsControlActiveFor(qs.GetValueOrDefault("id")))
                    { Respond(stream, 403, "control not allowed"); break; }
                    Respond(stream, 200, IsTextInputFocused() ? "1" : "0");
                    break;
                case "/clip":
                    {
                        
                        if (!_transferEnabled || !IsConnectedTo(qs.GetValueOrDefault("id") ?? ""))
                        { Respond(stream, 403, "not connected"); break; }
                        var text = Encoding.UTF8.GetString(body, 0, Math.Min(body.Length, 200_000));
                        try { TextReceived?.Invoke(text); } catch { }
                        Respond(stream, 200, "ok");
                        break;
                    }
                case "/enqueue":
                    {
                        
                        if (!_transferEnabled || !IsConnectedTo(qs.GetValueOrDefault("id") ?? ""))
                        { Respond(stream, 403, "not connected"); break; }
                        if (body.Length == 0 || body.Length > 16_384)
                        { Respond(stream, 400, "bad request"); break; }
                        string url = "", title = "";
                        try
                        {
                            using var doc = JsonDocument.Parse(body);
                            var root = doc.RootElement;
                            if (root.ValueKind != JsonValueKind.Object) { Respond(stream, 400, "bad request"); break; }
                            url = root.TryGetProperty("url", out var uv) && uv.ValueKind == JsonValueKind.String
                                ? uv.GetString()?.Trim() ?? "" : "";
                            title = root.TryGetProperty("title", out var tv) && tv.ValueKind == JsonValueKind.String
                                ? tv.GetString()?.Trim() ?? "" : "";
                        }
                        catch { Respond(stream, 400, "bad request"); break; }
                        if (url.Length < 8 || url.Length > 4096 ||
                            (!url.StartsWith("http://", StringComparison.OrdinalIgnoreCase) &&
                             !url.StartsWith("https://", StringComparison.OrdinalIgnoreCase)))
                        { Respond(stream, 400, "bad request"); break; }
                        if (title.Length > 300) title = title[..300];
                        try { EnqueueRequested?.Invoke(new LanEnqueueRequest(url, title)); } catch { }
                        Respond(stream, 200, "ok");
                        break;
                    }
                case "/pair":
                    {
                        
                        
                        var remote = client.Client.RemoteEndPoint as IPEndPoint;
                        var remoteIp = remote is { Address.AddressFamily: AddressFamily.InterNetwork }
                            ? remote.Address.ToString() : "";
                        var reportedIp = qs.GetValueOrDefault("ip") ?? "";
                        var ip = IsLanAddress(remoteIp) ? remoteIp : reportedIp;
                        if (!IsLanAddress(ip)) ip = remoteIp;
                        
                        if (!PairRateAllowed(remoteIp))
                        {
                            Respond(stream, 429, "too many requests");
                            break;
                        }
                        if (!_transferEnabled && !_remoteEnabled)
                        {
                            Respond(stream, 200, "no");
                            break;
                        }
                        var req = new LanPairRequest
                        {
                            Id = qs.GetValueOrDefault("id") ?? "",
                            Name = qs.GetValueOrDefault("dn") ?? "设备",
                            Kind = qs.GetValueOrDefault("t") ?? "android",
                            Ip = ip,
                            Port = int.TryParse(qs.GetValueOrDefault("p"), out var pp) && pp > 0 && pp < 65536
                                ? pp : HttpPort,
                        };
                        if (string.IsNullOrEmpty(req.Id) || !IsLanAddress(req.Ip))
                        {
                            Respond(stream, 400, "bad request");
                            break;
                        }

                        if (IsConnectedTo(req.Id)) { Respond(stream, 200, "ok"); break; }

                        
                        if (_pairRequests.TryGetValue(req.Id, out var pending)
                            && DateTime.Now - pending.Time > TimeSpan.FromSeconds(30))
                        {
                            _pairRequests.TryRemove(req.Id, out _);
                            pending = null;
                        }
                        if (_pairAnswers.TryGetValue(req.Id, out _)
                            && _pairAnswerTimes.TryGetValue(req.Id, out var answeredAt)
                            && DateTime.Now - answeredAt > TimeSpan.FromSeconds(60))
                        {
                            _pairAnswers.TryRemove(req.Id, out _);
                            _pairAnswerTimes.TryRemove(req.Id, out _);
                            _pairAnswerIps.TryRemove(req.Id, out _);
                        }

                        if (_pairRequests.ContainsKey(req.Id) || _pairAnswers.ContainsKey(req.Id))
                        {
                            
                            Respond(stream, 200, "wait");
                        }
                        else
                        {
                            _pairRequests[req.Id] = req;
                            _pairAnswers.TryRemove(req.Id, out _);
                            _pairAnswerTimes.TryRemove(req.Id, out _);
                            
                            _pairAnswerIps[req.Id] = remoteIp;
                            try { PairRequested?.Invoke(req); } catch { }
                            Respond(stream, 200, "ok");
                        }
                        break;
                    }
                case "/pair-result":
                    {
                        
                        var rid = qs.GetValueOrDefault("id") ?? "";
                        var remoteIp = (client.Client.RemoteEndPoint as IPEndPoint)?.Address.ToString() ?? "";

                        _pairAnswerIps.TryGetValue(rid, out var answerIp);
                        if (!string.IsNullOrEmpty(answerIp) && answerIp != remoteIp)
                        {
                            Respond(stream, 403, "wrong peer");
                            break;
                        }
                        var hasFreshAccept = _pairAnswers.TryGetValue(rid, out var acceptFlag) && acceptFlag
                            && _pairAnswerTimes.TryGetValue(rid, out var ansAt)
                            && (DateTime.Now - ansAt) <= TimeSpan.FromSeconds(60);
                        var connected = IsConnectedTo(rid);
                        var hasKey = _sessionKeys.TryGetValue(rid, out var sessionKey);
                        string answer;
                        if (connected && hasFreshAccept && hasKey && !string.IsNullOrEmpty(answerIp))
                            answer = "ok:" + sessionKey;
                        else if (connected)
                            answer = "ok";
                        else if (string.IsNullOrEmpty(answerIp))
                            answer = "wait";
                        else
                            answer = _pairAnswers.TryGetValue(rid, out var a2) ? (a2 ? "ok" : "no") : "wait";
                        Respond(stream, 200, answer);
                        if (answer != "wait" && !IsConnectedTo(rid))
                        {
                            _pairAnswers.TryRemove(rid, out _);
                            _pairAnswerTimes.TryRemove(rid, out _);
                            _pairAnswerIps.TryRemove(rid, out _);
                            _pairRequests.TryRemove(rid, out _);
                        }
                        break;
                    }
                case "/unpair":
                    {
                        
                        var rid = qs.GetValueOrDefault("id") ?? "";
                        if (!IsConnectedTo(rid))
                        { Respond(stream, 403, "not connected"); break; }
                        
                        ClearConnected(revoke: true);
                        Respond(stream, 200, "ok");
                        break;
                    }
                case "/control-request":
                    {
                        var cid = qs.GetValueOrDefault("cid") ?? "";
                        var rid = qs.GetValueOrDefault("id") ?? "";
                        if (string.IsNullOrEmpty(cid)) { Respond(stream, 403, "bad request"); break; }
                        if (!_remoteEnabled)
                        { Respond(stream, 200, "no"); break; }
                        if (!IsConnectedTo(rid))
                        {
                            
                            if (!_devices.TryGetValue(rid, out var known) || !_sessionKeys.ContainsKey(rid))
                            { Respond(stream, 403, "not connected"); break; }
                            SetConnected(known);
                        }
                        if (IsControlActiveFor(rid) && IsControlSessionLive())
                        {
                            
                            Respond(stream, 200, "ok");
                        }
                        else
                        {
                            
                            
                            if (IsControlActiveFor(rid)) ClearControlState();
                            
                            if (_activeControllerId is not null && !IsControlSessionLive())
                                ClearControlState();
                            if (_activeControllerId is not null || !_controlRequests.IsEmpty)
                            {
                                Respond(stream, 200, "busy");
                            }
                            else
                            {
                                var req = new LanControlRequest
                                {
                                    RequestId = cid,
                                    Id = rid,
                                    Name = qs.GetValueOrDefault("dn") ?? "设备",
                                    Kind = qs.GetValueOrDefault("t") ?? "android",
                                    Ip = qs.GetValueOrDefault("ip") ?? "",
                                    Port = int.TryParse(qs.GetValueOrDefault("p"), out var cp) ? cp : HttpPort,
                                };
                                if (_devices.TryGetValue(rid, out var known))
                                {
                                    if (req.Name == "设备") req.Name = known.Name;
                                    if (string.IsNullOrEmpty(req.Ip)) req.Ip = known.Ip;
                                }
                                _controlRequests[cid] = req;
                                _controlAnswers.TryRemove(cid, out _);
                                try { ControlRequested?.Invoke(req); } catch { }
                                
                                Respond(stream, 200, "wait");
                            }
                        }
                        break;
                    }
                case "/control-result":
                    {
                        var cid = qs.GetValueOrDefault("cid") ?? "";
                        var rid = qs.GetValueOrDefault("id") ?? "";
                        if (!IsConnectedTo(rid))
                        { Respond(stream, 403, "not connected"); break; }
                        if (!_remoteEnabled)
                        { Respond(stream, 200, "no"); break; }
                        string result;
                        if (_activeControlCid is not null && rid == _activeControllerId)
                        {
                            result = "ok";
                        }
                        else if (_controlAnswers.TryGetValue(cid, out var answer))
                        {
                            result = answer ? "wait" : "no";
                        }
                        else if (_controlRequests.TryGetValue(cid, out var pending))
                        {
                            if (DateTime.Now - pending.Time > TimeSpan.FromSeconds(60))
                            {
                                _controlRequests.TryRemove(cid, out _);
                                result = "no";
                            }
                            else result = "wait";
                        }
                        else result = "no";
                        Respond(stream, 200, result);
                        if (result != "wait")
                        {
                            _controlAnswers.TryRemove(cid, out _);
                            _controlRequests.TryRemove(cid, out _);
                        }
                        break;
                    }
                case "/control-stop":
                    {
                        var cid = qs.GetValueOrDefault("cid") ?? "";
                        var rid = qs.GetValueOrDefault("id") ?? "";
                        if (!IsConnectedTo(rid))
                        { Respond(stream, 403, "not connected"); break; }
                        _controlRequests.TryRemove(cid, out _);
                        _controlAnswers.TryRemove(cid, out _);
                        if (_activeControlCid is not null && rid == _activeControllerId)
                            ClearControlState();
                        Respond(stream, 200, "ok");
                        break;
                    }
                default: Respond(stream, 404, "not found"); break;
            }
        }
        catch { }
        finally { try { client.Close(); } catch { } }
    }

    private static async Task<string?> ReadLineAsync(NetworkStream stream)
    {
        var sb = new StringBuilder();
        var one = new byte[1];
        while (true)
        {
            var n = await stream.ReadAsync(one.AsMemory(0, 1));
            if (n <= 0) return sb.Length > 0 ? sb.ToString() : null;
            if (one[0] == (byte)'\n') break;
            if (one[0] != (byte)'\r') sb.Append((char)one[0]);
            if (sb.Length > 16384) break;
        }
        return sb.ToString();
    }

    private static Dictionary<string, string> ParseQuery(string query)
    {
        var result = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        foreach (var pair in query.Split('&'))
        {
            if (string.IsNullOrEmpty(pair)) continue;
            var eq = pair.IndexOf('=');
            var key = eq >= 0 ? pair[..eq] : pair;
            var val = eq >= 0 ? pair[(eq + 1)..] : "";
            try { result[key] = Uri.UnescapeDataString(val); } catch { result[key] = val; }
        }
        return result;
    }

    
    private List<LanFileEntry>? ListFiles(string? dirB64)
    {
        var result = new List<LanFileEntry>();
        try
        {
            var dir = DecodePath(dirB64);
            var full = Path.GetFullPath(string.IsNullOrEmpty(dir) ? _shareRoot : Path.Combine(_shareRoot, dir));
            if (!IsUnderRoot(full)) return null;
            foreach (var f in Directory.EnumerateDirectories(full))
                result.Add(new LanFileEntry
                {
                    Name = Path.GetFileName(f), IsDir = true, Path = EncodePath(Path.GetRelativePath(_shareRoot, f))
                });
            foreach (var f in Directory.EnumerateFiles(full))
            {
                var info = new FileInfo(f);
                result.Add(new LanFileEntry
                {
                    Name = info.Name, IsDir = false, Size = info.Length,
                    Path = EncodePath(Path.GetRelativePath(_shareRoot, f))
                });
            }
        }
        catch { return null; }
        return result.OrderBy(x => !x.IsDir).ThenBy(x => x.Name).ToList();
    }

    private async Task ServeDownloadAsync(NetworkStream stream, string? pathB64, string? range)
    {
        try
        {
            var rel = DecodePath(pathB64) ?? "";
            var full = Path.GetFullPath(Path.Combine(_shareRoot, rel));
            if (!IsUnderRoot(full) || !File.Exists(full)) { Respond(stream, 404, "missing"); return; }
            using var file = new FileStream(full, FileMode.Open, FileAccess.Read, FileShare.Read, 81920, useAsync: true);

            var start = 0L;
            if (!string.IsNullOrEmpty(range) && range.StartsWith("bytes=", StringComparison.OrdinalIgnoreCase))
            {
                var part = range[6..].Split('-')[0];
                if (long.TryParse(part, out var parsed) && parsed >= 0 && parsed < file.Length) start = parsed;
            }
            if (start > 0) file.Position = start;
            var length = file.Length - start;

            var code = start > 0 ? 206 : 200;
            var reason = code == 200 ? "OK" : "Partial Content";
            var head = new StringBuilder($"HTTP/1.1 {code} {reason}\r\nContent-Type: application/octet-stream\r\n");
            head.Append($"Content-Length: {length}\r\n");
            if (start > 0) head.Append($"Content-Range: bytes {start}-{file.Length - 1}/{file.Length}\r\n");
            head.Append("Accept-Ranges: bytes\r\nConnection: close\r\n\r\n");
            await stream.WriteAsync(Encoding.ASCII.GetBytes(head.ToString()).AsMemory());
            await stream.FlushAsync();
            await file.CopyToAsync(stream);
        }
        catch { }
    }

    private static async Task WriteResponseHeadAsync(NetworkStream stream, int code, string type, long length)
    {
        try
        {
            var reason = code == 200 ? "OK" : "Error";
            var head = Encoding.ASCII.GetBytes(
                $"HTTP/1.1 {code} {reason}\r\nContent-Type: {type}\r\nContent-Length: {length}\r\nConnection: close\r\n\r\n");
            await stream.WriteAsync(head.AsMemory());
            await stream.FlushAsync();
        }
        catch { }
    }

    private async Task ReceiveUploadAsync(NetworkStream stream, string? nameB64, byte[] body, long offset,
        long total, bool last)
    {
        var name = DecodePath(nameB64);
        if (string.IsNullOrWhiteSpace(name)) { Respond(stream, 400, "no name"); return; }
        name = Path.GetFileName(name);
        try
        {
            if (offset < 0) { Respond(stream, 500, "invalid offset"); return; }
            var full = Path.Combine(_shareRoot, name);
            if (offset > 0 && (!File.Exists(full) || new FileInfo(full).Length != offset))
            {
                Respond(stream, 500, "offset mismatch");
                return;
            }
            var mode = offset > 0 ? FileMode.Append : FileMode.Create;
            await using var fs = new FileStream(full, mode, FileAccess.Write, FileShare.None, 81920, true);
            await fs.WriteAsync(body.AsMemory());
            await fs.FlushAsync();
            var received = fs.Length;
            if (received != offset + body.Length)
            {
                Respond(stream, 500, "size mismatch");
                return;
            }
            Respond(stream, 200, "ok");
            try { FileIncoming?.Invoke(name, received, total); } catch { }
            
            if (last || (!last && offset == 0 && body.Length < 4 * 1024 * 1024))
                try { FileReceived?.Invoke(name, total > 0 ? total : received); } catch { }
        }
        catch (Exception ex) { Respond(stream, 500, ex.Message); }
    }

    private async Task ServeScreenAsync(NetworkStream stream, string? quality)
    {
        try
        {
            ApplyScreenQuality(quality);
            EnsureScreenCapture();
            var profile = ScreenProfile(Volatile.Read(ref _screenQuality));
            TryGetScreenFrame(out var frame, out var stamp);
            var age = Stopwatch.GetTimestamp() - stamp;
            
            if (frame is null || age > Stopwatch.Frequency * 2)
                frame = CaptureScreenJpeg(profile.MaxWidth, profile.JpegQuality);
            if (frame is null) { Respond(stream, 503, "no screen"); return; }
            await RespondBytesAsync(stream, 200, "image/jpeg", frame);
        }
        catch { }
    }

    
    
    
    private static (int MaxWidth, long JpegQuality) ScreenProfile(string? quality) => quality switch
    {
        "480p" or "low" => (854, 72),
        "720p" or "medium" => (1280, 78),
        "1080p" or "high" => (1920, 82),
        "2k" => (2560, 85),
        _ => (1280, 78),
    };

    private static string NormalizeQuality(string? quality) => quality switch
    {
        "480p" or "low" => "480p",
        "720p" or "medium" => "720p",
        "1080p" or "high" => "1080p",
        "2k" => "2k",
        _ => "720p",
    };

    private void ApplyScreenQuality(string? quality)
    {
        
        string normalized = NormalizeQuality(quality);
        if (string.Equals(Volatile.Read(ref _screenQuality), normalized, StringComparison.Ordinal)) return;
        Volatile.Write(ref _screenQuality, normalized);
        
        lock (_screenPublishLock)
        {
            _screenFrame = null;
            _screenFrameSeq = 0;
            Volatile.Write(ref _screenFrameStamp, 0);
        }
    }

    private void ApplyScreenFps(int? fps)
    {
        int normalized = fps switch
        {
            >= 120 => 120,
            >= 90 => 90,
            >= 60 => 60,
            _ => 30,
        };
        Volatile.Write(ref _screenFps, normalized);
    }

    
    private void ApplyScreenMonitor(int index)
    {
        index = Math.Clamp(index, 0, 15);
        if (Volatile.Read(ref _screenMonitorIndex) == index) return;
        Volatile.Write(ref _screenMonitorIndex, index);
        _screenCaptureRestart = true;
        lock (_screenCaptureLock)
        {
            try { _screenCaptureCts?.Cancel(); } catch { }
        }
    }

    
    
    
    
    private void EnsureScreenCapture()
    {
        lock (_screenCaptureLock)
        {
            
            
            
            if (Volatile.Read(ref _screenH264Clients) > 0) return;
            if (_screenCaptureCts is not null) return;
            var cts = new CancellationTokenSource();
            _screenCaptureCts = cts;
            _ = Task.Run(() => ScreenCaptureLoopAsync(cts));
        }
    }

    
    public LanScreenStats GetScreenStats()
    {
        RefreshScreenStats();
        lock (_statsLock)
        {
            return new LanScreenStats(
                _captureFps,
                _encodeFps,
                _sendFps,
                _bytesPerSecond,
                _dxgiCaptureActive,
                Volatile.Read(ref _screenStreamClients) + Volatile.Read(ref _screenH264Clients),
                Volatile.Read(ref _screenFps));
        }
    }

    
    private void RefreshScreenStats()
    {
        var now = Stopwatch.GetTimestamp();
        lock (_statsLock)
        {
            var elapsed = (now - _statWindowStart) / (double)Stopwatch.Frequency;
            if (elapsed < 1.0) return;
            _captureFps = Interlocked.Exchange(ref _statCapture, 0) / elapsed;
            _encodeFps = Interlocked.Exchange(ref _statEncode, 0) / elapsed;
            _sendFps = Interlocked.Exchange(ref _statSend, 0) / elapsed;
            _bytesPerSecond = (int)(Interlocked.Exchange(ref _statBytes, 0) / elapsed);
            _statWindowStart = now;
        }
    }

#pragma warning disable CA1416 
    private async Task ScreenCaptureLoopAsync(CancellationTokenSource cts)
    {
        var ct = cts.Token;
        DxgiScreenCapture? dxgi = null;
        var lastDxgiAttempt = 0L;
        try
        {
            while (!ct.IsCancellationRequested && _activeControlCid is not null
                   && Volatile.Read(ref _screenH264Clients) == 0)
            {
                var loopStarted = Stopwatch.GetTimestamp();
                var profile = ScreenProfile(Volatile.Read(ref _screenQuality));
                
                var targetFps = Volatile.Read(ref _screenStreamClients) > 0
                    ? Volatile.Read(ref _screenFps)
                    : PollCaptureFps;

                
                if (dxgi is null && Stopwatch.GetTimestamp() - lastDxgiAttempt > Stopwatch.Frequency * 30)
                {
                    lastDxgiAttempt = Stopwatch.GetTimestamp();
                    dxgi = DxgiScreenCapture.TryCreate(Volatile.Read(ref _screenMonitorIndex));
                }

                if (dxgi is not null && dxgi.IsAvailable)
                {
                    
                    
                    ResetScreenFrameSequence();
                    _dxgiCaptureActive = true;
                    try
                    {
                        using var pipeline = new ScreenFramePipeline(
                            dxgi, CurrentScreenStreamProfile, PublishScreenFrame,
                            onCaptured: () => Interlocked.Increment(ref _statCapture),
                            onEncoded: () => Interlocked.Increment(ref _statEncode));
                        await pipeline.RunAsync(ct).ConfigureAwait(false);
                    }
                    catch (OperationCanceledException) { break; }
                    catch { }
                    finally { _dxgiCaptureActive = false; }

                    if (ct.IsCancellationRequested || _activeControlCid is null) break;
                    
                    dxgi.Dispose();
                    dxgi = null;
                    lastDxgiAttempt = Stopwatch.GetTimestamp();
                    continue;
                }

                
                var frame = CaptureScreenJpeg(profile.MaxWidth, profile.JpegQuality);
                if (frame is not null)
                {
                    Interlocked.Increment(ref _statCapture);
                    Interlocked.Increment(ref _statEncode);
                    PublishScreenFrame(frame);
                }
                int intervalMs = Math.Max(1, 1000 / Math.Max(1, targetFps));
                int elapsedMs = (int)((Stopwatch.GetTimestamp() - loopStarted) * 1000 / Stopwatch.Frequency);
                try { await Task.Delay(Math.Max(1, intervalMs - elapsedMs), ct); }
                catch (OperationCanceledException) { break; }
            }
        }
        finally
        {
            dxgi?.Dispose();
            bool restart;
            lock (_screenCaptureLock)
            {
                restart = _activeControlCid is not null &&
                          Volatile.Read(ref _screenH264Clients) == 0 &&
                          (ReferenceEquals(_screenCaptureCts, cts) || _screenCaptureRestart);
                _screenCaptureRestart = false;
                if (ReferenceEquals(_screenCaptureCts, cts)) _screenCaptureCts = null;
            }
            cts.Dispose();
            
            
            if (restart) EnsureScreenCapture();
        }
    }
#pragma warning restore CA1416

    
#pragma warning disable CA1416 
    private byte[]? CaptureScreenJpeg(int maxWidth, long jpegQuality)
    {
        try
        {
            var w = GetSystemMetrics(0);
            var h = GetSystemMetrics(1);
            if (w <= 0 || h <= 0) return null;
            var scale = Math.Min(1.0, (double)maxWidth / w);
            var outW = Math.Max(2, (int)Math.Round(w * scale));
            var outH = Math.Max(2, (int)Math.Round(h * scale));

            if (_gdiScaled is null || _gdiScaledWidth != outW || _gdiScaledHeight != outH)
            {
                _gdiScaledGraphics?.Dispose();
                _gdiScaled?.Dispose();
                _gdiScaled = new Bitmap(outW, outH);
                _gdiScaledGraphics = Graphics.FromImage(_gdiScaled);
                _gdiScaledWidth = outW;
                _gdiScaledHeight = outH;
            }

            
            
            
            var srcDc = GetDC(IntPtr.Zero);
            if (srcDc == IntPtr.Zero) return null;
            try
            {
                var destDc = _gdiScaledGraphics!.GetHdc();
                try
                {
                    SetStretchBltMode(destDc, HALFTONE);
                    SetBrushOrgEx(destDc, 0, 0, IntPtr.Zero);
                    if (!StretchBlt(destDc, 0, 0, outW, outH, srcDc, 0, 0, w, h, SRCCOPY))
                        return null;
                }
                finally
                {
                    _gdiScaledGraphics.ReleaseHdc(destDc);
                }
            }
            finally
            {
                ReleaseDC(IntPtr.Zero, srcDc);
            }

            _gdiJpegCodec ??= ImageCodecInfo.GetImageEncoders()
                .First(c => c.MimeType == "image/jpeg");
            var quality = Math.Clamp(jpegQuality, 30, 95);
            if (_gdiJpegParams is null || _gdiJpegQuality != quality)
            {
                _gdiJpegParams?.Dispose();
                _gdiJpegParams = new EncoderParameters(1);
                _gdiJpegParams.Param[0] = new EncoderParameter(
                    System.Drawing.Imaging.Encoder.Quality, quality);
                _gdiJpegQuality = quality;
            }
            _gdiJpegBuffer ??= new MemoryStream(128 * 1024);
            _gdiJpegBuffer.SetLength(0);
            _gdiScaled!.Save(_gdiJpegBuffer, _gdiJpegCodec, _gdiJpegParams);
            return _gdiJpegBuffer.ToArray();
        }
        catch { return null; }
    }
#pragma warning restore CA1416

    
    
    
    
    
    private async Task ServeAudioStreamAsync(NetworkStream stream, string controllerId)
    {
        using var capture = new AudioOpusCapture();
        if (!capture.Start())
        {
            Respond(stream, 503, "audio unavailable: " + (capture.Error ?? "no loopback device"));
            return;
        }
        try
        {
            var head = Encoding.ASCII.GetBytes(
                "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n" +
                "X-VSP-Audio-Codec: opus\r\nX-VSP-Audio-Rate: 48000\r\n" +
                "X-VSP-Audio-Channels: 2\r\nX-VSP-Audio-Frame: 960\r\n" +
                "Cache-Control: no-store\r\nConnection: close\r\n\r\n");
            await stream.WriteAsync(head.AsMemory());
            await stream.FlushAsync();

            var packet = new byte[2048];
            while (IsControlActiveFor(controllerId))
            {
                var frame = capture.ReadFrame(200, CancellationToken.None);
                if (frame is null)
                {
                    if (!capture.IsRunning) break;
                    continue;
                }
                var needed = 4 + frame.Length;
                if (packet.Length < needed) packet = new byte[needed + 512];
                BinaryPrimitives.WriteInt32BigEndian(packet, frame.Length);
                Buffer.BlockCopy(frame, 0, packet, 4, frame.Length);
                await stream.WriteAsync(packet.AsMemory(0, needed));
                await stream.FlushAsync();
            }
        }
        catch { }
    }

    private async Task ServeScreenStreamAsync(NetworkStream stream, string controllerId,
        string? quality, string? fps)
    {
        Interlocked.Increment(ref _screenStreamClients);
        Interlocked.Exchange(ref _lastScreenStreamTicks, DateTime.UtcNow.Ticks);
        try
        {
            ApplyScreenQuality(quality);
            ApplyScreenFps(int.TryParse(fps, out var requestedFps) ? requestedFps : null);
            EnsureScreenCapture();
            var head = Encoding.ASCII.GetBytes(
                "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n" +
                "Cache-Control: no-store\r\nConnection: close\r\n\r\n");
            await stream.WriteAsync(head.AsMemory());
            await stream.FlushAsync();

            
            
            var packet = new byte[256 * 1024];
            long lastStamp = 0;
            var lastSendAt = 0L;
            while (IsControlActiveFor(controllerId))
            {
                TryGetScreenFrame(out var frame, out var stamp);
                var now = Stopwatch.GetTimestamp();
                if (frame is not null && (stamp != lastStamp || now - lastSendAt > Stopwatch.Frequency))
                {
                    
                    if (controllerId == ConnectedPeerId)
                        Interlocked.Exchange(ref _peerClaimsMeAt, DateTime.UtcNow.Ticks);
                    var needed = 4 + frame.Length;
                    if (packet.Length < needed) packet = new byte[needed + 64 * 1024];
                    BinaryPrimitives.WriteInt32BigEndian(packet, frame.Length);
                    Buffer.BlockCopy(frame, 0, packet, 4, frame.Length);
                    await stream.WriteAsync(packet.AsMemory(0, needed));
                    Interlocked.Increment(ref _statSend);
                    Interlocked.Add(ref _statBytes, needed);
                    Interlocked.Exchange(ref _lastScreenStreamTicks, DateTime.UtcNow.Ticks);
                    lastStamp = stamp;
                    lastSendAt = now;
                }
                else
                {
                    
                    await WaitForNextScreenFrameAsync(lastStamp);
                }
            }
        }
        catch { }
        finally
        {
            Interlocked.Decrement(ref _screenStreamClients);
        }
    }

    
    
    
    
#pragma warning disable CA1416 
    private async Task ServeScreenH264Async(NetworkStream stream, string controllerId,
        string? quality, string? fps)
    {
        Interlocked.Increment(ref _screenH264Clients);
        Interlocked.Exchange(ref _lastScreenStreamTicks, DateTime.UtcNow.Ticks);
        var gateHeld = false;
        H264MfEncoder? encoder = null;
        try
        {
            ApplyScreenQuality(quality);
            ApplyScreenFps(int.TryParse(fps, out var requestedFps) ? requestedFps : null);

            
            if (!await _screenH264Gate.WaitAsync(TimeSpan.FromSeconds(5)).ConfigureAwait(false))
            {
                Respond(stream, 503, "h264 busy");
                return;
            }
            gateHeld = true;

            
            
            
            lock (_screenCaptureLock)
            {
                try { _screenCaptureCts?.Cancel(); } catch { }
            }
            for (var i = 0; i < 150; i++)
            {
                bool running;
                lock (_screenCaptureLock) running = _screenCaptureCts is not null;
                if (!running) break;
                await Task.Delay(10).ConfigureAwait(false);
            }

            
            ApplyScreenQuality(quality);
            ApplyScreenFps(int.TryParse(fps, out var requestedFps2) ? requestedFps2 : null);
            var monitor = Volatile.Read(ref _screenMonitorIndex);
            var fixedQuality = Volatile.Read(ref _screenQuality);
            var targetFps = Volatile.Read(ref _screenFps);

            using var capture = new ScreenH264Capture();
            if (!capture.Prepare(monitor) || capture.SourceWidth <= 0 || capture.SourceHeight <= 0)
            {
                Respond(stream, 503, "no screen");
                return;
            }
            var sourceW = capture.SourceWidth;
            var sourceH = capture.SourceHeight;
            var (width, height) = H264OutputSize(sourceW, sourceH, fixedQuality, targetFps);
            try
            {
                encoder = new H264MfEncoder(width, height, targetFps, H264BitrateFor(width, height, targetFps));
            }
            catch
            {
                Respond(stream, 503, "h264 unavailable");
                return;
            }

            var w = encoder.Width;
            var h = encoder.Height;
            var head = Encoding.ASCII.GetBytes(
                "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n" +
                $"X-VSP-Codec: h264\r\nX-VSP-Width: {w}\r\nX-VSP-Height: {h}\r\n" +
                "Cache-Control: no-store\r\nConnection: close\r\n\r\n");
            await stream.WriteAsync(head.AsMemory()).ConfigureAwait(false);
            await stream.FlushAsync().ConfigureAwait(false);

            var packet = new byte[Math.Max(128 * 1024, w * h / 2 + 64 * 1024)];
            var au = new byte[Math.Max(64 * 1024, w * h / 2 + 16 * 1024)];
            var configSent = false;
            if (encoder.Config is { Length: > 0 } initialCfg && initialCfg.Length + 5 <= packet.Length)
            {
                await WriteH264PacketAsync(stream, packet, 2, initialCfg, initialCfg.Length).ConfigureAwait(false);
                configSent = true;
            }

            var hasFrame = false;
            var lastSendAt = 0L;
            var intervalMs = Math.Max(1, 1000 / Math.Max(1, targetFps));
            _dxgiCaptureActive = capture.UsesDxgi;
            while (IsControlActiveFor(controllerId) && _activeControlCid is not null)
            {
                if (Volatile.Read(ref _screenMonitorIndex) != monitor) break;
                if (!string.Equals(Volatile.Read(ref _screenQuality), fixedQuality, StringComparison.Ordinal)) break;
                if (Volatile.Read(ref _screenFps) != targetFps) break;

                var captured = false;
                try { captured = capture.TryCapture(w, h, targetFps); }
                catch { captured = false; }
                if (capture.SourceWidth != sourceW || capture.SourceHeight != sourceH) break;

                if (captured)
                {
                    hasFrame = true;
                    Interlocked.Increment(ref _statCapture);
                }
                var now = Stopwatch.GetTimestamp();
                var keepAlive = hasFrame && now - lastSendAt >= Stopwatch.Frequency;
                if (!hasFrame || (!captured && !keepAlive))
                {
                    if (!capture.UsesDxgi)
                    {
                        
                        try { await Task.Delay(intervalMs).ConfigureAwait(false); }
                        catch { break; }
                    }
                    continue;
                }

                var auLength = 0;
                var auKey = false;
                var encoded = false;
                try
                {
                    encoded = encoder.Encode(capture.Nv12, (data, length, keyframe) =>
                    {
                        if (length <= 0) return;
                        if (au.Length < length)
                        {
                            var grown = new byte[length + 16 * 1024];
                            au = grown;
                        }
                        Buffer.BlockCopy(data, 0, au, 0, length);
                        auLength = length;
                        auKey = keyframe;
                    });
                }
                catch { break; }
                if (!encoded) break;

                if (auLength > 0)
                {
                    Interlocked.Increment(ref _statEncode);
                    var cfg = encoder.Config;
                    if (!configSent && cfg is { Length: > 0 })
                    {
                        await WriteH264PacketAsync(stream, packet, 2, cfg, cfg.Length).ConfigureAwait(false);
                        configSent = true;
                    }
                    var needed = 5 + auLength;
                    if (packet.Length < needed) packet = new byte[needed + 64 * 1024];
                    BinaryPrimitives.WriteInt32BigEndian(packet, auLength);
                    packet[4] = (byte)(auKey ? 1 : 0);
                    Buffer.BlockCopy(au, 0, packet, 5, auLength);
                    await stream.WriteAsync(packet.AsMemory(0, needed)).ConfigureAwait(false);
                    await stream.FlushAsync().ConfigureAwait(false);
                    if (controllerId == ConnectedPeerId)
                        Interlocked.Exchange(ref _peerClaimsMeAt, DateTime.UtcNow.Ticks);
                    Interlocked.Increment(ref _statSend);
                    Interlocked.Add(ref _statBytes, needed);
                    Interlocked.Exchange(ref _lastScreenStreamTicks, DateTime.UtcNow.Ticks);
                    lastSendAt = Stopwatch.GetTimestamp();
                }

                if (!captured)
                {
                    
                    try { await Task.Delay(Math.Min(15, intervalMs)).ConfigureAwait(false); }
                    catch { break; }
                }
            }
        }
        catch { }
        finally
        {
            try { encoder?.Dispose(); } catch { }
            Interlocked.Decrement(ref _screenH264Clients);
            if (gateHeld)
            {
                try { _screenH264Gate.Release(); } catch { }
            }
            if (Volatile.Read(ref _screenH264Clients) == 0)
            {
                _dxgiCaptureActive = false;
                if (_activeControlCid is not null)
                {
                    lock (_screenCaptureLock)
                    {
                        if (Volatile.Read(ref _screenH264Clients) == 0 && _screenCaptureCts is null)
                            _screenCaptureRestart = false;
                    }
                    
                    
                    EnsureScreenCapture();
                }
            }
        }
    }

    private static async Task WriteH264PacketAsync(NetworkStream stream, byte[] packet,
        int flags, byte[] data, int length)
    {
        var needed = 5 + length;
        if (needed > packet.Length)
            throw new InvalidOperationException("h264 packet buffer too small");
        BinaryPrimitives.WriteInt32BigEndian(packet, length);
        packet[4] = (byte)flags;
        Buffer.BlockCopy(data, 0, packet, 5, length);
        await stream.WriteAsync(packet.AsMemory(0, needed)).ConfigureAwait(false);
        await stream.FlushAsync().ConfigureAwait(false);
    }

    private static (int Width, int Height) H264OutputSize(int sourceWidth, int sourceHeight,
        string? quality, int fps)
    {
        var side = quality switch
        {
            "480p" or "low" => 854,
            "1080p" or "high" => 1920,
            "2k" => 2560,
            _ => 1280,
        };
        if (fps >= 90) side = Math.Min(side, 1280);
        var sw = Math.Max(2, sourceWidth);
        var sh = Math.Max(2, sourceHeight);
        var scale = Math.Min(1f, side / (float)Math.Max(sw, sh));
        var w = Math.Max(16, ((int)Math.Round(sw * scale)) & ~1);
        var h = Math.Max(16, ((int)Math.Round(sh * scale)) & ~1);
        return (w, h);
    }

    private static int H264BitrateFor(int width, int height, int fps)
    {
        var px = (long)width * height;
        var rate = px * Math.Max(30, fps) * 3 / 50;
        return (int)Math.Max(1_500_000, Math.Min(16_000_000, rate));
    }
#pragma warning restore CA1416

    
    
    
    
    private bool TryGetScreenFrame(out byte[]? frame, out long stamp)
    {
        for (var i = 0; i < 4; i++)
        {
            var before = Volatile.Read(ref _screenFrameStamp);
            var current = _screenFrame;
            if (before == Volatile.Read(ref _screenFrameStamp))
            {
                frame = current;
                stamp = before;
                return current is not null;
            }
        }
        frame = _screenFrame;
        stamp = Volatile.Read(ref _screenFrameStamp);
        return frame is not null;
    }

    
    private ScreenStreamProfile CurrentScreenStreamProfile()
    {
        var profile = ScreenProfile(Volatile.Read(ref _screenQuality));
        var targetFps = Volatile.Read(ref _screenStreamClients) > 0
            ? Volatile.Read(ref _screenFps)
            : PollCaptureFps;
        
        
        var maxWidth = targetFps >= 90 ? Math.Min(profile.MaxWidth, 1280) : profile.MaxWidth;
        long quality = targetFps switch
        {
            >= 120 => Math.Min(profile.JpegQuality, 64),
            >= 90 => Math.Min(profile.JpegQuality, 68),
            _ => profile.JpegQuality,
        };
        return new ScreenStreamProfile(maxWidth, quality, targetFps);
    }

    
    private void ResetScreenFrameSequence()
    {
        lock (_screenPublishLock)
        {
            _screenFrameSeq = 0;
            _screenFrame = null;
            Volatile.Write(ref _screenFrameStamp, 0);
        }
    }

    
    private void PublishScreenFrame(byte[] frame)
    {
        long sequence;
        lock (_screenPublishLock)
        {
            sequence = ++_screenFrameSeq;
            _screenFrame = frame;
            Volatile.Write(ref _screenFrameStamp, Stopwatch.GetTimestamp());
        }
        SignalScreenFrame();
    }

    
    private void PublishScreenFrame(byte[] frame, long sequence)
    {
        lock (_screenPublishLock)
        {
            if (sequence <= _screenFrameSeq) return;
            _screenFrameSeq = sequence;
            _screenFrame = frame;
            Volatile.Write(ref _screenFrameStamp, Stopwatch.GetTimestamp());
        }
        SignalScreenFrame();
    }

    private void SignalScreenFrame()
    {
        TaskCompletionSource signal;
        lock (_frameSignalLock)
        {
            signal = _frameSignal;
            _frameSignal = CreateFrameSignal();
        }
        signal.TrySetResult();
    }

    
    private async Task WaitForNextScreenFrameAsync(long lastStamp)
    {
        Task wait;
        lock (_frameSignalLock)
        {
            if (TryGetScreenFrame(out _, out var current) && current != lastStamp) return;
            wait = _frameSignal.Task;
        }
        
        if (TryGetScreenFrame(out _, out var again) && again != lastStamp) return;
        try { await wait.WaitAsync(TimeSpan.FromMilliseconds(250)); }
        catch (TimeoutException) { }
    }

    private async Task ReceiveInputAsync(NetworkStream stream, byte[] body)
    {
        try
        {
            using var doc = JsonDocument.Parse(body);
            var root = doc.RootElement;
            var action = root.GetProperty("a").GetString() ?? "";
            var sw = GetSystemMetrics(0);
            var sh = GetSystemMetrics(1);
            switch (action)
            {
                case "move":
                {
                    
                    var x = (int)(root.GetProperty("x").GetDouble() * sw);
                    var y = (int)(root.GetProperty("y").GetDouble() * sh);
                    SetCursorPos(x, y);
                    break;
                }
                case "down":
                {
                    var x = (int)(root.GetProperty("x").GetDouble() * sw);
                    var y = (int)(root.GetProperty("y").GetDouble() * sh);
                    SetCursorPos(x, y);
                    mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, UIntPtr.Zero);
                    break;
                }
                case "up":
                {
                    mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, UIntPtr.Zero);
                    break;
                }
                case "wheel":
                {
                    var delta = (int)root.GetProperty("d").GetDouble();
                    mouse_event(MOUSEEVENTF_WHEEL, 0, 0, (uint)delta, UIntPtr.Zero);
                    break;
                }
                case "right":
                {
                    var x = (int)(root.GetProperty("x").GetDouble() * sw);
                    var y = (int)(root.GetProperty("y").GetDouble() * sh);
                    SetCursorPos(x, y);
                    mouse_event(MOUSEEVENTF_RIGHTDOWN, 0, 0, 0, UIntPtr.Zero);
                    mouse_event(MOUSEEVENTF_RIGHTUP, 0, 0, 0, UIntPtr.Zero);
                    break;
                }
                case "tap":
                {
                    var x = (int)(root.GetProperty("x").GetDouble() * sw);
                    var y = (int)(root.GetProperty("y").GetDouble() * sh);
                    SetCursorPos(x, y);
                    mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, UIntPtr.Zero);
                    mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, UIntPtr.Zero);
                    break;
                }
                case "swipe":
                {
                    var x1 = (int)(root.GetProperty("x1").GetDouble() * sw);
                    var y1 = (int)(root.GetProperty("y1").GetDouble() * sh);
                    var x2 = (int)(root.GetProperty("x2").GetDouble() * sw);
                    var y2 = (int)(root.GetProperty("y2").GetDouble() * sh);
                    SetCursorPos(x1, y1);
                    mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, UIntPtr.Zero);
                    for (var i = 1; i <= 8; i++)
                    {
                        SetCursorPos(x1 + (x2 - x1) * i / 8, y1 + (y2 - y1) * i / 8);
                        await Task.Delay(12);
                    }
                    mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, UIntPtr.Zero);
                    break;
                }
                case "key":
                {
                    var key = root.GetProperty("k").GetString() ?? "";
                    var mods = new List<byte>();
                    if (root.TryGetProperty("m", out var modsEl) && modsEl.ValueKind == JsonValueKind.Array)
                    {
                        foreach (var mod in modsEl.EnumerateArray())
                        {
                            switch ((mod.GetString() ?? "").ToLowerInvariant())
                            {
                                case "ctrl": case "control": mods.Add(VK_CONTROL); break;
                                case "alt": mods.Add(VK_MENU); break;
                                case "shift": mods.Add(VK_SHIFT); break;
                                case "win": case "meta": mods.Add(VK_LWIN); break;
                            }
                        }
                    }
                    var comboVk = VirtualKeyFor(key);
                    if (comboVk != 0)
                    {
                        
                        foreach (var mod in mods) keybd_event(mod, 0, 0, UIntPtr.Zero);
                        keybd_event(comboVk, 0, 0, UIntPtr.Zero);
                        keybd_event(comboVk, 0, KEYEVENTF_KEYUP, UIntPtr.Zero);
                        for (var i = mods.Count - 1; i >= 0; i--) keybd_event(mods[i], 0, KEYEVENTF_KEYUP, UIntPtr.Zero);
                        break;
                    }
                    switch (key)
                    {
                        case "back": keybd_event(VK_ESCAPE, 0, 0, UIntPtr.Zero); keybd_event(VK_ESCAPE, 0, KEYEVENTF_KEYUP, UIntPtr.Zero); break;
                        case "home": keybd_event(VK_LWIN, 0, 0, UIntPtr.Zero); keybd_event(VK_LWIN, 0, KEYEVENTF_KEYUP, UIntPtr.Zero); break;
                        case "recent":
                            keybd_event(VK_MENU, 0, 0, UIntPtr.Zero); keybd_event(VK_TAB, 0, 0, UIntPtr.Zero);
                            keybd_event(VK_TAB, 0, KEYEVENTF_KEYUP, UIntPtr.Zero); keybd_event(VK_MENU, 0, KEYEVENTF_KEYUP, UIntPtr.Zero);
                            break;
                        case "enter": keybd_event(VK_RETURN, 0, 0, UIntPtr.Zero); keybd_event(VK_RETURN, 0, KEYEVENTF_KEYUP, UIntPtr.Zero); break;
                        case "backspace": keybd_event(VK_BACK, 0, 0, UIntPtr.Zero); keybd_event(VK_BACK, 0, KEYEVENTF_KEYUP, UIntPtr.Zero); break;
                        case "tab": keybd_event(VK_TAB, 0, 0, UIntPtr.Zero); keybd_event(VK_TAB, 0, KEYEVENTF_KEYUP, UIntPtr.Zero); break;
                    }
                    break;
                }
                case "text":
                {
                    
                    SendUnicodeText(root.GetProperty("t").GetString() ?? "");
                    break;
                }
                case "monitor":
                {
                    if (root.TryGetProperty("i", out var monitorEl) && monitorEl.TryGetInt32(out var monitorIndex))
                        ApplyScreenMonitor(monitorIndex);
                    break;
                }
            }
            Respond(stream, 200, "ok");
        }
        catch (Exception ex) { Respond(stream, 500, ex.Message); }
    }

    

    public async Task<string?> HelloAsync(LanDevice dev)
    {
        try { return await _client.GetStringAsync(SignedUrl(dev, "/hello")); }
        catch { return null; }
    }

    
    public async Task<SyncSnapshot?> SyncAsync(LanDevice dev, SyncSnapshot snapshot, CancellationToken ct = default)
    {
        try
        {
            var body = JsonSerializer.SerializeToUtf8Bytes(snapshot, SyncRules.JsonOptions);
            var url = SignedUrl(dev, "/sync", null, "POST", body);
            using var content = new ByteArrayContent(body);
            content.Headers.ContentType = new System.Net.Http.Headers.MediaTypeHeaderValue("application/json");
            using var resp = await _client.PostAsync(url, content, ct);
            if (!resp.IsSuccessStatusCode) return null;
            var json = await resp.Content.ReadAsStringAsync(ct);
            return JsonSerializer.Deserialize<SyncSnapshot>(json, SyncRules.JsonOptions);
        }
        catch { return null; }
    }

    
    public async Task<List<LanFileEntry>?> ListRemoteAsync(LanDevice dev, string? dirB64 = null)
    {
        try
        {
            var json = await _client.GetStringAsync(SignedUrl(dev, "/files",
                new() { ["dir"] = dirB64 ?? "" }));
            return JsonSerializer.Deserialize<List<LanFileEntry>>(json) ?? [];
        }
        catch { return null; }
    }

    public async Task<bool> DownloadAsync(LanDevice dev, LanFileEntry entry, string localPath,
        IProgress<double>? progress = null)
    {
        try
        {
            var url = SignedUrl(dev, "/dl", new() { ["path"] = entry.Path });
            using var req = new HttpRequestMessage(HttpMethod.Get, url);
            var have = File.Exists(localPath) ? new FileInfo(localPath).Length : 0;
            if (have > 0) req.Headers.Range = new System.Net.Http.Headers.RangeHeaderValue(have, null);
            using var resp = await _client.SendAsync(req, HttpCompletionOption.ResponseHeadersRead);
            resp.EnsureSuccessStatusCode();
            var append = have > 0 && resp.StatusCode == HttpStatusCode.PartialContent;
            var total = (resp.Content.Headers.ContentLength ?? 0) + (append ? have : 0);
            await using var src = await resp.Content.ReadAsStreamAsync();
            await using var dst = new FileStream(localPath, append ? FileMode.Append : FileMode.Create,
                FileAccess.Write, FileShare.None, 81920, true);
            var buf = new byte[81920];
            long read = append ? have : 0;
            int n;
            while ((n = await src.ReadAsync(buf)) > 0)
            {
                await dst.WriteAsync(buf.AsMemory(0, n));
                read += n;
                if (total > 0) progress?.Report((double)read / total);
            }
            return true;
        }
        catch { return false; }
    }

    public async Task<bool> UploadAsync(LanDevice dev, string localPath,
        IProgress<double>? progress = null)
    {
        try
        {
            var name = EncodePath(Path.GetFileName(localPath));
            const int chunk = 4 * 1024 * 1024;
            
            if (new FileInfo(localPath).Length == 0)
            {
                var emptyQuery = new Dictionary<string, string>
                {
                    ["name"] = name,
                    ["off"] = "0",
                    ["size"] = "0",
                    ["last"] = "1",
                };
                var emptyUrl = SignedUrl(dev, "/ul", emptyQuery, "POST", []);
                using var emptyContent = new ByteArrayContent([]);
                var emptyResp = await _client.PostAsync(emptyUrl, emptyContent);
                emptyResp.EnsureSuccessStatusCode();
                progress?.Report(1);
                return true;
            }
            await using var fs = File.OpenRead(localPath);
            var buf = new byte[chunk];
            var size = fs.Length;
            long off = 0;
            int n;
            while ((n = await fs.ReadAsync(buf)) > 0)
            {
                var piece = buf.AsMemory(0, n).ToArray();
                var query = new Dictionary<string, string>
                {
                    ["name"] = name,
                    ["off"] = off.ToString(),
                    ["size"] = size.ToString(),
                };
                if (off + n >= size) query["last"] = "1";
                var url = SignedUrl(dev, "/ul", query, "POST", piece);
                using var content = new ByteArrayContent(piece);
                var resp = await _client.PostAsync(url, content);
                resp.EnsureSuccessStatusCode();
                off += n;
                progress?.Report(size > 0 ? (double)off / size : 1);
            }
            return true;
        }
        catch { return false; }
    }

    private bool IsControlActiveFor(string? id) =>
        !string.IsNullOrEmpty(id) && _activeControlCid is not null && id == _activeControllerId;

    
    
    
    
    private bool IsControlSessionLive()
    {
        if (_activeControlCid is null) return false;
        var now = DateTime.UtcNow.Ticks;
        var authorized = Interlocked.Read(ref _controlAuthorizedTicks);
        var lastStream = Interlocked.Read(ref _lastScreenStreamTicks);
        var clients = Volatile.Read(ref _screenStreamClients) + Volatile.Read(ref _screenH264Clients);
        if (authorized > 0 && now - authorized < TimeSpan.FromSeconds(5).Ticks) return true;
        return clients > 0 && lastStream > 0 &&
               now - lastStream < TimeSpan.FromSeconds(3).Ticks;
    }

    private void ClearControlState()
    {
        _activeControlCid = null;
        _activeControllerId = null;
        Interlocked.Exchange(ref _controlAuthorizedTicks, 0);
        Interlocked.Exchange(ref _lastScreenStreamTicks, 0);
        _controlRequests.Clear();
        _controlAnswers.Clear();
    }

    
    public bool DecideControl(string requestId, bool accept)
    {
        if (!_controlRequests.TryRemove(requestId, out var req)) return false;
        _controlAnswers[requestId] = accept;
        if (accept)
        {
            _activeControlCid = requestId;
            _activeControllerId = req.Id;
            Interlocked.Exchange(ref _controlAuthorizedTicks, DateTime.UtcNow.Ticks);
        }
        return true;
    }

    public async Task<byte[]?> GetScreenAsync(LanDevice dev, string? quality = null)
    {
        try
        {
            var query = string.IsNullOrEmpty(quality) ? null : new Dictionary<string, string> { ["q"] = quality };
            return await _client.GetByteArrayAsync(SignedUrl(dev, "/screen", query));
        }
        catch { return null; }
    }

    
    
    
    
    public async Task<bool> StreamScreenAsync(LanDevice dev, Func<byte[], int, Task> onFrame, string? quality,
        int fps, CancellationToken ct)
    {
        var gotFrame = false;
        try
        {
            var query = new Dictionary<string, string> { ["fps"] = fps.ToString() };
            if (!string.IsNullOrEmpty(quality)) query["q"] = quality;
            using var request = new HttpRequestMessage(HttpMethod.Get, SignedUrl(dev, "/screen-stream", query));
            using var response = await _streamClient.SendAsync(
                request, HttpCompletionOption.ResponseHeadersRead, ct);
            if (!response.IsSuccessStatusCode) return false;
            await using var stream = await response.Content.ReadAsStreamAsync(ct);
            var lenBuf = new byte[4];
            
            
            using var readCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            using var watchdog = new StreamWatchdog(readCts);
            while (!ct.IsCancellationRequested)
            {
                if (!await ReadExactAsync(stream, lenBuf, 4, readCts.Token)) break;
                watchdog.Beat();
                var len = BinaryPrimitives.ReadInt32BigEndian(lenBuf);
                if (len <= 0 || len > 8 * 1024 * 1024) break;
                
                
                var frame = System.Buffers.ArrayPool<byte>.Shared.Rent(len);
                var handedOff = false;
                try
                {
                    if (!await ReadExactAsync(stream, frame, len, readCts.Token)) break;
                    watchdog.Beat();
                    gotFrame = true;
                    
                    if (IsConnectedTo(dev.Id))
                        Interlocked.Exchange(ref _peerClaimsMeAt, DateTime.UtcNow.Ticks);
                    handedOff = true;
                    await onFrame(frame, len);
                }
                finally
                {
                    if (!handedOff) System.Buffers.ArrayPool<byte>.Shared.Return(frame);
                }
            }
        }
        catch (OperationCanceledException) { }
        catch { }
        return gotFrame;
    }

    
    
    
    
    
    public async Task<(bool Supported, bool GotFrame)> StreamScreenH264Async(LanDevice dev,
        Func<byte[], int, bool, Task> onAccessUnit, string? quality, int fps, CancellationToken ct)
    {
        var supported = false;
        var gotFrame = false;
        try
        {
            var query = new Dictionary<string, string> { ["fps"] = fps.ToString() };
            if (!string.IsNullOrEmpty(quality)) query["q"] = quality;
            using var request = new HttpRequestMessage(HttpMethod.Get, SignedUrl(dev, "/screen-h264", query));
            using var response = await _streamClient.SendAsync(
                request, HttpCompletionOption.ResponseHeadersRead, ct);
            if (!response.IsSuccessStatusCode) return (false, false);
            supported = true;
            await using var stream = await response.Content.ReadAsStreamAsync(ct);
            var header = new byte[5];
            using var readCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            using var watchdog = new StreamWatchdog(readCts);
            while (!ct.IsCancellationRequested)
            {
                if (!await ReadExactAsync(stream, header, 4, readCts.Token)) break;
                watchdog.Beat();
                var len = BinaryPrimitives.ReadInt32BigEndian(header);
                if (len <= 0 || len > 8 * 1024 * 1024) break;
                if (!await ReadExactAsync(stream, header, 1, readCts.Token)) break;
                watchdog.Beat();
                var flags = header[0];
                var packet = System.Buffers.ArrayPool<byte>.Shared.Rent(len);
                try
                {
                    if (!await ReadExactAsync(stream, packet, len, readCts.Token)) break;
                    watchdog.Beat();
                    
                    if ((flags & 2) == 0)
                    {
                        gotFrame = true;
                        if (IsConnectedTo(dev.Id))
                            Interlocked.Exchange(ref _peerClaimsMeAt, DateTime.UtcNow.Ticks);
                    }
                    await onAccessUnit(packet, len, (flags & 1) != 0);
                }
                finally
                {
                    
                    System.Buffers.ArrayPool<byte>.Shared.Return(packet);
                }
            }
        }
        catch (OperationCanceledException) { }
        catch { }
        return (supported, gotFrame);
    }

    
    private sealed class StreamWatchdog : IDisposable
    {
        private readonly CancellationTokenSource _cts;
        private readonly Timer _timer;
        private long _lastBeat;
        private int _tripped;

        public StreamWatchdog(CancellationTokenSource cts)
        {
            _cts = cts;
            _lastBeat = Environment.TickCount64;
            _timer = new Timer(_ => Check(), null, 2000, 2000);
        }

        public void Beat() => Interlocked.Exchange(ref _lastBeat, Environment.TickCount64);

        private void Check()
        {
            if (Environment.TickCount64 - Interlocked.Read(ref _lastBeat) <= 10000) return;
            if (Interlocked.Exchange(ref _tripped, 1) != 0) return;
            try { _cts.Cancel(); } catch { }
        }

        public void Dispose()
        {
            try { _timer.Dispose(); } catch { }
        }
    }

    private static async Task<bool> ReadExactAsync(Stream stream, byte[] buffer, int length, CancellationToken ct)
    {
        var offset = 0;
        while (offset < length)
        {
            var n = await stream.ReadAsync(buffer.AsMemory(offset, length - offset), ct);
            if (n <= 0) return false;
            offset += n;
        }
        return true;
    }

    public async Task<bool> SendInputAsync(LanDevice dev, object payload)
    {
        try
        {
            var body = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(payload));
            var url = SignedUrl(dev, "/input", method: "POST", body: body);
            using var content = new ByteArrayContent(body);
            content.Headers.ContentType = new System.Net.Http.Headers.MediaTypeHeaderValue("application/json");
            var resp = await _client.PostAsync(url, content);
            return resp.IsSuccessStatusCode;
        }
        catch { return false; }
    }

    
    public async Task<bool> SendTextAsync(LanDevice dev, string text)
    {
        try
        {
            if (string.IsNullOrWhiteSpace(text) || !IsConnectedTo(dev.Id)) return false;
            var clipped = text.Length > 200_000 ? text[..200_000] : text;
            var body = Encoding.UTF8.GetBytes(clipped);
            var url = SignedUrl(dev, "/clip", method: "POST", body: body);
            using var content = new ByteArrayContent(body);
            content.Headers.ContentType = new System.Net.Http.Headers.MediaTypeHeaderValue("text/plain");
            var resp = await _client.PostAsync(url, content);
            return resp.IsSuccessStatusCode;
        }
        catch { return false; }
    }

    
    public async Task<bool> GetTextFocusAsync(LanDevice dev)
    {
        try
        {
            var text = await _client.GetStringAsync(SignedUrl(dev, "/text-focus"));
            return text.Trim() == "1";
        }
        catch { return false; }
    }

    

    
    public async Task<LanControlStart?> RequestControlAsync(LanDevice dev)
    {
        try
        {
            var cid = Guid.NewGuid().ToString("N");
            var myIp = GetLocalIpForPeer(dev.Ip);
            var url = SignedUrl(dev, "/control-request", new()
            {
                ["cid"] = cid, ["dn"] = _deviceName, ["t"] = "pc",
                ["ip"] = myIp, ["p"] = HttpPort.ToString(),
            });
            var r = (await _client.GetStringAsync(url)).Trim();
            return r is "ok" or "wait" or "busy" ? new LanControlStart(cid, r) : null;
        }
        catch { return null; }
    }

    
    public async Task<string> PollControlAsync(LanDevice dev, string cid)
    {
        try
        {
            var url = SignedUrl(dev, "/control-result", new() { ["cid"] = cid });
            var r = (await _client.GetStringAsync(url)).Trim();
            return r is "ok" or "wait" or "no" or "busy" ? r : "wait";
        }
        catch { return "wait"; }
    }

    
    public async Task StopControlAsync(LanDevice dev, string cid)
    {
        try { await _client.GetStringAsync(SignedUrl(dev, "/control-stop", new() { ["cid"] = cid })); }
        catch { }
    }

    

    
    public async Task<bool> RequestPairAsync(LanDevice dev)
    {
        try
        {
            var myIp = GetLocalIpForPeer(dev.Ip);
            var url = SignedUrl(dev, "/pair", new()
            {
                ["dn"] = _deviceName, ["t"] = "pc",
                ["p"] = HttpPort.ToString(), ["ip"] = myIp,
            });
            for (var i = 0; i < 3; i++)
            {
                var r = (await _client.GetStringAsync(url)).Trim();
                if (r.StartsWith("ok:", StringComparison.Ordinal)) _sessionKeys[dev.Id] = r[3..].Trim();
                
                
                if (r is "ok" or "wait" || r.StartsWith("ok:", StringComparison.Ordinal)) return true;
                await Task.Delay(500);
            }
            return false;
        }
        catch { return false; }
    }

    private void ApplyPairAnswer(LanDevice dev, string answer)
    {
        if (answer.StartsWith("ok:", StringComparison.Ordinal))
            _sessionKeys[dev.Id] = answer[3..].Trim();
        if ((answer == "ok" || answer.StartsWith("ok:", StringComparison.Ordinal)) && !IsConnectedTo(dev.Id))
            SetConnected(dev);
    }

    
    public async Task<string> PollPairAsync(LanDevice dev)
    {
        try
        {
            var url = SignedUrl(dev, "/pair-result");
            var r = (await _client.GetStringAsync(url)).Trim();
            ApplyPairAnswer(dev, r);
            return r.StartsWith("ok:", StringComparison.Ordinal) ? "ok" : r;
        }
        catch { return "wait"; }
    }

    
    public void DecidePair(string reqId, bool accept)
    {
        if (!_pairRequests.TryGetValue(reqId, out var req)) return;
        _pairRequests.TryRemove(reqId, out _);
        _pairAnswers[reqId] = accept;
        _pairAnswerTimes[reqId] = DateTime.Now;
        _pairAnswerIps.TryAdd(reqId, req.Ip);
        if (accept)
        {
            _sessionKeys[reqId] = Guid.NewGuid().ToString("N");
            LanDevice dev;
            if (_devices.TryGetValue(req.Id, out var existing))
            {
                dev = existing;
                dev.Name = req.Name; dev.Kind = req.Kind; dev.Ip = req.Ip;
                dev.Port = req.Port; dev.LastSeen = DateTime.Now;
            }
            else
            {
                dev = new LanDevice
                {
                    Id = req.Id, Name = req.Name, Kind = req.Kind,
                    Ip = req.Ip, Port = req.Port, LastSeen = DateTime.Now,
                };
                _devices[req.Id] = dev;
            }
            SetConnected(dev);
            DevicesChanged?.Invoke();
        }
    }

    
    public void Disconnect()
    {
        LanDevice? dev;
        string? oldPeerId;
        lock (_connLock)
        {
            oldPeerId = _connectedPeerId;
            dev = _connectedPeer;
            if (dev is null && _connectedPeerId is not null)
                _devices.TryGetValue(_connectedPeerId, out dev);
        }
        
        
        ClearConnected();
        var target = dev;
        _ = Task.Run(async () =>
        {
            if (target is not null)
            {
                
                for (var i = 0; i < 3; i++)
                {
                    try { await _client.GetStringAsync(SignedUrl(target, "/unpair")); break; }
                    catch { await Task.Delay(300); }
                }
            }
            if (!string.IsNullOrEmpty(oldPeerId)) RevokePeerSession(oldPeerId);
        });
    }

    private void SetConnected(LanDevice dev)
    {
        lock (_connLock) { _connectedPeerId = dev.Id; _connectedPeer = dev; }
        Interlocked.Exchange(ref _peerClaimsMeAt, DateTime.UtcNow.Ticks);
        SyncDeviceFlags();
        try { ConnectionChanged?.Invoke(); } catch { }
    }

    private void ClearConnected(bool revoke = false)
    {
        bool changed;
        string? oldPeerId;
        lock (_connLock)
        {
            oldPeerId = _connectedPeerId;
            changed = oldPeerId is not null;
            _connectedPeerId = null;
            _connectedPeer = null;
        }
        Interlocked.Exchange(ref _peerClaimsMeAt, 0);
        
        
        if (oldPeerId is not null)
        {
            _pairAnswers.TryRemove(oldPeerId, out _);
            _pairAnswerTimes.TryRemove(oldPeerId, out _);
            _pairAnswerIps.TryRemove(oldPeerId, out _);
            _pairRequests.TryRemove(oldPeerId, out _);
            
            
            if (revoke) _sessionKeys.TryRemove(oldPeerId, out _);
        }
        
        ClearControlState();
        SyncDeviceFlags();
        if (changed) { try { ConnectionChanged?.Invoke(); } catch { } }
    }

    private void RevokePeerSession(string peerId)
    {
        _sessionKeys.TryRemove(peerId, out _);
        _pairAnswers.TryRemove(peerId, out _);
        _pairAnswerTimes.TryRemove(peerId, out _);
        _pairAnswerIps.TryRemove(peerId, out _);
        _pairRequests.TryRemove(peerId, out _);
        _controlRequests.Clear();
        _controlAnswers.Clear();
    }

    private void SyncDeviceFlags()
    {
        var id = ConnectedPeerId;
        foreach (var d in _devices.Values) d.IsConnected = d.Id == id;
        var peer = ConnectedPeer;
        if (peer is not null) peer.IsConnected = true;
    }

    
    private static bool AllowLoopback =>
        string.Equals(Environment.GetEnvironmentVariable("VSP_LAN_ALLOW_LOOPBACK"), "1", StringComparison.Ordinal);

    private static bool IsLanAddress(string ipText)
    {
        if (!IPAddress.TryParse(ipText, out var ip)) return false;
        return IsPrivate(ip) || (AllowLoopback && IPAddress.IsLoopback(ip));
    }

    
    private bool PairRateAllowed(string ip)
    {
        if (string.IsNullOrEmpty(ip)) return false;
        var now = Environment.TickCount64;
        var entry = _pairRate.AddOrUpdate(ip,
            _ => (1, now),
            (_, old) => now - old.Start > 10_000 ? (1, now) : (old.Count + 1, old.Start));
        return entry.Count <= 6;
    }

    

    private static bool IsPrivate(IPAddress ip)
    {
        var b = ip.GetAddressBytes();
        if (ip.AddressFamily != AddressFamily.InterNetwork) return false;
        if (b[0] == 192 && b[1] == 168) return true;
        if (b[0] == 10) return true;
        if (b[0] == 172 && b[1] >= 16 && b[1] <= 31) return true;
        return false;
    }

    
    
    
    
    private string GetLocalIpForPeer(string peerIp)
    {
        var candidates = GetLocalPrivateIps();
        if (System.Net.IPAddress.TryParse(peerIp, out var peer) &&
            peer.AddressFamily == AddressFamily.InterNetwork)
        {
            
            if (System.Net.IPAddress.IsLoopback(peer)) return "127.0.0.1";
            var p = peer.GetAddressBytes();
            foreach (var text in candidates)
            {
                if (!System.Net.IPAddress.TryParse(text, out var local) ||
                    local.AddressFamily != AddressFamily.InterNetwork) continue;
                var l = local.GetAddressBytes();
                
                if (l[0] == p[0] && l[1] == p[1] && l[2] == p[2]) return text;
            }
        }
        return candidates.FirstOrDefault() ?? LocalIp;
    }

    private static List<string> GetLocalPrivateIps()
    {
        var list = new List<string>();
        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                    if (ua.Address.AddressFamily == AddressFamily.InterNetwork && IsPrivate(ua.Address))
                        list.Add(ua.Address.ToString());
            }
        }
        catch { }
        return list.Distinct().ToList();
    }

    private bool IsUnderRoot(string full)
    {
        var root = Path.GetFullPath(_shareRoot);
        return full.Equals(root, StringComparison.OrdinalIgnoreCase)
               || full.StartsWith(root + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase);
    }

    private static string EncodePath(string s) => Convert.ToBase64String(Encoding.UTF8.GetBytes(s));
    private static string? DecodePath(string? s)
    {
        if (string.IsNullOrEmpty(s)) return null;
        try { return Encoding.UTF8.GetString(Convert.FromBase64String(s)); } catch { return null; }
    }

    private static void Respond(NetworkStream stream, int code, string text)
    {
        var bytes = Encoding.UTF8.GetBytes(text);
        WriteResponse(stream, code, "text/plain; charset=utf-8", bytes);
    }

    private static async Task RespondJsonAsync(NetworkStream stream, object obj)
    {
        var bytes = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(obj));
        await WriteResponseAsync(stream, 200, "application/json; charset=utf-8", bytes);
    }

    private static async Task RespondBytesAsync(NetworkStream stream, int code, string type, byte[] bytes)
        => await WriteResponseAsync(stream, code, type, bytes);

    private static void WriteResponse(NetworkStream stream, int code, string type, byte[] bytes)
    {
        try
        {
            var reason = code == 200 ? "OK" : code == 403 ? "Forbidden" : code == 404 ? "Not Found" :
                         code == 503 ? "Service Unavailable" : "Error";
            var head = Encoding.ASCII.GetBytes(
                $"HTTP/1.1 {code} {reason}\r\nContent-Type: {type}\r\nContent-Length: {bytes.Length}\r\nConnection: close\r\n\r\n");
            stream.Write(head, 0, head.Length);
            stream.Write(bytes, 0, bytes.Length);
            stream.Flush();
        }
        catch { }
    }

    private static async Task WriteResponseAsync(NetworkStream stream, int code, string type, byte[] bytes)
    {
        try
        {
            var reason = code == 200 ? "OK" : code == 403 ? "Forbidden" : code == 404 ? "Not Found" :
                         code == 503 ? "Service Unavailable" : "Error";
            var head = Encoding.ASCII.GetBytes(
                $"HTTP/1.1 {code} {reason}\r\nContent-Type: {type}\r\nContent-Length: {bytes.Length}\r\nConnection: close\r\n\r\n");
            await stream.WriteAsync(head.AsMemory());
            await stream.WriteAsync(bytes.AsMemory());
            await stream.FlushAsync();
        }
        catch { }
    }

    [DllImport("user32.dll")] private static extern bool SetCursorPos(int x, int y);
    [DllImport("user32.dll")] private static extern IntPtr GetDC(IntPtr hWnd);
    [DllImport("user32.dll")] private static extern int ReleaseDC(IntPtr hWnd, IntPtr hDc);
    [DllImport("gdi32.dll")] private static extern bool StretchBlt(IntPtr hDest, int xDest, int yDest,
        int wDest, int htDest, IntPtr hSrc, int xSrc, int ySrc, int wSrc, int htSrc, uint rop);
    [DllImport("gdi32.dll")] private static extern int SetStretchBltMode(IntPtr hDc, int mode);
    [DllImport("gdi32.dll")] private static extern bool SetBrushOrgEx(IntPtr hDc, int x, int y, IntPtr prior);
    private const int HALFTONE = 4;
    private const uint SRCCOPY = 0x00CC0020;
    [DllImport("user32.dll")] private static extern void mouse_event(uint f, uint dx, uint dy, uint d, UIntPtr e);
    [DllImport("user32.dll")] private static extern void keybd_event(byte vk, byte scan, uint f, UIntPtr e);
    [DllImport("user32.dll")] private static extern int GetSystemMetrics(int n);
    [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint processId);
    [DllImport("user32.dll")] private static extern bool GetGUIThreadInfo(uint threadId, ref GUITHREADINFO info);

    [StructLayout(LayoutKind.Sequential)]
    private struct RECT { public int left, top, right, bottom; }

    [StructLayout(LayoutKind.Sequential)]
    private struct GUITHREADINFO
    {
        public int cbSize;
        public uint flags;
        public IntPtr hwndActive;
        public IntPtr hwndFocus;
        public IntPtr hwndCapture;
        public IntPtr hwndMenuOwner;
        public IntPtr hwndMoveSize;
        public IntPtr hwndCaret;
        public RECT rcCaret;
    }

    
    private static bool IsTextInputFocused()
    {
        try
        {
            var hwnd = GetForegroundWindow();
            if (hwnd == IntPtr.Zero) return false;
            var tid = GetWindowThreadProcessId(hwnd, out _);
            var info = new GUITHREADINFO { cbSize = Marshal.SizeOf<GUITHREADINFO>() };
            return GetGUIThreadInfo(tid, ref info) && info.hwndCaret != IntPtr.Zero;
        }
        catch { return false; }
    }
    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint SendInput(uint nInputs, INPUT[] pInputs, int cbSize);

    [StructLayout(LayoutKind.Sequential)]
    private struct INPUT
    {
        public uint type;
        public InputUnion U;
    }

    [StructLayout(LayoutKind.Explicit)]
    private struct InputUnion
    {
        [FieldOffset(0)] public KEYBDINPUT ki;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct KEYBDINPUT
    {
        public ushort wVk;
        public ushort wScan;
        public uint dwFlags;
        public uint time;
        public IntPtr dwExtraInfo;
    }

    private const uint INPUT_KEYBOARD = 1;
    private const uint KEYEVENTF_UNICODE = 0x0004;

    
    private static void SendUnicodeText(string text)
    {
        if (string.IsNullOrEmpty(text)) return;
        var inputs = new INPUT[text.Length * 2];
        for (var i = 0; i < text.Length; i++)
        {
            inputs[i * 2] = new INPUT
            {
                type = INPUT_KEYBOARD,
                U = new InputUnion { ki = new KEYBDINPUT { wScan = text[i], dwFlags = KEYEVENTF_UNICODE } }
            };
            inputs[i * 2 + 1] = new INPUT
            {
                type = INPUT_KEYBOARD,
                U = new InputUnion { ki = new KEYBDINPUT { wScan = text[i], dwFlags = KEYEVENTF_UNICODE | KEYEVENTF_KEYUP } }
            };
        }
        SendInput((uint)inputs.Length, inputs, Marshal.SizeOf<INPUT>());
    }

    private const uint MOUSEEVENTF_LEFTDOWN = 0x0002;
    private const uint MOUSEEVENTF_LEFTUP = 0x0004;
    private const uint MOUSEEVENTF_RIGHTDOWN = 0x0008;
    private const uint MOUSEEVENTF_RIGHTUP = 0x0010;
    private const uint MOUSEEVENTF_WHEEL = 0x0800;
    private const byte VK_ESCAPE = 0x1B;
    private const byte VK_LWIN = 0x5B;
    private const byte VK_MENU = 0x12;
    private const byte VK_CONTROL = 0x11;
    private const byte VK_SHIFT = 0x10;
    private const byte VK_TAB = 0x09;
    private const byte VK_RETURN = 0x0D;
    private const byte VK_BACK = 0x08;
    private const uint KEYEVENTF_KEYUP = 0x0002;

    private static byte VirtualKeyFor(string key)
    {
        if (string.IsNullOrEmpty(key)) return 0;
        if (key.Length == 1)
        {
            var c = char.ToUpperInvariant(key[0]);
            if (c >= 'A' && c <= 'Z') return (byte)c;
            if (c >= '0' && c <= '9') return (byte)c;
            if (c == ' ') return 0x20;
        }
        return key.ToLowerInvariant() switch
        {
            "tab" => 0x09,
            "enter" or "return" => 0x0D,
            "esc" or "escape" => 0x1B,
            "backspace" => 0x08,
            "space" => 0x20,
            "left" => 0x25,
            "up" => 0x26,
            "right" => 0x27,
            "down" => 0x28,
            "delete" or "del" => 0x2E,
            "home" => 0x24,
            "end" => 0x23,
            "pageup" => 0x21,
            "pagedown" => 0x22,
            "f1" => 0x70, "f2" => 0x71, "f3" => 0x72, "f4" => 0x73,
            "f5" => 0x74, "f6" => 0x75, "f7" => 0x76, "f8" => 0x77,
            "f9" => 0x78, "f10" => 0x79, "f11" => 0x7A, "f12" => 0x7B,
            _ => 0
        };
    }

    public void Dispose()
    {
        _cts?.Cancel();
        try { _udp?.Close(); } catch { }
        try { _tcp?.Stop(); } catch { }
        try { _screenCaptureCts?.Cancel(); } catch { }
#pragma warning disable CA1416 
        _gdiScaledGraphics?.Dispose();
        _gdiScaled?.Dispose();
        _gdiJpegParams?.Dispose();
        _gdiJpegBuffer?.Dispose();
#pragma warning restore CA1416
        _client.Dispose();
        _streamClient.Dispose();
    }
}
