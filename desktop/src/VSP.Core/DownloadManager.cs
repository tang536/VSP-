using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Runtime.CompilerServices;
using System.Text.Json;

namespace VSP.Core;

public abstract class BindableBase : INotifyPropertyChanged
{
    public event PropertyChangedEventHandler? PropertyChanged;

    protected bool Set<T>(ref T field, T value, [CallerMemberName] string? name = null)
    {
        if (EqualityComparer<T>.Default.Equals(field, value)) return false;
        field = value;
        PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
        return true;
    }

    protected void Raise([CallerMemberName] string? name = null) =>
        PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
}

public sealed class DownloadTaskInfo : BindableBase
{
    public string TaskId { get; init; } = Guid.NewGuid().ToString("N")[..12];
    public string Url { get; init; } = "";
    public string FormatId { get; init; } = "";
    public string DirectUrl { get; init; } = "";
    public string Kind { get; init; } = "";
    public string SaveDir { get; init; } = "";
    public string Title { get; init; } = "download";
    public string MediaId { get; init; } = "";
    public string Uploader { get; init; } = "";
    public string Source { get; init; } = "";
    public DateTime StartedAt { get; } = DateTime.Now;
    /// <summary>解析引擎内部任务 ID，用于跨进程 pause / resume / cancel。</summary>
    public string EngineTaskId { get; set; } = "";

    private string _status = "running";
    public string Status
    {
        get => _status;
        set { if (Set(ref _status, value)) { Raise(nameof(StatusText)); Raise(nameof(CanCancel)); Raise(nameof(CanPause)); Raise(nameof(CanResume)); } }
    }

    private double _progress;
    public double Progress { get => _progress; set => Set(ref _progress, value); }

    private string _speed = "";
    public string Speed { get => _speed; set => Set(ref _speed, value); }

    private string _filename = "";
    public string Filename { get => _filename; set => Set(ref _filename, value); }

    private string _error = "";
    public string Error { get => _error; set => Set(ref _error, value); }

    private long _totalBytes;
    public long TotalBytes { get => _totalBytes; set { if (Set(ref _totalBytes, value)) Raise(nameof(SizeText)); } }

    private long _downloadedBytes;
    public long DownloadedBytes { get => _downloadedBytes; set { if (Set(ref _downloadedBytes, value)) Raise(nameof(SizeText)); } }

    public string StatusText => Status switch
    {
        "running" => "下载中",
        "done" => "已完成",
        "error" => "失败",
        "paused" => "已暂停",
        _ => Status,
    };

    public string SizeText => TotalBytes > 0
        ? $"{MediaUtil.FormatSize(DownloadedBytes)} / {MediaUtil.FormatSize(TotalBytes)}"
        : MediaUtil.FormatSize(DownloadedBytes);

    public bool CanCancel => Status is "running" or "paused";
    public bool CanPause => Status == "running";
    public bool CanResume => Status == "paused";
}

public sealed record DownloadRequest(
    string Url, string FormatId, string DirectUrl, string Title, string Kind, string SaveDir,
    string MediaId = "", string Uploader = "", string Source = "");

public sealed class DownloadManager
{
    private readonly PythonEngine _engine;
    private readonly SettingsService _settings;
    private readonly Func<DownloadTaskInfo, Task>? _postProcess;
    private readonly System.Collections.Concurrent.ConcurrentDictionary<string, CancellationTokenSource> _cancellations = new();
    private readonly HttpClient _client;
    private readonly object _slotLock = new();
    private readonly object _queueLock = new();
    private readonly System.Threading.Timer _saveTimer;
    private int _savePending;
    private SemaphoreSlim _slots;
    private int _slotCapacity;

    public ObservableCollection<DownloadTaskInfo> Tasks { get; } = [];

    /// <summary>下载队列落盘位置：与设置同一个 %APPDATA%\VSP解析 目录。</summary>
    private static string QueueFile => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),
        "VSP解析", "queue.json");

    public DownloadManager(PythonEngine engine, SettingsService settings,
                           Func<DownloadTaskInfo, Task>? postProcess = null)
    {
        _engine = engine;
        _settings = settings;
        _postProcess = postProcess;
        _slotCapacity = settings.MaxConcurrentDownloads;
        _slots = new SemaphoreSlim(_slotCapacity);
        var handler = new HttpClientHandler { AllowAutoRedirect = true, AutomaticDecompression = System.Net.DecompressionMethods.None };
        _client = new HttpClient(handler) { Timeout = Timeout.InfiniteTimeSpan };
        _saveTimer = new System.Threading.Timer(_ => SaveQueueNow(), null,
                                                Timeout.Infinite, Timeout.Infinite);
        RestoreQueue();
    }

    private SemaphoreSlim Slots
    {
        get
        {
            var want = _settings.MaxConcurrentDownloads;
            if (want != _slotCapacity)
            {
                lock (_slotLock)
                {
                    if (want != _slotCapacity)
                    {
                        _slots.Dispose();
                        _slots = new SemaphoreSlim(want);
                        _slotCapacity = want;
                    }
                }
            }
            return _slots;
        }
    }

    public DownloadTaskInfo Start(DownloadRequest request)
    {
        var task = new DownloadTaskInfo
        {
            Url = request.Url, FormatId = request.FormatId, DirectUrl = request.DirectUrl,
            Title = request.Title, Kind = request.Kind, SaveDir = request.SaveDir,
            MediaId = request.MediaId, Uploader = request.Uploader, Source = request.Source,
        };
        Track(task);
        lock (_queueLock) Tasks.Insert(0, task);
        ScheduleSave();
        Run(task, request);
        return task;
    }

    private void Track(DownloadTaskInfo task)
    {
        task.PropertyChanged += (_, e) =>
        {
            if (e.PropertyName is nameof(DownloadTaskInfo.Status)
                or nameof(DownloadTaskInfo.Filename)
                or nameof(DownloadTaskInfo.Error))
                ScheduleSave();
        };
    }

    private void Run(DownloadTaskInfo task, DownloadRequest request)
    {
        var cts = new CancellationTokenSource();
        _cancellations[task.TaskId] = cts;
        _ = Task.Run(async () =>
        {
            var acquired = false;
            try
            {
                await Slots.WaitAsync(cts.Token);
                acquired = true;
                var direct = !string.IsNullOrEmpty(request.DirectUrl) &&
                             (request.FormatId.StartsWith("url:", StringComparison.Ordinal) ||
                              request.Kind == "image" ||
                              request.DirectUrl.Contains(".m3u8", StringComparison.OrdinalIgnoreCase));
                if (request.Kind == "image" && direct)
                    await DownloadImageAsync(task, request.DirectUrl, cts.Token);
                else
                    await _engine.RunDownloadAsync(
                        request.Url,
                        request.FormatId.StartsWith("url:", StringComparison.Ordinal)
                            ? request.FormatId
                            : string.IsNullOrEmpty(request.DirectUrl) ? request.FormatId : "url:" + request.DirectUrl,
                        request.Title, request.SaveDir, p =>
                        {
                            task.Status = p.Status;
                            task.Progress = Math.Max(0, Math.Min(100, p.Progress));
                            task.Speed = p.Speed;
                            task.Filename = p.Filename;
                            task.TotalBytes = p.Total;
                            task.DownloadedBytes = p.Downloaded;
                            if (!string.IsNullOrEmpty(p.TaskId)) task.EngineTaskId = p.TaskId;
                            if (!string.IsNullOrEmpty(p.Error)) task.Error = p.Error;
                        }, cts.Token, _settings.SpeedLimitKbps, _settings.NameTemplate,
                           request.MediaId, request.Uploader, request.Source,
                           _settings.ProxyUrl, _settings.CookieFile);
                if (task.Status == "running") { task.Status = "done"; task.Progress = 100; task.Speed = ""; }
                if (task.Status == "done" && _postProcess is not null)
                {
                    try { await _postProcess(task); } catch { }
                }
            }
            catch (OperationCanceledException)
            {
                if (task.Status != "done") { task.Status = "error"; task.Error = "已取消"; task.Speed = ""; }
            }
            catch (Exception ex)
            {
                task.Status = "error";
                task.Error = ex.Message;
                task.Speed = "";
            }
            finally
            {
                if (acquired) Slots.Release();
                _cancellations.TryRemove(task.TaskId, out var old);
                old?.Dispose();
                ScheduleSave();
            }
        });
    }

    private async Task DownloadImageAsync(DownloadTaskInfo task, string url, CancellationToken ct)
    {
        using var req = new HttpRequestMessage(HttpMethod.Get, url);
        RefererPolicy.Apply(req, url);
        using var resp = await _client.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);
        resp.EnsureSuccessStatusCode();
        var total = resp.Content.Headers.ContentLength ?? 0;
        task.TotalBytes = total;

        var ext = MediaUtil.GuessExtension(url, ".jpg");
        var name = MediaUtil.SafeFileName(task.Title) + ext;
        Directory.CreateDirectory(task.SaveDir);
        var path = Path.Combine(task.SaveDir, name);
        // 图集里多张图共用标题时不能互相覆盖：第二张起自动加 (2)、(3)。
        if (File.Exists(path))
        {
            var stem = Path.Combine(task.SaveDir, MediaUtil.SafeFileName(task.Title));
            var index = 2;
            while (File.Exists($"{stem} ({index}){ext}")) index++;
            name = $"{Path.GetFileName(stem)} ({index}){ext}";
            path = Path.Combine(task.SaveDir, name);
        }
        await using var output = new FileStream(path, FileMode.Create, FileAccess.Write, FileShare.None, 81920, true);
        await using var source = await resp.Content.ReadAsStreamAsync(ct);
        var buffer = new byte[81920];
        long downloaded = 0;
        int read;
        while ((read = await source.ReadAsync(buffer, ct)) > 0)
        {
            await output.WriteAsync(buffer.AsMemory(0, read), ct);
            downloaded += read;
            task.DownloadedBytes = downloaded;
            task.Progress = total > 0 ? downloaded * 100.0 / total : 0;
            task.Speed = MediaUtil.FormatSize(downloaded) + " 已下载";
        }
        task.Filename = name;
    }

    private sealed class QueueEntry
    {
        public string TaskId { get; set; } = "";
        public string Url { get; set; } = "";
        public string FormatId { get; set; } = "";
        public string DirectUrl { get; set; } = "";
        public string Kind { get; set; } = "";
        public string SaveDir { get; set; } = "";
        public string Title { get; set; } = "";
        public string MediaId { get; set; } = "";
        public string Uploader { get; set; } = "";
        public string Source { get; set; } = "";
        public string Status { get; set; } = "";
        public string Filename { get; set; } = "";
        public string Error { get; set; } = "";
        public double Progress { get; set; }
        public double TotalBytes { get; set; }
        public double DownloadedBytes { get; set; }
    }

    private void ScheduleSave()
    {
        if (Interlocked.Exchange(ref _savePending, 1) == 0)
            _saveTimer.Change(800, Timeout.Infinite);
    }

    /// <summary>退出前调用，把最后一份队列状态立即写盘。</summary>
    public void FlushQueue()
    {
        try { _saveTimer.Change(Timeout.Infinite, Timeout.Infinite); } catch { }
        SaveQueueNow();
    }

    private void SaveQueueNow()
    {
        Interlocked.Exchange(ref _savePending, 0);
        List<QueueEntry> snapshot;
        lock (_queueLock)
        {
            snapshot = Tasks.Select(t => new QueueEntry
            {
                TaskId = t.TaskId, Url = t.Url, FormatId = t.FormatId, DirectUrl = t.DirectUrl,
                Kind = t.Kind, SaveDir = t.SaveDir, Title = t.Title, MediaId = t.MediaId,
                Uploader = t.Uploader, Source = t.Source, Status = t.Status,
                Filename = t.Filename, Error = t.Error, Progress = t.Progress,
                TotalBytes = t.TotalBytes, DownloadedBytes = t.DownloadedBytes,
            }).ToList();
        }
        try
        {
            var dir = Path.GetDirectoryName(QueueFile);
            if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
            var tmp = QueueFile + ".tmp";
            File.WriteAllText(tmp, JsonSerializer.Serialize(snapshot,
                new JsonSerializerOptions { WriteIndented = false }));
            File.Move(tmp, QueueFile, true);
        }
        catch { }
    }

    /// <summary>启动时恢复上一次的队列。运行中/暂停的任务改成可重试的失败态。</summary>
    private void RestoreQueue()
    {
        try
        {
            if (!File.Exists(QueueFile)) return;
            var items = JsonSerializer.Deserialize<List<QueueEntry>>(File.ReadAllText(QueueFile));
            if (items is null) return;
            foreach (var item in items)
            {
                if (string.IsNullOrWhiteSpace(item.Url) || string.IsNullOrWhiteSpace(item.FormatId))
                    continue;
                var status = item.Status;
                var error = item.Error;
                if (status is "running" or "paused")
                {
                    status = "error";
                    error = "应用已退出，下载未完成，请重试";
                }
                var task = new DownloadTaskInfo
                {
                    TaskId = string.IsNullOrWhiteSpace(item.TaskId)
                        ? Guid.NewGuid().ToString("N")[..12] : item.TaskId,
                    Url = item.Url, FormatId = item.FormatId, DirectUrl = item.DirectUrl,
                    Kind = item.Kind, SaveDir = string.IsNullOrWhiteSpace(item.SaveDir)
                        ? _settings.DownloadDir : item.SaveDir,
                    Title = item.Title, MediaId = item.MediaId,
                    Uploader = item.Uploader, Source = item.Source,
                    Status = status, Filename = item.Filename, Error = error,
                    Progress = item.Progress,
                    TotalBytes = (long)item.TotalBytes,
                    DownloadedBytes = (long)item.DownloadedBytes,
                };
                Track(task);
                Tasks.Add(task);
            }
        }
        catch { }
    }

    public void Pause(string taskId)
    {
        var task = Tasks.FirstOrDefault(t => t.TaskId == taskId);
        if (task is null || task.Status != "running") return;
        if (!string.IsNullOrEmpty(task.EngineTaskId))
            _ = _engine.ControlAsync("pause", task.EngineTaskId, task.SaveDir);
        task.Status = "paused";
        task.Speed = "";
    }

    public void Resume(string taskId)
    {
        var task = Tasks.FirstOrDefault(t => t.TaskId == taskId);
        if (task is null || task.Status != "paused") return;
        if (!string.IsNullOrEmpty(task.EngineTaskId))
            _ = _engine.ControlAsync("resume", task.EngineTaskId, task.SaveDir);
        task.Status = "running";
    }

    public void Cancel(string taskId)
    {
        var task = Tasks.FirstOrDefault(t => t.TaskId == taskId);
        if (task is { } && !string.IsNullOrEmpty(task.EngineTaskId))
            _ = _engine.ControlAsync("cancel", task.EngineTaskId, task.SaveDir);
        if (_cancellations.TryGetValue(taskId, out var cts)) cts.Cancel();
        if (task is { Status: "running" or "paused" }) { task.Status = "error"; task.Error = "已取消"; task.Speed = ""; }
    }

    public void Retry(string taskId)
    {
        var task = Tasks.FirstOrDefault(t => t.TaskId == taskId);
        if (task is null) return;
        var request = new DownloadRequest(task.Url, task.FormatId, task.DirectUrl, task.Title,
                                          task.Kind, task.SaveDir, task.MediaId,
                                          task.Uploader, task.Source);
        task.Status = "running"; task.Error = ""; task.Progress = 0; task.Speed = "";
        task.DownloadedBytes = 0; task.TotalBytes = 0; task.EngineTaskId = "";
        Run(task, request);
        ScheduleSave();
    }

    public void Remove(string taskId)
    {
        Cancel(taskId);
        DownloadTaskInfo? task;
        lock (_queueLock)
        {
            task = Tasks.FirstOrDefault(t => t.TaskId == taskId);
            if (task is not null) Tasks.Remove(task);
        }
        if (!string.IsNullOrEmpty(task?.Filename))
        {
            try
            {
                var path = Path.Combine(task.SaveDir, task.Filename);
                if (File.Exists(path)) File.Delete(path);
            }
            catch { }
        }
        ScheduleSave();
    }

    public void ClearFinished()
    {
        lock (_queueLock)
        {
            foreach (var done in Tasks.Where(t => t.Status == "done" || t.Status == "error").ToList())
                Tasks.Remove(done);
        }
        ScheduleSave();
    }
}
