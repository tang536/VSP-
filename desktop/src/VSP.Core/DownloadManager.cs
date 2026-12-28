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
    
    public string EngineTaskId { get; set; } = "";
    
    public string AutomationJobId { get; init; } = "";
    
    public double? StartSec { get; init; }
    public double? EndSec { get; init; }
    public bool SplitChapters { get; init; }
    public List<ChapterInfo> Chapters { get; init; } = [];
    
    private string _outputKind = "file";
    public string OutputKind
    {
        get => _outputKind;
        set
        {
            if (Set(ref _outputKind, string.IsNullOrWhiteSpace(value) ? "file" : value))
            {
                Raise(nameof(IsDirectoryOutput));
                Raise(nameof(OutputLabel));
                Raise(nameof(HasOutputLabel));
            }
        }
    }
    private List<string> _outputFiles = [];
    public List<string> OutputFiles
    {
        get => _outputFiles;
        set
        {
            _outputFiles = value ?? [];
            Raise(nameof(OutputLabel));
            Raise(nameof(HasOutputLabel));
        }
    }
    private string _postNotes = "";
    public string PostNotes
    {
        get => _postNotes;
        set { if (Set(ref _postNotes, value ?? "")) { Raise(nameof(HasPostNotes)); Raise(nameof(OutputLabel)); } }
    }
    public bool IsDirectoryOutput => string.Equals(OutputKind, "directory", StringComparison.OrdinalIgnoreCase);
    public bool IsClipOrSplit => StartSec.HasValue || EndSec.HasValue || SplitChapters;
    public bool HasPostNotes => !string.IsNullOrWhiteSpace(PostNotes);
    public string OutputLabel => IsDirectoryOutput
        ? $"章节目录（{OutputFiles.Count} 个文件）"
        : OutputFiles.Count > 1 ? $"{OutputFiles.Count} 个文件" : "";
    public bool HasOutputLabel => !string.IsNullOrEmpty(OutputLabel);

    private string _status = "queued";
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
        "queued" => "等待中",
        "running" => Kind == "record" ? "录制中" : "下载中",
        "done" => Kind == "record" ? "录制完成" : "已完成",
        "error" => "失败",
        "paused" => "已暂停",
        _ => Status,
    };

    public string SizeText => TotalBytes > 0
        ? $"{MediaUtil.FormatSize(DownloadedBytes)} / {MediaUtil.FormatSize(TotalBytes)}"
        : MediaUtil.FormatSize(DownloadedBytes);

    public bool CanCancel => Status is "queued" or "running" or "paused";
    public bool CanPause => Status == "running";
    public bool CanResume => Status == "paused";
}

public sealed record DownloadRequest(
    string Url, string FormatId, string DirectUrl, string Title, string Kind, string SaveDir,
    string MediaId = "", string Uploader = "", string Source = "", string AutomationJobId = "",
    double? StartSec = null, double? EndSec = null, bool SplitChapters = false,
    IReadOnlyList<ChapterInfo>? Chapters = null);

public sealed class DownloadManager
{
    private readonly PythonEngine _engine;
    private readonly SettingsService _settings;
    private readonly Func<DownloadTaskInfo, Task>? _postProcess;
    private readonly System.Collections.Concurrent.ConcurrentDictionary<string, CancellationTokenSource> _cancellations = new();
    private readonly HttpClient _client;
    private readonly object _queueLock = new();
    private readonly System.Threading.Timer _saveTimer;
    private readonly List<QueueItem> _pending = [];
    private int _active;
    private int _savePending;

    public ObservableCollection<DownloadTaskInfo> Tasks { get; } = [];

    
    private static string QueueFile => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),
        "VSP解析", "queue.json");

    public DownloadManager(PythonEngine engine, SettingsService settings,
                           Func<DownloadTaskInfo, Task>? postProcess = null)
    {
        _engine = engine;
        _settings = settings;
        _postProcess = postProcess;
        var handler = new HttpClientHandler { AllowAutoRedirect = true, AutomaticDecompression = System.Net.DecompressionMethods.None };
        _client = new HttpClient(handler) { Timeout = Timeout.InfiniteTimeSpan };
        _saveTimer = new System.Threading.Timer(_ => SaveQueueNow(), null,
                                                Timeout.Infinite, Timeout.Infinite);
        RestoreQueue();
        
        
        Pump();
    }

    public DownloadTaskInfo Start(DownloadRequest request)
    {
        var task = new DownloadTaskInfo
        {
            Url = request.Url, FormatId = request.FormatId, DirectUrl = request.DirectUrl,
            Title = request.Title, Kind = request.Kind, SaveDir = request.SaveDir,
            MediaId = request.MediaId, Uploader = request.Uploader, Source = request.Source,
            AutomationJobId = request.AutomationJobId ?? "",
            StartSec = request.StartSec, EndSec = request.EndSec,
            SplitChapters = request.SplitChapters,
            Chapters = request.Chapters?.Select(c => new ChapterInfo { Start = c.Start, End = c.End, Title = c.Title }).ToList() ?? [],
            Status = "queued",
        };
        Track(task);
        lock (_queueLock)
        {
            Tasks.Add(task);
            _pending.Add(new QueueItem(task, request, new CancellationTokenSource()));
        }
        ScheduleSave();
        Pump();
        return task;
    }

    private sealed class QueueItem
    {
        public QueueItem(DownloadTaskInfo task, DownloadRequest request, CancellationTokenSource cts)
        {
            Task = task;
            Request = request;
            Cts = cts;
        }

        public DownloadTaskInfo Task { get; }
        public DownloadRequest Request { get; }
        public CancellationTokenSource Cts { get; }
    }

    
    private void Pump()
    {
        List<QueueItem> starting = [];
        lock (_queueLock)
        {
            var capacity = Math.Max(1, _settings.MaxConcurrentDownloads);
            while (_active < capacity && _pending.Count > 0)
            {
                var item = _pending[0];
                _pending.RemoveAt(0);
                _cancellations[item.Task.TaskId] = item.Cts;
                item.Task.Status = "running";
                item.Task.Speed = "";
                _active++;
                starting.Add(item);
            }
        }
        foreach (var item in starting)
            _ = Task.Run(() => ExecuteAsync(item));
    }

    
    public void Reschedule() => Pump();

    private void Track(DownloadTaskInfo task)
    {
        task.PropertyChanged += (_, e) =>
        {
            if (e.PropertyName is nameof(DownloadTaskInfo.Status)
                or nameof(DownloadTaskInfo.Filename)
                or nameof(DownloadTaskInfo.Error)
                or nameof(DownloadTaskInfo.OutputKind)
                or nameof(DownloadTaskInfo.OutputFiles)
                or nameof(DownloadTaskInfo.PostNotes))
                ScheduleSave();
        };
    }

    private async Task ExecuteAsync(QueueItem item)
    {
        var task = item.Task;
        var request = item.Request;
        var cts = item.Cts;
        try
        {
            var direct = !string.IsNullOrEmpty(request.DirectUrl) &&
                         (request.FormatId.StartsWith("url:", StringComparison.Ordinal) ||
                          request.Kind == "image" ||
                          request.DirectUrl.Contains(".m3u8", StringComparison.OrdinalIgnoreCase));
            if (request.Kind == "image" && direct)
                await DownloadImageAsync(task, request.DirectUrl, cts.Token);
            else if (request.Kind == "record")
                await _engine.RunRecordAsync(
                    request.Url, request.Title, request.SaveDir, p =>
                    {
                        task.Status = p.Status;
                        task.Progress = Math.Max(0, Math.Min(100, p.Progress));
                        task.Speed = p.Speed;
                        task.Filename = p.Filename;
                        task.TotalBytes = p.Total;
                        task.DownloadedBytes = p.Downloaded;
                        if (!string.IsNullOrEmpty(p.TaskId)) task.EngineTaskId = p.TaskId;
                        if (!string.IsNullOrEmpty(p.Error)) task.Error = p.Error;
                    }, cts.Token, _settings.ProxyUrl, _settings.CookieFile);
            else
                await _engine.RunDownloadAsync(
                    request.Url,
                    request.FormatId.StartsWith("url:", StringComparison.Ordinal)
                        ? request.FormatId
                        : string.IsNullOrEmpty(request.DirectUrl) ? request.FormatId : "url:" + request.DirectUrl,
                    request.Title, request.SaveDir, p =>
                    {
                        ApplyProgress(task, p);
                    }, cts.Token, _settings.SpeedLimitKbps, _settings.NameTemplate,
                       request.MediaId, request.Uploader, request.Source,
                       _settings.ProxyUrl, _settings.CookieFile,
                       request.StartSec, request.EndSec, request.SplitChapters, request.Chapters);
            if (task.Status == "running") { task.Status = "done"; task.Progress = 100; task.Speed = ""; }
            if (task.Status == "done" && _postProcess is not null && !task.IsDirectoryOutput && !task.IsClipOrSplit)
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
            
            if (_cancellations.TryGetValue(task.TaskId, out var current) && ReferenceEquals(current, cts))
                _cancellations.TryRemove(task.TaskId, out _);
            cts.Dispose();
            lock (_queueLock) _active--;
            ScheduleSave();
            Pump();
        }
    }

    private static void ApplyProgress(DownloadTaskInfo task, DownloadProgress p)
    {
        task.Status = p.Status;
        task.Progress = Math.Max(0, Math.Min(100, p.Progress));
        task.Speed = p.Speed;
        task.Filename = p.Filename;
        task.TotalBytes = p.Total;
        task.DownloadedBytes = p.Downloaded;
        if (!string.IsNullOrEmpty(p.TaskId)) task.EngineTaskId = p.TaskId;
        if (!string.IsNullOrEmpty(p.Error)) task.Error = p.Error;
        if (!string.IsNullOrWhiteSpace(p.OutputKind)) task.OutputKind = p.OutputKind;
        if (p.OutputFiles is not null) task.OutputFiles = p.OutputFiles.ToList();
        if (!string.IsNullOrEmpty(p.PostNotes)) task.PostNotes = p.PostNotes;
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
        public string AutomationJobId { get; set; } = "";
        public string Status { get; set; } = "";
        public string Filename { get; set; } = "";
        public string Error { get; set; } = "";
        public double Progress { get; set; }
        public double TotalBytes { get; set; }
        public double DownloadedBytes { get; set; }
        public double? StartSec { get; set; }
        public double? EndSec { get; set; }
        public bool SplitChapters { get; set; }
        public List<ChapterInfo> Chapters { get; set; } = [];
        public string OutputKind { get; set; } = "file";
        public List<string> OutputFiles { get; set; } = [];
        public string PostNotes { get; set; } = "";
    }

    private void ScheduleSave()
    {
        if (Interlocked.Exchange(ref _savePending, 1) == 0)
            _saveTimer.Change(800, Timeout.Infinite);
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
        lock (_queueLock)
        {
            snapshot = Tasks.Select(t => new QueueEntry
            {
                TaskId = t.TaskId, Url = t.Url, FormatId = t.FormatId, DirectUrl = t.DirectUrl,
                Kind = t.Kind, SaveDir = t.SaveDir, Title = t.Title, MediaId = t.MediaId,
                Uploader = t.Uploader, Source = t.Source, AutomationJobId = t.AutomationJobId,
                Status = t.Status, Filename = t.Filename, Error = t.Error, Progress = t.Progress,
                TotalBytes = t.TotalBytes, DownloadedBytes = t.DownloadedBytes,
                StartSec = t.StartSec, EndSec = t.EndSec, SplitChapters = t.SplitChapters,
                Chapters = t.Chapters.ToList(), OutputKind = t.OutputKind,
                OutputFiles = t.OutputFiles.ToList(), PostNotes = t.PostNotes,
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

    
    private void RestoreQueue()
    {
        try
        {
            if (!File.Exists(QueueFile)) return;
            var items = JsonSerializer.Deserialize<List<QueueEntry>>(File.ReadAllText(QueueFile));
            if (items is null) return;
            var restored = new List<QueueItem>();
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
                    AutomationJobId = item.AutomationJobId ?? "",
                    Status = status, Filename = item.Filename, Error = error,
                    Progress = item.Progress,
                    TotalBytes = (long)item.TotalBytes,
                    DownloadedBytes = (long)item.DownloadedBytes,
                    StartSec = item.StartSec, EndSec = item.EndSec,
                    SplitChapters = item.SplitChapters,
                    Chapters = item.Chapters ?? [],
                    OutputKind = string.IsNullOrWhiteSpace(item.OutputKind) ? "file" : item.OutputKind,
                    OutputFiles = item.OutputFiles ?? [],
                    PostNotes = item.PostNotes ?? "",
                };
                Track(task);
                Tasks.Add(task);
                if (status == "queued")
                {
                    var request = new DownloadRequest(task.Url, task.FormatId, task.DirectUrl,
                        task.Title, task.Kind, task.SaveDir, task.MediaId, task.Uploader, task.Source,
                        task.AutomationJobId, task.StartSec, task.EndSec, task.SplitChapters, task.Chapters);
                    restored.Add(new QueueItem(task, request, new CancellationTokenSource()));
                }
            }
            if (restored.Count > 0)
                lock (_queueLock) _pending.AddRange(restored);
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
        if (task is null) return;

        QueueItem? queued = null;
        lock (_queueLock)
        {
            var index = _pending.FindIndex(p => p.Task.TaskId == taskId);
            if (index >= 0)
            {
                queued = _pending[index];
                _pending.RemoveAt(index);
            }
        }
        if (queued is not null)
        {
            
            try { queued.Cts.Cancel(); } catch { }
            queued.Cts.Dispose();
        }
        else
        {
            if (!string.IsNullOrEmpty(task.EngineTaskId))
                _ = _engine.ControlAsync("cancel", task.EngineTaskId, task.SaveDir);
            if (task.Kind == "record")
            {
                
                
                if (task.Status is "running" or "paused")
                {
                    task.Speed = "正在保存录制…";
                    ScheduleSave();
                }
                return;
            }
            if (_cancellations.TryGetValue(taskId, out var cts)) cts.Cancel();
        }
        if (task.Status is "queued" or "running" or "paused")
        {
            task.Status = "error";
            task.Error = "已取消";
            task.Speed = "";
        }
        ScheduleSave();
    }

    public void Retry(string taskId)
    {
        var task = Tasks.FirstOrDefault(t => t.TaskId == taskId);
        if (task is null || task.Status is "queued" or "running" or "paused") return;
        var request = new DownloadRequest(task.Url, task.FormatId, task.DirectUrl, task.Title,
                                          task.Kind, task.SaveDir, task.MediaId,
                                          task.Uploader, task.Source, task.AutomationJobId,
                                          task.StartSec, task.EndSec, task.SplitChapters, task.Chapters);
        task.Status = "queued"; task.Error = ""; task.Progress = 0; task.Speed = "";
        task.DownloadedBytes = 0; task.TotalBytes = 0; task.EngineTaskId = "";
        task.OutputKind = "file"; task.OutputFiles = []; task.PostNotes = "";
        lock (_queueLock)
            _pending.Add(new QueueItem(task, request, new CancellationTokenSource()));
        ScheduleSave();
        Pump();
    }

    
    public int RetryAllFailed()
    {
        var ids = Tasks.Where(t => t.Status == "error" && t.Error != "已取消")
                       .Select(t => t.TaskId).ToList();
        foreach (var id in ids) Retry(id);
        return ids.Count;
    }

    
    public bool Move(string taskId, int delta)
    {
        lock (_queueLock)
        {
            var index = _pending.FindIndex(p => p.Task.TaskId == taskId);
            var target = index + delta;
            if (index < 0 || target < 0 || target >= _pending.Count) return false;
            var a = _pending[index].Task;
            var b = _pending[target].Task;
            (_pending[index], _pending[target]) = (_pending[target], _pending[index]);
            
            var ia = Tasks.IndexOf(a);
            var ib = Tasks.IndexOf(b);
            if (ia >= 0 && ib >= 0) Tasks.Move(ia, ib);
            ScheduleSave();
            return true;
        }
    }

    public int QueuePosition(string taskId)
    {
        lock (_queueLock)
        {
            var index = _pending.FindIndex(p => p.Task.TaskId == taskId);
            return index < 0 ? 0 : index + 1;
        }
    }

    
    public List<DownloadTaskInfo> SnapshotTasks()
    {
        lock (_queueLock) return Tasks.ToList();
    }

    public bool CanMove(string taskId, int delta)
    {
        lock (_queueLock)
        {
            var index = _pending.FindIndex(p => p.Task.TaskId == taskId);
            var target = index + delta;
            return index >= 0 && target >= 0 && target < _pending.Count;
        }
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
        if (task is not null)
        {
            foreach (var path in CollectOutputPaths(task))
            {
                try
                {
                    if (Directory.Exists(path)) Directory.Delete(path, true);
                    else if (File.Exists(path)) File.Delete(path);
                }
                catch { }
            }
        }
        ScheduleSave();
    }

    
    private static List<string> CollectOutputPaths(DownloadTaskInfo task)
    {
        var paths = new List<string>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var root = Path.GetFullPath(task.SaveDir);
        void Add(string? rel, bool allowDir)
        {
            if (string.IsNullOrWhiteSpace(rel)) return;
            try
            {
                var full = Path.IsPathRooted(rel) ? Path.GetFullPath(rel) : Path.GetFullPath(Path.Combine(root, rel));
                if (!full.StartsWith(root.TrimEnd(Path.DirectorySeparatorChar) + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase)) return;
                if (!allowDir && Directory.Exists(full) && !File.Exists(full)) return;
                if (seen.Add(full)) paths.Add(full);
            }
            catch { }
        }
        if (task.IsDirectoryOutput)
        {
            Add(task.Filename, true);
            if (paths.Count > 0) return paths;
            foreach (var rel in task.OutputFiles) Add(rel, true);
            return paths;
        }
        Add(task.Filename, false);
        foreach (var rel in task.OutputFiles) Add(rel, false);
        return paths;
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

    public int PauseAll()
    {
        var ids = Tasks.Where(t => t.Status == "running").Select(t => t.TaskId).ToList();
        foreach (var id in ids) Pause(id);
        return ids.Count;
    }

    public int ResumeAll()
    {
        var ids = Tasks.Where(t => t.Status == "paused").Select(t => t.TaskId).ToList();
        foreach (var id in ids) Resume(id);
        return ids.Count;
    }

    public int ClearDone()
    {
        var done = Tasks.Where(t => t.Status == "done").ToList();
        lock (_queueLock)
        {
            foreach (var t in done) Tasks.Remove(t);
        }
        if (done.Count > 0) ScheduleSave();
        return done.Count;
    }

    public int ClearFailed()
    {
        var failed = Tasks.Where(t => t.Status == "error").ToList();
        lock (_queueLock)
        {
            foreach (var t in failed) Tasks.Remove(t);
        }
        if (failed.Count > 0) ScheduleSave();
        return failed.Count;
    }
}
