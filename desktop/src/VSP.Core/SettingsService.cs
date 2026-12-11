using System.Text.Json;

namespace VSP.Core;

/// <summary>Small JSON settings file, kept next to the other VSP data (%APPDATA%\VSP解析).</summary>
public sealed class SettingsService
{
    private sealed class SettingsDto
    {
        public string DownloadDir { get; set; } = "";
        public string Theme { get; set; } = "Light";
        public string AccentTheme { get; set; } = "amber";
        public List<string> Recent { get; set; } = [];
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

    public IReadOnlyList<string> Recent => _data.Recent;
    public void AddRecent(string url)
    {
        if (string.IsNullOrWhiteSpace(url)) return;
        _data.Recent.Remove(url);
        _data.Recent.Insert(0, url);
        if (_data.Recent.Count > 12) _data.Recent.RemoveRange(12, _data.Recent.Count - 12);
        Save();
    }

    public void ClearRecent() { _data.Recent.Clear(); Save(); }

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
