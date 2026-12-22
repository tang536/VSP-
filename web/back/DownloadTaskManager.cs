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
    public string NameTemplate { get; set; } = "";
    public int Priority { get; set; }
    public int SpeedLimitKbps { get; set; }
    public double? StartSec { get; set; }
    public double? EndSec { get; set; }
    public bool SplitChapters { get; set; }
    public List<ChapterReq> Chapters { get; set; } = new();
    // 下载完成后处理（归档 / 转音频 / 封面 / NFO / M3U）的结果
    public string FinalPath { get; set; } = "";
    public string AudioPath { get; set; } = "";
    public string CoverPath { get; set; } = "";
    public string NfoPath { get; set; } = "";
    public string M3uPath { get; set; } = "";
    public string PostNotes { get; set; } = "";
    public string OutputKind { get; set; } = "file";
    public List<string> OutputFiles { get; set; } = new();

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
        priority = Priority,
        speedLimitKbps = SpeedLimitKbps,
        nameTemplate = NameTemplate,
        finalPath = FinalPath,
        audioPath = AudioPath,
        coverPath = CoverPath,
        nfoPath = NfoPath,
        m3uPath = M3uPath,
        postNotes = PostNotes,
        startSec = StartSec,
        endSec = EndSec,
        splitChapters = SplitChapters,
        chapters = Chapters.Select(c => new { start = c.Start, end = c.End, title = c.Title ?? "" }).ToList(),
        outputKind = string.IsNullOrWhiteSpace(OutputKind) ? "file" : OutputKind,
        outputFiles = OutputFiles,
        outputPath = ResolveOutputPath(),
        createdAt = CreatedAt,
    };

    public string ResolveOutputPath()
    {
        if (!string.IsNullOrWhiteSpace(FinalPath)) return FinalPath;
        if (string.IsNullOrWhiteSpace(Filename)) return "";
        try { return Path.IsPathRooted(Filename) ? Filename : Path.Combine(SavePath, Filename); }
        catch { return ""; }
    }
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
        public string NameTemplate { get; set; } = "";
        public int Priority { get; set; }
        public int SpeedLimitKbps { get; set; }
        public string FinalPath { get; set; } = "";
        public string AudioPath { get; set; } = "";
        public string CoverPath { get; set; } = "";
        public string NfoPath { get; set; } = "";
        public string M3uPath { get; set; } = "";
        public string PostNotes { get; set; } = "";
        public double? StartSec { get; set; }
        public double? EndSec { get; set; }
        public bool SplitChapters { get; set; }
        public List<ChapterReq> Chapters { get; set; } = new();
        public string OutputKind { get; set; } = "file";
        public List<string> OutputFiles { get; set; } = new();
    }

    private readonly object _gate = new();
    private readonly WebStore _store;
    private readonly TrashManager? _trash;
    private readonly string _defaultSaveDir;
    private readonly string _queueFile;
    private readonly Timer _saveTimer;
    private readonly List<DownloadTask> _tasks = new();
    private readonly List<string> _pending = new();
    private int _active;
    private int _savePending;

    public DownloadTaskManager(string defaultSaveDir, WebStore store, TrashManager? trash = null)
    {
        _store = store;
        _trash = trash;
        _defaultSaveDir = defaultSaveDir;
        _queueFile = Path.Combine(store.DataDir, "web-queue.json");
        _saveTimer = new Timer(_ => SaveQueueNow(), null, Timeout.Infinite, Timeout.Infinite);
        RestoreQueue();
        Pump();
    }

    public DownloadTask Enqueue(DownloadReq req, string dir)
    {
        var clip = req.StartSec.HasValue || req.EndSec.HasValue;
        var split = req.SplitChapters ?? false;
        if (clip && split)
            throw new ArgumentException("片段裁剪和章节拆分不能同时使用，请分两次下载");
        double? startSec = null, endSec = null;
        if (clip)
        {
            startSec = req.StartSec ?? 0;
            endSec = req.EndSec;
            if (double.IsNaN(startSec.Value) || double.IsInfinity(startSec.Value) || startSec.Value < 0)
                throw new ArgumentException("开始时间不能小于 0");
            if (endSec.HasValue)
            {
                if (double.IsNaN(endSec.Value) || double.IsInfinity(endSec.Value) || endSec.Value <= 0)
                    throw new ArgumentException("结束时间必须大于 0");
                if (endSec.Value <= startSec.Value)
                    throw new ArgumentException("结束时间必须大于开始时间");
            }
            startSec = Math.Round(startSec.Value, 3);
            if (endSec.HasValue) endSec = Math.Round(endSec.Value, 3);
        }
        var kind = string.IsNullOrWhiteSpace(req.Kind) ? "video" : req.Kind!;
        var fmt = req.FormatId ?? "";
        if ((clip || split) && (string.Equals(kind, "image", StringComparison.OrdinalIgnoreCase)
            || fmt.StartsWith("img:", StringComparison.OrdinalIgnoreCase) || fmt == "thumb"))
            throw new ArgumentException("图片不支持片段裁剪或章节拆分");
        var chapters = new List<ChapterReq>();
        if (split && req.Chapters is not null)
        {
            foreach (var ch in req.Chapters.Take(100))
            {
                if (ch is null) continue;
                var chStart = double.IsFinite(ch.Start) ? Math.Max(0, Math.Round(ch.Start, 3)) : 0;
                var chEnd = double.IsFinite(ch.End) ? Math.Max(0, Math.Round(ch.End, 3)) : 0;
                var chTitle = (ch.Title ?? "").Trim();
                if (chTitle.Length > 120) chTitle = chTitle[..120];
                if (chTitle.Length == 0) chTitle = $"章节 {chapters.Count + 1}";
                chapters.Add(new ChapterReq { Start = chStart, End = chEnd > chStart ? chEnd : 0, Title = chTitle });
            }
        }
        var task = new DownloadTask
        {
            Url = (req.Url ?? "").Trim(),
            FormatId = fmt,
            DirectUrl = req.DirectUrl ?? "",
            Kind = kind,
            Title = string.IsNullOrWhiteSpace(req.Title) ? "video" : req.Title!.Trim(),
            SavePath = dir,
            MediaId = req.MediaId ?? "",
            Uploader = req.Uploader ?? "",
            Source = req.Source ?? "",
            NameTemplate = (req.NameTemplate ?? "").Trim(),
            Priority = Math.Clamp(req.Priority ?? 0, -1, 1),
            SpeedLimitKbps = Math.Clamp(req.SpeedLimitKbps ?? 0, 0, 1_000_000),
            StartSec = startSec,
            EndSec = endSec,
            SplitChapters = split,
            Chapters = chapters,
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
                // 队列顺序内按优先级取最高（同优先级保持入队/拖动顺序）。
                var bestIndex = -1;
                DownloadTask? best = null;
                for (var i = 0; i < _pending.Count; i++)
                {
                    var candidate = _tasks.FirstOrDefault(t => t.TaskId == _pending[i]);
                    if (candidate is null || candidate.Status != "queued") continue;
                    if (best is null || candidate.Priority > best.Priority)
                    {
                        best = candidate;
                        bestIndex = i;
                    }
                }
                if (best is null)
                {
                    _pending.Clear();
                    break;
                }
                _pending.RemoveAt(bestIndex);
                best.Status = "running";
                best.Speed = "";
                best.Error = "";
                _active++;
                starting.Add(best);
            }
        }
        if (starting.Count > 0) ScheduleSave();
        foreach (var task in starting)
            _ = Task.Run(() => ExecuteAsync(task));
    }

    public bool SetPriority(string taskId, int priority)
    {
        lock (_gate)
        {
            var task = _tasks.FirstOrDefault(t => t.TaskId == taskId);
            if (task is null || task.Ephemeral) return false;
            task.Priority = Math.Clamp(priority, -1, 1);
        }
        ScheduleSave();
        Pump();
        return true;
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
            if (ev.HasOutputKind && !string.IsNullOrEmpty(ev.OutputKind)) task.OutputKind = ev.OutputKind;
            if (ev.HasOutputFiles) task.OutputFiles = ev.OutputFiles.ToList();
            if (ev.HasPostNotes && !string.IsNullOrWhiteSpace(ev.PostNotes)) task.PostNotes = ev.PostNotes;
            if (ev.Total > 0) task.Total = ev.Total;
            if (ev.Downloaded > 0) task.Downloaded = ev.Downloaded;
            if (ev.Status == "done")
            {
                task.Status = "done";
                task.Progress = 100;
                task.Speed = "";
                task.Error = "";
                if (string.Equals(task.OutputKind, "directory", StringComparison.OrdinalIgnoreCase)
                    && !string.IsNullOrWhiteSpace(task.Filename) && string.IsNullOrWhiteSpace(task.FinalPath))
                {
                    try
                    {
                        task.FinalPath = Path.IsPathRooted(task.Filename)
                            ? task.Filename : Path.Combine(task.SavePath, task.Filename);
                    }
                    catch { }
                }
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
                    ev => OnEngineEvent(task, runCts, ev), _store.ProxyUrl, _store.CookieFileOrEmpty);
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
            if (!task.Ephemeral && task.Kind != "image" && _store.PostprocessEnabled)
                await RunPostprocessAsync(task, string.IsNullOrWhiteSpace(task.SavePath) ? _defaultSaveDir : task.SavePath, runCts);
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

    private async Task RunPostprocessAsync(DownloadTask task, string dir, CancellationTokenSource runCts)
    {
        lock (_gate)
        {
            if (!ReferenceEquals(task.Cts, runCts) || task.Status != "done") return;
        }
        var filename = task.Filename ?? "";
        if (string.IsNullOrWhiteSpace(filename)) return;
        if (string.Equals(task.OutputKind, "directory", StringComparison.OrdinalIgnoreCase)) return;
        string sourcePath;
        try { sourcePath = Path.IsPathRooted(filename) ? filename : Path.Combine(dir, filename); }
        catch { return; }
        if (!File.Exists(sourcePath)) return;
        try
        {
            var options = _store.BuildPostprocessOptions();
            var meta = new
            {
                title = task.Title ?? "",
                url = task.Url ?? "",
                source = task.Source ?? "",
                uploader = task.Uploader ?? "",
                date = DateTime.Now.ToString("yyyy-MM-dd"),
            };
            var payload = JsonSerializer.Serialize(new { path = sourcePath, saveDir = dir, options, meta });
            var json = await VspBridge.PostprocessAsync(payload);
            using var doc = JsonDocument.Parse(json);
            var root = doc.RootElement;
            string S(string k) => root.TryGetProperty(k, out var v) && v.ValueKind == JsonValueKind.String
                ? v.GetString() ?? "" : "";
            var notes = new List<string>();
            if (root.TryGetProperty("notes", out var na) && na.ValueKind == JsonValueKind.Array)
                foreach (var n in na.EnumerateArray())
                    if (n.ValueKind == JsonValueKind.String && !string.IsNullOrWhiteSpace(n.GetString()))
                        notes.Add(n.GetString()!);
            var err = S("error");
            if (!string.IsNullOrWhiteSpace(err)) notes.Add(err);
            var finalPath = S("finalPath");
            lock (_gate)
            {
                if (string.IsNullOrWhiteSpace(task.FinalPath)) task.FinalPath = sourcePath;
                if (!string.IsNullOrWhiteSpace(finalPath)) task.FinalPath = finalPath;
                task.AudioPath = S("audioPath");
                task.CoverPath = S("coverPath");
                task.NfoPath = S("nfoPath");
                task.M3uPath = S("m3uPath");
                task.PostNotes = Truncate(string.Join("；", notes.Distinct().Take(8)), 500);
                if (!string.IsNullOrEmpty(finalPath)
                    && !string.Equals(Path.GetFullPath(finalPath), Path.GetFullPath(sourcePath), StringComparison.OrdinalIgnoreCase))
                    task.Filename = Path.GetFileName(finalPath);
            }
            ScheduleSave();
        }
        catch (Exception ex)
        {
            lock (_gate) task.PostNotes = Truncate("后处理失败：" + ex.Message, 500);
            ScheduleSave();
        }
    }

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

    public IEnumerable<(string Path, string Title)> CompletedMedia()
    {
        lock (_gate)
        {
            return _tasks.Where(t => !t.Ephemeral && t.Status == "done")
                .Select(t =>
                {
                    var path = t.ResolveOutputPath();
                    return (path, t.Title);
                })
                .Where(x => !string.IsNullOrWhiteSpace(x.path) && File.Exists(x.path))
                .ToList();
        }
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
            task.FinalPath = "";
            task.AudioPath = "";
            task.CoverPath = "";
            task.NfoPath = "";
            task.M3uPath = "";
            task.PostNotes = "";
            task.OutputKind = "file";
            task.OutputFiles.Clear();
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
        if (!task.Ephemeral && task.SavePath != "（浏览器下载）")
        {
            try
            {
                foreach (var fp in CollectOutputPaths(task))
                {
                    if (File.Exists(fp) || Directory.Exists(fp))
                    {
                        // 删除任务时优先移入回收站，误删可恢复；未配置回收站时才直接删除。
                        if (_trash is not null && _trash.MoveToTrash(fp, task.Title)) continue;
                        if (Directory.Exists(fp)) Directory.Delete(fp, true);
                        else if (File.Exists(fp)) File.Delete(fp);
                    }
                }
            }
            catch { }
        }
        ScheduleSave();
        return true;
    }

    private static IEnumerable<string> CollectOutputPaths(DownloadTask task)
    {
        var paths = new List<string>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        void Add(string? p)
        {
            if (string.IsNullOrWhiteSpace(p)) return;
            try
            {
                var full = Path.GetFullPath(p);
                if (seen.Add(full)) paths.Add(full);
            }
            catch { }
        }
        var root = task.SavePath;
        var isDirOutput = string.Equals(task.OutputKind, "directory", StringComparison.OrdinalIgnoreCase);
        var primary = task.ResolveOutputPath();
        if (!string.IsNullOrWhiteSpace(primary))
        {
            // 拆分目录整目录处理，不再单独删目录里的文件。
            if (isDirOutput && Directory.Exists(primary))
            {
                Add(primary);
                return paths;
            }
            Add(primary);
        }
        if (!isDirOutput && task.OutputFiles is { Count: > 0 })
        {
            foreach (var rel in task.OutputFiles)
            {
                if (string.IsNullOrWhiteSpace(rel)) continue;
                try
                {
                    var full = Path.IsPathRooted(rel) ? Path.GetFullPath(rel) : Path.GetFullPath(Path.Combine(root, rel));
                    if (StorageTools.IsUnderRoot(root, full)) Add(full);
                }
                catch { }
            }
        }
        if (isDirOutput && paths.Count == 0 && task.OutputFiles is { Count: > 0 })
        {
            foreach (var rel in task.OutputFiles)
            {
                if (string.IsNullOrWhiteSpace(rel)) continue;
                try
                {
                    var full = Path.IsPathRooted(rel) ? Path.GetFullPath(rel) : Path.GetFullPath(Path.Combine(root, rel));
                    if (StorageTools.IsUnderRoot(root, full)) Add(full);
                }
                catch { }
            }
        }
        // 同一个拆分目录里的其他文件也一并清理（避免只认主路径时留下目录残片）。
        return paths;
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
                NameTemplate = t.NameTemplate, Priority = t.Priority, SpeedLimitKbps = t.SpeedLimitKbps,
                FinalPath = t.FinalPath, AudioPath = t.AudioPath, CoverPath = t.CoverPath,
                NfoPath = t.NfoPath, M3uPath = t.M3uPath, PostNotes = t.PostNotes,
                StartSec = t.StartSec, EndSec = t.EndSec, SplitChapters = t.SplitChapters,
                Chapters = t.Chapters.ToList(), OutputKind = t.OutputKind,
                OutputFiles = t.OutputFiles.ToList(),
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
                        NameTemplate = item.NameTemplate ?? "",
                        Priority = Math.Clamp(item.Priority, -1, 1),
                        SpeedLimitKbps = Math.Clamp(item.SpeedLimitKbps, 0, 1_000_000),
                        FinalPath = item.FinalPath ?? "",
                        AudioPath = item.AudioPath ?? "",
                        CoverPath = item.CoverPath ?? "",
                        NfoPath = item.NfoPath ?? "",
                        M3uPath = item.M3uPath ?? "",
                        PostNotes = item.PostNotes ?? "",
                        StartSec = item.StartSec,
                        EndSec = item.EndSec,
                        SplitChapters = item.SplitChapters,
                        Chapters = item.Chapters ?? new List<ChapterReq>(),
                        OutputKind = string.IsNullOrWhiteSpace(item.OutputKind) ? "file" : item.OutputKind,
                        OutputFiles = item.OutputFiles ?? new List<string>(),
                    };
                    _tasks.Add(task);
                    if (status == "queued") _pending.Add(task.TaskId);
                }
            }
        }
        catch { }
    }
}
