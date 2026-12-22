using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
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

    public static async Task<string> ParseAsync(string url, string proxy = "", string cookieFile = "")
    {
        var psi = MakePsi();
        psi.ArgumentList.Add(ScriptPath);
        psi.ArgumentList.Add("parse");
        psi.ArgumentList.Add(url);
        psi.ArgumentList.Add("600");
        psi.ArgumentList.Add(proxy ?? "");
        psi.ArgumentList.Add(cookieFile ?? "");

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

    public static async Task<string> PlaylistAsync(string url, int limit = 200, string proxy = "", string cookieFile = "",
        int offset = 0, string cursor = "")
    {
        var psi = MakePsi();
        psi.ArgumentList.Add(ScriptPath);
        psi.ArgumentList.Add("playlist");
        psi.ArgumentList.Add(url);
        psi.ArgumentList.Add(Math.Clamp(limit, 1, 500).ToString());
        psi.ArgumentList.Add(proxy ?? ""); // 代理
        psi.ArgumentList.Add(cookieFile ?? ""); // cookie 文件
        psi.ArgumentList.Add(Math.Max(0, offset).ToString()); // 绝对偏移
        psi.ArgumentList.Add(cursor ?? ""); // 不透明续页游标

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

    public static async Task<string> DanmakuJsonAsync(string url, string proxy = "", string cookieFile = "")
    {
        var psi = MakePsi();
        psi.ArgumentList.Add(VspBridge.ScriptPath);
        psi.ArgumentList.Add("danmaku-json");
        psi.ArgumentList.Add(url ?? "");
        psi.ArgumentList.Add(proxy ?? "");
        psi.ArgumentList.Add(cookieFile ?? "");

        using var proc = new Process { StartInfo = psi };
        proc.Start();
        var outTask = proc.StandardOutput.ReadToEndAsync();
        var errTask = proc.StandardError.ReadToEndAsync();
        var exitTask = proc.WaitForExitAsync();
        var timeout = Task.Delay(120000);
        if (await Task.WhenAny(Task.WhenAll(outTask, errTask, exitTask), timeout) == timeout)
        {
            try { proc.Kill(true); } catch { }
            throw new Exception("读取实时弹幕超时（120 秒）");
        }
        var stdout = (await outTask).Trim();
        if (!stdout.StartsWith("{"))
        {
            var stderr = (await errTask).Trim();
            throw new Exception(string.IsNullOrEmpty(stderr) ? "读取实时弹幕失败" : stderr.Split('\n')[0].Trim());
        }
        return stdout;
    }

    public static async Task<string> PostprocessAsync(string payloadJson, int timeoutMs = 1800000)
    {
        var psi = MakePsi();
        psi.ArgumentList.Add(ScriptPath);
        psi.ArgumentList.Add("postprocess");
        psi.RedirectStandardInput = true;

        using var proc = new Process { StartInfo = psi };
        proc.Start();
        var outTask = proc.StandardOutput.ReadToEndAsync();
        var errTask = proc.StandardError.ReadToEndAsync();
        try
        {
            await proc.StandardInput.WriteAsync(payloadJson ?? "{}");
            proc.StandardInput.Close();
        }
        catch { }
        var exitTask = proc.WaitForExitAsync();
        var timeout = Task.Delay(Math.Max(5000, timeoutMs));
        if (await Task.WhenAny(Task.WhenAll(outTask, errTask, exitTask), timeout) == timeout)
        {
            try { proc.Kill(true); } catch { }
            throw new Exception("下载后处理超时");
        }
        var stdout = (await outTask).Trim();
        var stderr = (await errTask).Trim();
        if (!stdout.StartsWith("{"))
        {
            var msg = string.IsNullOrEmpty(stderr) ? "下载后处理失败" : stderr.Split('\n')[0].Trim();
            throw new Exception(msg);
        }
        return stdout;
    }

    public static async Task<string> SubtitlesListAsync(string url, string proxy = "", string cookieFile = "")
    {
        var psi = MakePsi();
        psi.ArgumentList.Add(ScriptPath);
        psi.ArgumentList.Add("subtitles-list");
        psi.ArgumentList.Add(url);
        psi.ArgumentList.Add(proxy ?? ""); // 代理
        psi.ArgumentList.Add(cookieFile ?? ""); // cookie 文件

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
        string quality, string uploader, string mediaId, string source,
        string proxy = "", string cookieFile = "")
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
        psi.ArgumentList.Add(proxy ?? "");
        psi.ArgumentList.Add(cookieFile ?? "");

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

    public static async Task<string> PreviewInfoAsync(
        string url, string formatId, string hintUrl, bool fallback,
        string proxy = "", string cookieFile = "", string audioFormatId = "")
    {
        var psi = MakePsi();
        psi.ArgumentList.Add(ScriptPath);
        psi.ArgumentList.Add("preview-info");
        psi.ArgumentList.Add(url ?? "");
        psi.ArgumentList.Add(formatId ?? "");
        psi.ArgumentList.Add(hintUrl ?? "");
        psi.ArgumentList.Add(fallback ? "1" : "0");
        psi.ArgumentList.Add(proxy ?? "");
        psi.ArgumentList.Add(cookieFile ?? "");
        psi.ArgumentList.Add(audioFormatId ?? "");

        using var proc = new Process { StartInfo = psi };
        proc.Start();
        var outTask = proc.StandardOutput.ReadToEndAsync();
        var errTask = proc.StandardError.ReadToEndAsync();
        var exitTask = proc.WaitForExitAsync();
        var timeout = Task.Delay(120000);
        if (await Task.WhenAny(Task.WhenAll(outTask, errTask, exitTask), timeout) == timeout)
        {
            try { proc.Kill(true); } catch { }
            throw new Exception("解析预览地址超时（120 秒）");
        }
        var stdout = (await outTask).Trim();
        var stderr = (await errTask).Trim();
        if (!stdout.StartsWith("{"))
        {
            var msg = string.IsNullOrEmpty(stderr) ? "解析预览地址失败" : stderr.Split('\n')[0].Trim();
            throw new Exception(msg);
        }
        return stdout;
    }

    public static async Task<string> DescribeRulesAsync()
    {
        var psi = MakePsi();
        psi.ArgumentList.Add(ScriptPath);
        psi.ArgumentList.Add("rules");
        using var proc = new Process { StartInfo = psi };
        proc.Start();
        var outTask = proc.StandardOutput.ReadToEndAsync();
        var errTask = proc.StandardError.ReadToEndAsync();
        var exitTask = proc.WaitForExitAsync();
        var timeout = Task.Delay(60000);
        if (await Task.WhenAny(Task.WhenAll(outTask, errTask, exitTask), timeout) == timeout)
        {
            try { proc.Kill(true); } catch { }
            throw new Exception("读取站点规则超时");
        }
        var stdout = (await outTask).Trim();
        var stderr = (await errTask).Trim();
        if (!stdout.StartsWith("{"))
        {
            var msg = string.IsNullOrEmpty(stderr) ? "读取站点规则失败" : stderr.Split('\n')[0].Trim();
            throw new Exception(msg);
        }
        return stdout;
    }

    public static async Task<string> SaveRulesAsync(string payloadJson)
    {
        var psi = MakePsi();
        psi.ArgumentList.Add(ScriptPath);
        psi.ArgumentList.Add("rules-save");
        psi.RedirectStandardInput = true;
        using var proc = new Process { StartInfo = psi };
        proc.Start();
        var outTask = proc.StandardOutput.ReadToEndAsync();
        var errTask = proc.StandardError.ReadToEndAsync();
        try
        {
            await proc.StandardInput.WriteAsync(payloadJson ?? "{}");
            proc.StandardInput.Close();
        }
        catch { }
        var exitTask = proc.WaitForExitAsync();
        var timeout = Task.Delay(60000);
        if (await Task.WhenAny(Task.WhenAll(outTask, errTask, exitTask), timeout) == timeout)
        {
            try { proc.Kill(true); } catch { }
            throw new Exception("保存站点规则超时");
        }
        var stdout = (await outTask).Trim();
        var stderr = (await errTask).Trim();
        if (proc.ExitCode != 0 || !stdout.StartsWith("{"))
        {
            var msg = string.IsNullOrEmpty(stderr) ? "保存站点规则失败" : stderr.Split('\n')[0].Trim();
            throw new Exception(msg);
        }
        return stdout;
    }

    public static async Task<string> SubtitleBodyAsync(
        string url, string title, string lang, string nameTemplate, string quality,
        string uploader, string mediaId, string source,
        string proxy = "", string cookieFile = "")
    {
        var psi = MakePsi();
        psi.ArgumentList.Add(ScriptPath);
        psi.ArgumentList.Add("subtitle-body");
        psi.ArgumentList.Add(url ?? "");
        psi.ArgumentList.Add(title ?? "");
        psi.ArgumentList.Add(lang ?? "");
        psi.ArgumentList.Add(nameTemplate ?? "");
        psi.ArgumentList.Add(quality ?? "");
        psi.ArgumentList.Add(uploader ?? "");
        psi.ArgumentList.Add(mediaId ?? "");
        psi.ArgumentList.Add(source ?? "");
        psi.ArgumentList.Add(proxy ?? "");
        psi.ArgumentList.Add(cookieFile ?? "");

        using var proc = new Process { StartInfo = psi };
        proc.Start();
        var outTask = proc.StandardOutput.ReadToEndAsync();
        var errTask = proc.StandardError.ReadToEndAsync();
        var exitTask = proc.WaitForExitAsync();
        var timeout = Task.Delay(120000);
        if (await Task.WhenAny(Task.WhenAll(outTask, errTask, exitTask), timeout) == timeout)
        {
            try { proc.Kill(true); } catch { }
            throw new Exception("读取字幕正文超时（120 秒）");
        }
        var stdout = (await outTask).Trim();
        var stderr = (await errTask).Trim();
        if (!stdout.StartsWith("{"))
        {
            var msg = string.IsNullOrEmpty(stderr) ? "读取字幕正文失败" : stderr.Split('\n')[0].Trim();
            throw new Exception(msg);
        }
        return stdout;
    }

    public static async Task<(int ExitCode, string Error)> DownloadAsync(
        DownloadTask task, string pageUrl, string formatId, string title, string dir,
        Action<EngineEvent>? onEvent = null, string proxy = "", string cookieFile = "")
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
            psi.ArgumentList.Add(Math.Clamp(task.SpeedLimitKbps, 0, 1_000_000).ToString()); // 单任务限速（KB/s）
            psi.ArgumentList.Add(task.NameTemplate ?? ""); // 命名模板
            psi.ArgumentList.Add(task.MediaId ?? "");
            psi.ArgumentList.Add(task.Uploader ?? "");
            psi.ArgumentList.Add(task.Source ?? "");
            psi.ArgumentList.Add(proxy ?? ""); // 代理
            psi.ArgumentList.Add(cookieFile ?? ""); // cookie 文件
            psi.ArgumentList.Add(task.StartSec.HasValue
                ? task.StartSec.Value.ToString("0.###", CultureInfo.InvariantCulture) : "");
            psi.ArgumentList.Add(task.EndSec.HasValue
                ? task.EndSec.Value.ToString("0.###", CultureInfo.InvariantCulture) : "");
            psi.ArgumentList.Add(task.SplitChapters ? "1" : "0");
            var chaptersJson = task.Chapters is { Count: > 0 }
                ? JsonSerializer.Serialize(task.Chapters.Select(c => new
                {
                    start = c.Start,
                    end = c.End,
                    title = c.Title ?? "",
                }))
                : "";
            psi.ArgumentList.Add(chaptersJson);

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
                    if (root.TryGetProperty("outputKind", out var ok) && ok.ValueKind == JsonValueKind.String)
                    {
                        ev.OutputKind = ok.GetString() ?? "";
                        ev.HasOutputKind = ev.OutputKind.Length > 0;
                    }
                    if (root.TryGetProperty("outputFiles", out var of) && of.ValueKind == JsonValueKind.Array)
                    {
                        ev.OutputFiles = of.EnumerateArray()
                            .Where(x => x.ValueKind == JsonValueKind.String)
                            .Select(x => x.GetString() ?? "")
                            .Where(x => x.Length > 0)
                            .ToList();
                        ev.HasOutputFiles = true;
                    }
                    if (root.TryGetProperty("postNotes", out var pn) && pn.ValueKind == JsonValueKind.String)
                    {
                        ev.PostNotes = pn.GetString() ?? "";
                        ev.HasPostNotes = true;
                    }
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

    private static async Task<string> RunJsonStdinAsync(
        string command, IEnumerable<string> args, string? stdinJson,
        int timeoutMs, string fallbackError)
    {
        var psi = MakePsi();
        psi.ArgumentList.Add(ScriptPath);
        psi.ArgumentList.Add(command);
        foreach (var arg in args) psi.ArgumentList.Add(arg ?? "");
        if (stdinJson is not null) psi.RedirectStandardInput = true;

        using var proc = new Process { StartInfo = psi };
        proc.Start();
        var outTask = proc.StandardOutput.ReadToEndAsync();
        var errTask = proc.StandardError.ReadToEndAsync();
        if (stdinJson is not null)
        {
            try
            {
                await proc.StandardInput.WriteAsync(stdinJson);
                proc.StandardInput.Close();
            }
            catch { }
        }
        var exitTask = proc.WaitForExitAsync();
        var timeout = Task.Delay(Math.Max(3000, timeoutMs));
        if (await Task.WhenAny(Task.WhenAll(outTask, errTask, exitTask), timeout) == timeout)
        {
            try { proc.Kill(true); } catch { }
            throw new Exception(fallbackError + "超时");
        }
        var stdout = (await outTask).Trim();
        var stderr = (await errTask).Trim();
        if (!stdout.StartsWith("{"))
        {
            var msg = string.IsNullOrEmpty(stderr) ? fallbackError : stderr.Split('\n')[0].Trim();
            throw new Exception(msg);
        }
        return stdout;
    }

    public static Task<string> AiConfigGetAsync()
    {
        return RunJsonStdinAsync("ai-config", Array.Empty<string>(), null, 30000, "读取 AI 配置失败");
    }

    public static Task<string> AiConfigSetAsync(string payloadJson)
    {
        return RunJsonStdinAsync("ai-config-set", Array.Empty<string>(), payloadJson ?? "{}", 30000, "保存 AI 配置失败");
    }

    public static Task<string> AiOperationAsync(string payloadJson, string proxy = "", string cookieFile = "")
    {
        return RunJsonStdinAsync("ai-op", new[] { "", proxy ?? "", cookieFile ?? "" },
            string.IsNullOrWhiteSpace(payloadJson) ? "{}" : payloadJson, 3_600_000, "AI 服务调用失败");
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
    public string OutputKind { get; set; } = "";
    public bool HasOutputKind { get; set; }
    public List<string> OutputFiles { get; set; } = new();
    public bool HasOutputFiles { get; set; }
    public string PostNotes { get; set; } = "";
    public bool HasPostNotes { get; set; }
}

// ---------------- yt-dlp 调用 ----------------
class YtDlpRunner
{
    // 不能再直接写 "python"：PATH 里的解释器不一定装了 yt_dlp。
    // PythonLocator 会探到一个真正带 yt_dlp 的解释器，vsp 引擎也共用它。
    private static string PythonExe => PythonLocator.Exe;
    private readonly WebStore _store;

    public YtDlpRunner(WebStore store) { _store = store; }

    public static List<string> DefaultBaseArgs() => new()
    {
        "-m", "yt_dlp",
        "--no-playlist", "--no-warnings", "--ignore-errors", "--no-check-certificates",
    };

    public static void ApplyNetworkOptions(ProcessStartInfo psi, WebStore store)
    {
        var proxy = store.ProxyUrl;
        if (!string.IsNullOrWhiteSpace(proxy))
        {
            psi.ArgumentList.Add("--proxy");
            psi.ArgumentList.Add(proxy);
        }
        var cookieFile = store.CookieFileOrEmpty;
        if (!string.IsNullOrEmpty(cookieFile))
        {
            psi.ArgumentList.Add("--cookies");
            psi.ArgumentList.Add(cookieFile);
        }
    }

    private void ApplyNetworkOptions(ProcessStartInfo psi) => ApplyNetworkOptions(psi, _store);

    private List<string> BaseArgs() => DefaultBaseArgs();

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
        ApplyNetworkOptions(psi);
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
        var audioTracks = new List<object>();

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
                    language = GetStr("language"),
                };

                if (vcodec != "none") videos.Add(item);
                else if (acodec != "none") audios.Add(item);
                if ((string.IsNullOrEmpty(vcodec) || vcodec == "none") && !string.IsNullOrEmpty(acodec) && acodec != "none")
                {
                    var label = GetStr("format_note");
                    if (string.IsNullOrWhiteSpace(label)) label = GetStr("language");
                    if (string.IsNullOrWhiteSpace(label)) label = fmtId;
                    audioTracks.Add(new
                    {
                        formatId = fmtId,
                        label = label.Length > 80 ? label[..80] : label,
                        ext,
                        language = GetStr("language"),
                        bitrate = (int)(GetNum("abr") ?? tbr),
                    });
                    if (audioTracks.Count >= 12) audioTracks.RemoveRange(12, audioTracks.Count - 12);
                }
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

        var chapters = new List<object>();
        if (d.TryGetProperty("chapters", out var chaptersEl) && chaptersEl.ValueKind == JsonValueKind.Array)
        {
            int idx = 0;
            foreach (var ch in chaptersEl.EnumerateArray())
            {
                if (ch.ValueKind != JsonValueKind.Object) continue;
                double start = ch.TryGetProperty("start_time", out var st) && st.ValueKind == JsonValueKind.Number ? st.GetDouble() : 0;
                double end = ch.TryGetProperty("end_time", out var en) && en.ValueKind == JsonValueKind.Number ? en.GetDouble() : start;
                if (start < 0 || (end > 0 && end <= start)) end = start;
                var title = ch.TryGetProperty("title", out var ti) && ti.ValueKind == JsonValueKind.String ? (ti.GetString() ?? "").Trim() : "";
                if (title.Length > 200) title = title[..200];
                if (string.IsNullOrWhiteSpace(title)) title = $"章节 {++idx}";
                chapters.Add(new { start = (int)Math.Round(Math.Max(0, start)), end = (int)Math.Round(Math.Max(0, end)), title });
                if (chapters.Count >= 100) break;
            }
        }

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
            chapters,
            audioTracks,
            isLive = d.TryGetProperty("is_live", out var liveEl) && liveEl.ValueKind == JsonValueKind.True,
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
            ApplyNetworkOptions(psi);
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
