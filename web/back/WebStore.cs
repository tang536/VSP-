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

partial class WebStore
{
    private sealed class StoreDto
    {
        public List<HistoryEntry> History { get; set; } = new();
        public int MaxConcurrentDownloads { get; set; } = 2;
        public bool AutoSubtitles { get; set; } = true;
        public string Theme { get; set; } = "dark";
        public string AccentTheme { get; set; } = "amber";
        // 本机同步开关与安全设置变更时间/哈希（都不属于同步快照里的本机私有项）。
        public bool SyncEnabled { get; set; } = true;
        public long SettingsUpdatedAt { get; set; }
        public string SettingsHash { get; set; } = "";
        public string ProxyUrl { get; set; } = "";
        public List<SubscriptionEntry> Subscriptions { get; set; } = new();
        public List<ScheduledDownloadEntry> ScheduledDownloads { get; set; } = new();
        // 通知 / RSS / API 令牌等本机自动化配置，不参与跨设备同步。
        public string NotifyKind { get; set; } = "off";
        public string NotifyUrl { get; set; } = "";
        public bool FeedEnabled { get; set; }
        public string FeedToken { get; set; } = "";
        public List<FeedItem> FeedItems { get; set; } = new();
        public List<ApiTokenEntry> ApiTokens { get; set; } = new();
        public long LastNotifyAt { get; set; }
        public string LastNotifyError { get; set; } = "";
    }

    private static readonly JsonSerializerOptions JsonOpts = new()
    {
        WriteIndented = true,
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
    };

    private readonly object _gate = new();
    private readonly string _dir;
    private readonly string _file;
    private StoreDto _data;

    public string DataDir => _dir;

    public WebStore(string dir)
    {
        _dir = dir;
        _file = Path.Combine(dir, "web-settings.json");
        _data = Load();
        _data.History ??= new List<HistoryEntry>();
        _data.Subscriptions ??= new List<SubscriptionEntry>();
        _data.ScheduledDownloads ??= new List<ScheduledDownloadEntry>();
        _data.ProxyUrl = NormalizeStoredProxy(_data.ProxyUrl);
        NormalizeSubscriptionsLocked();
        NormalizeAutomationLocked();
        _data.MaxConcurrentDownloads = Math.Clamp(_data.MaxConcurrentDownloads, 1, 6);
        _data.Theme = SyncRules.NormalizeTheme(_data.Theme);
        _data.AccentTheme = SyncRules.NormalizeAccent(_data.AccentTheme);
        _data.SettingsHash ??= "";
        if (_data.SettingsHash.Length == 0)
        {
            _data.SettingsHash = SafeHashLocked();
            SaveLocked();
        }
    }

    private StoreDto Load()
    {
        try
        {
            if (File.Exists(_file))
                return JsonSerializer.Deserialize<StoreDto>(File.ReadAllText(_file), JsonOpts) ?? new StoreDto();
        }
        catch { }
        return new StoreDto();
    }

    private void SaveLocked()
    {
        try
        {
            Directory.CreateDirectory(_dir);
            var tmp = _file + ".tmp";
            File.WriteAllText(tmp, JsonSerializer.Serialize(_data, JsonOpts));
            File.Move(tmp, _file, true);
        }
        catch { }
    }

    public bool AutoSubtitles
    {
        get { lock (_gate) return _data.AutoSubtitles; }
        set
        {
            lock (_gate)
            {
                var before = SafeHashLocked();
                _data.AutoSubtitles = value;
                TouchSettingsLocked(before);
                SaveLocked();
            }
        }
    }

    public string Theme
    {
        get { lock (_gate) return SyncRules.NormalizeTheme(_data.Theme); }
        set
        {
            lock (_gate)
            {
                var before = SafeHashLocked();
                _data.Theme = SyncRules.NormalizeTheme(value);
                TouchSettingsLocked(before);
                SaveLocked();
            }
        }
    }

    public string AccentTheme
    {
        get { lock (_gate) return SyncRules.NormalizeAccent(_data.AccentTheme); }
        set
        {
            lock (_gate)
            {
                var before = SafeHashLocked();
                _data.AccentTheme = SyncRules.NormalizeAccent(value);
                TouchSettingsLocked(before);
                SaveLocked();
            }
        }
    }

    /// <summary>本机是否参与跨设备同步（只存本机，不进入同步快照）。</summary>
    public bool SyncEnabled
    {
        get { lock (_gate) return _data.SyncEnabled; }
        set { lock (_gate) { _data.SyncEnabled = value; SaveLocked(); } }
    }

    public long SettingsUpdatedAt
    {
        get { lock (_gate) return Math.Max(0, _data.SettingsUpdatedAt); }
    }

    public string SettingsHash
    {
        get { lock (_gate) return SafeHashLocked(); }
    }

    public int MaxConcurrentDownloads
    {
        get { lock (_gate) return Math.Clamp(_data.MaxConcurrentDownloads, 1, 6); }
        set
        {
            lock (_gate)
            {
                _data.MaxConcurrentDownloads = Math.Clamp(value, 1, 6);
                SaveLocked();
            }
        }
    }

    public List<HistoryEntry> GetHistory()
    {
        lock (_gate)
        {
            return _data.History.Select(h => new HistoryEntry
            {
                Url = h.Url, Title = h.Title, Uploader = h.Uploader,
                Source = h.Source, Time = h.Time, Favorite = h.Favorite,
            }).ToList();
        }
    }

    public void AddHistory(string url, string title, string uploader, string source)
    {
        if (string.IsNullOrWhiteSpace(url)) return;
        url = url.Trim();
        lock (_gate)
        {
            var previous = _data.History.FirstOrDefault(h =>
                string.Equals(h.Url, url, StringComparison.OrdinalIgnoreCase));
            var favorite = previous?.Favorite == true;
            if (previous is not null) _data.History.Remove(previous);
            _data.History.Insert(0, new HistoryEntry
            {
                Url = url,
                Title = string.IsNullOrWhiteSpace(title) ? previous?.Title ?? "" : title.Trim(),
                Uploader = string.IsNullOrWhiteSpace(uploader) ? previous?.Uploader ?? "" : uploader.Trim(),
                Source = string.IsNullOrWhiteSpace(source) ? previous?.Source ?? "" : source.Trim(),
                Time = DateTime.Now,
                Favorite = favorite,
            });
            TrimHistoryLocked();
            SaveLocked();
        }
    }

    private void TrimHistoryLocked()
    {
        const int max = 300;
        for (var i = _data.History.Count - 1; i >= 0 && _data.History.Count > max; i--)
            if (!_data.History[i].Favorite) _data.History.RemoveAt(i);
        if (_data.History.Count > 500)
            _data.History.RemoveRange(500, _data.History.Count - 500);
    }

    public bool ToggleFavorite(string url)
    {
        if (string.IsNullOrWhiteSpace(url)) return false;
        lock (_gate)
        {
            var entry = _data.History.FirstOrDefault(h =>
                string.Equals(h.Url, url, StringComparison.OrdinalIgnoreCase));
            if (entry is null) return false;
            entry.Favorite = !entry.Favorite;
            SaveLocked();
            return entry.Favorite;
        }
    }

    public void RemoveHistory(string url)
    {
        if (string.IsNullOrWhiteSpace(url)) return;
        lock (_gate)
        {
            _data.History.RemoveAll(h => string.Equals(h.Url, url, StringComparison.OrdinalIgnoreCase));
            SaveLocked();
        }
    }

    public void ClearHistory()
    {
        lock (_gate)
        {
            _data.History.Clear();
            SaveLocked();
        }
    }

    public void ClearUnfavorited()
    {
        lock (_gate)
        {
            _data.History.RemoveAll(h => !h.Favorite);
            SaveLocked();
        }
    }

    // ---------------- 跨设备同步 ----------------

    private SyncSettings SafeSettingsLocked() => SyncRules.NormalizeSettings(new SyncSettings
    {
        Theme = _data.Theme,
        AccentTheme = _data.AccentTheme,
        AutoSubtitles = _data.AutoSubtitles,
    });

    private string SafeHashLocked() => SyncRules.HashSettings(SafeSettingsLocked());

    /// <summary>安全设置真的发生变化时才推进同步时间戳；应用同步结果时直接写字段。</summary>
    private void TouchSettingsLocked(string previousHash)
    {
        var hash = SafeHashLocked();
        if (string.Equals(hash, previousHash, StringComparison.Ordinal)) return;
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        _data.SettingsUpdatedAt = Math.Max(now, _data.SettingsUpdatedAt + 1);
        _data.SettingsHash = hash;
    }

    private SyncSnapshot CreateSyncSnapshotLocked()
    {
        var settings = SafeSettingsLocked();
        return new SyncSnapshot
        {
            History = _data.History.Select(h => new SyncHistoryItem
            {
                Url = h.Url,
                Title = h.Title,
                Uploader = h.Uploader,
                Source = h.Source,
                Time = new DateTimeOffset(h.Time).ToUnixTimeMilliseconds(),
                Favorite = h.Favorite,
            }).ToList(),
            Settings = settings,
            SettingsUpdatedAt = Math.Max(0, _data.SettingsUpdatedAt),
            SettingsHash = SyncRules.HashSettings(settings),
        };
    }

    public SyncSnapshot CreateSyncSnapshot()
    {
        lock (_gate) return CreateSyncSnapshotLocked();
    }

    /// <summary>对端通过 /sync 推送快照时（或本机主动同步前）合并并落盘；未开启返回 null。</summary>
    public SyncSnapshot? MergeSyncSnapshot(SyncSnapshot? remote)
    {
        if (remote is null) return null;
        lock (_gate)
        {
            if (!_data.SyncEnabled) return null;
            var local = CreateSyncSnapshotLocked();
            var merged = SyncRules.MergeSnapshots(local, remote);
            ApplyMergedLocked(merged);
            SaveLocked();
            return merged;
        }
    }

    /// <summary>应用对端返回的合并结果：不推进设置时间戳，直接采用合并后的状态。</summary>
    public void ApplyMergedSyncSnapshot(SyncSnapshot? snapshot)
    {
        if (snapshot is null) return;
        lock (_gate)
        {
            var merged = SyncRules.MergeSnapshots(snapshot, snapshot);
            ApplyMergedLocked(merged);
            SaveLocked();
        }
    }

    private void ApplyMergedLocked(SyncSnapshot merged)
    {
        _data.History = merged.History.Select(h => new HistoryEntry
        {
            Url = h.Url,
            Title = h.Title,
            Uploader = h.Uploader,
            Source = h.Source,
            Time = DateTimeOffset.FromUnixTimeMilliseconds(Math.Max(0, h.Time)).LocalDateTime,
            Favorite = h.Favorite,
        }).ToList();
        _data.Theme = SyncRules.NormalizeTheme(merged.Settings.Theme);
        _data.AccentTheme = SyncRules.NormalizeAccent(merged.Settings.AccentTheme);
        _data.AutoSubtitles = merged.Settings.AutoSubtitles;
        _data.SettingsUpdatedAt = Math.Max(0, merged.SettingsUpdatedAt);
        _data.SettingsHash = string.IsNullOrWhiteSpace(merged.SettingsHash)
            ? SafeHashLocked() : merged.SettingsHash;
    }

    public string ToCsv()
    {
        var entries = GetHistory();
        var sb = new StringBuilder();
        sb.AppendLine("标题,链接,作者,站点,解析时间,收藏");
        foreach (var entry in entries)
        {
            var fields = new[]
            {
                entry.Title, entry.Url, entry.Uploader, entry.Source,
                entry.Time.ToString("yyyy-MM-dd HH:mm:ss"), entry.Favorite ? "是" : "否",
            };
            sb.AppendLine(string.Join(',', fields.Select(Field)));
        }
        return sb.ToString();
    }

    private static string Field(string? value)
    {
        value ??= "";
        return value.Contains(',') || value.Contains('"') || value.Contains('\n') || value.Contains('\r')
            ? "\"" + value.Replace("\"", "\"\"") + "\"" : value;
    }
}
