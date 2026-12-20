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

/// <summary>局域网上发现的一台设备（手机或电脑）。</summary>
public sealed class LanDevice : INotifyPropertyChanged
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string Kind { get; set; } = "pc"; // pc | android
    public string Ip { get; set; } = "";
    public int Port { get; set; }
    public DateTime LastSeen { get; set; }
    public bool IsAndroid => string.Equals(Kind, "android", StringComparison.OrdinalIgnoreCase);

    private bool _isConnected;
    /// <summary>当前是否已与本设备建立连接（两端状态通过 UDP hello 同步）。</summary>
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
    public string Path { get; set; } = "";   // base64 相对路径
    [JsonPropertyName("dir")]
    public bool IsDir { get; set; }
    [JsonPropertyName("size")]
    public long Size { get; set; }
    /// <summary>本机文件路径；仅“收到的文件”列表使用，不参与网络序列化。</summary>
    [JsonIgnore]
    public string LocalPath { get; set; } = "";
    [JsonIgnore]
    public bool HasLocalPath => !string.IsNullOrEmpty(LocalPath);
    [JsonIgnore]
    public string SizeText => Size < 1024 ? $"{Size} B"
        : Size < 1024 * 1024 ? $"{Size / 1024.0:0.0} KB"
        : $"{Size / 1024.0 / 1024.0:0.0} MB";
}

/// <summary>收到的连接申请（待对方同意）。</summary>
public sealed class LanPairRequest
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string Kind { get; set; } = "android";
    public string Ip { get; set; } = "";
    public int Port { get; set; }
    public DateTime Time { get; set; } = DateTime.Now;
}

/// <summary>收到的远程控制申请。RequestId 由主控端生成，用于回传审批结果。</summary>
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

/// <summary>主控端发起远控后的返回值：Cid 用于轮询，Result 为 ok / wait / busy。</summary>
public sealed record LanControlStart(string Cid, string Result);

/// <summary>手机端发来的下载入队请求：桌面端解析链接后加入下载队列。</summary>
public sealed record LanEnqueueRequest(string Url, string Title);

/// <summary>被控端屏幕流的实时性能快照，用于判断卡在采集、编码、发送还是主控端。</summary>
public sealed record LanScreenStats(
    double CaptureFps,
    double EncodeFps,
    double SendFps,
    int BytesPerSecond,
    bool Dxgi,
    int Clients,
    int TargetFps);

/// <summary>
/// 局域网直连服务：UDP 广播发现 + 内嵌 HTTP 服务（文件互传、屏幕查看、输入注入）。
/// 两端协议完全一致，全部走局域网 IP，不经公网服务器、不消耗移动流量。
/// 只接受私网地址，且所有请求必须带配对令牌 TOKEN。
///
/// HTTP 服务用裸 TcpListener 手写解析（而非 HttpListener）：Windows 上 HttpListener
/// 绑定非 localhost 前缀需要管理员执行 netsh urlacl，普通权限会抛 E_ACCESSDENIED，
/// 导致服务静默启动失败、手机发现电脑后却连不上。TcpListener 绑定 Any:端口无此限制，
/// 且与手机端 ServerSocket 的协议完全对称。
/// </summary>
public sealed class LanService : IDisposable
{
    public const int UdpPort = 45320;
    public const int HttpPort = 45321;
    /// <summary>屏幕采集的目标帧率：有主控端拉流时按 120fps 采集，只有旧版 /screen 轮询时降到 25fps。</summary>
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
    // 授权/推流存活时间：手机进程被杀或断网时，_activeControlCid 会留在内存里。
    // 只用设备 Id 判断“已授权”会把下一次全新申请直接回 ok，手机就会在电脑端没弹窗时
    // 跳进黑屏控制页。这里要求授权后短时间内真的开过流，或刚授权还在等首帧。
    private long _controlAuthorizedTicks;
    private long _lastScreenStreamTicks;
    // 对端 hello 里声明"连着我"的最后时间；用于 /unpair 丢失时兜底检测断开。
    private long _peerClaimsMeAt;
    // 配对后为每台设备生成会话密钥，后续请求用 HMAC-SHA256 签名，不再只靠明文静态令牌。
    private readonly ConcurrentDictionary<string, string> _sessionKeys = new(StringComparer.OrdinalIgnoreCase);
    private readonly ConcurrentDictionary<string, long> _seenNonces = new(StringComparer.OrdinalIgnoreCase);
    // 配对答复与来源 IP 绑定：会话密钥只交给发起方，同网段其他设备拿设备 Id
    // 轮询 /pair-result 也骗不走密钥。
    private readonly ConcurrentDictionary<string, string> _pairAnswerIps = new(StringComparer.OrdinalIgnoreCase);
    // 配对申请限速：防止局域网里有人反复刷确认弹窗。
    private readonly ConcurrentDictionary<string, (int Count, long Start)> _pairRate = new(StringComparer.OrdinalIgnoreCase);
    // 互传 / 远控开关必须由服务端真正生效，不能只在 UI 上隐藏入口。
    private volatile bool _transferEnabled = true;
    private volatile bool _remoteEnabled = true;
    private readonly HttpClient _client = new() { Timeout = TimeSpan.FromSeconds(8) };
    // 子网 TCP 探测要扫 254 个地址，必须用毫秒级超时，不能套普通请求的 8 秒。
    // 局域网地址绝不能走系统代理，否则公司/校园网的代理会把探测全部吞掉。
    private static readonly HttpClient ProbeClient = new(new SocketsHttpHandler
    {
        UseProxy = false,
        ConnectTimeout = TimeSpan.FromMilliseconds(700),
    })
    { Timeout = TimeSpan.FromMilliseconds(1200) };
    // 流式取帧要一直挂着连接，不能套用普通请求的 8 秒超时。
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
    // 被控端性能探针：采集/编码/发送分开计数，主控端只有“显示帧率”，
    // 这组数据才能在电脑被控时直接指出瓶颈在 PC 还是手机/网络。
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
    // 采集线程发布新帧时唤醒所有推流连接，替代 15ms 级别的轮询等待。
    private readonly object _frameSignalLock = new();
    private TaskCompletionSource _frameSignal = CreateFrameSignal();

    // GDI 兜底截屏的复用缓冲：每帧 new Bitmap + Graphics + JPEG 编码器会把
    // 15fps 的机器再拖慢一截；固定屏幕尺寸下复用同一组对象。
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
        // 配对阶段双方还没有会话密钥，必须用静态令牌签名，否则握手会死锁。
        var key = keyOverride ?? (_sessionKeys.TryGetValue(peerId, out var k) ? k : Token);
        // 必须与 Java 端 sha256Hex() 同为小写，否则 HMAC 签名跨平台永远不匹配。
        var bodyHash = Convert.ToHexString(SHA256.HashData(body)).ToLowerInvariant();
        var data = $"{method}\n{path}\n{canonical}\n{bodyHash}";
        using var hmac = new HMACSHA256(Encoding.UTF8.GetBytes(key));
        return Convert.ToHexString(hmac.ComputeHash(Encoding.UTF8.GetBytes(data))).ToLowerInvariant();
    }

    private bool Verify(IReadOnlyDictionary<string, string> qs, string method, string path, byte[] body)
    {
        // 所有接口都必须带 v2 签名；曾经这里对旧客户端直接放行，等于同网段
        // 任何人只要不带 v=2 就能读文件 / 窥屏。宁可要求两端同时升级。
        if (!qs.TryGetValue("v", out var v) || v != "2") return false;
        if (!qs.TryGetValue("s", out var sig) || string.IsNullOrEmpty(sig)) return false;
        if (!qs.TryGetValue("n", out var nonce) || string.IsNullOrEmpty(nonce)) return false;

        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        foreach (var (key, seen) in _seenNonces)
            if (now - seen > 5 * 60 * 1000) _seenNonces.TryRemove(key, out _);
        if (!_seenNonces.TryAdd(nonce, now)) return false;

        var peer = qs.GetValueOrDefault("id") ?? "";
        // 静态令牌只用于配对握手和发现探测；文件、剪贴板、远控等业务接口
        // 必须使用配对后生成的会话密钥，否则同网段任何人拿公开令牌就能访问。
        var bootstrap = path is "/hello" or "/pair" or "/pair-result";
        var hasSession = _sessionKeys.TryGetValue(peer, out var sessionKey);
        if (!bootstrap && !hasSession) return false;
        var canonical = CanonicalQuery(qs);
        var verifyKey = hasSession ? sessionKey : Token;
        var expected = Sign(peer, method, path, canonical, body, verifyKey);
        if (CryptographicOperations.FixedTimeEquals(
                Encoding.UTF8.GetBytes(expected), Encoding.UTF8.GetBytes(sig.ToLowerInvariant())))
            return true;
        // 配对握手在会话密钥生成前后都可能重试，兼容静态令牌签名。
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
        // 配对握手用静态令牌；其余接口（包括 /unpair）必须用会话密钥。
        var bootstrap = path is "/pair" or "/pair-result";
        query["s"] = Sign(dev.Id, method, path, CanonicalQuery(query), body ?? [],
            bootstrap ? Token : null);
        var text = string.Join("&", query.Select(x => $"{x.Key}={Uri.EscapeDataString(x.Value)}"));
        return $"http://{dev.Ip}:{dev.Port}{path}?k={Token}&{text}";
    }

    public string LocalIp { get; private set; } = "127.0.0.1";
    public string ShareRoot => _shareRoot;
    /// <summary>是否允许互传文件（服务端强制，不只是 UI 开关）。</summary>
    public bool TransferEnabled { get => _transferEnabled; set => _transferEnabled = value; }
    /// <summary>是否允许远程控制（服务端强制，不只是 UI 开关）。</summary>
    public bool RemoteEnabled
    {
        get => _remoteEnabled;
        set
        {
            _remoteEnabled = value;
            if (!value) ClearControlState();
        }
    }
    /// <summary>本机在局域网里的设备 Id（诊断/回环测试用）。</summary>
    public string SelfId => _deviceId;
    /// <summary>发现/HTTP 服务启动失败时非空，UI 必须显示出来，不能静默失败。</summary>
    public string? ServiceError { get; private set; }
    public IReadOnlyList<LanDevice> Devices => _devices.Values
        .OrderBy(d => d.IsAndroid).ThenBy(d => d.Name).ToList();
    public event Action? DevicesChanged;
    /// <summary>收到文件分片：name, received, total。</summary>
    public event Action<string, long, long>? FileIncoming;
    /// <summary>整个文件接收完成：name, total。</summary>
    public event Action<string, long>? FileReceived;
    /// <summary>收到对方发来的文本 / 剪贴板内容。</summary>
    public event Action<string>? TextReceived;
    public event Action<LanEnqueueRequest>? EnqueueRequested;
    /// <summary>收到一台设备发起的连接申请，UI 应弹窗让用户选择同意/拒绝。</summary>
    public event Action<LanPairRequest>? PairRequested;
    /// <summary>收到远程控制申请，UI 必须弹窗让用户选择，不能默认允许。</summary>
    public event Action<LanControlRequest>? ControlRequested;
    /// <summary>连接状态变化（建立、断开、对方断开）。两端状态通过 hello 广播同步。</summary>
    public event Action? ConnectionChanged;
    /// <summary>已连接对端请求 /sync：传入对端快照，返回本地合并后的快照；返回 null 表示未开启或失败。</summary>
    public Func<SyncSnapshot, SyncSnapshot?>? SyncMerge { get; set; }

    /// <summary>当前已连接的对端 Id，未连接时为 null。</summary>
    public string? ConnectedPeerId { get { lock (_connLock) return _connectedPeerId; } }
    /// <summary>当前已连接的对端设备，未连接时为 null。</summary>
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

    // ---------------- 设备发现 ----------------

    private void StartDiscovery(CancellationToken ct)
    {
        try
        {
            _udp = new UdpClient { EnableBroadcast = true };
            // 不启用 ReuseAddress：旧实例仍占用端口时新实例必须明确失败，
            // 否则两个进程静默共用端口，手机连到的可能是旧进程，表现为“互相发现不了/传文件没反应”。
            _udp.Client.Bind(new IPEndPoint(IPAddress.Any, UdpPort));

            // hello 携带 c=当前已连接对端的 id，另一端据此实时同步"已连接"状态。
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
                    // 跨网段/AP 隔离时广播到不了对方；对已发现设备补一条定向 hello，
                    // 让两端都能互相发现（单向发现的主要修复）。
                    foreach (var dev in _devices.Values.ToArray())
                    {
                        if (!IPAddress.TryParse(dev.Ip, out var ip)) continue;
                        try { await _udp!.SendAsync(helloBytes, new IPEndPoint(ip, UdpPort), ct); }
                        catch { }
                    }
                    // 广播被路由器/防火墙丢弃时的兜底：没发现设备就每 12 秒对本机 /24 单播一轮。
                    if (++round % 6 == 0 && _devices.IsEmpty) await SweepSubnetAsync(helloBytes, ct);
                    // Windows 防火墙常常只拦入站 UDP：电脑发得出 hello，却收不到手机的广播。
                    // 手机永远发现电脑、电脑看不到手机就是这种单向。这里改为主动 TCP 探测：
                    // 直接请求对方 HTTP 端口的 /hello，把手机「拉」进设备列表。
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
                        // 复用同一个 LanDevice 实例：UI 列表按引用缓存，替换对象会让"已连接"标记刷新不到。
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
                        // 对方 hello 里说它连着我 → 两端状态对称；同时记下心跳时间，
                        // 之后连续多个 hello 都不再声明连接时才判定对方已断开。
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

            // 超时剔除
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
                            // 已连接设备不因"没收到 hello"直接剔除：手机锁屏/休眠很常见。
                            DevicesChanged?.Invoke();
                        }
                        // /unpair 丢包兜底：连续约 30 秒没看到对端声明"连着我"，视为对方已断开。
                        // 远控满速推流时会用视频帧刷新心跳，只有真的没画面、没 hello 才走到这里。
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

    /// <summary>各私网网卡的子网定向广播地址 + 全局广播兜底。</summary>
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

    /// <summary>广播不可达时的兜底：对本机 /24 的每个地址发单播 hello。</summary>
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

    /// <summary>
    /// 后台跑一轮 TCP 探测，绝不阻塞 2 秒一次的 hello 广播；
    /// 上一轮没结束时直接跳过，避免 12 秒一轮叠成多轮并发。
    /// </summary>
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

    /// <summary>
    /// 主动扫描本机所在的所有私网 /24，逐个请求 45321/hello?full=1。
    /// 入站 UDP 被防火墙拦掉时，这条出站 TCP 仍然通，能拿到对方的设备 Id / 名称。
    /// 只扫 LocalIp 不够：机器常同时挂着 VPN / 虚拟网卡，第一个地址未必是手机所在网段。
    /// </summary>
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
        // 探测时还不知道对方 Id，签名只依赖静态令牌，因此用空 Id 也验证得过。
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

    // ---------------- HTTP 服务（被控 / 被传） ----------------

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
            // 远控输入是大量小包，Nagle 算法会把几十毫秒的延迟叠成肉眼可见的迟滞。
            client.NoDelay = true;
            // 1080p 流单帧可到 250KB，扩大发送缓冲，避免高帧率时被窗口卡顿。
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
                        // 只有已配对连接的设备能同步；快照本身已由会话密钥签名保护。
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
                    // 主控端用这个列表做多显示器切换；单屏时只返回一项。
                    if (!_remoteEnabled || !IsConnectedTo(qs.GetValueOrDefault("id") ?? ""))
                    { Respond(stream, 403, "remote disabled"); break; }
                    await RespondJsonAsync(stream, DxgiScreenCapture.EnumerateOutputs());
                    break;
                case "/files":
                    {
                        // 返回 null 表示目录读取失败；空列表只代表目录确实为空。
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
                    // 只有当前被授权的主控端才能取帧，防止配对后任意设备直接窥屏。
                    if (!_remoteEnabled || !IsControlActiveFor(qs.GetValueOrDefault("id")))
                    { Respond(stream, 403, "control not allowed"); break; }
                    await ServeScreenAsync(stream, qs.GetValueOrDefault("q"));
                    break;
                case "/screen-stream":
                    // 长连接持续推帧：每帧 4 字节大端长度 + JPEG。
                    // 轮询一帧要一次完整 HTTP 往返，延迟被固定间隔和慢启动放大；
                    // 流式连接只在授权期间保持一次握手。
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
                    // 系统声音与屏幕流共用一次远控授权；音频单独开关 / 静音在主控端完成。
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
                    // 手机端轮询当前焦点是否是输入框，用来决定何时自动弹出输入法。
                    if (!_remoteEnabled || !IsControlActiveFor(qs.GetValueOrDefault("id")))
                    { Respond(stream, 403, "control not allowed"); break; }
                    Respond(stream, 200, IsTextInputFocused() ? "1" : "0");
                    break;
                case "/clip":
                    {
                        // 文本 / 剪贴板互传：只接受已连接设备，最多 200 KB。
                        if (!_transferEnabled || !IsConnectedTo(qs.GetValueOrDefault("id") ?? ""))
                        { Respond(stream, 403, "not connected"); break; }
                        var text = Encoding.UTF8.GetString(body, 0, Math.Min(body.Length, 200_000));
                        try { TextReceived?.Invoke(text); } catch { }
                        Respond(stream, 200, "ok");
                        break;
                    }
                case "/enqueue":
                    {
                        // 手机端把解析页链接发来入队：只接受已连接设备，JSON 最大 16 KB。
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
                        // 对方请求连接：记录申请并通知 UI 弹窗。IP 以 TCP 对端为准，
                        // 手机自报的 0.0.0.0 / 空值 / VPN 地址不能再让申请被 400 拒绝。
                        var remote = client.Client.RemoteEndPoint as IPEndPoint;
                        var remoteIp = remote is { Address.AddressFamily: AddressFamily.InterNetwork }
                            ? remote.Address.ToString() : "";
                        var reportedIp = qs.GetValueOrDefault("ip") ?? "";
                        var ip = IsLanAddress(remoteIp) ? remoteIp : reportedIp;
                        if (!IsLanAddress(ip)) ip = remoteIp;
                        // 连配对申请都刷屏的设备直接限速，不让弹窗无限出现。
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

                        // 过期的申请/答复不能永久堵住后续连接：旧弹窗用户没点就放它重新来。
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
                            // wait 表示申请已收到并在等待本机确认，发起方应继续轮询而不是报发送失败。
                            Respond(stream, 200, "wait");
                        }
                        else
                        {
                            _pairRequests[req.Id] = req;
                            _pairAnswers.TryRemove(req.Id, out _);
                            _pairAnswerTimes.TryRemove(req.Id, out _);
                            // 记住实际 TCP 来源，轮询结果时只把会话密钥交给这个地址。
                            _pairAnswerIps[req.Id] = remoteIp;
                            try { PairRequested?.Invoke(req); } catch { }
                            Respond(stream, 200, "ok");
                        }
                        break;
                    }
                case "/pair-result":
                    {
                        // 发起方轮询：已连接/我是否同意/拒绝它的申请。
                        var rid = qs.GetValueOrDefault("id") ?? "";
                        var remoteIp = (client.Client.RemoteEndPoint as IPEndPoint)?.Address.ToString() ?? "";
                        // 会话密钥只交给真正发起配对的那台设备；同网段其他人即使
                        // 知道设备 Id，也不能靠轮询这个接口把密钥骗走。
                        if (_pairAnswerIps.TryGetValue(rid, out var answerIp)
                            && !string.IsNullOrEmpty(answerIp) && answerIp != remoteIp)
                        {
                            Respond(stream, 403, "wrong peer");
                            break;
                        }
                        var answer = IsConnectedTo(rid) ? "ok"
                            : _pairAnswers.TryGetValue(rid, out var a) ? (a ? "ok" : "no") : "wait";
                        // 同意配对时把本次会话密钥交给发起方，之后的请求用 HMAC 签名。
                        if (answer == "ok" && _sessionKeys.TryGetValue(rid, out var sessionKey))
                            answer += ":" + sessionKey;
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
                        // 对端主动断开：同步清除本机连接状态。
                        var rid = qs.GetValueOrDefault("id") ?? "";
                        if (!IsConnectedTo(rid))
                        { Respond(stream, 403, "not connected"); break; }
                        // 明确解除配对：会话密钥一并作废，避免旧密钥继续可用。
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
                            // 会话密钥还在说明之前配对过：借这次申请把两端状态重新同步回来。
                            if (!_devices.TryGetValue(rid, out var known) || !_sessionKeys.ContainsKey(rid))
                            { Respond(stream, 403, "not connected"); break; }
                            SetConnected(known);
                        }
                        if (IsControlActiveFor(rid) && IsControlSessionLive())
                        {
                            // 同一台设备确实还在拉流：重复申请视为已授权，允许它按新 cid 继续轮询。
                            Respond(stream, 200, "ok");
                        }
                        else
                        {
                            // 上次会话只留下 _activeControlCid、却没有任何推流：这是断网/杀进程
                            // 留下的假授权，必须先清掉，否则本次申请不会弹窗，手机直接进黑屏页。
                            if (IsControlActiveFor(rid)) ClearControlState();
                            // 另一台设备留下的假会话也不能永久占着 busy。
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
                                // 先回 wait：用户同意前不能给主控端发 ok，否则对方会误以为已经授权。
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

    /// <summary>读取共享目录；null 表示路径非法或读取失败，空列表表示目录确实为空。</summary>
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
            var full = Path.Combine(_shareRoot, name);
            var mode = offset > 0 && File.Exists(full) ? FileMode.Append : FileMode.Create;
            await using var fs = new FileStream(full, mode, FileAccess.Write, FileShare.None, 81920, true);
            await fs.WriteAsync(body.AsMemory());
            var received = fs.Length;
            Respond(stream, 200, "ok");
            try { FileIncoming?.Invoke(name, received, total); } catch { }
            // last 由新版发送方在最后一片带上；老版本没有时按“首片且不足一个分片”兜底。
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
            // 缓存超过 2 秒就现场补一帧，避免老客户端拿到很久以前的画面。
            if (frame is null || age > Stopwatch.Frequency * 2)
                frame = CaptureScreenJpeg(profile.MaxWidth, profile.JpegQuality);
            if (frame is null) { Respond(stream, 503, "no screen"); return; }
            await RespondBytesAsync(stream, 200, "image/jpeg", frame);
        }
        catch { }
    }

    /// <summary>
    /// 画质按实际分辨率档位：480p / 720p / 1080p / 2K；旧客户端的 low/medium/high 继续兼容。
    /// </summary>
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
        // 缺省 q 视为旧版主控端：回到 720p 的兼容规格。
        string normalized = NormalizeQuality(quality);
        if (string.Equals(Volatile.Read(ref _screenQuality), normalized, StringComparison.Ordinal)) return;
        Volatile.Write(ref _screenQuality, normalized);
        // 丢掉旧档位编码的缓存帧，避免切换后还先闪一帧低画质。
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

    /// <summary>主控端切换显示器：重建 DXGI 采集器，保持远控会话不中断。</summary>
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

    /// <summary>
    /// 被控端屏幕采集循环：优先用 DXGI 从 GPU 取帧，按主控端选择的帧率采集；DXGI 不可用时退回 GDI。
    /// 所有取帧请求共享最新一帧，避免每个 /screen 请求都重新截屏 + 编码。
    /// </summary>
    private void EnsureScreenCapture()
    {
        lock (_screenCaptureLock)
        {
            // H.264 连接自己持有 DXGI 采集，此时不要再起 MJPEG 采集循环抢屏幕复制。
            // 客户端计数也必须在同一把锁内复查：否则刚好有新 H.264 连接进来时，
            // 这里可能补起一个 MJPEG 循环和它抢屏幕复制。
            if (Volatile.Read(ref _screenH264Clients) > 0) return;
            if (_screenCaptureCts is not null) return;
            var cts = new CancellationTokenSource();
            _screenCaptureCts = cts;
            _ = Task.Run(() => ScreenCaptureLoopAsync(cts));
        }
    }

    /// <summary>取当前被控端屏幕流统计；没有主控端时各项会自然降到 0。</summary>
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

    /// <summary>按约 1 秒窗口把累计计数换算成 fps，避免 UI 每帧做除法。</summary>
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

#pragma warning disable CA1416 // 远控采集只在 Windows 桌面端启用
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
                // 有主控端在拉流时按主控端选的帧率采集；只有旧版 /screen 轮询时降到 25fps。
                var targetFps = Volatile.Read(ref _screenStreamClients) > 0
                    ? Volatile.Read(ref _screenFps)
                    : PollCaptureFps;

                // DXGI 初始化失败（老显卡/远程会话）时每 30 秒再试一次，期间用 GDI 兜底。
                if (dxgi is null && Stopwatch.GetTimestamp() - lastDxgiAttempt > Stopwatch.Frequency * 30)
                {
                    lastDxgiAttempt = Stopwatch.GetTimestamp();
                    dxgi = DxgiScreenCapture.TryCreate(Volatile.Read(ref _screenMonitorIndex));
                }

                if (dxgi is not null && dxgi.IsAvailable)
                {
                    // 采集、缩放、JPEG 编码拆成流水线：3 个编码线程并行，
                    // 1080p 单帧编码从 11ms 的串行瓶颈变成可跑满 120fps 的吞吐。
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
                    // 分辨率变化或 DXGI 失效：销毁旧采集器，30 秒后再试，期间走 GDI。
                    dxgi.Dispose();
                    dxgi = null;
                    lastDxgiAttempt = Stopwatch.GetTimestamp();
                    continue;
                }

                // GDI 兜底：单帧约 30~80ms，不加延迟也会自然限速。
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
            // 上一轮刚退出时如果新的远控会话已经建立，这里要把采集循环接上，
            // 否则新主控端会一直等不到帧。
            if (restart) EnsureScreenCapture();
        }
    }
#pragma warning restore CA1416

    /// <summary>GDI 兜底截屏：按主控端档位限制宽度与 JPEG 质量。</summary>
#pragma warning disable CA1416 // 桌面端只发布 Windows x64，System.Drawing 的屏幕捕获在目标平台可用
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

            // GDI+ 的 CopyFromScreen 会先把整屏 1920x1080 拷进一张全尺寸 Bitmap，再缩小；
            // 在只有 GDI 兜底的老显卡/远程桌面上这一来一回就要 30~50ms，正好把帧率锁在 15fps。
            // 这里直接用 StretchBlt 从屏幕 DC 缩放到目标 Bitmap，一步完成，省掉全尺寸中间图。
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

    /// <summary>持续推送最新帧；画面没变化时每秒重发一次，客户端可据此判断连接仍然有效。</summary>
    /// <summary>
    /// 远程系统声音：4 字节大端长度 + 一个 Opus 包（20ms / 48kHz / 立体声）。
    /// 音频和屏幕独立连接，视频断开或质量切换不会影响正在播放的声音。
    /// </summary>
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

            // 长度头和 JPEG 合并成一次写：两次 WriteAsync 会生成“小包 + 大包”，
            // 在 Wi-Fi 上容易被 Nagle/延迟 ACK 拖出 20~40ms 的周期性停顿。
            var packet = new byte[256 * 1024];
            long lastStamp = 0;
            var lastSendAt = 0L;
            while (IsControlActiveFor(controllerId))
            {
                TryGetScreenFrame(out var frame, out var stamp);
                var now = Stopwatch.GetTimestamp();
                if (frame is not null && (stamp != lastStamp || now - lastSendAt > Stopwatch.Frequency))
                {
                    // 视频帧本身就是最强的心跳：满速 Wi-Fi 丢几个 UDP hello 也不会误判断开。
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
                    // 等采集线程发布新帧；最长 250ms 回来检查会话是否已结束。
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

    /// <summary>
    /// H.264 屏幕流：与安卓端 /screen-h264 相同的包格式（4 字节大端长度 + 1 字节标志 + Annex-B 访问单元）。
    /// 标志位 1=关键帧、2=SPS/PPS 配置包；关键帧前已由编码器补好 SPS/PPS，配置包先发一次帮助主控端立刻初始化解码器。
    /// </summary>
#pragma warning disable CA1416 // 远程采集只在 Windows 桌面端运行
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

            // 同一时刻只允许一个 H.264 采集/编码器，避免旧连接还没断开时新连接抢 DXGI。
            if (!await _screenH264Gate.WaitAsync(TimeSpan.FromSeconds(5)).ConfigureAwait(false))
            {
                Respond(stream, 503, "h264 busy");
                return;
            }
            gateHeld = true;

            // 每个拿到闸门的连接都确认一遍 MJPEG 循环已退出并释放 DXGI 屏幕复制。
            // 等待闸门的第二个连接可能在它拿到闸门时 MJPEG 循环还在收尾，不能因为
            // “不是第一个连接”就跳过暂停，否则会和 H.264 采集同时抢屏幕复制。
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

            // 等待期间可能有别的连接改了这些参数，以当前值为准并固定在本连接生命周期内。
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
                        // GDI 兜底没有阻塞取帧，主动按帧间隔让出线程，避免空转占满 CPU。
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
                    // 静态画面每秒补一帧后短暂让出，避免和下一次采集探测空转。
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
                    // EnsureScreenCapture 会在同一把锁内复查 H.264 客户端计数：
                    // 若此时刚好有新连接进来，让新连接自己暂停/持有采集，不在这里补起 MJPEG 循环。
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

    /// <summary>
    /// 取当前帧和时间戳。采集线程先写帧再写时间戳，这里前后各读一次时间戳，
    /// 只有两次一致才返回，避免把“新时间戳 + 旧帧”当成新帧而让画面卡到下一次保活。
    /// </summary>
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

    /// <summary>采集线程当前应该使用的画质/帧率；编码线程每帧读一次，切换档位即时生效。</summary>
    private ScreenStreamProfile CurrentScreenStreamProfile()
    {
        var profile = ScreenProfile(Volatile.Read(ref _screenQuality));
        var targetFps = Volatile.Read(ref _screenStreamClients) > 0
            ? Volatile.Read(ref _screenFps)
            : PollCaptureFps;
        // 高帧率下同时收紧分辨率与 JPEG 量化：1080p120 的 MJPEG 带宽和软件编码都
        // 超出稳定范围，720p 档才能长期跑满；60fps 及以下继续用原来的清晰度。
        var maxWidth = targetFps >= 90 ? Math.Min(profile.MaxWidth, 1280) : profile.MaxWidth;
        long quality = targetFps switch
        {
            >= 120 => Math.Min(profile.JpegQuality, 64),
            >= 90 => Math.Min(profile.JpegQuality, 68),
            _ => profile.JpegQuality,
        };
        return new ScreenStreamProfile(maxWidth, quality, targetFps);
    }

    /// <summary>新建流水线时序号从 1 开始；清掉旧序号，否则新帧会被当成过期帧丢掉。</summary>
    private void ResetScreenFrameSequence()
    {
        lock (_screenPublishLock)
        {
            _screenFrameSeq = 0;
            _screenFrame = null;
            Volatile.Write(ref _screenFrameStamp, 0);
        }
    }

    /// <summary>GDI 兜底路径：序号自增，和 DXGI 流水线共用同一套发布逻辑。</summary>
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

    /// <summary>采集线程发布新帧：只接受比已发布序号更新的帧，避免多编码线程乱序回退画面。</summary>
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

    /// <summary>等采集线程发布比 lastStamp 更新的帧；250ms 超时让调用方复查会话状态和保活。</summary>
    private async Task WaitForNextScreenFrameAsync(long lastStamp)
    {
        Task wait;
        lock (_frameSignalLock)
        {
            if (TryGetScreenFrame(out _, out var current) && current != lastStamp) return;
            wait = _frameSignal.Task;
        }
        // 取信号和复查之间可能刚好来了新帧，这里补一次判断，避免白等 250ms。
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
                    // 手机端手指移动时高频发送，鼠标指针实时跟手，不需要等抬手。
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
                        // 组合键：依次按下修饰键 → 主键 → 反向释放，避免 Ctrl 卡在对方系统里。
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
                    // 手机输入法把整段文字发过来，用 Unicode 注入，中文/emoji 都能落进当前焦点输入框。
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

    // ---------------- 客户端（主控 / 传文件） ----------------

    public async Task<string?> HelloAsync(LanDevice dev)
    {
        try { return await _client.GetStringAsync(SignedUrl(dev, "/hello")); }
        catch { return null; }
    }

    /// <summary>向已连接对端发起同步：发送本地快照并返回对方合并后的快照；失败返回 null。</summary>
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

    /// <summary>读取对端目录；返回 null 表示请求失败，空列表表示目录确实为空。</summary>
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
            // 空文件没有分片可读，远端永远不会收到 /ul；补发一次空分片让对端落盘。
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

    /// <summary>
    /// 当前远控是否真的还活着。授权后 5 秒内算“等首帧”；之后必须有客户端正在读
    /// /screen-stream 且最近 3 秒内发出过帧，否则视为断网/杀进程留下的假会话。
    /// </summary>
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

    /// <summary>UI 审批收到的远控申请；允许后本机立即成为被控端。</summary>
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

    /// <summary>
    /// 主控端持续读取对方推送的屏幕帧。返回 true 表示流式接口可用（至少收到过一帧），
    /// false 表示对方是旧版、只能退回 /screen 轮询。取消令牌用于停止远控。
    /// </summary>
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
            // 读超时用一只每 2 秒检查的看门狗，而不是每次 ReadExact 都新建 CTS + 定时器：
            // 120fps 下每帧读两次，旧写法每秒会制造两百多个 CTS，GC 压力很大。
            using var readCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            using var watchdog = new StreamWatchdog(readCts);
            while (!ct.IsCancellationRequested)
            {
                if (!await ReadExactAsync(stream, lenBuf, 4, readCts.Token)) break;
                watchdog.Beat();
                var len = BinaryPrimitives.ReadInt32BigEndian(lenBuf);
                if (len <= 0 || len > 8 * 1024 * 1024) break;
                // 120fps 下每帧都 new byte[] 会直接进 LOH（>85KB），每秒十几 MB 触发 GC 停顿；
                // 从共享池租用，解码完由 UI 层归还。
                var frame = System.Buffers.ArrayPool<byte>.Shared.Rent(len);
                var handedOff = false;
                try
                {
                    if (!await ReadExactAsync(stream, frame, len, readCts.Token)) break;
                    watchdog.Beat();
                    gotFrame = true;
                    // 有画面在持续到达就说明对方在线，刷新心跳，避免 UDP hello 丢包导致中途断开。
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

    /// <summary>
    /// 主控端读取被控端硬件编码的 H.264 长连接。包格式：4 字节大端长度 + 1 字节标志 + Annex-B 数据。
    /// Supported=true 表示对方接受该接口；GotFrame=true 表示至少收到过一个访问单元。
    /// 接口不存在（旧版被控端）时 Supported=false，调用方直接退回 MJPEG。
    /// </summary>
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
                    // 配置包也要交给解码器提前建好 MFT；只有真正的访问单元才算「收到画面」。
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
                    // 回调只在本轮内有效；上方会复制进解码队列，不能把池化缓冲带出作用域。
                    System.Buffers.ArrayPool<byte>.Shared.Return(packet);
                }
            }
        }
        catch (OperationCanceledException) { }
        catch { }
        return (supported, gotFrame);
    }

    /// <summary>连接级读超时：持续有数据就刷新，10 秒没有任何字节才取消。</summary>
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

    /// <summary>把一段文本发给已连接设备，对方会直接写入系统剪贴板。</summary>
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

    /// <summary>对方当前焦点是否在输入框（用于电脑端自动定位文字输入）。</summary>
    public async Task<bool> GetTextFocusAsync(LanDevice dev)
    {
        try
        {
            var text = await _client.GetStringAsync(SignedUrl(dev, "/text-focus"));
            return text.Trim() == "1";
        }
        catch { return false; }
    }

    // ---------------- 远程控制申请 ----------------

    /// <summary>向对方发起远控申请；对方弹窗同意并完成授权后才返回 ok。</summary>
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

    /// <summary>轮询对方是否已允许远控：wait / ok / no / busy。</summary>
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

    /// <summary>主控端停止远控：通知被控端关闭屏幕共享。</summary>
    public async Task StopControlAsync(LanDevice dev, string cid)
    {
        try { await _client.GetStringAsync(SignedUrl(dev, "/control-stop", new() { ["cid"] = cid })); }
        catch { }
    }

    // ---------------- 连接握手 ----------------

    /// <summary>向对方发起连接申请，携带本机信息；对方 UI 会弹窗确认。</summary>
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
                // wait = 申请已送达、对方还在等用户点确认；交给后面的 /pair-result 轮询，
                // 不能当成发送失败，否则第二次请求又会被对方当成重复申请继续 wait。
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

    /// <summary>轮询对方是否已同意我的申请：wait / ok[:sessionKey] / no。</summary>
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

    /// <summary>本地审批对方发来的连接申请。同意后本机立即进入已连接状态。</summary>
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

    /// <summary>断开连接：清除本机状态并通知对端同步清除。</summary>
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
        // 先清连接状态但保留会话密钥，后面的 /unpair 还需要它来签名；
        // 通知发送完再吊销，避免“本机已断开、对端还连着”的残留授权。
        ClearConnected();
        var target = dev;
        _ = Task.Run(async () =>
        {
            if (target is not null)
            {
                // 重试几次，避免单个 UDP/TCP 丢包让对端一直留在"已连接"。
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
        // 待领取的配对答复必须清掉：否则断开后 60 秒内轮询 /pair-result
        // 还能拿到旧的 ok，出现“已断开却自动连回”的假连接。
        if (oldPeerId is not null)
        {
            _pairAnswers.TryRemove(oldPeerId, out _);
            _pairAnswerTimes.TryRemove(oldPeerId, out _);
            _pairAnswerIps.TryRemove(oldPeerId, out _);
            _pairRequests.TryRemove(oldPeerId, out _);
            // 明确解除配对时连会话密钥一起作废；心跳超时保留密钥，
            // 允许同一台已配对设备用 /control-request 重新同步状态。
            if (revoke) _sessionKeys.TryRemove(oldPeerId, out _);
        }
        // 断开时立即撤销远控授权，避免旧主控端在重连前继续取帧。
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

    // 模拟器/同机回环测试默认关闭；需要时用环境变量显式打开，发布版仍只收私网地址。
    private static bool AllowLoopback =>
        string.Equals(Environment.GetEnvironmentVariable("VSP_LAN_ALLOW_LOOPBACK"), "1", StringComparison.Ordinal);

    private static bool IsLanAddress(string ipText)
    {
        if (!IPAddress.TryParse(ipText, out var ip)) return false;
        return IsPrivate(ip) || (AllowLoopback && IPAddress.IsLoopback(ip));
    }

    /// <summary>同一来源 10 秒内最多 6 次配对申请，避免弹窗被刷屏。</summary>
    private bool PairRateAllowed(string ip)
    {
        if (string.IsNullOrEmpty(ip)) return false;
        var now = Environment.TickCount64;
        var entry = _pairRate.AddOrUpdate(ip,
            _ => (1, now),
            (_, old) => now - old.Start > 10_000 ? (1, now) : (old.Count + 1, old.Start));
        return entry.Count <= 6;
    }

    // ---------------- 工具 ----------------

    private static bool IsPrivate(IPAddress ip)
    {
        var b = ip.GetAddressBytes();
        if (ip.AddressFamily != AddressFamily.InterNetwork) return false;
        if (b[0] == 192 && b[1] == 168) return true;
        if (b[0] == 10) return true;
        if (b[0] == 172 && b[1] >= 16 && b[1] <= 31) return true;
        return false;
    }

    /// <summary>
    /// 选取与对端同网段的本机地址。电脑常同时有 Wi-Fi、VPN、虚拟网卡，
    /// 直接取第一个私网地址可能把 10.x VPN 报给 192.168.x 手机，配对能成但远控/回执连不回来。
    /// </summary>
    private string GetLocalIpForPeer(string peerIp)
    {
        var candidates = GetLocalPrivateIps();
        if (System.Net.IPAddress.TryParse(peerIp, out var peer) &&
            peer.AddressFamily == AddressFamily.InterNetwork)
        {
            // 模拟器/同机回环测试：对端就在本机，直接报 127.0.0.1。
            if (System.Net.IPAddress.IsLoopback(peer)) return "127.0.0.1";
            var p = peer.GetAddressBytes();
            foreach (var text in candidates)
            {
                if (!System.Net.IPAddress.TryParse(text, out var local) ||
                    local.AddressFamily != AddressFamily.InterNetwork) continue;
                var l = local.GetAddressBytes();
                // 局域网绝大多数是 /24；同前三段才认为手机能回连。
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

    /// <summary>前台窗口是否有光标（输入框获得焦点），用于手机端自动弹输入法。</summary>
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

    /// <summary>逐字符发送 Unicode 键盘输入，避免中文只能靠剪贴板粘贴。</summary>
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
#pragma warning disable CA1416 // GDI 缓冲只在 Windows 桌面端创建
        _gdiScaledGraphics?.Dispose();
        _gdiScaled?.Dispose();
        _gdiJpegParams?.Dispose();
        _gdiJpegBuffer?.Dispose();
#pragma warning restore CA1416
        _client.Dispose();
        _streamClient.Dispose();
    }
}
