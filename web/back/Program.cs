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

// 端口：硬编码 80 会在已有实例 / 系统服务占用时直接抛 AddressInUseException 导致「启动报错」。
// 现在优先读取 VSP_PORT 或 --port，默认仍为 80；被占用时自动顺延到下一个空闲端口，并打印真实地址。
var presetUrls = Environment.GetEnvironmentVariable("ASPNETCORE_URLS");
int port = 80;
var envPort = Environment.GetEnvironmentVariable("VSP_PORT");
if (int.TryParse(envPort, out var ep) && ep > 0 && ep <= 65535) port = ep;
var portArg = Array.IndexOf(args, "--port");
if (portArg >= 0 && portArg + 1 < args.Length && int.TryParse(args[portArg + 1], out var ap) && ap > 0 && ap <= 65535) port = ap;
// 监听地址：默认只绑定本机回环，避免把下载 / 文件能力直接暴露到局域网。
// 需要局域网或容器访问时显式设置 VSP_WEB_HOST=0.0.0.0（或 *），并建议同时配置 VSP_WEB_TOKEN。
var bindHost = (Environment.GetEnvironmentVariable("VSP_WEB_HOST") ?? "").Trim();
if (string.IsNullOrEmpty(bindHost)) bindHost = "127.0.0.1";
if (bindHost is "*" or "+" or "0.0.0.0") bindHost = "0.0.0.0";
var urlHost = bindHost.Contains(':') && !bindHost.StartsWith('[') ? $"[{bindHost}]" : bindHost;
if (string.IsNullOrWhiteSpace(presetUrls))
{
    port = FirstFreePort(port);
    builder.WebHost.UseUrls($"http://{urlHost}:{port}");
}

// 可选访问令牌：设置后所有 /api/* 请求都必须携带令牌（静态前端仍可访问，供前端弹出令牌输入框）。
// 同时兼容 VSP_WEB_PASSWORD 作为旧变量名；空值表示不启用。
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

// 静态文件目录：优先 wwwroot（发布后），其次 ../front/dist（开发时）
var contentRoot = builder.Environment.ContentRootPath;
var wwwroot = Path.Combine(contentRoot, "wwwroot");
var devFrontDist = Path.GetFullPath(Path.Combine(contentRoot, "..", "front", "dist"));
if (!Directory.Exists(wwwroot) && Directory.Exists(devFrontDist))
{
    wwwroot = devFrontDist;
}

// 默认保存目录：目录不可写不能让整个服务起不来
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
            // 用与 Kestrel 相同的 0.0.0.0 + 独占绑定来探测；
            // 仅探测 127.0.0.1 在 Windows 的 SO_REUSEADDR 下会误判为空闲。
            using var probe = new System.Net.Sockets.Socket(
                System.Net.Sockets.AddressFamily.InterNetwork,
                System.Net.Sockets.SocketType.Stream,
                System.Net.Sockets.ProtocolType.Tcp);
            probe.ExclusiveAddressUse = true;
            probe.Bind(new System.Net.IPEndPoint(System.Net.IPAddress.Any, p));
            return p;
        }
        catch (System.Net.Sockets.SocketException) { /* 已占用，继续找 */ }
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

static bool LooksLikeChannelUrl(string url)
{
    if (!Uri.TryCreate((url ?? "").Trim(), UriKind.Absolute, out var uri)) return false;
    var host = (uri.Host ?? "").ToLowerInvariant();
    var path = (uri.AbsolutePath ?? "").TrimEnd('/').ToLowerInvariant();
    if (host.EndsWith("space.bilibili.com")) return true;
    if (host.EndsWith("youtube.com") || host.EndsWith("youtu.be"))
        return path.StartsWith("/@") || path.StartsWith("/channel/") || path.StartsWith("/c/")
            || path.StartsWith("/user/") || path.EndsWith("/videos") || path.EndsWith("/shorts")
            || path.EndsWith("/streams") || path.EndsWith("/playlists");
    if (host.EndsWith("douyin.com") || host.EndsWith("iesdouyin.com"))
        return path.Contains("/user/");
    return path.Contains("/channel/") || path.Contains("/@");
}

static async Task<(List<PlaylistItemDto> Items, string? Error)> FetchPlaylistItemsAsync(string url, int limit)
{
    var json = await VspBridge.PlaylistAsync(url, limit);
    using var doc = JsonDocument.Parse(json);
    var root = doc.RootElement;
    if (root.TryGetProperty("status", out var st) && st.ValueKind == JsonValueKind.String &&
        st.GetString() == "error")
    {
        var msg = root.TryGetProperty("error", out var ev) && ev.ValueKind == JsonValueKind.String
            ? ev.GetString() : "读取合集失败";
        return (new List<PlaylistItemDto>(), string.IsNullOrWhiteSpace(msg) ? "读取合集失败" : msg);
    }
    var list = new List<PlaylistItemDto>();
    if (root.TryGetProperty("items", out var arr) && arr.ValueKind == JsonValueKind.Array)
    {
        foreach (var it in arr.EnumerateArray())
        {
            if (it.ValueKind != JsonValueKind.Object) continue;
            string S(string k) => it.TryGetProperty(k, out var v) && v.ValueKind == JsonValueKind.String
                ? v.GetString() ?? "" : "";
            var u = S("url");
            if (!string.IsNullOrWhiteSpace(u)) list.Add(new PlaylistItemDto(u, S("title"), S("source")));
        }
    }
    if (list.Count > limit) list = list.Take(limit).ToList();
    return (list, null);
}

var dataDir = ResolveDataDir();
var store = new WebStore(dataDir);
var versions = VersionInfo.Load(contentRoot);
var manager = new DownloadTaskManager(saveDir, store);
var webSync = new WebSyncManager(store, port);
builder.Services.AddSingleton(store);
builder.Services.AddSingleton(manager);
builder.Services.AddSingleton(webSync);
builder.Services.AddSingleton(new YtDlpRunner());
builder.Services.AddCors(o => o.AddDefaultPolicy(p => p.AllowAnyOrigin().AllowAnyHeader().AllowAnyMethod()));

var app = builder.Build();
app.UseCors();

// 可选访问令牌：支持 Authorization: Bearer、X-VSP-Token、?token= 以及首次校验后写入的 HttpOnly Cookie。
// Cookie 里存的是令牌的 SHA-256，不带明文；静态前端放行，令牌输入由前端 401 弹框或 ?token= 完成。
if (webToken.Length > 0)
{
    app.Use(async (context, next) =>
    {
        if (!context.Request.Path.StartsWithSegments("/api") || HttpMethods.IsOptions(context.Request.Method))
        {
            await next();
            return;
        }
        string supplied = "";
        var auth = context.Request.Headers.Authorization.ToString();
        if (auth.StartsWith("Bearer ", StringComparison.OrdinalIgnoreCase)) supplied = auth[7..].Trim();
        if (supplied.Length == 0) supplied = context.Request.Query["token"].ToString().Trim();
        if (supplied.Length == 0) supplied = context.Request.Headers["X-VSP-Token"].ToString().Trim();
        bool ok = supplied.Length > 0 && TokenMatches(webToken, supplied);
        if (!ok)
        {
            var cookie = context.Request.Cookies["vsp_token"];
            ok = !string.IsNullOrEmpty(cookie)
                && string.Equals(cookie, webTokenHash, StringComparison.OrdinalIgnoreCase);
        }
        if (!ok)
        {
            context.Response.StatusCode = StatusCodes.Status401Unauthorized;
            await context.Response.WriteAsJsonAsync(new { error = "需要访问令牌", authRequired = true });
            return;
        }
        if (!string.Equals(context.Request.Cookies["vsp_token"], webTokenHash, StringComparison.OrdinalIgnoreCase))
        {
            context.Response.Cookies.Append("vsp_token", webTokenHash, new CookieOptions
            {
                HttpOnly = true,
                SameSite = SameSiteMode.Lax,
                Secure = context.Request.IsHttps,
                Path = "/",
                MaxAge = TimeSpan.FromDays(30),
            });
        }
        await next();
    });
}

// ---------------- API ----------------

app.MapGet("/api/config", (WebStore webStore) => Results.Ok(new
{
    saveDir,
    maxConcurrentDownloads = webStore.MaxConcurrentDownloads,
    autoSubtitles = webStore.AutoSubtitles,
    theme = webStore.Theme,
    accentTheme = webStore.AccentTheme,
    syncEnabled = webStore.SyncEnabled,
    androidVersion = versions.Android,
    androidVersionCode = versions.AndroidCode,
    desktopVersion = versions.Desktop,
}));

app.MapPost("/api/config", (ConfigUpdateReq req, WebStore webStore, DownloadTaskManager mgr) =>
{
    if (req.MaxConcurrentDownloads is int n)
    {
        webStore.MaxConcurrentDownloads = n;
        mgr.Reschedule();
    }
    if (req.AutoSubtitles is bool autoSubs) webStore.AutoSubtitles = autoSubs;
    if (!string.IsNullOrWhiteSpace(req.Theme)) webStore.Theme = req.Theme!;
    if (!string.IsNullOrWhiteSpace(req.AccentTheme)) webStore.AccentTheme = req.AccentTheme!;
    if (req.SyncEnabled is bool syncEnabled) webStore.SyncEnabled = syncEnabled;
    return Results.Ok(new
    {
        ok = true,
        maxConcurrentDownloads = webStore.MaxConcurrentDownloads,
        autoSubtitles = webStore.AutoSubtitles,
        theme = webStore.Theme,
        accentTheme = webStore.AccentTheme,
        syncEnabled = webStore.SyncEnabled,
    });
});

// 打开浏览器默认下载目录（~/Downloads）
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
    // 频道 / UP 主主页直接交给 App 引擎扁平展开，避免 yt-dlp 把整个频道逐条完整解析。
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
    // yt-dlp 不认这类「archives」站点（Unsupported URL）。app 端 vsp.py 自带站点提取器，
    // 这里回退到同一份引擎，web 与 app 的解析能力保持一致。
    try
    {
        var json = await VspBridge.ParseAsync(req.Url);
        // 引擎偶发不吐出结果（进程被系统杀掉、输出被截断）时会返回空串，
        // 直接 200 + 空响应体，前端 r.json() 会抛「Unexpected end of JSON input」。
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

// ---------------- 播放列表 / 合集 / 频道 ----------------

app.MapPost("/api/playlist", async (PlaylistReq req) =>
{
    if (string.IsNullOrWhiteSpace(req.Url))
        return Results.BadRequest(new { detail = "URL 不能为空" });
    try
    {
        var limit = Math.Clamp(req.Limit ?? 200, 1, 500);
        var (items, error) = await FetchPlaylistItemsAsync(req.Url.Trim(), limit);
        if (!string.IsNullOrWhiteSpace(error))
            return Results.BadRequest(new { detail = error });
        return Results.Ok(new { items, count = items.Count });
    }
    catch (Exception ex)
    {
        return Results.BadRequest(new { detail = "读取合集失败：" + ex.Message });
    }
});

app.MapPost("/api/playlist/download", async (PlaylistDownloadReq req, DownloadTaskManager mgr) =>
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
            var (fetched, error) = await FetchPlaylistItemsAsync(req.Url.Trim(), limit);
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

// ---------------- 在线字幕（站点语言列表 / 下载到保存目录） ----------------

app.MapPost("/api/subtitles", async (SubtitleReq req) =>
{
    if (string.IsNullOrWhiteSpace(req.Url))
        return Results.BadRequest(new { detail = "URL 不能为空" });
    try
    {
        var json = await VspBridge.SubtitlesListAsync(req.Url.Trim());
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

app.MapPost("/api/subtitles/download", async (SubtitleDownloadReq req) =>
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
                req.Quality ?? "", req.Uploader ?? "", req.MediaId ?? "", req.Source ?? "");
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

// ---------------- 解析历史 ----------------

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

// ---------------- 跨设备同步（Web 只主动外连，不监听局域网端口） ----------------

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

// ---------------- 下载队列 ----------------

// 一键入队：不先解析格式，直接把链接（频道 / 合集 / 播放列表自动展开）按最佳画质加入下载队列。
// 引擎下载 "best" 时会自己解析并在拿到真实标题后更新任务标题，前端无需等待解析返回。
app.MapPost("/api/quick-download", async (QuickDownloadReq req, DownloadTaskManager mgr) =>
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
        var isPlaylist = LooksLikeChannelUrl(u)
            || Regex.IsMatch(u, @"[?&](?:list|playlist)=|/playlist(?:/|\?|$)|/playlist\?", RegexOptions.IgnoreCase)
            || Regex.IsMatch(u, @"bilibili\.com/video/[^/?#]+.*[?&]p=\d+", RegexOptions.IgnoreCase);
        if (isPlaylist)
        {
            try
            {
                var (items, err) = await FetchPlaylistItemsAsync(u, 100);
                if (!string.IsNullOrWhiteSpace(err) || items.Count == 0)
                {
                    // 有些「多 P」链接按合集取不到条目，退回当单条链接交给引擎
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
    var task = mgr.Enqueue(req, dir);
    return Results.Ok(new { taskId = task.TaskId });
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

// 浏览器原生流式下载：后端不存固定目录，直接把文件流传给浏览器，用户自己选保存位置
app.MapGet("/api/download-stream", async (HttpRequest request, HttpResponse response, DownloadTaskManager mgr) =>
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

        // 视频/音频：用 yt-dlp 下载到临时目录，再流式返回给浏览器
        var tmpDir = Path.Combine(Path.GetTempPath(), "vsp_dl_" + Guid.NewGuid().ToString("N")[..10]);
        Directory.CreateDirectory(tmpDir);
        try
        {
            var outTmpl = Path.Combine(tmpDir, "%(title)s.%(ext)s");
            // 自动合并：选了纯视频轨就加最佳音频；合并失败 fallback 到 best
            var fmt = string.IsNullOrEmpty(formatId) ? "best" : $"{formatId}+bestaudio/best";
            var psi = new ProcessStartInfo
            {
                FileName = "python",
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                UseShellExecute = false,
                CreateNoWindow = true,
            };
            foreach (var a in new[] { "-m", "yt_dlp", "--no-playlist", "--no-warnings", "--no-check-certificate",
                       "--newline", "--progress-template", "%(progress.downloaded_bytes)s|%(progress.total_bytes)s|%(progress.speed)s|%(progress.eta)s",
                       "-f", fmt, "-o", outTmpl, pageUrl })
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
            response.ContentType = isPreview ? "video/mp4" : "application/octet-stream";
            response.Headers["Content-Type"] = "application/octet-stream";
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

// 流式代理（解决防盗链 / CORS）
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
    // 转发 Range（用于 <video> 拖动进度）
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
        // 客户端断开等，忽略
    }
});

// ---------------- 静态文件 ----------------
if (Directory.Exists(wwwroot))
{
    var fileProvider = new Microsoft.Extensions.FileProviders.PhysicalFileProvider(wwwroot);
    // index.html 必须每次回源：否则浏览器继续用旧的 index.html 去加载旧 JS，
    // 改了前端却看不到效果（表现为「修了还报同样的错」）。带哈希的 assets 可以长缓存。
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
    // SPA fallback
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

// ---------------- 请求模型 ----------------
record ParseReq(string Url);

record PlaylistItemDto(string Url, string Title, string Source);

class PlaylistReq
{
    public string Url { get; set; } = "";
    public int? Limit { get; set; }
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

class WebStore
{
    private sealed class StoreDto
    {
        public List<HistoryEntry> History { get; set; } = new();
        public int MaxConcurrentDownloads { get; set; } = 2;
        public bool AutoSubtitles { get; set; } = true;
        public string Theme { get; set; } = "dark";
        public string AccentTheme { get; set; } = "amber";
        // 本机同步开关与安全设置变更时间/哈希（都不属于同步快照里的本机私有项）。
        public bool SyncEnabled { get; set; } = true;
        public long SettingsUpdatedAt { get; set; }
        public string SettingsHash { get; set; } = "";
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
        _data.MaxConcurrentDownloads = Math.Clamp(_data.MaxConcurrentDownloads, 1, 6);
        _data.Theme = SyncRules.NormalizeTheme(_data.Theme);
        _data.AccentTheme = SyncRules.NormalizeAccent(_data.AccentTheme);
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
        };
    }

    public SyncSnapshot CreateSyncSnapshot()
    {
        lock (_gate) return CreateSyncSnapshotLocked();
    }

    /// <summary>对端通过 /sync 推送快照时（或本机主动同步前）合并并落盘；未开启返回 null。</summary>
    public SyncSnapshot? MergeSyncSnapshot(SyncSnapshot? remote)
    {
        if (remote is null) return null;
        lock (_gate)
        {
            if (!_data.SyncEnabled) return null;
            var local = CreateSyncSnapshotLocked();
            var merged = SyncRules.MergeSnapshots(local, remote);
            ApplyMergedLocked(merged);
            SaveLocked();
            return merged;
        }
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
        _data.SettingsUpdatedAt = Math.Max(0, merged.SettingsUpdatedAt);
        _data.SettingsHash = string.IsNullOrWhiteSpace(merged.SettingsHash)
            ? SafeHashLocked() : merged.SettingsHash;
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

// ---------------- 跨设备同步：安全快照、合并规则与 LAN 客户端 ----------------

sealed class SyncSettings
{
    public string Theme { get; set; } = "light";
    public string AccentTheme { get; set; } = "amber";
    public bool AutoSubtitles { get; set; } = true;
}

sealed class SyncHistoryItem
{
    public string Url { get; set; } = "";
    public string Title { get; set; } = "";
    public string Uploader { get; set; } = "";
    public string Source { get; set; } = "";
    public long Time { get; set; }
    public bool Favorite { get; set; }
}

sealed class SyncSnapshot
{
    public List<SyncHistoryItem> History { get; set; } = new();
    public SyncSettings Settings { get; set; } = new();
    public long SettingsUpdatedAt { get; set; }
    public string SettingsHash { get; set; } = "";
}

static class SyncRules
{
    public static string NormalizeTheme(string? theme) =>
        string.Equals((theme ?? "").Trim(), "dark", StringComparison.OrdinalIgnoreCase) ? "dark" : "light";

    public static string NormalizeAccent(string? accent) =>
        string.Equals((accent ?? "").Trim(), "pink", StringComparison.OrdinalIgnoreCase) ? "pink" : "amber";

    public static SyncSettings NormalizeSettings(SyncSettings? settings) => new()
    {
        Theme = NormalizeTheme(settings?.Theme),
        AccentTheme = NormalizeAccent(settings?.AccentTheme),
        AutoSubtitles = settings?.AutoSubtitles ?? true,
    };

    /// <summary>与桌面 C# / Android Java 完全一致的规范字符串哈希。</summary>
    public static string HashSettings(SyncSettings? settings)
    {
        var s = NormalizeSettings(settings);
        var canonical = $"theme={s.Theme}\naccentTheme={s.AccentTheme}\nautoSubtitles={(s.AutoSubtitles ? "1" : "0")}\n";
        return Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(canonical))).ToLowerInvariant();
    }

    public static SyncSnapshot NormalizeSnapshot(SyncSnapshot? snapshot)
    {
        var history = new List<SyncHistoryItem>();
        foreach (var item in snapshot?.History ?? new List<SyncHistoryItem>())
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

    public static List<SyncHistoryItem> MergeHistory(
        IEnumerable<SyncHistoryItem>? left, IEnumerable<SyncHistoryItem>? right)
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

        foreach (var item in left ?? Array.Empty<SyncHistoryItem>()) Add(item);
        foreach (var item in right ?? Array.Empty<SyncHistoryItem>()) Add(item);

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
        if (lh == rh) return (l, Math.Max(leftUpdatedAt, rightUpdatedAt), lh);
        if (leftUpdatedAt > rightUpdatedAt) return (l, leftUpdatedAt, lh);
        if (rightUpdatedAt > leftUpdatedAt) return (r, rightUpdatedAt, rh);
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

// ---------------- 下载任务与持久化队列 ----------------
class DownloadTask
{
    public string TaskId { get; set; } = Guid.NewGuid().ToString("N")[..12];
    public string Url { get; set; } = "";
    public string FormatId { get; set; } = "";
    public string DirectUrl { get; set; } = "";
    public string Kind { get; set; } = "video";
    public string Title { get; set; } = "";
    public string SavePath { get; set; } = "";
    public string MediaId { get; set; } = "";
    public string Uploader { get; set; } = "";
    public string Source { get; set; } = "";
    public string Status { get; set; } = "queued";
    public double Progress { get; set; }
    public string Speed { get; set; } = "";
    public string Eta { get; set; } = "";
    public string Filename { get; set; } = "";
    public string Error { get; set; } = "";
    public long Total { get; set; }
    public long Downloaded { get; set; }
    public string EngineTaskId { get; set; } = "";
    public DateTime CreatedAt { get; set; } = DateTime.Now;
    public bool Ephemeral { get; set; }

    // 运行时字段（不随队列落盘）
    public Process? Proc { get; set; }
    public CancellationTokenSource Cts { get; set; } = new();
    public string PauseSentFor { get; set; } = "";
    public string CancelSentFor { get; set; } = "";
    public Task ControlTail { get; set; } = Task.CompletedTask;

    public void CancelLocal()
    {
        try { Proc?.Kill(true); } catch { }
        try { Cts.Cancel(); } catch { }
    }

    public object ToDto(int queuePosition = 0, bool canMoveUp = false, bool canMoveDown = false) => new
    {
        taskId = TaskId,
        url = Url,
        title = Title,
        savePath = SavePath,
        status = Status,
        progress = Math.Round(Progress, 1),
        speed = Speed,
        eta = Eta,
        filename = Filename,
        error = Error,
        formatId = FormatId,
        kind = Kind,
        directUrl = DirectUrl,
        mediaId = MediaId,
        uploader = Uploader,
        source = Source,
        total = Total,
        downloaded = Downloaded,
        ephemeral = Ephemeral,
        queuePosition,
        canPause = !Ephemeral && Status == "running",
        canResume = !Ephemeral && Status == "paused",
        canMoveUp,
        canMoveDown,
        createdAt = CreatedAt,
    };
}

class DownloadTaskManager
{
    private sealed class QueueEntry
    {
        public string TaskId { get; set; } = "";
        public string Url { get; set; } = "";
        public string FormatId { get; set; } = "";
        public string DirectUrl { get; set; } = "";
        public string Kind { get; set; } = "";
        public string Title { get; set; } = "";
        public string SavePath { get; set; } = "";
        public string MediaId { get; set; } = "";
        public string Uploader { get; set; } = "";
        public string Source { get; set; } = "";
        public string Status { get; set; } = "";
        public string Filename { get; set; } = "";
        public string Error { get; set; } = "";
        public double Progress { get; set; }
        public long Total { get; set; }
        public long Downloaded { get; set; }
        public DateTime CreatedAt { get; set; }
    }

    private readonly object _gate = new();
    private readonly WebStore _store;
    private readonly string _defaultSaveDir;
    private readonly string _queueFile;
    private readonly Timer _saveTimer;
    private readonly List<DownloadTask> _tasks = new();
    private readonly List<string> _pending = new();
    private int _active;
    private int _savePending;

    public DownloadTaskManager(string defaultSaveDir, WebStore store)
    {
        _store = store;
        _defaultSaveDir = defaultSaveDir;
        _queueFile = Path.Combine(store.DataDir, "web-queue.json");
        _saveTimer = new Timer(_ => SaveQueueNow(), null, Timeout.Infinite, Timeout.Infinite);
        RestoreQueue();
        Pump();
    }

    public DownloadTask Enqueue(DownloadReq req, string dir)
    {
        var task = new DownloadTask
        {
            Url = (req.Url ?? "").Trim(),
            FormatId = req.FormatId ?? "",
            DirectUrl = req.DirectUrl ?? "",
            Kind = string.IsNullOrWhiteSpace(req.Kind) ? "video" : req.Kind!,
            Title = string.IsNullOrWhiteSpace(req.Title) ? "video" : req.Title!.Trim(),
            SavePath = dir,
            MediaId = req.MediaId ?? "",
            Uploader = req.Uploader ?? "",
            Source = req.Source ?? "",
            Status = "queued",
        };
        lock (_gate)
        {
            _tasks.Add(task);
            _pending.Add(task.TaskId);
        }
        ScheduleSave();
        Pump();
        return task;
    }

    public DownloadTask CreateEphemeral(string url, string title, string saveDir)
    {
        var task = new DownloadTask
        {
            Url = url,
            Title = title,
            SavePath = saveDir,
            Status = "running",
            Ephemeral = true,
            Kind = "stream",
        };
        lock (_gate) _tasks.Add(task);
        return task;
    }

    private void Pump()
    {
        var starting = new List<DownloadTask>();
        lock (_gate)
        {
            var capacity = Math.Max(1, _store.MaxConcurrentDownloads);
            while (_active < capacity && _pending.Count > 0)
            {
                var id = _pending[0];
                _pending.RemoveAt(0);
                var task = _tasks.FirstOrDefault(t => t.TaskId == id);
                if (task is null || task.Status != "queued") continue;
                task.Status = "running";
                task.Speed = "";
                task.Error = "";
                _active++;
                starting.Add(task);
            }
        }
        if (starting.Count > 0) ScheduleSave();
        foreach (var task in starting)
            _ = Task.Run(() => ExecuteAsync(task));
    }

    public void Reschedule() => Pump();

    /// <summary>同一链接 + 同一格式是否已在排队/下载/暂停中，用于合集批量入队去重。</summary>
    public bool HasActiveUrl(string url, string formatId)
    {
        if (string.IsNullOrWhiteSpace(url)) return false;
        lock (_gate)
        {
            return _tasks.Any(t => !t.Ephemeral &&
                string.Equals(t.Url, url, StringComparison.OrdinalIgnoreCase) &&
                string.Equals(t.FormatId ?? "", formatId ?? "", StringComparison.OrdinalIgnoreCase) &&
                (t.Status is "queued" or "running" or "paused"));
        }
    }

    private void OnEngineEvent(DownloadTask task, CancellationTokenSource runCts, EngineEvent ev)
    {
        string? controlAction = null;
        string? controlEngineId = null;
        string? controlDir = null;
        lock (_gate)
        {
            if (!ReferenceEquals(task.Cts, runCts)) return;
            if (!string.IsNullOrEmpty(ev.TaskId))
            {
                if (task.EngineTaskId != ev.TaskId)
                {
                    task.EngineTaskId = ev.TaskId;
                    task.PauseSentFor = "";
                    task.CancelSentFor = "";
                }
                if (task.Status == "paused" && task.PauseSentFor != ev.TaskId)
                {
                    task.PauseSentFor = ev.TaskId;
                    controlAction = "pause";
                    controlEngineId = ev.TaskId;
                    controlDir = task.SavePath;
                }
                else if (task.Status == "error" && task.Error == "已取消" && task.CancelSentFor != ev.TaskId)
                {
                    task.CancelSentFor = ev.TaskId;
                    controlAction = "cancel";
                    controlEngineId = ev.TaskId;
                    controlDir = task.SavePath;
                }
            }
            if (ev.HasProgress) task.Progress = ev.Progress;
            if (ev.HasSpeed) task.Speed = ev.Speed;
            if (ev.HasTitle && !string.IsNullOrWhiteSpace(ev.Title)) task.Title = ev.Title.Trim();
            if (ev.HasFilename && !string.IsNullOrEmpty(ev.Filename)) task.Filename = ev.Filename;
            if (ev.Total > 0) task.Total = ev.Total;
            if (ev.Downloaded > 0) task.Downloaded = ev.Downloaded;
            if (ev.Status == "done")
            {
                task.Status = "done";
                task.Progress = 100;
                task.Speed = "";
                task.Error = "";
            }
            else if (ev.Status == "error")
            {
                var cancelled = task.Status == "error" && task.Error == "已取消";
                if (!cancelled && task.Status != "done")
                {
                    task.Status = "error";
                    task.Speed = "";
                    task.Error = ev.HasError && !string.IsNullOrWhiteSpace(ev.Error) ? ev.Error : "下载失败";
                }
            }
        }
        if (controlAction is not null && controlEngineId is not null && controlDir is not null)
        {
            var a = controlAction; var id = controlEngineId; var d = controlDir;
            QueueControl(task, () => VspBridge.ControlAsync(a, id, d));
        }
        ScheduleSave();
    }

    private static void QueueControl(DownloadTask task, Func<Task> work)
    {
        lock (task)
        {
            task.ControlTail = task.ControlTail.ContinueWith(async _ =>
            {
                try { await work(); } catch { }
            }, TaskScheduler.Default).Unwrap();
        }
    }

    private async Task ExecuteAsync(DownloadTask task)
    {
        var runCts = task.Cts;
        try
        {
            if (runCts.IsCancellationRequested) return;
            if (task.Kind == "image" && !string.IsNullOrWhiteSpace(task.DirectUrl))
            {
                var dir = string.IsNullOrWhiteSpace(task.SavePath) ? _defaultSaveDir : task.SavePath;
                Directory.CreateDirectory(dir);
                await DownloadImageAsync(task, runCts.Token);
            }
            else
            {
                var direct = task.DirectUrl ?? "";
                var formatId = task.FormatId ?? "";
                if (!string.IsNullOrEmpty(direct) &&
                    !formatId.StartsWith("url:", StringComparison.Ordinal) &&
                    !formatId.StartsWith("img:", StringComparison.Ordinal))
                    formatId = "url:" + direct;
                if (string.IsNullOrWhiteSpace(formatId)) formatId = "best";
                var dir = string.IsNullOrWhiteSpace(task.SavePath) ? _defaultSaveDir : task.SavePath;
                Directory.CreateDirectory(dir);
                var (exitCode, err) = await VspBridge.DownloadAsync(task, task.Url, formatId, task.Title, dir,
                    ev => OnEngineEvent(task, runCts, ev));
                lock (_gate)
                {
                    if (ReferenceEquals(task.Cts, runCts) && task.Status == "running")
                    {
                        if (exitCode == 0)
                        {
                            task.Status = "done";
                            task.Progress = 100;
                            task.Speed = "";
                            task.Error = "";
                        }
                        else
                        {
                            task.Status = "error";
                            task.Speed = "";
                            task.Error = string.IsNullOrWhiteSpace(err) ? "下载失败" : Truncate(err, 300);
                        }
                    }
                    else if (ReferenceEquals(task.Cts, runCts) && task.Status == "paused")
                    {
                        task.Status = "error";
                        task.Speed = "";
                        task.Error = "下载进程已退出，请重试";
                    }
                }
            }
            lock (_gate)
            {
                if (ReferenceEquals(task.Cts, runCts) && task.Status == "running")
                {
                    task.Status = "done";
                    task.Progress = 100;
                    task.Speed = "";
                    task.Error = "";
                }
            }
        }
        catch (OperationCanceledException)
        {
            lock (_gate)
            {
                if (ReferenceEquals(task.Cts, runCts) && task.Status != "done")
                {
                    task.Status = "error";
                    task.Error = "已取消";
                    task.Speed = "";
                }
            }
        }
        catch (Exception ex)
        {
            lock (_gate)
            {
                if (ReferenceEquals(task.Cts, runCts) && task.Status is not "done" and not "error")
                {
                    task.Status = "error";
                    task.Error = ex.Message;
                    task.Speed = "";
                }
            }
        }
        finally
        {
            lock (_gate)
            {
                if (ReferenceEquals(task.Cts, runCts)) task.Proc = null;
                _active = Math.Max(0, _active - 1);
            }
            ScheduleSave();
            Pump();
        }
    }

    private static string Truncate(string s, int n) => s.Length <= n ? s : s[..n];

    private async Task DownloadImageAsync(DownloadTask task, CancellationToken ct)
    {
        var ext = ".jpg";
        var m = Regex.Match(task.DirectUrl, @"\.(jpg|jpeg|png|webp|gif|bmp)(\?|$)", RegexOptions.IgnoreCase);
        if (m.Success) ext = "." + m.Groups[1].Value.ToLower();
        var safe = Regex.Replace(task.Title, @"[\\/:*?""<>|]", "_").Trim();
        if (safe.Length > 80) safe = safe[..80];
        if (string.IsNullOrEmpty(safe)) safe = "image";
        Directory.CreateDirectory(task.SavePath);
        var name = safe + ext;
        var path = Path.Combine(task.SavePath, name);
        if (File.Exists(path))
        {
            var index = 2;
            while (File.Exists(Path.Combine(task.SavePath, $"{safe} ({index}){ext}"))) index++;
            name = $"{safe} ({index}){ext}";
            path = Path.Combine(task.SavePath, name);
        }

        using var client = new HttpClient(new HttpClientHandler { AllowAutoRedirect = true });
        using var req = new HttpRequestMessage(HttpMethod.Get, task.DirectUrl);
        if (!string.IsNullOrEmpty(task.Url) && Uri.TryCreate(task.Url, UriKind.Absolute, out var referer))
            req.Headers.Referrer = referer;
        using var resp = await client.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);
        resp.EnsureSuccessStatusCode();
        var total = resp.Content.Headers.ContentLength ?? 0;
        task.Total = total;
        try
        {
            await using var fs = new FileStream(path, FileMode.Create, FileAccess.Write, FileShare.None, 81920, true);
            await using var src = await resp.Content.ReadAsStreamAsync(ct);
            var buf = new byte[81920];
            long downloaded = 0;
            int read;
            while ((read = await src.ReadAsync(buf, ct)) > 0)
            {
                await WaitWhilePausedAsync(task, ct);
                await fs.WriteAsync(buf.AsMemory(0, read), ct);
                downloaded += read;
                task.Downloaded = downloaded;
                if (total > 0) task.Progress = downloaded * 100.0 / total;
            }
            task.Filename = name;
            task.Progress = 100;
            task.Status = "done";
        }
        catch
        {
            try { if (File.Exists(path)) File.Delete(path); } catch { }
            throw;
        }
    }

    private static async Task WaitWhilePausedAsync(DownloadTask task, CancellationToken ct)
    {
        while (task.Status == "paused" && !ct.IsCancellationRequested)
            await Task.Delay(200, ct);
    }

    public List<object> Snapshot()
    {
        lock (_gate)
        {
            var pendingPos = new Dictionary<string, int>();
            for (var i = 0; i < _pending.Count; i++) pendingPos[_pending[i]] = i + 1;
            return _tasks.Select(t =>
            {
                var pos = pendingPos.TryGetValue(t.TaskId, out var p) ? p : 0;
                var idx = _pending.IndexOf(t.TaskId);
                var canUp = idx > 0;
                var canDown = idx >= 0 && idx < _pending.Count - 1;
                return t.ToDto(pos, canUp, canDown);
            }).ToList();
        }
    }

    public object? GetDto(string id)
    {
        lock (_gate)
        {
            var task = _tasks.FirstOrDefault(t => t.TaskId == id);
            if (task is null) return null;
            var pendingPos = new Dictionary<string, int>();
            for (var i = 0; i < _pending.Count; i++) pendingPos[_pending[i]] = i + 1;
            var pos = pendingPos.TryGetValue(task.TaskId, out var p) ? p : 0;
            var idx = _pending.IndexOf(task.TaskId);
            return task.ToDto(pos, idx > 0, idx >= 0 && idx < _pending.Count - 1);
        }
    }

    public void Pause(string taskId)
    {
        DownloadTask? task;
        string engineId = "", dir = "";
        lock (_gate)
        {
            task = _tasks.FirstOrDefault(t => t.TaskId == taskId);
            if (task is null || task.Ephemeral || task.Status != "running") return;
            task.Status = "paused";
            task.Speed = "";
            engineId = task.EngineTaskId;
            dir = task.SavePath;
            task.PauseSentFor = "";
            if (!string.IsNullOrEmpty(engineId)) task.PauseSentFor = engineId;
        }
        ScheduleSave();
        if (!string.IsNullOrEmpty(engineId))
            QueueControl(task, () => VspBridge.ControlAsync("pause", engineId, dir));
    }

    public void Resume(string taskId)
    {
        DownloadTask? task;
        string engineId = "", dir = "";
        lock (_gate)
        {
            task = _tasks.FirstOrDefault(t => t.TaskId == taskId);
            if (task is null || task.Ephemeral || task.Status != "paused") return;
            task.Status = "running";
            task.Speed = "";
            task.Error = "";
            engineId = task.EngineTaskId;
            dir = task.SavePath;
            task.PauseSentFor = "";
        }
        ScheduleSave();
        if (!string.IsNullOrEmpty(engineId))
            QueueControl(task, () => VspBridge.ControlAsync("resume", engineId, dir));
    }

    private static void CancelProcess(DownloadTask task)
    {
        string engineId = "";
        lock (task) engineId = task.EngineTaskId;
        if (!string.IsNullOrEmpty(engineId))
        {
            var id = engineId;
            var dir = task.SavePath;
            var procAtCancel = task.Proc;
            QueueControl(task, async () =>
            {
                await VspBridge.ControlAsync("cancel", id, dir);
                await Task.Delay(4000);
                try { if (procAtCancel is { HasExited: false }) procAtCancel.Kill(true); } catch { }
            });
        }
        else
        {
            task.CancelLocal();
        }
    }

    public void Cancel(string taskId)
    {
        DownloadTask? task;
        lock (_gate)
        {
            task = _tasks.FirstOrDefault(t => t.TaskId == taskId);
            if (task is null) return;
            if (task.Status is not ("queued" or "running" or "paused")) return;
            if (task.Status == "queued") _pending.Remove(taskId);
            task.Status = "error";
            task.Error = "已取消";
            task.Speed = "";
            if (!string.IsNullOrEmpty(task.EngineTaskId)) task.CancelSentFor = task.EngineTaskId;
        }
        CancelProcess(task);
        ScheduleSave();
    }

    public void Retry(string taskId)
    {
        DownloadTask? task;
        lock (_gate)
        {
            task = _tasks.FirstOrDefault(t => t.TaskId == taskId);
            if (task is null || task.Ephemeral) return;
            if (task.Status is "queued" or "running" or "paused") return;
            var oldCts = task.Cts;
            task.Cts = new CancellationTokenSource();
            try { oldCts.Cancel(); } catch { }
            task.Status = "queued";
            task.Error = "";
            task.Progress = 0;
            task.Speed = "";
            task.Eta = "";
            task.Filename = "";
            task.Total = 0;
            task.Downloaded = 0;
            task.EngineTaskId = "";
            task.PauseSentFor = "";
            task.CancelSentFor = "";
            if (!_pending.Contains(task.TaskId)) _pending.Add(task.TaskId);
        }
        ScheduleSave();
        Pump();
    }

    public int RetryAllFailed()
    {
        List<string> ids;
        lock (_gate)
        {
            ids = _tasks.Where(t => !t.Ephemeral && t.Status == "error" && t.Error != "已取消")
                        .Select(t => t.TaskId).ToList();
        }
        foreach (var id in ids) Retry(id);
        return ids.Count;
    }

    public bool Move(string taskId, int delta)
    {
        lock (_gate)
        {
            var index = _pending.IndexOf(taskId);
            var target = index + delta;
            if (index < 0 || target < 0 || target >= _pending.Count) return false;
            var otherId = _pending[target];
            (_pending[index], _pending[target]) = (_pending[target], _pending[index]);
            var ia = _tasks.FindIndex(t => t.TaskId == taskId);
            var ib = _tasks.FindIndex(t => t.TaskId == otherId);
            if (ia >= 0 && ib >= 0) (_tasks[ia], _tasks[ib]) = (_tasks[ib], _tasks[ia]);
        }
        ScheduleSave();
        return true;
    }

    public bool Remove(string taskId)
    {
        DownloadTask? task;
        bool active = false;
        lock (_gate)
        {
            task = _tasks.FirstOrDefault(t => t.TaskId == taskId);
            if (task is null) return false;
            if (task.Status == "queued") _pending.Remove(taskId);
            if (task.Status is "queued" or "running" or "paused")
            {
                task.Status = "error";
                task.Error = "已取消";
                task.Speed = "";
                if (!string.IsNullOrEmpty(task.EngineTaskId)) task.CancelSentFor = task.EngineTaskId;
                active = true;
            }
            _tasks.RemoveAll(t => t.TaskId == taskId);
        }
        if (active) CancelProcess(task);
        if (!task.Ephemeral && !string.IsNullOrEmpty(task.Filename) && task.SavePath != "（浏览器下载）")
        {
            try
            {
                var fp = Path.Combine(task.SavePath, task.Filename);
                if (File.Exists(fp)) File.Delete(fp);
            }
            catch { }
        }
        ScheduleSave();
        return true;
    }

    public void ClearFinished()
    {
        lock (_gate)
        {
            _tasks.RemoveAll(t => t.Status is "done" or "error");
        }
        ScheduleSave();
    }

    private void ScheduleSave()
    {
        if (Interlocked.Exchange(ref _savePending, 1) == 0)
        {
            try { _saveTimer.Change(800, Timeout.Infinite); } catch { }
        }
    }

    public void FlushQueue()
    {
        try { _saveTimer.Change(Timeout.Infinite, Timeout.Infinite); } catch { }
        SaveQueueNow();
    }

    private void SaveQueueNow()
    {
        Interlocked.Exchange(ref _savePending, 0);
        List<QueueEntry> snapshot;
        lock (_gate)
        {
            snapshot = _tasks.Where(t => !t.Ephemeral).Select(t => new QueueEntry
            {
                TaskId = t.TaskId, Url = t.Url, FormatId = t.FormatId, DirectUrl = t.DirectUrl,
                Kind = t.Kind, Title = t.Title, SavePath = t.SavePath, MediaId = t.MediaId,
                Uploader = t.Uploader, Source = t.Source, Status = t.Status,
                Filename = t.Filename, Error = t.Error, Progress = t.Progress,
                Total = t.Total, Downloaded = t.Downloaded, CreatedAt = t.CreatedAt,
            }).ToList();
        }
        try
        {
            var dir = Path.GetDirectoryName(_queueFile);
            if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
            var tmp = _queueFile + ".tmp";
            File.WriteAllText(tmp, JsonSerializer.Serialize(snapshot, new JsonSerializerOptions
            {
                PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
                PropertyNameCaseInsensitive = true,
            }));
            File.Move(tmp, _queueFile, true);
        }
        catch { }
    }

    private void RestoreQueue()
    {
        try
        {
            if (!File.Exists(_queueFile)) return;
            var items = JsonSerializer.Deserialize<List<QueueEntry>>(File.ReadAllText(_queueFile),
                new JsonSerializerOptions { PropertyNameCaseInsensitive = true });
            if (items is null) return;
            lock (_gate)
            {
                foreach (var item in items)
                {
                    if (string.IsNullOrWhiteSpace(item.Url)) continue;
                    if (string.IsNullOrWhiteSpace(item.FormatId) &&
                        string.IsNullOrWhiteSpace(item.DirectUrl) &&
                        !string.Equals(item.Kind, "image", StringComparison.OrdinalIgnoreCase)) continue;
                    var status = item.Status;
                    var error = item.Error;
                    if (status is "running" or "paused")
                    {
                        status = "error";
                        error = "服务已重启，下载未完成，请重试";
                    }
                    if (status is not ("queued" or "done" or "error"))
                    {
                        status = "error";
                        error = "任务状态异常，请重试";
                    }
                    var task = new DownloadTask
                    {
                        TaskId = string.IsNullOrWhiteSpace(item.TaskId)
                            ? Guid.NewGuid().ToString("N")[..12] : item.TaskId,
                        Url = item.Url,
                        FormatId = item.FormatId ?? "",
                        DirectUrl = item.DirectUrl ?? "",
                        Kind = string.IsNullOrWhiteSpace(item.Kind) ? "video" : item.Kind,
                        Title = string.IsNullOrWhiteSpace(item.Title) ? "video" : item.Title,
                        SavePath = string.IsNullOrWhiteSpace(item.SavePath) ? _defaultSaveDir : item.SavePath,
                        MediaId = item.MediaId ?? "",
                        Uploader = item.Uploader ?? "",
                        Source = item.Source ?? "",
                        Status = status,
                        Filename = item.Filename ?? "",
                        Error = error ?? "",
                        Progress = item.Progress,
                        Total = item.Total,
                        Downloaded = item.Downloaded,
                        CreatedAt = item.CreatedAt == default ? DateTime.Now : item.CreatedAt,
                    };
                    _tasks.Add(task);
                    if (status == "queued") _pending.Add(task.TaskId);
                }
            }
        }
        catch { }
    }
}

// ---------------- App 引擎（vsp.py）桥接 ----------------
// web 与 app 共用同一份解析 / 下载实现：站点提取器、HLS 分片下载（刷新播放列表、
// 指数退避、分片缓存）都只有一套代码，不会出现「App 能下、网页卡死」的分叉。

class PythonLocator
{
    private static string? _cached;
    private static readonly object _lock = new();

    public static string Exe
    {
        get
        {
            lock (_lock)
            {
                if (_cached != null) return _cached;
                _cached = Probe() ?? "python";
                Console.WriteLine($"Python 解释器：{_cached}");
                return _cached;
            }
        }
    }

    private static string? Probe()
    {
        var cands = new List<string>();
        var env = Environment.GetEnvironmentVariable("VSP_PYTHON");
        if (!string.IsNullOrWhiteSpace(env)) cands.Add(env);
        cands.Add("python");
        try
        {
            var root = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile),
                                    ".dsh", "dsh-runtimes");
            if (Directory.Exists(root))
                foreach (var d in Directory.GetDirectories(root))
                    cands.Add(Path.Combine(d, "dependencies", "python", "python.exe"));
        }
        catch { }
        cands.Add("py");

        foreach (var c in cands)
        {
            try
            {
                var psi = new ProcessStartInfo
                {
                    FileName = c,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                    StandardOutputEncoding = Encoding.UTF8,
                    UseShellExecute = false,
                    CreateNoWindow = true,
                };
                psi.ArgumentList.Add("-c");
                psi.ArgumentList.Add("import sys,yt_dlp;print(sys.executable)");
                using var p = new Process { StartInfo = psi };
                p.Start();
                var stdout = p.StandardOutput.ReadToEnd();
                if (!p.WaitForExit(15000)) { try { p.Kill(true); } catch { } continue; }
                if (p.ExitCode == 0 && stdout.Trim().Length > 0) return stdout.Trim();
            }
            catch { }
        }
        return null;
    }
}

class VspBridge
{
    private static string? _script;

    public static string ScriptPath
    {
        get
        {
            if (_script != null) return _script;
            var cands = new List<string>();
            var env = Environment.GetEnvironmentVariable("VSP_PY_SCRIPT");
            if (!string.IsNullOrWhiteSpace(env)) cands.Add(env);
            var roots = new List<string> { AppContext.BaseDirectory, Directory.GetCurrentDirectory() };
            var d = Directory.GetCurrentDirectory();
            for (int i = 0; i < 4 && d.Length > 3; i++)
            {
                d = Path.GetDirectoryName(d) ?? d;
                if (d.Length <= 3) break;
                roots.Add(d);
            }
            foreach (var r in roots) cands.Add(Path.Combine(r, "python", "vsp_cli.py"));
            foreach (var c in cands)
                if (File.Exists(c)) { _script = c; return c; }
            throw new Exception("找不到 vsp_cli.py，无法加载 App 引擎");
        }
    }

    private static ProcessStartInfo MakePsi()
    {
        var psi = new ProcessStartInfo
        {
            FileName = PythonLocator.Exe,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            StandardOutputEncoding = Encoding.UTF8,
            StandardErrorEncoding = Encoding.UTF8,
            UseShellExecute = false,
            CreateNoWindow = true,
        };
        return psi;
    }

    public static async Task<string> ParseAsync(string url)
    {
        var psi = MakePsi();
        psi.ArgumentList.Add(ScriptPath);
        psi.ArgumentList.Add("parse");
        psi.ArgumentList.Add(url);

        using var proc = new Process { StartInfo = psi };
        proc.Start();
        var outTask = proc.StandardOutput.ReadToEndAsync();
        var errTask = proc.StandardError.ReadToEndAsync();
        var exitTask = proc.WaitForExitAsync();
        var timeout = Task.Delay(90000);
        if (await Task.WhenAny(Task.WhenAll(outTask, errTask, exitTask), timeout) == timeout)
        {
            try { proc.Kill(true); } catch { }
            throw new Exception("App 引擎解析超时（90 秒）");
        }
        var stdout = (await outTask).Trim();
        var stderr = (await errTask).Trim();
        if (proc.ExitCode != 0 || string.IsNullOrEmpty(stdout))
        {
            var msg = string.IsNullOrEmpty(stderr) ? "App 引擎解析失败" : stderr.Split('\n')[0].Trim();
            throw new Exception(msg);
        }
        return stdout;
    }

    public static async Task<string> PlaylistAsync(string url, int limit = 200)
    {
        var psi = MakePsi();
        psi.ArgumentList.Add(ScriptPath);
        psi.ArgumentList.Add("playlist");
        psi.ArgumentList.Add(url);
        psi.ArgumentList.Add(Math.Clamp(limit, 1, 500).ToString());
        psi.ArgumentList.Add(""); // 代理
        psi.ArgumentList.Add(""); // cookie 文件

        using var proc = new Process { StartInfo = psi };
        proc.Start();
        var outTask = proc.StandardOutput.ReadToEndAsync();
        var errTask = proc.StandardError.ReadToEndAsync();
        var exitTask = proc.WaitForExitAsync();
        var timeout = Task.Delay(120000);
        if (await Task.WhenAny(Task.WhenAll(outTask, errTask, exitTask), timeout) == timeout)
        {
            try { proc.Kill(true); } catch { }
            throw new Exception("读取播放列表超时（120 秒）");
        }
        var stdout = (await outTask).Trim();
        var stderr = (await errTask).Trim();
        if (!stdout.StartsWith("{"))
        {
            var msg = string.IsNullOrEmpty(stderr) ? "读取播放列表失败" : stderr.Split('\n')[0].Trim();
            throw new Exception(msg);
        }
        return stdout;
    }

    public static async Task<string> SubtitlesListAsync(string url)
    {
        var psi = MakePsi();
        psi.ArgumentList.Add(ScriptPath);
        psi.ArgumentList.Add("subtitles-list");
        psi.ArgumentList.Add(url);
        psi.ArgumentList.Add(""); // 代理
        psi.ArgumentList.Add(""); // cookie 文件

        using var proc = new Process { StartInfo = psi };
        proc.Start();
        var outTask = proc.StandardOutput.ReadToEndAsync();
        var errTask = proc.StandardError.ReadToEndAsync();
        var exitTask = proc.WaitForExitAsync();
        var timeout = Task.Delay(120000);
        if (await Task.WhenAny(Task.WhenAll(outTask, errTask, exitTask), timeout) == timeout)
        {
            try { proc.Kill(true); } catch { }
            throw new Exception("读取在线字幕列表超时（120 秒）");
        }
        var stdout = (await outTask).Trim();
        var stderr = (await errTask).Trim();
        if (!stdout.StartsWith("{"))
        {
            var msg = string.IsNullOrEmpty(stderr) ? "读取在线字幕列表失败" : stderr.Split('\n')[0].Trim();
            throw new Exception(msg);
        }
        return stdout;
    }

    public static async Task<string> SubtitlesAsync(
        string url, string title, string lang, string dir, string nameTemplate,
        string quality, string uploader, string mediaId, string source)
    {
        var psi = MakePsi();
        psi.ArgumentList.Add(ScriptPath);
        psi.ArgumentList.Add("subtitles");
        psi.ArgumentList.Add(url);
        psi.ArgumentList.Add(title ?? "");
        psi.ArgumentList.Add(lang ?? "");
        psi.ArgumentList.Add(dir ?? "");
        psi.ArgumentList.Add(nameTemplate ?? "");
        psi.ArgumentList.Add(quality ?? "");
        psi.ArgumentList.Add(uploader ?? "");
        psi.ArgumentList.Add(mediaId ?? "");
        psi.ArgumentList.Add(source ?? "");

        using var proc = new Process { StartInfo = psi };
        proc.Start();
        var outTask = proc.StandardOutput.ReadToEndAsync();
        var errTask = proc.StandardError.ReadToEndAsync();
        var exitTask = proc.WaitForExitAsync();
        var timeout = Task.Delay(120000);
        if (await Task.WhenAny(Task.WhenAll(outTask, errTask, exitTask), timeout) == timeout)
        {
            try { proc.Kill(true); } catch { }
            throw new Exception("下载在线字幕超时（120 秒）");
        }
        var stdout = (await outTask).Trim();
        var stderr = (await errTask).Trim();
        if (!stdout.StartsWith("{"))
        {
            var msg = string.IsNullOrEmpty(stderr) ? "字幕下载失败" : stderr.Split('\n')[0].Trim();
            throw new Exception(msg);
        }
        return stdout;
    }

    public static async Task<(int ExitCode, string Error)> DownloadAsync(
        DownloadTask task, string pageUrl, string formatId, string title, string dir,
        Action<EngineEvent>? onEvent = null)
    {
        try
        {
            var psi = MakePsi();
            psi.ArgumentList.Add(ScriptPath);
            psi.ArgumentList.Add("download");
            psi.ArgumentList.Add(pageUrl);
            psi.ArgumentList.Add(formatId);
            psi.ArgumentList.Add(title);
            psi.ArgumentList.Add(dir);
            psi.ArgumentList.Add("0"); // 限速
            psi.ArgumentList.Add(""); // 命名模板
            psi.ArgumentList.Add(task.MediaId ?? "");
            psi.ArgumentList.Add(task.Uploader ?? "");
            psi.ArgumentList.Add(task.Source ?? "");
            psi.ArgumentList.Add(""); // 代理
            psi.ArgumentList.Add(""); // cookie 文件

            var proc = new Process { StartInfo = psi };
            task.Proc = proc;
            proc.Start();
            var errTask = proc.StandardError.ReadToEndAsync();

            string? line;
            while ((line = await proc.StandardOutput.ReadLineAsync()) != null)
            {
                var s = line.Trim();
                if (!s.StartsWith("{")) continue;
                try
                {
                    using var doc = JsonDocument.Parse(s);
                    var root = doc.RootElement;
                    var ev = new EngineEvent();
                    if (root.TryGetProperty("taskId", out var tid) && tid.ValueKind == JsonValueKind.String)
                        ev.TaskId = tid.GetString() ?? "";
                    if (root.TryGetProperty("status", out var se) && se.ValueKind == JsonValueKind.String)
                        ev.Status = se.GetString() ?? "";
                    if (root.TryGetProperty("progress", out var pr) && pr.ValueKind == JsonValueKind.Number)
                    {
                        ev.Progress = pr.GetDouble();
                        ev.HasProgress = true;
                    }
                    if (root.TryGetProperty("speed", out var sp) && sp.ValueKind == JsonValueKind.String)
                    {
                        ev.Speed = sp.GetString() ?? "";
                        ev.HasSpeed = true;
                    }
                    if (root.TryGetProperty("title", out var ttl) && ttl.ValueKind == JsonValueKind.String)
                    {
                        ev.Title = ttl.GetString() ?? "";
                        ev.HasTitle = true;
                    }
                    if (root.TryGetProperty("filename", out var fn) && fn.ValueKind == JsonValueKind.String)
                    {
                        ev.Filename = fn.GetString() ?? "";
                        ev.HasFilename = true;
                    }
                    if (root.TryGetProperty("error", out var er) && er.ValueKind == JsonValueKind.String)
                    {
                        ev.Error = er.GetString() ?? "";
                        ev.HasError = true;
                    }
                    if (root.TryGetProperty("total", out var tt) && tt.ValueKind == JsonValueKind.Number)
                        ev.Total = (long)tt.GetDouble();
                    if (root.TryGetProperty("downloaded", out var dd) && dd.ValueKind == JsonValueKind.Number)
                        ev.Downloaded = (long)dd.GetDouble();
                    onEvent?.Invoke(ev);
                }
                catch { }
            }
            await proc.WaitForExitAsync();
            var stderr = "";
            try { stderr = (await errTask).Trim(); } catch { }
            return (proc.ExitCode, stderr);
        }
        catch (Exception ex)
        {
            return (-1, ex.Message);
        }
    }

    public static async Task ControlAsync(string action, string engineTaskId, string dir)
    {
        try
        {
            if (string.IsNullOrWhiteSpace(engineTaskId) || string.IsNullOrWhiteSpace(dir)) return;
            var psi = MakePsi();
            psi.ArgumentList.Add(ScriptPath);
            psi.ArgumentList.Add(action);
            psi.ArgumentList.Add(engineTaskId);
            psi.ArgumentList.Add(dir);
            using var proc = new Process { StartInfo = psi };
            proc.Start();
            _ = proc.StandardError.ReadToEndAsync();
            using var timeout = new CancellationTokenSource(10000);
            try { await proc.WaitForExitAsync(timeout.Token); }
            catch (OperationCanceledException) { try { proc.Kill(true); } catch { } }
        }
        catch { }
    }
}

class EngineEvent
{
    public string TaskId { get; set; } = "";
    public string Status { get; set; } = "";
    public double Progress { get; set; }
    public bool HasProgress { get; set; }
    public string Speed { get; set; } = "";
    public bool HasSpeed { get; set; }
    public string Title { get; set; } = "";
    public bool HasTitle { get; set; }
    public string Filename { get; set; } = "";
    public bool HasFilename { get; set; }
    public string Error { get; set; } = "";
    public bool HasError { get; set; }
    public long Total { get; set; }
    public long Downloaded { get; set; }
}

// ---------------- yt-dlp 调用 ----------------
class YtDlpRunner
{
    // 不能再直接写 "python"：PATH 里的解释器不一定装了 yt_dlp。
    // PythonLocator 会探到一个真正带 yt_dlp 的解释器，vsp 引擎也共用它。
    private static string PythonExe => PythonLocator.Exe;

    private List<string> BaseArgs() => new()
    {
        "-m", "yt_dlp",
        "--no-playlist", "--no-warnings", "--ignore-errors", "--no-check-certificates",
    };

    public async Task<ParseOutcome> ParseAsync(string url)
    {
        var psi = new ProcessStartInfo
        {
            FileName = PythonExe,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            UseShellExecute = false,
            CreateNoWindow = true,
        };
        foreach (var a in BaseArgs()) psi.ArgumentList.Add(a);
        psi.ArgumentList.Add("--dump-json");
        psi.ArgumentList.Add(url);

        using var proc = new Process { StartInfo = psi };
        proc.Start();
        var stdoutTask = proc.StandardOutput.ReadToEndAsync();
        var stderrTask = proc.StandardError.ReadToEndAsync();
        var exitTask = proc.WaitForExitAsync();
        var timeout = Task.Delay(60000);
        var done = await Task.WhenAny(Task.WhenAll(stdoutTask, stderrTask, exitTask), timeout);
        if (done == timeout)
        {
            try { proc.Kill(); } catch { }
            throw new Exception("解析超时（60秒），请检查网络或链接");
        }
        var stdout = await stdoutTask;
        var stderr = await stderrTask;

        if (proc.ExitCode != 0)
            throw new Exception($"解析失败: {Truncate(string.IsNullOrEmpty(stderr) ? stdout : stderr, 500)}");

        var firstLine = stdout.Split('\n', 2)[0];
        using var doc = JsonDocument.Parse(firstLine);
        var root = doc.RootElement;
        string S(string k) => root.TryGetProperty(k, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() ?? "" : "";
        var source = S("extractor_key");
        if (string.IsNullOrWhiteSpace(source)) source = S("extractor");
        if (string.IsNullOrWhiteSpace(source)) source = S("webpage_url_domain");
        return new ParseOutcome(Normalize(root), S("title"), S("uploader"), source);
    }

    private static string Truncate(string s, int n) => s.Length <= n ? s : s[..n];

    private static string HumanSize(double? n)
    {
        if (n is null or <= 0) return "-";
        double v = n.Value;
        string[] units = { "B", "KB", "MB", "GB" };
        int i = 0;
        while (v >= 1024 && i < units.Length - 1) { v /= 1024; i++; }
        return $"{v:F1} {units[i]}";
    }

    private object Normalize(JsonElement d)
    {
        var videos = new List<object>();
        var audios = new List<object>();
        var images = new List<object>();

        if (d.TryGetProperty("formats", out var formats) && formats.ValueKind == JsonValueKind.Array)
        {
            foreach (var f in formats.EnumerateArray())
            {
                string GetStr(string k) => f.TryGetProperty(k, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() ?? "" : "";
                double? GetNum(string k) => f.TryGetProperty(k, out var v) && v.ValueKind == JsonValueKind.Number ? v.GetDouble() : null;

                var fmtId = GetStr("format_id");
                var vcodec = GetStr("vcodec");
                var acodec = GetStr("acodec");
                var ext = GetStr("ext");
                var height = (int?)GetNum("height");
                var width = (int?)GetNum("width");
                var tbr = GetNum("tbr") ?? GetNum("abr") ?? 0;
                var size = GetNum("filesize") ?? GetNum("filesize_approx");
                var furl = GetStr("url");
                if (string.IsNullOrEmpty(furl)) continue;

                var item = new
                {
                    formatId = fmtId,
                    ext,
                    vcodec = vcodec != "none" ? vcodec : null,
                    acodec = acodec != "none" ? acodec : null,
                    width,
                    height,
                    quality = height > 0 ? $"{height}p" : (string.IsNullOrEmpty(GetStr("format")) ? ext : GetStr("format")),
                    bitrate = (int)tbr,
                    size = HumanSize(size),
                    url = furl,
                    container = ext,
                };

                if (vcodec != "none") videos.Add(item);
                else if (acodec != "none") audios.Add(item);
            }
        }

        if (d.TryGetProperty("thumbnails", out var thumbs) && thumbs.ValueKind == JsonValueKind.Array)
        {
            int idx = 0;
            foreach (var t in thumbs.EnumerateArray())
            {
                var u = t.TryGetProperty("url", out var v) ? v.GetString() ?? "" : "";
                if (string.IsNullOrEmpty(u)) continue;
                images.Add(new
                {
                    formatId = $"thumb_{idx++}",
                    quality = t.TryGetProperty("resolution", out var r) ? r.GetString() ?? "thumb" : "thumb",
                    ext = "jpg",
                    size = "-",
                    url = u,
                    width = t.TryGetProperty("width", out var w) && w.ValueKind == JsonValueKind.Number ? (int?)w.GetDouble() : null,
                    height = t.TryGetProperty("height", out var h) && h.ValueKind == JsonValueKind.Number ? (int?)h.GetDouble() : null,
                });
            }
        }

        string S(string k) => d.TryGetProperty(k, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() ?? "" : "";
        double? N(string k) => d.TryGetProperty(k, out var v) && v.ValueKind == JsonValueKind.Number ? v.GetDouble() : null;

        var subtitles = new List<object>();
        var seenSub = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        void AddSubGroup(JsonElement group, bool auto)
        {
            if (group.ValueKind != JsonValueKind.Object) return;
            foreach (var prop in group.EnumerateObject())
            {
                if (seenSub.Count >= 40 || seenSub.Contains(prop.Name)) continue;
                if (prop.Value.ValueKind != JsonValueKind.Array || prop.Value.GetArrayLength() == 0) continue;
                seenSub.Add(prop.Name);
                var name = "";
                foreach (var ent in prop.Value.EnumerateArray())
                {
                    if (ent.ValueKind != JsonValueKind.Object) continue;
                    if (ent.TryGetProperty("name", out var nm) && nm.ValueKind == JsonValueKind.String)
                    {
                        name = nm.GetString() ?? "";
                        if (!string.IsNullOrWhiteSpace(name)) break;
                    }
                }
                if (string.IsNullOrWhiteSpace(name)) name = prop.Name;
                subtitles.Add(new { code = prop.Name, name, auto });
            }
        }
        if (d.TryGetProperty("subtitles", out var subsEl)) AddSubGroup(subsEl, false);
        if (d.TryGetProperty("automatic_captions", out var autoEl)) AddSubGroup(autoEl, true);

        var source = S("extractor_key");
        if (string.IsNullOrWhiteSpace(source)) source = S("extractor");
        if (string.IsNullOrWhiteSpace(source)) source = S("webpage_url_domain");

        return new
        {
            title = S("title"),
            id = S("id"),
            uploader = S("uploader"),
            duration = N("duration") ?? 0,
            thumbnail = S("thumbnail"),
            description = Truncate(S("description"), 500),
            webpageUrl = S("webpage_url"),
            source,
            subtitles,
            videos = videos.OrderByDescending(v => ((dynamic)v).height ?? 0).ToList(),
            audios = audios.OrderByDescending(a => ((dynamic)a).bitrate).ToList(),
            images,
        };
    }

    public async Task DownloadWithYtDlpAsync(DownloadTask task, string url, string? formatId, string dir)
    {
        try
        {
            var outTmpl = Path.Combine(dir, "%(title)s.%(ext)s");
            var fmt = string.IsNullOrEmpty(formatId) ? "best" : formatId;

            var psi = new ProcessStartInfo
            {
                FileName = PythonExe,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                UseShellExecute = false,
                CreateNoWindow = true,
            };
            foreach (var a in BaseArgs()) psi.ArgumentList.Add(a);
            psi.ArgumentList.Add("-f"); psi.ArgumentList.Add(fmt);
            psi.ArgumentList.Add("-o"); psi.ArgumentList.Add(outTmpl);
            psi.ArgumentList.Add("--newline");
            psi.ArgumentList.Add("--progress-template");
            psi.ArgumentList.Add("%(progress.downloaded_bytes)s|%(progress.total_bytes)s|%(progress.speed)s|%(progress.eta)s");
            psi.ArgumentList.Add(url);

            var proc = new Process { StartInfo = psi };
            task.Proc = proc;
            proc.Start();

            var tail = new Queue<string>();
            string? line;
            while ((line = await proc.StandardOutput.ReadLineAsync()) != null)
            {
                tail.Enqueue(line);
                if (tail.Count > 20) tail.Dequeue();

                var parts = line.Split('|');
                if (parts.Length >= 2 && long.TryParse(parts[0], out var dl) && long.TryParse(parts[1], out var total) && total > 0)
                {
                    task.Progress = dl * 100.0 / total;
                    if (parts.Length >= 3 && parts[2] != "NA" && parts[2] != "None") task.Speed = parts[2];
                    if (parts.Length >= 4 && parts[3] != "NA" && parts[3] != "None") task.Eta = parts[3];
                }
            }
            await proc.WaitForExitAsync();

            if (proc.ExitCode == 0)
            {
                task.Status = "done";
                task.Progress = 100;
                task.Filename = task.Title;
            }
            else
            {
                task.Status = "error";
                task.Error = Truncate(string.Join("\n", tail), 500);
            }
        }
        catch (Exception ex)
        {
            task.Status = "error";
            task.Error = ex.Message;
        }
    }

    public async Task DownloadImageAsync(DownloadTask task, string directUrl, string title, string dir)
    {
        try
        {
            var ext = ".jpg";
            var m = Regex.Match(directUrl, @"\.(jpg|jpeg|png|webp|gif|bmp)(\?|$)", RegexOptions.IgnoreCase);
            if (m.Success) ext = "." + m.Groups[1].Value.ToLower();
            var safe = Regex.Replace(title, @"[\\/:*?""<>|]", "_");
            if (safe.Length > 80) safe = safe[..80];
            if (string.IsNullOrEmpty(safe)) safe = "image";
            var outPath = Path.Combine(dir, safe + ext);

            using var client = new HttpClient(new HttpClientHandler { AllowAutoRedirect = true });
            using var req = new HttpRequestMessage(HttpMethod.Get, directUrl);
            if (!string.IsNullOrEmpty(task.Url))
                req.Headers.Referrer = new Uri(task.Url);

            using var resp = await client.SendAsync(req, HttpCompletionOption.ResponseHeadersRead);
            resp.EnsureSuccessStatusCode();
            var total = resp.Content.Headers.ContentLength ?? 0;
            using var fs = new FileStream(outPath, FileMode.Create, FileAccess.Write, FileShare.None);
            await using var src = await resp.Content.ReadAsStreamAsync();
            var buf = new byte[81920];
            long downloaded = 0;
            int read;
            while ((read = await src.ReadAsync(buf, task.Cts.Token)) > 0)
            {
                await fs.WriteAsync(buf.AsMemory(0, read), task.Cts.Token);
                downloaded += read;
                if (total > 0) task.Progress = downloaded * 100.0 / total;
            }
            task.Filename = Path.GetFileName(outPath);
            task.Status = "done";
            task.Progress = 100;
        }
        catch (Exception ex)
        {
            task.Status = "error";
            task.Error = ex.Message;
        }
    }
}
