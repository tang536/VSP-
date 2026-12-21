using System.Text.Json;

namespace VSP.Core;

/// <summary>一条解析历史。标题等信息在解析成功后补全，旧版本只有 URL。</summary>
public sealed class HistoryEntry
{
    public string Url { get; set; } = "";
    public string Title { get; set; } = "";
    public string Uploader { get; set; } = "";
    public string Source { get; set; } = "";
    public DateTime Time { get; set; } = DateTime.Now;
    public bool Favorite { get; set; }
}

/// <summary>Small JSON settings file, kept next to the other VSP data (%APPDATA%\VSP解析).</summary>
public sealed class SettingsService
{
    private sealed class SettingsDto
    {
        public string DownloadDir { get; set; } = "";
        public string Theme { get; set; } = "Light";
        public string AccentTheme { get; set; } = "amber";
        public List<string> Recent { get; set; } = [];
        public List<HistoryEntry> History { get; set; } = [];
        public bool HistorySeeded { get; set; }
        public int MaxConcurrentDownloads { get; set; } = 2;
        public int SpeedLimitKbps { get; set; } = 0;
        public string NameTemplate { get; set; } = "{title} [{quality}]";
        public bool ClassifyAfterDownload { get; set; } = true;
        public int ParseTtlSeconds { get; set; } = 600;
        public int SubtitleDelayMs { get; set; } = 0;
        public int SubtitleFontScalePct { get; set; } = 100;
        public bool SubtitleStroke { get; set; } = true;
        public bool SubtitleBg { get; set; } = true;
        public int SubtitleBottomPct { get; set; } = 46;
        public int QueueMode { get; set; } = 0;
        public string ProxyUrl { get; set; } = "";
        public string CookieFile { get; set; } = "";
        public int LocalSort { get; set; } = 0;
        public bool LanTransferEnabled { get; set; }
        public bool LanRemoteEnabled { get; set; }
        public bool LanNotifyAvailable { get; set; }
        public string LanQuality { get; set; } = "1080p";
        public int LanFps { get; set; } = 120;
        public string AppIconTheme { get; set; } = "amber";
        public string AppIconCustomPath { get; set; } = "";
        public bool LaunchAtStartup { get; set; }
        public bool ClipboardWatch { get; set; }
        public bool GlobalHotkey { get; set; } = true;
        public bool AutoSubtitles { get; set; } = true;
        // 跨设备同步：只持久化本机开关与安全设置变更时间/哈希，不把本机路径等放进同步快照。
        public bool SyncEnabled { get; set; } = true;
        public long SettingsUpdatedAt { get; set; }
        public string SettingsHash { get; set; } = "";
    }

    private readonly string _dir;
    private readonly string _file;
    private readonly object _gate = new();
    private SettingsDto _data;

    public SettingsService(string? dataDir = null)
    {
        _dir = string.IsNullOrWhiteSpace(dataDir)
            ? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "VSP解析")
            : dataDir!;
        _file = Path.Combine(_dir, "settings.json");
        _data = Load();
        if (string.IsNullOrWhiteSpace(_data.DownloadDir))
            _data.DownloadDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "VSP解析");
        // 旧版本 settings.json 里的明文代理（可能带账号密码）启动时迁移成 DPAPI 密文。
        if (!string.IsNullOrWhiteSpace(_data.ProxyUrl) && !SecretProtector.IsProtected(_data.ProxyUrl))
        {
            var encrypted = SecretProtector.Protect(_data.ProxyUrl);
            if (SecretProtector.IsProtected(encrypted))
            {
                _data.ProxyUrl = encrypted;
                SaveLocked();
            }
        }
        MigrateHistory();
    }

    public string DataDir => _dir;

    public string DownloadDir
    {
        get { lock (_gate) return _data.DownloadDir; }
        set { lock (_gate) { _data.DownloadDir = value; SaveLocked(); } }
    }

    public string Theme
    {
        get { lock (_gate) return _data.Theme; }
        set
        {
            lock (_gate)
            {
                var before = SafeHashLocked();
                _data.Theme = value;
                TouchSettingsLocked(before);
                SaveLocked();
            }
        }
    }

    public string AccentTheme
    {
        get { lock (_gate) return _data.AccentTheme is "pink" ? "pink" : "amber"; }
        set
        {
            lock (_gate)
            {
                var before = SafeHashLocked();
                _data.AccentTheme = value is "pink" ? "pink" : "amber";
                TouchSettingsLocked(before);
                SaveLocked();
            }
        }
    }

    public int MaxConcurrentDownloads
    {
        get { lock (_gate) return Math.Clamp(_data.MaxConcurrentDownloads, 1, 6); }
        set { lock (_gate) { _data.MaxConcurrentDownloads = Math.Clamp(value, 1, 6); SaveLocked(); } }
    }

    public int SpeedLimitKbps
    {
        get { lock (_gate) return Math.Max(0, _data.SpeedLimitKbps); }
        set { lock (_gate) { _data.SpeedLimitKbps = Math.Max(0, value); SaveLocked(); } }
    }

    public string NameTemplate
    {
        get { lock (_gate) return _data.NameTemplate; }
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

    public bool ClassifyAfterDownload
    {
        get { lock (_gate) return _data.ClassifyAfterDownload; }
        set { lock (_gate) { _data.ClassifyAfterDownload = value; SaveLocked(); } }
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

    /// <summary>解析/下载代理，例如 http://127.0.0.1:7890；空字符串表示直连。</summary>
    public string ProxyUrl
    {
        get { lock (_gate) return SecretProtector.Unprotect(_data.ProxyUrl ?? ""); }
        set
        {
            lock (_gate)
            {
                var plain = (value ?? "").Trim();
                _data.ProxyUrl = SecretProtector.Protect(plain);
                SaveLocked();
            }
        }
    }

    /// <summary>Netscape 格式 cookies.txt 路径；用于需要登录的站点。</summary>
    public string CookieFile
    {
        get { lock (_gate) return _data.CookieFile ?? ""; }
        set { lock (_gate) { _data.CookieFile = (value ?? "").Trim(); SaveLocked(); } }
    }

    /// <summary>文件页排序：0 时间（新→旧）、1 名称、2 大小（大→小）。</summary>
    public int LocalSort
    {
        get { lock (_gate) return Math.Clamp(_data.LocalSort, 0, 2); }
        set { lock (_gate) { _data.LocalSort = Math.Clamp(value, 0, 2); SaveLocked(); } }
    }

    public bool LanTransferEnabled
    {
        get { lock (_gate) return _data.LanTransferEnabled; }
        set { lock (_gate) { _data.LanTransferEnabled = value; SaveLocked(); } }
    }

    public bool LanRemoteEnabled
    {
        get { lock (_gate) return _data.LanRemoteEnabled; }
        set { lock (_gate) { _data.LanRemoteEnabled = value; SaveLocked(); } }
    }

    public bool LanNotifyAvailable
    {
        get { lock (_gate) return _data.LanNotifyAvailable; }
        set { lock (_gate) { _data.LanNotifyAvailable = value; SaveLocked(); } }
    }

    public string LanQuality
    {
        get { lock (_gate) return NormalizeLanQuality(_data.LanQuality); }
        set { lock (_gate) { _data.LanQuality = NormalizeLanQuality(value); SaveLocked(); } }
    }

    public static string NormalizeLanQuality(string? quality) => quality switch
    {
        "480p" or "low" => "480p",
        "720p" or "medium" => "720p",
        "1080p" or "high" => "1080p",
        "2k" or "2K" => "2k",
        _ => "1080p",
    };

    public int LanFps
    {
        get { lock (_gate) return _data.LanFps is 30 or 60 or 90 or 120 ? _data.LanFps : 120; }
        set { lock (_gate) { _data.LanFps = value is 30 or 60 or 90 or 120 ? value : 120; SaveLocked(); } }
    }

    public string AppIconTheme
    {
        get { lock (_gate) return _data.AppIconTheme is "pink" or "graphite" or "custom" ? _data.AppIconTheme : "amber"; }
        set { lock (_gate) { _data.AppIconTheme = value; SaveLocked(); } }
    }

    public string AppIconCustomPath
    {
        get { lock (_gate) return _data.AppIconCustomPath; }
        set { lock (_gate) { _data.AppIconCustomPath = value; SaveLocked(); } }
    }

    /// <summary>开机自启：写 HKCU Run；托盘菜单可直接切换。</summary>
    public bool LaunchAtStartup
    {
        get { lock (_gate) return _data.LaunchAtStartup; }
        set { lock (_gate) { _data.LaunchAtStartup = value; SaveLocked(); } }
    }

    /// <summary>复制链接后自动填进解析框（只在真正像 URL 时触发）。</summary>
    public bool ClipboardWatch
    {
        get { lock (_gate) return _data.ClipboardWatch; }
        set { lock (_gate) { _data.ClipboardWatch = value; SaveLocked(); } }
    }

    /// <summary>全局热键 Ctrl+Alt+V：从托盘唤起主窗并定位到链接输入框。</summary>
    public bool GlobalHotkey
    {
        get { lock (_gate) return _data.GlobalHotkey; }
        set { lock (_gate) { _data.GlobalHotkey = value; SaveLocked(); } }
    }

    /// <summary>入队视频下载时自动保存站点首选字幕（与视频同名，播放时自动加载）。</summary>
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

    // ---------------- 跨设备同步 ----------------

    /// <summary>播放进度存储；由 AppServices 注入，参与同步快照。</summary>
    public PlaybackStore? Playback { get; set; }

    /// <summary>自动化定义导出 / 合并 / 应用桥（由 AppServices 注入 vsp_cli）。</summary>
    public Func<string>? AutomationDefsExport { get; set; }
    public Func<string, string, string>? AutomationDefsMerge { get; set; }
    public Func<string, string>? AutomationDefsApply { get; set; }

    /// <summary>本机是否参与局域网同步（只保存在本机，不进同步快照）。</summary>
    public bool SyncEnabled
    {
        get { lock (_gate) return _data.SyncEnabled; }
        set { lock (_gate) { _data.SyncEnabled = value; SaveLocked(); } }
    }

    public long SettingsUpdatedAt
    {
        get { lock (_gate) return _data.SettingsUpdatedAt; }
    }

    public string SettingsHash
    {
        get { lock (_gate) return SafeHashLocked(); }
    }

    public IReadOnlyList<string> Recent
    {
        get { lock (_gate) return _data.Recent.ToList(); }
    }

    /// <summary>完整解析历史（最多 300 条，收藏项不会被自动淘汰）。</summary>
    public IReadOnlyList<HistoryEntry> History
    {
        get { lock (_gate) return _data.History.ToList(); }
    }

    public void AddRecent(string url) => AddRecent(url, "", "", "");

    public void AddRecent(string url, string title, string uploader = "", string source = "")
    {
        if (string.IsNullOrWhiteSpace(url)) return;
        url = url.Trim();
        lock (_gate)
        {
            _data.HistorySeeded = true;
            _data.Recent.Remove(url);
            _data.Recent.Insert(0, url);
            if (_data.Recent.Count > 12) _data.Recent.RemoveRange(12, _data.Recent.Count - 12);

            // 重新解析同一链接时只刷新时间和补全信息，保留用户手动收藏的状态。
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
            TrimHistory();
            SaveLocked();
        }
    }

    public void ClearRecent() { lock (_gate) { _data.Recent.Clear(); SaveLocked(); } }

    /// <summary>清空历史（含收藏），同时清掉首页的最近解析。</summary>
    public void ClearHistory()
    {
        lock (_gate)
        {
            _data.Recent.Clear();
            _data.History.Clear();
            _data.HistorySeeded = true;
            SaveLocked();
        }
    }

    public void ClearUnfavoritedHistory()
    {
        lock (_gate)
        {
            _data.History.RemoveAll(h => !h.Favorite);
            var alive = _data.History.Select(h => h.Url).ToHashSet(StringComparer.OrdinalIgnoreCase);
            _data.Recent.RemoveAll(u => !alive.Contains(u));
            SaveLocked();
        }
    }

    public void RemoveHistory(string url)
    {
        lock (_gate)
        {
            _data.History.RemoveAll(h => string.Equals(h.Url, url, StringComparison.OrdinalIgnoreCase));
            _data.Recent.RemoveAll(u => string.Equals(u, url, StringComparison.OrdinalIgnoreCase));
            SaveLocked();
        }
    }

    public void ToggleHistoryFavorite(string url)
    {
        lock (_gate)
        {
            var entry = _data.History.FirstOrDefault(h =>
                string.Equals(h.Url, url, StringComparison.OrdinalIgnoreCase));
            if (entry is null) return;
            entry.Favorite = !entry.Favorite;
            SaveLocked();
        }
    }

    /// <summary>导出给局域网对端的安全快照（不含路径 / 代理 / Cookie / 图标 / 互传开关）。</summary>
    public SyncSnapshot CreateSyncSnapshot()
    {
        lock (_gate)
        {
            var snapshot = CreateSyncSnapshotLocked();
            AttachAutomationDefinitionsLocked(snapshot);
            return snapshot;
        }
    }

    private void AttachAutomationDefinitionsLocked(SyncSnapshot snapshot)
    {
        var export = AutomationDefsExport;
        if (export is null) return;
        try
        {
            var defs = JsonSerializer.Deserialize<SyncDefinitions>(export(), SyncRules.JsonOptions);
            if (defs is null) return;
            snapshot.Subscriptions = SyncRules.MergeSubscriptions(defs.Subscriptions, null);
            snapshot.Schedules = SyncRules.MergeSchedules(defs.Schedules, null);
            snapshot.Rules = SyncRules.MergeRules(defs.Rules, null);
        }
        catch { }
    }

    private static SyncDefinitions DefinitionsOf(SyncSnapshot snapshot) => new()
    {
        Subscriptions = snapshot.Subscriptions ?? [],
        Schedules = snapshot.Schedules ?? [],
        Rules = snapshot.Rules ?? [],
    };

    private void ApplyDefinitionsToMergedLocked(SyncSnapshot merged, SyncSnapshot local, SyncSnapshot remote)
    {
        var merge = AutomationDefsMerge;
        var apply = AutomationDefsApply;
        if (merge is null || apply is null) return;
        try
        {
            var localJson = JsonSerializer.Serialize(DefinitionsOf(local), SyncRules.JsonOptions);
            var remoteJson = JsonSerializer.Serialize(DefinitionsOf(remote), SyncRules.JsonOptions);
            var mergedJson = merge(localJson, remoteJson);
            var appliedJson = apply(mergedJson);
            var applied = JsonSerializer.Deserialize<SyncDefinitions>(appliedJson, SyncRules.JsonOptions);
            if (applied is null) return;
            merged.Subscriptions = SyncRules.MergeSubscriptions(applied.Subscriptions, null);
            merged.Schedules = SyncRules.MergeSchedules(applied.Schedules, null);
            merged.Rules = SyncRules.MergeRules(applied.Rules, null);
        }
        catch { }
    }

    private void ApplyDefinitionsToLocalLocked(SyncSnapshot merged, SyncSnapshot remoteSnapshot)
    {
        var apply = AutomationDefsApply;
        if (apply is null) return;
        try
        {
            var json = JsonSerializer.Serialize(DefinitionsOf(remoteSnapshot), SyncRules.JsonOptions);
            var appliedJson = apply(json);
            var applied = JsonSerializer.Deserialize<SyncDefinitions>(appliedJson, SyncRules.JsonOptions);
            if (applied is null) return;
            merged.Subscriptions = SyncRules.MergeSubscriptions(applied.Subscriptions, null);
            merged.Schedules = SyncRules.MergeSchedules(applied.Schedules, null);
            merged.Rules = SyncRules.MergeRules(applied.Rules, null);
        }
        catch { }
    }

    private SyncSnapshot? MergeSnapshotLocked(SyncSnapshot? remote, bool enforceSyncEnabled)
    {
        if (remote is null) return null;
        if (enforceSyncEnabled && !_data.SyncEnabled) return null;
        try
        {
            var local = CreateSyncSnapshotLocked();
            AttachAutomationDefinitionsLocked(local);
            var merged = SyncRules.MergeSnapshots(local, remote);
            ApplyDefinitionsToMergedLocked(merged, local, remote);
            ApplyMergedLocked(merged);
            SaveLocked();
            return merged;
        }
        catch
        {
            return null;
        }
    }

    /// <summary>服务端合并：把对端快照与本地合并并落盘，返回合并后的快照。</summary>
    public SyncSnapshot? MergeSyncSnapshot(SyncSnapshot? remote)
    {
        lock (_gate) return MergeSnapshotLocked(remote, true);
    }

    /// <summary>客户端应用对端返回的合并结果：不重新改时间戳，直接采用合并后的状态。</summary>
    public void ApplyMergedSyncSnapshot(SyncSnapshot merged)
    {
        lock (_gate)
        {
            var normalized = SyncRules.MergeSnapshots(merged, merged);
            ApplyDefinitionsToLocalLocked(normalized, merged);
            ApplyMergedLocked(normalized);
            SaveLocked();
        }
    }

    /// <summary>配置导出：与同步快照同格式，不含路径 / 代理 / Cookie 等本机敏感项。</summary>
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

    private SyncSnapshot CreateSyncSnapshotLocked()
    {
        var settings = SafeSettingsLocked();
        var hash = SyncRules.HashSettings(settings);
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
            SettingsUpdatedAt = _data.SettingsUpdatedAt,
            SettingsHash = hash,
            Progress = Playback?.GetSyncProgress() ?? [],
        };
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
        _data.Recent = merged.History.Take(12).Select(h => h.Url).ToList();
        _data.HistorySeeded = true;
        _data.Theme = merged.Settings.Theme == "dark" ? "Dark" : "Light";
        _data.AccentTheme = merged.Settings.AccentTheme is "pink" ? "pink" : "amber";
        _data.AutoSubtitles = merged.Settings.AutoSubtitles;
        _data.NameTemplate = merged.Settings.NameTemplate;
        _data.ParseTtlSeconds = Math.Clamp(merged.Settings.ParseTtlSeconds, 0, 86400);
        _data.SubtitleDelayMs = Math.Clamp(merged.Settings.SubtitleDelayMs, -30000, 30000);
        _data.SubtitleFontScalePct = Math.Clamp(merged.Settings.SubtitleFontScalePct, 70, 180);
        _data.SubtitleStroke = merged.Settings.SubtitleStroke;
        _data.SubtitleBg = merged.Settings.SubtitleBg;
        _data.SubtitleBottomPct = Math.Clamp(merged.Settings.SubtitleBottomPct, 0, 100);
        _data.QueueMode = Math.Clamp(merged.Settings.QueueMode, 0, 2);
        _data.SettingsUpdatedAt = merged.SettingsUpdatedAt;
        _data.SettingsHash = string.IsNullOrWhiteSpace(merged.SettingsHash)
            ? SafeHashLocked() : merged.SettingsHash;
        Playback?.ApplySyncProgress(merged.Progress);
    }

    private SyncSettings SafeSettingsLocked() => SyncRules.NormalizeSettings(new SyncSettings
    {
        Theme = string.Equals(_data.Theme, "Dark", StringComparison.OrdinalIgnoreCase) ? "dark" : "light",
        AccentTheme = _data.AccentTheme is "pink" ? "pink" : "amber",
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

    /// <summary>只有安全设置真的变化时才推进同步时间戳；应用远端设置时直接写字段、不调用此方法。</summary>
    private void TouchSettingsLocked(string previousHash)
    {
        var hash = SafeHashLocked();
        if (string.Equals(hash, previousHash, StringComparison.Ordinal)) return;
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        _data.SettingsUpdatedAt = Math.Max(now, _data.SettingsUpdatedAt + 1);
        _data.SettingsHash = hash;
    }

    private void TrimHistory()
    {
        const int max = 300;
        // 从最旧的开始淘汰，收藏项不受自动清理影响。
        for (var i = _data.History.Count - 1; i >= 0 && _data.History.Count > max; i--)
            if (!_data.History[i].Favorite) _data.History.RemoveAt(i);
        // 极端情况下（全部是收藏）仍设一个硬上限，避免设置文件无限增长。
        if (_data.History.Count > 500)
            _data.History.RemoveRange(500, _data.History.Count - 500);
    }

    /// <summary>旧版本只保存了最近 12 条 URL，升级后补成一条完整历史。</summary>
    private void MigrateHistory()
    {
        lock (_gate)
        {
            if (_data.HistorySeeded) return;
            _data.HistorySeeded = true;
            if (_data.History.Count == 0)
            {
                foreach (var url in _data.Recent)
                    _data.History.Add(new HistoryEntry { Url = url, Time = DateTime.Now });
            }
            SaveLocked();
        }
    }

    private SettingsDto Load()
    {
        try
        {
            if (File.Exists(_file))
                return JsonSerializer.Deserialize<SettingsDto>(File.ReadAllText(_file)) ?? new SettingsDto();
        }
        catch { }
        return new SettingsDto();
    }

    private void SaveLocked()
    {
        try
        {
            Directory.CreateDirectory(_dir);
            File.WriteAllText(_file, JsonSerializer.Serialize(_data, new JsonSerializerOptions { WriteIndented = true }));
        }
        catch { }
    }
}
