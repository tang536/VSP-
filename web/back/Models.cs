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

// ---------------- 请求模型 ----------------
record ParseReq(string Url);

record PlaylistItemDto(string Url, string Title, string Source, int Duration = 0, bool LiveReplay = false);

record PlaylistChannelDto(string Title, string Uploader, string Avatar, int Total, string Source, string Url, bool HasMore);
record PlaylistPageResult(List<PlaylistItemDto> Items, int Offset, int Limit, bool HasMore, PlaylistChannelDto? Channel, string NextCursor);

class PlaylistReq
{
    public string Url { get; set; } = "";
    public int? Limit { get; set; }
    public int? Offset { get; set; }
    public string? Cursor { get; set; }
}

class DanmakuReq
{
    public string Url { get; set; } = "";
}

class TaskPriorityReq
{
    public string TaskId { get; set; } = "";
    public int Priority { get; set; }
}

class PlaylistDownloadReq
{
    public string? Url { get; set; }
    public List<PlaylistItemDto>? Items { get; set; }
    public int? Limit { get; set; }
    public string? FormatId { get; set; }
    public string? Kind { get; set; }
    public string? SaveDir { get; set; }
    public string? TitlePrefix { get; set; }
    public string? Uploader { get; set; }
    public string? NameTemplate { get; set; }
    public int? Priority { get; set; }
    public int? SpeedLimitKbps { get; set; }
}

class SubtitleReq
{
    public string Url { get; set; } = "";
}

record SubtitleOptionDto(string Code, string Name, bool Auto);

class SubtitleDownloadReq
{
    public string Url { get; set; } = "";
    public string? Title { get; set; }
    public List<string>? Langs { get; set; }
    public string? SaveDir { get; set; }
    public string? NameTemplate { get; set; }
    public string? Quality { get; set; }
    public string? Uploader { get; set; }
    public string? MediaId { get; set; }
    public string? Source { get; set; }
}

class PreviewInfoReq
{
    public string Url { get; set; } = "";
    public string? FormatId { get; set; }
    public string? HintUrl { get; set; }
    public bool? Fallback { get; set; }
    public string? AudioFormatId { get; set; }
}

class TrashIdReq
{
    public string Id { get; set; } = "";
}

class DuplicatesCleanReq
{
    public List<string>? Paths { get; set; }
}

class M3uImportReq
{
    public string? Content { get; set; }
    public string? SaveDir { get; set; }
    public string? Kind { get; set; }
    public string? TitlePrefix { get; set; }
    public string? NameTemplate { get; set; }
}

class RulesSaveReq
{
    public List<JsonElement>? Rules { get; set; }
}

class SubtitleBodyReq
{
    public string Url { get; set; } = "";
    public string? Title { get; set; }
    public string? Lang { get; set; }
    public string? NameTemplate { get; set; }
    public string? Quality { get; set; }
    public string? Uploader { get; set; }
    public string? MediaId { get; set; }
    public string? Source { get; set; }
}

class ChapterReq
{
    public double Start { get; set; }
    public double End { get; set; }
    public string? Title { get; set; }
}

class DownloadReq
{
    public string Url { get; set; } = "";
    public string? FormatId { get; set; }
    public string Kind { get; set; } = "video";
    public string? DirectUrl { get; set; }
    public string? Title { get; set; }
    public string? SaveDir { get; set; }
    public string? MediaId { get; set; }
    public string? Uploader { get; set; }
    public string? Source { get; set; }
    public string? NameTemplate { get; set; }
    public int? Priority { get; set; }
    public int? SpeedLimitKbps { get; set; }
    // 任意片段裁剪 / 按章节拆分（二者互斥）
    public double? StartSec { get; set; }
    public double? EndSec { get; set; }
    public bool? SplitChapters { get; set; }
    public List<ChapterReq>? Chapters { get; set; }
}

class AiConfigUpdateReq
{
    public string? BaseUrl { get; set; }
    public string? ApiKey { get; set; }
    public string? ChatModel { get; set; }
    public string? TranscribeModel { get; set; }
    public bool? ClearApiKey { get; set; }
}

class QuickDownloadReq
{
    public string? Url { get; set; }
    public List<string>? Urls { get; set; }
    public string? SaveDir { get; set; }
    public string? Kind { get; set; }
}

class HistoryUrlReq
{
    public string Url { get; set; } = "";
}

class ConfigUpdateReq
{
    public int? MaxConcurrentDownloads { get; set; }
    public bool? AutoSubtitles { get; set; }
    public string? Theme { get; set; }
    public string? AccentTheme { get; set; }
    public bool? SyncEnabled { get; set; }
    public string? ProxyUrl { get; set; }
    public string? NameTemplate { get; set; }
    public int? ParseTtlSeconds { get; set; }
    public int? SubtitleDelayMs { get; set; }
    public int? SubtitleFontScalePct { get; set; }
    public bool? SubtitleStroke { get; set; }
    public bool? SubtitleBg { get; set; }
    public int? SubtitleBottomPct { get; set; }
    public int? QueueMode { get; set; }
    public string? PostArchiveDir { get; set; }
    public bool? PostConvertAudio { get; set; }
    public bool? PostExtractCover { get; set; }
    public bool? PostWriteNfo { get; set; }
    public bool? PostWriteM3u { get; set; }
    public bool? PostCleanupTemp { get; set; }
}

class SyncHostReq
{
    public string? Host { get; set; }
}

class SyncPairReq
{
    public string? DeviceId { get; set; }
    public string? Host { get; set; }
}

class SyncRunReq
{
    public string? DeviceId { get; set; }
    public string? Host { get; set; }
}

// ---------------- 历史与设置 ----------------
class HistoryEntry
{
    public string Url { get; set; } = "";
    public string Title { get; set; } = "";
    public string Uploader { get; set; } = "";
    public string Source { get; set; } = "";
    public DateTime Time { get; set; } = DateTime.Now;
    public bool Favorite { get; set; }
}

record VersionInfo(string Android, int AndroidCode, string Desktop)
{
    public static VersionInfo Load(string contentRoot)
    {
        var starts = new List<string?> { contentRoot, AppContext.BaseDirectory, Directory.GetCurrentDirectory() };
        foreach (var start in starts)
        {
            if (string.IsNullOrWhiteSpace(start)) continue;
            var dir = new DirectoryInfo(start!);
            for (var i = 0; i < 8 && dir is not null; i++, dir = dir.Parent)
            {
                var file = Path.Combine(dir.FullName, "version.json");
                if (!File.Exists(file)) continue;
                try
                {
                    using var doc = JsonDocument.Parse(File.ReadAllText(file));
                    var root = doc.RootElement;
                    if (!root.TryGetProperty("android", out var android) &&
                        !root.TryGetProperty("desktop", out var _)) continue;
                    var av = android.ValueKind == JsonValueKind.Object &&
                             android.TryGetProperty("version", out var avp) &&
                             avp.ValueKind == JsonValueKind.String ? avp.GetString() ?? "" : "";
                    var ac = android.ValueKind == JsonValueKind.Object &&
                             android.TryGetProperty("versionCode", out var avc) &&
                             avc.ValueKind == JsonValueKind.Number && avc.TryGetInt32(out var code) ? code : 0;
                    var dv = root.TryGetProperty("desktop", out var desktop) &&
                             desktop.ValueKind == JsonValueKind.Object &&
                             desktop.TryGetProperty("version", out var dvp) &&
                             dvp.ValueKind == JsonValueKind.String ? dvp.GetString() ?? "" : "";
                    return new VersionInfo(av, ac, dv);
                }
                catch { }
            }
        }
        return new VersionInfo("", 0, "");
    }
}

record ParseOutcome(object Result, string Title, string Uploader, string Source);

class ParseMeta
{
    public string Title { get; init; } = "";
    public string Uploader { get; init; } = "";
    public string Source { get; init; } = "";

    public static ParseMeta FromJson(string json)
    {
        try
        {
            using var doc = JsonDocument.Parse(json);
            var root = doc.RootElement;
            string S(string k) => root.TryGetProperty(k, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() ?? "" : "";
            return new ParseMeta { Title = S("title"), Uploader = S("uploader"), Source = S("source") };
        }
        catch
        {
            return new ParseMeta();
        }
    }
}
