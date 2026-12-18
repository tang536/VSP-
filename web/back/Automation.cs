using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Threading.Tasks;

class FeedItem
{
    public string Title { get; set; } = "";
    public string Url { get; set; } = "";
    public string Source { get; set; } = "";
    public long Time { get; set; }
}

class ApiTokenEntry
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string Hash { get; set; } = "";
    public string Scope { get; set; } = "read";
    public long CreatedAt { get; set; }
    public long LastUsedAt { get; set; }
}

class TokenCreateReq
{
    public string? Name { get; set; }
    public string? Scope { get; set; }
}

class NotificationUpdateReq
{
    public string? Kind { get; set; }
    public string? Url { get; set; }
    public bool? FeedEnabled { get; set; }
    public bool? RotateFeedToken { get; set; }
}

partial class WebStore
{
    public const int MaxFeedItems = 200;
    public const int MaxApiTokens = 50;

    private static string NewSecretToken(int bytes = 24)
        => Convert.ToHexString(RandomNumberGenerator.GetBytes(bytes)).ToLowerInvariant();

    private static string HashToken(string token)
        => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(token))).ToLowerInvariant();

    internal void NormalizeAutomationLocked()
    {
        _data.NotifyKind = NormalizeNotifyKind(_data.NotifyKind);
        _data.NotifyUrl = (_data.NotifyUrl ?? "").Trim();
        if (_data.NotifyUrl.Length > 2048) _data.NotifyUrl = _data.NotifyUrl[..2048];
        _data.FeedToken ??= "";
        _data.FeedItems ??= new List<FeedItem>();
        _data.FeedItems.RemoveAll(i => i is null);
        foreach (var item in _data.FeedItems)
        {
            item.Title ??= "";
            item.Url ??= "";
            item.Source ??= "";
        }
        if (_data.FeedItems.Count > MaxFeedItems)
            _data.FeedItems.RemoveRange(MaxFeedItems, _data.FeedItems.Count - MaxFeedItems);
        _data.ApiTokens ??= new List<ApiTokenEntry>();
        _data.ApiTokens.RemoveAll(t => t is null || string.IsNullOrWhiteSpace(t.Hash));
        foreach (var token in _data.ApiTokens)
        {
            token.Id = string.IsNullOrWhiteSpace(token.Id) ? Guid.NewGuid().ToString("N")[..12] : token.Id.Trim();
            token.Name = (token.Name ?? "").Trim();
            if (token.Name.Length > 80) token.Name = token.Name[..80];
            token.Hash = (token.Hash ?? "").Trim().ToLowerInvariant();
            token.Scope = NormalizeTokenScope(token.Scope);
        }
        _data.LastNotifyError ??= "";
    }

    public static string NormalizeNotifyKind(string? kind)
    {
        var value = (kind ?? "").Trim().ToLowerInvariant();
        return value is "webhook" or "ntfy" or "bark" or "telegram" or "wecom" ? value : "off";
    }

    public static string NormalizeTokenScope(string? scope)
        => string.Equals((scope ?? "").Trim(), "write", StringComparison.OrdinalIgnoreCase) ? "write" : "read";

    public static bool IsValidNotifyUrl(string? url)
    {
        var raw = (url ?? "").Trim();
        if (raw.Length == 0 || raw.Length > 2048) return false;
        if (!Uri.TryCreate(raw, UriKind.Absolute, out var uri)) return false;
        return (uri.Scheme == Uri.UriSchemeHttp || uri.Scheme == Uri.UriSchemeHttps)
            && !string.IsNullOrWhiteSpace(uri.Host)
            && !raw.Any(c => char.IsControl(c));
    }

    public string GetNotifyKind()
    {
        lock (_gate) return _data.NotifyKind;
    }

    public string GetNotifyUrl()
    {
        lock (_gate) return _data.NotifyUrl;
    }

    public object GetNotificationSettings()
    {
        lock (_gate)
        {
            return new
            {
                kind = _data.NotifyKind,
                url = _data.NotifyUrl,
                feedEnabled = _data.FeedEnabled,
                feedToken = _data.FeedToken,
                feedPath = _data.FeedEnabled && _data.FeedToken.Length > 0
                    ? $"/feed/{_data.FeedToken}.xml"
                    : "",
                lastNotifyAt = _data.LastNotifyAt,
                lastNotifyError = _data.LastNotifyError,
            };
        }
    }

    public object UpdateNotificationSettings(NotificationUpdateReq req)
    {
        lock (_gate)
        {
            if (req.Kind is not null)
                _data.NotifyKind = NormalizeNotifyKind(req.Kind);
            if (req.Url is not null)
            {
                var url = req.Url.Trim();
                if (url.Length > 0 && !IsValidNotifyUrl(url))
                    throw new ArgumentException("通知地址必须是有效的 http(s) URL");
                _data.NotifyUrl = url;
            }
            if (_data.NotifyKind != "off" && !IsValidNotifyUrl(_data.NotifyUrl))
                throw new ArgumentException("启用通知前请填写有效的 http(s) 通知地址");
            if (req.FeedEnabled is bool enabled)
            {
                _data.FeedEnabled = enabled;
                if (enabled && string.IsNullOrEmpty(_data.FeedToken))
                    _data.FeedToken = NewSecretToken();
            }
            if (req.RotateFeedToken == true)
            {
                _data.FeedToken = NewSecretToken();
                if (!_data.FeedEnabled) _data.FeedEnabled = true;
            }
            SaveLocked();
            return GetNotificationSettings();
        }
    }

    public string GetFeedToken()
    {
        lock (_gate) return _data.FeedEnabled ? _data.FeedToken : "";
    }

    public List<FeedItem> GetFeedItems(int limit = 50)
    {
        lock (_gate)
            return _data.FeedItems.Take(Math.Clamp(limit, 1, MaxFeedItems))
                .Select(i => new FeedItem { Title = i.Title, Url = i.Url, Source = i.Source, Time = i.Time })
                .ToList();
    }

    public void AddFeedItems(string subscriptionTitle, IEnumerable<FeedItem> items)
    {
        var incoming = items.Where(i => i is not null && !string.IsNullOrWhiteSpace(i.Url)).ToList();
        if (incoming.Count == 0) return;
        lock (_gate)
        {
            foreach (var item in incoming)
            {
                if (_data.FeedItems.Any(x => string.Equals(x.Url, item.Url, StringComparison.OrdinalIgnoreCase)))
                    continue;
                _data.FeedItems.Insert(0, new FeedItem
                {
                    Title = string.IsNullOrWhiteSpace(item.Title) ? subscriptionTitle : item.Title,
                    Url = item.Url.Trim(),
                    Source = string.IsNullOrWhiteSpace(item.Source) ? subscriptionTitle : item.Source,
                    Time = item.Time > 0 ? item.Time : DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
                });
            }
            if (_data.FeedItems.Count > MaxFeedItems)
                _data.FeedItems.RemoveRange(MaxFeedItems, _data.FeedItems.Count - MaxFeedItems);
            SaveLocked();
        }
    }

    public void SetNotifyResult(long at, string error)
    {
        lock (_gate)
        {
            _data.LastNotifyAt = at;
            _data.LastNotifyError = string.IsNullOrEmpty(error) ? "" : error[..Math.Min(error.Length, 200)];
            SaveLocked();
        }
    }

    public bool HasApiTokens
    {
        get { lock (_gate) return _data.ApiTokens.Count > 0; }
    }

    public bool MatchApiToken(string token, out string scope)
    {
        scope = "";
        if (string.IsNullOrWhiteSpace(token)) return false;
        var candidate = Convert.FromHexString(HashToken(token));
        lock (_gate)
        {
            foreach (var entry in _data.ApiTokens)
            {
                byte[] stored;
                try { stored = Convert.FromHexString(entry.Hash); }
                catch { continue; }
                if (stored.Length != candidate.Length
                    || !CryptographicOperations.FixedTimeEquals(stored, candidate)) continue;
                scope = NormalizeTokenScope(entry.Scope);
                var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
                if (now - entry.LastUsedAt > 60000)
                {
                    entry.LastUsedAt = now;
                    SaveLocked();
                }
                return true;
            }
        }
        return false;
    }

    public (ApiTokenEntry Entry, string Token) CreateApiToken(string? name, string? scope)
    {
        var normalizedName = (name ?? "").Trim();
        if (normalizedName.Length == 0) normalizedName = "API Token";
        if (normalizedName.Length > 80) normalizedName = normalizedName[..80];
        var normalizedScope = NormalizeTokenScope(scope);
        var rawToken = "vsp_" + NewSecretToken(24);
        var entry = new ApiTokenEntry
        {
            Id = Guid.NewGuid().ToString("N")[..12],
            Name = normalizedName,
            Hash = HashToken(rawToken),
            Scope = normalizedScope,
            CreatedAt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
            LastUsedAt = 0,
        };
        lock (_gate)
        {
            if (_data.ApiTokens.Count >= MaxApiTokens)
                throw new ArgumentException($"API 令牌数量已达上限（{MaxApiTokens} 个）");
            _data.ApiTokens.Add(entry);
            SaveLocked();
            return (new ApiTokenEntry
            {
                Id = entry.Id, Name = entry.Name, Hash = "", Scope = entry.Scope,
                CreatedAt = entry.CreatedAt, LastUsedAt = entry.LastUsedAt,
            }, rawToken);
        }
    }

    public List<object> ListApiTokens()
    {
        lock (_gate)
            return _data.ApiTokens.Select(t => (object)new
            {
                id = t.Id,
                name = t.Name,
                scope = t.Scope,
                createdAt = t.CreatedAt,
                lastUsedAt = t.LastUsedAt,
            }).ToList();
    }

    public bool RemoveApiToken(string id)
    {
        if (string.IsNullOrWhiteSpace(id)) return false;
        lock (_gate)
        {
            var removed = _data.ApiTokens.RemoveAll(t => t.Id == id) > 0;
            if (removed) SaveLocked();
            return removed;
        }
    }
}

/// <summary>极简 5 段 cron 解析（分 时 日 月 周），支持通配/列表/范围/步长。</summary>
static class CronSchedule
{
    private sealed class Field
    {
        public HashSet<int> Values { get; } = new();
        public bool Wildcard { get; set; }
        public bool Matches(int value) => Wildcard || Values.Contains(value);
    }

    public static bool TryValidate(string? expression, out string error)
        => TryParse(expression, out _, out error);

    private static bool TryParse(string? expression, out Field[] fields, out string error)
    {
        fields = Array.Empty<Field>();
        error = "";
        var raw = (expression ?? "").Trim();
        if (raw.Length == 0) { error = "cron 表达式不能为空"; return false; }
        var parts = raw.Split(' ', StringSplitOptions.RemoveEmptyEntries);
        if (parts.Length != 5)
        {
            error = "cron 表达式需要 5 段：分 时 日 月 周";
            return false;
        }
        var ranges = new (int Min, int Max)[]
        {
            (0, 59), (0, 23), (1, 31), (1, 12), (0, 7),
        };
        fields = new Field[5];
        for (var i = 0; i < 5; i++)
        {
            var field = new Field();
            foreach (var item in parts[i].Split(',', StringSplitOptions.RemoveEmptyEntries))
            {
                var segment = item.Trim();
                if (segment.Length == 0) { error = $"cron 第 {i + 1} 段为空"; return false; }
                var step = 1;
                var stepIndex = segment.IndexOf('/');
                if (stepIndex >= 0)
                {
                    if (!int.TryParse(segment[(stepIndex + 1)..], out step) || step <= 0)
                    {
                        error = $"cron 步长无效：{segment}";
                        return false;
                    }
                    segment = segment[..stepIndex];
                }
                int start, end;
                if (segment == "*")
                {
                    start = ranges[i].Min;
                    end = ranges[i].Max;
                }
                else if (segment.Contains('-'))
                {
                    var bounds = segment.Split('-', 2);
                    if (!int.TryParse(bounds[0], out start) || !int.TryParse(bounds[1], out end))
                    {
                        error = $"cron 范围无效：{item}";
                        return false;
                    }
                }
                else
                {
                    if (!int.TryParse(segment, out start)) { error = $"cron 数值无效：{item}"; return false; }
                    end = stepIndex >= 0 ? ranges[i].Max : start;
                }
                if (start < ranges[i].Min || end > ranges[i].Max || start > end)
                {
                    error = $"cron 第 {i + 1} 段超出范围：{item}";
                    return false;
                }
                for (var v = start; v <= end; v += step) field.Values.Add(v);
                if (segment == "*" && step == 1) field.Wildcard = true;
            }
            if (i == 4 && field.Values.Remove(7)) field.Values.Add(0);
            if (field.Values.Count == 0) { error = $"cron 第 {i + 1} 段没有有效值"; return false; }
            fields[i] = field;
        }
        return true;
    }

    private static readonly Dictionary<string, string> IanaToWindows = new(StringComparer.OrdinalIgnoreCase)
    {
        ["UTC"] = "UTC",
        ["Asia/Shanghai"] = "China Standard Time",
        ["Asia/Chongqing"] = "China Standard Time",
        ["Asia/Hong_Kong"] = "China Standard Time",
        ["Asia/Taipei"] = "Taipei Standard Time",
        ["Asia/Tokyo"] = "Tokyo Standard Time",
        ["Asia/Seoul"] = "Korea Standard Time",
        ["Asia/Singapore"] = "Singapore Standard Time",
        ["Asia/Kolkata"] = "India Standard Time",
        ["Asia/Dubai"] = "Arabian Standard Time",
        ["Europe/London"] = "GMT Standard Time",
        ["Europe/Paris"] = "Romance Standard Time",
        ["Europe/Berlin"] = "W. Europe Standard Time",
        ["Europe/Moscow"] = "Russian Standard Time",
        ["America/New_York"] = "Eastern Standard Time",
        ["America/Chicago"] = "Central Standard Time",
        ["America/Denver"] = "Mountain Standard Time",
        ["America/Los_Angeles"] = "Pacific Standard Time",
        ["Australia/Sydney"] = "AUS Eastern Standard Time",
        ["Pacific/Auckland"] = "New Zealand Standard Time",
    };

    private static TimeZoneInfo? ResolveTimeZone(string tzId)
    {
        if (tzId.Length == 0) return TimeZoneInfo.Utc;
        try { return TimeZoneInfo.FindSystemTimeZoneById(tzId); } catch { }
        if (IanaToWindows.TryGetValue(tzId, out var windowsId))
        {
            try { return TimeZoneInfo.FindSystemTimeZoneById(windowsId); } catch { }
        }
        try
        {
            if (TimeZoneInfo.TryConvertIanaIdToWindowsId(tzId, out var converted))
                return TimeZoneInfo.FindSystemTimeZoneById(converted);
        }
        catch { }
        try
        {
            if (TimeZoneInfo.TryConvertWindowsIdToIanaId(tzId, out var iana))
                return TimeZoneInfo.FindSystemTimeZoneById(iana);
        }
        catch { }
        return null;
    }

    public static bool TryNext(string? expression, string? timezone, long afterUnixMs, out long nextUnixMs, out string error)
    {
        nextUnixMs = 0;
        if (!TryParse(expression, out var fields, out error)) return false;
        var tzId = (timezone ?? "").Trim();
        TimeZoneInfo? tz = ResolveTimeZone(tzId);
        if (tz is null)
        {
            error = $"无法识别时区：{tzId}";
            return false;
        }
        // 从下一分钟整点开始找，最多向前查 366 天。
        var startUtc = DateTimeOffset.FromUnixTimeMilliseconds(Math.Max(0, afterUnixMs));
        var candidate = new DateTimeOffset(startUtc.Year, startUtc.Month, startUtc.Day,
            startUtc.Hour, startUtc.Minute, 0, TimeSpan.Zero).AddMinutes(1);
        var limit = candidate.AddDays(367);
        while (candidate <= limit)
        {
            var local = TimeZoneInfo.ConvertTime(candidate, tz);
            if (fields[0].Matches(local.Minute) && fields[1].Matches(local.Hour)
                && fields[3].Matches(local.Month))
            {
                var domOk = fields[2].Matches(local.Day);
                var dowOk = fields[4].Matches((int)local.DayOfWeek);
                var dayOk = fields[2].Wildcard && fields[4].Wildcard
                    ? true
                    : fields[2].Wildcard ? dowOk
                    : fields[4].Wildcard ? domOk
                    : (domOk || dowOk);
                if (dayOk)
                {
                    nextUnixMs = candidate.ToUnixTimeMilliseconds();
                    error = "";
                    return true;
                }
            }
            candidate = candidate.AddMinutes(1);
        }
        error = "cron 表达式在一年内没有可执行时间";
        return false;
    }
}

static class NotificationSender
{
    private static readonly HttpClient Http = new() { Timeout = TimeSpan.FromSeconds(8) };

    private static string CleanHeader(string? value)
        => (value ?? "").Replace("\r", " ").Replace("\n", " ").Trim();

    public static async Task<(bool Ok, string Error)> SendAsync(
        string kind, string url, string title, string body, string clickUrl, string? jsonBody = null)
    {
        try
        {
            if (kind == "off" || string.IsNullOrWhiteSpace(url)) return (false, "通知未启用");
            if (!WebStore.IsValidNotifyUrl(url)) return (false, "通知地址无效");
            var safeTitle = CleanHeader(title);
            var safeBody = body ?? "";
            HttpResponseMessage response;
            if (kind == "webhook")
            {
                using var request = new HttpRequestMessage(HttpMethod.Post, url);
                var payload = jsonBody ?? JsonSerializer.Serialize(new { title = safeTitle, body = safeBody, url = clickUrl });
                request.Content = new StringContent(payload, Encoding.UTF8, "application/json");
                request.Headers.TryAddWithoutValidation("X-VSP-Event", "notification");
                response = await Http.SendAsync(request);
            }
            else if (kind == "ntfy")
            {
                using var request = new HttpRequestMessage(HttpMethod.Post, url);
                request.Content = new StringContent(safeBody, Encoding.UTF8, "text/plain");
                request.Headers.TryAddWithoutValidation("Title", safeTitle);
                if (!string.IsNullOrWhiteSpace(clickUrl))
                    request.Headers.TryAddWithoutValidation("Click", clickUrl);
                response = await Http.SendAsync(request);
            }
            else if (kind == "bark")
            {
                var baseUrl = url.TrimEnd('/');
                var target = $"{baseUrl}/{Uri.EscapeDataString(safeTitle)}/{Uri.EscapeDataString(safeBody)}";
                if (!string.IsNullOrWhiteSpace(clickUrl)) target += $"?url={Uri.EscapeDataString(clickUrl)}";
                response = await Http.GetAsync(target);
            }
            else if (kind == "telegram")
            {
                // 支持 https://api.telegram.org/bot<token>/sendMessage?chat_id=<id>
                if (!Uri.TryCreate(url, UriKind.Absolute, out var tgUri)) return (false, "Telegram 地址无效");
                var query = Microsoft.AspNetCore.WebUtilities.QueryHelpers.ParseQuery(tgUri.Query);
                var chatId = query.TryGetValue("chat_id", out var chatValues) ? chatValues.ToString() : "";
                if (string.IsNullOrWhiteSpace(chatId)) return (false, "Telegram 地址缺少 chat_id");
                var endpoint = tgUri.GetLeftPart(UriPartial.Path);
                var text = safeBody.Length > 0 ? $"{safeTitle}\n{safeBody}" : safeTitle;
                var payload = JsonSerializer.Serialize(new { chat_id = chatId, text });
                using var request = new HttpRequestMessage(HttpMethod.Post, endpoint);
                request.Content = new StringContent(payload, Encoding.UTF8, "application/json");
                response = await Http.SendAsync(request);
            }
            else if (kind == "wecom")
            {
                var content = safeBody.Length > 0 ? $"{safeTitle}\n{safeBody}" : safeTitle;
                if (!string.IsNullOrWhiteSpace(clickUrl)) content += $"\n{clickUrl}";
                if (content.Length > 1800) content = content[..1800];
                var payload = JsonSerializer.Serialize(new
                {
                    msgtype = "text",
                    text = new { content },
                });
                using var request = new HttpRequestMessage(HttpMethod.Post, url);
                request.Content = new StringContent(payload, Encoding.UTF8, "application/json");
                response = await Http.SendAsync(request);
            }
            else
            {
                return (false, "未知通知类型");
            }
            using (response)
            {
                return response.IsSuccessStatusCode
                    ? (true, "")
                    : (false, $"HTTP {(int)response.StatusCode}");
            }
        }
        catch (Exception ex)
        {
            // 只返回异常类型，避免把含密钥的 URL 或请求头写进日志/界面。
            return (false, ex.GetType().Name);
        }
    }

    public static async Task SendSubscriptionAsync(WebStore store, SubscriptionEntry sub, List<FeedItem> items)
    {
        if (items.Count == 0) return;
        var kind = store.GetNotifyKind();
        var url = store.GetNotifyUrl();
        if (kind == "off" || string.IsNullOrWhiteSpace(url)) return;
        var title = $"{(string.IsNullOrWhiteSpace(sub.Title) ? "订阅" : sub.Title)} 有 {items.Count} 条更新";
        var body = string.Join("\n", items.Take(5).Select(i =>
            $"{(string.IsNullOrWhiteSpace(i.Title) ? i.Url : i.Title)}"));
        var json = JsonSerializer.Serialize(new
        {
            title,
            body,
            clickUrl = items[0].Url,
            subscription = new { id = sub.Id, title = sub.Title, url = sub.Url },
            items = items.Select(i => new { title = i.Title, url = i.Url, source = i.Source, time = i.Time }),
        });
        var result = await SendAsync(kind, url, title, body, items[0].Url, json);
        store.SetNotifyResult(DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(), result.Ok ? "" : result.Error);
    }
}

static class RssFeed
{
    public static string Build(WebStore store, string feedToken)
    {
        var items = store.GetFeedItems(50);
        var sb = new StringBuilder();
        sb.Append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.Append("<rss version=\"2.0\"><channel>\n");
        sb.Append("<title>VSP 解析订阅更新</title>\n");
        sb.Append("<link>/</link>\n");
        sb.Append("<description>由 VSP 解析订阅任务生成，链接含访问令牌，请勿公开分享。</description>\n");
        sb.Append("<language>zh-CN</language>\n");
        foreach (var item in items)
        {
            sb.Append("<item><title>").Append(SecurityElementEscape(item.Title)).Append("</title>");
            sb.Append("<link>").Append(SecurityElementEscape(item.Url)).Append("</link>");
            sb.Append("<guid isPermaLink=\"true\">").Append(SecurityElementEscape(item.Url)).Append("</guid>");
            sb.Append("<description>").Append(SecurityElementEscape(
                string.IsNullOrWhiteSpace(item.Source) ? item.Title : item.Source)).Append("</description>");
            var time = DateTimeOffset.FromUnixTimeMilliseconds(item.Time <= 0
                ? DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() : item.Time);
            sb.Append("<pubDate>").Append(time.ToString("r")).Append("</pubDate>");
            sb.Append("</item>\n");
        }
        sb.Append("</channel></rss>\n");
        return sb.ToString();
    }

    private static string SecurityElementEscape(string? value)
        => System.Security.SecurityElement.Escape(value ?? "") ?? "";
}
