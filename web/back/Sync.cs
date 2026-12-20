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
using System.Globalization;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using Microsoft.AspNetCore.Http;
using Microsoft.Extensions.Logging;

// ---------------- 跨设备同步：安全快照、合并规则与 LAN 客户端 ----------------

/// <summary>可跨设备同步的安全设置：外观、字幕样式、命名模板与播放队列等，不含路径 / 代理 / Cookie。</summary>
sealed class SyncSettings
{
    public string Theme { get; set; } = "light";
    public string AccentTheme { get; set; } = "amber";
    public bool AutoSubtitles { get; set; } = true;
    public string NameTemplate { get; set; } = "{title} [{quality}]";
    public int ParseTtlSeconds { get; set; } = 600;
    public int SubtitleDelayMs { get; set; } = 0;
    public int SubtitleFontScalePct { get; set; } = 100;
    public bool SubtitleStroke { get; set; } = true;
    public bool SubtitleBg { get; set; } = true;
    public int SubtitleBottomPct { get; set; } = 46;
    public int QueueMode { get; set; } = 0;
}

/// <summary>同步快照里的一条历史；时间统一用 UTC 毫秒，避免各端时间格式不同。</summary>
sealed class SyncHistoryItem
{
    public string Url { get; set; } = "";
    public string Title { get; set; } = "";
    public string Uploader { get; set; } = "";
    public string Source { get; set; } = "";
    public long Time { get; set; }
    public bool Favorite { get; set; }
}

sealed class SyncSubscriptionItem
{
    public string Url { get; set; } = "";
    public string Title { get; set; } = "";
    public string Kind { get; set; } = "video";
    public int IntervalMinutes { get; set; } = 360;
    public bool Enabled { get; set; } = true;
    public long CreatedAt { get; set; }
    public long UpdatedAt { get; set; }
}

sealed class SyncScheduleItem
{
    public string Url { get; set; } = "";
    public string Title { get; set; } = "";
    public string Kind { get; set; } = "video";
    public long RunAt { get; set; }
    public long CreatedAt { get; set; }
    public string Cron { get; set; } = "";
    public string Timezone { get; set; } = "";
    public long UpdatedAt { get; set; }
}

sealed class SyncRuleItem
{
    public string Name { get; set; } = "custom";
    public List<string> Hosts { get; set; } = [];
    public string Kind { get; set; } = "referer";
    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? Pattern { get; set; }
    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? Referer { get; set; }
    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? UrlTemplate { get; set; }
    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public object? Group { get; set; }
}

sealed class SyncProgressItem
{
    public string Key { get; set; } = "";
    public long PositionMs { get; set; }
    public long DurationMs { get; set; }
    public string Title { get; set; } = "";
    public long UpdatedAt { get; set; }
}

sealed class SyncDefinitions
{
    public List<SyncSubscriptionItem> Subscriptions { get; set; } = [];
    public List<SyncScheduleItem> Schedules { get; set; } = [];
    public List<SyncRuleItem> Rules { get; set; } = [];
}

/// <summary>一次同步交换的完整快照，JSON 字段为 camelCase，与 Web / Android 对齐。</summary>
sealed class SyncSnapshot
{
    public List<SyncHistoryItem> History { get; set; } = [];
    public SyncSettings Settings { get; set; } = new();
    public long SettingsUpdatedAt { get; set; }
    public string SettingsHash { get; set; } = "";
    public List<SyncSubscriptionItem> Subscriptions { get; set; } = [];
    public List<SyncScheduleItem> Schedules { get; set; } = [];
    public List<SyncRuleItem> Rules { get; set; } = [];
    public List<SyncProgressItem> Progress { get; set; } = [];
}

/// <summary>跨端一致的合并规则：历史并集、收藏取或、设置按时间戳 + 哈希决胜，其余集合按自然键 + updatedAt 决胜。</summary>
static class SyncRules
{
    public static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
        WriteIndented = false,
    };

    private const int SubscriptionMax = 200;
    private const int ScheduleMax = 200;
    private const int RuleMax = 100;
    private const int ProgressMax = 200;
    private const int SubscriptionMinInterval = 15;
    private const int SubscriptionMaxInterval = 10080;
    private const int SubscriptionDefaultInterval = 360;

    public static string NormalizeTheme(string? theme) =>
        string.Equals((theme ?? "").Trim(), "dark", StringComparison.OrdinalIgnoreCase) ? "dark" : "light";

    public static string NormalizeAccent(string? accent) =>
        string.Equals((accent ?? "").Trim(), "pink", StringComparison.OrdinalIgnoreCase) ? "pink" : "amber";

    public static string AsciiLower(string? text)
    {
        if (string.IsNullOrEmpty(text)) return "";
        var chars = text.ToCharArray();
        for (var i = 0; i < chars.Length; i++)
            if (chars[i] >= 'A' && chars[i] <= 'Z') chars[i] = (char)(chars[i] + 32);
        return new string(chars);
    }

    private static string Truncate(string? text, int max)
    {
        var value = text ?? "";
        return value.Length <= max ? value : value[..max];
    }

    private static string TrimTruncate(string? text, int max) => Truncate((text ?? "").Trim(), max);

    private static string NormalizeKind(string? kind) =>
        string.Equals((kind ?? "").Trim(), "audio", StringComparison.OrdinalIgnoreCase) ? "audio" : "video";

    private static int NormalizeInterval(int value)
    {
        if (value <= 0) value = SubscriptionDefaultInterval;
        return Math.Clamp(value, SubscriptionMinInterval, SubscriptionMaxInterval);
    }

    public static SyncSettings NormalizeSettings(SyncSettings? settings)
    {
        var nameTemplate = (settings?.NameTemplate ?? "").Replace("\r", "").Replace("\n", "").Trim();
        nameTemplate = Truncate(nameTemplate, 200);
        if (nameTemplate.Length == 0) nameTemplate = "{title} [{quality}]";
        return new SyncSettings
        {
            Theme = NormalizeTheme(settings?.Theme),
            AccentTheme = NormalizeAccent(settings?.AccentTheme),
            AutoSubtitles = settings?.AutoSubtitles ?? true,
            NameTemplate = nameTemplate,
            ParseTtlSeconds = Math.Clamp(settings?.ParseTtlSeconds ?? 600, 0, 86400),
            SubtitleDelayMs = Math.Clamp(settings?.SubtitleDelayMs ?? 0, -30000, 30000),
            SubtitleFontScalePct = Math.Clamp(settings?.SubtitleFontScalePct ?? 100, 70, 180),
            SubtitleStroke = settings?.SubtitleStroke ?? true,
            SubtitleBg = settings?.SubtitleBg ?? true,
            SubtitleBottomPct = Math.Clamp(settings?.SubtitleBottomPct ?? 46, 0, 100),
            QueueMode = Math.Clamp(settings?.QueueMode ?? 0, 0, 2),
        };
    }

    /// <summary>规范字符串与 Web / Android 完全一致，hash 相同才表示设置逐项相同。</summary>
    public static string HashSettings(SyncSettings? settings)
    {
        var s = NormalizeSettings(settings);
        var ci = CultureInfo.InvariantCulture;
        var canonical =
            $"theme={s.Theme}\naccentTheme={s.AccentTheme}\nautoSubtitles={(s.AutoSubtitles ? "1" : "0")}\n" +
            $"nameTemplate={s.NameTemplate}\nparseTtlSeconds={s.ParseTtlSeconds.ToString(ci)}\n" +
            $"subtitleDelayMs={s.SubtitleDelayMs.ToString(ci)}\nsubtitleFontScalePct={s.SubtitleFontScalePct.ToString(ci)}\n" +
            $"subtitleStroke={(s.SubtitleStroke ? "1" : "0")}\nsubtitleBg={(s.SubtitleBg ? "1" : "0")}\n" +
            $"subtitleBottomPct={s.SubtitleBottomPct.ToString(ci)}\nqueueMode={s.QueueMode.ToString(ci)}\n";
        return Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(canonical))).ToLowerInvariant();
    }

    // ---------------- 订阅 / 定时 / 规则 / 进度集合 ----------------

    private static SyncSubscriptionItem? NormalizeSubscription(SyncSubscriptionItem? item)
    {
        if (item is null) return null;
        var url = (item.Url ?? "").Trim();
        if (url.Length == 0 || url.Length > 2048) return null;
        var created = Math.Max(0, item.CreatedAt);
        var updated = Math.Max(0, item.UpdatedAt);
        if (updated <= 0) updated = created;
        return new SyncSubscriptionItem
        {
            Url = url,
            Title = TrimTruncate(item.Title, 200),
            Kind = NormalizeKind(item.Kind),
            IntervalMinutes = NormalizeInterval(item.IntervalMinutes),
            Enabled = item.Enabled,
            CreatedAt = created,
            UpdatedAt = updated,
        };
    }

    private static int CompareText(string? a, string? b) => string.CompareOrdinal(a ?? "", b ?? "");

    private static int CompareSubscription(SyncSubscriptionItem a, SyncSubscriptionItem b)
    {
        var c = CompareText(a.Url, b.Url);
        if (c != 0) return c;
        c = CompareText(a.Title, b.Title);
        if (c != 0) return c;
        c = CompareText(a.Kind, b.Kind);
        if (c != 0) return c;
        c = a.IntervalMinutes.CompareTo(b.IntervalMinutes);
        if (c != 0) return c;
        c = a.CreatedAt.CompareTo(b.CreatedAt);
        if (c != 0) return c;
        c = a.UpdatedAt.CompareTo(b.UpdatedAt);
        if (c != 0) return c;
        return a.Enabled.CompareTo(b.Enabled);
    }

    private static T PickEntry<T>(T? existing, T candidate, Func<T, T, int> compare, Func<T, long> updatedAt)
    {
        if (existing is null) return candidate;
        var et = updatedAt(existing);
        var ct = updatedAt(candidate);
        if (ct > et) return candidate;
        if (et > ct) return existing;
        return compare(candidate, existing) > 0 ? candidate : existing;
    }

    public static List<SyncSubscriptionItem> MergeSubscriptions(
        IEnumerable<SyncSubscriptionItem>? left, IEnumerable<SyncSubscriptionItem>? right)
    {
        var merged = new Dictionary<string, SyncSubscriptionItem>(StringComparer.Ordinal);
        void Add(SyncSubscriptionItem? raw)
        {
            var item = NormalizeSubscription(raw);
            if (item is null) return;
            var key = AsciiLower(item.Url);
            merged[key] = PickEntry(
                merged.TryGetValue(key, out var existing) ? existing : null,
                item, CompareSubscription, x => x.UpdatedAt);
        }
        foreach (var item in left ?? []) Add(item);
        foreach (var item in right ?? []) Add(item);
        return merged.Keys
            .OrderBy(k => k, StringComparer.Ordinal)
            .Take(SubscriptionMax)
            .Select(k => merged[k])
            .ToList();
    }

    private static SyncScheduleItem? NormalizeSchedule(SyncScheduleItem? item)
    {
        if (item is null) return null;
        var url = (item.Url ?? "").Trim();
        if (url.Length == 0 || url.Length > 2048) return null;
        var created = Math.Max(0, item.CreatedAt);
        var updated = Math.Max(0, item.UpdatedAt);
        if (updated <= 0) updated = created;
        return new SyncScheduleItem
        {
            Url = url,
            Title = TrimTruncate(item.Title, 200),
            Kind = NormalizeKind(item.Kind),
            RunAt = Math.Max(0, item.RunAt),
            CreatedAt = created,
            Cron = TrimTruncate(item.Cron, 200),
            Timezone = TrimTruncate(item.Timezone, 100),
            UpdatedAt = updated,
        };
    }

    public static string ScheduleKey(SyncScheduleItem item)
    {
        var baseKey = AsciiLower(item.Url) + "|" + item.Kind;
        if (!string.IsNullOrEmpty(item.Cron))
            return baseKey + "|cron|" + item.Cron + "|" + item.Timezone;
        return baseKey + "|at|" + item.RunAt.ToString(CultureInfo.InvariantCulture);
    }

    private static int CompareSchedule(SyncScheduleItem a, SyncScheduleItem b)
    {
        var c = CompareText(a.Url, b.Url);
        if (c != 0) return c;
        c = CompareText(a.Title, b.Title);
        if (c != 0) return c;
        c = CompareText(a.Kind, b.Kind);
        if (c != 0) return c;
        c = a.RunAt.CompareTo(b.RunAt);
        if (c != 0) return c;
        c = a.CreatedAt.CompareTo(b.CreatedAt);
        if (c != 0) return c;
        c = a.UpdatedAt.CompareTo(b.UpdatedAt);
        if (c != 0) return c;
        c = CompareText(a.Cron, b.Cron);
        if (c != 0) return c;
        return CompareText(a.Timezone, b.Timezone);
    }

    public static List<SyncScheduleItem> MergeSchedules(
        IEnumerable<SyncScheduleItem>? left, IEnumerable<SyncScheduleItem>? right)
    {
        var merged = new Dictionary<string, SyncScheduleItem>(StringComparer.Ordinal);
        void Add(SyncScheduleItem? raw)
        {
            var item = NormalizeSchedule(raw);
            if (item is null) return;
            var key = ScheduleKey(item);
            merged[key] = PickEntry(
                merged.TryGetValue(key, out var existing) ? existing : null,
                item, CompareSchedule, x => x.UpdatedAt);
        }
        foreach (var item in left ?? []) Add(item);
        foreach (var item in right ?? []) Add(item);
        return merged.Keys
            .OrderBy(k => k, StringComparer.Ordinal)
            .Take(ScheduleMax)
            .Select(k => merged[k])
            .ToList();
    }

    private static string ParseOrKeepGroup(string? value)
    {
        var raw = value ?? "";
        if (long.TryParse(raw.Trim(), NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture, out var parsed))
            return parsed.ToString(CultureInfo.InvariantCulture);
        return Truncate(raw, 20);
    }

    private static object NormalizeGroup(object? raw)
    {
        if (raw is JsonElement el)
        {
            switch (el.ValueKind)
            {
                case JsonValueKind.Number:
                    if (el.TryGetInt64(out var n)) return n;
                    if (el.TryGetDouble(out var dn) && double.IsFinite(dn) && dn >= long.MinValue && dn <= long.MaxValue)
                        return (long)Math.Truncate(dn);
                    return Truncate(el.GetRawText(), 20);
                case JsonValueKind.True: return 1L;
                case JsonValueKind.False: return 0L;
                case JsonValueKind.String:
                    return GroupFromString(el.GetString());
                case JsonValueKind.Null:
                case JsonValueKind.Undefined:
                    return "None";
                default:
                    return Truncate(el.GetRawText(), 20);
            }
        }
        if (raw is bool b) return b ? 1L : 0L;
        if (raw is int i) return (long)i;
        if (raw is long l) return l;
        if (raw is short sh) return (long)sh;
        if (raw is byte by) return (long)by;
        if (raw is sbyte sb) return (long)sb;
        if (raw is uint ui) return (long)ui;
        if (raw is ulong ul) return ul <= long.MaxValue ? (long)ul : Truncate(ul.ToString(CultureInfo.InvariantCulture), 20);
        if (raw is float f && float.IsFinite(f)) return (long)Math.Truncate(f);
        if (raw is double dd && double.IsFinite(dd) && dd >= long.MinValue && dd <= long.MaxValue) return (long)Math.Truncate(dd);
        if (raw is decimal m) return (long)Math.Truncate(m);
        if (raw is string s) return GroupFromString(s);
        return Truncate(Convert.ToString(raw, CultureInfo.InvariantCulture), 20);
    }

    private static object GroupFromString(string? raw)
    {
        var text = raw ?? "";
        if (long.TryParse(text.Trim(), NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture, out var parsed))
            return parsed;
        return Truncate(text, 20);
    }

    private static bool IsValidHost(string host)
    {
        if (host.Length == 0) return false;
        foreach (var ch in host)
            if (!((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '.' || ch == '-'))
                return false;
        return true;
    }

    private static SyncRuleItem? NormalizeRule(SyncRuleItem? rule)
    {
        if (rule is null) return null;
        var clean = new List<string>();
        if (rule.Hosts is not null)
        {
            foreach (var raw in rule.Hosts)
            {
                var host = (raw ?? "").Trim().ToLowerInvariant();
                if (host.StartsWith("*.", StringComparison.Ordinal)) host = host[2..];
                host = host.TrimStart('.');
                if (host.Length > 0 && IsValidHost(host) && !clean.Contains(host, StringComparer.Ordinal))
                {
                    clean.Add(host);
                    if (clean.Count >= 50) break;
                }
            }
        }
        if (clean.Count == 0) return null;
        clean.Sort(StringComparer.Ordinal);

        var name = TrimTruncate(rule.Name, 60);
        if (name.Length == 0) name = "custom";
        var kind = (rule.Kind ?? "").Trim().ToLowerInvariant();
        if (kind is not ("referer" or "direct" or "regex" or "json")) kind = "referer";

        string? OptionalText(string? value, int max)
        {
            if (value is null) return null;
            var trimmed = value.Trim();
            return trimmed.Length == 0 ? null : Truncate(trimmed, max);
        }

        return new SyncRuleItem
        {
            Name = name,
            Hosts = clean,
            Kind = kind,
            Pattern = OptionalText(rule.Pattern, 4000),
            Referer = OptionalText(rule.Referer, 1000),
            UrlTemplate = OptionalText(rule.UrlTemplate, 1000),
            Group = rule.Group is null ? null : NormalizeGroup(rule.Group),
        };
    }

    private static string RuleCanonical(SyncRuleItem rule)
    {
        var parts = new List<string>();
        void AddText(string label, string? value)
        {
            var text = value ?? "";
            parts.Add($"{label}={text.Length}:{text}");
        }
        AddText("name", rule.Name);
        AddText("hosts", string.Join(",", rule.Hosts ?? []));
        AddText("kind", rule.Kind);
        if (!string.IsNullOrEmpty(rule.Pattern)) AddText("pattern", rule.Pattern);
        if (!string.IsNullOrEmpty(rule.Referer)) AddText("referer", rule.Referer);
        if (!string.IsNullOrEmpty(rule.UrlTemplate)) AddText("urlTemplate", rule.UrlTemplate);
        if (rule.Group is not null)
        {
            if (rule.Group is long gl)
                parts.Add("group=i:" + gl.ToString(CultureInfo.InvariantCulture));
            else if (rule.Group is int gi)
                parts.Add("group=i:" + gi.ToString(CultureInfo.InvariantCulture));
            else
                AddText("group", Convert.ToString(rule.Group, CultureInfo.InvariantCulture));
        }
        return string.Join(";", parts);
    }

    public static List<SyncRuleItem> MergeRules(IEnumerable<SyncRuleItem>? left, IEnumerable<SyncRuleItem>? right)
    {
        var seen = new Dictionary<string, SyncRuleItem>(StringComparer.Ordinal);
        void Add(SyncRuleItem? raw)
        {
            var rule = NormalizeRule(raw);
            if (rule is null) return;
            var canonical = RuleCanonical(rule);
            if (!seen.ContainsKey(canonical)) seen[canonical] = rule;
        }
        foreach (var item in left ?? []) Add(item);
        foreach (var item in right ?? []) Add(item);
        return seen.Keys
            .OrderBy(k => k, StringComparer.Ordinal)
            .Take(RuleMax)
            .Select(k => seen[k])
            .ToList();
    }

    private static SyncProgressItem? NormalizeProgress(SyncProgressItem? item)
    {
        if (item is null) return null;
        var key = (item.Key ?? "").Trim();
        if (key.Length == 0 || key.Length > 2048) return null;
        return new SyncProgressItem
        {
            Key = key,
            PositionMs = Math.Max(0, item.PositionMs),
            DurationMs = Math.Max(0, item.DurationMs),
            Title = TrimTruncate(item.Title, 200),
            UpdatedAt = Math.Max(0, item.UpdatedAt),
        };
    }

    private static int CompareProgress(SyncProgressItem a, SyncProgressItem b)
    {
        var c = CompareText(a.Key, b.Key);
        if (c != 0) return c;
        c = CompareText(a.Title, b.Title);
        if (c != 0) return c;
        c = a.PositionMs.CompareTo(b.PositionMs);
        if (c != 0) return c;
        c = a.DurationMs.CompareTo(b.DurationMs);
        if (c != 0) return c;
        return a.UpdatedAt.CompareTo(b.UpdatedAt);
    }

    public static List<SyncProgressItem> MergeProgress(
        IEnumerable<SyncProgressItem>? left, IEnumerable<SyncProgressItem>? right)
    {
        var merged = new Dictionary<string, SyncProgressItem>(StringComparer.Ordinal);
        void Add(SyncProgressItem? raw)
        {
            var item = NormalizeProgress(raw);
            if (item is null) return;
            merged[item.Key] = PickEntry(
                merged.TryGetValue(item.Key, out var existing) ? existing : null,
                item, CompareProgress, x => x.UpdatedAt);
        }
        foreach (var item in left ?? []) Add(item);
        foreach (var item in right ?? []) Add(item);
        return merged.Keys
            .OrderBy(k => k, StringComparer.Ordinal)
            .Take(ProgressMax)
            .Select(k => merged[k])
            .ToList();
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
            Subscriptions = MergeSubscriptions(snapshot?.Subscriptions, null),
            Schedules = MergeSchedules(snapshot?.Schedules, null),
            Rules = MergeRules(snapshot?.Rules, null),
            Progress = MergeProgress(snapshot?.Progress, null),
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
            Subscriptions = MergeSubscriptions(l.Subscriptions, r.Subscriptions),
            Schedules = MergeSchedules(l.Schedules, r.Schedules),
            Rules = MergeRules(l.Rules, r.Rules),
            Progress = MergeProgress(l.Progress, r.Progress),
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
