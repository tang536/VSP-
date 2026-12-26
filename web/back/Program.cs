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
using System.Security.Cryptography.X509Certificates;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Text;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Mvc;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging;

var builder = WebApplication.CreateBuilder(args);



var presetUrls = Environment.GetEnvironmentVariable("ASPNETCORE_URLS");
int port = 80;
var envPort = Environment.GetEnvironmentVariable("VSP_PORT");
if (int.TryParse(envPort, out var ep) && ep > 0 && ep <= 65535) port = ep;
var portArg = Array.IndexOf(args, "--port");
if (portArg >= 0 && portArg + 1 < args.Length && int.TryParse(args[portArg + 1], out var ap) && ap > 0 && ap <= 65535) port = ap;


var bindHost = (Environment.GetEnvironmentVariable("VSP_WEB_HOST") ?? "").Trim();
if (string.IsNullOrEmpty(bindHost)) bindHost = "127.0.0.1";
if (bindHost is "*" or "+" or "0.0.0.0") bindHost = "0.0.0.0";
var urlHost = bindHost.Contains(':') && !bindHost.StartsWith('[') ? $"[{bindHost}]" : bindHost;
if (string.IsNullOrWhiteSpace(presetUrls))
{
    port = FirstFreePort(port);
    
    
    X509Certificate2? httpsCert = null;
    var certPfx = (Environment.GetEnvironmentVariable("VSP_WEB_CERT_PFX") ?? "").Trim();
    var certPfxPassword = Environment.GetEnvironmentVariable("VSP_WEB_CERT_PASSWORD") ?? "";
    var certPem = (Environment.GetEnvironmentVariable("VSP_WEB_CERT_PEM") ?? "").Trim();
    var certKey = (Environment.GetEnvironmentVariable("VSP_WEB_CERT_KEY") ?? "").Trim();
    try
    {
        if (certPfx.Length > 0 && File.Exists(certPfx))
            httpsCert = X509CertificateLoader.LoadPkcs12FromFile(certPfx, certPfxPassword, X509KeyStorageFlags.EphemeralKeySet);
        else if (certPem.Length > 0 && certKey.Length > 0 && File.Exists(certPem) && File.Exists(certKey))
            httpsCert = X509Certificate2.CreateFromPemFile(certPem, certKey);
        else if (certPfx.Length > 0 || certPem.Length > 0)
            Console.Error.WriteLine("已配置 HTTPS 证书环境变量，但证书文件不存在，继续仅监听 HTTP。");
    }
    catch (Exception ex)
    {
        Console.Error.WriteLine($"加载 HTTPS 证书失败，继续仅监听 HTTP：{ex.GetType().Name}");
        httpsCert = null;
    }
    if (httpsCert is not null)
    {
        var httpsPort = 8443;
        var httpsPortEnv = Environment.GetEnvironmentVariable("VSP_WEB_HTTPS_PORT");
        if (int.TryParse(httpsPortEnv, out var hp) && hp > 0 && hp <= 65535) httpsPort = hp;
        builder.WebHost.ConfigureKestrel(o =>
            o.ConfigureHttpsDefaults(h => h.ServerCertificate = httpsCert));
        builder.WebHost.UseUrls($"http://{urlHost}:{port};https://{urlHost}:{httpsPort}");
    }
    else
    {
        builder.WebHost.UseUrls($"http://{urlHost}:{port}");
    }
}



var webToken = (Environment.GetEnvironmentVariable("VSP_WEB_TOKEN") ?? "").Trim();
if (webToken.Length == 0)
    webToken = (Environment.GetEnvironmentVariable("VSP_WEB_PASSWORD") ?? "").Trim();
var webTokenHash = webToken.Length > 0
    ? Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(webToken))).ToLowerInvariant()
    : "";

static bool TokenMatches(string expected, string candidate)
{
    if (string.IsNullOrEmpty(expected) || string.IsNullOrEmpty(candidate)) return false;
    var a = SHA256.HashData(Encoding.UTF8.GetBytes(expected));
    var b = SHA256.HashData(Encoding.UTF8.GetBytes(candidate));
    return CryptographicOperations.FixedTimeEquals(a, b);
}


var contentRoot = builder.Environment.ContentRootPath;
var wwwroot = Path.Combine(contentRoot, "wwwroot");
var devFrontDist = Path.GetFullPath(Path.Combine(contentRoot, "..", "front", "dist"));
if (!Directory.Exists(wwwroot) && Directory.Exists(devFrontDist))
{
    wwwroot = devFrontDist;
}


var saveDir = Path.Combine(
    Environment.GetFolderPath(Environment.SpecialFolder.UserProfile),
    "Downloads", "VSP解析");
try { Directory.CreateDirectory(saveDir); }
catch (Exception ex) { Console.Error.WriteLine($"下载目录不可写，将使用临时目录：{ex.Message}"); saveDir = Path.GetTempPath(); }

static int FirstFreePort(int start)
{
    for (int p = start; p < start + 24 && p <= 65535; p++)
    {
        try
        {
            
            
            using var probe = new System.Net.Sockets.Socket(
                System.Net.Sockets.AddressFamily.InterNetwork,
                System.Net.Sockets.SocketType.Stream,
                System.Net.Sockets.ProtocolType.Tcp);
            probe.ExclusiveAddressUse = true;
            probe.Bind(new System.Net.IPEndPoint(System.Net.IPAddress.Any, p));
            return p;
        }
        catch (System.Net.Sockets.SocketException) {           }
    }
    return start;
}

static string ResolveDataDir()
{
    var env = Environment.GetEnvironmentVariable("VSP_DATA_DIR");
    var dir = !string.IsNullOrWhiteSpace(env)
        ? env!
        : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "VSP解析");
    try { Directory.CreateDirectory(dir); return dir; }
    catch
    {
        var tmp = Path.Combine(Path.GetTempPath(), "VSP解析");
        try { Directory.CreateDirectory(tmp); } catch { }
        return tmp;
    }
}

static bool LooksLikeChannelUrl(string url) => PlaylistUrls.LooksLikeChannelUrl(url);

static string JsonStr(JsonElement e, string key)
    => e.ValueKind == JsonValueKind.Object && e.TryGetProperty(key, out var v) && v.ValueKind == JsonValueKind.String
        ? v.GetString() ?? "" : "";

static int JsonInt(JsonElement e, string key)
{
    if (e.ValueKind != JsonValueKind.Object || !e.TryGetProperty(key, out var v)) return 0;
    if (v.ValueKind == JsonValueKind.Number)
    {
        if (v.TryGetInt32(out var n)) return n;
        if (v.TryGetDouble(out var d)) return (int)Math.Round(d);
    }
    if (v.ValueKind == JsonValueKind.String && int.TryParse(v.GetString(), out var parsed)) return parsed;
    return 0;
}

static bool JsonBool(JsonElement e, string key)
    => e.ValueKind == JsonValueKind.Object && e.TryGetProperty(key, out var v)
        && (v.ValueKind == JsonValueKind.True || (v.ValueKind == JsonValueKind.Number && v.TryGetInt32(out var n) && n != 0));

static async Task<(PlaylistPageResult? Page, string? Error)> FetchPlaylistPageAsync(
    string url, int limit, int offset, string cursor, WebStore webStore)
{
    var json = await VspBridge.PlaylistAsync(url, limit, webStore.ProxyUrl, webStore.CookieFileOrEmpty,
        Math.Max(0, offset), cursor ?? "");
    using var doc = JsonDocument.Parse(json);
    var root = doc.RootElement;
    if (JsonStr(root, "status") == "error")
    {
        var msg = JsonStr(root, "error");
        return (null, string.IsNullOrWhiteSpace(msg) ? "读取合集失败" : msg);
    }
    var list = new List<PlaylistItemDto>();
    if (root.TryGetProperty("items", out var arr) && arr.ValueKind == JsonValueKind.Array)
    {
        foreach (var it in arr.EnumerateArray())
        {
            if (it.ValueKind != JsonValueKind.Object) continue;
            var u = JsonStr(it, "url");
            if (string.IsNullOrWhiteSpace(u)) continue;
            list.Add(new PlaylistItemDto(u, JsonStr(it, "title"), JsonStr(it, "source"),
                Math.Max(0, JsonInt(it, "duration")), JsonBool(it, "liveReplay")));
        }
    }
    if (list.Count > limit) list = list.Take(limit).ToList();
    PlaylistChannelDto? channel = null;
    if (root.TryGetProperty("channel", out var ch) && ch.ValueKind == JsonValueKind.Object)
    {
        channel = new PlaylistChannelDto(
            JsonStr(ch, "title"), JsonStr(ch, "uploader"), JsonStr(ch, "avatar"),
            Math.Max(0, JsonInt(ch, "total")), JsonStr(ch, "source"), JsonStr(ch, "url"),
            JsonBool(ch, "hasMore"));
    }
    var page = new PlaylistPageResult(
        list,
        Math.Max(0, JsonInt(root, "offset")),
        Math.Clamp(limit, 1, 500),
        JsonBool(root, "hasMore"),
        channel,
        JsonStr(root, "nextCursor"));
    return (page, null);
}

static async Task<(List<PlaylistItemDto> Items, string? Error)> FetchPlaylistItemsAsync(string url, int limit, WebStore webStore)
{
    var (page, error) = await FetchPlaylistPageAsync(url, limit, 0, "", webStore);
    return (page?.Items ?? new List<PlaylistItemDto>(), error);
}

var dataDir = ResolveDataDir();
if (string.IsNullOrWhiteSpace(Environment.GetEnvironmentVariable("VSP_STATE_DIR")))
    Environment.SetEnvironmentVariable("VSP_STATE_DIR", Path.Combine(dataDir, "engine"));
var store = new WebStore(dataDir);
var versions = VersionInfo.Load(contentRoot);
var trashManager = new TrashManager(dataDir);
var liveHub = new LiveEventHub();
var manager = new DownloadTaskManager(saveDir, store, trashManager);
var webSync = new WebSyncManager(store, port);
builder.Services.AddSingleton(store);
builder.Services.AddSingleton(trashManager);
builder.Services.AddSingleton(liveHub);
builder.Services.AddSingleton(manager);
builder.Services.AddSingleton(webSync);
builder.Services.AddSingleton(new YtDlpRunner(store));
var subscriptionService = new SubscriptionService(store, manager, saveDir,
    (u, lim) => FetchPlaylistItemsAsync(u, lim, store));
builder.Services.AddSingleton(subscriptionService);
builder.Services.AddHostedService(sp => sp.GetRequiredService<SubscriptionService>());
builder.Services.AddHostedService<LiveEventsPublisher>();

var app = builder.Build();


app.Use(async (context, next) =>
{
    WebSecurity.ApplySecurityHeaders(context);
    await next();
});



app.Use(async (context, next) =>
{
    if (context.Request.Path.StartsWithSegments("/api")
        && WebSecurity.IsStateChangingRequest(context)
        && !WebSecurity.IsSameOriginApiRequest(context))
    {
        context.Response.StatusCode = StatusCodes.Status403Forbidden;
        await context.Response.WriteAsJsonAsync(new { error = "跨站请求被拒绝" });
        return;
    }
    await next();
});





var authLimiter = new AuthFailureLimiter();
app.Use(async (context, next) =>
{
    if (!context.Request.Path.StartsWithSegments("/api"))
    {
        await next();
        return;
    }

    var clientKey = WebSecurity.ClientKey(context);
    if (authLimiter.IsBlocked(clientKey, out var retryAfter))
    {
        context.Response.StatusCode = StatusCodes.Status429TooManyRequests;
        context.Response.Headers.RetryAfter = Math.Max(1, (int)Math.Ceiling(retryAfter.TotalSeconds)).ToString();
        await context.Response.WriteAsJsonAsync(new { error = "令牌尝试过于频繁，请稍后再试" });
        return;
    }

    string supplied = "";
    var authHeader = context.Request.Headers.Authorization.ToString();
    if (authHeader.StartsWith("Bearer ", StringComparison.OrdinalIgnoreCase)) supplied = authHeader[7..].Trim();
    if (supplied.Length == 0) supplied = context.Request.Headers["X-VSP-Token"].ToString().Trim();

    bool hasMaster = webToken.Length > 0;
    bool masterOk = hasMaster && supplied.Length > 0 && TokenMatches(webToken, supplied);
    if (hasMaster && !masterOk)
    {
        var cookie = context.Request.Cookies["vsp_token"];
        masterOk = !string.IsNullOrEmpty(cookie)
            && string.Equals(cookie, webTokenHash, StringComparison.OrdinalIgnoreCase);
    }
    bool apiOk = false;
    var apiScope = "";
    if (!masterOk && supplied.Length > 0)
        apiOk = store.MatchApiToken(supplied, out apiScope);
    
    bool openLocal = !hasMaster && supplied.Length == 0;
    if (!masterOk && !apiOk && !openLocal)
    {
        if (supplied.Length > 0) authLimiter.RecordFailure(clientKey);
        context.Response.StatusCode = StatusCodes.Status401Unauthorized;
        await context.Response.WriteAsJsonAsync(new { error = "需要访问令牌", authRequired = true });
        return;
    }
    if (apiOk && !string.Equals(apiScope, "write", StringComparison.Ordinal)
        && WebSecurity.IsStateChangingRequest(context))
    {
        context.Response.StatusCode = StatusCodes.Status403Forbidden;
        await context.Response.WriteAsJsonAsync(new { error = "该 API 令牌只有只读权限" });
        return;
    }
    authLimiter.RecordSuccess(clientKey);
    if (masterOk && hasMaster
        && !string.Equals(context.Request.Cookies["vsp_token"], webTokenHash, StringComparison.OrdinalIgnoreCase))
    {
        context.Response.Cookies.Append("vsp_token", webTokenHash, new CookieOptions
        {
            HttpOnly = true,
            SameSite = SameSiteMode.Strict,
            Secure = context.Request.IsHttps,
            Path = "/",
            MaxAge = TimeSpan.FromDays(30),
        });
    }
    await next();
});



app.MapGet("/api/config", (WebStore webStore) => Results.Ok(new
{
    saveDir,
    maxConcurrentDownloads = webStore.MaxConcurrentDownloads,
    autoSubtitles = webStore.AutoSubtitles,
    theme = webStore.Theme,
    accentTheme = webStore.AccentTheme,
    syncEnabled = webStore.SyncEnabled,
    proxyUrl = webStore.ProxyUrl,
    nameTemplate = webStore.NameTemplate,
    parseTtlSeconds = webStore.ParseTtlSeconds,
    subtitleDelayMs = webStore.SubtitleDelayMs,
    subtitleFontScalePct = webStore.SubtitleFontScalePct,
    subtitleStroke = webStore.SubtitleStroke,
    subtitleBg = webStore.SubtitleBg,
    subtitleBottomPct = webStore.SubtitleBottomPct,
    queueMode = webStore.QueueMode,
    postArchiveDir = webStore.PostArchiveDir,
    postConvertAudio = webStore.PostConvertAudio,
    postExtractCover = webStore.PostExtractCover,
    postWriteNfo = webStore.PostWriteNfo,
    postWriteM3u = webStore.PostWriteM3u,
    postCleanupTemp = webStore.PostCleanupTemp,
    cookieCount = webStore.GetCookieStats().Count,
    androidVersion = versions.Android,
    androidVersionCode = versions.AndroidCode,
    desktopVersion = versions.Desktop,
}));

app.MapPost("/api/config", (ConfigUpdateReq req, WebStore webStore, DownloadTaskManager mgr) =>
{
    if (req.ProxyUrl is not null)
    {
        if (!WebStore.TryNormalizeProxy(req.ProxyUrl, out var normalizedProxy, out var proxyError))
            return Results.BadRequest(new { detail = proxyError });
        webStore.ProxyUrl = normalizedProxy;
    }
    if (req.MaxConcurrentDownloads is int n)
    {
        webStore.MaxConcurrentDownloads = n;
        mgr.Reschedule();
    }
    if (req.AutoSubtitles is bool autoSubs) webStore.AutoSubtitles = autoSubs;
    if (!string.IsNullOrWhiteSpace(req.Theme)) webStore.Theme = req.Theme!;
    if (!string.IsNullOrWhiteSpace(req.AccentTheme)) webStore.AccentTheme = req.AccentTheme!;
    if (req.SyncEnabled is bool syncEnabled) webStore.SyncEnabled = syncEnabled;
    if (req.NameTemplate is not null) webStore.NameTemplate = req.NameTemplate;
    if (req.ParseTtlSeconds is int parseTtl) webStore.ParseTtlSeconds = parseTtl;
    if (req.SubtitleDelayMs is int subDelay) webStore.SubtitleDelayMs = subDelay;
    if (req.SubtitleFontScalePct is int subScale) webStore.SubtitleFontScalePct = subScale;
    if (req.SubtitleStroke is bool subStroke) webStore.SubtitleStroke = subStroke;
    if (req.SubtitleBg is bool subBg) webStore.SubtitleBg = subBg;
    if (req.SubtitleBottomPct is int subBottom) webStore.SubtitleBottomPct = subBottom;
    if (req.QueueMode is int queueMode) webStore.QueueMode = queueMode;
    if (req.PostArchiveDir is not null) webStore.PostArchiveDir = req.PostArchiveDir;
    if (req.PostConvertAudio is bool postAudio) webStore.PostConvertAudio = postAudio;
    if (req.PostExtractCover is bool postCover) webStore.PostExtractCover = postCover;
    if (req.PostWriteNfo is bool postNfo) webStore.PostWriteNfo = postNfo;
    if (req.PostWriteM3u is bool postM3u) webStore.PostWriteM3u = postM3u;
    if (req.PostCleanupTemp is bool postCleanup) webStore.PostCleanupTemp = postCleanup;
    return Results.Ok(new
    {
        ok = true,
        maxConcurrentDownloads = webStore.MaxConcurrentDownloads,
        autoSubtitles = webStore.AutoSubtitles,
        theme = webStore.Theme,
        accentTheme = webStore.AccentTheme,
        syncEnabled = webStore.SyncEnabled,
        proxyUrl = webStore.ProxyUrl,
        nameTemplate = webStore.NameTemplate,
        parseTtlSeconds = webStore.ParseTtlSeconds,
        subtitleDelayMs = webStore.SubtitleDelayMs,
        subtitleFontScalePct = webStore.SubtitleFontScalePct,
        subtitleStroke = webStore.SubtitleStroke,
        subtitleBg = webStore.SubtitleBg,
        subtitleBottomPct = webStore.SubtitleBottomPct,
        queueMode = webStore.QueueMode,
        postArchiveDir = webStore.PostArchiveDir,
        postConvertAudio = webStore.PostConvertAudio,
        postExtractCover = webStore.PostExtractCover,
        postWriteNfo = webStore.PostWriteNfo,
        postWriteM3u = webStore.PostWriteM3u,
        postCleanupTemp = webStore.PostCleanupTemp,
        cookieCount = webStore.GetCookieStats().Count,
    });
});



app.MapGet("/api/ai/config", async () =>
{
    try
    {
        var json = await VspBridge.AiConfigGetAsync();
        return Results.Text(json, "application/json; charset=utf-8");
    }
    catch (Exception ex)
    {
        return Results.BadRequest(new { detail = "读取 AI 配置失败：" + ex.Message });
    }
});

app.MapPost("/api/ai/config", async (AiConfigUpdateReq req) =>
{
    try
    {
        var payload = new Dictionary<string, object?>();
        if (req.BaseUrl is not null) payload["baseUrl"] = req.BaseUrl;
        if (req.ApiKey is not null) payload["apiKey"] = req.ApiKey;
        if (req.ChatModel is not null) payload["chatModel"] = req.ChatModel;
        if (req.TranscribeModel is not null) payload["transcribeModel"] = req.TranscribeModel;
        if (req.ClearApiKey is bool clear) payload["clearApiKey"] = clear;
        var json = await VspBridge.AiConfigSetAsync(JsonSerializer.Serialize(payload));
        return Results.Text(json, "application/json; charset=utf-8");
    }
    catch (Exception ex)
    {
        return Results.BadRequest(new { detail = ex.Message });
    }
});

app.MapPost("/api/ai/operation", async (HttpRequest request, WebStore webStore) =>
{
    try
    {
        if (request.ContentLength is > 12 * 1024 * 1024)
            return Results.BadRequest(new { detail = "AI 请求内容过大" });
        using var reader = new StreamReader(request.Body, Encoding.UTF8);
        var body = await reader.ReadToEndAsync();
        if (body.Length > 12 * 1024 * 1024)
            return Results.BadRequest(new { detail = "AI 请求内容过大" });
        if (string.IsNullOrWhiteSpace(body))
            return Results.BadRequest(new { detail = "AI 请求不能为空" });
        try
        {
            using var check = JsonDocument.Parse(body);
            if (check.RootElement.ValueKind != JsonValueKind.Object)
                return Results.BadRequest(new { detail = "AI 请求参数格式不正确" });
        }
        catch (JsonException)
        {
            return Results.BadRequest(new { detail = "AI 请求参数不是有效 JSON" });
        }
        var json = await VspBridge.AiOperationAsync(body, webStore.ProxyUrl, webStore.CookieFileOrEmpty);
        return Results.Text(json, "application/json; charset=utf-8");
    }
    catch (Exception ex)
    {
        return Results.BadRequest(new { detail = ex.Message });
    }
});


app.MapGet("/api/config/export", (WebStore webStore) =>
{
    var bytes = Encoding.UTF8.GetBytes(webStore.ExportConfigJson());
    return Results.File(bytes, "application/json; charset=utf-8", $"VSP配置-{DateTime.Now:yyyyMMdd}.json");
});

app.MapPost("/api/config/import", async (HttpRequest request, WebStore webStore) =>
{
    try
    {
        if (request.ContentLength is > 4 * 1024 * 1024)
            return Results.BadRequest(new { detail = "配置文件过大" });
        using var reader = new StreamReader(request.Body, Encoding.UTF8);
        var body = await reader.ReadToEndAsync();
        if (body.Length > 4 * 1024 * 1024)
            return Results.BadRequest(new { detail = "配置文件过大" });
        var merged = webStore.ImportConfigJson(body);
        return Results.Ok(new
        {
            ok = true,
            history = merged.History.Count,
            favorites = merged.History.Count(h => h.Favorite),
            subscriptions = merged.Subscriptions.Count,
            schedules = merged.Schedules.Count,
            rules = merged.Rules.Count,
            progress = merged.Progress.Count,
            settingsHash = webStore.SettingsHash,
        });
    }
    catch (ArgumentException ex)
    {
        return Results.BadRequest(new { detail = ex.Message });
    }
});


app.MapGet("/api/open-folder", () =>
{
    var dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads");
    if (!Directory.Exists(dir)) Directory.CreateDirectory(dir);
    System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo
    {
        FileName = dir,
        UseShellExecute = true,
    });
    return Results.Ok(new { dir });
});

app.MapPost("/api/parse", async (ParseReq req, YtDlpRunner yt, WebStore webStore, ILoggerFactory logger) =>
{
    if (string.IsNullOrWhiteSpace(req.Url))
        return Results.BadRequest(new { detail = "URL 不能为空" });
    Exception? firstError = null;
    
    if (!LooksLikeChannelUrl(req.Url))
    {
        try
        {
            var outcome = await yt.ParseAsync(req.Url);
            webStore.AddHistory(req.Url, outcome.Title, outcome.Uploader, outcome.Source);
            return Results.Ok(outcome.Result);
        }
        catch (Exception ex) { firstError = ex; }
    }
    
    
    try
    {
        var json = await VspBridge.ParseAsync(req.Url, webStore.ProxyUrl, webStore.CookieFileOrEmpty);
        
        
        if (string.IsNullOrWhiteSpace(json) || !json.TrimStart().StartsWith("{"))
            throw new Exception("解析引擎没有返回结果，请重试");
        var meta = ParseMeta.FromJson(json);
        webStore.AddHistory(req.Url, meta.Title, meta.Uploader, meta.Source);
        return Results.Text(json, "application/json");
    }
    catch (Exception ex2)
    {
        var note = firstError is null
            ? $"App 引擎：{ex2.Message}"
            : $"{firstError.Message}；App 引擎：{ex2.Message}";
        return Results.BadRequest(new { detail = note });
    }
});



app.MapPost("/api/playlist", async (PlaylistReq req, WebStore webStore) =>
{
    if (string.IsNullOrWhiteSpace(req.Url))
        return Results.BadRequest(new { detail = "URL 不能为空" });
    try
    {
        var limit = Math.Clamp(req.Limit ?? 200, 1, 500);
        var offset = Math.Max(0, req.Offset ?? 0);
        var cursor = (req.Cursor ?? "").Trim();
        var (page, error) = await FetchPlaylistPageAsync(req.Url.Trim(), limit, offset, cursor, webStore);
        if (!string.IsNullOrWhiteSpace(error) || page is null)
            return Results.BadRequest(new { detail = string.IsNullOrWhiteSpace(error) ? "读取合集失败" : error });
        return Results.Ok(new
        {
            items = page.Items,
            count = page.Items.Count,
            offset = page.Offset,
            limit = page.Limit,
            hasMore = page.HasMore,
            channel = page.Channel ?? new PlaylistChannelDto("", "", "", 0, "", req.Url.Trim(), false),
            nextCursor = page.NextCursor,
        });
    }
    catch (Exception ex)
    {
        return Results.BadRequest(new { detail = "读取合集失败：" + ex.Message });
    }
});

app.MapPost("/api/danmaku", async (DanmakuReq req, WebStore webStore) =>
{
    if (string.IsNullOrWhiteSpace(req.Url))
        return Results.BadRequest(new { detail = "URL 不能为空" });
    try
    {
        var json = await VspBridge.DanmakuJsonAsync(req.Url.Trim(), webStore.ProxyUrl, webStore.CookieFileOrEmpty);
        using var doc = JsonDocument.Parse(json);
        if (JsonStr(doc.RootElement, "status") == "error")
        {
            var msg = JsonStr(doc.RootElement, "error");
            return Results.BadRequest(new { detail = string.IsNullOrWhiteSpace(msg) ? "读取弹幕失败" : msg });
        }
        return Results.Text(json, "application/json");
    }
    catch (Exception ex)
    {
        return Results.BadRequest(new { detail = "读取弹幕失败：" + ex.Message });
    }
});

app.MapPost("/api/playlist/download", async (PlaylistDownloadReq req, DownloadTaskManager mgr, WebStore webStore) =>
{
    var limit = Math.Clamp(req.Limit ?? 200, 1, 500);
    var items = (req.Items ?? new List<PlaylistItemDto>())
        .Where(i => i is not null && !string.IsNullOrWhiteSpace(i.Url))
        .Select(i => new PlaylistItemDto(i.Url.Trim(), (i.Title ?? "").Trim(), (i.Source ?? "").Trim()))
        .ToList();
    if (items.Count == 0)
    {
        if (string.IsNullOrWhiteSpace(req.Url))
            return Results.BadRequest(new { detail = "缺少合集链接或条目" });
        try
        {
            var (fetched, error) = await FetchPlaylistItemsAsync(req.Url.Trim(), limit, webStore);
            if (!string.IsNullOrWhiteSpace(error))
                return Results.BadRequest(new { detail = error });
            items = fetched;
        }
        catch (Exception ex)
        {
            return Results.BadRequest(new { detail = "读取合集失败：" + ex.Message });
        }
    }
    if (items.Count > limit) items = items.Take(limit).ToList();
    if (items.Count == 0)
        return Results.BadRequest(new { detail = "合集里没有可下载的条目" });

    var audioOnly = string.Equals(req.Kind, "audio", StringComparison.OrdinalIgnoreCase);
    var fmt = string.IsNullOrWhiteSpace(req.FormatId)
        ? (audioOnly ? "audio:best" : "best") : req.FormatId!.Trim();
    var kind = audioOnly ? "audio" : "video";
    var dir = string.IsNullOrWhiteSpace(req.SaveDir) ? saveDir : req.SaveDir!;
    try { Directory.CreateDirectory(dir); }
    catch (Exception ex) { return Results.BadRequest(new { detail = $"下载目录不可用：{ex.Message}" }); }

    int added = 0, skipped = 0, failed = 0;
    string? firstError = null;
    var taskIds = new List<string>();
    var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
    foreach (var item in items)
    {
        var u = item.Url;
        if (!u.StartsWith("http://", StringComparison.OrdinalIgnoreCase) &&
            !u.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
        {
            failed++;
            continue;
        }
        if (!seen.Add(u)) continue;
        var title = ((req.TitlePrefix ?? "").Trim() + " " + item.Title).Trim();
        if (string.IsNullOrWhiteSpace(title)) title = "播放列表条目";
        if (mgr.HasActiveUrl(u, fmt)) { skipped++; continue; }
        try
        {
            var task = mgr.Enqueue(new DownloadReq
            {
                Url = u,
                FormatId = fmt,
                Kind = kind,
                Title = title,
                SaveDir = dir,
                Source = string.IsNullOrWhiteSpace(item.Source) ? "playlist" : item.Source,
                Uploader = req.Uploader ?? "",
                MediaId = "",
                NameTemplate = (req.NameTemplate ?? "").Trim(),
                Priority = req.Priority ?? 0,
                SpeedLimitKbps = req.SpeedLimitKbps ?? 0,
            }, dir);
            added++;
            taskIds.Add(task.TaskId);
        }
        catch (Exception ex)
        {
            failed++;
            firstError ??= ex.Message;
        }
    }
    return Results.Ok(new
    {
        count = added,
        total = seen.Count,
        skipped,
        failed,
        error = firstError ?? "",
        taskIds,
    });
});



app.MapPost("/api/subtitles", async (SubtitleReq req, WebStore webStore) =>
{
    if (string.IsNullOrWhiteSpace(req.Url))
        return Results.BadRequest(new { detail = "URL 不能为空" });
    try
    {
        var json = await VspBridge.SubtitlesListAsync(req.Url.Trim(), webStore.ProxyUrl, webStore.CookieFileOrEmpty);
        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;
        if (root.TryGetProperty("status", out var st) && st.ValueKind == JsonValueKind.String &&
            st.GetString() == "error")
        {
            var msg = root.TryGetProperty("error", out var ev) && ev.ValueKind == JsonValueKind.String
                ? ev.GetString() : "读取在线字幕列表失败";
            return Results.BadRequest(new { detail = string.IsNullOrWhiteSpace(msg) ? "读取在线字幕列表失败" : msg });
        }
        var list = new List<SubtitleOptionDto>();
        if (root.TryGetProperty("items", out var arr) && arr.ValueKind == JsonValueKind.Array)
        {
            foreach (var it in arr.EnumerateArray())
            {
                if (it.ValueKind != JsonValueKind.Object) continue;
                string S(string k) => it.TryGetProperty(k, out var v) && v.ValueKind == JsonValueKind.String
                    ? v.GetString() ?? "" : "";
                var code = S("code").Trim();
                if (string.IsNullOrWhiteSpace(code)) continue;
                var name = S("name").Trim();
                var auto = it.TryGetProperty("auto", out var a) && a.ValueKind == JsonValueKind.True;
                list.Add(new SubtitleOptionDto(code, string.IsNullOrWhiteSpace(name) ? code : name, auto));
            }
        }
        return Results.Ok(new { items = list, count = list.Count });
    }
    catch (Exception ex)
    {
        return Results.BadRequest(new { detail = "读取在线字幕列表失败：" + ex.Message });
    }
});

app.MapPost("/api/subtitles/download", async (SubtitleDownloadReq req, WebStore webStore) =>
{
    if (string.IsNullOrWhiteSpace(req.Url))
        return Results.BadRequest(new { detail = "URL 不能为空" });
    var dir = string.IsNullOrWhiteSpace(req.SaveDir) ? saveDir : req.SaveDir!;
    try { Directory.CreateDirectory(dir); }
    catch (Exception ex) { return Results.BadRequest(new { detail = $"下载目录不可用：{ex.Message}" }); }

    var langs = new List<string>();
    foreach (var raw in req.Langs ?? new List<string>())
    {
        var lang = (raw ?? "").Trim();
        if (!langs.Contains(lang, StringComparer.OrdinalIgnoreCase)) langs.Add(lang);
        if (langs.Count >= 10) break;
    }
    if (langs.Count == 0) langs.Add("");

    var files = new List<object>();
    var errors = new List<string>();
    foreach (var lang in langs)
    {
        try
        {
            var json = await VspBridge.SubtitlesAsync(
                req.Url.Trim(), req.Title ?? "", lang, dir, req.NameTemplate ?? "",
                req.Quality ?? "", req.Uploader ?? "", req.MediaId ?? "", req.Source ?? "",
                webStore.ProxyUrl, webStore.CookieFileOrEmpty);
            using var doc = JsonDocument.Parse(json);
            var root = doc.RootElement;
            if (root.TryGetProperty("status", out var st) && st.ValueKind == JsonValueKind.String &&
                st.GetString() == "error")
            {
                var msg = root.TryGetProperty("error", out var ev) && ev.ValueKind == JsonValueKind.String
                    ? ev.GetString() ?? "字幕下载失败" : "字幕下载失败";
                throw new Exception(msg);
            }
            string S(string k) => root.TryGetProperty(k, out var v) && v.ValueKind == JsonValueKind.String
                ? v.GetString() ?? "" : "";
            var name = S("name");
            var path = S("path");
            if (string.IsNullOrWhiteSpace(name)) name = Path.GetFileName(path);
            if (string.IsNullOrWhiteSpace(name)) throw new Exception("引擎没有返回字幕文件");
            files.Add(new
            {
                name,
                path,
                lang = S("lang"),
                label = S("label"),
            });
        }
        catch (Exception ex)
        {
            errors.Add(string.IsNullOrWhiteSpace(ex.Message) ? "字幕下载失败" : ex.Message);
        }
    }
    return Results.Ok(new
    {
        count = files.Count,
        files,
        failed = errors.Count,
        error = errors.FirstOrDefault() ?? "",
    });
});


app.MapPost("/api/preview-info", async (PreviewInfoReq req, WebStore webStore) =>
{
    if (string.IsNullOrWhiteSpace(req.Url))
        return Results.BadRequest(new { detail = "URL 不能为空" });
    try
    {
        var json = await VspBridge.PreviewInfoAsync(
            req.Url.Trim(), req.FormatId ?? "", req.HintUrl ?? "", req.Fallback ?? false,
            webStore.ProxyUrl, webStore.CookieFileOrEmpty, req.AudioFormatId ?? "");
        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;
        string S(string k) => root.TryGetProperty(k, out var v) && v.ValueKind == JsonValueKind.String
            ? v.GetString() ?? "" : "";
        var chapters = new List<object>();
        if (root.TryGetProperty("chapters", out var chArr) && chArr.ValueKind == JsonValueKind.Array)
        {
            foreach (var ch in chArr.EnumerateArray())
            {
                if (ch.ValueKind != JsonValueKind.Object) continue;
                string CS(string k) => ch.TryGetProperty(k, out var cv) && cv.ValueKind == JsonValueKind.String
                    ? cv.GetString() ?? "" : "";
                int CN(string k) => ch.TryGetProperty(k, out var cv) && cv.ValueKind == JsonValueKind.Number
                    ? cv.GetInt32() : 0;
                chapters.Add(new { start = CN("start"), end = CN("end"), title = CS("title") });
            }
        }
        var audioTracks = new List<object>();
        if (root.TryGetProperty("audioTracks", out var atArr) && atArr.ValueKind == JsonValueKind.Array)
        {
            foreach (var at in atArr.EnumerateArray())
            {
                if (at.ValueKind != JsonValueKind.Object) continue;
                string AS(string k) => at.TryGetProperty(k, out var av) && av.ValueKind == JsonValueKind.String
                    ? av.GetString() ?? "" : "";
                int AN(string k) => at.TryGetProperty(k, out var av) && av.ValueKind == JsonValueKind.Number
                    ? av.GetInt32() : 0;
                audioTracks.Add(new
                {
                    formatId = AS("formatId"),
                    label = AS("label"),
                    ext = AS("ext"),
                    language = AS("language"),
                    bitrate = AN("bitrate"),
                });
            }
        }
        return Results.Ok(new
        {
            url = S("url"),
            audioUrl = S("audioUrl"),
            kind = S("kind"),
            ext = S("ext"),
            quality = S("quality"),
            error = S("error"),
            chapters,
            audioTracks,
        });
    }
    catch (Exception ex)
    {
        return Results.BadRequest(new { detail = "解析预览地址失败：" + ex.Message });
    }
});


app.MapPost("/api/subtitle-body", async (SubtitleBodyReq req, WebStore webStore) =>
{
    if (string.IsNullOrWhiteSpace(req.Url))
        return Results.BadRequest(new { detail = "URL 不能为空" });
    try
    {
        var json = await VspBridge.SubtitleBodyAsync(
            req.Url.Trim(), req.Title ?? "", req.Lang ?? "", req.NameTemplate ?? "",
            req.Quality ?? "", req.Uploader ?? "", req.MediaId ?? "", req.Source ?? "",
            webStore.ProxyUrl, webStore.CookieFileOrEmpty);
        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;
        if (root.TryGetProperty("status", out var st) && st.ValueKind == JsonValueKind.String &&
            st.GetString() == "error")
        {
            var msg = root.TryGetProperty("error", out var ev) && ev.ValueKind == JsonValueKind.String
                ? ev.GetString() : "读取字幕正文失败";
            return Results.BadRequest(new { detail = string.IsNullOrWhiteSpace(msg) ? "读取字幕正文失败" : msg });
        }
        string S(string k) => root.TryGetProperty(k, out var v) && v.ValueKind == JsonValueKind.String
            ? v.GetString() ?? "" : "";
        var count = root.TryGetProperty("count", out var cv) && cv.ValueKind == JsonValueKind.Number
            ? cv.GetInt32() : 0;
        return Results.Ok(new
        {
            name = S("name"),
            body = S("body"),
            ext = S("ext"),
            lang = S("lang"),
            label = S("label"),
            title = S("title"),
            count,
        });
    }
    catch (Exception ex)
    {
        return Results.BadRequest(new { detail = "读取字幕正文失败：" + ex.Message });
    }
});



app.MapGet("/api/history", (WebStore webStore) => Results.Ok(webStore.GetHistory()));

app.MapPost("/api/history/favorite", (HistoryUrlReq req, WebStore webStore) =>
{
    if (string.IsNullOrWhiteSpace(req.Url)) return Results.BadRequest(new { detail = "URL 不能为空" });
    var favorite = webStore.ToggleFavorite(req.Url);
    return Results.Ok(new { ok = true, favorite });
});

app.MapPost("/api/history/remove", (HistoryUrlReq req, WebStore webStore) =>
{
    if (!string.IsNullOrWhiteSpace(req.Url)) webStore.RemoveHistory(req.Url);
    return Results.Ok(new { ok = true });
});

app.MapPost("/api/history/clear", (WebStore webStore) =>
{
    webStore.ClearHistory();
    return Results.Ok(new { ok = true });
});

app.MapPost("/api/history/clear-unfavorited", (WebStore webStore) =>
{
    webStore.ClearUnfavorited();
    return Results.Ok(new { ok = true });
});

app.MapGet("/api/history/export", (WebStore webStore) =>
{
    var csv = webStore.ToCsv();
    var bytes = Encoding.UTF8.GetPreamble().Concat(Encoding.UTF8.GetBytes(csv)).ToArray();
    return Results.File(bytes, "text/csv; charset=utf-8", $"VSP历史-{DateTime.Now:yyyyMMdd}.csv");
});



app.MapGet("/api/trash", (TrashManager trash) =>
{
    var items = trash.List();
    return Results.Ok(new
    {
        items,
        count = items.Count,
        bytes = items.Sum(i => i.Size),
    });
});

app.MapPost("/api/trash/restore", (TrashIdReq req, TrashManager trash) =>
{
    var (ok, path, error) = trash.Restore(req.Id);
    return ok
        ? Results.Ok(new { ok = true, path })
        : Results.BadRequest(new { detail = string.IsNullOrWhiteSpace(error) ? "恢复失败" : error });
});

app.MapPost("/api/trash/delete", (TrashIdReq req, TrashManager trash) =>
{
    var (ok, size, error) = trash.DeletePermanent(req.Id);
    return ok
        ? Results.Ok(new { ok = true, size })
        : Results.BadRequest(new { detail = string.IsNullOrWhiteSpace(error) ? "删除失败" : error });
});

app.MapPost("/api/trash/empty", (TrashManager trash) =>
{
    var (count, freed) = trash.Empty();
    return Results.Ok(new { ok = true, count, freed });
});

app.MapGet("/api/storage/stats", (TrashManager trash) =>
    Results.Ok(StorageTools.BuildStats(saveDir, trash)));

app.MapGet("/api/duplicates", () => Results.Ok(StorageTools.ScanDuplicates(saveDir)));

app.MapPost("/api/duplicates/clean", (DuplicatesCleanReq req, TrashManager trash) =>
{
    var paths = (req.Paths ?? new List<string>())
        .Where(p => !string.IsNullOrWhiteSpace(p))
        .Select(p => p.Trim())
        .Distinct(StringComparer.OrdinalIgnoreCase)
        .Take(1000)
        .ToList();
    if (paths.Count == 0)
        return Results.BadRequest(new { detail = "没有选择要清理的重复文件" });
    var errors = new List<string>();
    var moved = StorageTools.CleanDuplicates(saveDir, paths, trash, errors);
    return Results.Ok(new
    {
        ok = true,
        moved,
        failed = errors.Count,
        errors = errors.Take(20).ToList(),
    });
});

app.MapGet("/api/m3u/export", (HttpRequest request, DownloadTaskManager mgr) =>
{
    var (content, count) = StorageTools.BuildM3uData(mgr, saveDir);
    if (request.Query["raw"].ToString() == "1")
        return Results.File(Encoding.UTF8.GetBytes(content), "audio/x-mpegurl; charset=utf-8",
            $"VSP播放列表-{DateTime.Now:yyyyMMdd}.m3u8");
    return Results.Ok(new
    {
        content,
        count,
        name = $"VSP播放列表-{DateTime.Now:yyyyMMdd}.m3u8",
    });
});

app.MapPost("/api/m3u/import", async (M3uImportReq req, DownloadTaskManager mgr) =>
{
    var content = req.Content ?? "";
    if (string.IsNullOrWhiteSpace(content))
        return Results.BadRequest(new { detail = "M3U 内容不能为空" });
    if (content.Length > 4 * 1024 * 1024)
        return Results.BadRequest(new { detail = "M3U 文件过大（最多 4MB）" });
    var dir = string.IsNullOrWhiteSpace(req.SaveDir) ? saveDir : req.SaveDir!;
    try { Directory.CreateDirectory(dir); }
    catch (Exception ex) { return Results.BadRequest(new { detail = $"下载目录不可用：{ex.Message}" }); }

    var urls = StorageTools.ParseM3uUrls(content, 200);
    if (urls.Count == 0)
        return Results.BadRequest(new { detail = "M3U 中没有可导入的 http/https 链接" });

    var audioOnly = string.Equals(req.Kind, "audio", StringComparison.OrdinalIgnoreCase);
    var fmt = audioOnly ? "audio:best" : "best";
    var kind = audioOnly ? "audio" : "video";
    var template = (req.NameTemplate ?? "").Trim();
    var prefix = (req.TitlePrefix ?? "").Trim();
    var taskIds = new List<string>();
    var queuedUrls = new List<string>();
    var skipped = 0;
    var failed = 0;
    string? firstError = null;
    foreach (var u in urls)
    {
        if (mgr.HasActiveUrl(u, fmt)) { skipped++; continue; }
        try
        {
            var title = string.IsNullOrWhiteSpace(prefix) ? QuickTitle(u) : prefix;
            var task = mgr.Enqueue(new DownloadReq
            {
                Url = u,
                FormatId = fmt,
                Kind = kind,
                Title = title,
                SaveDir = dir,
                Source = "m3u",
                NameTemplate = template,
            }, dir);
            taskIds.Add(task.TaskId);
            queuedUrls.Add(u);
        }
        catch (Exception ex)
        {
            failed++;
            firstError ??= ex.Message;
        }
    }
    await Task.CompletedTask;
    return Results.Ok(new
    {
        ok = true,
        count = taskIds.Count,
        skipped,
        failed,
        taskIds,
        urls = queuedUrls,
        error = firstError ?? "",
    });
});

app.MapGet("/api/rules", async () =>
{
    try
    {
        var json = await VspBridge.DescribeRulesAsync();
        return Results.Text(json, "application/json");
    }
    catch (Exception ex)
    {
        return Results.BadRequest(new { detail = "读取站点规则失败：" + ex.Message });
    }
});

app.MapPost("/api/rules/save", async (RulesSaveReq req) =>
{
    try
    {
        var payload = JsonSerializer.Serialize(new { rules = req.Rules ?? new List<JsonElement>() });
        var json = await VspBridge.SaveRulesAsync(payload);
        return Results.Text(json, "application/json");
    }
    catch (Exception ex)
    {
        return Results.BadRequest(new { detail = "保存站点规则失败：" + ex.Message });
    }
});


app.MapGet("/api/events", async (HttpContext ctx, LiveEventHub hub, DownloadTaskManager mgr, WebStore webStore) =>
{
    ctx.Response.StatusCode = StatusCodes.Status200OK;
    ctx.Response.ContentType = "text/event-stream; charset=utf-8";
    ctx.Response.Headers.CacheControl = "no-cache, no-transform";
    ctx.Response.Headers["X-Accel-Buffering"] = "no";
    ctx.Response.Headers.Connection = "keep-alive";
    var ct = ctx.RequestAborted;
    var sseOpts = new JsonSerializerOptions { PropertyNamingPolicy = JsonNamingPolicy.CamelCase };
    try
    {
        await ctx.Response.WriteAsync("retry: 3000\n\n", ct);
        var tasksJson = JsonSerializer.Serialize(mgr.Snapshot(), sseOpts);
        await LiveEventHub.WriteEventAsync(ctx.Response, "tasks", tasksJson, ct);
        var subs = webStore.GetSubscriptions()
            .Select(s => new { s.Id, s.Enabled, s.LastRunAt, s.LastStatus, s.LastAdded, s.LastError })
            .ToList();
        var subsJson = JsonSerializer.Serialize(subs, sseOpts);
        await LiveEventHub.WriteEventAsync(ctx.Response, "subscriptions", subsJson, ct);
        await using var sub = hub.Subscribe(ct);
        while (await sub.Reader.WaitToReadAsync(ct))
        {
            while (sub.Reader.TryRead(out var frame))
            {
                await ctx.Response.WriteAsync(frame, ct);
                await ctx.Response.Body.FlushAsync(ct);
            }
        }
    }
    catch (OperationCanceledException) { }
    catch (IOException) { }
});



app.MapGet("/api/sync/status", (WebStore webStore, WebSyncManager sync) => Results.Ok(sync.GetStatus(webStore)));

app.MapPost("/api/sync/discover", async (SyncHostReq? req, WebStore webStore, WebSyncManager sync, CancellationToken ct) =>
{
    var result = await sync.DiscoverAsync(req?.Host, ct);
    return Results.Ok(result);
});

app.MapPost("/api/sync/pair", async (SyncPairReq req, WebStore webStore, WebSyncManager sync, CancellationToken ct) =>
{
    if (!webStore.SyncEnabled)
        return Results.BadRequest(new { detail = "同步已关闭，请先在设置中开启" });
    var device = await sync.ResolveDeviceAsync(req.DeviceId, req.Host, ct);
    if (device is null)
        return Results.BadRequest(new { detail = "未找到设备，请先发现或输入对方 IP" });
    var result = await sync.PairAndSyncAsync(device, ct);
    if (!result.Ok)
        return Results.BadRequest(new { detail = result.Message, status = sync.GetStatus(webStore) });
    return Results.Ok(new { ok = true, message = result.Message, device = sync.PairedDevice, status = sync.GetStatus(webStore) });
});

app.MapPost("/api/sync/run", async (SyncRunReq? req, WebStore webStore, WebSyncManager sync, CancellationToken ct) =>
{
    if (!webStore.SyncEnabled)
        return Results.BadRequest(new { detail = "同步已关闭，请先在设置中开启" });
    var device = await sync.ResolveDeviceAsync(req?.DeviceId, req?.Host, ct);
    if (device is null)
        return Results.BadRequest(new { detail = "请先配对附近设备，或输入对方 IP 后发起同步" });
    var result = await sync.SyncWithDeviceAsync(device, true, ct);
    if (!result.Ok)
        return Results.BadRequest(new { detail = result.Message, status = sync.GetStatus(webStore) });
    return Results.Ok(new { ok = true, message = result.Message, status = sync.GetStatus(webStore) });
});

app.MapPost("/api/sync/unpair", async (WebStore webStore, WebSyncManager sync, CancellationToken ct) =>
{
    await sync.UnpairAsync(ct);
    return Results.Ok(new { ok = true, status = sync.GetStatus(webStore) });
});




app.MapGet("/api/cookies", (WebStore webStore) => Results.Ok(webStore.GetCookieStats()));

app.MapPost("/api/cookies", (CookieImportReq req, WebStore webStore) =>
{
    try
    {
        return Results.Ok(webStore.ImportCookies(req.Content ?? ""));
    }
    catch (ArgumentException ex)
    {
        return Results.BadRequest(new { detail = ex.Message });
    }
});

app.MapDelete("/api/cookies", (WebStore webStore) =>
{
    webStore.ClearCookies();
    return Results.Ok(webStore.GetCookieStats());
});

app.MapGet("/api/subscriptions", (WebStore webStore) => Results.Ok(webStore.GetSubscriptions()));

app.MapPost("/api/subscriptions", (SubscriptionReq req, WebStore webStore) =>
{
    try
    {
        var entry = webStore.UpsertSubscription(req);
        return Results.Ok(entry);
    }
    catch (ArgumentException ex)
    {
        return Results.BadRequest(new { detail = ex.Message });
    }
});

app.MapDelete("/api/subscriptions/{id}", (string id, WebStore webStore) =>
    webStore.RemoveSubscription(id) ? Results.Ok(new { ok = true }) : Results.NotFound(new { detail = "订阅不存在" }));

app.MapPost("/api/subscriptions/run", async (SubscriptionRunReq? req, SubscriptionService svc) =>
    Results.Ok(await svc.RunSubscriptionsAsync(
        req?.Id,
        req?.Force ?? !string.IsNullOrWhiteSpace(req?.Id))));

app.MapGet("/api/schedules", (WebStore webStore) => Results.Ok(webStore.GetSchedules()));

app.MapPost("/api/schedules", (ScheduleReq req, WebStore webStore) =>
{
    try
    {
        return Results.Ok(webStore.AddSchedule(req));
    }
    catch (ArgumentException ex)
    {
        return Results.BadRequest(new { detail = ex.Message });
    }
});

app.MapDelete("/api/schedules/{id}", (string id, WebStore webStore) =>
    webStore.RemoveSchedule(id) ? Results.Ok(new { ok = true }) : Results.NotFound(new { detail = "定时任务不存在" }));

app.MapPost("/api/schedules/run", async (SubscriptionService svc) =>
    Results.Ok(new { ran = await svc.RunSchedulesAsync() }));



app.MapGet("/api/notifications", (WebStore webStore) => Results.Ok(webStore.GetNotificationSettings()));

app.MapPost("/api/notifications", (NotificationUpdateReq req, WebStore webStore) =>
{
    try
    {
        return Results.Ok(webStore.UpdateNotificationSettings(req));
    }
    catch (ArgumentException ex)
    {
        return Results.BadRequest(new { detail = ex.Message });
    }
});

app.MapPost("/api/notifications/test", async (WebStore webStore) =>
{
    var kind = webStore.GetNotifyKind();
    var url = webStore.GetNotifyUrl();
    if (kind == "off" || string.IsNullOrWhiteSpace(url))
        return Results.BadRequest(new { detail = "请先启用并保存通知渠道" });
    var result = await NotificationSender.SendAsync(kind, url, "VSP 测试通知", "通知配置可用", "");
    webStore.SetNotifyResult(DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(), result.Ok ? "" : result.Error);
    return result.Ok
        ? Results.Ok(new { ok = true })
        : Results.BadRequest(new { detail = $"发送失败：{result.Error}" });
});

app.MapGet("/api/api-tokens", (WebStore webStore) => Results.Ok(webStore.ListApiTokens()));

app.MapPost("/api/api-tokens", (TokenCreateReq req, WebStore webStore) =>
{
    try
    {
        var created = webStore.CreateApiToken(req.Name, req.Scope);
        return Results.Ok(new
        {
            token = created.Token,
            entry = new
            {
                id = created.Entry.Id,
                name = created.Entry.Name,
                scope = created.Entry.Scope,
                createdAt = created.Entry.CreatedAt,
                lastUsedAt = created.Entry.LastUsedAt,
            },
        });
    }
    catch (ArgumentException ex)
    {
        return Results.BadRequest(new { detail = ex.Message });
    }
});

app.MapDelete("/api/api-tokens/{id}", (string id, WebStore webStore) =>
    webStore.RemoveApiToken(id)
        ? Results.Ok(new { ok = true })
        : Results.NotFound(new { detail = "API 令牌不存在" }));

app.MapGet("/api/openapi.json", () => Results.Json(OpenApiDocs.Build(versions.Desktop)));

app.MapGet("/feed/{token}.xml", (string token, WebStore webStore) =>
{
    var expected = webStore.GetFeedToken();
    var tokenBytes = Encoding.UTF8.GetBytes(token ?? "");
    var expectedBytes = Encoding.UTF8.GetBytes(expected);
    if (expectedBytes.Length == 0 || tokenBytes.Length != expectedBytes.Length
        || !CryptographicOperations.FixedTimeEquals(tokenBytes, expectedBytes))
        return Results.NotFound();
    return Results.Text(RssFeed.Build(webStore, expected), "application/rss+xml; charset=utf-8");
});



app.MapPost("/api/quick-download", async (QuickDownloadReq req, DownloadTaskManager mgr, WebStore webStore) =>
{
    var raw = new List<string>();
    if (!string.IsNullOrWhiteSpace(req.Url)) raw.Add(req.Url);
    if (req.Urls is not null) raw.AddRange(req.Urls.Where(u => !string.IsNullOrWhiteSpace(u)));
    var urls = new List<string>();
    var seenInput = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
    foreach (var r in raw)
    {
        var u = r.Trim();
        if (!u.StartsWith("http://", StringComparison.OrdinalIgnoreCase) &&
            !u.StartsWith("https://", StringComparison.OrdinalIgnoreCase)) continue;
        if (seenInput.Add(u)) urls.Add(u);
        if (urls.Count >= 12) break;
    }
    if (urls.Count == 0)
        return Results.BadRequest(new { detail = "没有可入队的链接（需要 http/https 链接）" });

    var dir = string.IsNullOrWhiteSpace(req.SaveDir) ? saveDir : req.SaveDir!;
    try { Directory.CreateDirectory(dir); }
    catch (Exception ex) { return Results.BadRequest(new { detail = $"下载目录不可用：{ex.Message}" }); }

    var audioOnly = string.Equals(req.Kind, "audio", StringComparison.OrdinalIgnoreCase);
    var fmt = audioOnly ? "audio:best" : "best";
    var kind = audioOnly ? "audio" : "video";
    var work = new List<(string Url, string Title, string Source, string Uploader)>();
    var taskIds = new List<string>();
    var itemsOut = new List<object>();
    int skipped = 0, failed = 0;
    string? firstError = null;

    foreach (var u in urls)
    {
        if (work.Count >= 200) break;
        var isPlaylist = PlaylistUrls.IsPlaylistUrl(u);
        if (isPlaylist)
        {
            try
            {
                var (items, err) = await FetchPlaylistItemsAsync(u, 100, webStore);
                if (!string.IsNullOrWhiteSpace(err) || items.Count == 0)
                {
                    
                    if (!LooksLikeChannelUrl(u) && !u.Contains("list=", StringComparison.OrdinalIgnoreCase))
                    {
                        work.Add((u, QuickTitle(u), "", ""));
                        continue;
                    }
                    failed++;
                    firstError ??= string.IsNullOrWhiteSpace(err) ? "合集里没有可下载的条目" : err;
                    continue;
                }
                foreach (var it in items)
                {
                    if (work.Count >= 200) break;
                    work.Add((it.Url, it.Title, string.IsNullOrWhiteSpace(it.Source) ? "playlist" : it.Source, ""));
                }
            }
            catch (Exception ex)
            {
                if (!LooksLikeChannelUrl(u) && !u.Contains("list=", StringComparison.OrdinalIgnoreCase))
                {
                    work.Add((u, QuickTitle(u), "", ""));
                    continue;
                }
                failed++;
                firstError ??= ex.Message;
            }
            continue;
        }
        work.Add((u, QuickTitle(u), "", ""));
    }

    foreach (var w in work)
    {
        if (taskIds.Count >= 200) break;
        if (!w.Url.StartsWith("http://", StringComparison.OrdinalIgnoreCase) &&
            !w.Url.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
        {
            failed++;
            continue;
        }
        if (mgr.HasActiveUrl(w.Url, fmt)) { skipped++; continue; }
        try
        {
            var task = mgr.Enqueue(new DownloadReq
            {
                Url = w.Url,
                FormatId = fmt,
                Kind = kind,
                Title = w.Title,
                SaveDir = dir,
                Source = w.Source,
                Uploader = w.Uploader,
            }, dir);
            taskIds.Add(task.TaskId);
            itemsOut.Add(new { url = w.Url, taskId = task.TaskId, title = w.Title });
        }
        catch (Exception ex)
        {
            failed++;
            firstError ??= ex.Message;
        }
    }
    return Results.Ok(new
    {
        count = taskIds.Count,
        skipped,
        failed,
        error = firstError ?? "",
        taskIds,
        items = itemsOut,
    });
});

static string QuickTitle(string url)
{
    try
    {
        var uri = new Uri(url);
        var seg = (uri.AbsolutePath ?? "").Trim('/').Split('/');
        var last = seg.Length > 0 ? seg[^1] : "";
        var host = uri.Host.StartsWith("www.", StringComparison.OrdinalIgnoreCase) ? uri.Host[4..] : uri.Host;
        return string.IsNullOrWhiteSpace(last) ? host : $"{host} · {last}";
    }
    catch { return url; }
}

app.MapPost("/api/download", (DownloadReq req, DownloadTaskManager mgr) =>
{
    if (string.IsNullOrWhiteSpace(req.Url))
        return Results.BadRequest(new { detail = "URL 不能为空" });
    var dir = string.IsNullOrWhiteSpace(req.SaveDir) ? saveDir : req.SaveDir!;
    try { Directory.CreateDirectory(dir); }
    catch (Exception ex) { return Results.BadRequest(new { detail = $"下载目录不可用：{ex.Message}" }); }
    try
    {
        var task = mgr.Enqueue(req, dir);
        return Results.Ok(new { taskId = task.TaskId });
    }
    catch (ArgumentException ex)
    {
        return Results.BadRequest(new { detail = ex.Message });
    }
});

app.MapGet("/api/tasks", (DownloadTaskManager mgr) => Results.Ok(mgr.Snapshot()));

app.MapGet("/api/tasks/{id}", (string id, DownloadTaskManager mgr) =>
    mgr.GetDto(id) is { } dto ? Results.Ok(dto) : Results.NotFound());

app.MapPost("/api/pause", (string taskId, DownloadTaskManager mgr) =>
{
    mgr.Pause(taskId);
    return Results.Ok(new { ok = true });
});

app.MapPost("/api/resume", (string taskId, DownloadTaskManager mgr) =>
{
    mgr.Resume(taskId);
    return Results.Ok(new { ok = true });
});

app.MapPost("/api/retry", (string taskId, DownloadTaskManager mgr) =>
{
    mgr.Retry(taskId);
    return Results.Ok(new { ok = true });
});

app.MapPost("/api/move", (string taskId, int delta, DownloadTaskManager mgr) =>
    Results.Ok(new { ok = mgr.Move(taskId, delta) }));

app.MapPost("/api/tasks/priority", (TaskPriorityReq req, DownloadTaskManager mgr) =>
    mgr.SetPriority((req.TaskId ?? "").Trim(), req.Priority)
        ? Results.Ok(new { ok = true })
        : Results.NotFound(new { detail = "任务不存在" }));

app.MapPost("/api/tasks/retry-failed", (DownloadTaskManager mgr) =>
    Results.Ok(new { count = mgr.RetryAllFailed() }));

app.MapPost("/api/tasks/clear-finished", (DownloadTaskManager mgr) =>
{
    mgr.ClearFinished();
    return Results.Ok(new { ok = true });
});

app.MapDelete("/api/tasks/{id}", (string id, DownloadTaskManager mgr) =>
    mgr.Remove(id) ? Results.Ok(new { ok = true }) : Results.NotFound());

app.MapPost("/api/cancel", (string taskId, DownloadTaskManager mgr) =>
{
    mgr.Cancel(taskId);
    return Results.Ok(new { ok = true });
});


app.MapGet("/api/download-stream", async (HttpRequest request, HttpResponse response, DownloadTaskManager mgr, WebStore webStore) =>
{
    var kind = request.Query["kind"].ToString();
    var pageUrl = request.Query["url"].ToString();
    var formatId = request.Query["formatId"].ToString();
    var directUrl = request.Query["directUrl"].ToString();
    var title = request.Query["title"].ToString();
    if (string.IsNullOrEmpty(title)) title = "download";
    var safeTitle = string.Join("_", title.Split(Path.GetInvalidFileNameChars()));
    if (safeTitle.Length > 80) safeTitle = safeTitle[..80];

    var task = mgr.CreateEphemeral(pageUrl, safeTitle, "（浏览器下载）");
    task.Status = "running";

    try
    {
        if (kind == "image" && !string.IsNullOrEmpty(directUrl))
        {
            task.Progress = 10;
            using var client = new HttpClient(new HttpClientHandler { AllowAutoRedirect = true });
            using var req = new HttpRequestMessage(HttpMethod.Get, directUrl);
            if (!string.IsNullOrEmpty(pageUrl)) req.Headers.Referrer = new Uri(pageUrl);
            var resp = await client.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, request.HttpContext.RequestAborted);
            if (!resp.IsSuccessStatusCode)
            {
                task.Status = "error"; task.Error = $"源站 {resp.StatusCode}";
                response.StatusCode = (int)resp.StatusCode;
                return;
            }
            string ext = ".jpg";
            var m = Regex.Match(directUrl, @"\.(jpg|jpeg|png|webp|gif|bmp)(\?|$)", RegexOptions.IgnoreCase);
            if (m.Success) ext = "." + m.Groups[1].Value.ToLower();
            var filename = safeTitle + ext;
            task.Filename = filename;
            response.Headers["Content-Disposition"] = $"attachment; filename=\"{Uri.EscapeDataString(filename)}\"; filename*=UTF-8''{Uri.EscapeDataString(filename)}";
            response.ContentType = resp.Content.Headers.ContentType?.ToString() ?? "application/octet-stream";
            long cl = resp.Content.Headers.ContentLength ?? 0;
            if (cl > 0) response.ContentLength = cl;
            await using var src = await resp.Content.ReadAsStreamAsync(request.HttpContext.RequestAborted);
            var buf = new byte[81920]; int n; long got = 0;
            while ((n = await src.ReadAsync(buf, request.HttpContext.RequestAborted)) > 0)
            {
                await response.Body.WriteAsync(buf.AsMemory(0, n), request.HttpContext.RequestAborted);
                got += n;
                if (cl > 0) task.Progress = 10 + got * 90.0 / cl;
            }
            task.Status = "done"; task.Progress = 100;
            return;
        }

        
        var tmpDir = Path.Combine(Path.GetTempPath(), "vsp_dl_" + Guid.NewGuid().ToString("N")[..10]);
        Directory.CreateDirectory(tmpDir);
        try
        {
            var outTmpl = Path.Combine(tmpDir, "%(title)s.%(ext)s");
            
            var fmt = string.IsNullOrEmpty(formatId) ? "best" : $"{formatId}+bestaudio/best";
            var psi = new ProcessStartInfo
            {
                FileName = PythonLocator.Exe,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                UseShellExecute = false,
                CreateNoWindow = true,
            };
            foreach (var a in YtDlpRunner.DefaultBaseArgs())
                psi.ArgumentList.Add(a);
            YtDlpRunner.ApplyNetworkOptions(psi, webStore);
            foreach (var a in new[]
            {
                "--newline", "--progress-template", "%(progress.downloaded_bytes)s|%(progress.total_bytes)s|%(progress.speed)s|%(progress.eta)s",
                "-f", fmt, "-o", outTmpl, pageUrl,
            })
                psi.ArgumentList.Add(a);

            var proc = new Process { StartInfo = psi };
            task.Proc = proc;
            proc.Start();
            task.Progress = 5;
            string? line;
            while ((line = await proc.StandardOutput.ReadLineAsync()) != null)
            {
                var parts = line.Split('|');
                if (parts.Length >= 2 && long.TryParse(parts[0], out var dl) && long.TryParse(parts[1], out var total) && total > 0)
                {
                    task.Progress = 5 + dl * 70.0 / total;
                    if (parts.Length >= 3 && parts[2] != "NA" && parts[2] != "None") task.Speed = parts[2];
                    if (parts.Length >= 4 && parts[3] != "NA" && parts[3] != "None") task.Eta = parts[3];
                }
            }
            await proc.WaitForExitAsync();
            if (proc.ExitCode != 0)
            {
                task.Status = "error"; task.Error = "yt-dlp 下载失败";
                response.StatusCode = 500;
                return;
            }

            var file = Directory.GetFiles(tmpDir).FirstOrDefault();
            if (file == null)
            {
                task.Status = "error"; task.Error = "下载完成但未找到文件";
                response.StatusCode = 500;
                return;
            }

            task.Filename = Path.GetFileName(file);
            task.Progress = 80;
            var cdName = Path.GetFileName(file);
            var isPreview = request.Query["preview"].ToString() == "1";
            response.Headers["Content-Disposition"] =
                $"{(isPreview ? "inline" : "attachment")}; filename=\"{Uri.EscapeDataString(cdName)}\"; filename*=UTF-8''{Uri.EscapeDataString(cdName)}";
            if (isPreview)
            {
                var ext = Path.GetExtension(file).ToLowerInvariant();
                response.ContentType = ext switch
                {
                    ".mp4" or ".m4v" => "video/mp4",
                    ".webm" => "video/webm",
                    ".mp3" => "audio/mpeg",
                    ".m4a" => "audio/mp4",
                    ".aac" => "audio/aac",
                    ".ogg" or ".opus" => "audio/ogg",
                    ".wav" => "audio/wav",
                    ".flac" => "audio/flac",
                    _ => "application/octet-stream",
                };
            }
            else
            {
                response.ContentType = "application/octet-stream";
            }
            await using var fs = new FileStream(file, FileMode.Open, FileAccess.Read, FileShare.Read, 81920, true);
            response.ContentLength = fs.Length;
            long sent = 0;
            var fbuf = new byte[81920]; int fn;
            while ((fn = await fs.ReadAsync(fbuf, request.HttpContext.RequestAborted)) > 0)
            {
                await response.Body.WriteAsync(fbuf.AsMemory(0, fn), request.HttpContext.RequestAborted);
                sent += fn;
                task.Progress = 80 + sent * 20.0 / fs.Length;
            }
            task.Status = "done"; task.Progress = 100;
        }
        finally
        {
            try { Directory.Delete(tmpDir, true); } catch { }
        }
    }
    catch (Exception ex)
    {
        task.Status = "error"; task.Error = ex.Message;
        if (!response.HasStarted)
        {
            response.StatusCode = 500;
            await response.WriteAsync(ex.Message);
        }
    }
});


app.MapGet("/api/proxy", async (HttpRequest request, HttpResponse response) =>
{
    var url = request.Query["url"].ToString();
    var referer = request.Query["referer"].ToString();
    if (string.IsNullOrEmpty(url))
    {
        response.StatusCode = 400;
        return;
    }

    using var client = new HttpClient(new HttpClientHandler
    {
        AllowAutoRedirect = true,
        AutomaticDecompression = DecompressionMethods.All,
    });
    client.Timeout = TimeSpan.FromMinutes(5);

    var req = new HttpRequestMessage(HttpMethod.Get, url);
    if (!string.IsNullOrEmpty(referer))
        req.Headers.Referrer = new Uri(referer);
    
    if (request.Headers.TryGetValue("Range", out var range))
        req.Headers.TryAddWithoutValidation("Range", range.ToString());

    try
    {
        var upstream = await client.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, request.HttpContext.RequestAborted);
        response.StatusCode = (int)upstream.StatusCode;
        foreach (var h in new[] { "content-type", "content-length", "accept-ranges", "last-modified", "etag" })
        {
            if (upstream.Content.Headers.TryGetValues(h, out var vals))
                response.Headers[h] = vals.First();
        }
        if (upstream.Headers.TryGetValues("content-range", out var cr))
            response.Headers["Content-Range"] = cr.First();

        await using var src = await upstream.Content.ReadAsStreamAsync();
        await src.CopyToAsync(response.Body, 81920, request.HttpContext.RequestAborted);
    }
    catch (Exception)
    {
        
    }
});


if (Directory.Exists(wwwroot))
{
    var fileProvider = new Microsoft.Extensions.FileProviders.PhysicalFileProvider(wwwroot);
    
    
    var opts = new StaticFileOptions
    {
        FileProvider = fileProvider,
        OnPrepareResponse = ctx =>
        {
            var name = ctx.File.Name;
            if (name.EndsWith(".html", StringComparison.OrdinalIgnoreCase)
                || name.Equals("sw.js", StringComparison.OrdinalIgnoreCase)
                || name.EndsWith(".webmanifest", StringComparison.OrdinalIgnoreCase))
            {
                ctx.Context.Response.Headers["Cache-Control"] = "no-cache, no-store, must-revalidate";
                ctx.Context.Response.Headers["Pragma"] = "no-cache";
                ctx.Context.Response.Headers["Expires"] = "0";
            }
            if (name.Equals("sw.js", StringComparison.OrdinalIgnoreCase))
                ctx.Context.Response.Headers["Service-Worker-Allowed"] = "/";
        }
    };
    app.UseDefaultFiles(new DefaultFilesOptions { FileProvider = fileProvider });
    app.UseStaticFiles(opts);
    
    app.MapFallback(async context =>
    {
        if (context.Request.Path.StartsWithSegments("/api"))
        {
            context.Response.StatusCode = 404;
            return;
        }
        context.Response.ContentType = "text/html";
        context.Response.Headers["Cache-Control"] = "no-cache, no-store, must-revalidate";
        await context.Response.SendFileAsync(Path.Combine(wwwroot, "index.html"));
    });
}

app.Lifetime.ApplicationStarted.Register(() =>
{
    var shown = string.IsNullOrWhiteSpace(presetUrls) ? $"http://localhost:{port}" : presetUrls!;
    Console.WriteLine($"\n  VSP 解析已启动 → {shown}\n");
});

app.Lifetime.ApplicationStopping.Register(() => manager.FlushQueue());

app.Run();

