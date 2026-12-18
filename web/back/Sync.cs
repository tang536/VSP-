using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using Microsoft.AspNetCore.Http;
using Microsoft.Extensions.Logging;

// ---------------- 跨设备同步：安全快照、合并规则与 LAN 客户端 ----------------

sealed class SyncSettings
{
    public string Theme { get; set; } = "light";
    public string AccentTheme { get; set; } = "amber";
    public bool AutoSubtitles { get; set; } = true;
}

sealed class SyncHistoryItem
{
    public string Url { get; set; } = "";
    public string Title { get; set; } = "";
    public string Uploader { get; set; } = "";
    public string Source { get; set; } = "";
    public long Time { get; set; }
    public bool Favorite { get; set; }
}

sealed class SyncSnapshot
{
    public List<SyncHistoryItem> History { get; set; } = new();
    public SyncSettings Settings { get; set; } = new();
    public long SettingsUpdatedAt { get; set; }
    public string SettingsHash { get; set; } = "";
}

static class SyncRules
{
    public static string NormalizeTheme(string? theme) =>
        string.Equals((theme ?? "").Trim(), "dark", StringComparison.OrdinalIgnoreCase) ? "dark" : "light";

    public static string NormalizeAccent(string? accent) =>
        string.Equals((accent ?? "").Trim(), "pink", StringComparison.OrdinalIgnoreCase) ? "pink" : "amber";

    public static SyncSettings NormalizeSettings(SyncSettings? settings) => new()
    {
        Theme = NormalizeTheme(settings?.Theme),
        AccentTheme = NormalizeAccent(settings?.AccentTheme),
        AutoSubtitles = settings?.AutoSubtitles ?? true,
    };

    /// <summary>与桌面 C# / Android Java 完全一致的规范字符串哈希。</summary>
    public static string HashSettings(SyncSettings? settings)
    {
        var s = NormalizeSettings(settings);
        var canonical = $"theme={s.Theme}\naccentTheme={s.AccentTheme}\nautoSubtitles={(s.AutoSubtitles ? "1" : "0")}\n";
        return Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(canonical))).ToLowerInvariant();
    }

    public static SyncSnapshot NormalizeSnapshot(SyncSnapshot? snapshot)
    {
        var history = new List<SyncHistoryItem>();
        foreach (var item in snapshot?.History ?? new List<SyncHistoryItem>())
        {
            if (item is null) continue;
            var url = (item.Url ?? "").Trim();
            if (url.Length == 0) continue;
            history.Add(new SyncHistoryItem
            {
                Url = url,
                Title = (item.Title ?? "").Trim(),
                Uploader = (item.Uploader ?? "").Trim(),
                Source = (item.Source ?? "").Trim(),
                Time = Math.Max(0, item.Time),
                Favorite = item.Favorite,
            });
        }
        var settings = NormalizeSettings(snapshot?.Settings);
        return new SyncSnapshot
        {
            History = history,
            Settings = settings,
            SettingsUpdatedAt = Math.Max(0, snapshot?.SettingsUpdatedAt ?? 0),
            SettingsHash = HashSettings(settings),
        };
    }

    public static List<SyncHistoryItem> MergeHistory(
        IEnumerable<SyncHistoryItem>? left, IEnumerable<SyncHistoryItem>? right)
    {
        var merged = new Dictionary<string, SyncHistoryItem>(StringComparer.OrdinalIgnoreCase);
        var order = new List<string>();
        void Add(SyncHistoryItem? item)
        {
            if (item is null) return;
            var url = (item.Url ?? "").Trim();
            if (url.Length == 0) return;
            var normalized = new SyncHistoryItem
            {
                Url = url,
                Title = (item.Title ?? "").Trim(),
                Uploader = (item.Uploader ?? "").Trim(),
                Source = (item.Source ?? "").Trim(),
                Time = Math.Max(0, item.Time),
                Favorite = item.Favorite,
            };
            if (!merged.TryGetValue(url, out var existing))
            {
                merged[url] = normalized;
                order.Add(url);
                return;
            }
            merged[url] = Combine(existing, normalized);
        }

        foreach (var item in left ?? Array.Empty<SyncHistoryItem>()) Add(item);
        foreach (var item in right ?? Array.Empty<SyncHistoryItem>()) Add(item);

        var list = order.Select(k => merged[k]).ToList();
        list.Sort((a, b) =>
        {
            var c = b.Time.CompareTo(a.Time);
            if (c != 0) return c;
            c = StringComparer.OrdinalIgnoreCase.Compare(a.Url, b.Url);
            if (c != 0) return c;
            return StringComparer.Ordinal.Compare(a.Url, b.Url);
        });
        return TrimHistory(list);
    }

    private static SyncHistoryItem Combine(SyncHistoryItem a, SyncHistoryItem b)
    {
        var aNewer = a.Time > b.Time;
        var bNewer = b.Time > a.Time;
        return new SyncHistoryItem
        {
            Url = CombineField(a.Url, b.Url, aNewer, bNewer),
            Title = CombineField(a.Title, b.Title, aNewer, bNewer),
            Uploader = CombineField(a.Uploader, b.Uploader, aNewer, bNewer),
            Source = CombineField(a.Source, b.Source, aNewer, bNewer),
            Time = Math.Max(a.Time, b.Time),
            Favorite = a.Favorite || b.Favorite,
        };
    }

    private static string CombineField(string? xRaw, string? yRaw, bool xNewer, bool yNewer)
    {
        var x = (xRaw ?? "").Trim();
        var y = (yRaw ?? "").Trim();
        if (xNewer && !yNewer) return x.Length > 0 ? x : y;
        if (yNewer && !xNewer) return y.Length > 0 ? y : x;
        if (x.Length == 0) return y;
        if (y.Length == 0) return x;
        return string.CompareOrdinal(x, y) >= 0 ? x : y;
    }

    public static List<SyncHistoryItem> TrimHistory(List<SyncHistoryItem> list)
    {
        const int max = 300;
        for (var i = list.Count - 1; i >= 0 && list.Count > max; i--)
            if (!list[i].Favorite) list.RemoveAt(i);
        if (list.Count > 500) list.RemoveRange(500, list.Count - 500);
        return list;
    }

    public static (SyncSettings Settings, long UpdatedAt, string Hash) MergeSettings(
        SyncSettings? left, long leftUpdatedAt, SyncSettings? right, long rightUpdatedAt)
    {
        var l = NormalizeSettings(left);
        var r = NormalizeSettings(right);
        var lh = HashSettings(l);
        var rh = HashSettings(r);
        leftUpdatedAt = Math.Max(0, leftUpdatedAt);
        rightUpdatedAt = Math.Max(0, rightUpdatedAt);
        if (lh == rh) return (l, Math.Max(leftUpdatedAt, rightUpdatedAt), lh);
        if (leftUpdatedAt > rightUpdatedAt) return (l, leftUpdatedAt, lh);
        if (rightUpdatedAt > leftUpdatedAt) return (r, rightUpdatedAt, rh);
        return string.CompareOrdinal(lh, rh) >= 0 ? (l, leftUpdatedAt, lh) : (r, rightUpdatedAt, rh);
    }

    public static SyncSnapshot MergeSnapshots(SyncSnapshot? left, SyncSnapshot? right)
    {
        var l = NormalizeSnapshot(left);
        var r = NormalizeSnapshot(right);
        var history = MergeHistory(l.History, r.History);
        var (settings, updatedAt, hash) = MergeSettings(
            l.Settings, l.SettingsUpdatedAt, r.Settings, r.SettingsUpdatedAt);
        return new SyncSnapshot
        {
            History = history,
            Settings = settings,
            SettingsUpdatedAt = updatedAt,
            SettingsHash = hash,
        };
    }
}

sealed class SyncDeviceInfo
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string Kind { get; set; } = "";
    public string Ip { get; set; } = "";
    public int Port { get; set; } = 45321;
    public bool Paired { get; set; }
}

static class SyncSigning
{
    public static string CanonicalQuery(Dictionary<string, string> qs) =>
        string.Join("&", qs
            .Where(x => !string.Equals(x.Key, "k", StringComparison.OrdinalIgnoreCase)
                     && !string.Equals(x.Key, "s", StringComparison.OrdinalIgnoreCase))
            .OrderBy(x => x.Key, StringComparer.Ordinal)
            .Select(x => $"{x.Key}={x.Value}"));

    public static string Sign(string key, string method, string path, string canonical, byte[] body)
    {
        var bodyHash = Convert.ToHexString(SHA256.HashData(body)).ToLowerInvariant();
        var data = $"{method}\n{path}\n{canonical}\n{bodyHash}";
        using var hmac = new HMACSHA256(Encoding.UTF8.GetBytes(key));
        return Convert.ToHexString(hmac.ComputeHash(Encoding.UTF8.GetBytes(data))).ToLowerInvariant();
    }
}

sealed class WebSyncManager : IDisposable
{
    private const string Token = "TBOX2026";
    private const int LanHttpPort = 45321;
    private static readonly JsonSerializerOptions SyncJsonOpts = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
    };

    private readonly WebStore _store;
    private readonly int _localPort;
    private readonly string _localId = Guid.NewGuid().ToString("N")[..10];
    private readonly string _localName;
    private readonly HttpClient _http;
    private readonly ConcurrentDictionary<string, SyncDeviceInfo> _known = new();
    private readonly ConcurrentDictionary<string, string> _sessionKeys = new();
    private readonly SemaphoreSlim _syncGate = new(1, 1);
    private readonly object _stateLock = new();
    private volatile bool _syncing;
    private volatile bool _pairing;
    private long _lastSyncAt;
    private volatile string _lastMessage = "";
    private SyncDeviceInfo? _paired;

    public WebSyncManager(WebStore store, int localPort)
    {
        _store = store;
        _localPort = localPort;
        _localName = $"{Environment.MachineName}（网页端）";
        _http = new HttpClient(new HttpClientHandler { UseProxy = false })
        {
            Timeout = TimeSpan.FromSeconds(25),
        };
    }

    public string LocalId => _localId;
    public string LocalName => _localName;
    public SyncDeviceInfo? PairedDevice { get { lock (_stateLock) return _paired; } }

    public object GetStatus(WebStore store)
    {
        SyncDeviceInfo? paired;
        lock (_stateLock) paired = _paired;
        var devices = _known.Values
            .OrderBy(d => string.Equals(d.Kind, "android", StringComparison.OrdinalIgnoreCase) ? 0 : 1)
            .ThenBy(d => d.Name)
            .Select(d => DeviceView(d, paired))
            .ToList();
        return new
        {
            enabled = store.SyncEnabled,
            syncing = _pairing || _syncing,
            local = new { id = _localId, name = _localName, ip = FindLocalIp(), port = _localPort },
            paired = paired is null ? null : DeviceView(paired, paired),
            devices,
            lastSyncAt = _lastSyncAt,
            lastMessage = _lastMessage,
        };
    }

    private static object DeviceView(SyncDeviceInfo d, SyncDeviceInfo? paired) => new
    {
        id = d.Id,
        name = d.Name,
        kind = d.Kind,
        ip = d.Ip,
        port = d.Port,
        paired = paired is not null && string.Equals(paired.Id, d.Id, StringComparison.Ordinal),
    };

    public async Task<object> DiscoverAsync(string? host, CancellationToken ct)
    {
        var found = new List<SyncDeviceInfo>();
        var localIp = FindLocalIp();
        string error = "";
        if (!string.IsNullOrWhiteSpace(host))
        {
            var d = await ProbeHostAsync(host!.Trim(), ct);
            if (d is not null) found.Add(d);
            else error = "未找到设备：请确认对方已开启互传/远控且在同一网络";
        }
        else
        {
            var targets = EnumerateSubnetHosts(localIp);
            var results = new ConcurrentBag<SyncDeviceInfo>();
            try
            {
                await Parallel.ForEachAsync(
                    targets,
                    new ParallelOptions { MaxDegreeOfParallelism = 32, CancellationToken = ct },
                    async (ip, token) =>
                    {
                        if (!await TcpAliveAsync(ip, LanHttpPort, token)) return;
                        var d = await ProbeHostAsync($"{ip}:{LanHttpPort}", token);
                        if (d is not null) results.Add(d);
                    });
            }
            catch (OperationCanceledException) { return new { devices = Array.Empty<object>(), localIp, error = "已取消" }; }
            found = results
                .GroupBy(d => d.Id)
                .Select(g => g.First())
                .OrderBy(d => string.Equals(d.Kind, "android", StringComparison.OrdinalIgnoreCase) ? 0 : 1)
                .ThenBy(d => d.Name)
                .ToList();
            if (found.Count == 0) error = "未发现附近设备，可手动输入对方 IP";
        }
        SyncDeviceInfo? paired;
        lock (_stateLock) paired = _paired;
        return new
        {
            devices = found.Select(d => DeviceView(d, paired)).ToList(),
            localIp,
            error,
        };
    }

    public async Task<SyncDeviceInfo?> ResolveDeviceAsync(string? deviceId, string? host, CancellationToken ct)
    {
        if (!string.IsNullOrWhiteSpace(deviceId))
        {
            if (_known.TryGetValue(deviceId!.Trim(), out var known)) return known;
            SyncDeviceInfo? paired;
            lock (_stateLock) paired = _paired;
            if (paired is not null && string.Equals(paired.Id, deviceId.Trim(), StringComparison.Ordinal))
                return paired;
            return null;
        }
        if (!string.IsNullOrWhiteSpace(host))
            return await ProbeHostAsync(host!.Trim(), ct);
        lock (_stateLock) return _paired;
    }

    public async Task<(bool Ok, string Message)> PairAndSyncAsync(SyncDeviceInfo dev, CancellationToken ct)
    {
        if (_pairing || _syncing) return (false, "正在同步，请稍候…");
        if (string.IsNullOrEmpty(dev.Id)) return (false, "设备信息无效");
        _pairing = true;
        try
        {
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
            timeout.CancelAfter(TimeSpan.FromSeconds(70));
            var token = timeout.Token;
            var localIp = await LocalIpForPeerAsync(dev, token);
            var pairParams = new Dictionary<string, string>
            {
                ["dn"] = _localName,
                ["t"] = "web",
                ["p"] = _localPort.ToString(),
                ["ip"] = localIp,
            };
            var sent = false;
            for (var i = 0; i < 3; i++)
            {
                string r = "";
                try
                {
                    var url = SignedUrl(dev, "/pair", pairParams, "GET", null, bootstrap: true);
                    r = (await _http.GetStringAsync(url, token)).Trim();
                }
                catch (OperationCanceledException) { throw; }
                catch { }
                if (r.StartsWith("ok:", StringComparison.Ordinal))
                {
                    _sessionKeys[dev.Id] = r[3..].Trim();
                    sent = true;
                    break;
                }
                if (r is "ok" or "wait") { sent = true; break; }
                try { await Task.Delay(500, token); } catch { break; }
            }
            if (!sent) return (false, "连接申请发送失败：请确认对方在线且已开启互传/远控");

            var paired = false;
            string? pairError = null;
            var okWithoutKey = 0;
            while (!token.IsCancellationRequested)
            {
                string r;
                try
                {
                    var url = SignedUrl(dev, "/pair-result", null, "GET", null, bootstrap: true);
                    r = (await _http.GetStringAsync(url, token)).Trim();
                }
                catch (OperationCanceledException) { break; }
                catch
                {
                    try { await Task.Delay(1000, token); } catch { break; }
                    continue;
                }
                if (r.StartsWith("ok:", StringComparison.Ordinal))
                {
                    _sessionKeys[dev.Id] = r[3..].Trim();
                    paired = true;
                    break;
                }
                if (r == "no")
                {
                    pairError = "对方拒绝了连接申请";
                    break;
                }
                if (r == "ok")
                {
                    if (++okWithoutKey >= 3 && _sessionKeys.ContainsKey(dev.Id))
                    {
                        paired = true;
                        break;
                    }
                }
                try { await Task.Delay(1000, token); } catch { break; }
            }
            if (!paired)
                return (false, pairError ?? (ct.IsCancellationRequested
                    ? "已取消" : "等待对方确认超时，请确认对方已同意连接申请"));
            if (!_sessionKeys.ContainsKey(dev.Id))
                return (false, "配对未返回会话密钥，请重新发起配对");
            lock (_stateLock)
            {
                dev.Paired = true;
                _paired = dev;
                _lastMessage = "已配对，正在同步…";
            }
            _pairing = false;
            return await SyncWithDeviceAsync(dev, false, ct);
        }
        finally
        {
            _pairing = false;
        }
    }

    public async Task<(bool Ok, string Message)> SyncWithDeviceAsync(
        SyncDeviceInfo dev, bool manual, CancellationToken ct)
    {
        if (!_store.SyncEnabled) return (false, "同步已关闭，请先在设置中开启");
        if (string.IsNullOrEmpty(dev.Id) || !_sessionKeys.ContainsKey(dev.Id))
            return (false, "尚未与该设备配对，请先发起配对");
        if (!_syncGate.Wait(0)) return (false, "正在同步，请稍候…");
        _syncing = true;
        try
        {
            using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            cts.CancelAfter(TimeSpan.FromSeconds(20));
            var local = _store.CreateSyncSnapshot();
            var body = JsonSerializer.SerializeToUtf8Bytes(local, SyncJsonOpts);
            var url = SignedUrl(dev, "/sync", null, "POST", body, bootstrap: false);
            using var content = new ByteArrayContent(body);
            content.Headers.ContentType = new System.Net.Http.Headers.MediaTypeHeaderValue("application/json");
            using var resp = await _http.PostAsync(url, content, cts.Token);
            var text = await resp.Content.ReadAsStringAsync(cts.Token);
            if (!resp.IsSuccessStatusCode)
            {
                var msg = (int)resp.StatusCode == 403
                    ? "对方未开启同步或连接已断开，请重新配对"
                    : $"同步失败（HTTP {(int)resp.StatusCode}）";
                _lastMessage = msg;
                return (false, msg);
            }
            var merged = JsonSerializer.Deserialize<SyncSnapshot>(text, SyncJsonOpts);
            if (merged is null) return (false, "对方返回的同步数据无效");
            _store.ApplyMergedSyncSnapshot(merged);
            _lastSyncAt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            var count = merged.History?.Count ?? 0;
            var fav = merged.History?.Count(h => h.Favorite) ?? 0;
            var message = $"已同步 {count} 条历史" + (fav > 0 ? $"，{fav} 条收藏" : "");
            _lastMessage = message;
            lock (_stateLock)
            {
                dev.Paired = true;
                _paired = dev;
            }
            return (true, message);
        }
        catch (OperationCanceledException)
        {
            var msg = "同步超时，请重试";
            _lastMessage = msg;
            return (false, msg);
        }
        catch (Exception ex)
        {
            var msg = "同步失败：" + ex.Message;
            _lastMessage = msg;
            return (false, msg);
        }
        finally
        {
            _syncing = false;
            _syncGate.Release();
        }
    }

    public async Task UnpairAsync(CancellationToken ct)
    {
        SyncDeviceInfo? dev;
        lock (_stateLock)
        {
            dev = _paired;
            _paired = null;
            _lastMessage = "";
        }
        if (dev is null) return;
        if (_sessionKeys.TryRemove(dev.Id, out var key))
        {
            try
            {
                using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                cts.CancelAfter(1500);
                var url = SignedUrl(dev, "/unpair", null, "GET", null, bootstrap: false, keyOverride: key);
                await _http.GetStringAsync(url, cts.Token);
            }
            catch { }
        }
    }

    private string SignedUrl(SyncDeviceInfo dev, string path, Dictionary<string, string>? extra,
        string method, byte[]? body, bool bootstrap, string? keyOverride = null)
    {
        var q = extra is null ? new Dictionary<string, string>() : new Dictionary<string, string>(extra);
        q["id"] = _localId;
        q["n"] = Guid.NewGuid().ToString("N");
        q["v"] = "2";
        var key = keyOverride
            ?? (bootstrap ? Token
                : _sessionKeys.TryGetValue(dev.Id, out var sk) ? sk : null);
        if (string.IsNullOrEmpty(key)) throw new InvalidOperationException("no session key");
        var canonical = SyncSigning.CanonicalQuery(q);
        q["s"] = SyncSigning.Sign(key, method, path, canonical, body ?? Array.Empty<byte>());
        var query = string.Join("&", q.Select(kv =>
            $"{Uri.EscapeDataString(kv.Key)}={Uri.EscapeDataString(kv.Value ?? "")}"));
        return $"http://{dev.Ip.Trim()}:{dev.Port}{path}?k={Token}&{query}";
    }

    private async Task<SyncDeviceInfo?> ProbeHostAsync(string hostInput, CancellationToken ct)
    {
        if (!TryParseHost(hostInput, out var host, out var port)) return null;
        try
        {
            var stub = new SyncDeviceInfo { Id = "", Ip = host, Port = port };
            var url = SignedUrl(stub, "/hello",
                new Dictionary<string, string> { ["full"] = "1", ["probe"] = "1" },
                "GET", null, bootstrap: true);
            using var reqCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            reqCts.CancelAfter(1500);
            using var resp = await _http.GetAsync(url, reqCts.Token);
            if (!resp.IsSuccessStatusCode) return null;
            var text = (await resp.Content.ReadAsStringAsync(reqCts.Token)).Trim();
            if (!text.StartsWith('{')) return null;
            using var doc = JsonDocument.Parse(text);
            var root = doc.RootElement;
            string S(string key) => root.TryGetProperty(key, out var el) && el.ValueKind == JsonValueKind.String
                ? el.GetString() ?? "" : "";
            var id = S("id");
            if (string.IsNullOrEmpty(id) || id == _localId) return null;
            var name = S("n");
            if (string.IsNullOrEmpty(name)) name = "设备";
            var kind = S("t");
            if (string.IsNullOrEmpty(kind)) kind = "pc";
            var reportedPort = root.TryGetProperty("p", out var pEl) && pEl.TryGetInt32(out var pv) && pv > 0 && pv < 65536
                ? pv : port;
            var dev = new SyncDeviceInfo { Id = id, Name = name, Kind = kind, Ip = host, Port = reportedPort };
            _known[id] = dev;
            return dev;
        }
        catch
        {
            return null;
        }
    }

    private static bool TryParseHost(string input, out string host, out int port)
    {
        host = "";
        port = LanHttpPort;
        var raw = (input ?? "").Trim();
        if (raw.Length == 0) return false;
        if (raw.Contains("://"))
        {
            if (!Uri.TryCreate(raw, UriKind.Absolute, out var uri)) return false;
            host = uri.Host;
            if (uri.Port > 0) port = uri.Port;
            return host.Length > 0;
        }
        // 去掉路径/空白，支持 "192.168.1.5"、"192.168.1.5:45321"
        raw = raw.Split('/')[0].Trim();
        var colon = raw.LastIndexOf(':');
        if (colon > 0 && raw.IndexOf(':') == colon)
        {
            var maybePort = raw[(colon + 1)..];
            if (int.TryParse(maybePort, out var p) && p > 0 && p < 65536)
            {
                raw = raw[..colon];
                port = p;
            }
        }
        host = raw.Trim('[', ']');
        return host.Length > 0 && !host.Any(char.IsWhiteSpace);
    }

    private static async Task<bool> TcpAliveAsync(string ip, int port, CancellationToken ct)
    {
        try
        {
            using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            cts.CancelAfter(280);
            using var tcp = new TcpClient();
            await tcp.ConnectAsync(ip, port, cts.Token);
            return true;
        }
        catch { return false; }
    }

    private async Task<string> LocalIpForPeerAsync(SyncDeviceInfo dev, CancellationToken ct)
    {
        try
        {
            using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            cts.CancelAfter(800);
            using var tcp = new TcpClient();
            await tcp.ConnectAsync(dev.Ip, dev.Port, cts.Token);
            if (tcp.Client.LocalEndPoint is IPEndPoint ep &&
                ep.Address.AddressFamily == AddressFamily.InterNetwork)
                return ep.Address.ToString();
        }
        catch { }
        return FindLocalIp();
    }

    private static IEnumerable<string> EnumerateSubnetHosts(string localIp)
    {
        var prefixes = new HashSet<string>();
        foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (ni.OperationalStatus != OperationalStatus.Up) continue;
            if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
            foreach (var ua in ni.GetIPProperties().UnicastAddresses)
            {
                if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                if (!IsPrivateIpv4(ua.Address)) continue;
                var parts = ua.Address.ToString().Split('.');
                if (parts.Length == 4) prefixes.Add($"{parts[0]}.{parts[1]}.{parts[2]}");
                if (prefixes.Count >= 4) break;
            }
            if (prefixes.Count >= 4) break;
        }
        if (prefixes.Count == 0)
        {
            var parts = localIp.Split('.');
            if (parts.Length == 4 && localIp != "127.0.0.1") prefixes.Add($"{parts[0]}.{parts[1]}.{parts[2]}");
        }
        var seen = new HashSet<string>();
        foreach (var prefix in prefixes)
        {
            for (var i = 1; i < 255; i++)
            {
                var ip = $"{prefix}.{i}";
                if (ip == localIp) continue;
                if (seen.Add(ip)) yield return ip;
            }
        }
    }

    private static bool IsPrivateIpv4(IPAddress address)
    {
        var b = address.GetAddressBytes();
        if (b.Length != 4) return false;
        if (b[0] == 10) return true;
        if (b[0] == 172 && b[1] >= 16 && b[1] <= 31) return true;
        if (b[0] == 192 && b[1] == 168) return true;
        return false;
    }

    public static string FindLocalIp()
    {
        string? fallback = null;
        foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (ni.OperationalStatus != OperationalStatus.Up) continue;
            if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
            foreach (var ua in ni.GetIPProperties().UnicastAddresses)
            {
                if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                var ip = ua.Address.ToString();
                if (ip.StartsWith("169.254.") || ip == "127.0.0.1") continue;
                fallback ??= ip;
                if (IsPrivateIpv4(ua.Address) && ip.StartsWith("192.168.")) return ip;
                if (IsPrivateIpv4(ua.Address) && fallback.StartsWith("169.254.")) fallback = ip;
            }
        }
        return fallback ?? "127.0.0.1";
    }

    public void Dispose()
    {
        _http.Dispose();
        _syncGate.Dispose();
    }
}
