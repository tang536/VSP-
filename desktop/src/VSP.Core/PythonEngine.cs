using System.Diagnostics;
using System.Globalization;
using System.Text;
using System.Text.Json;

namespace VSP.Core;

public sealed record DownloadProgress(
    string Status, double Progress, string Speed, string Error, string Filename, long Total, long Downloaded,
    string TaskId = "", string OutputKind = "", IReadOnlyList<string>? OutputFiles = null, string PostNotes = "");

/// <summary>
/// Bridges to the same vsp.py engine used by the Android and Web builds.
/// The installer ships a private CPython runtime, so users never need to install Python.
/// </summary>
public sealed class PythonEngine
{
    private readonly string _root;

    public PythonEngine(string appBaseDirectory) => _root = appBaseDirectory;

    /// <summary>引擎状态目录（解析缓存、AI 配置、队列等），与 Web 端目录布局一致。</summary>
    public string StateDirectory { get; set; } = "";

    public string ScriptPath => Path.Combine(_root, "python", "vsp_cli.py");
    public string BundledPython => Path.Combine(_root, "runtime", "python", "python.exe");

    public string PythonExe
    {
        get
        {
            if (File.Exists(BundledPython)) return BundledPython;
            var env = Environment.GetEnvironmentVariable("VSP_PYTHON");
            return string.IsNullOrWhiteSpace(env) ? "python" : env;
        }
    }

    public bool IsReady => File.Exists(ScriptPath) && (File.Exists(BundledPython) ||
        !string.IsNullOrEmpty(Environment.GetEnvironmentVariable("VSP_PYTHON")) || HasSystemPython());

    private bool? _systemPythonReady;

    /// <summary>
    /// 开发环境（dotnet run / Debug 输出）没有随包 Python 运行时，
    /// 此时允许回退到系统 python；正式安装包始终带 runtime，不会走到这里。
    /// </summary>
    private bool HasSystemPython()
    {
        if (_systemPythonReady is bool cached) return cached;
        try
        {
            using var proc = Process.Start(new ProcessStartInfo
            {
                FileName = PythonExe,
                Arguments = "--version",
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                UseShellExecute = false,
                CreateNoWindow = true,
            });
            if (proc is null) { _systemPythonReady = false; return false; }
            if (!proc.WaitForExit(3000))
            {
                try { proc.Kill(true); } catch { }
                _systemPythonReady = false;
                return false;
            }
            _systemPythonReady = proc.ExitCode == 0;
        }
        catch
        {
            _systemPythonReady = false;
        }
        return _systemPythonReady.Value;
    }

    private ProcessStartInfo CreatePsi()
    {
        var psi = new ProcessStartInfo
        {
            FileName = PythonExe,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            StandardOutputEncoding = Encoding.UTF8,
            StandardErrorEncoding = Encoding.UTF8,
            UseShellExecute = false,
            CreateNoWindow = true,
            WorkingDirectory = _root,
        };
        psi.Environment["PYTHONIOENCODING"] = "utf-8";
        psi.Environment["PYTHONUTF8"] = "1";
        if (!string.IsNullOrWhiteSpace(StateDirectory))
            psi.Environment["VSP_STATE_DIR"] = StateDirectory;
        return psi;
    }

    /// <summary>同步执行 vsp_cli 并读取 JSON（同步定义导出/合并/应用使用）。</summary>
    private string RunJsonCommandSync(string[] args, int timeoutSeconds, string? stdin = null)
    {
        var psi = CreatePsi();
        psi.ArgumentList.Add(ScriptPath);
        foreach (var arg in args) psi.ArgumentList.Add(arg);
        if (stdin is not null)
        {
            psi.RedirectStandardInput = true;
            psi.StandardInputEncoding = new UTF8Encoding(false);
        }
        using var proc = new Process { StartInfo = psi };
        proc.Start();
        var outTask = proc.StandardOutput.ReadToEndAsync();
        var errTask = proc.StandardError.ReadToEndAsync();
        if (stdin is not null)
        {
            proc.StandardInput.Write(stdin);
            proc.StandardInput.Close();
        }
        if (!proc.WaitForExit(timeoutSeconds * 1000))
        {
            try { proc.Kill(true); } catch { }
            throw new Exception("操作超时，请稍后重试");
        }
        var stdout = outTask.GetAwaiter().GetResult().Trim();
        var stderr = errTask.GetAwaiter().GetResult().Trim();
        if (proc.ExitCode != 0 || (!stdout.StartsWith("{") && !stdout.StartsWith("[")))
        {
            var msg = string.IsNullOrWhiteSpace(stderr) ? "引擎没有返回结果" : stderr.Split('\n')[0].Trim();
            throw new Exception(msg);
        }
        return stdout;
    }

    public string SyncDefsExport() => RunJsonCommandSync(["sync-defs-export"], 60);

    public string SyncDefsMerge(string localJson, string remoteJson)
    {
        var payload = JsonSerializer.Serialize(new { local = localJson, remote = remoteJson });
        return RunJsonCommandSync(["sync-defs-merge"], 60, payload);
    }

    public string SyncDefsApply(string mergedJson) =>
        RunJsonCommandSync(["sync-defs-apply-stdin"], 60, mergedJson);

    public async Task<string> ParseAsync(string url, CancellationToken ct, int ttlSeconds = 600,
                                         string proxy = "", string cookieFile = "")
    {
        var psi = CreatePsi();
        psi.ArgumentList.Add(ScriptPath);
        psi.ArgumentList.Add("parse");
        psi.ArgumentList.Add(url);
        psi.ArgumentList.Add(ttlSeconds.ToString());
        psi.ArgumentList.Add(proxy);
        psi.ArgumentList.Add(cookieFile);

        using var proc = new Process { StartInfo = psi };
        using var registration = ct.Register(() => Kill(proc));
        try
        {
            proc.Start();
            var stdout = proc.StandardOutput.ReadToEndAsync();
            var stderr = proc.StandardError.ReadToEndAsync();
            var timeout = Task.Delay(TimeSpan.FromSeconds(90), ct);
            var finished = await Task.WhenAny(Task.WhenAll(stdout, stderr, proc.WaitForExitAsync()), timeout);
            if (finished == timeout)
            {
                Kill(proc);
                throw new Exception("解析超时（90 秒），请检查网络或链接");
            }
            var text = (await stdout).Trim();
            var err = (await stderr).Trim();
            if (proc.ExitCode != 0 || !text.StartsWith('{'))
                throw new Exception(string.IsNullOrWhiteSpace(err) ? "解析引擎没有返回结果" : err.Split('\n')[0].Trim());
            return text;
        }
        catch (OperationCanceledException)
        {
            Kill(proc);
            throw;
        }
    }

    /// <summary>读取播放列表 / 合集条目，不解析每个条目的清晰度；offset/cursor 用于加载更多。</summary>
    public Task<string> PlaylistAsync(string url, CancellationToken ct, int limit = 200,
                                      string proxy = "", string cookieFile = "",
                                      int offset = 0, string cursor = "") =>
        RunJsonCommandAsync(["playlist", url, limit.ToString(), proxy, cookieFile,
                             Math.Max(0, offset).ToString(), cursor ?? ""], ct, 120);

    /// <summary>读取 B 站视频实时弹幕事件（按时间排序，不落盘）。</summary>
    public Task<string> DanmakuJsonAsync(string url, string proxy, string cookieFile, CancellationToken ct) =>
        RunJsonCommandAsync(["danmaku-json", url, proxy ?? "", cookieFile ?? ""], ct, 120);

    /// <summary>下载完成后处理：归档 / 转音频 / 封面 / NFO / M3U / 清理临时文件。</summary>
    public Task<string> PostprocessAsync(string payloadJson, CancellationToken ct = default) =>
        Task.Run(() => RunJsonCommandSync(["postprocess"], 1800, payloadJson ?? "{}"), ct);

    /// <summary>下载 B 站弹幕并转成 ASS 字幕，返回落盘路径的 JSON。</summary>
    public Task<string> DanmakuAsync(string url, string title, string dir, string nameTemplate,
                                     string quality, string uploader, string mediaId,
                                     string source, CancellationToken ct) =>
        RunJsonCommandAsync(["danmaku", url, title, dir, nameTemplate, quality,
                             uploader, mediaId, source], ct, 90);

    /// <summary>下载在线字幕（B 站官方接口 / yt-dlp 字幕列表），返回落盘路径的 JSON。</summary>
    public Task<string> SubtitlesAsync(string url, string title, string lang, string dir,
                                       string nameTemplate, string quality, string uploader,
                                       string mediaId, string source, CancellationToken ct) =>
        RunJsonCommandAsync(["subtitles", url, title, lang, dir, nameTemplate, quality,
                             uploader, mediaId, source], ct, 90);

    /// <summary>把页面 / 合集条目解析成可直接播放的地址（含可选独立音轨）。</summary>
    public Task<string> PreviewInfoAsync(string url, string formatId, string hintUrl,
                                         bool fallback, CancellationToken ct,
                                         string proxy = "", string cookieFile = "") =>
        RunJsonCommandAsync(["preview-info", url, formatId ?? "", hintUrl ?? "",
                             fallback ? "1" : "0", proxy, cookieFile], ct, 120);

    /// <summary>下载在线字幕并回传正文，供预览层即时叠加（不落盘到下载目录）。</summary>
    public Task<string> SubtitleBodyAsync(string url, string title, string lang,
                                          string nameTemplate, string quality, string uploader,
                                          string mediaId, string source, CancellationToken ct,
                                          string proxy = "", string cookieFile = "") =>
        RunJsonCommandAsync(["subtitle-body", url, title, lang, nameTemplate, quality,
                             uploader, mediaId, source, proxy, cookieFile], ct, 120);

    // ---------------- 订阅 / 定时下载自动化（与 Web 端共用 vsp_cli.py） ----------------

    private static string Base64Arg(string raw)
    {
        var bytes = Encoding.UTF8.GetBytes(raw ?? "");
        return Convert.ToBase64String(bytes);
    }

    public Task<string> GetSubscriptionsAsync(CancellationToken ct = default) =>
        RunJsonCommandAsync(["subs"], ct, 30);

    public Task<string> UpsertSubscriptionAsync(string payloadJson, CancellationToken ct = default) =>
        RunJsonCommandAsync(["sub-upsert", Base64Arg(payloadJson)], ct, 30);

    public Task<string> RemoveSubscriptionAsync(string id, CancellationToken ct = default) =>
        RunJsonCommandAsync(["sub-remove", id ?? ""], ct, 30);

    public Task<string> GetSchedulesAsync(CancellationToken ct = default) =>
        RunJsonCommandAsync(["schedules"], ct, 30);

    public Task<string> AddScheduleAsync(string payloadJson, CancellationToken ct = default) =>
        RunJsonCommandAsync(["schedule-add", Base64Arg(payloadJson)], ct, 30);

    public Task<string> RemoveScheduleAsync(string id, CancellationToken ct = default) =>
        RunJsonCommandAsync(["schedule-remove", id ?? ""], ct, 30);

    public Task<string> ListPendingJobsAsync(CancellationToken ct = default) =>
        RunJsonCommandAsync(["jobs"], ct, 30);

    public Task<string> AckJobAsync(string payloadJson, CancellationToken ct = default) =>
        RunJsonCommandAsync(["job-ack", Base64Arg(payloadJson)], ct, 30);

    /// <summary>检查到期的订阅/定时任务并返回 {"jobs":[...],"results":[...]}。</summary>
    public Task<string> PollAutomationAsync(string activeJson, string defaultDir, string forceSubId,
                                            long nowMs, string proxy, string cookieFile,
                                            CancellationToken ct = default) =>
        RunJsonCommandAsync(["poll", Base64Arg(activeJson), defaultDir ?? "", forceSubId ?? "",
                             nowMs > 0 ? nowMs.ToString() : "", proxy ?? "", cookieFile ?? ""],
                            ct, 180);

    public Task<string> CronNextAsync(string expression, string timezone, long afterMs,
                                      CancellationToken ct = default) =>
        RunJsonCommandAsync(["cron-next", expression ?? "", timezone ?? "",
                             afterMs > 0 ? afterMs.ToString() : ""], ct, 30);

    public Task<string> CronValidateAsync(string expression, CancellationToken ct = default) =>
        RunJsonCommandAsync(["cron-validate", expression ?? ""], ct, 30);

    private async Task<string> RunJsonCommandAsync(string[] args, CancellationToken ct, int timeoutSeconds,
        string? stdin = null)
    {
        var psi = CreatePsi();
        psi.ArgumentList.Add(ScriptPath);
        foreach (var arg in args) psi.ArgumentList.Add(arg);
        if (stdin is not null)
        {
            psi.RedirectStandardInput = true;
            psi.StandardInputEncoding = new UTF8Encoding(false);
        }
        using var proc = new Process { StartInfo = psi };
        using var registration = ct.Register(() => Kill(proc));
        try
        {
            proc.Start();
            var stdout = proc.StandardOutput.ReadToEndAsync();
            var stderr = proc.StandardError.ReadToEndAsync();
            if (stdin is not null)
            {
                try
                {
                    await proc.StandardInput.WriteAsync(stdin);
                    proc.StandardInput.Close();
                }
                catch { }
            }
            var timeout = Task.Delay(TimeSpan.FromSeconds(timeoutSeconds), ct);
            var finished = await Task.WhenAny(Task.WhenAll(stdout, stderr, proc.WaitForExitAsync()), timeout);
            if (finished == timeout)
            {
                Kill(proc);
                ct.ThrowIfCancellationRequested();
                throw new Exception("操作超时，请检查网络后重试");
            }
            if (ct.IsCancellationRequested) throw new OperationCanceledException(ct);
            var text = (await stdout).Trim();
            var err = (await stderr).Trim();
            if (!text.StartsWith('{') && !text.StartsWith('['))
                throw new Exception(string.IsNullOrWhiteSpace(err) ? "引擎没有返回结果" : err.Split('\n')[0].Trim());
            return text;
        }
        catch (OperationCanceledException)
        {
            Kill(proc);
            throw;
        }
    }

    // ---------------- AI 字幕 / 翻译 / 摘要与本地片段导出（与 Web 共用 vsp_cli.py） ----------------

    public Task<string> GetAiConfigAsync(CancellationToken ct = default) =>
        RunJsonCommandAsync(["ai-config"], ct, 30);

    public Task<string> SetAiConfigAsync(string payloadJson, CancellationToken ct = default) =>
        RunJsonCommandAsync(["ai-config-set"], ct, 30,
            string.IsNullOrWhiteSpace(payloadJson) ? "{}" : payloadJson);

    public Task<string> AiOperationAsync(string payloadJson, string proxy = "", string cookieFile = "",
        CancellationToken ct = default) =>
        RunJsonCommandAsync(["ai-op", "", proxy ?? "", cookieFile ?? ""], ct, 3600,
            string.IsNullOrWhiteSpace(payloadJson) ? "{}" : payloadJson);

    public Task<string> ClipLocalAsync(string payloadJson, CancellationToken ct = default) =>
        RunJsonCommandAsync(["clip-local"], ct, 3600, payloadJson ?? "{}");

    /// <summary>录制 HLS 直播：进程一直输出状态，直到用户停止或流结束。</summary>
    public async Task RunRecordAsync(string pageUrl, string title, string dir,
                                     Action<DownloadProgress> report, CancellationToken ct,
                                     string proxy = "", string cookieFile = "")
    {
        Directory.CreateDirectory(dir);
        var psi = CreatePsi();
        psi.ArgumentList.Add(ScriptPath);
        psi.ArgumentList.Add("record");
        psi.ArgumentList.Add(pageUrl);
        psi.ArgumentList.Add(title);
        psi.ArgumentList.Add(dir);
        psi.ArgumentList.Add(proxy);
        psi.ArgumentList.Add(cookieFile);

        using var proc = new Process { StartInfo = psi };
        using var registration = ct.Register(() => Kill(proc));
        try
        {
            proc.Start();
            string? line;
            while ((line = await proc.StandardOutput.ReadLineAsync()) is not null)
            {
                var s = line.Trim();
                if (!s.StartsWith('{')) continue;
                try
                {
                    using var doc = JsonDocument.Parse(s);
                    var root = doc.RootElement;
                    report(new DownloadProgress(
                        Json.Str(root, "status"), Json.Num(root, "progress"), Json.Str(root, "speed"),
                        Json.Str(root, "error"), Json.Str(root, "filename"),
                        (long)Json.Num(root, "total"), (long)Json.Num(root, "downloaded"),
                        Json.Str(root, "taskId")));
                }
                catch { }
            }
            await proc.WaitForExitAsync();
            if (proc.ExitCode != 0 && !ct.IsCancellationRequested)
                report(new DownloadProgress("error", 0, "", "录制进程异常退出", "", 0, 0));
        }
        catch (OperationCanceledException)
        {
            Kill(proc);
            throw;
        }
    }

    public async Task RunDownloadAsync(string pageUrl, string formatId, string title, string dir,
                                       Action<DownloadProgress> report, CancellationToken ct,
                                        int speedLimitKbps = 0, string nameTemplate = "",
                                        string mediaId = "", string uploader = "", string source = "",
                                        string proxy = "", string cookieFile = "",
                                        double? startSec = null, double? endSec = null,
                                        bool splitChapters = false, IReadOnlyList<ChapterInfo>? chapters = null)
    {
        Directory.CreateDirectory(dir);
        var psi = CreatePsi();
        psi.ArgumentList.Add(ScriptPath);
        psi.ArgumentList.Add("download");
        psi.ArgumentList.Add(pageUrl);
        psi.ArgumentList.Add(formatId);
        psi.ArgumentList.Add(title);
        psi.ArgumentList.Add(dir);
        psi.ArgumentList.Add(speedLimitKbps.ToString());
        psi.ArgumentList.Add(nameTemplate);
        psi.ArgumentList.Add(mediaId);
        psi.ArgumentList.Add(uploader);
        psi.ArgumentList.Add(source);
        psi.ArgumentList.Add(proxy);
        psi.ArgumentList.Add(cookieFile);
        psi.ArgumentList.Add(startSec.HasValue
            ? startSec.Value.ToString("0.###", CultureInfo.InvariantCulture) : "");
        psi.ArgumentList.Add(endSec.HasValue
            ? endSec.Value.ToString("0.###", CultureInfo.InvariantCulture) : "");
        psi.ArgumentList.Add(splitChapters ? "1" : "0");
        var chaptersJson = chapters is { Count: > 0 }
            ? JsonSerializer.Serialize(chapters.Select(c => new
            {
                start = c.Start,
                end = c.End,
                title = c.Title ?? "",
            }))
            : "";
        psi.ArgumentList.Add(chaptersJson);

        using var proc = new Process { StartInfo = psi };
        using var registration = ct.Register(() => Kill(proc));
        try
        {
            proc.Start();
            string? line;
            while ((line = await proc.StandardOutput.ReadLineAsync()) is not null)
            {
                var s = line.Trim();
                if (!s.StartsWith('{')) continue;
                try
                {
                    using var doc = JsonDocument.Parse(s);
                    var root = doc.RootElement;
                    string outputKind = "";
                    string[]? outputFiles = null;
                    string postNotes = "";
                    if (root.TryGetProperty("outputKind", out var ok) && ok.ValueKind == JsonValueKind.String)
                        outputKind = ok.GetString() ?? "";
                    if (root.TryGetProperty("outputFiles", out var of) && of.ValueKind == JsonValueKind.Array)
                        outputFiles = of.EnumerateArray()
                            .Where(x => x.ValueKind == JsonValueKind.String)
                            .Select(x => x.GetString() ?? "")
                            .Where(x => x.Length > 0)
                            .ToArray();
                    if (root.TryGetProperty("postNotes", out var pn) && pn.ValueKind == JsonValueKind.String)
                        postNotes = pn.GetString() ?? "";
                    report(new DownloadProgress(
                        Json.Str(root, "status"), Json.Num(root, "progress"), Json.Str(root, "speed"),
                        Json.Str(root, "error"), Json.Str(root, "filename"),
                        (long)Json.Num(root, "total"), (long)Json.Num(root, "downloaded"),
                        Json.Str(root, "taskId"), outputKind, outputFiles, postNotes));
                }
                catch { }
            }
            await proc.WaitForExitAsync();
            if (proc.ExitCode != 0 && !ct.IsCancellationRequested)
            {
                report(new DownloadProgress("error", 0, "", "下载进程异常退出", "", 0, 0));
            }
        }
        catch (OperationCanceledException)
        {
            Kill(proc);
            throw;
        }
    }

    /// <summary>读取当前站点规则链（内置 + 用户 vsp_rules.json）。</summary>
    public async Task<string> DescribeRulesAsync(string dir)
    {
        Directory.CreateDirectory(dir);
        var psi = CreatePsi();
        psi.ArgumentList.Add(ScriptPath);
        psi.ArgumentList.Add("rules");
        psi.ArgumentList.Add(dir);
        using var proc = new Process { StartInfo = psi };
        try
        {
            proc.Start();
            var text = await proc.StandardOutput.ReadToEndAsync();
            await proc.WaitForExitAsync();
            return text.Trim();
        }
        catch { return "[]"; }
    }

    /// <summary>通过控制文件指挥正在运行的下载进程：pause / resume / cancel / speed。</summary>
    public async Task ControlAsync(string action, string value, string dir)
    {
        Directory.CreateDirectory(dir);
        var psi = CreatePsi();
        psi.ArgumentList.Add(ScriptPath);
        psi.ArgumentList.Add(action);
        psi.ArgumentList.Add(value);
        psi.ArgumentList.Add(dir);
        using var proc = new Process { StartInfo = psi };
        try
        {
            proc.Start();
            await proc.WaitForExitAsync();
        }
        catch { /* 控制命令失败只影响一次操作，不影响主下载进程 */ }
    }

    private static void Kill(Process proc)
    {
        try { if (!proc.HasExited) proc.Kill(true); } catch { }
    }
}
