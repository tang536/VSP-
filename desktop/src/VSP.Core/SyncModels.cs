using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace VSP.Core;

/// <summary>可跨设备同步的安全设置：主题、强调色、自动保存字幕。</summary>
public sealed class SyncSettings
{
    public string Theme { get; set; } = "light";
    public string AccentTheme { get; set; } = "amber";
    public bool AutoSubtitles { get; set; } = true;
}

/// <summary>同步快照里的一条历史；时间统一用 UTC 毫秒，避免各端时间格式不同。</summary>
public sealed class SyncHistoryItem
{
    public string Url { get; set; } = "";
    public string Title { get; set; } = "";
    public string Uploader { get; set; } = "";
    public string Source { get; set; } = "";
    public long Time { get; set; }
    public bool Favorite { get; set; }
}

/// <summary>一次同步交换的完整快照，JSON 字段为 camelCase，与 Web / Android 对齐。</summary>
public sealed class SyncSnapshot
{
    public List<SyncHistoryItem> History { get; set; } = [];
    public SyncSettings Settings { get; set; } = new();
    public long SettingsUpdatedAt { get; set; }
    public string SettingsHash { get; set; } = "";
}

/// <summary>跨端一致的合并规则：历史并集、收藏取或、设置按时间戳 + 哈希决胜。</summary>
public static class SyncRules
{
    public static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
        WriteIndented = false,
    };

    public static SyncSettings NormalizeSettings(SyncSettings? settings) => new()
    {
        Theme = string.Equals(settings?.Theme?.Trim(), "dark", StringComparison.OrdinalIgnoreCase) ? "dark" : "light",
        AccentTheme = string.Equals(settings?.AccentTheme?.Trim(), "pink", StringComparison.OrdinalIgnoreCase) ? "pink" : "amber",
        AutoSubtitles = settings?.AutoSubtitles ?? true,
    };

    /// <summary>规范字符串与 Web / Android 完全一致，hash 相同才表示设置逐项相同。</summary>
    public static string HashSettings(SyncSettings? settings)
    {
        var s = NormalizeSettings(settings);
        var canonical = $"theme={s.Theme}\naccentTheme={s.AccentTheme}\nautoSubtitles={(s.AutoSubtitles ? "1" : "0")}\n";
        return Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(canonical))).ToLowerInvariant();
    }

    public static SyncSnapshot NormalizeSnapshot(SyncSnapshot? snapshot)
    {
        var history = new List<SyncHistoryItem>();
        foreach (var item in snapshot?.History ?? [])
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

    public static List<SyncHistoryItem> MergeHistory(IEnumerable<SyncHistoryItem>? left, IEnumerable<SyncHistoryItem>? right)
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

        foreach (var item in left ?? []) Add(item);
        foreach (var item in right ?? []) Add(item);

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
        // 时间戳相同：对称且确定性地取非空 / 字典序较大的值，两端得到同一结果。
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
        if (lh == rh)
            return (l, Math.Max(leftUpdatedAt, rightUpdatedAt), lh);
        if (leftUpdatedAt > rightUpdatedAt) return (l, leftUpdatedAt, lh);
        if (rightUpdatedAt > leftUpdatedAt) return (r, rightUpdatedAt, rh);
        // 同一毫秒内两端都改了不同设置：按哈希字典序取较大者，保证两端收敛到同一结果。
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
