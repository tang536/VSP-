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

    }

    private readonly string _dir;
    private readonly string _file;
    private SettingsDto _data;

    public SettingsService()
    {
        _dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "VSP解析");
        _file = Path.Combine(_dir, "settings.json");
        _data = Load();
        if (string.IsNullOrWhiteSpace(_data.DownloadDir))
            _data.DownloadDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "VSP解析");
        MigrateHistory();
    }

    public string DownloadDir
    {
        get => _data.DownloadDir;
        set { _data.DownloadDir = value; Save(); }
    }

    public string Theme
    {
        get => _data.Theme;
        set { _data.Theme = value; Save(); }
    }

    public string AccentTheme
    {
        get => _data.AccentTheme is "pink" ? "pink" : "amber";
        set { _data.AccentTheme = value is "pink" ? "pink" : "amber"; Save(); }
    }

    public int MaxConcurrentDownloads
    {
        get => Math.Clamp(_data.MaxConcurrentDownloads, 1, 6);
        set { _data.MaxConcurrentDownloads = Math.Clamp(value, 1, 6); Save(); }
    }

    public int SpeedLimitKbps
    {
        get => Math.Max(0, _data.SpeedLimitKbps);
        set { _data.SpeedLimitKbps = Math.Max(0, value); Save(); }
    }

    public string NameTemplate
    {
        get => _data.NameTemplate;
        set { _data.NameTemplate = value; Save(); }
    }

    public bool ClassifyAfterDownload
    {
        get => _data.ClassifyAfterDownload;
        set { _data.ClassifyAfterDownload = value; Save(); }
    }

    public int ParseTtlSeconds
    {
        get => Math.Max(0, _data.ParseTtlSeconds);
        set { _data.ParseTtlSeconds = Math.Max(0, value); Save(); }
    }

    /// <summary>解析/下载代理，例如 http://127.0.0.1:7890；空字符串表示直连。</summary>
    public string ProxyUrl
    {
        get => _data.ProxyUrl ?? "";
        set { _data.ProxyUrl = (value ?? "").Trim(); Save(); }
    }

    /// <summary>Netscape 格式 cookies.txt 路径；用于需要登录的站点。</summary>
    public string CookieFile
    {
        get => _data.CookieFile ?? "";
        set { _data.CookieFile = (value ?? "").Trim(); Save(); }
    }

    /// <summary>文件页排序：0 时间（新→旧）、1 名称、2 大小（大→小）。</summary>
    public int LocalSort
    {
        get => Math.Clamp(_data.LocalSort, 0, 2);
        set { _data.LocalSort = Math.Clamp(value, 0, 2); Save(); }
    }

    public bool LanTransferEnabled
    {
        get => _data.LanTransferEnabled;
        set { _data.LanTransferEnabled = value; Save(); }
    }

    public bool LanRemoteEnabled
    {
        get => _data.LanRemoteEnabled;
        set { _data.LanRemoteEnabled = value; Save(); }
    }

    public bool LanNotifyAvailable
    {
        get => _data.LanNotifyAvailable;
        set { _data.LanNotifyAvailable = value; Save(); }
    }

    public string LanQuality
    {
        get => NormalizeLanQuality(_data.LanQuality);
        set { _data.LanQuality = NormalizeLanQuality(value); Save(); }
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
        get => _data.LanFps is 30 or 60 or 90 or 120 ? _data.LanFps : 120;
        set { _data.LanFps = value is 30 or 60 or 90 or 120 ? value : 120; Save(); }
    }

    public string AppIconTheme
    {
        get => _data.AppIconTheme is "pink" or "graphite" or "custom" ? _data.AppIconTheme : "amber";
        set { _data.AppIconTheme = value; Save(); }
    }

    public string AppIconCustomPath
    {
        get => _data.AppIconCustomPath;
        set { _data.AppIconCustomPath = value; Save(); }
    }

    /// <summary>开机自启：写 HKCU Run；托盘菜单可直接切换。</summary>
    public bool LaunchAtStartup
    {
        get => _data.LaunchAtStartup;
        set { _data.LaunchAtStartup = value; Save(); }
    }

    /// <summary>复制链接后自动填进解析框（只在真正像 URL 时触发）。</summary>
    public bool ClipboardWatch
    {
        get => _data.ClipboardWatch;
        set { _data.ClipboardWatch = value; Save(); }
    }

    /// <summary>全局热键 Ctrl+Alt+V：从托盘唤起主窗并定位到链接输入框。</summary>
    public bool GlobalHotkey
    {
        get => _data.GlobalHotkey;
        set { _data.GlobalHotkey = value; Save(); }
    }

    /// <summary>入队视频下载时自动保存站点首选字幕（与视频同名，播放时自动加载）。</summary>
    public bool AutoSubtitles
    {
        get => _data.AutoSubtitles;
        set { _data.AutoSubtitles = value; Save(); }
    }

    public IReadOnlyList<string> Recent => _data.Recent;

    /// <summary>完整解析历史（最多 300 条，收藏项不会被自动淘汰）。</summary>
    public IReadOnlyList<HistoryEntry> History => _data.History;

    public void AddRecent(string url) => AddRecent(url, "", "", "");

    public void AddRecent(string url, string title, string uploader = "", string source = "")
    {
        if (string.IsNullOrWhiteSpace(url)) return;
        url = url.Trim();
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
        Save();
    }

    public void ClearRecent() { _data.Recent.Clear(); Save(); }

    /// <summary>清空历史（含收藏），同时清掉首页的最近解析。</summary>
    public void ClearHistory()
    {
        _data.Recent.Clear();
        _data.History.Clear();
        _data.HistorySeeded = true;
        Save();
    }

    public void ClearUnfavoritedHistory()
    {
        _data.History.RemoveAll(h => !h.Favorite);
        var alive = _data.History.Select(h => h.Url).ToHashSet(StringComparer.OrdinalIgnoreCase);
        _data.Recent.RemoveAll(u => !alive.Contains(u));
        Save();
    }

    public void RemoveHistory(string url)
    {
        _data.History.RemoveAll(h => string.Equals(h.Url, url, StringComparison.OrdinalIgnoreCase));
        _data.Recent.RemoveAll(u => string.Equals(u, url, StringComparison.OrdinalIgnoreCase));
        Save();
    }

    public void ToggleHistoryFavorite(string url)
    {
        var entry = _data.History.FirstOrDefault(h =>
            string.Equals(h.Url, url, StringComparison.OrdinalIgnoreCase));
        if (entry is null) return;
        entry.Favorite = !entry.Favorite;
        Save();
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
        if (_data.HistorySeeded) return;
        _data.HistorySeeded = true;
        if (_data.History.Count == 0)
        {
            foreach (var url in _data.Recent)
                _data.History.Add(new HistoryEntry { Url = url, Time = DateTime.Now });
        }
        Save();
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

    private void Save()
    {
        try
        {
            Directory.CreateDirectory(_dir);
            File.WriteAllText(_file, JsonSerializer.Serialize(_data, new JsonSerializerOptions { WriteIndented = true }));
        }
        catch { }
    }
}
