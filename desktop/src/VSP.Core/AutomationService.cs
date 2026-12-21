using System.Text.Json;

namespace VSP.Core;

// ---- 与 vsp.py 自动化状态一一对应的轻量模型 ---------------------------------

public sealed class AutomationSubscription
{
    public string Id { get; set; } = "";
    public string Url { get; set; } = "";
    public string Title { get; set; } = "";
    public string Kind { get; set; } = "video";
    public string SaveDir { get; set; } = "";
    public int IntervalMinutes { get; set; } = 360;
    public bool Enabled { get; set; } = true;
    public long CreatedAt { get; set; }
    public long NextRunAt { get; set; }
    public long LastRunAt { get; set; }
    public string LastStatus { get; set; } = "";
    public string LastError { get; set; } = "";
    public int LastAdded { get; set; }
    public List<string> SeenUrls { get; set; } = [];
    public List<string> IncludeKeywords { get; set; } = [];
    public List<string> ExcludeKeywords { get; set; } = [];
    public int MinDurationSec { get; set; }
    public int MaxDurationSec { get; set; }
    public bool SkipShorts { get; set; }
    public bool SkipLiveReplay { get; set; }
    public int MaxPerRun { get; set; } = 50;
    public string NameTemplate { get; set; } = "";
}

public sealed class AutomationSchedule
{
    public string Id { get; set; } = "";
    public string Url { get; set; } = "";
    public string Title { get; set; } = "";
    public string Kind { get; set; } = "video";
    public string SaveDir { get; set; } = "";
    public long RunAt { get; set; }
    public long CreatedAt { get; set; }
    public string Cron { get; set; } = "";
    public string Timezone { get; set; } = "";
    public string Status { get; set; } = "pending";
    public string TaskId { get; set; } = "";
    public string Error { get; set; } = "";
}

public sealed class AutomationJob
{
    public string JobId { get; set; } = "";
    public string Url { get; set; } = "";
    public string FormatId { get; set; } = "";
    public string Kind { get; set; } = "video";
    public string Title { get; set; } = "";
    public string SaveDir { get; set; } = "";
    public string Source { get; set; } = "";
    public string SubscriptionId { get; set; } = "";
    public string ScheduleId { get; set; } = "";
    public long CreatedAt { get; set; }
}

public sealed class AutomationPollItem
{
    public string Type { get; set; } = "";
    public string Id { get; set; } = "";
    public string Url { get; set; } = "";
    public string Title { get; set; } = "";
    public string Status { get; set; } = "";
    public string Error { get; set; } = "";
    public int Added { get; set; }
    public int Skipped { get; set; }
    public string JobId { get; set; } = "";
    public List<string> JobIds { get; set; } = [];
}

public sealed class AutomationPollResult
{
    public List<AutomationJob> Jobs { get; set; } = [];
    public List<AutomationPollItem> Results { get; set; } = [];
}

public sealed class AutomationCronResult
{
    public bool Ok { get; set; }
    public long NextRunAt { get; set; }
    public string Error { get; set; } = "";
}

public sealed class AutomationActionResult
{
    public bool Ok { get; set; }
    public string Message { get; set; } = "";
    public AutomationPollResult? Poll { get; set; }
}

public sealed class SubscriptionEdit
{
    public string Url { get; set; } = "";
    public string Title { get; set; } = "";
    public string Kind { get; set; } = "video";
    public string SaveDir { get; set; } = "";
    public int IntervalMinutes { get; set; } = 360;
    public bool Enabled { get; set; } = true;
    public bool RunNow { get; set; }
    public List<string> IncludeKeywords { get; set; } = [];
    public List<string> ExcludeKeywords { get; set; } = [];
    public int MinDurationSec { get; set; }
    public int MaxDurationSec { get; set; }
    public bool SkipShorts { get; set; }
    public bool SkipLiveReplay { get; set; }
    public int MaxPerRun { get; set; } = 50;
    public string NameTemplate { get; set; } = "";
}

public sealed class ScheduleEdit
{
    public string Url { get; set; } = "";
    public string Title { get; set; } = "";
    public string Kind { get; set; } = "video";
    public string SaveDir { get; set; } = "";
    /// <summary>单次任务：毫秒时间戳；cron 任务忽略。</summary>
    public long RunAt { get; set; }
    public string Cron { get; set; } = "";
    public string Timezone { get; set; } = "Asia/Shanghai";
}

/// <summary>
/// 桌面端订阅 / 定时下载宿主。引擎状态由 vsp.py 持久化；这里负责定时 poll、
/// 把到期的 job 放进 DownloadManager、任务结束后 ack，以及给 UI 提供 CRUD。
/// </summary>
public sealed class AutomationService : IDisposable
{
    private static readonly JsonSerializerOptions JsonOpts = new() { PropertyNameCaseInsensitive = true };
    private readonly PythonEngine _engine;
    private readonly DownloadManager _downloads;
    private readonly SettingsService _settings;
    private readonly Func<DownloadRequest, DownloadTaskInfo>? _enqueue;
    private readonly CancellationTokenSource _cts = new();
    private readonly SemaphoreSlim _pollGate = new(1, 1);
    private readonly SemaphoreSlim _refreshGate = new(1, 1);
    private readonly object _stateLock = new();
    private readonly object _jobLock = new();
    private readonly Dictionary<string, string> _jobTasks = new();
    private readonly HashSet<string> _acking = new();
    private readonly HashSet<string> _acked = new();
    private readonly HashSet<string> _attachedTasks = new();
    private readonly System.Threading.Timer _timer;
    private int _started;
    private int _disposed;
    private long _refreshSeq;
    private long _refreshApplied;
    private IReadOnlyList<AutomationSubscription> _subscriptions = [];
    private IReadOnlyList<AutomationSchedule> _schedules = [];
    private int _pendingJobs;
    private bool _refreshedOnce;

    public AutomationService(PythonEngine engine, DownloadManager downloads, SettingsService settings,
                             Func<DownloadRequest, DownloadTaskInfo>? enqueue = null)
    {
        _engine = engine;
        _downloads = downloads;
        _settings = settings;
        _enqueue = enqueue;
        _timer = new System.Threading.Timer(_ => _ = PollSafeAsync("", false), null,
                                            Timeout.Infinite, Timeout.Infinite);
    }

    /// <summary>缓存刷新、job 入队/ack 后触发；后台线程调用，订阅方自行切回 UI 线程。</summary>
    public event Action? Changed;

    public IReadOnlyList<AutomationSubscription> Subscriptions
    {
        get { lock (_stateLock) return _subscriptions; }
    }

    public IReadOnlyList<AutomationSchedule> Schedules
    {
        get { lock (_stateLock) return _schedules; }
    }

    public int SubscriptionCount
    {
        get { lock (_stateLock) return _subscriptions.Count; }
    }

    public int ScheduleCount
    {
        get { lock (_stateLock) return _schedules.Count; }
    }

    public int PendingJobCount
    {
        get { lock (_stateLock) return _pendingJobs; }
    }

    public string LastMessage { get; private set; } = "";
    public string LastError { get; private set; } = "";

    /// <summary>启动后台轮询（立即执行一次，之后每 30 秒）。</summary>
    public void Start()
    {
        if (Interlocked.Exchange(ref _started, 1) != 0) return;
        AttachExistingTasks();
        try { _timer.Change(0, 30_000); } catch { }
    }

    /// <summary>请求尽快执行一轮检查；已有检查在执行时自动跳过。</summary>
    public void RequestCheck() => _ = PollSafeAsync("", false);

    /// <summary>主动从引擎重载缓存状态（打开管理窗口 / 手动刷新时使用）。</summary>
    public async Task ReloadAsync(CancellationToken ct = default)
    {
        if (!_engine.IsReady || Volatile.Read(ref _disposed) != 0) return;
        await RefreshStateAsync(ct).ConfigureAwait(false);
        _refreshedOnce = true;
        Changed?.Invoke();
    }

    // ---- 查询 -----------------------------------------------------------------

    public async Task<IReadOnlyList<AutomationSubscription>> GetSubscriptionsAsync(
        CancellationToken ct = default)
    {
        var json = await _engine.GetSubscriptionsAsync(ct).ConfigureAwait(false);
        return DeserializeList<AutomationSubscription>(json);
    }

    public async Task<IReadOnlyList<AutomationSchedule>> GetSchedulesAsync(
        CancellationToken ct = default)
    {
        var json = await _engine.GetSchedulesAsync(ct).ConfigureAwait(false);
        return DeserializeList<AutomationSchedule>(json);
    }

    public async Task<IReadOnlyList<AutomationJob>> GetPendingJobsAsync(
        CancellationToken ct = default)
    {
        var json = await _engine.ListPendingJobsAsync(ct).ConfigureAwait(false);
        return DeserializeList<AutomationJob>(json);
    }

    // ---- 订阅 CRUD ------------------------------------------------------------

    public async Task<AutomationSubscription> UpsertSubscriptionAsync(SubscriptionEdit edit,
                                                                      CancellationToken ct = default)
    {
        var payload = JsonSerializer.Serialize(new Dictionary<string, object?>
        {
            ["url"] = (edit.Url ?? "").Trim(),
            ["title"] = (edit.Title ?? "").Trim(),
            ["kind"] = NormalizeKind(edit.Kind),
            ["saveDir"] = (edit.SaveDir ?? "").Trim(),
            ["intervalMinutes"] = Math.Clamp(edit.IntervalMinutes, 15, 10080),
            ["enabled"] = edit.Enabled,
            ["runNow"] = edit.RunNow,
            ["includeKeywords"] = (edit.IncludeKeywords ?? []).Where(k => !string.IsNullOrWhiteSpace(k)).Select(k => k.Trim()).Take(30).ToList(),
            ["excludeKeywords"] = (edit.ExcludeKeywords ?? []).Where(k => !string.IsNullOrWhiteSpace(k)).Select(k => k.Trim()).Take(30).ToList(),
            ["minDurationSec"] = Math.Max(0, edit.MinDurationSec),
            ["maxDurationSec"] = Math.Max(0, edit.MaxDurationSec),
            ["skipShorts"] = edit.SkipShorts,
            ["skipLiveReplay"] = edit.SkipLiveReplay,
            ["maxPerRun"] = Math.Clamp(edit.MaxPerRun <= 0 ? 50 : edit.MaxPerRun, 1, 200),
            ["nameTemplate"] = (edit.NameTemplate ?? "").Trim(),
        });
        var json = await _engine.UpsertSubscriptionAsync(payload, ct).ConfigureAwait(false);
        var saved = JsonSerializer.Deserialize<AutomationSubscription>(json, JsonOpts)
                    ?? throw new Exception("引擎没有返回订阅信息");
        await RefreshStateAsync(ct).ConfigureAwait(false);
        _refreshedOnce = true;
        Changed?.Invoke();
        return saved;
    }

    /// <summary>
    /// 保存订阅表单。引擎按 URL 去重更新；若编辑时改成了另一个链接，先新增/更新新链接，
    /// 成功后再删掉旧条目，失败时旧订阅不受影响。
    /// </summary>
    public async Task<AutomationSubscription> SaveSubscriptionAsync(string? editingId, string? originalUrl,
                                                                    SubscriptionEdit edit,
                                                                    CancellationToken ct = default)
    {
        var url = (edit.Url ?? "").Trim();
        if (!string.IsNullOrWhiteSpace(editingId) && !string.IsNullOrWhiteSpace(originalUrl) &&
            !string.Equals(originalUrl.Trim(), url, StringComparison.OrdinalIgnoreCase))
        {
            var saved = await UpsertSubscriptionAsync(edit, ct).ConfigureAwait(false);
            await RemoveSubscriptionAsync(editingId!, ct).ConfigureAwait(false);
            return saved;
        }
        return await UpsertSubscriptionAsync(edit, ct).ConfigureAwait(false);
    }

    public async Task<bool> RemoveSubscriptionAsync(string id, CancellationToken ct = default)
    {
        var json = await _engine.RemoveSubscriptionAsync(id, ct).ConfigureAwait(false);
        var removed = ParseRemoved(json);
        await RefreshStateAsync(ct).ConfigureAwait(false);
        _refreshedOnce = true;
        Changed?.Invoke();
        return removed;
    }

    /// <summary>忽略间隔和 nextRunAt，立即检查一次指定订阅（仍遵守 seenUrls 去重）。</summary>
    public async Task<AutomationActionResult> RunSubscriptionNowAsync(string id,
                                                                       CancellationToken ct = default)
    {
        try
        {
            var result = await PollSafeAsync(id, true, ct).ConfigureAwait(false);
            if (result is null)
                return new AutomationActionResult { Ok = false, Message = "已有检查正在执行，请稍后再试" };
            var item = result.Results.FirstOrDefault(r =>
                string.Equals(r.Type, "subscription", StringComparison.OrdinalIgnoreCase) &&
                string.Equals(r.Id, id, StringComparison.Ordinal));
            if (item is null)
                return new AutomationActionResult
                {
                    Ok = true, Message = "检查完成，没有产生新任务", Poll = result,
                };
            if (string.Equals(item.Status, "error", StringComparison.OrdinalIgnoreCase))
                return new AutomationActionResult
                {
                    Ok = false,
                    Message = "订阅检查失败：" + (string.IsNullOrWhiteSpace(item.Error) ? "未知错误" : item.Error),
                    Poll = result,
                };
            var message = item.Added > 0
                ? $"发现 {item.Added} 条新内容，已加入下载队列"
                : "没有发现新内容";
            if (item.Skipped > 0) message += $"（跳过 {item.Skipped} 条）";
            return new AutomationActionResult { Ok = true, Message = message, Poll = result };
        }
        catch (Exception ex)
        {
            return new AutomationActionResult { Ok = false, Message = ex.Message };
        }
    }

    // ---- 定时 CRUD ------------------------------------------------------------

    public async Task<AutomationSchedule> AddScheduleAsync(ScheduleEdit edit,
                                                            CancellationToken ct = default)
    {
        var payload = new Dictionary<string, object?>
        {
            ["url"] = (edit.Url ?? "").Trim(),
            ["title"] = (edit.Title ?? "").Trim(),
            ["kind"] = NormalizeKind(edit.Kind),
            ["saveDir"] = (edit.SaveDir ?? "").Trim(),
        };
        var cron = (edit.Cron ?? "").Trim();
        if (cron.Length > 0)
        {
            payload["cron"] = cron;
            payload["timezone"] = string.IsNullOrWhiteSpace(edit.Timezone)
                ? "Asia/Shanghai" : edit.Timezone.Trim();
        }
        else
        {
            if (edit.RunAt <= 0) throw new Exception("请选择执行时间");
            payload["runAt"] = edit.RunAt;
        }
        var json = await _engine.AddScheduleAsync(JsonSerializer.Serialize(payload), ct)
                                  .ConfigureAwait(false);
        var saved = JsonSerializer.Deserialize<AutomationSchedule>(json, JsonOpts)
                    ?? throw new Exception("引擎没有返回定时任务信息");
        await RefreshStateAsync(ct).ConfigureAwait(false);
        _refreshedOnce = true;
        Changed?.Invoke();
        // 过去时间 / 即将到期的任务立刻入队；远期任务这一轮只是空检查。
        RequestCheck();
        return saved;
    }

    public async Task<bool> RemoveScheduleAsync(string id, CancellationToken ct = default)
    {
        var json = await _engine.RemoveScheduleAsync(id, ct).ConfigureAwait(false);
        var removed = ParseRemoved(json);
        await RefreshStateAsync(ct).ConfigureAwait(false);
        _refreshedOnce = true;
        Changed?.Invoke();
        return removed;
    }

    // ---- cron 预览 ------------------------------------------------------------

    public async Task<AutomationCronResult> CronNextAsync(string expression, string timezone,
                                                           long afterMs = 0,
                                                           CancellationToken ct = default)
    {
        var json = await _engine.CronNextAsync(expression, timezone, afterMs, ct)
                                .ConfigureAwait(false);
        return JsonSerializer.Deserialize<AutomationCronResult>(json, JsonOpts)
               ?? new AutomationCronResult { Error = "引擎没有返回 cron 结果" };
    }

    public async Task<AutomationCronResult> CronValidateAsync(string expression,
                                                               CancellationToken ct = default)
    {
        var json = await _engine.CronValidateAsync(expression, ct).ConfigureAwait(false);
        return JsonSerializer.Deserialize<AutomationCronResult>(json, JsonOpts)
               ?? new AutomationCronResult { Error = "引擎没有返回 cron 结果" };
    }

    // ---- 立即检查 -------------------------------------------------------------

    public async Task<AutomationActionResult> CheckNowAsync(CancellationToken ct = default)
    {
        try
        {
            var result = await PollSafeAsync("", true, ct).ConfigureAwait(false);
            if (result is null)
                return new AutomationActionResult { Ok = false, Message = "已有检查正在执行，请稍后再试" };
            var parts = result.Results.Select(DescribeItem).Where(s => s.Length > 0).ToList();
            var message = parts.Count == 0 ? "没有到期的订阅或定时任务" : string.Join("；", parts.Take(4));
            if (parts.Count > 4) message += $"；另有 {parts.Count - 4} 项";
            return new AutomationActionResult { Ok = true, Message = message, Poll = result };
        }
        catch (Exception ex)
        {
            return new AutomationActionResult { Ok = false, Message = ex.Message };
        }
    }

    // ---- 轮询 / 入队 / ack -----------------------------------------------------

    private async Task<AutomationPollResult?> PollSafeAsync(string forceSubId, bool throwOnError,
                                                             CancellationToken ct = default)
    {
        if (Volatile.Read(ref _disposed) != 0 || _cts.IsCancellationRequested) return null;
        var token = ct == default ? _cts.Token : ct;
        try
        {
            return await RunPollAsync(forceSubId, throwOnError, token).ConfigureAwait(false);
        }
        catch (OperationCanceledException)
        {
            return null;
        }
        catch (Exception ex)
        {
            LastError = ex.Message;
            Changed?.Invoke();
            if (throwOnError) throw;
            return null;
        }
    }

    private async Task<AutomationPollResult?> RunPollAsync(string forceSubId, bool throwOnError,
                                                            CancellationToken ct)
    {
        if (!_engine.IsReady) return null;
        if (!await _pollGate.WaitAsync(0, ct).ConfigureAwait(false))
        {
            if (throwOnError) throw new InvalidOperationException("已有检查正在执行，请稍后再试");
            return null;
        }
        try
        {
            var activeJson = BuildActiveJson();
            var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            var json = await _engine.PollAutomationAsync(
                activeJson, _settings.DownloadDir, forceSubId, now,
                _settings.ProxyUrl, _settings.CookieFile, ct).ConfigureAwait(false);
            var result = JsonSerializer.Deserialize<AutomationPollResult>(json, JsonOpts)
                         ?? new AutomationPollResult();
            int pendingBefore;
            lock (_stateLock) pendingBefore = _pendingJobs;
            EnqueueJobs(result.Jobs);
            // 首次启动、本轮实际处理了到期项、或引擎里的待办数量有外部变化时才重读列表；
            // 其余空轮询（每 30 秒一次）只有一个短命 CLI 进程，不额外刷 3 个进程。
            if (!_refreshedOnce || result.Results.Count > 0 || result.Jobs.Count != pendingBefore)
            {
                await RefreshStateAsync(ct).ConfigureAwait(false);
                _refreshedOnce = true;
            }
            LastError = "";
            LastMessage = DescribePoll(result);
            Changed?.Invoke();
            return result;
        }
        finally
        {
            _pollGate.Release();
        }
    }

    /// <summary>把桌面队列里尚未结束的任务传给引擎，避免订阅/定时重复入队。</summary>
    private string BuildActiveJson()
    {
        var active = _downloads.SnapshotTasks()
            .Where(t => t.Status is "queued" or "running" or "paused")
            .Select(t => new { url = t.Url, formatId = t.FormatId })
            .ToArray();
        return JsonSerializer.Serialize(active);
    }

    private void EnqueueJobs(List<AutomationJob> jobs)
    {
        if (jobs.Count == 0 || Volatile.Read(ref _disposed) != 0) return;
        var snapshot = _downloads.SnapshotTasks();
        foreach (var job in jobs)
        {
            if (string.IsNullOrWhiteSpace(job.JobId) || string.IsNullOrWhiteSpace(job.Url) ||
                string.IsNullOrWhiteSpace(job.FormatId))
                continue;

            DownloadTaskInfo? existing = null;
            lock (_jobLock)
            {
                if (_acked.Contains(job.JobId)) continue;
                if (_jobTasks.TryGetValue(job.JobId, out var mappedId))
                {
                    existing = snapshot.FirstOrDefault(t => t.TaskId == mappedId);
                    if (existing is null) _jobTasks.Remove(job.JobId);
                }
            }
            existing ??= snapshot.FirstOrDefault(t =>
                string.Equals(t.AutomationJobId, job.JobId, StringComparison.Ordinal));

            if (existing is not null)
            {
                lock (_jobLock) _jobTasks[job.JobId] = existing.TaskId;
                AttachTask(existing, job.JobId);
                if (IsTerminal(existing.Status)) _ = AckJobAsync(job.JobId, existing);
                continue;
            }

            var kind = NormalizeKind(job.Kind);
            var saveDir = string.IsNullOrWhiteSpace(job.SaveDir) ? _settings.DownloadDir : job.SaveDir;
            var request = new DownloadRequest(
                job.Url, job.FormatId, "",
                string.IsNullOrWhiteSpace(job.Title) ? "订阅下载" : job.Title,
                kind, saveDir,
                Source: string.IsNullOrWhiteSpace(job.Source) ? "automation" : job.Source,
                AutomationJobId: job.JobId);
            DownloadTaskInfo task;
            try
            {
                task = _enqueue is not null ? _enqueue(request) : _downloads.Start(request);
            }
            catch
            {
                // 入队失败时不要 ack：下一轮 poll 会再次返回这个 job。
                continue;
            }
            lock (_jobLock) _jobTasks[job.JobId] = task.TaskId;
            AttachTask(task, job.JobId);
            if (IsTerminal(task.Status)) _ = AckJobAsync(job.JobId, task);
        }
    }

    private void AttachExistingTasks()
    {
        foreach (var task in _downloads.SnapshotTasks())
        {
            if (string.IsNullOrWhiteSpace(task.AutomationJobId)) continue;
            lock (_jobLock) _jobTasks[task.AutomationJobId] = task.TaskId;
            AttachTask(task, task.AutomationJobId);
            if (IsTerminal(task.Status)) _ = AckJobAsync(task.AutomationJobId, task);
        }
    }

    private void AttachTask(DownloadTaskInfo task, string jobId)
    {
        lock (_jobLock)
        {
            if (!_attachedTasks.Add(task.TaskId)) return;
        }
        task.PropertyChanged += (_, e) =>
        {
            if (e.PropertyName == nameof(DownloadTaskInfo.Status) && IsTerminal(task.Status))
                _ = AckJobAsync(jobId, task);
        };
    }

    private async Task AckJobAsync(string jobId, DownloadTaskInfo task)
    {
        if (Volatile.Read(ref _disposed) != 0) return;
        lock (_jobLock)
        {
            if (_acked.Contains(jobId) || !_acking.Add(jobId)) return;
        }
        try
        {
            var status = task.Status == "done" ? "done" : "error";
            var payload = JsonSerializer.Serialize(new Dictionary<string, object?>
            {
                ["jobId"] = jobId,
                ["taskId"] = task.TaskId,
                ["status"] = status,
                ["error"] = status == "error" ? (task.Error ?? "") : "",
            });
            await _engine.AckJobAsync(payload, _cts.Token).ConfigureAwait(false);
            lock (_jobLock)
            {
                _acked.Add(jobId);
                _jobTasks.Remove(jobId);
            }
            lock (_stateLock)
            {
                if (_pendingJobs > 0) _pendingJobs--;
            }
            try { await RefreshStateAsync(_cts.Token).ConfigureAwait(false); } catch { }
            Changed?.Invoke();
        }
        catch (OperationCanceledException)
        {
            // 退出过程中未 ack 的 job 会留在引擎状态里，下次启动由队列中的
            // AutomationJobId 或下一轮 poll 补发。
        }
        catch
        {
            // 引擎暂时不可用：保留映射，任务终态事件 / 下一轮 poll 会再试。
        }
        finally
        {
            lock (_jobLock) _acking.Remove(jobId);
        }
    }

    // ---- 状态缓存 -------------------------------------------------------------

    private async Task RefreshStateAsync(CancellationToken ct)
    {
        if (!_engine.IsReady) return;
        var seq = Interlocked.Increment(ref _refreshSeq);
        await _refreshGate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            var subsTask = _engine.GetSubscriptionsAsync(ct);
            var schedTask = _engine.GetSchedulesAsync(ct);
            var jobsTask = _engine.ListPendingJobsAsync(ct);
            await Task.WhenAll(subsTask, schedTask, jobsTask).ConfigureAwait(false);
            var subs = DeserializeList<AutomationSubscription>(subsTask.Result);
            var scheds = DeserializeList<AutomationSchedule>(schedTask.Result);
            var jobs = DeserializeList<AutomationJob>(jobsTask.Result);
            lock (_stateLock)
            {
                // 较早发起的刷新可能晚于较新的结果返回，不能把新状态盖回去。
                if (seq < _refreshApplied) return;
                _refreshApplied = seq;
                _subscriptions = subs;
                _schedules = scheds;
                _pendingJobs = jobs.Count;
            }
        }
        finally
        {
            _refreshGate.Release();
        }
    }

    private static List<T> DeserializeList<T>(string json)
    {
        try
        {
            return JsonSerializer.Deserialize<List<T>>(json, JsonOpts) ?? [];
        }
        catch
        {
            return [];
        }
    }

    private static bool ParseRemoved(string json)
    {
        try
        {
            using var doc = JsonDocument.Parse(json);
            return doc.RootElement.ValueKind == JsonValueKind.Object &&
                   doc.RootElement.TryGetProperty("removed", out var value) &&
                   value.ValueKind == JsonValueKind.True;
        }
        catch
        {
            return false;
        }
    }

    private static bool IsTerminal(string status) => status is "done" or "error";

    private static string NormalizeKind(string? kind) =>
        string.Equals(kind, "audio", StringComparison.OrdinalIgnoreCase) ? "audio" : "video";

    private static string DescribePoll(AutomationPollResult result)
    {
        if (result.Results.Count == 0)
            return result.Jobs.Count > 0 ? $"待处理任务 {result.Jobs.Count} 个" : "没有到期任务";
        var added = result.Results.Sum(r => r.Added);
        var errors = result.Results.Count(r => string.Equals(r.Status, "error",
            StringComparison.OrdinalIgnoreCase));
        var text = $"处理 {result.Results.Count} 项，新增 {added} 条";
        if (errors > 0) text += $"，失败 {errors} 项";
        if (result.Jobs.Count > 0) text += $"，待处理 {result.Jobs.Count} 个";
        return text;
    }

    private static string DescribeItem(AutomationPollItem item)
    {
        var title = string.IsNullOrWhiteSpace(item.Title) ? item.Url : item.Title;
        if (title.Length > 28) title = title[..28] + "…";
        var status = item.Status switch
        {
            "ok" => $"新增 {item.Added} 条" + (item.Skipped > 0 ? $"，跳过 {item.Skipped} 条" : ""),
            "idle" => "无更新",
            "error" => "失败" + (string.IsNullOrWhiteSpace(item.Error) ? "" : "：" + item.Error),
            "pending" => "已重新排期",
            "queued" => "已入队",
            "done" => "已完成",
            _ => item.Status,
        };
        var kind = string.Equals(item.Type, "schedule", StringComparison.OrdinalIgnoreCase)
            ? "定时" : "订阅";
        return $"{kind}「{title}」{status}";
    }

    public void Dispose()
    {
        if (Interlocked.Exchange(ref _disposed, 1) != 0) return;
        try { _cts.Cancel(); } catch { }
        try { _timer.Change(Timeout.Infinite, Timeout.Infinite); } catch { }
        try { _timer.Dispose(); } catch { }
        try { _cts.Dispose(); } catch { }
    }
}
