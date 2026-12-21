using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using Microsoft.Extensions.Hosting;

// ---------------- 订阅 / 定时下载 ----------------

class SubscriptionEntry
{
    public string Id { get; set; } = "";
    public string Url { get; set; } = "";
    public string Title { get; set; } = "";
    public string Kind { get; set; } = "video";
    public string SaveDir { get; set; } = "";
    public int IntervalMinutes { get; set; } = 360;
    public bool Enabled { get; set; } = true;
    public long CreatedAt { get; set; }
    public long UpdatedAt { get; set; }
    public long NextRunAt { get; set; }
    public long LastRunAt { get; set; }
    public string LastStatus { get; set; } = "";
    public string LastError { get; set; } = "";
    public int LastAdded { get; set; }
    public List<string> SeenUrls { get; set; } = new();
    public List<string> IncludeKeywords { get; set; } = new();
    public List<string> ExcludeKeywords { get; set; } = new();
    public int MinDurationSec { get; set; }
    public int MaxDurationSec { get; set; }
    public bool SkipShorts { get; set; }
    public bool SkipLiveReplay { get; set; }
    public int MaxPerRun { get; set; } = 50;
    public string NameTemplate { get; set; } = "";

    public SubscriptionEntry Clone() => new()
    {
        Id = Id,
        Url = Url,
        Title = Title,
        Kind = Kind,
        SaveDir = SaveDir,
        IntervalMinutes = IntervalMinutes,
        Enabled = Enabled,
        CreatedAt = CreatedAt,
        UpdatedAt = UpdatedAt,
        NextRunAt = NextRunAt,
        LastRunAt = LastRunAt,
        LastStatus = LastStatus,
        LastError = LastError,
        LastAdded = LastAdded,
        SeenUrls = new List<string>(SeenUrls ?? new List<string>()),
        IncludeKeywords = new List<string>(IncludeKeywords ?? new List<string>()),
        ExcludeKeywords = new List<string>(ExcludeKeywords ?? new List<string>()),
        MinDurationSec = MinDurationSec,
        MaxDurationSec = MaxDurationSec,
        SkipShorts = SkipShorts,
        SkipLiveReplay = SkipLiveReplay,
        MaxPerRun = MaxPerRun,
        NameTemplate = NameTemplate,
    };
}

class ScheduledDownloadEntry
{
    public string Id { get; set; } = "";
    public string Url { get; set; } = "";
    public string Title { get; set; } = "";
    public string Kind { get; set; } = "video";
    public string SaveDir { get; set; } = "";
    public long RunAt { get; set; }
    public long CreatedAt { get; set; }
    public long UpdatedAt { get; set; }
    public string Cron { get; set; } = "";
    public string Timezone { get; set; } = "";
    public string Status { get; set; } = "pending";
    public string TaskId { get; set; } = "";
    public string Error { get; set; } = "";

    public ScheduledDownloadEntry Clone() => new()
    {
        Id = Id,
        Url = Url,
        Title = Title,
        Kind = Kind,
        SaveDir = SaveDir,
        RunAt = RunAt,
        CreatedAt = CreatedAt,
        UpdatedAt = UpdatedAt,
        Cron = Cron,
        Timezone = Timezone,
        Status = Status,
        TaskId = TaskId,
        Error = Error,
    };
}

class SubscriptionReq
{
    public string? Url { get; set; }
    public string? Title { get; set; }
    public string? Kind { get; set; }
    public string? SaveDir { get; set; }
    public int? IntervalMinutes { get; set; }
    public bool? Enabled { get; set; }
    public bool? RunNow { get; set; }
    public List<string>? IncludeKeywords { get; set; }
    public List<string>? ExcludeKeywords { get; set; }
    public int? MinDurationSec { get; set; }
    public int? MaxDurationSec { get; set; }
    public bool? SkipShorts { get; set; }
    public bool? SkipLiveReplay { get; set; }
    public int? MaxPerRun { get; set; }
    public string? NameTemplate { get; set; }
}

class SubscriptionRunReq
{
    public string? Id { get; set; }
    public bool? Force { get; set; }
}

class ScheduleReq
{
    public string? Url { get; set; }
    public string? Title { get; set; }
    public string? Kind { get; set; }
    public string? SaveDir { get; set; }
    public long RunAt { get; set; }
    public string? Cron { get; set; }
    public string? Timezone { get; set; }
}

static class PlaylistUrls
{
    public static bool LooksLikeChannelUrl(string url)
    {
        if (!Uri.TryCreate((url ?? "").Trim(), UriKind.Absolute, out var uri)) return false;
        var host = (uri.Host ?? "").ToLowerInvariant();
        var path = (uri.AbsolutePath ?? "").TrimEnd('/').ToLowerInvariant();
        if (host.EndsWith("space.bilibili.com")) return true;
        if ((host.EndsWith("bilibili.com") || host.EndsWith("b23.tv"))
            && Regex.IsMatch(path, @"/space/\d+")) return true;
        if (host.EndsWith("youtube.com") || host.EndsWith("youtu.be"))
            return path.StartsWith("/@") || path.StartsWith("/channel/") || path.StartsWith("/c/")
                || path.StartsWith("/user/") || path.EndsWith("/videos") || path.EndsWith("/shorts")
                || path.EndsWith("/streams") || path.EndsWith("/playlists");
        if (host.EndsWith("douyin.com") || host.EndsWith("iesdouyin.com"))
            return path.Contains("/user/")
                && !Regex.IsMatch((url ?? "").Trim(), @"[?&](?:modal_id|vid|aweme_id)=\d{15,25}(?:[&#]|$)", RegexOptions.IgnoreCase);
        return path.Contains("/channel/") || path.Contains("/@");
    }

    public static bool IsPlaylistUrl(string url)
    {
        if (LooksLikeChannelUrl(url)) return true;
        if (string.IsNullOrWhiteSpace(url)) return false;
        return Regex.IsMatch(url, @"[?&](?:list|playlist)=|/playlist(?:/|\?|$)|/playlist\?|bilibili\.com/video/[^/?#]+.*[?&]p=\d+", RegexOptions.IgnoreCase);
    }
}

partial class WebStore
{
    public const int MinSubscriptionInterval = 15;
    public const int MaxSubscriptionInterval = 10080;
    private const int MaxSeenUrls = 500;

    public string ProxyUrl
    {
        get { lock (_gate) return _data.ProxyUrl ?? ""; }
        set { lock (_gate) { _data.ProxyUrl = NormalizeStoredProxy(value); SaveLocked(); } }
    }

    public static bool TryNormalizeProxy(string? value, out string normalized, out string error)
    {
        normalized = "";
        error = "";
        var raw = (value ?? "").Trim();
        if (raw.Length == 0) return true;
        if (raw.Length > 512 || raw.Any(c => char.IsControl(c) || char.IsWhiteSpace(c)))
        {
            error = "代理地址格式不正确";
            return false;
        }
        if (!Uri.TryCreate(raw, UriKind.Absolute, out var uri) || string.IsNullOrEmpty(uri.Host))
        {
            error = "代理地址需要形如 http://host:port 或 socks5://host:port";
            return false;
        }
        var scheme = uri.Scheme.ToLowerInvariant();
        if (scheme is not ("http" or "https" or "socks5" or "socks5h" or "socks4"))
        {
            error = "代理仅支持 http / https / socks5";
            return false;
        }
        normalized = raw.TrimEnd('/');
        return true;
    }

    public static string NormalizeStoredProxy(string? value)
        => TryNormalizeProxy(value, out var normalized, out _) ? normalized : "";

    private static string NewShortId() => Guid.NewGuid().ToString("N")[..12];

    private static bool IsHttpUrl(string? url)
    {
        var raw = (url ?? "").Trim();
        if (raw.Length == 0 || raw.Length > 2048) return false;
        if (!Uri.TryCreate(raw, UriKind.Absolute, out var uri)) return false;
        return (uri.Scheme == Uri.UriSchemeHttp || uri.Scheme == Uri.UriSchemeHttps)
            && !string.IsNullOrWhiteSpace(uri.Host);
    }

    private static string NormalizeKind(string? kind)
        => string.Equals((kind ?? "").Trim(), "audio", StringComparison.OrdinalIgnoreCase) ? "audio" : "video";

    private static int NormalizeInterval(int? minutes)
    {
        var value = minutes is int m && m > 0 ? m : 360;
        return Math.Clamp(value, MinSubscriptionInterval, MaxSubscriptionInterval);
    }

    private static List<string> NormalizeKeywordList(IEnumerable<string?>? values)
    {
        var result = new List<string>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var raw in values ?? Enumerable.Empty<string?>())
        {
            foreach (var piece in Regex.Split(raw ?? "", @"[,，;；\r\n]+"))
            {
                var k = Regex.Replace(piece.Trim(), @"\s+", " ");
                if (k.Length == 0 || !seen.Add(k)) continue;
                result.Add(k.Length > 60 ? k[..60] : k);
                if (result.Count >= 50) return result;
            }
        }
        return result;
    }

    internal static void NormalizeSubscriptionFilters(SubscriptionEntry s)
    {
        s.IncludeKeywords = NormalizeKeywordList(s.IncludeKeywords);
        s.ExcludeKeywords = NormalizeKeywordList(s.ExcludeKeywords);
        s.MinDurationSec = Math.Clamp(s.MinDurationSec, 0, 7 * 86400);
        s.MaxDurationSec = Math.Clamp(s.MaxDurationSec, 0, 7 * 86400);
        s.MaxPerRun = Math.Clamp(s.MaxPerRun <= 0 ? 50 : s.MaxPerRun, 1, 200);
        s.NameTemplate = (s.NameTemplate ?? "").Trim();
        if (s.NameTemplate.Length > 200) s.NameTemplate = s.NameTemplate[..200];
    }

    internal static void ApplySubscriptionFilters(SubscriptionEntry entry, SubscriptionReq req)
    {
        if (req.IncludeKeywords is not null) entry.IncludeKeywords = NormalizeKeywordList(req.IncludeKeywords);
        if (req.ExcludeKeywords is not null) entry.ExcludeKeywords = NormalizeKeywordList(req.ExcludeKeywords);
        if (req.MinDurationSec is int minDur) entry.MinDurationSec = Math.Clamp(minDur, 0, 7 * 86400);
        if (req.MaxDurationSec is int maxDur) entry.MaxDurationSec = Math.Clamp(maxDur, 0, 7 * 86400);
        if (req.SkipShorts is bool skipShorts) entry.SkipShorts = skipShorts;
        if (req.SkipLiveReplay is bool skipLive) entry.SkipLiveReplay = skipLive;
        if (req.MaxPerRun is int maxPerRun) entry.MaxPerRun = Math.Clamp(maxPerRun <= 0 ? 50 : maxPerRun, 1, 200);
        if (req.NameTemplate is not null)
        {
            var tpl = req.NameTemplate.Trim();
            entry.NameTemplate = tpl.Length > 200 ? tpl[..200] : tpl;
        }
        NormalizeSubscriptionFilters(entry);
    }

    internal void NormalizeSubscriptionsLocked()
    {
        _data.Subscriptions ??= new List<SubscriptionEntry>();
        _data.Subscriptions.RemoveAll(s => s is null);
        foreach (var s in _data.Subscriptions)
        {
            s.Id = string.IsNullOrWhiteSpace(s.Id) ? NewShortId() : s.Id.Trim();
            s.Url = (s.Url ?? "").Trim();
            s.Title = (s.Title ?? "").Trim();
            if (s.Title.Length > 200) s.Title = s.Title[..200];
            s.Kind = NormalizeKind(s.Kind);
            s.SaveDir = (s.SaveDir ?? "").Trim();
            s.IntervalMinutes = NormalizeInterval(s.IntervalMinutes);
            if (s.UpdatedAt <= 0) s.UpdatedAt = s.CreatedAt;
            s.LastStatus ??= "";
            s.LastError ??= "";
            s.SeenUrls ??= new List<string>();
            if (s.SeenUrls.Count > MaxSeenUrls)
                s.SeenUrls.RemoveRange(0, s.SeenUrls.Count - MaxSeenUrls);
            NormalizeSubscriptionFilters(s);
        }
        _data.ScheduledDownloads ??= new List<ScheduledDownloadEntry>();
        _data.ScheduledDownloads.RemoveAll(s => s is null);
        foreach (var s in _data.ScheduledDownloads)
        {
            s.Id = string.IsNullOrWhiteSpace(s.Id) ? NewShortId() : s.Id.Trim();
            s.Url = (s.Url ?? "").Trim();
            s.Title = (s.Title ?? "").Trim();
            if (s.Title.Length > 200) s.Title = s.Title[..200];
            s.Kind = NormalizeKind(s.Kind);
            s.SaveDir = (s.SaveDir ?? "").Trim();
            s.Cron = (s.Cron ?? "").Trim();
            s.Timezone = (s.Timezone ?? "").Trim();
            if (string.IsNullOrEmpty(s.Status)) s.Status = "pending";
            if (s.UpdatedAt <= 0) s.UpdatedAt = s.CreatedAt;
            s.TaskId ??= "";
            s.Error ??= "";
        }
    }

    public List<SubscriptionEntry> GetSubscriptions()
    {
        lock (_gate)
            return _data.Subscriptions.Select(s => s.Clone()).ToList();
    }

    public SubscriptionEntry UpsertSubscription(SubscriptionReq req)
    {
        var url = (req.Url ?? "").Trim();
        if (!IsHttpUrl(url)) throw new ArgumentException("请输入有效的 http(s) 链接");
        var kind = NormalizeKind(req.Kind);
        var title = (req.Title ?? "").Trim();
        if (title.Length > 200) title = title[..200];
        var saveDir = (req.SaveDir ?? "").Trim();
        if (saveDir.Length > 512) throw new ArgumentException("保存目录过长");
        var interval = NormalizeInterval(req.IntervalMinutes);
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();

        lock (_gate)
        {
            var entry = _data.Subscriptions.FirstOrDefault(s =>
                string.Equals(s.Url, url, StringComparison.OrdinalIgnoreCase));
            if (entry is null)
            {
                if (_data.Subscriptions.Count >= 200)
                    throw new ArgumentException("订阅数量已达上限（200 条）");
                entry = new SubscriptionEntry
                {
                    Id = NewShortId(),
                    Url = url,
                    CreatedAt = now,
                    UpdatedAt = now,
                    Enabled = req.Enabled ?? true,
                    NextRunAt = (req.RunNow == true) ? now : now + interval * 60000L,
                };
                _data.Subscriptions.Add(entry);
            }
            else
            {
                entry.UpdatedAt = Math.Max(now, entry.UpdatedAt + 1);
            }
            entry.Kind = kind;
            if (!string.IsNullOrEmpty(title) || entry.Title.Length == 0) entry.Title = title;
            entry.SaveDir = saveDir;
            entry.IntervalMinutes = interval;
            if (req.Enabled is bool enabled) entry.Enabled = enabled;
            if (req.RunNow == true) entry.NextRunAt = now;
            else if (entry.NextRunAt <= 0) entry.NextRunAt = now + interval * 60000L;
            else if (entry.Enabled) entry.NextRunAt = Math.Min(entry.NextRunAt, now + interval * 60000L);
            entry.SeenUrls ??= new List<string>();
            ApplySubscriptionFilters(entry, req);
            SaveLocked();
            return entry.Clone();
        }
    }

    public bool RemoveSubscription(string id)
    {
        if (string.IsNullOrWhiteSpace(id)) return false;
        lock (_gate)
        {
            var removed = _data.Subscriptions.RemoveAll(s => s.Id == id) > 0;
            if (removed) SaveLocked();
            return removed;
        }
    }

    public List<ScheduledDownloadEntry> GetSchedules()
    {
        lock (_gate)
            return _data.ScheduledDownloads.Select(s => s.Clone()).OrderBy(s => s.RunAt).ToList();
    }

    public ScheduledDownloadEntry AddSchedule(ScheduleReq req)
    {
        var url = (req.Url ?? "").Trim();
        if (!IsHttpUrl(url)) throw new ArgumentException("请输入有效的 http(s) 链接");
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var kind = NormalizeKind(req.Kind);
        var title = (req.Title ?? "").Trim();
        if (title.Length > 200) title = title[..200];
        var saveDir = (req.SaveDir ?? "").Trim();
        if (saveDir.Length > 512) throw new ArgumentException("保存目录过长");
        var cron = (req.Cron ?? "").Trim();
        var timezone = (req.Timezone ?? "").Trim();
        long runAt;
        if (cron.Length > 0)
        {
            if (timezone.Length == 0) timezone = "Asia/Shanghai";
            if (!CronSchedule.TryNext(cron, timezone, now, out runAt, out var cronError))
                throw new ArgumentException(cronError);
        }
        else
        {
            if (req.RunAt <= 0) throw new ArgumentException("需要提供执行时间 runAt（毫秒时间戳）或 cron 表达式");
            if (req.RunAt > now + 365L * 86400000L) throw new ArgumentException("定时时间不能超过一年");
            runAt = Math.Max(req.RunAt, now);
        }

        lock (_gate)
        {
            if (_data.ScheduledDownloads.Count(s => s.Status is "pending" or "queued") >= 200)
                throw new ArgumentException("待执行的定时任务过多（上限 200 条）");
            var entry = new ScheduledDownloadEntry
            {
                Id = NewShortId(),
                Url = url,
                Title = title,
                Kind = kind,
                SaveDir = saveDir,
                RunAt = runAt,
                CreatedAt = now,
                UpdatedAt = now,
                Cron = cron,
                Timezone = timezone,
                Status = "pending",
                TaskId = "",
                Error = "",
            };
            _data.ScheduledDownloads.Add(entry);
            SaveLocked();
            return entry.Clone();
        }
    }

    internal void RescheduleRecurringSchedule(string id, long nextRunAt, string error)
    {
        lock (_gate)
        {
            var entry = _data.ScheduledDownloads.FirstOrDefault(s => s.Id == id);
            if (entry is null) return;
            entry.Status = "pending";
            entry.RunAt = nextRunAt;
            entry.Error = string.IsNullOrEmpty(error) ? "" : error[..Math.Min(error.Length, 300)];
            SaveLocked();
        }
    }

    public bool RemoveSchedule(string id)
    {
        if (string.IsNullOrWhiteSpace(id)) return false;
        lock (_gate)
        {
            var removed = _data.ScheduledDownloads.RemoveAll(s => s.Id == id) > 0;
            if (removed) SaveLocked();
            return removed;
        }
    }

    internal List<SubscriptionEntry> SnapshotSubscriptionsForRun()
    {
        lock (_gate) return _data.Subscriptions.Select(s => s.Clone()).ToList();
    }

    internal void RecordSubscriptionRun(string id, long now, int added, string status, string error, IEnumerable<string> newlySeen)
    {
        lock (_gate)
        {
            var entry = _data.Subscriptions.FirstOrDefault(s => s.Id == id);
            if (entry is null) return;
            entry.LastRunAt = now;
            entry.LastStatus = status;
            entry.LastError = string.IsNullOrEmpty(error) ? "" : error[..Math.Min(error.Length, 300)];
            entry.LastAdded = added;
            entry.NextRunAt = entry.Enabled ? now + entry.IntervalMinutes * 60000L : 0;
            entry.SeenUrls ??= new List<string>();
            foreach (var u in newlySeen)
            {
                if (string.IsNullOrWhiteSpace(u)) continue;
                if (entry.SeenUrls.Any(x => string.Equals(x, u, StringComparison.OrdinalIgnoreCase))) continue;
                entry.SeenUrls.Add(u);
            }
            if (entry.SeenUrls.Count > MaxSeenUrls)
                entry.SeenUrls.RemoveRange(0, entry.SeenUrls.Count - MaxSeenUrls);
            SaveLocked();
        }
    }

    internal List<ScheduledDownloadEntry> SnapshotSchedulesForRun()
    {
        lock (_gate)
            return _data.ScheduledDownloads.Where(s => s.Status == "pending")
                .Select(s => s.Clone()).OrderBy(s => s.RunAt).ToList();
    }

    internal void UpdateScheduleResult(string id, string status, string taskId, string error)
    {
        lock (_gate)
        {
            var entry = _data.ScheduledDownloads.FirstOrDefault(s => s.Id == id);
            if (entry is null) return;
            entry.Status = status;
            entry.TaskId = taskId ?? "";
            entry.Error = string.IsNullOrEmpty(error) ? "" : error[..Math.Min(error.Length, 300)];
            SaveLocked();
        }
    }
}

static class SubscriptionFilter
{
    private static readonly Regex ShortsToken = new(@"(^|[\s#])shorts($|[\s#])", RegexOptions.IgnoreCase);

    public static bool Allows(SubscriptionEntry sub, PlaylistItemDto item)
    {
        var title = item.Title ?? "";
        var url = item.Url ?? "";
        var hay = (title + " " + url).ToLowerInvariant();
        if (sub.IncludeKeywords is { Count: > 0 } include
            && !include.Any(k => !string.IsNullOrWhiteSpace(k) && hay.Contains(k.ToLowerInvariant())))
            return false;
        if (sub.ExcludeKeywords is { Count: > 0 } exclude
            && exclude.Any(k => !string.IsNullOrWhiteSpace(k) && hay.Contains(k.ToLowerInvariant())))
            return false;
        var duration = Math.Max(0, item.Duration);
        if (sub.MinDurationSec > 0 && duration < sub.MinDurationSec) return false;
        if (sub.MaxDurationSec > 0 && duration > sub.MaxDurationSec) return false;
        if (sub.SkipShorts)
        {
            if (url.Contains("/shorts/", StringComparison.OrdinalIgnoreCase)
                || title.Contains("#shorts", StringComparison.OrdinalIgnoreCase)
                || ShortsToken.IsMatch(title))
                return false;
        }
        if (sub.SkipLiveReplay)
        {
            if (item.LiveReplay) return false;
            if (hay.Contains("直播回放") || hay.Contains("直播录像")
                || hay.Contains("live replay") || hay.Contains("live_replay")
                || hay.Contains("/replay/"))
                return false;
        }
        return true;
    }
}

sealed class SubscriptionService : IHostedService, IDisposable
{
    private readonly WebStore _store;
    private readonly DownloadTaskManager _mgr;
    private readonly string _defaultDir;
    private readonly Func<string, int, Task<(List<PlaylistItemDto> Items, string? Error)>> _fetchPlaylist;
    private readonly SemaphoreSlim _runGate = new(1, 1);
    private Timer? _timer;
    private int _processing;
    private bool _disposed;

    public SubscriptionService(
        WebStore store,
        DownloadTaskManager mgr,
        string defaultDir,
        Func<string, int, Task<(List<PlaylistItemDto> Items, string? Error)>> fetchPlaylist)
    {
        _store = store;
        _mgr = mgr;
        _defaultDir = defaultDir;
        _fetchPlaylist = fetchPlaylist;
    }

    public Task StartAsync(CancellationToken cancellationToken)
    {
        // 后台每 30 秒检查一次到期的订阅与定时下载；HTTP 请求仍可手动触发立即检查。
        _timer = new Timer(_ => SafeProcess(), null, TimeSpan.FromSeconds(20), TimeSpan.FromSeconds(30));
        return Task.CompletedTask;
    }

    public Task StopAsync(CancellationToken cancellationToken)
    {
        try { _timer?.Change(Timeout.Infinite, Timeout.Infinite); } catch { }
        return Task.CompletedTask;
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        try { _timer?.Dispose(); } catch { }
        _runGate.Dispose();
    }

    private void SafeProcess()
    {
        // 上一轮还没结束就跳过本轮，避免慢网络下定时器回调堆积。
        if (Interlocked.Exchange(ref _processing, 1) == 1) return;
        _ = Task.Run(async () =>
        {
            try
            {
                await RunSubscriptionsAsync(null, false);
                await RunSchedulesAsync();
            }
            catch { }
            finally
            {
                Interlocked.Exchange(ref _processing, 0);
            }
        });
    }

    public async Task<object> RunSubscriptionsAsync(string? id, bool force)
    {
        await _runGate.WaitAsync();
        try
        {
            var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            var subs = _store.SnapshotSubscriptionsForRun();
            var results = new List<object>();
            foreach (var sub in subs)
            {
                var selected = string.IsNullOrWhiteSpace(id)
                    || string.Equals(sub.Id, id, StringComparison.Ordinal);
                if (!selected) continue;
                if (string.IsNullOrWhiteSpace(id))
                {
                    if (!sub.Enabled && !force) continue;
                    if (!force && (sub.NextRunAt <= 0 || sub.NextRunAt > now)) continue;
                }
                else if (!force && (sub.NextRunAt <= 0 || sub.NextRunAt > now))
                {
                    continue;
                }

                var audio = string.Equals(sub.Kind, "audio", StringComparison.OrdinalIgnoreCase);
                var fmt = audio ? "audio:best" : "best";
                var kind = audio ? "audio" : "video";
                var dir = string.IsNullOrWhiteSpace(sub.SaveDir) ? _defaultDir : sub.SaveDir;

                var items = new List<PlaylistItemDto>();
                string? error = null;
                try
                {
                    if (PlaylistUrls.IsPlaylistUrl(sub.Url))
                    {
                        var (fetched, fetchError) = await _fetchPlaylist(sub.Url, 100);
                        items = fetched ?? new List<PlaylistItemDto>();
                        error = fetchError;
                    }
                    else
                    {
                        items.Add(new PlaylistItemDto(sub.Url, string.IsNullOrWhiteSpace(sub.Title) ? "订阅更新" : sub.Title, "subscription"));
                    }
                }
                catch (Exception ex)
                {
                    error = ex.Message;
                }

                int added = 0, skipped = 0, failed = 0, filtered = 0;
                var maxPerRun = Math.Clamp(sub.MaxPerRun <= 0 ? 50 : sub.MaxPerRun, 1, 200);
                var newlySeen = new List<string>();
                var newItems = new List<FeedItem>();
                if (string.IsNullOrEmpty(error))
                {
                    try { Directory.CreateDirectory(dir); }
                    catch (Exception ex) { error = $"下载目录不可用：{ex.Message}"; }
                }
                if (string.IsNullOrEmpty(error))
                {
                    foreach (var item in items)
                    {
                        if (added >= maxPerRun) break;
                        if (item is null) continue;
                        var u = (item.Url ?? "").Trim();
                        if (!IsHttpUrlForService(u)) continue;
                        if (!SubscriptionFilter.Allows(sub, item))
                        {
                            filtered++;
                            continue;
                        }
                        var seen = new HashSet<string>(sub.SeenUrls, StringComparer.OrdinalIgnoreCase);
                        foreach (var seenUrl in newlySeen) seen.Add(seenUrl);
                        if (seen.Contains(u)) { skipped++; continue; }
                        if (_mgr.HasActiveUrl(u, fmt))
                        {
                            skipped++;
                            newlySeen.Add(u);
                            continue;
                        }
                        try
                        {
                            var title = string.IsNullOrWhiteSpace(item.Title)
                                ? (string.IsNullOrWhiteSpace(sub.Title) ? "订阅更新" : sub.Title)
                                : item.Title.Trim();
                            var source = string.IsNullOrWhiteSpace(item.Source) ? "subscription" : item.Source;
                            _mgr.Enqueue(new DownloadReq
                            {
                                Url = u,
                                FormatId = fmt,
                                Kind = kind,
                                Title = title,
                                SaveDir = dir,
                                Uploader = sub.Title,
                                Source = source,
                                NameTemplate = sub.NameTemplate,
                            }, dir);
                            newlySeen.Add(u);
                            newItems.Add(new FeedItem
                            {
                                Title = title,
                                Url = u,
                                Source = string.IsNullOrWhiteSpace(sub.Title) ? source : sub.Title,
                                Time = now,
                            });
                            added++;
                        }
                        catch (Exception ex)
                        {
                            failed++;
                            error ??= ex.Message;
                        }
                    }
                }

                var status = string.IsNullOrEmpty(error)
                    ? (added > 0 ? "ok" : "idle")
                    : "error";
                _store.RecordSubscriptionRun(sub.Id, now, added, status, error ?? "", newlySeen);
                if (newItems.Count > 0)
                {
                    _store.AddFeedItems(sub.Title, newItems);
                    try { await NotificationSender.SendSubscriptionAsync(_store, sub, newItems); } catch { }
                }
                results.Add(new
                {
                    id = sub.Id,
                    url = sub.Url,
                    title = sub.Title,
                    status,
                    added,
                    skipped,
                    filtered,
                    failed,
                    error = error ?? "",
                });
            }
            return results;
        }
        finally
        {
            _runGate.Release();
        }
    }

    private static bool IsHttpUrlForService(string url)
    {
        if (!Uri.TryCreate(url, UriKind.Absolute, out var uri)) return false;
        return (uri.Scheme == Uri.UriSchemeHttp || uri.Scheme == Uri.UriSchemeHttps)
            && !string.IsNullOrWhiteSpace(uri.Host);
    }

    public async Task<int> RunSchedulesAsync()
    {
        await _runGate.WaitAsync();
        try
        {
            var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            var due = _store.SnapshotSchedulesForRun().Where(s => s.RunAt <= now).Take(50).ToList();
            var ran = 0;
            foreach (var sched in due)
            {
                try
                {
                    var audio = string.Equals(sched.Kind, "audio", StringComparison.OrdinalIgnoreCase);
                    var fmt = audio ? "audio:best" : "best";
                    var kind = audio ? "audio" : "video";
                    var dir = string.IsNullOrWhiteSpace(sched.SaveDir) ? _defaultDir : sched.SaveDir;
                    Directory.CreateDirectory(dir);
                    if (_mgr.HasActiveUrl(sched.Url, fmt))
                    {
                        FinishSchedule(sched, now, "done", "", "相同链接已在队列中");
                        continue;
                    }
                    var task = _mgr.Enqueue(new DownloadReq
                    {
                        Url = sched.Url,
                        FormatId = fmt,
                        Kind = kind,
                        Title = string.IsNullOrWhiteSpace(sched.Title) ? "定时下载" : sched.Title,
                        SaveDir = dir,
                        Source = "schedule",
                    }, dir);
                    FinishSchedule(sched, now, "done", task.TaskId, "");
                    ran++;
                }
                catch (Exception ex)
                {
                    FinishSchedule(sched, now, "error", "", ex.Message);
                }
            }
            return ran;
        }
        finally
        {
            _runGate.Release();
        }
    }

    private void FinishSchedule(ScheduledDownloadEntry sched, long now, string status, string taskId, string error)
    {
        if (!string.IsNullOrWhiteSpace(sched.Cron))
        {
            if (CronSchedule.TryNext(sched.Cron, sched.Timezone, now, out var nextRunAt, out var cronError))
            {
                _store.RescheduleRecurringSchedule(sched.Id, nextRunAt, error);
                return;
            }
            error = string.IsNullOrEmpty(error) ? cronError : $"{error}；{cronError}";
        }
        _store.UpdateScheduleResult(sched.Id, status, taskId, error);
    }
}
