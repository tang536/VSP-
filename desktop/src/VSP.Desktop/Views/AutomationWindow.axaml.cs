using System.Globalization;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Interactivity;
using Avalonia.Media;
using Avalonia.Platform.Storage;
using Avalonia.Threading;
using VSP.Core;

namespace VSP.Desktop.Views;

/// <summary>订阅列表一行（不可变快照，列表刷新时整体重建）。</summary>
public sealed class SubscriptionRow
{
    public string Id { get; init; } = "";
    public string Url { get; init; } = "";
    public string StoredTitle { get; init; } = "";
    public string Title { get; init; } = "";
    public string Kind { get; init; } = "video";
    public string KindText { get; init; } = "";
    public string SaveDir { get; init; } = "";
    public int IntervalMinutes { get; init; } = 360;
    public long NextRunAt { get; init; }
    public bool Enabled { get; init; }
    public string EnabledText { get; init; } = "";
    public string ToggleLabel { get; init; } = "";
    public string ScheduleText { get; init; } = "";
    public string LastText { get; init; } = "";
    public string ErrorText { get; init; } = "";
    public bool HasError => !string.IsNullOrWhiteSpace(ErrorText);
    public string IncludeKeywordsText { get; init; } = "";
    public string ExcludeKeywordsText { get; init; } = "";
    public int MinDurationSec { get; init; }
    public int MaxDurationSec { get; init; }
    public bool SkipShorts { get; init; }
    public bool SkipLiveReplay { get; init; }
    public int MaxPerRun { get; init; } = 50;
    public string NameTemplate { get; init; } = "";
    public string FilterText { get; init; } = "";
    public bool HasFilter => !string.IsNullOrWhiteSpace(FilterText);
}

/// <summary>定时任务列表一行。</summary>
public sealed class ScheduleRow
{
    public string Id { get; init; } = "";
    public string Url { get; init; } = "";
    public string Title { get; init; } = "";
    public string KindText { get; init; } = "";
    public string StatusText { get; init; } = "";
    public string TimeText { get; init; } = "";
    public string DetailText { get; init; } = "";
    public bool HasDetail => !string.IsNullOrWhiteSpace(DetailText);
    public string ErrorText { get; init; } = "";
    public bool HasError => !string.IsNullOrWhiteSpace(ErrorText);
}

public partial class AutomationWindow : Window
{
    private static readonly string[] OnceFormats =
    [
        "yyyy-MM-dd HH:mm", "yyyy-MM-dd HH:mm:ss", "yyyy/M/d H:mm",
        "yyyy/M/d HH:mm", "yyyy-MM-ddTHH:mm",
    ];

    private readonly AutomationService _automation;
    private readonly string _defaultDir;
    private string _subKind = "video";
    private string _schedKind = "video";
    private bool _schedCronMode;
    private string? _editingSubId;
    private string? _editingSubUrl;
    private bool _busy;
    private bool _closed;
    private string _renderedSig = "";

    public bool HadChanges { get; private set; }

    // XAML 运行时加载器要求公共无参构造；实际使用走带 AutomationService 的构造函数。
    public AutomationWindow()
    {
        _automation = null!;
        _defaultDir = "";
        InitializeComponent();
        ShowTab(true);
        SetSubKind("video");
        SetSchedKind("video");
        SetSchedCronMode(false);
        ResetSubForm();
    }

    public AutomationWindow(AutomationService automation, string defaultDir)
    {
        _automation = automation;
        _defaultDir = defaultDir ?? "";
        InitializeComponent();
        ShowTab(true);
        SetSubKind("video");
        SetSchedKind("video");
        SetSchedCronMode(false);
        ResetSubForm();
        if (!string.IsNullOrWhiteSpace(_defaultDir))
        {
            try
            {
                SubSaveDirBox.PlaceholderText = $"保存目录（留空使用 {_defaultDir}）";
                SchedSaveDirBox.PlaceholderText = $"保存目录（留空使用 {_defaultDir}）";
            }
            catch { }
        }
        UpdatePendingText();
        _automation.Changed += OnAutomationChanged;
        Opened += async (_, _) => await ReloadFromEngineAsync();
        Closed += (_, _) =>
        {
            _closed = true;
            _automation.Changed -= OnAutomationChanged;
        };
    }

    private async Task ReloadFromEngineAsync()
    {
        if (_automation is null) return;
        await RunBusyAsync(async () =>
        {
            await _automation.ReloadAsync();
            RenderAll();
            UpdatePendingText();
        });
    }

    private void OnAutomationChanged()
    {
        Dispatcher.UIThread.Post(() =>
        {
            if (_closed || _automation is null) return;
            UpdatePendingText();
            if (_busy) return;
            if (BuildStateSignature() != _renderedSig) RenderAll();
        });
    }

    private void UpdatePendingText()
    {
        if (_automation is null) return;
        var pending = _automation.PendingJobCount;
        PendingJobsText.Text = pending > 0 ? $"待入队任务 {pending} 个" : "";
    }

    private string BuildStateSignature()
    {
        if (_automation is null) return "";
        var subs = string.Join("|", _automation.Subscriptions.Select(s =>
            $"{s.Id},{s.Enabled},{s.NextRunAt},{s.LastRunAt},{s.LastStatus},{s.LastAdded},{s.LastError}"));
        var schedules = string.Join("|", _automation.Schedules.Select(s =>
            $"{s.Id},{s.Status},{s.RunAt},{s.TaskId},{s.Error}"));
        return subs + "||" + schedules;
    }

    // ---- 渲染 -----------------------------------------------------------------

    private void RenderAll()
    {
        if (_closed || _automation is null) return;
        RenderSubscriptions();
        RenderSchedules();
        UpdatePendingText();
        _renderedSig = BuildStateSignature();
    }

    private void RenderSubscriptions()
    {
        if (_automation is null) return;
        var subs = _automation.Subscriptions;
        if (_editingSubId is not null && subs.All(s => s.Id != _editingSubId))
            ResetSubForm();
        SubList.ItemsSource = subs.Select(ToRow).ToList();
        SubEmptyText.IsVisible = subs.Count == 0;
    }

    private void RenderSchedules()
    {
        if (_automation is null) return;
        var schedules = _automation.Schedules;
        SchedList.ItemsSource = schedules.Select(ToRow).ToList();
        SchedEmptyText.IsVisible = schedules.Count == 0;
    }

    private static SubscriptionRow ToRow(AutomationSubscription s)
    {
        var kind = NormalizeKind(s.Kind);
        var interval = FormatInterval(s.IntervalMinutes);
        var schedule = s.Enabled
            ? $"每 {interval} · 下次 {FormatLocal(s.NextRunAt)}"
            : $"每 {interval} · 已停用";
        if (!string.IsNullOrWhiteSpace(s.SaveDir)) schedule += $" · 保存到 {s.SaveDir}";
        string last;
        if (s.LastRunAt <= 0) last = "尚未运行";
        else
        {
            var status = s.LastStatus switch
            {
                "ok" => "成功",
                "idle" => "无更新",
                "error" => "失败",
                "" => "已运行",
                _ => s.LastStatus,
            };
            last = $"上次 {FormatLocal(s.LastRunAt)} · {status} · 新增 {s.LastAdded} 条 · 已记录 {s.SeenUrls?.Count ?? 0} 条";
        }
        var (filterText, includeText, excludeText) = BuildFilterSummary(s);
        return new SubscriptionRow
        {
            Id = s.Id,
            Url = s.Url,
            StoredTitle = s.Title ?? "",
            Title = string.IsNullOrWhiteSpace(s.Title) ? "未设置标题" : s.Title,
            Kind = kind,
            KindText = kind == "audio" ? "音频" : "视频",
            SaveDir = s.SaveDir ?? "",
            IntervalMinutes = s.IntervalMinutes,
            NextRunAt = s.NextRunAt,
            Enabled = s.Enabled,
            EnabledText = s.Enabled ? "已启用" : "已停用",
            ToggleLabel = s.Enabled ? "停用" : "启用",
            ScheduleText = schedule,
            LastText = last,
            ErrorText = s.LastError ?? "",
            IncludeKeywordsText = includeText,
            ExcludeKeywordsText = excludeText,
            MinDurationSec = s.MinDurationSec,
            MaxDurationSec = s.MaxDurationSec,
            SkipShorts = s.SkipShorts,
            SkipLiveReplay = s.SkipLiveReplay,
            MaxPerRun = s.MaxPerRun <= 0 ? 50 : s.MaxPerRun,
            NameTemplate = s.NameTemplate ?? "",
            FilterText = filterText,
        };
    }

    private static (string Summary, string Include, string Exclude) BuildFilterSummary(AutomationSubscription s)
    {
        var include = s.IncludeKeywords ?? [];
        var exclude = s.ExcludeKeywords ?? [];
        var parts = new List<string>();
        if (include.Count > 0) parts.Add("包含：" + string.Join(" / ", include));
        if (exclude.Count > 0) parts.Add("排除：" + string.Join(" / ", exclude));
        if (s.MinDurationSec > 0 || s.MaxDurationSec > 0)
            parts.Add($"时长 {(s.MinDurationSec > 0 ? s.MinDurationSec + "s" : "不限")}–{(s.MaxDurationSec > 0 ? s.MaxDurationSec + "s" : "不限")}");
        if (s.SkipShorts) parts.Add("跳过短视频");
        if (s.SkipLiveReplay) parts.Add("跳过直播回放");
        if (s.MaxPerRun > 0 && s.MaxPerRun != 50) parts.Add($"每次最多 {s.MaxPerRun} 条");
        if (!string.IsNullOrWhiteSpace(s.NameTemplate)) parts.Add("模板：" + s.NameTemplate.Trim());
        return (parts.Count == 0 ? "" : "过滤：" + string.Join(" · ", parts),
                string.Join(", ", include), string.Join(", ", exclude));
    }

    private static List<string> SplitKeywords(string? text) =>
        (text ?? "").Split([',', '，', ';', '；', ' ', '\t', '\r', '\n'],
                           StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
                    .Where(k => k.Length > 0).Distinct(StringComparer.OrdinalIgnoreCase).Take(30).ToList();

    private static ScheduleRow ToRow(AutomationSchedule s)
    {
        var kind = NormalizeKind(s.Kind);
        var status = (s.Status ?? "").ToLowerInvariant();
        var statusText = status switch
        {
            "pending" => "待执行",
            "queued" => "已入队",
            "done" => "已完成",
            "error" => "失败",
            "" => "待执行",
            _ => status,
        };
        var cron = (s.Cron ?? "").Trim();
        var tz = string.IsNullOrWhiteSpace(s.Timezone) ? "Asia/Shanghai" : s.Timezone.Trim();
        string time;
        if (cron.Length > 0)
        {
            time = status switch
            {
                "pending" => $"cron {cron}（{tz}）· 下次 {FormatLocal(s.RunAt)}",
                "queued" => $"cron {cron}（{tz}）· 已入队 {FormatLocal(s.RunAt)}",
                "error" => $"cron {cron}（{tz}）· 上次执行 {FormatLocal(s.RunAt)}",
                _ => $"cron {cron}（{tz}）· {FormatLocal(s.RunAt)}",
            };
        }
        else
        {
            time = status switch
            {
                "queued" => $"单次 · {FormatLocal(s.RunAt)} · 已入队",
                "done" => $"单次 · {FormatLocal(s.RunAt)} · 已完成",
                "error" => $"单次 · {FormatLocal(s.RunAt)} · 执行失败",
                _ => $"单次 · {FormatLocal(s.RunAt)}" +
                       (s.RunAt > 0 && s.RunAt <= DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() ? "（即将执行）" : ""),
            };
        }
        if (!string.IsNullOrWhiteSpace(s.SaveDir)) time += $" · 保存到 {s.SaveDir}";

        var details = new List<string>();
        if (!string.IsNullOrWhiteSpace(s.TaskId)) details.Add($"下载任务：{s.TaskId}");
        var errorText = status == "error" ? (s.Error ?? "") : "";
        if (status != "error" && !string.IsNullOrWhiteSpace(s.Error)) details.Add($"备注：{s.Error}");

        return new ScheduleRow
        {
            Id = s.Id,
            Url = s.Url,
            Title = string.IsNullOrWhiteSpace(s.Title) ? "定时下载" : s.Title,
            KindText = kind == "audio" ? "音频" : "视频",
            StatusText = statusText,
            TimeText = time,
            DetailText = string.Join(" · ", details),
            ErrorText = errorText,
        };
    }

    private static string NormalizeKind(string? kind) =>
        string.Equals(kind, "audio", StringComparison.OrdinalIgnoreCase) ? "audio" : "video";

    private static string FormatInterval(int minutes)
    {
        if (minutes <= 0) minutes = 360;
        if (minutes % 1440 == 0) return $"{minutes / 1440} 天";
        if (minutes % 60 == 0) return $"{minutes / 60} 小时";
        if (minutes > 60) return $"{minutes / 60} 小时 {minutes % 60} 分钟";
        return $"{minutes} 分钟";
    }

    private static string FormatLocal(long unixMs)
    {
        if (unixMs <= 0) return "—";
        try
        {
            return DateTimeOffset.FromUnixTimeMilliseconds(unixMs).ToLocalTime()
                               .ToString("yyyy-MM-dd HH:mm", CultureInfo.InvariantCulture);
        }
        catch
        {
            return "—";
        }
    }

    // ---- 页签 / 选择按钮 --------------------------------------------------------

    private void ShowTab(bool subscriptions)
    {
        SubsPanel.IsVisible = subscriptions;
        SchedulesPanel.IsVisible = !subscriptions;
        ToggleClass(TabSubs, "active", subscriptions);
        ToggleClass(TabSchedules, "active", !subscriptions);
    }

    private void TabSubs_Click(object? sender, RoutedEventArgs e) => ShowTab(true);
    private void TabSchedules_Click(object? sender, RoutedEventArgs e) => ShowTab(false);

    private void SetSubKind(string kind)
    {
        _subKind = NormalizeKind(kind);
        ToggleClass(SubKindVideo, "active", _subKind == "video");
        ToggleClass(SubKindAudio, "active", _subKind == "audio");
    }

    private void SubKindVideo_Click(object? sender, RoutedEventArgs e) => SetSubKind("video");
    private void SubKindAudio_Click(object? sender, RoutedEventArgs e) => SetSubKind("audio");

    private void SetSchedKind(string kind)
    {
        _schedKind = NormalizeKind(kind);
        ToggleClass(SchedKindVideo, "active", _schedKind == "video");
        ToggleClass(SchedKindAudio, "active", _schedKind == "audio");
    }

    private void SchedKindVideo_Click(object? sender, RoutedEventArgs e) => SetSchedKind("video");
    private void SchedKindAudio_Click(object? sender, RoutedEventArgs e) => SetSchedKind("audio");

    private void SetSchedCronMode(bool cron)
    {
        _schedCronMode = cron;
        ToggleClass(SchedModeOnce, "active", !cron);
        ToggleClass(SchedModeCron, "active", cron);
        SchedOncePanel.IsVisible = !cron;
        SchedCronPanel.IsVisible = cron;
        SchedPreviewText.Text = "";
        HideError(SchedErrorText);
    }

    private void SchedModeOnce_Click(object? sender, RoutedEventArgs e) => SetSchedCronMode(false);
    private void SchedModeCron_Click(object? sender, RoutedEventArgs e) => SetSchedCronMode(true);

    private static void ToggleClass(Control control, string name, bool on)
    {
        if (on)
        {
            if (!control.Classes.Contains(name)) control.Classes.Add(name);
        }
        else control.Classes.Remove(name);
    }

    // ---- 订阅操作 ---------------------------------------------------------------

    private void ResetSubForm()
    {
        _editingSubId = null;
        _editingSubUrl = null;
        SubFormTitle.Text = "新增订阅";
        SubUrlBox.Text = "";
        SubTitleBox.Text = "";
        SubSaveDirBox.Text = "";
        SetSubKind("video");
        SubIntervalBox.Value = 360;
        SubEnabledBox.IsChecked = true;
        SubRunNowBox.IsChecked = true;
        SubIncludeBox.Text = "";
        SubExcludeBox.Text = "";
        SubMinDurBox.Value = 0;
        SubMaxDurBox.Value = 0;
        SubMaxPerRunBox.Value = 50;
        SubSkipShortsBox.IsChecked = false;
        SubSkipLiveBox.IsChecked = false;
        SubNameTemplateBox.Text = "";
        SubCancelEditButton.IsVisible = false;
        SubSaveButton.Content = "保存订阅";
        HideError(SubErrorText);
    }

    private async void BrowseSubDir_Click(object? sender, RoutedEventArgs e)
    {
        var path = await PickFolderAsync("选择订阅保存目录");
        if (!string.IsNullOrEmpty(path)) SubSaveDirBox.Text = path;
    }

    private void SubCancelEdit_Click(object? sender, RoutedEventArgs e)
    {
        if (_busy) return;
        ResetSubForm();
    }

    private async void SubSave_Click(object? sender, RoutedEventArgs e)
    {
        if (_busy || _automation is null) return;
        HideError(SubErrorText);
        var url = SubUrlBox.Text?.Trim() ?? "";
        if (!IsHttpUrl(url))
        {
            ShowError(SubErrorText, "请输入有效的 http(s) 链接");
            return;
        }
        var interval = (int)Math.Clamp(SubIntervalBox.Value ?? 360, 15, 10080);
        var edit = new SubscriptionEdit
        {
            Url = url,
            Title = SubTitleBox.Text?.Trim() ?? "",
            Kind = _subKind,
            SaveDir = SubSaveDirBox.Text?.Trim() ?? "",
            IntervalMinutes = interval,
            Enabled = SubEnabledBox.IsChecked == true,
            RunNow = SubRunNowBox.IsChecked == true,
            IncludeKeywords = SplitKeywords(SubIncludeBox.Text),
            ExcludeKeywords = SplitKeywords(SubExcludeBox.Text),
            MinDurationSec = (int)Math.Clamp(SubMinDurBox.Value ?? 0, 0, 7 * 86400),
            MaxDurationSec = (int)Math.Clamp(SubMaxDurBox.Value ?? 0, 0, 7 * 86400),
            SkipShorts = SubSkipShortsBox.IsChecked == true,
            SkipLiveReplay = SubSkipLiveBox.IsChecked == true,
            MaxPerRun = (int)Math.Clamp(SubMaxPerRunBox.Value ?? 50, 1, 200),
            NameTemplate = SubNameTemplateBox.Text?.Trim() ?? "",
        };
        var editingId = _editingSubId;
        var editingUrl = _editingSubUrl;
        var wasEdit = editingId is not null;
        await RunBusyAsync(async () =>
        {
            SetResult(wasEdit ? "正在保存订阅…" : "正在添加订阅，并读取列表信息…");
            var saved = await _automation.SaveSubscriptionAsync(editingId, editingUrl, edit);
            HadChanges = true;
            ResetSubForm();
            RenderAll();
            if (edit.RunNow)
            {
                SetResult("订阅已保存，正在立即检查…");
                var res = await _automation.RunSubscriptionNowAsync(saved.Id);
                SetResult(res.Message, !res.Ok);
                RenderAll();
            }
            else
            {
                SetResult(wasEdit ? "订阅已保存" : "订阅已添加");
            }
            UpdatePendingText();
        }, ShowSubError);
    }

    private void ShowSubError(string message) => ShowError(SubErrorText, message);

    private void EditSub_Click(object? sender, RoutedEventArgs e)
    {
        if (_busy) return;
        if ((sender as Control)?.DataContext is not SubscriptionRow row) return;
        _editingSubId = row.Id;
        _editingSubUrl = row.Url;
        SubFormTitle.Text = "编辑订阅";
        SubUrlBox.Text = row.Url;
        SubTitleBox.Text = row.StoredTitle;
        SubSaveDirBox.Text = row.SaveDir;
        SetSubKind(row.Kind);
        SubIntervalBox.Value = row.IntervalMinutes;
        SubEnabledBox.IsChecked = row.Enabled;
        SubRunNowBox.IsChecked = false;
        SubIncludeBox.Text = row.IncludeKeywordsText;
        SubExcludeBox.Text = row.ExcludeKeywordsText;
        SubMinDurBox.Value = row.MinDurationSec;
        SubMaxDurBox.Value = row.MaxDurationSec;
        SubMaxPerRunBox.Value = row.MaxPerRun;
        SubSkipShortsBox.IsChecked = row.SkipShorts;
        SubSkipLiveBox.IsChecked = row.SkipLiveReplay;
        SubNameTemplateBox.Text = row.NameTemplate;
        SubCancelEditButton.IsVisible = true;
        SubSaveButton.Content = "保存修改";
        HideError(SubErrorText);
        ShowTab(true);
        SubsPanel.Offset = new Vector(0, 0);
        SubUrlBox.Focus();
    }

    private async void ToggleSub_Click(object? sender, RoutedEventArgs e)
    {
        if (_busy || _automation is null) return;
        if ((sender as Control)?.DataContext is not SubscriptionRow row) return;
        var wasEnabled = row.Enabled;
        var edit = new SubscriptionEdit
        {
            Url = row.Url,
            Title = row.StoredTitle,
            Kind = row.Kind,
            SaveDir = row.SaveDir,
            IntervalMinutes = row.IntervalMinutes,
            Enabled = !wasEnabled,
            RunNow = false,
            IncludeKeywords = SplitKeywords(row.IncludeKeywordsText),
            ExcludeKeywords = SplitKeywords(row.ExcludeKeywordsText),
            MinDurationSec = row.MinDurationSec,
            MaxDurationSec = row.MaxDurationSec,
            SkipShorts = row.SkipShorts,
            SkipLiveReplay = row.SkipLiveReplay,
            MaxPerRun = row.MaxPerRun,
            NameTemplate = row.NameTemplate,
        };
        await RunBusyAsync(async () =>
        {
            SetResult(wasEnabled ? "正在停用订阅…" : "正在启用订阅…");
            await _automation.UpsertSubscriptionAsync(edit);
            HadChanges = true;
            RenderAll();
            SetResult(wasEnabled ? "订阅已停用" : "订阅已启用" + (IsDue(row) ? "，下一轮检查会立即处理" : ""));
            if (!wasEnabled && IsDue(row)) _automation.RequestCheck();
        });
    }

    private async void RunSub_Click(object? sender, RoutedEventArgs e)
    {
        if (_busy || _automation is null) return;
        if ((sender as Control)?.DataContext is not SubscriptionRow row) return;
        await RunBusyAsync(async () =>
        {
            SetResult($"正在检查订阅「{row.Title}」…");
            var res = await _automation.RunSubscriptionNowAsync(row.Id);
            HadChanges = true;
            SetResult(res.Message, !res.Ok);
            RenderAll();
        });
    }

    private async void DeleteSub_Click(object? sender, RoutedEventArgs e)
    {
        if (_busy || _automation is null) return;
        if ((sender as Control)?.DataContext is not SubscriptionRow row) return;
        try
        {
            var confirm = new ConfirmWindow("删除订阅",
                $"确定删除订阅「{row.Title}」吗？\n{row.Url}\n\n已记录的已下载条目也会一并清除，之后再次添加会重新入队。",
                "删除", danger: true);
            if (!await confirm.ShowDialog<bool>(this)) return;
        }
        catch { return; }
        await RunBusyAsync(async () =>
        {
            SetResult("正在删除订阅…");
            var removed = await _automation.RemoveSubscriptionAsync(row.Id);
            HadChanges = true;
            if (_editingSubId == row.Id) ResetSubForm();
            RenderAll();
            SetResult(removed ? "订阅已删除" : "订阅不存在或已被删除");
        });
    }

    private static bool IsDue(SubscriptionRow row) =>
        row.NextRunAt > 0 && row.NextRunAt <= DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();

    // ---- 定时操作 ---------------------------------------------------------------

    private async void BrowseSchedDir_Click(object? sender, RoutedEventArgs e)
    {
        var path = await PickFolderAsync("选择定时任务保存目录");
        if (!string.IsNullOrEmpty(path)) SchedSaveDirBox.Text = path;
    }

    private async void PreviewCron_Click(object? sender, RoutedEventArgs e)
    {
        if (_busy || _automation is null) return;
        var cron = SchedCronBox.Text?.Trim() ?? "";
        if (string.IsNullOrWhiteSpace(cron))
        {
            SchedPreviewText.Text = "请先填写 cron 表达式";
            return;
        }
        var tz = string.IsNullOrWhiteSpace(SchedTzBox.Text) ? "Asia/Shanghai" : SchedTzBox.Text!.Trim();
        await RunBusyAsync(async () =>
        {
            SchedPreviewText.Text = "正在校验 cron 表达式…";
            var res = await _automation.CronNextAsync(cron, tz);
            if (res.Ok && res.NextRunAt > 0)
                SchedPreviewText.Text = $"表达式有效 · 下次执行（本机时间）：{FormatLocal(res.NextRunAt)}";
            else
                SchedPreviewText.Text = "表达式无效：" + (string.IsNullOrWhiteSpace(res.Error) ? "未知错误" : res.Error);
        });
    }

    private async void SchedSave_Click(object? sender, RoutedEventArgs e)
    {
        if (_busy || _automation is null) return;
        HideError(SchedErrorText);
        var url = SchedUrlBox.Text?.Trim() ?? "";
        if (!IsHttpUrl(url))
        {
            ShowError(SchedErrorText, "请输入有效的 http(s) 链接");
            return;
        }
        var edit = new ScheduleEdit
        {
            Url = url,
            Title = SchedTitleBox.Text?.Trim() ?? "",
            Kind = _schedKind,
            SaveDir = SchedSaveDirBox.Text?.Trim() ?? "",
        };
        if (_schedCronMode)
        {
            var cron = SchedCronBox.Text?.Trim() ?? "";
            if (string.IsNullOrWhiteSpace(cron))
            {
                ShowError(SchedErrorText, "请填写 cron 表达式（分 时 日 月 周）");
                return;
            }
            var tz = string.IsNullOrWhiteSpace(SchedTzBox.Text) ? "Asia/Shanghai" : SchedTzBox.Text!.Trim();
            edit.Cron = cron;
            edit.Timezone = tz;
        }
        else
        {
            var text = SchedTimeBox.Text?.Trim() ?? "";
            if (!DateTime.TryParseExact(text, OnceFormats, CultureInfo.InvariantCulture,
                                        DateTimeStyles.None, out var local))
            {
                ShowError(SchedErrorText, "请按 2026-12-20 09:00 的格式填写单次执行时间");
                return;
            }
            var runAt = new DateTimeOffset(local, TimeZoneInfo.Local.GetUtcOffset(local))
                        .ToUnixTimeMilliseconds();
            var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            if (runAt > now + 365L * 86400000)
            {
                ShowError(SchedErrorText, "定时时间不能超过一年");
                return;
            }
            edit.RunAt = runAt;
        }
        await RunBusyAsync(async () =>
        {
            if (edit.Cron.Length > 0)
            {
                SetResult("正在校验 cron 表达式…");
                var check = await _automation.CronNextAsync(edit.Cron, edit.Timezone);
                if (!check.Ok)
                    throw new Exception("cron 表达式无效：" +
                        (string.IsNullOrWhiteSpace(check.Error) ? "未知错误" : check.Error));
            }
            SetResult("正在添加定时任务…");
            await _automation.AddScheduleAsync(edit);
            HadChanges = true;
            SchedUrlBox.Text = "";
            SchedTitleBox.Text = "";
            SchedSaveDirBox.Text = "";
            RenderAll();
            SetResult(edit.Cron.Length > 0
                ? "定时任务已添加，将按 cron 计划自动执行"
                : "定时任务已添加，到期后自动加入下载队列");
            SchedUrlBox.Focus();
        }, ShowSchedError);
    }

    private void ShowSchedError(string message) => ShowError(SchedErrorText, message);

    private async void DeleteSched_Click(object? sender, RoutedEventArgs e)
    {
        if (_busy || _automation is null) return;
        if ((sender as Control)?.DataContext is not ScheduleRow row) return;
        try
        {
            var confirm = new ConfirmWindow("删除定时任务",
                $"确定删除定时任务「{row.Title}」吗？\n{row.Url}\n\n删除后不会再按计划下载。",
                "删除", danger: true);
            if (!await confirm.ShowDialog<bool>(this)) return;
        }
        catch { return; }
        await RunBusyAsync(async () =>
        {
            SetResult("正在删除定时任务…");
            var removed = await _automation.RemoveScheduleAsync(row.Id);
            HadChanges = true;
            RenderAll();
            SetResult(removed ? "定时任务已删除" : "定时任务不存在或已被删除");
        });
    }

    private async void CheckNow_Click(object? sender, RoutedEventArgs e)
    {
        if (_busy || _automation is null) return;
        await RunBusyAsync(async () =>
        {
            SetResult("正在检查到期的订阅与定时任务…");
            var res = await _automation.CheckNowAsync();
            HadChanges = true;
            SetResult(res.Message, !res.Ok);
            RenderAll();
        });
    }

    private void Close_Click(object? sender, RoutedEventArgs e) => Close();

    // ---- 通用辅助 ---------------------------------------------------------------

    private async Task RunBusyAsync(Func<Task> action, Action<string>? onError = null)
    {
        if (_busy) return;
        _busy = true;
        SetControlsEnabled(false);
        try
        {
            await action();
        }
        catch (Exception ex)
        {
            if (onError is not null) onError(ex.Message);
            else SetResult("操作失败：" + ex.Message, true);
        }
        finally
        {
            _busy = false;
            if (!_closed) SetControlsEnabled(true);
        }
    }

    private void SetControlsEnabled(bool enabled)
    {
        CheckNowButton.IsEnabled = enabled;
        SubSaveButton.IsEnabled = enabled;
        SchedSaveButton.IsEnabled = enabled;
        SubCancelEditButton.IsEnabled = enabled;
    }

    private async Task<string?> PickFolderAsync(string title)
    {
        try
        {
            var folders = await StorageProvider.OpenFolderPickerAsync(new FolderPickerOpenOptions
            {
                Title = title,
                AllowMultiple = false,
            });
            return folders.Count > 0 ? folders[0].TryGetLocalPath() : null;
        }
        catch { return null; }
    }

    private static bool IsHttpUrl(string url) =>
        Uri.TryCreate(url, UriKind.Absolute, out var uri) &&
        (uri.Scheme == Uri.UriSchemeHttp || uri.Scheme == Uri.UriSchemeHttps) &&
        !string.IsNullOrEmpty(uri.Host);

    private static void ShowError(TextBlock target, string message)
    {
        target.Text = message;
        target.IsVisible = true;
    }

    private static void HideError(TextBlock target)
    {
        target.Text = "";
        target.IsVisible = false;
    }

    private void SetResult(string text, bool error = false)
    {
        if (_closed) return;
        ResultText.Text = text;
        if (error)
        {
            if (Application.Current?.FindResource("Danger") is IBrush brush)
                ResultText.Foreground = brush;
        }
        else
        {
            ResultText.ClearValue(TextBlock.ForegroundProperty);
        }
    }
}
