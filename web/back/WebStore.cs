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
        public string NameTemplate { get; set; } = "{title} [{quality}]";
        public int ParseTtlSeconds { get; set; } = 600;
        public int SubtitleDelayMs { get; set; } = 0;
        public int SubtitleFontScalePct { get; set; } = 100;
        public bool SubtitleStroke { get; set; } = true;
        public bool SubtitleBg { get; set; } = true;
        public int SubtitleBottomPct { get; set; } = 46;
        public int QueueMode { get; set; } = 0;
        // 下载完成后处理（仅本机生效，归档目录属于本机路径，不参与跨设备同步）。
        public string PostArchiveDir { get; set; } = "";
        public bool PostConvertAudio { get; set; }
        public bool PostExtractCover { get; set; }
        public bool PostWriteNfo { get; set; }
        public bool PostWriteM3u { get; set; }
        public bool PostCleanupTemp { get; set; }
        public List<SyncProgressItem> Progress { get; set; } = new();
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
        _data.Progress ??= new List<SyncProgressItem>();
        _data.Subscriptions ??= new List<SubscriptionEntry>();
        _data.ScheduledDownloads ??= new List<ScheduledDownloadEntry>();
        _data.ProxyUrl = NormalizeStoredProxy(_data.ProxyUrl);
        NormalizeSubscriptionsLocked();
        NormalizeAutomationLocked();
        _data.MaxConcurrentDownloads = Math.Clamp(_data.MaxConcurrentDownloads, 1, 6);
        _data.Theme = SyncRules.NormalizeTheme(_data.Theme);
        _data.AccentTheme = SyncRules.NormalizeAccent(_data.AccentTheme);
        _data.PostArchiveDir = (_data.PostArchiveDir ?? "").Trim();
        if (_data.PostArchiveDir.Length > 512) _data.PostArchiveDir = _data.PostArchiveDir[..512];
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


    public string NameTemplate
    {
        get { lock (_gate) return _data.NameTemplate ?? ""; }
        set
        {
            lock (_gate)
            {
                var before = SafeHashLocked();
                _data.NameTemplate = value ?? "";
                TouchSettingsLocked(before);
                SaveLocked();
            }
        }
    }

    public int ParseTtlSeconds
    {
        get { lock (_gate) return Math.Clamp(_data.ParseTtlSeconds, 0, 86400); }
        set
        {
            lock (_gate)
            {
                var before = SafeHashLocked();
                _data.ParseTtlSeconds = Math.Clamp(value, 0, 86400);
                TouchSettingsLocked(before);
                SaveLocked();
            }
        }
    }

    public int SubtitleDelayMs
    {
        get { lock (_gate) return Math.Clamp(_data.SubtitleDelayMs, -30000, 30000); }
        set
        {
            lock (_gate)
            {
                var before = SafeHashLocked();
                _data.SubtitleDelayMs = Math.Clamp(value, -30000, 30000);
                TouchSettingsLocked(before);
                SaveLocked();
            }
        }
    }

    public int SubtitleFontScalePct
    {
        get { lock (_gate) return Math.Clamp(_data.SubtitleFontScalePct, 70, 180); }
        set
        {
            lock (_gate)
            {
                var before = SafeHashLocked();
                _data.SubtitleFontScalePct = Math.Clamp(value, 70, 180);
                TouchSettingsLocked(before);
                SaveLocked();
            }
        }
    }

    public bool SubtitleStroke
    {
        get { lock (_gate) return _data.SubtitleStroke; }
        set
        {
            lock (_gate)
            {
                var before = SafeHashLocked();
                _data.SubtitleStroke = value;
                TouchSettingsLocked(before);
                SaveLocked();
            }
        }
    }

    public bool SubtitleBg
    {
        get { lock (_gate) return _data.SubtitleBg; }
        set
        {
            lock (_gate)
            {
                var before = SafeHashLocked();
                _data.SubtitleBg = value;
                TouchSettingsLocked(before);
                SaveLocked();
            }
        }
    }

    public int SubtitleBottomPct
    {
        get { lock (_gate) return Math.Clamp(_data.SubtitleBottomPct, 0, 100); }
        set
        {
            lock (_gate)
            {
                var before = SafeHashLocked();
                _data.SubtitleBottomPct = Math.Clamp(value, 0, 100);
                TouchSettingsLocked(before);
                SaveLocked();
            }
        }
    }

    public int QueueMode
    {
        get { lock (_gate) return Math.Clamp(_data.QueueMode, 0, 2); }
        set
        {
            lock (_gate)
            {
                var before = SafeHashLocked();
                _data.QueueMode = Math.Clamp(value, 0, 2);
                TouchSettingsLocked(before);
                SaveLocked();
            }
        }
    }

    public string PostArchiveDir
    {
        get { lock (_gate) return (_data.PostArchiveDir ?? "").Trim(); }
        set
        {
            lock (_gate)
            {
                var s = (value ?? "").Trim();
                if (s.Length > 512) s = s[..512];
                _data.PostArchiveDir = s;
                SaveLocked();
            }
        }
    }

    public bool PostConvertAudio
    {
        get { lock (_gate) return _data.PostConvertAudio; }
        set { lock (_gate) { _data.PostConvertAudio = value; SaveLocked(); } }
    }

    public bool PostExtractCover
    {
        get { lock (_gate) return _data.PostExtractCover; }
        set { lock (_gate) { _data.PostExtractCover = value; SaveLocked(); } }
    }

    public bool PostWriteNfo
    {
        get { lock (_gate) return _data.PostWriteNfo; }
        set { lock (_gate) { _data.PostWriteNfo = value; SaveLocked(); } }
    }

    public bool PostWriteM3u
    {
        get { lock (_gate) return _data.PostWriteM3u; }
        set { lock (_gate) { _data.PostWriteM3u = value; SaveLocked(); } }
    }

    public bool PostCleanupTemp
    {
        get { lock (_gate) return _data.PostCleanupTemp; }
        set { lock (_gate) { _data.PostCleanupTemp = value; SaveLocked(); } }
    }

    public bool PostprocessEnabled
    {
        get
        {
            lock (_gate)
            {
                return (_data.PostArchiveDir ?? "").Trim().Length > 0
                    || _data.PostConvertAudio || _data.PostExtractCover
                    || _data.PostWriteNfo || _data.PostWriteM3u || _data.PostCleanupTemp;
            }
        }
    }

    /// <summary>传给 vsp.py postprocess_media 的选项对象（键名与 Python 引擎一致）。</summary>
    public Dictionary<string, object?> BuildPostprocessOptions()
    {
        lock (_gate)
        {
            return new Dictionary<string, object?>
            {
                ["archiveDir"] = (_data.PostArchiveDir ?? "").Trim(),
                ["convertAudio"] = _data.PostConvertAudio,
                ["extractCover"] = _data.PostExtractCover,
                ["writeNfo"] = _data.PostWriteNfo,
                ["writeM3u"] = _data.PostWriteM3u,
                ["cleanupTemp"] = _data.PostCleanupTemp,
            };
        }
    }

    public List<SyncProgressItem> GetProgress()
    {
        lock (_gate) return SyncRules.MergeProgress(_data.Progress, null);
    }

    public void SaveProgress(string key, long positionMs, long durationMs, string title)
    {
        key = (key ?? "").Trim();
        if (key.Length == 0) return;
        if (key.Length > 2048) key = key[..2048];
        lock (_gate)
        {
            var items = SyncRules.MergeProgress(_data.Progress, null);
            items.RemoveAll(x => string.Equals(x.Key, key, StringComparison.Ordinal));
            if (positionMs > 0)
            {
                items.Add(new SyncProgressItem
                {
                    Key = key,
                    PositionMs = Math.Max(0, positionMs),
                    DurationMs = Math.Max(0, durationMs),
                    Title = title ?? "",
                    UpdatedAt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                });
            }
            _data.Progress = SyncRules.MergeProgress(items, null);
            SaveLocked();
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
        NameTemplate = _data.NameTemplate,
        ParseTtlSeconds = _data.ParseTtlSeconds,
        SubtitleDelayMs = _data.SubtitleDelayMs,
        SubtitleFontScalePct = _data.SubtitleFontScalePct,
        SubtitleStroke = _data.SubtitleStroke,
        SubtitleBg = _data.SubtitleBg,
        SubtitleBottomPct = _data.SubtitleBottomPct,
        QueueMode = _data.QueueMode,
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
            Progress = SyncRules.MergeProgress(_data.Progress, null),
        };
    }

    /// <summary>Web 端订阅 / 定时以 WebStore 为准，规则暂无本机编辑入口，只随同步透传。</summary>
    private void AttachAutomationDefinitionsLocked(SyncSnapshot snapshot)
    {
        snapshot.Subscriptions = SyncRules.MergeSubscriptions(
            _data.Subscriptions.Select(s => new SyncSubscriptionItem
            {
                Url = s.Url,
                Title = s.Title,
                Kind = s.Kind,
                IntervalMinutes = s.IntervalMinutes,
                Enabled = s.Enabled,
                CreatedAt = s.CreatedAt,
                UpdatedAt = s.UpdatedAt,
            }), null);
        snapshot.Schedules = SyncRules.MergeSchedules(
            _data.ScheduledDownloads
                .Where(s => s.Status is "pending" or "queued")
                .Select(s => new SyncScheduleItem
                {
                    Url = s.Url,
                    Title = s.Title,
                    Kind = s.Kind,
                    RunAt = s.RunAt,
                    CreatedAt = s.CreatedAt,
                    Cron = s.Cron,
                    Timezone = s.Timezone,
                    UpdatedAt = s.UpdatedAt,
                }), null);
        snapshot.Rules = [];
    }

    private void ApplySubscriptionDefinitionsLocked(IEnumerable<SyncSubscriptionItem>? items)
    {
        var merged = SyncRules.MergeSubscriptions(items, null);
        var existing = new Dictionary<string, SubscriptionEntry>(StringComparer.Ordinal);
        foreach (var entry in _data.Subscriptions)
            existing[SyncRules.AsciiLower(entry.Url)] = entry;
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var next = new List<SubscriptionEntry>(merged.Count);
        foreach (var item in merged)
        {
            var key = SyncRules.AsciiLower(item.Url);
            if (existing.TryGetValue(key, out var entry))
            {
                entry.Url = item.Url;
                entry.Title = item.Title;
                entry.Kind = item.Kind;
                entry.IntervalMinutes = item.IntervalMinutes;
                entry.Enabled = item.Enabled;
                if (item.CreatedAt > 0) entry.CreatedAt = item.CreatedAt;
                entry.UpdatedAt = Math.Max(entry.UpdatedAt, item.UpdatedAt);
                if (!entry.Enabled) entry.NextRunAt = 0;
                else if (entry.NextRunAt <= 0) entry.NextRunAt = now + entry.IntervalMinutes * 60000L;
                else entry.NextRunAt = Math.Min(entry.NextRunAt, now + entry.IntervalMinutes * 60000L);
                next.Add(entry);
            }
            else
            {
                var created = item.CreatedAt > 0 ? item.CreatedAt : now;
                next.Add(new SubscriptionEntry
                {
                    Id = NewShortId(),
                    Url = item.Url,
                    Title = item.Title,
                    Kind = item.Kind,
                    SaveDir = "",
                    IntervalMinutes = item.IntervalMinutes,
                    Enabled = item.Enabled,
                    CreatedAt = created,
                    UpdatedAt = Math.Max(created, item.UpdatedAt),
                    NextRunAt = item.Enabled ? Math.Max(now, created) + item.IntervalMinutes * 60000L : 0,
                    LastStatus = "",
                    LastError = "",
                    LastAdded = 0,
                    SeenUrls = new List<string>(),
                });
            }
        }
        _data.Subscriptions = next;
    }

    private void ApplyScheduleDefinitionsLocked(IEnumerable<SyncScheduleItem>? items)
    {
        var merged = SyncRules.MergeSchedules(items, null);
        var active = _data.ScheduledDownloads.Where(s => s.Status is "pending" or "queued").ToList();
        var existing = new Dictionary<string, ScheduledDownloadEntry>(StringComparer.Ordinal);
        foreach (var entry in active)
        {
            var key = SyncRules.ScheduleKey(new SyncScheduleItem
            {
                Url = entry.Url,
                Kind = entry.Kind,
                RunAt = entry.RunAt,
                Cron = entry.Cron,
                Timezone = entry.Timezone,
            });
            existing[key] = entry;
        }
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var next = new List<ScheduledDownloadEntry>(merged.Count);
        foreach (var item in merged)
        {
            var key = SyncRules.ScheduleKey(item);
            if (existing.TryGetValue(key, out var entry))
            {
                entry.Url = item.Url;
                entry.Title = item.Title;
                entry.Kind = item.Kind;
                entry.RunAt = item.RunAt;
                if (item.CreatedAt > 0) entry.CreatedAt = item.CreatedAt;
                entry.UpdatedAt = Math.Max(entry.UpdatedAt, item.UpdatedAt);
                entry.Cron = item.Cron;
                entry.Timezone = item.Timezone;
                next.Add(entry);
            }
            else
            {
                var created = item.CreatedAt > 0 ? item.CreatedAt : now;
                next.Add(new ScheduledDownloadEntry
                {
                    Id = NewShortId(),
                    Url = item.Url,
                    Title = item.Title,
                    Kind = item.Kind,
                    SaveDir = "",
                    RunAt = item.RunAt,
                    CreatedAt = created,
                    UpdatedAt = Math.Max(created, item.UpdatedAt),
                    Cron = item.Cron,
                    Timezone = item.Timezone,
                    Status = "pending",
                    TaskId = "",
                    Error = "",
                });
            }
        }
        _data.ScheduledDownloads = _data.ScheduledDownloads
            .Where(s => s.Status is not ("pending" or "queued"))
            .Concat(next)
            .ToList();
    }

    public SyncSnapshot CreateSyncSnapshot()
    {
        lock (_gate)
        {
            var snapshot = CreateSyncSnapshotLocked();
            AttachAutomationDefinitionsLocked(snapshot);
            return snapshot;
        }
    }

    private SyncSnapshot? MergeSnapshotLocked(SyncSnapshot? remote, bool enforceSyncEnabled)
    {
        if (remote is null) return null;
        if (enforceSyncEnabled && !_data.SyncEnabled) return null;
        var local = CreateSyncSnapshotLocked();
        AttachAutomationDefinitionsLocked(local);
        var merged = SyncRules.MergeSnapshots(local, remote);
        ApplyMergedLocked(merged);
        SaveLocked();
        return merged;
    }

    /// <summary>对端通过 /sync 推送快照时（或本机主动同步前）合并并落盘；未开启返回 null。</summary>
    public SyncSnapshot? MergeSyncSnapshot(SyncSnapshot? remote)
    {
        lock (_gate) return MergeSnapshotLocked(remote, true);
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
        _data.NameTemplate = merged.Settings.NameTemplate;
        _data.ParseTtlSeconds = Math.Clamp(merged.Settings.ParseTtlSeconds, 0, 86400);
        _data.SubtitleDelayMs = Math.Clamp(merged.Settings.SubtitleDelayMs, -30000, 30000);
        _data.SubtitleFontScalePct = Math.Clamp(merged.Settings.SubtitleFontScalePct, 70, 180);
        _data.SubtitleStroke = merged.Settings.SubtitleStroke;
        _data.SubtitleBg = merged.Settings.SubtitleBg;
        _data.SubtitleBottomPct = Math.Clamp(merged.Settings.SubtitleBottomPct, 0, 100);
        _data.QueueMode = Math.Clamp(merged.Settings.QueueMode, 0, 2);
        _data.Progress = SyncRules.MergeProgress(merged.Progress, null);
        ApplySubscriptionDefinitionsLocked(merged.Subscriptions);
        ApplyScheduleDefinitionsLocked(merged.Schedules);
        _data.SettingsUpdatedAt = Math.Max(0, merged.SettingsUpdatedAt);
        _data.SettingsHash = string.IsNullOrWhiteSpace(merged.SettingsHash)
            ? SafeHashLocked() : merged.SettingsHash;
    }

    /// <summary>配置导出：与同步快照同格式，只含安全设置 / 历史 / 进度 / 自动化定义，不含 Cookie / 代理 / 令牌 / 本机路径。</summary>
    public string ExportConfigJson()
    {
        var snapshot = CreateSyncSnapshot();
        return JsonSerializer.Serialize(snapshot, SyncRules.JsonOptions);
    }

    /// <summary>配置导入：解析快照并与本地合并（不覆盖较新本机设置，保留本地自动化 id / 运行态）。</summary>
    public SyncSnapshot ImportConfigJson(string json)
    {
        if (string.IsNullOrWhiteSpace(json)) throw new ArgumentException("配置文件为空");
        SyncSnapshot? imported;
        try
        {
            imported = JsonSerializer.Deserialize<SyncSnapshot>(json, SyncRules.JsonOptions);
        }
        catch
        {
            throw new ArgumentException("配置文件格式不正确");
        }
        if (imported is null) throw new ArgumentException("配置文件格式不正确");
        lock (_gate)
        {
            var merged = MergeSnapshotLocked(imported, false);
            if (merged is null) throw new ArgumentException("配置文件格式不正确");
            return merged;
        }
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
