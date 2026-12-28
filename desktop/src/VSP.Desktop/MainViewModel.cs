using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Text;
using System.Windows.Input;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Controls.ApplicationLifetimes;
using Avalonia.Input.Platform;
using Avalonia.Platform;
using Avalonia.Platform.Storage;
using Avalonia.Media.Imaging;
using Avalonia.Threading;
using VSP.Core;
using VSP.Desktop.Views;

namespace VSP.Desktop;

public sealed class FormatItemViewModel : IDisposable
{
    private readonly MainViewModel _owner;
    public MediaFormat Format { get; }
    public string Quality => string.IsNullOrWhiteSpace(Format.Quality) ? Format.Ext.ToUpperInvariant() : Format.Quality;
    public string Container => Format.Container.ToUpperInvariant();
    public bool HasContainer => !string.IsNullOrWhiteSpace(Container);
    public string Resolution => Format.Width > 0 && Format.Height > 0 ? $"{Format.Width}×{Format.Height}" : "";
    public bool HasResolution => !string.IsNullOrWhiteSpace(Resolution);
    public string VideoCodec => ShortCodec(Format.Vcodec);
    public string AudioCodec => ShortCodec(Format.Acodec);
    public bool HasVideoCodec => !string.IsNullOrWhiteSpace(VideoCodec);
    public bool HasAudioCodec => !string.IsNullOrWhiteSpace(AudioCodec);
    public string Bitrate => Format.Bitrate > 0 ? $"{Format.Bitrate / 1000}k" : "";
    public bool HasBitrate => !string.IsNullOrWhiteSpace(Bitrate);
    
    public string Summary => string.Join(" · ", new[] { Container, VideoCodec, AudioCodec }
        .Where(x => !string.IsNullOrWhiteSpace(x)));
    public string Size => string.IsNullOrWhiteSpace(Format.Size) || Format.Size == "-" ? "" : Format.Size;
    public bool HasSize => !string.IsNullOrWhiteSpace(Size);
    public string Detail => Format.Detail;

    public bool HasRowTask => _owner.TaskFor(Format) is not null;
    public bool IsRowRunning => _owner.TaskFor(Format)?.Status == "running";
    public bool IsRowDone => _owner.TaskFor(Format)?.Status == "done";
    public bool IsRowError => _owner.TaskFor(Format)?.Status == "error";
    public bool CanPreviewAndDownload => !HasRowTask || IsRowError;
    public bool CanDeleteRow => IsRowDone || IsRowError;
    public double RowProgress => _owner.TaskFor(Format)?.Progress ?? 0;
    public string RowStateText
    {
        get
        {
            var task = _owner.TaskFor(Format);
            if (task is null) return "";
            return task.Status switch
            {
                "running" => $"{task.Progress:0}%" + (string.IsNullOrWhiteSpace(task.Speed) ? "" : " · " + task.Speed),
                "done" => "已存入下载目录",
                "error" => string.IsNullOrWhiteSpace(task.Error) ? "失败" : task.Error,
                _ => task.StatusText,
            };
        }
    }
    public bool IsErrorRow => IsRowError;

    public ICommand PreviewCommand { get; }
    public ICommand DownloadCommand { get; }
    public ICommand CancelRowCommand { get; }
    public ICommand DeleteRowCommand { get; }

    public FormatItemViewModel(MainViewModel owner, MediaFormat format)
    {
        _owner = owner;
        Format = format;
        PreviewCommand = new RelayCommand(() => _ = owner.PreviewAsync(format));
        DownloadCommand = new RelayCommand(() => owner.Download(format));
        CancelRowCommand = new RelayCommand(() => { if (_owner.TaskFor(format) is { } t) owner.CancelTask(t); });
        DeleteRowCommand = new RelayCommand(() => { if (_owner.TaskFor(format) is { } t) owner.RemoveTask(t); });
        owner.FormatTasksChanged += OnFormatTasksChanged;
    }

    private static string ShortCodec(string codec)
    {
        if (string.IsNullOrWhiteSpace(codec) || codec == "none") return "";
        var i = codec.IndexOf('.');
        return i >= 0 ? codec[..i] : codec;
    }

    private void OnFormatTasksChanged()
    {
        foreach (var name in new[] { nameof(HasRowTask), nameof(IsRowRunning), nameof(IsRowDone),
                                     nameof(IsRowError), nameof(CanPreviewAndDownload), nameof(CanDeleteRow),
                                     nameof(RowProgress), nameof(RowStateText), nameof(IsErrorRow) })
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
    }

    public event PropertyChangedEventHandler? PropertyChanged;
    public void Dispose() => _owner.FormatTasksChanged -= OnFormatTasksChanged;
}

public sealed class TaskItemViewModel : IDisposable
{
    private readonly MainViewModel _owner;
    public DownloadTaskInfo Task { get; }
    public string Title => Task.Title;
    public string StatusText => Task.StatusText;
    public string Speed => Task.Speed;
    public string Error => Task.Error;
    public double Progress => Task.Progress;
    public string ProgressText => $"{Task.Progress:0.0}% · {Task.SizeText}";
    public bool IsRunning => Task.Status == "running";
    public bool IsPaused => Task.Status == "paused";
    public bool IsQueued => Task.Status == "queued";
    public bool IsDone => Task.Status == "done";
    public bool HasError => !string.IsNullOrEmpty(Task.Error) || Task.Status == "error";
    public bool HasSpeed => !string.IsNullOrWhiteSpace(Task.Speed);
    public string OutputLabel => Task.OutputLabel;
    public bool HasOutputLabel => Task.HasOutputLabel;
    public string PostNotes => Task.PostNotes;
    public bool HasPostNotes => Task.HasPostNotes;
    public bool IsDirectoryOutput => Task.IsDirectoryOutput;
    public string OpenFileText => Task.IsDirectoryOutput ? "打开目录" : "打开文件";
    public int QueuePosition => _owner.QueuePositionFor(Task);
    public string QueuePositionText => IsQueued && QueuePosition > 0 ? $"第 {QueuePosition} 位" : "";
    public bool CanMoveUp => IsQueued && _owner.CanMoveTask(Task, -1);
    public bool CanMoveDown => IsQueued && _owner.CanMoveTask(Task, +1);
    public ICommand PauseCommand { get; }
    public ICommand ResumeCommand { get; }
    public ICommand CancelCommand { get; }
    public ICommand RetryCommand { get; }
    public ICommand RemoveCommand { get; }
    public ICommand OpenFileCommand { get; }
    public ICommand MoveUpCommand { get; }
    public ICommand MoveDownCommand { get; }

    public TaskItemViewModel(MainViewModel owner, DownloadTaskInfo task)
    {
        _owner = owner;
        Task = task;
        task.PropertyChanged += OnTaskChanged;
        PauseCommand = new RelayCommand(() => owner.PauseTask(task));
        ResumeCommand = new RelayCommand(() => owner.ResumeTask(task));
        CancelCommand = new RelayCommand(() => owner.CancelTask(task));
        RetryCommand = new RelayCommand(() => owner.RetryTask(task));
        RemoveCommand = new RelayCommand(() => owner.RemoveTask(task));
        OpenFileCommand = new RelayCommand(() => owner.OpenFile(task));
        MoveUpCommand = new RelayCommand(() => owner.MoveTask(task, -1));
        MoveDownCommand = new RelayCommand(() => owner.MoveTask(task, +1));
    }

    
    public void RefreshQueueState()
    {
        foreach (var name in new[] { nameof(IsQueued), nameof(QueuePosition), nameof(QueuePositionText),
                                     nameof(CanMoveUp), nameof(CanMoveDown) })
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
    }

    private void OnTaskChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName is null) return;
        if (e.PropertyName is nameof(DownloadTaskInfo.Status) or nameof(DownloadTaskInfo.Error))
        {
            foreach (var name in new[] { nameof(StatusText), nameof(IsRunning), nameof(IsPaused),
                                         nameof(IsQueued), nameof(IsDone), nameof(HasError), nameof(Error) })
                PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
        }
        if (e.PropertyName is nameof(DownloadTaskInfo.Progress) or nameof(DownloadTaskInfo.DownloadedBytes)
            or nameof(DownloadTaskInfo.TotalBytes))
        {
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(Progress)));
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(ProgressText)));
        }
        if (e.PropertyName == nameof(DownloadTaskInfo.Speed))
        {
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(Speed)));
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(HasSpeed)));
        }
        if (e.PropertyName is nameof(DownloadTaskInfo.OutputKind) or nameof(DownloadTaskInfo.OutputFiles))
        {
            foreach (var name in new[] { nameof(OutputLabel), nameof(HasOutputLabel),
                                         nameof(IsDirectoryOutput), nameof(OpenFileText) })
                PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
        }
        if (e.PropertyName == nameof(DownloadTaskInfo.PostNotes))
        {
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(PostNotes)));
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(HasPostNotes)));
        }
    }

    public event PropertyChangedEventHandler? PropertyChanged;
    public void Dispose() => Task.PropertyChanged -= OnTaskChanged;
}

public sealed class LocalItemViewModel : BindableBase
{
    private readonly MainViewModel _owner;
    private bool _isSelected;
    public LocalMedia Media { get; }
    public string Name => Media.Name;
    public string SizeText => Media.SizeText;
    public string ModifiedText => Media.Modified.ToString("yyyy-MM-dd HH:mm");
    public string TypeText => Media.IsImage ? "图片" : MediaUtil.IsAudio(Media.Path) ? "音频" : "视频";
    public ICommand PreviewCommand { get; }
    public ICommand RevealCommand { get; }

    public bool IsSelected
    {
        get => _isSelected;
        set
        {
            if (Set(ref _isSelected, value)) _owner.NotifyLocalSelectionChanged();
        }
    }

    public LocalItemViewModel(MainViewModel owner, LocalMedia media)
    {
        _owner = owner;
        Media = media;
        PreviewCommand = new RelayCommand(() => _ = owner.PreviewLocalAsync(media));
        RevealCommand = new RelayCommand(() => owner.RevealLocal(media));
    }
}

public sealed class RecentPlayedItemViewModel
{
    private readonly MainViewModel _owner;
    public PlaybackEntry Entry { get; }
    public string Title => Entry.Title;
    public bool IsAudio => Entry.IsAudio;
    public string PositionText => Entry.PositionSeconds > 1
        ? MediaUtil.FormatDuration(Entry.PositionSeconds) + " / " + MediaUtil.FormatDuration(Entry.DurationSeconds)
        : Entry.LastPlayed.ToString("MM-dd HH:mm");
    public ICommand PlayCommand { get; }

    public RecentPlayedItemViewModel(MainViewModel owner, PlaybackEntry entry)
    {
        _owner = owner;
        Entry = entry;
        PlayCommand = new RelayCommand(() => _ = owner.PlayRecentAsync(entry));
    }
}

public sealed class RecentItemViewModel
{
    private readonly MainViewModel _owner;
    public string Url { get; }
    public ICommand UseCommand { get; }
    public RecentItemViewModel(MainViewModel owner, string url)
    {
        _owner = owner;
        Url = url;
        UseCommand = new RelayCommand(() => _owner.UseRecent(url));
    }
}

public sealed class HistoryItemViewModel
{
    private readonly MainViewModel _owner;
    public HistoryEntry Entry { get; }
    public string Url => Entry.Url;
    public string Title => string.IsNullOrWhiteSpace(Entry.Title) ? Entry.Url : Entry.Title;
    public string DetailText { get; }
    public string TimeText => Entry.Time.ToString("yyyy-MM-dd HH:mm");
    public string FavoriteGlyph => Entry.Favorite ? "★" : "☆";
    public string FavoriteTip => Entry.Favorite ? "取消收藏" : "收藏";
    public ICommand UseCommand { get; }
    public ICommand ToggleFavoriteCommand { get; }
    public ICommand RemoveCommand { get; }

    public HistoryItemViewModel(MainViewModel owner, HistoryEntry entry)
    {
        _owner = owner;
        Entry = entry;
        DetailText = BuildDetail(entry);
        UseCommand = new RelayCommand(() => _owner.UseRecent(entry.Url));
        ToggleFavoriteCommand = new RelayCommand(() => _owner.ToggleHistoryFavorite(entry.Url));
        RemoveCommand = new RelayCommand(() => _owner.RemoveHistoryItem(entry.Url));
    }

    private static string BuildDetail(HistoryEntry entry)
    {
        var host = "";
        try
        {
            if (Uri.TryCreate(entry.Url, UriKind.Absolute, out var uri)) host = uri.Host;
        }
        catch { }
        var parts = new List<string>();
        if (!string.IsNullOrWhiteSpace(entry.Uploader)) parts.Add(entry.Uploader);
        if (!string.IsNullOrWhiteSpace(entry.Source) &&
            !string.Equals(entry.Source, host, StringComparison.OrdinalIgnoreCase))
            parts.Add(entry.Source);
        if (parts.Count == 0 && !string.IsNullOrWhiteSpace(host)) parts.Add(host);
        if (parts.Count == 0) parts.Add(entry.Url);
        return string.Join(" · ", parts);
    }
}

public sealed class MainViewModel : BindableBase
{
    private readonly AppServices _services;
    private readonly HttpClient _http = new(new HttpClientHandler { AllowAutoRedirect = true });
    private readonly Dictionary<MediaFormat, string> _formatTasks = [];
    private ParseResult? _result;
    private string _url = "";
    private string _status = "";
    private Bitmap? _coverImage;
    private bool _isBusy;
    private int _selectedTab;
    private UpdateInfo? _update;
    private string _historyQuery = "";
    private bool _historyFavoritesOnly;
    private string _clipStart = "";
    private string _clipEnd = "";
    private bool _splitChapters;
    private string _taskQuery = "";
    private bool _taskFailedOnly;
    private string _localQuery = "";
    private int _localTotal;
    private IReadOnlyList<LocalMedia> _localCache = [];
    private string _toastText = "";
    private bool _toastVisible;
    private DispatcherTimer? _toastTimer;

    public ObservableCollection<FormatItemViewModel> CurrentFormats { get; } = [];
    
    public ObservableCollection<FormatItemViewModel> OtherFormats { get; } = [];
    public ObservableCollection<TaskItemViewModel> TaskItems { get; } = [];
    public ObservableCollection<TaskItemViewModel> VisibleTaskItems { get; } = [];
    public ObservableCollection<LocalItemViewModel> LocalItems { get; } = [];
    public ObservableCollection<RecentPlayedItemViewModel> RecentPlayedItems { get; } = [];
    public ObservableCollection<RecentItemViewModel> RecentItems { get; } = [];
    public ObservableCollection<HistoryItemViewModel> HistoryItems { get; } = [];
    public ObservableCollection<HistoryItemViewModel> HomeRecentItems { get; } = [];
    public ObservableCollection<ChapterInfo> ResultChapters { get; } = [];

    public event Action? FormatTasksChanged;
    public event Action? HistoryItemPicked;

    public string Url
    {
        get => _url;
        set { if (Set(ref _url, value)) Raise(nameof(HasUrl)); }
    }
    public bool HasUrl => !string.IsNullOrEmpty(_url);
    public string Status { get => _status; private set { if (Set(ref _status, value)) { Raise(nameof(HasStatus)); Raise(nameof(IsErrorStatus)); Raise(nameof(ShowHomeEmpty)); } } }
    public bool HasStatus => !string.IsNullOrEmpty(Status);
    public bool IsErrorStatus => Status.StartsWith("失败", StringComparison.Ordinal);
    public bool IsInfoStatus => HasStatus && !IsErrorStatus;
    public string ToastText { get => _toastText; private set => Set(ref _toastText, value); }
    public bool ToastVisible { get => _toastVisible; private set => Set(ref _toastVisible, value); }
    
    public Bitmap? CoverImage
    {
        get => _coverImage;
        private set
        {
            if (ReferenceEquals(_coverImage, value)) return;
            var old = _coverImage;
            _coverImage = value;
            Raise(nameof(CoverImage));
            old?.Dispose();
        }
    }
    
    private Bitmap? _avatarImage;
    public Bitmap? AvatarImage
    {
        get => _avatarImage;
        private set
        {
            if (ReferenceEquals(_avatarImage, value)) return;
            var old = _avatarImage;
            _avatarImage = value;
            Raise(nameof(AvatarImage));
            Raise(nameof(HasAvatar));
            old?.Dispose();
        }
    }
    public bool HasAvatar => _avatarImage is not null;
    private static string AvatarFile => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "VSP解析", "avatar.img");
    public string AvatarHint => HasAvatar ? "点击头像可再次更换 · 长按恢复默认" : "点击头像可更换 · 长按恢复默认";

    public bool IsBusy { get => _isBusy; set { if (Set(ref _isBusy, value)) Raise(nameof(ShowHomeEmpty)); } }
    public bool HasResult => _result is not null;
    public string ResultTitle => _result?.Title ?? "";
    public string ResultUploader => _result?.Uploader ?? "";
    public bool HasUploader => !string.IsNullOrWhiteSpace(ResultUploader);
    public string ResultDurationText => _result is { Duration: > 0 } ? MediaUtil.FormatDuration(_result.Duration) : "";
    public bool HasDuration => !string.IsNullOrWhiteSpace(ResultDurationText);
    public string ResultDescription => _result?.Description ?? "";
    public bool HasDescription => !string.IsNullOrWhiteSpace(ResultDescription);
    public string ResultMeta => _result is null ? "" :
        string.Join(" · ", new[] { _result.Uploader, MediaUtil.FormatDuration(_result.Duration), _result.Source }
                              .Where(x => !string.IsNullOrWhiteSpace(x)));

    public int SelectedTab { get => _selectedTab; private set { if (Set(ref _selectedTab, value)) { RefreshFormats(); RaiseTabs(); } } }
    public bool IsVideoTab => SelectedTab == 0;
    public bool IsAudioTab => SelectedTab == 1;
    public bool IsImageTab => SelectedTab == 2;
    public string VideoTabLabel => $"视频 ({_result?.Videos.Count ?? 0})";
    public string AudioTabLabel => $"音频 ({_result?.Audios.Count ?? 0})";
    public string ImageTabLabel => $"图片 ({_result?.Images.Count ?? 0})";
    
    public bool CanSaveAllImages => IsImageTab && (_result?.Images.Count(i =>
        i.Url.StartsWith("http", StringComparison.OrdinalIgnoreCase)) ?? 0) > 1;
    
    public bool CanDownloadAudio => _result is { } r && (r.Videos.Count > 0 || r.Audios.Count > 0);
    
    public bool HasPlaylist => _result?.HasPlaylist == true;
    public bool CanFetchSubtitles => _result?.CanFetchSubtitles == true;
    public bool CanFetchDanmaku =>
        _result?.Source.Equals("bilibili", StringComparison.OrdinalIgnoreCase) == true;
    public bool CanRecordLive => !string.IsNullOrWhiteSpace(Url) &&
        (_result?.IsLive == true || Url.Contains(".m3u8", StringComparison.OrdinalIgnoreCase));
    public bool HasParseActions =>
        CanDownloadAudio || HasPlaylist || CanFetchSubtitles || CanFetchDanmaku || CanRecordLive;
    
    private string PrimaryQuality =>
        _result?.Videos.FirstOrDefault()?.Quality ?? _result?.Audios.FirstOrDefault()?.Quality ?? "";

    
    public string ClipStart
    {
        get => _clipStart;
        set { if (Set(ref _clipStart, value ?? "")) Raise(nameof(ClipOptionsHint)); }
    }
    public string ClipEnd
    {
        get => _clipEnd;
        set { if (Set(ref _clipEnd, value ?? "")) Raise(nameof(ClipOptionsHint)); }
    }
    public bool SplitChapters
    {
        get => _splitChapters;
        set
        {
            if (!Set(ref _splitChapters, value)) return;
            if (value)
            {
                _clipStart = "";
                _clipEnd = "";
                Raise(nameof(ClipStart));
                Raise(nameof(ClipEnd));
            }
            Raise(nameof(ClipOptionsHint));
        }
    }
    public bool CanClipDownload => HasResult && SelectedTab != 2 &&
        (_result?.Videos.Count > 0 || _result?.Audios.Count > 0);
    public bool HasResultChapters => ResultChapters.Count > 0;
    public string ResultChapterSummary => ResultChapters.Count == 0
        ? ""
        : $"共 {ResultChapters.Count} 个章节：" + string.Join(" · ",
            ResultChapters.Take(4).Select(c => $"{c.StartText} {c.Title}"))
          + (ResultChapters.Count > 4 ? $" 等 {ResultChapters.Count} 个" : "");
    public string ClipOptionsHint => SplitChapters
        ? $"将按解析到的 {ResultChapters.Count} 个章节拆分为独立文件，放入同名子目录。"
        : ResultChapters.Count > 0
            ? $"可填写秒数或 mm:ss / hh:mm:ss 截取任意片段；留空表示完整下载。当前解析到 {ResultChapters.Count} 个章节，可勾选拆分。"
            : "可填写秒数或 mm:ss / hh:mm:ss 截取任意片段；留空表示完整下载。当前未解析到章节。";

    private bool TryBuildClipOptions(MediaFormat format, out double? startSec, out double? endSec,
        out bool split, out IReadOnlyList<ChapterInfo>? chapters, out string error)
    {
        startSec = null; endSec = null; split = false; chapters = null; error = "";
        if (format.IsImage || SelectedTab == 2) return true;
        if (SplitChapters)
        {
            if (_result is null || _result.Chapters.Count == 0)
            {
                error = "当前视频没有章节信息，无法按章节拆分";
                return false;
            }
            split = true;
            chapters = _result.Chapters.Select(c => new ChapterInfo
            {
                Start = c.Start, End = c.End, Title = c.Title,
            }).ToList();
            return true;
        }
        if (!ClipTime.TryParseOptional(ClipStart, out startSec, out error)) return false;
        if (!ClipTime.TryParseOptional(ClipEnd, out endSec, out error)) return false;
        if (startSec.HasValue && endSec.HasValue && endSec.Value <= startSec.Value)
        {
            error = "片段结束时间必须大于开始时间";
            return false;
        }
        if (!startSec.HasValue && endSec.HasValue && endSec.Value <= 0)
        {
            error = "片段结束时间必须大于 0";
            return false;
        }
        return true;
    }
    public ICommand SaveAllImagesCommand { get; private set; } = null!;
    public ICommand DownloadAudioCommand { get; private set; } = null!;
    public ICommand DownloadPlaylistCommand { get; private set; } = null!;
    public ICommand PlayPlaylistCommand { get; private set; } = null!;
    public ICommand DownloadDanmakuCommand { get; private set; } = null!;
    public ICommand DownloadSubtitlesCommand { get; private set; } = null!;
    public ICommand DownloadRecordCommand { get; private set; } = null!;
    public string FormatCountText => $"共 {CurrentFormats.Count} 项";

    private FormatItemViewModel? _recommendedFormat;
    
    public FormatItemViewModel? RecommendedFormat
    {
        get => _recommendedFormat;
        private set { if (Set(ref _recommendedFormat, value)) Raise(nameof(HasRecommendedFormat)); }
    }
    public bool HasRecommendedFormat => _recommendedFormat is not null;
    private bool _formatExpanded;
    public bool IsFormatExpanded
    {
        get => _formatExpanded;
        set { if (Set(ref _formatExpanded, value)) Raise(nameof(FormatMoreText)); }
    }
    public bool HasMoreFormats => CurrentFormats.Count > 1;
    public string FormatMoreText => IsFormatExpanded
        ? "收起格式列表"
        : $"查看全部 {CurrentFormats.Count} 个格式";

    public string DownloadDir { get => _services.Settings.DownloadDir; set => _services.Settings.DownloadDir = value; }

    public int MaxConcurrentDownloads
    {
        get => _services.Settings.MaxConcurrentDownloads;
        set
        {
            _services.Settings.MaxConcurrentDownloads = value;
            _services.Downloads.Reschedule();
            Raise(nameof(MaxConcurrentDownloads));
        }
    }
    public int SpeedLimitKbps
    {
        get => _services.Settings.SpeedLimitKbps;
        set { _services.Settings.SpeedLimitKbps = value; Raise(nameof(SpeedLimitKbps)); }
    }
    public string NameTemplate
    {
        get => _services.Settings.NameTemplate;
        set { _services.Settings.NameTemplate = value; Raise(nameof(NameTemplate)); }
    }
    public bool ClassifyAfterDownload
    {
        get => _services.Settings.ClassifyAfterDownload;
        set
        {
            _services.Settings.ClassifyAfterDownload = value;
            Raise(nameof(ClassifyAfterDownload));
        }
    }
    public int ParseTtlSeconds
    {
        get => _services.Settings.ParseTtlSeconds;
        set { _services.Settings.ParseTtlSeconds = value; Raise(nameof(ParseTtlSeconds)); }
    }
    public int SubtitleDelayMs
    {
        get => _services.Settings.SubtitleDelayMs;
        set { _services.Settings.SubtitleDelayMs = value; Raise(nameof(SubtitleDelayMs)); }
    }
    public int SubtitleFontScalePct
    {
        get => _services.Settings.SubtitleFontScalePct;
        set { _services.Settings.SubtitleFontScalePct = value; Raise(nameof(SubtitleFontScalePct)); }
    }
    public bool SubtitleStroke
    {
        get => _services.Settings.SubtitleStroke;
        set { _services.Settings.SubtitleStroke = value; Raise(nameof(SubtitleStroke)); }
    }
    public bool SubtitleBg
    {
        get => _services.Settings.SubtitleBg;
        set { _services.Settings.SubtitleBg = value; Raise(nameof(SubtitleBg)); }
    }
    public int SubtitleBottomPct
    {
        get => _services.Settings.SubtitleBottomPct;
        set { _services.Settings.SubtitleBottomPct = value; Raise(nameof(SubtitleBottomPct)); }
    }
    public int QueueMode
    {
        get => _services.Settings.QueueMode;
        set { _services.Settings.QueueMode = value; Raise(nameof(QueueMode)); }
    }

    
    public bool ClipboardWatch
    {
        get => _services.Settings.ClipboardWatch;
        set
        {
            if (_services.Settings.ClipboardWatch == value) return;
            _services.Settings.ClipboardWatch = value;
            Raise(nameof(ClipboardWatch));
            App.ApplyIntegrationSettings();
        }
    }

    
    public bool GlobalHotkey
    {
        get => _services.Settings.GlobalHotkey;
        set
        {
            if (_services.Settings.GlobalHotkey == value) return;
            _services.Settings.GlobalHotkey = value;
            Raise(nameof(GlobalHotkey));
            App.ApplyIntegrationSettings();
        }
    }

    internal void ApplyClipboardLink(string text)
    {
        var url = (text ?? "").Trim();
        if (url.Length < 8 || url.Length > 2048) return;
        if (!url.StartsWith("http://", StringComparison.OrdinalIgnoreCase) &&
            !url.StartsWith("https://", StringComparison.OrdinalIgnoreCase)) return;
        if (url.Any(char.IsWhiteSpace)) return;
        if (string.Equals(Url, url, StringComparison.OrdinalIgnoreCase)) return;
        Url = url;
        Status = "已从剪贴板识别链接，点「解析」开始";
        App.SetTrayHint("已识别剪贴板链接");
    }
    public string EngineStatus => _services.Engine.IsReady
        ? "解析引擎已就绪"
        : "解析引擎缺失：请重新安装本程序";
    public bool IsDarkTheme
    {
        get => _services.Settings.Theme == "Dark";
        set
        {
            var target = value ? "Dark" : "Light";
            if (_services.Settings.Theme == target) return;
            _services.Settings.Theme = target;
            App.ApplyTheme(target);
            Raise(nameof(IsDarkTheme)); Raise(nameof(ThemeText)); Raise(nameof(ThemeIcon));
        }
    }
    public string ThemeText => IsDarkTheme ? "深色" : "浅色";
    public bool IsPinkAccent => _services.Settings.AccentTheme == "pink";
    public bool IsAmberAccent => !IsPinkAccent;

    
    
    public bool IsAmberIcon => _services.Settings.AppIconTheme == "amber";
    public bool IsPinkIcon => _services.Settings.AppIconTheme == "pink";
    public bool IsGraphiteIcon => _services.Settings.AppIconTheme == "graphite";
    public bool IsCustomIcon => _services.Settings.AppIconTheme == "custom";

    private void SetAppIcon(string theme, string? customPath = null)
    {
        _services.Settings.AppIconTheme = theme;
        if (customPath is not null) _services.Settings.AppIconCustomPath = customPath;
        try
        {
            IconTheme.Build(theme, _services.Settings.AppIconCustomPath);
        }
        catch (Exception ex)
        {
            Status = "换图标失败：" + ex.Message;
            return;
        }
        Raise(nameof(IsAmberIcon)); Raise(nameof(IsPinkIcon));
        Raise(nameof(IsGraphiteIcon)); Raise(nameof(IsCustomIcon));
    }

    private void SetAccentTheme(string accent)
    {
        if (_services.Settings.AccentTheme == accent) return;
        _services.Settings.AccentTheme = accent;
        App.ApplyTheme(_services.Settings.Theme);
        Raise(nameof(IsPinkAccent));
        Raise(nameof(IsAmberAccent));
    }
    public Avalonia.Media.Geometry? ThemeIcon =>
        Application.Current?.FindResource(IsDarkTheme ? "IconMoon" : "IconSun") as Avalonia.Media.Geometry;
    public string AppVersion => $"v{UpdateService.Version}";
    public string UpdateStatus { get => _updateStatus; private set => Set(ref _updateStatus, value); }
    private string _updateStatus = "尚未检查更新";
    
    public bool HasUpdate => _update is not null && !IsUpdating
        && UpdateService.Compare(_update.Version, UpdateService.Version) > 0;
    public bool IsUpdating
    {
        get => _isUpdating;
        private set { if (Set(ref _isUpdating, value)) Raise(nameof(HasUpdate)); }
    }
    private bool _isUpdating;
    public double UpdateProgress { get => _updateProgress; private set => Set(ref _updateProgress, value); }
    private double _updateProgress;

    public bool HasNoTasks => TaskItems.Count(i => !i.IsDone) == 0;
    public bool HasAnyTask => TaskItems.Count > 0;
    public bool HasNoLocal => LocalItems.Count == 0;
    public string LocalQuery
    {
        get => _localQuery;
        set { if (Set(ref _localQuery, value)) ApplyLocalFilter(); }
    }
    public bool HasLocalQuery => !string.IsNullOrWhiteSpace(_localQuery);
    public string LocalEmptyText => HasLocalQuery ? "没有匹配的文件" : "下载目录里还没有媒体文件";
    public string LocalEmptyHint => HasLocalQuery
        ? "换个关键词试试，或清除搜索查看全部文件"
        : "解析并下载后，媒体文件会自动出现在这里";
    public bool HasRecent => RecentItems.Count > 0;
    public bool HasRecentPlayed => RecentPlayedItems.Count > 0;
    public string RecentSummary => $"{RecentItems.Count} 条";
    public bool HasHistory => HistoryItems.Count > 0;
    public bool HasHomeRecent => HomeRecentItems.Count > 0;
    public bool ShowHomeEmpty => !HasResult && !IsBusy && !IsErrorStatus;
    public bool HasHistoryAny => _services.Settings.History.Count > 0;
    public bool HasUnfavoritedHistory => _services.Settings.History.Any(h => !h.Favorite);
    public string HistorySummary
    {
        get
        {
            var all = _services.Settings.History;
            var fav = all.Count(h => h.Favorite);
            var text = $"{all.Count} 条" + (fav > 0 ? $" · {fav} 收藏" : "");
            return HistoryItems.Count == all.Count ? text : $"{HistoryItems.Count} / {text}";
        }
    }
    public string HistoryEmptyText => !string.IsNullOrWhiteSpace(_historyQuery) || _historyFavoritesOnly
        ? "没有匹配的记录" : "还没有解析记录";
    public string HistoryFavoritesLabel => _historyFavoritesOnly ? "显示全部" : "只看收藏";
    public string HistoryQuery
    {
        get => _historyQuery;
        set { if (Set(ref _historyQuery, value)) RebuildHistory(); }
    }
    public bool HasHistoryQuery => !string.IsNullOrWhiteSpace(_historyQuery);
    public bool HistoryFavoritesOnly
    {
        get => _historyFavoritesOnly;
        set { if (Set(ref _historyFavoritesOnly, value)) RebuildHistory(); }
    }
    public bool HasFailedTasks => _services.Downloads.Tasks.Any(t =>
        t.Status == "error" && t.Error != "已取消");
    public string TaskQuery
    {
        get => _taskQuery;
        set { if (Set(ref _taskQuery, value)) RebuildTaskView(); }
    }
    public bool TaskFailedOnly
    {
        get => _taskFailedOnly;
        set { if (Set(ref _taskFailedOnly, value)) RebuildTaskView(); }
    }
    public bool HasTaskQuery => !string.IsNullOrWhiteSpace(_taskQuery);
    public bool HasTaskFilter => HasTaskQuery || _taskFailedOnly;
    public bool ShowTaskFailedChip => TaskFailedOnly || HasFailedTasks;
    public bool HasVisibleTasks => VisibleTaskItems.Count > 0;
    public bool ShowTaskNoMatch => TaskItems.Count > 0 && VisibleTaskItems.Count == 0;
    public bool HasRunningTasks => TaskItems.Any(i => i.IsRunning);
    public bool HasPausedTasks => TaskItems.Any(i => i.IsPaused);
    public bool HasDoneTasks => TaskItems.Any(i => i.IsDone);
    public string LocalSummary => HasLocalQuery
        ? $"匹配 {LocalItems.Count} / 共 {_localTotal} 个媒体文件"
        : $"共 {_localTotal} 个媒体文件";
    public int LocalSortIndex
    {
        get => _services.Settings.LocalSort;
        set
        {
            var v = Math.Clamp(value, 0, 2);
            if (_services.Settings.LocalSort == v) return;
            _services.Settings.LocalSort = v;
            RefreshLocal();
            Raise();
            Raise(nameof(LocalSortText));
        }
    }
    public string LocalSortText => LocalSortIndex switch
    {
        1 => "按名称",
        2 => "按大小",
        _ => "按时间",
    };
    public bool HasLocalSelection => LocalItems.Any(i => i.IsSelected);
    public string LocalSelectionText => $"已选 {LocalItems.Count(i => i.IsSelected)} 项";
    public string TaskSummary
    {
        get
        {
            
            var tasks = _services.Downloads.Tasks.Where(t => t.Status != "done").ToList();
            if (tasks.Count == 0) return "暂无任务";
            var running = tasks.Count(t => t.Status == "running");
            var queued = tasks.Count(t => t.Status == "queued");
            var paused = tasks.Count(t => t.Status == "paused");
            var failed = tasks.Count(t => t.Status == "error" && t.Error != "已取消");
            var canceled = tasks.Count(t => t.Status == "error" && t.Error == "已取消");
            var parts = new List<string>();
            if (running > 0) parts.Add($"{running} 下载中");
            if (queued > 0) parts.Add($"{queued} 等待中");
            if (paused > 0) parts.Add($"{paused} 已暂停");
            if (failed > 0) parts.Add($"{failed} 失败");
            if (canceled > 0) parts.Add($"{canceled} 已取消");
            return parts.Count > 0 ? string.Join(" · ", parts) : $"{tasks.Count} 个任务";
        }
    }

    
    public string AutomationSummary
    {
        get
        {
            var automation = _services.Automation;
            var subs = automation.SubscriptionCount;
            var schedules = automation.ScheduleCount;
            if (subs == 0 && schedules == 0) return "未设置";
            var parts = new List<string>();
            if (subs > 0) parts.Add($"{subs} 个订阅");
            if (schedules > 0) parts.Add($"{schedules} 个定时");
            var pending = automation.PendingJobCount;
            if (pending > 0) parts.Add($"{pending} 待处理");
            return string.Join(" · ", parts);
        }
    }

    
    public string StorageDiskText { get => _storageDisk; private set => Set(ref _storageDisk, value); }
    private string _storageDisk = "";
    public string StoragePercentText { get => _storagePercent; private set => Set(ref _storagePercent, value); }
    private string _storagePercent = "";
    public double StorageUsage { get => _storageUsage; private set => Set(ref _storageUsage, value); }
    private double _storageUsage;
    public string StorageDownloadText { get => _storageDownload; private set => Set(ref _storageDownload, value); }
    private string _storageDownload = "";
    public string StorageCacheText { get => _storageCache; private set => Set(ref _storageCache, value); }
    private string _storageCache = "";
    public string StorageTotalText { get => _storageTotal; private set => Set(ref _storageTotal, value); }
    private string _storageTotal = "";
    public bool HasCache { get => _hasCache; private set => Set(ref _hasCache, value); }
    private bool _hasCache;
    public string StorageBreakdownText { get => _storageBreakdown; private set => Set(ref _storageBreakdown, value); }
    private string _storageBreakdown = "";
    public string StorageTrashText { get => _storageTrash; private set => Set(ref _storageTrash, value); }
    private string _storageTrash = "";

    public ICommand ShowHomeCommand { get; }
    public ICommand ShowLocalCommand { get; }
    public ICommand ShowMeCommand { get; }
    public ICommand ShowQueueCommand { get; }
    public ICommand ShowStorageCommand { get; }
    public ICommand ShowHistoryCommand { get; }
    public ICommand ClearHistoryCommand { get; }
    public ICommand ClearUnfavoritedCommand { get; }
    public ICommand ToggleHistoryFavoritesCommand { get; }
    public ICommand ClosePreviewCommand { get; }
    public ICommand BackCommand { get; }
    public ICommand ParseCommand { get; }
    public ICommand ClearCommand { get; }
    public ICommand PasteFromClipboardCommand { get; }
    public ICommand SelectTabCommand { get; }
    public ICommand ToggleFormatsCommand { get; }
    public ICommand OpenDownloadDirCommand { get; }
    public ICommand RefreshLocalCommand { get; }
    public ICommand RenameSelectedLocalCommand { get; }
    public ICommand DeleteSelectedLocalCommand { get; }
    public ICommand ClearLocalSelectionCommand { get; }
    public ICommand SelectAllLocalCommand { get; }
    public ICommand ClearFinishedCommand { get; }
    public ICommand ClearUrlCommand { get; }
    public ICommand ClearLocalQueryCommand { get; }
    public ICommand ClearTaskFilterCommand { get; }
    public ICommand ClearTaskQueryCommand { get; }
    public ICommand ClearHistoryQueryCommand { get; }
    public ICommand ToggleTaskFailedOnlyCommand { get; }
    public ICommand PauseAllTasksCommand { get; }
    public ICommand ResumeAllTasksCommand { get; }
    public ICommand ClearDoneTasksCommand { get; }
    public ICommand ClearFailedTasksCommand { get; }
    public ICommand RetryFailedCommand { get; }
    public ICommand RefreshStorageCommand { get; }
    public ICommand ClearCacheCommand { get; }
    public ICommand PickFolderCommand { get; }
    public ICommand ApplyDownloadDirCommand { get; }
    public ICommand ToggleThemeCommand { get; }
    public ICommand SetAmberAccentCommand { get; }
    public ICommand SetPinkAccentCommand { get; }
    public ICommand SetAmberIconCommand { get; }
    public ICommand SetPinkIconCommand { get; }
    public ICommand SetGraphiteIconCommand { get; }
    public ICommand PickCustomIconCommand { get; }
    public ICommand ToggleClassifyCommand { get; }
    public ICommand ToggleClipboardWatchCommand { get; }
    public ICommand ToggleGlobalHotkeyCommand { get; }
    public ICommand ScanDuplicatesCommand { get; }
    public ICommand ShowRulesCommand { get; }
    public ICommand ShowTrashCommand { get; }
    public ICommand ExportM3uCommand { get; }
    public ICommand ImportM3uCommand { get; }
    public ICommand CheckUpdateCommand { get; }
    public ICommand DownloadUpdateCommand { get; }
    public ICommand OpenReleaseCommand { get; }
    public ICommand OpenGiteeCommand { get; }
    public ICommand OpenGithubCommand { get; }
    public ICommand ChangeAvatarCommand { get; }
    public ICommand ResetAvatarCommand { get; }
    public ICommand ShowDownloadSettingsCommand { get; }
    public ICommand ShowAiSettingsCommand { get; }
    public ICommand ShowAutomationCommand { get; }
    public ICommand ExportConfigCommand { get; }
    public ICommand ImportConfigCommand { get; }

    
    private LanService? _lan;
    public ObservableCollection<LanDevice> LanDevices { get; } = [];
    private readonly HashSet<string> _lanKnownDeviceIds = [];
    private bool _lanDevicesSeeded;
    public bool HasNoLanDevices => LanDevices.Count == 0;
    public ObservableCollection<LanFileEntry> LanRemoteFiles { get; } = [];
    public LanDevice? SelectedLanDevice
    {
        get => _selectedLan;
        set
        {
            
            
            if (value is not null && _lan?.IsConnectedTo(value.Id) != true)
            {
                _ = LanConnectAsync(value);
                
                Raise(nameof(SelectedLanDevice));
                return;
            }
            if (!Set(ref _selectedLan, value)) return;
            _lanDirStack.Clear();
            LanFilesVisible = false;
            LanRemoteFiles.Clear();
            LanFilesMessage = "";
            
            LanDevicePageVisible = value is not null && _lan?.IsConnectedTo(value.Id) == true;
            if (LanDevicePageVisible) _ = RefreshLanFilesAsync();
            Raise(nameof(HasSelectedLanDevice));
            Raise(nameof(IsSelectedLanConnected));
            Raise(nameof(CanRemoteControl));
            Raise(nameof(CanLanSync));
            Raise(nameof(SelectedLanMeta));
            Raise(nameof(LanBreadcrumb));
        }
    }
    private LanDevice? _selectedLan;
    public bool HasSelectedLanDevice => _selectedLan is not null;
    
    public bool IsSelectedLanConnected => _selectedLan?.IsConnected == true;
    
    public bool CanRemoteControl => IsSelectedLanConnected;
    
    public bool LanDevicePageVisible
    {
        get => _lanDevicePageVisible;
        private set => Set(ref _lanDevicePageVisible, value);
    }
    private bool _lanDevicePageVisible;
    public string SelectedLanMeta => _selectedLan is null
        ? ""
        : _selectedLan.Ip + " · " + (_selectedLan.IsAndroid ? "手机" : "电脑");
    public string LanLocalIp => _lan?.LocalIp ?? "启动中…";
    public string LanStatus
    {
        get => _lanStatus;
        private set { if (Set(ref _lanStatus, value)) Raise(nameof(HasLanStatus)); }
    }
    private string _lanStatus = "正在发现附近设备…";
    public bool HasLanStatus => !string.IsNullOrEmpty(LanStatus);
    
    public string LanToastText { get => _lanToastText; private set => Set(ref _lanToastText, value); }
    private string _lanToastText = "";
    public bool LanToastVisible { get => _lanToastVisible; private set => Set(ref _lanToastVisible, value); }
    private bool _lanToastVisible;
    private DispatcherTimer? _lanToastTimer;
    
    public string LanHostStatsText { get => _lanHostStatsText; private set => Set(ref _lanHostStatsText, value); }
    private string _lanHostStatsText = "";
    public bool LanHostStatsVisible { get => _lanHostStatsVisible; private set => Set(ref _lanHostStatsVisible, value); }
    private bool _lanHostStatsVisible;
    private DispatcherTimer? _lanStatsTimer;
    public string LanBreadcrumb => _lanDirStack.Count == 0 ? "共享目录" : "共享目录 / " + string.Join(" / ", _lanDirStack);
    private readonly Stack<string> _lanDirStack = new();
    
    public string LanFilesMessage
    {
        get => _lanFilesMessage;
        private set
        {
            if (Set(ref _lanFilesMessage, value)) Raise(nameof(HasLanFilesMessage));
        }
    }
    private string _lanFilesMessage = "";
    public bool HasLanFilesMessage => !string.IsNullOrEmpty(LanFilesMessage);
    
    public bool LanDisconnectConfirmVisible
    {
        get => _lanDisconnectConfirmVisible;
        private set => Set(ref _lanDisconnectConfirmVisible, value);
    }
    private bool _lanDisconnectConfirmVisible;
    
    private bool _lanLocalDisconnect;
    
    private string? _lanConnectedName;
    public bool LanBusy { get => _lanBusy; private set => Set(ref _lanBusy, value); }
    private bool _lanBusy;
    
    public double LanTransferProgress { get => _lanTransferProgress; private set => Set(ref _lanTransferProgress, value); }
    private double _lanTransferProgress;
    public bool LanTransferring { get => _lanTransferring; private set => Set(ref _lanTransferring, value); }
    private bool _lanTransferring;

    
    public bool LanTransferEnabled
    {
        get => _services.Settings.LanTransferEnabled;
        set
        {
            _services.Settings.LanTransferEnabled = value;
            if (_lan is not null) _lan.TransferEnabled = value;
            Raise(nameof(LanTransferEnabled));
            Raise(nameof(LanAnyEnabled));
        }
    }

    public bool LanRemoteEnabled
    {
        get => _services.Settings.LanRemoteEnabled;
        set
        {
            _services.Settings.LanRemoteEnabled = value;
            if (_lan is not null) _lan.RemoteEnabled = value;
            Raise(nameof(LanRemoteEnabled));
            Raise(nameof(LanAnyEnabled));
        }
    }

    public bool LanNotifyAvailable
    {
        get => _services.Settings.LanNotifyAvailable;
        set { _services.Settings.LanNotifyAvailable = value; Raise(nameof(LanNotifyAvailable)); }
    }

    
    public bool LanSyncEnabled
    {
        get => _services.Settings.SyncEnabled;
        set
        {
            _services.Settings.SyncEnabled = value;
            if (!value) LanSyncStatus = "";
            Raise(nameof(LanSyncEnabled));
        }
    }

    public bool LanSyncing
    {
        get => _lanSyncing;
        private set { if (Set(ref _lanSyncing, value)) Raise(nameof(LanSyncing)); }
    }
    private bool _lanSyncing;
    public string LanSyncStatus
    {
        get => _lanSyncStatus;
        private set { if (Set(ref _lanSyncStatus, value)) Raise(nameof(HasLanSyncStatus)); }
    }
    private string _lanSyncStatus = "";
    public bool HasLanSyncStatus => !string.IsNullOrEmpty(LanSyncStatus);
    
    public bool CanLanSync => IsSelectedLanConnected && SelectedLanDevice is { } syncDev
        && !string.Equals(syncDev.Kind, "web", StringComparison.OrdinalIgnoreCase);

    
    
    public string LanQuality
    {
        get => _services.Settings.LanQuality;
        set
        {
            var normalized = VSP.Core.SettingsService.NormalizeLanQuality(value);
            if (normalized == _services.Settings.LanQuality) return;
            _services.Settings.LanQuality = normalized;
            RaiseLanQuality();
            RestartLanStreamForProfileChange();
        }
    }

    private void RaiseLanQuality()
    {
        Raise(nameof(LanQuality));
        Raise(nameof(LanQualityLabel));
        Raise(nameof(LanQuality480));
        Raise(nameof(LanQuality720));
        Raise(nameof(LanQuality1080));
        Raise(nameof(LanQuality2K));
        Raise(nameof(LanQualityLow));
        Raise(nameof(LanQualityMedium));
        Raise(nameof(LanQualityHigh));
        Raise(nameof(LanQualityIndex));
    }

    public string LanQualityLabel => LanQuality switch
    {
        "480p" => "480p",
        "720p" => "720p",
        "2k" => "2K",
        _ => "1080p",
    };

    public bool LanQuality480
    {
        get => LanQuality == "480p";
        set { if (value) LanQuality = "480p"; }
    }

    public bool LanQuality720
    {
        get => LanQuality == "720p";
        set { if (value) LanQuality = "720p"; }
    }

    public bool LanQuality1080
    {
        get => LanQuality == "1080p";
        set { if (value) LanQuality = "1080p"; }
    }

    public bool LanQuality2K
    {
        get => LanQuality == "2k";
        set { if (value) LanQuality = "2k"; }
    }

    
    public bool LanQualityLow
    {
        get => LanQuality == "480p";
        set { if (value) LanQuality = "480p"; }
    }

    public bool LanQualityMedium
    {
        get => LanQuality == "720p";
        set { if (value) LanQuality = "720p"; }
    }

    public bool LanQualityHigh
    {
        get => LanQuality == "1080p";
        set { if (value) LanQuality = "1080p"; }
    }

    
    public int LanQualityIndex
    {
        get => LanQuality switch { "480p" => 0, "720p" => 1, "2k" => 3, _ => 2 };
        set
        {
            if (value is < 0 or > 3) return;
            LanQuality = value switch { 0 => "480p", 1 => "720p", 3 => "2k", _ => "1080p" };
        }
    }

    
    public int LanFps
    {
        get => _services.Settings.LanFps;
        set
        {
            var normalized = value switch
            {
                >= 120 => 120,
                >= 90 => 90,
                >= 60 => 60,
                _ => 30,
            };
            if (normalized == _services.Settings.LanFps) return;
            _services.Settings.LanFps = normalized;
            Raise(nameof(LanFps));
            Raise(nameof(LanFpsLabel));
            Raise(nameof(LanFps30));
            Raise(nameof(LanFps60));
            Raise(nameof(LanFps90));
            Raise(nameof(LanFps120));
            RestartLanStreamForProfileChange();
        }
    }

    public string LanFpsLabel => $"{LanFps}帧";
    public bool LanFps30 { get => LanFps == 30; set { if (value) LanFps = 30; } }
    public bool LanFps60 { get => LanFps == 60; set { if (value) LanFps = 60; } }
    public bool LanFps90 { get => LanFps == 90; set { if (value) LanFps = 90; } }
    public bool LanFps120 { get => LanFps == 120; set { if (value) LanFps = 120; } }

    
    private void RestartLanStreamForProfileChange()
    {
        if (!IsRemoteControlling) return;
        try { _lanStreamCts?.Cancel(); } catch { }
    }

    public bool LanAnyEnabled => LanTransferEnabled || LanRemoteEnabled;
    
    public string LanTextDraft { get => _lanTextDraft; set => Set(ref _lanTextDraft, value ?? ""); }
    private string _lanTextDraft = "";
    
    public bool LanFilesVisible { get => _lanFilesVisible; set { if (Set(ref _lanFilesVisible, value)) { Raise(nameof(LanFileTitle)); Raise(nameof(LanFilesToggleText)); } } }
    private bool _lanFilesVisible;
    public string LanFileTitle => LanFilesVisible ? "收到的文件" : LanBreadcrumb;
    public string LanFilesToggleText => LanFilesVisible ? "收起文件" : "查看文件";
    
    
    public Action<string, string?>? LanNotification;
    
    public Bitmap? LanScreenFrame { get => _lanScreenFrame; private set => Set(ref _lanScreenFrame, value); }
    private Bitmap? _lanScreenFrame;
    
    public int LanStreamFps { get => _lanStreamFps; private set => Set(ref _lanStreamFps, value); }
    private int _lanStreamFps;
    private long _lanFpsWindowStart;
    private int _lanFpsFrames;
    
    private sealed class EncodedLanFrame(byte[] data, int length, bool pooled)
    {
        public byte[] Data { get; } = data;
        public int Length { get; } = length;
        public bool Pooled { get; } = pooled;
    }

    private EncodedLanFrame? _lanLatestFrame;
    private int _lanDecodeBusy;
    
    private readonly object _lanFrameLock = new();
    private Bitmap? _lanPendingFrame;
    private bool _lanFrameUiScheduled;
    
    private sealed class LanH264Unit(byte[] data, int length, bool keyframe)
    {
        public byte[] Data { get; } = data;
        public int Length { get; } = length;
        public bool Keyframe { get; } = keyframe;
    }
    private readonly object _lanH264Lock = new();
    private readonly Queue<LanH264Unit> _lanH264Queue = new();
    private Thread? _lanH264Thread;
    private bool _lanH264Running;
    private bool _lanH264NeedKey;
    private volatile bool _lanH264Fatal;
    private volatile bool _lanH264EverDecoded;
    private int _lanH264Units;
    private int _lanH264Generation;
    public bool IsRemoteControlling { get => _remoteCtl; private set { if (Set(ref _remoteCtl, value)) Raise(nameof(LanControlToggleText)); } }
    private bool _remoteCtl;
    
    public bool LanControlPending { get => _lanControlPending; private set { if (Set(ref _lanControlPending, value)) Raise(nameof(LanControlToggleText)); } }
    private bool _lanControlPending;
    public string LanControlToggleText => IsRemoteControlling || LanControlPending ? "停止远控" : "远程控制";
    public ICommand ShowLanCommand { get; }
    public ICommand SelectLanDeviceCommand { get; }
    public ICommand LanOpenDirCommand { get; }
    public ICommand LanBackDirCommand { get; }
    public ICommand LanDownloadCommand { get; }
    public ICommand LanOpenFileCommand { get; }
    public ICommand LanRevealFileCommand { get; }
    public ICommand LanUploadCommand { get; }
    public ICommand LanSendTextCommand { get; }
    public ICommand LanPasteClipboardCommand { get; }
    public ICommand LanStartControlCommand { get; }
    public ICommand LanToggleControlCommand { get; }
    public ICommand LanStopControlCommand { get; }
    public ICommand LanScreenshotCommand { get; }
    public ICommand LanTapCommand { get; }
    public ICommand LanSwipeCommand { get; }
    public ICommand LanKeyCommand { get; }
    public ICommand OpenLanDevicesCommand { get; }
    public ICommand LanConnectCommand { get; }
    public ICommand LanAcceptPairCommand { get; }
    public ICommand LanRejectPairCommand { get; }
    public ICommand LanAcceptControlCommand { get; }
    public ICommand LanRejectControlCommand { get; }
    public ICommand LanDisconnectCommand { get; }
    public ICommand LanDisconnectRequestCommand { get; }
    public ICommand LanDisconnectConfirmCommand { get; }
    public ICommand LanDisconnectCancelCommand { get; }
    public ICommand LanShowDevicesCommand { get; }
    public ICommand LanBackCommand { get; }
    public ICommand LanShowFilesCommand { get; }
    public ICommand LanToggleFilesCommand { get; }
    public ICommand LanRefreshCommand { get; }
    public ICommand LanSyncCommand { get; }
    public ICommand LanSettingsCommand { get; }
    private CancellationTokenSource? _lanConnectCts;
    private int _lanSyncGeneration;
    private bool _lanSyncFailureToastShown;
    private CancellationTokenSource? _lanControlCts;
    private CancellationTokenSource? _lanStreamCts;
    private string? _lanControlCid;
    
    public LanPairRequest? IncomingPair { get => _incomingPair; private set => Set(ref _incomingPair, value); }
    private LanPairRequest? _incomingPair;
    
    public LanControlRequest? IncomingControl { get => _incomingControl; private set => Set(ref _incomingControl, value); }
    private LanControlRequest? _incomingControl;
    
    public bool LanPairing { get => _lanPairing; private set => Set(ref _lanPairing, value); }
    private bool _lanPairing;
    
    public event Action? RequestOpenLanDevices;
    
    public event Action? RequestLanSettings;
    
    public event Action? RequestPairDialog;
    
    public event Action? RequestControlDialog;
    
    public event Action? RequestCloseControlDialog;

    public bool IsHome => _page == 0;
    public bool IsLocal => _page == 1;
    public bool IsMePage => _page == 2;
    public bool IsQueuePage => _page == 3;
    public bool IsStoragePage => _page == 4;
    public bool IsPreviewPage => _page == 5;
    public bool IsLanPage => _page == 6;
    public bool IsMeNav => _page >= 2 && _page != 5;
    private int _page;
    private int _returnPage;
    private Views.PreviewViewModel? _preview;
    public Views.PreviewViewModel? Preview { get => _preview; private set => Set(ref _preview, value); }
    public bool IsPlayerFullScreen
    {
        get => _isPlayerFullScreen;
        private set { if (Set(ref _isPlayerFullScreen, value)) Raise(nameof(IsPageFullScreen)); }
    }
    private bool _isPlayerFullScreen;

    
    public bool IsLanFullScreen
    {
        get => _isLanFullScreen;
        set { if (Set(ref _isLanFullScreen, value)) Raise(nameof(IsPageFullScreen)); }
    }
    private bool _isLanFullScreen;

    public bool IsPageFullScreen => IsPlayerFullScreen || IsLanFullScreen;

    public MainViewModel(AppServices services)
    {
        _services = services;
        ShowHomeCommand = new RelayCommand(() => Go(0));
        ShowLocalCommand = new RelayCommand(() => { Go(1); RefreshLocal(); });
        ShowMeCommand = new RelayCommand(() => { Go(2); RefreshLocal(); RefreshStorage(); });
        ShowQueueCommand = new RelayCommand(() => { Go(3); RefreshLocal(); });
        ShowStorageCommand = new RelayCommand(() => { Go(4); RefreshLocal(); RefreshStorage(); });
        ShowHistoryCommand = new RelayCommand(ShowHistory);
        ClearHistoryCommand = new RelayCommand(ClearHistory);
        ClearUnfavoritedCommand = new RelayCommand(ClearUnfavoritedHistory);
        ToggleHistoryFavoritesCommand = new RelayCommand(() => HistoryFavoritesOnly = !HistoryFavoritesOnly);
        ClosePreviewCommand = new RelayCommand(ClosePreview);
        BackCommand = new RelayCommand(() => Go(2));
        ParseCommand = new RelayCommand(() => _ = ParseAsync());
        ClearCommand = new RelayCommand(Clear);
        PasteFromClipboardCommand = new RelayCommand(() => _ = PasteFromClipboardAsync());
        SelectTabCommand = new RelayCommand(p => { if (int.TryParse(p?.ToString(), out var tab)) SelectedTab = tab; });
        ToggleFormatsCommand = new RelayCommand(() => IsFormatExpanded = !IsFormatExpanded);
        SaveAllImagesCommand = new RelayCommand(DownloadAllImages);
        DownloadAudioCommand = new RelayCommand(DownloadAudio);
        DownloadPlaylistCommand = new RelayCommand(() => _ = DownloadPlaylistAsync());
        PlayPlaylistCommand = new RelayCommand(() => _ = PlayPlaylistAsync());
        DownloadDanmakuCommand = new RelayCommand(() => _ = DownloadDanmakuAsync());
        DownloadSubtitlesCommand = new RelayCommand(() => _ = DownloadSubtitlesAsync());
        DownloadRecordCommand = new RelayCommand(DownloadRecord);
        OpenDownloadDirCommand = new RelayCommand(() => LocalLibrary.OpenFolder(DownloadDir));
        RefreshLocalCommand = new RelayCommand(RefreshLocal);
        RenameSelectedLocalCommand = new RelayCommand(() => _ = BatchRenameLocalAsync());
        DeleteSelectedLocalCommand = new RelayCommand(() => _ = BatchDeleteLocalAsync());
        ClearLocalSelectionCommand = new RelayCommand(ClearLocalSelection);
        SelectAllLocalCommand = new RelayCommand(SelectAllLocal);
        ClearFinishedCommand = new RelayCommand(() => { _services.Downloads.ClearFinished(); RebuildTasks(); });
        ClearUrlCommand = new RelayCommand(() => { Url = ""; });
        ClearLocalQueryCommand = new RelayCommand(() => { LocalQuery = ""; });
        ClearTaskFilterCommand = new RelayCommand(() =>
        {
            _taskQuery = ""; _taskFailedOnly = false;
            Raise(nameof(TaskQuery)); Raise(nameof(TaskFailedOnly));
            RebuildTaskView();
        });
        ClearTaskQueryCommand = new RelayCommand(() => TaskQuery = "");
        ClearHistoryQueryCommand = new RelayCommand(() => HistoryQuery = "");
        ToggleTaskFailedOnlyCommand = new RelayCommand(() => TaskFailedOnly = !TaskFailedOnly);
        PauseAllTasksCommand = new RelayCommand(PauseAllTasks);
        ResumeAllTasksCommand = new RelayCommand(ResumeAllTasks);
        ClearDoneTasksCommand = new RelayCommand(() => _ = ClearDoneTasksAsync());
        ClearFailedTasksCommand = new RelayCommand(() => _ = ClearFailedTasksAsync());
        RetryFailedCommand = new RelayCommand(RetryFailedTasks);
        RefreshStorageCommand = new RelayCommand(RefreshStorage);
        ClearCacheCommand = new RelayCommand(ClearCache);
        PickFolderCommand = new RelayCommand(() => _ = PickFolderAsync());
        ApplyDownloadDirCommand = new RelayCommand(() => { Directory.CreateDirectory(DownloadDir); RefreshLocal(); Status = "下载目录已更新"; });
        ToggleThemeCommand = new RelayCommand(ToggleTheme);
        SetAmberAccentCommand = new RelayCommand(() => SetAccentTheme("amber"));
        SetPinkAccentCommand = new RelayCommand(() => SetAccentTheme("pink"));
        SetAmberIconCommand = new RelayCommand(() => SetAppIcon("amber"));
        SetPinkIconCommand = new RelayCommand(() => SetAppIcon("pink"));
        SetGraphiteIconCommand = new RelayCommand(() => SetAppIcon("graphite"));
        PickCustomIconCommand = new RelayCommand(() => _ = PickCustomIconAsync());
        ToggleClassifyCommand = new RelayCommand(() => ClassifyAfterDownload = !ClassifyAfterDownload);
        ToggleClipboardWatchCommand = new RelayCommand(() => ClipboardWatch = !ClipboardWatch);
        ToggleGlobalHotkeyCommand = new RelayCommand(() => GlobalHotkey = !GlobalHotkey);
        ScanDuplicatesCommand = new RelayCommand(() => _ = ScanDuplicatesAsync());
        ShowRulesCommand = new RelayCommand(() => _ = ShowRulesAsync());
        ShowTrashCommand = new RelayCommand(() => _ = ShowTrashAsync());
        ExportM3uCommand = new RelayCommand(() => _ = ExportM3uAsync());
        ImportM3uCommand = new RelayCommand(() => _ = ImportM3uAsync());
        CheckUpdateCommand = new RelayCommand(() => _ = CheckUpdateAsync());
        DownloadUpdateCommand = new RelayCommand(() => _ = DownloadUpdateAsync());
        OpenReleaseCommand = new RelayCommand(() => LocalLibrary.OpenUrl(UpdateService.PageUrl));
        OpenGiteeCommand = new RelayCommand(() => LocalLibrary.OpenUrl("https://gitee.com/tang-rongqiang/VSP"));
        OpenGithubCommand = new RelayCommand(() => LocalLibrary.OpenUrl("https://github.com/tang536/VSP-"));
        ChangeAvatarCommand = new RelayCommand(() => _ = ChangeAvatarAsync());
        ResetAvatarCommand = new RelayCommand(ResetAvatar);
        ShowDownloadSettingsCommand = new RelayCommand(() => _ = ShowDownloadSettingsAsync());
        ShowAiSettingsCommand = new RelayCommand(() => _ = ShowAiSettingsAsync());
        ShowAutomationCommand = new RelayCommand(() => _ = ShowAutomationAsync());
        ExportConfigCommand = new RelayCommand(() => _ = ExportConfigAsync());
        ImportConfigCommand = new RelayCommand(() => _ = ImportConfigAsync());
        LoadAvatar();

        
        ShowLanCommand = new RelayCommand(() => { Go(6); RefreshLanDevices(); });
        SelectLanDeviceCommand = new RelayCommand(p => { if (p is LanDevice d) SelectedLanDevice = d; });
        LanOpenDirCommand = new RelayCommand(p => { if (p is LanFileEntry e && e.IsDir) { _lanDirStack.Push(DecodeLan(e.Path)!); _ = RefreshLanFilesAsync(); Raise(nameof(LanBreadcrumb)); } });
        LanBackDirCommand = new RelayCommand(() => { if (_lanDirStack.Count > 0) { _lanDirStack.Pop(); _ = RefreshLanFilesAsync(); Raise(nameof(LanBreadcrumb)); } });
        LanDownloadCommand = new RelayCommand(p => { if (p is LanFileEntry e && !e.IsDir) _ = DownloadLanAsync(e); });
        LanOpenFileCommand = new RelayCommand(p => OpenLanFile(p as LanFileEntry));
        LanRevealFileCommand = new RelayCommand(p => RevealLanFile(p as LanFileEntry));
        LanUploadCommand = new RelayCommand(() => _ = UploadLanAsync());
        LanSendTextCommand = new RelayCommand(() => _ = SendLanTextAsync(LanTextDraft));
        LanPasteClipboardCommand = new RelayCommand(() => _ = PasteClipboardToLanDraftAsync());
        LanStartControlCommand = new RelayCommand(() => _ = StartLanControlAsync());
        LanToggleControlCommand = new RelayCommand(() =>
        {
            if (IsRemoteControlling || LanControlPending) StopLanControl();
            else _ = StartLanControlAsync();
        });
        LanStopControlCommand = new RelayCommand(StopLanControl);
        LanScreenshotCommand = new RelayCommand(SaveLanScreenshot);
        LanTapCommand = new RelayCommand(p => _ = LanTapAsync(p));
        LanSwipeCommand = new RelayCommand(p => _ = LanSwipeAsync(p));
        LanKeyCommand = new RelayCommand(p => _ = LanSendKeyAsync(p?.ToString() ?? ""));
        OpenLanDevicesCommand = new RelayCommand(() => RequestOpenLanDevices?.Invoke());
        LanConnectCommand = new RelayCommand(p => { if (p is LanDevice d) _ = LanConnectAsync(d); });
        LanAcceptPairCommand = new RelayCommand(() => DecideIncomingPair(true));
        LanRejectPairCommand = new RelayCommand(() => DecideIncomingPair(false));
        LanAcceptControlCommand = new RelayCommand(() => DecideIncomingControl(true));
        LanRejectControlCommand = new RelayCommand(() => DecideIncomingControl(false));
        LanDisconnectCommand = new RelayCommand(DisconnectLan);
        LanDisconnectRequestCommand = new RelayCommand(RequestDisconnectLan);
        LanDisconnectConfirmCommand = new RelayCommand(() =>
        {
            LanDisconnectConfirmVisible = false;
            DisconnectLan();
        });
        LanDisconnectCancelCommand = new RelayCommand(() => LanDisconnectConfirmVisible = false);
        LanShowDevicesCommand = new RelayCommand(ShowLanDevicesPage);
        LanBackCommand = new RelayCommand(() =>
        {
            
            if (IsRemoteControlling || LanControlPending) { StopLanControl(); return; }
            ShowLanDevicesPage();
        });
        LanShowFilesCommand = new RelayCommand(() => { StopLanControl(); SelectedLanDevice ??= _lan?.ConnectedPeer; LoadReceivedFiles(); LanFilesVisible = true; });
        LanToggleFilesCommand = new RelayCommand(() =>
        {
            if (_lan?.IsConnectedTo(SelectedLanDevice?.Id ?? "") != true)
            {
                LanStatus = "请先连接设备，再查看对方文件";
                return;
            }
            if (LanFilesVisible) { LanFilesVisible = false; return; }
            StopLanControl();
            SelectedLanDevice ??= _lan.ConnectedPeer;
            LoadReceivedFiles();
            LanFilesVisible = true;
        });
        LanRefreshCommand = new RelayCommand(() => RefreshLanDevices());
        LanSyncCommand = new RelayCommand(() => _ = SyncLanAsync(SelectedLanDevice ?? _lan?.ConnectedPeer, true));
        LanSettingsCommand = new RelayCommand(() => RequestLanSettings?.Invoke());
        StartLan();

        _services.Downloads.Tasks.CollectionChanged += (_, _) =>
        {
            RebuildTasks();
            FormatTasksChanged?.Invoke();
            Raise(nameof(HasNoTasks));
        Raise(nameof(HasAnyTask));
            Raise(nameof(TaskSummary));
        };
        _services.Automation.Changed += () => Dispatch(() => Raise(nameof(AutomationSummary)));
        RebuildTasks();
        RebuildRecent();
        RebuildHistory();
        RefreshLocal();
        RefreshStorage();
        if (!_services.Engine.IsReady) Status = "失败：解析引擎缺失，请先重新安装本程序";
    }

    private void Clear()
    {
        Url = ""; Status = ""; _result = null; CoverImage = null;
        foreach (var old in CurrentFormats) old.Dispose();
        CurrentFormats.Clear();
        OtherFormats.Clear();
        ResultChapters.Clear();
        _splitChapters = false; _clipStart = ""; _clipEnd = "";
        RecommendedFormat = null;
        _formatExpanded = false;
        Raise(nameof(HasResult)); Raise(nameof(ShowHomeEmpty)); RaiseTabs(); Raise(nameof(FormatCountText));
        Raise(nameof(HasMoreFormats)); Raise(nameof(FormatMoreText)); Raise(nameof(IsFormatExpanded));
        Raise(nameof(CanDownloadAudio)); Raise(nameof(HasPlaylist)); Raise(nameof(CanFetchSubtitles));
        Raise(nameof(CanFetchDanmaku)); Raise(nameof(HasParseActions)); Raise(nameof(CanRecordLive));
        Raise(nameof(CanClipDownload)); Raise(nameof(HasResultChapters));
        Raise(nameof(ResultChapterSummary)); Raise(nameof(ClipOptionsHint));
        Raise(nameof(SplitChapters)); Raise(nameof(ClipStart)); Raise(nameof(ClipEnd));
    }

    private async Task PasteFromClipboardAsync()
    {
        var text = await ReadClipboardTextAsync();
        var url = UrlExtractor.FirstHttpUrl(text);
        if (string.IsNullOrEmpty(url))
        {
            Status = "失败：剪贴板里没有可识别的链接";
            return;
        }
        Url = url;
        Status = "已从剪贴板填入链接，点「解析」开始";
    }

    private void Go(int page)
    {
        if (_page == 6 && page != 6 && (IsRemoteControlling || LanControlPending))
            StopLanControl();
        if (_page == 5 && page != 5) DisposePreview();
        _page = page;
        Raise(nameof(IsHome)); Raise(nameof(IsLocal)); Raise(nameof(IsMePage));
        Raise(nameof(IsQueuePage)); Raise(nameof(IsStoragePage)); Raise(nameof(IsMeNav));
        Raise(nameof(IsPreviewPage)); Raise(nameof(IsLanPage));
    }

    private void RaiseTabs()
    {
        Raise(nameof(IsVideoTab)); Raise(nameof(IsAudioTab)); Raise(nameof(IsImageTab));
        Raise(nameof(VideoTabLabel)); Raise(nameof(AudioTabLabel)); Raise(nameof(ImageTabLabel));
        Raise(nameof(CanSaveAllImages));
    }

    public DownloadTaskInfo? TaskFor(MediaFormat format) =>
        _formatTasks.TryGetValue(format, out var id)
            ? _services.Downloads.Tasks.FirstOrDefault(t => t.TaskId == id)
            : null;

    
    
    
    
    private static string ExtractUrl(string raw)
    {
        if (string.IsNullOrWhiteSpace(raw)) return "";
        var text = raw.Trim();
        var m = System.Text.RegularExpressions.Regex.Match(text,
            @"https?://[^\s\u4e00-\u9fa5，。！？、；：""''（）【】]+",
            System.Text.RegularExpressions.RegexOptions.IgnoreCase);
        if (m.Success) return m.Value;
        var m2 = System.Text.RegularExpressions.Regex.Match(text,
            @"(?:[a-zA-Z0-9-]+\.)+[a-zA-Z]{2,}(?:/[^\s\u4e00-\u9fa5，。！？、；：]*)?");
        if (m2.Success) return m2.Value;
        return text.Split(' ', '\r', '\n')[0];
    }

    
    private static List<string> ExtractUrls(string raw)
    {
        var list = new List<string>();
        if (string.IsNullOrWhiteSpace(raw)) return list;
        foreach (System.Text.RegularExpressions.Match m in System.Text.RegularExpressions.Regex.Matches(
            raw, @"https?://[^\s\u4e00-\u9fa5，。！？、；：""''（）【】]+",
            System.Text.RegularExpressions.RegexOptions.IgnoreCase))
        {
            var u = m.Value;
            if (!list.Contains(u)) list.Add(u);
        }
        return list;
    }

    private async Task ParseAsync()
    {
        var urls = ExtractUrls(Url);
        if (urls.Count > 1)
        {
            await BatchParseAsync(urls);
            return;
        }
        var target = ExtractUrl(Url);
        if (string.IsNullOrWhiteSpace(target)) { Status = "失败：请先粘贴链接"; return; }
        if (IsBusy) return;
        IsBusy = true;
        Status = "正在解析…";
        try
        {
            var json = await _services.Engine.ParseAsync(target.Trim(), CancellationToken.None,
                _services.Settings.ParseTtlSeconds,
                _services.Settings.ProxyUrl, _services.Settings.CookieFile);
            var result = ParseResult.Parse(json);
            if (result.IsEmpty)
            {
                Status = "失败：" + (string.IsNullOrEmpty(result.Error) ? "没有找到可下载的音视频" : result.Error);
                return;
            }
            Url = target;
            ApplyResult(result);
        }
        catch (Exception ex)
        {
            Status = "失败：" + ex.Message;
        }
        finally { IsBusy = false; }
    }

    
    
    
    
    private async Task BatchParseAsync(List<string> urls)
    {
        if (IsBusy) return;
        var targets = urls.Take(12).ToList();
        IsBusy = true;
        int ok = 0, failed = 0;
        string firstError = "";
        try
        {
            for (int i = 0; i < targets.Count; i++)
            {
                Status = $"批量解析 {i + 1}/{targets.Count}…（已加入 {ok} 个任务）";
                try
                {
                    var json = await _services.Engine.ParseAsync(targets[i], CancellationToken.None,
                        _services.Settings.ParseTtlSeconds,
                        _services.Settings.ProxyUrl, _services.Settings.CookieFile);
                    var result = ParseResult.Parse(json);
                    if (result.IsEmpty)
                        throw new Exception(string.IsNullOrEmpty(result.Error)
                            ? "没有找到可下载内容" : result.Error);
                    var formats = BatchFormats(result);
                    if (formats.Count == 0) throw new Exception("没有可下载内容");
                    foreach (var format in formats)
                    {
                        var title = string.IsNullOrWhiteSpace(result.Title) ? targets[i] : result.Title;
                        if (format.IsImage && !string.IsNullOrWhiteSpace(format.Quality)
                            && !string.Equals(format.Quality, "封面", StringComparison.Ordinal))
                            title += " " + format.Quality;
                        var req = new DownloadRequest(targets[i], format.FormatId, format.Url,
                            MediaUtil.SafeFileName(title),
                            format.IsImage ? "image" : "video", DownloadDir,
                            result.Id, result.Uploader, result.Source);
                        _services.Downloads.Start(req);
                        ok++;
                    }
                }
                catch (Exception ex)
                {
                    failed++;
                    if (firstError.Length == 0) firstError = ex.Message;
                }
            }
        }
        finally
        {
            IsBusy = false;
            RebuildTasks();
            FormatTasksChanged?.Invoke();
            Status = $"批量完成：加入 {ok} 个任务" + (failed > 0 ? $"，{failed} 条失败" : "")
                     + (failed > 0 ? $"（{firstError}）" : "");
        }
    }

    private static List<MediaFormat> BatchFormats(ParseResult result)
    {
        if (result.Videos.Count > 0) return [result.Videos[0]];
        if (result.Audios.Count > 0) return [result.Audios[0]];
        var images = result.Images.Where(i =>
            i.Url.StartsWith("http", StringComparison.OrdinalIgnoreCase)).ToList();
        var gallery = images.Where(i => !string.Equals(i.Quality, "封面", StringComparison.Ordinal))
                            .ToList();
        return gallery.Count > 0 ? gallery : images;
    }

    internal void ApplyResult(ParseResult result)
    {
        _result = result;
        _formatTasks.Clear();
        ResultChapters.Clear();
        foreach (var chapter in result.Chapters) ResultChapters.Add(chapter);
        if (ResultChapters.Count == 0)
        {
            _splitChapters = false;
            Raise(nameof(SplitChapters));
        }
        _services.Settings.AddRecent(Url.Trim(), result.Title, result.Uploader, result.Source);
        RebuildRecent();
        RebuildHistory();
        Status = $"解析完成：{result.Videos.Count} 个视频 / {result.Audios.Count} 个音频 / {result.Images.Count} 张图片";
        Raise(nameof(HasResult)); Raise(nameof(ShowHomeEmpty)); Raise(nameof(ResultTitle)); Raise(nameof(ResultMeta));
        Raise(nameof(ResultUploader)); Raise(nameof(HasUploader)); Raise(nameof(ResultDurationText));
        Raise(nameof(HasDuration)); Raise(nameof(ResultDescription)); Raise(nameof(HasDescription));
        Raise(nameof(CanDownloadAudio)); Raise(nameof(HasPlaylist)); Raise(nameof(CanFetchSubtitles));
        Raise(nameof(CanFetchDanmaku)); Raise(nameof(HasParseActions)); Raise(nameof(CanRecordLive));
        Raise(nameof(HasResultChapters)); Raise(nameof(ResultChapterSummary));
        Raise(nameof(ClipOptionsHint)); Raise(nameof(CanClipDownload));
        
        
        _selectedTab = result.Videos.Count > 0 ? 0 : result.Audios.Count > 0 ? 1 : 2;
        RefreshFormats();
        RaiseTabs();
        _ = LoadCoverAsync(result.Thumbnail);
    }

    private async Task LoadCoverAsync(string url)
    {
        CoverImage = null;
        if (string.IsNullOrWhiteSpace(url)) return;
        try
        {
            using var req = new HttpRequestMessage(HttpMethod.Get, url);
            RefererPolicy.Apply(req, url);
            using var resp = await _http.SendAsync(req);
            if (!resp.IsSuccessStatusCode) return;
            await using var ms = new MemoryStream();
            await (await resp.Content.ReadAsStreamAsync()).CopyToAsync(ms);
            ms.Position = 0;
            CoverImage = new Bitmap(ms);
        }
        catch { }
    }

    private void RefreshFormats()
    {
        foreach (var old in CurrentFormats) old.Dispose();
        CurrentFormats.Clear();
        OtherFormats.Clear();
        RecommendedFormat = null;
        var list = SelectedTab switch
        {
            0 => _result?.Videos,
            1 => _result?.Audios,
            _ => _result?.Images,
        };
        if (list is not null)
            foreach (var format in list) CurrentFormats.Add(new FormatItemViewModel(this, format));
        RecommendedFormat = CurrentFormats.FirstOrDefault();
        foreach (var item in CurrentFormats.Skip(1)) OtherFormats.Add(item);
        _formatExpanded = false;
        Raise(nameof(FormatCountText));
        Raise(nameof(HasMoreFormats));
        Raise(nameof(FormatMoreText));
        Raise(nameof(IsFormatExpanded));
        Raise(nameof(CanClipDownload));
        Raise(nameof(ClipOptionsHint));
    }

    public bool Download(MediaFormat format)
    {
        var baseTitle = string.IsNullOrWhiteSpace(_result?.Title) ? format.FormatId : _result.Title;
        
        if (format.IsImage && !string.IsNullOrWhiteSpace(format.Quality))
            baseTitle += " " + format.Quality;
        var title = MediaUtil.SafeFileName(baseTitle);
        if (!TryBuildClipOptions(format, out var startSec, out var endSec, out var split,
                out var chapters, out var clipError))
        {
            Status = "失败：" + clipError;
            return false;
        }
        var req = new DownloadRequest(_result?.WebpageUrl ?? Url, format.FormatId, format.Url, title,
                                      format.IsImage ? "image" : "video", DownloadDir,
                                      _result?.Id ?? "", _result?.Uploader ?? "", _result?.Source ?? "",
                                      "", startSec, endSec, split, chapters);
        if (_services.Downloads.Tasks.Any(t =>
                (t.Status == "running" || t.Status == "paused")
                && string.Equals(t.Url, req.Url, StringComparison.OrdinalIgnoreCase)
                && string.Equals(t.FormatId, req.FormatId, StringComparison.OrdinalIgnoreCase)))
            return false;
        var task = _services.Downloads.Start(req);
        _formatTasks[format] = task.TaskId;
        Status = "已加入下载队列：" + title + (split ? "（按章节拆分）" :
            startSec.HasValue || endSec.HasValue ? "（片段裁剪）" : "");
        RebuildTasks();
        FormatTasksChanged?.Invoke();
        if (!format.IsImage && _result is not null && _services.Settings.AutoSubtitles
            && _result.Subtitles.Count > 0)
            _ = AutoDownloadSubtitleAsync(format);
        return true;
    }

    
    public void DownloadAllImages()
    {
        if (_result is null) return;
        var images = _result.Images
            .Where(i => i.Url.StartsWith("http", StringComparison.OrdinalIgnoreCase))
            .ToList();
        var picked = images.Where(i => !string.Equals(i.Quality, "封面", StringComparison.Ordinal))
                           .ToList();
        if (picked.Count == 0) picked = images;
        if (picked.Count == 0) { Status = "没有可保存的图片"; return; }
        int added = 0, duplicate = 0;
        foreach (var format in picked)
        {
            if (Download(format)) added++;
            else duplicate++;
        }
        Status = duplicate == 0
            ? $"已加入 {added} 张图片 · 可在下载队列查看"
            : $"已加入 {added} 张图片" + (duplicate > 0 ? $"，{duplicate} 张已在队列" : "");
        Raise(nameof(CanSaveAllImages));
    }

    private bool HasActiveTask(string url, string formatId) =>
        _services.Downloads.Tasks.Any(t =>
            (t.Status is "queued" or "running" or "paused") &&
            string.Equals(t.Url, url, StringComparison.OrdinalIgnoreCase) &&
            string.Equals(t.FormatId, formatId, StringComparison.OrdinalIgnoreCase));

    
    public void DownloadAudio()
    {
        if (_result is null) return;
        var pageUrl = string.IsNullOrWhiteSpace(_result.WebpageUrl) ? Url : _result.WebpageUrl;
        if (HasActiveTask(pageUrl, "audio:best")) { Status = "这条音频已在下载队列"; return; }
        var baseTitle = string.IsNullOrWhiteSpace(_result.Title) ? "音频" : _result.Title;
        var title = MediaUtil.SafeFileName(baseTitle + " 音频");
        _services.Downloads.Start(new DownloadRequest(
            pageUrl, "audio:best", "", title, "audio", DownloadDir,
            _result.Id, _result.Uploader, _result.Source));
        Status = "已加入音频下载：" + title;
        RebuildTasks();
    }

    
    public void DownloadRecord()
    {
        if (!CanRecordLive) return;
        var pageUrl = _result is not null && !string.IsNullOrWhiteSpace(_result.WebpageUrl)
            ? _result.WebpageUrl : Url;
        if (HasActiveTask(pageUrl, "record")) { Status = "这条直播已在录制队列"; return; }
        var baseTitle = _result is not null && !string.IsNullOrWhiteSpace(_result.Title)
            ? _result.Title : "直播";
        var title = MediaUtil.SafeFileName(baseTitle + " 直播录制");
        _services.Downloads.Start(new DownloadRequest(
            pageUrl, "record", "", title, "record", DownloadDir,
            _result?.Id ?? "", _result?.Uploader ?? "", _result?.Source ?? "live"));
        Status = "已开始录制直播：" + title;
        RebuildTasks();
    }

    
    private async Task DownloadPlaylistAsync()
    {
        if (_result is null) return;
        var pageUrl = string.IsNullOrWhiteSpace(_result.WebpageUrl) ? Url : _result.WebpageUrl;
        var page = await FetchPlaylistPageAsync(pageUrl);
        if (page is null) return;
        if (page.Items.Count <= 1 && !page.HasMore)
        {
            Status = "这条链接没有合集，直接下载当前视频即可";
            return;
        }
        if (MainWindowOrNull() is not { } owner) return;
        PlaylistPageLoader loader = (offset, cursor) =>
            FetchPlaylistPageAsync(pageUrl, offset, cursor, silent: true);
        var picker = new PlaylistWindow(page.Items, false, page.Channel, page.HasMore, page.NextCursor, loader);
        var picked = await picker.ShowDialog<List<(string Url, string Title)>?>(owner);
        if (picked is null) { Status = "已取消"; return; }
        if (picked.Count == 0) { Status = "未选择任何合集条目"; return; }

        int added = 0, duplicate = 0;
        foreach (var (u, t) in picked.Take(200))
        {
            if (HasActiveTask(u, "best")) { duplicate++; continue; }
            var title = MediaUtil.SafeFileName(string.IsNullOrWhiteSpace(t) ? "合集条目" : t);
            _services.Downloads.Start(new DownloadRequest(
                u, "best", "", title, "video", DownloadDir, "", "", "playlist"));
            added++;
        }
        Status = $"已加入 {added} 个合集条目" + (duplicate > 0 ? $"，{duplicate} 个已在队列" : "");
        RebuildTasks();
    }

    
    private async Task PlayPlaylistAsync()
    {
        if (_result is null) return;
        var pageUrl = string.IsNullOrWhiteSpace(_result.WebpageUrl) ? Url : _result.WebpageUrl;
        var page = await FetchPlaylistPageAsync(pageUrl);
        if (page is null) return;
        if (page.Items.Count == 0 && !page.HasMore)
        {
            Status = "这条链接没有合集条目";
            return;
        }
        if (MainWindowOrNull() is not { } owner) return;
        PlaylistPageLoader loader = (offset, cursor) =>
            FetchPlaylistPageAsync(pageUrl, offset, cursor, silent: true);
        var picker = new PlaylistWindow(page.Items, true, page.Channel, page.HasMore, page.NextCursor, loader);
        var picked = await picker.ShowDialog<List<(string Url, string Title)>?>(owner);
        if (picked is null) { Status = "已取消"; return; }
        if (picked.Count == 0) { Status = "未选择任何合集条目"; return; }
        Status = "正在准备播放合集…";
        var queue = picked.Take(200).Select(BuildPlaylistQueueItem).ToList();
        await ShowPreviewQueueAsync(queue, 0);
    }

    private async Task<PlaylistPageData?> FetchPlaylistPageAsync(
        string pageUrl, int offset = 0, string cursor = "", bool silent = false)
    {
        if (!silent) Status = "正在读取合集…";
        try
        {
            var json = await _services.Engine.PlaylistAsync(
                pageUrl, CancellationToken.None, 200,
                _services.Settings.ProxyUrl, _services.Settings.CookieFile,
                Math.Max(0, offset), cursor ?? "");
            using var doc = System.Text.Json.JsonDocument.Parse(json);
            var root = doc.RootElement;
            if (root.TryGetProperty("status", out var state) && state.GetString() == "error")
                throw new Exception(root.TryGetProperty("error", out var err) ? err.GetString() : "读取失败");
            var items = new List<PlaylistRowData>();
            if (root.TryGetProperty("items", out var arr) && arr.ValueKind == System.Text.Json.JsonValueKind.Array)
            {
                foreach (var item in arr.EnumerateArray())
                {
                    var u = item.TryGetProperty("url", out var uv) ? uv.GetString() ?? "" : "";
                    var t = item.TryGetProperty("title", out var tv) ? tv.GetString() ?? "" : "";
                    var src = item.TryGetProperty("source", out var sv) ? sv.GetString() ?? "" : "";
                    var duration = 0;
                    if (item.TryGetProperty("duration", out var dv))
                    {
                        if (dv.ValueKind == System.Text.Json.JsonValueKind.Number && dv.TryGetInt32(out var di)) duration = di;
                        else if (dv.ValueKind == System.Text.Json.JsonValueKind.String && int.TryParse(dv.GetString(), out var ds)) duration = ds;
                    }
                    var liveReplay = item.TryGetProperty("liveReplay", out var lv) &&
                        (lv.ValueKind == System.Text.Json.JsonValueKind.True ||
                         (lv.ValueKind == System.Text.Json.JsonValueKind.Number && lv.TryGetInt32(out var li) && li != 0));
                    if (!string.IsNullOrWhiteSpace(u))
                        items.Add(new PlaylistRowData(u, t, Math.Max(0, duration), src, liveReplay));
                }
            }
            PlaylistChannelData? channel = null;
            if (root.TryGetProperty("channel", out var ch) && ch.ValueKind == System.Text.Json.JsonValueKind.Object)
            {
                string S(string key) => ch.TryGetProperty(key, out var v) && v.ValueKind == System.Text.Json.JsonValueKind.String
                    ? v.GetString() ?? "" : "";
                var total = 0;
                if (ch.TryGetProperty("total", out var tv2))
                {
                    if (tv2.ValueKind == System.Text.Json.JsonValueKind.Number && tv2.TryGetInt32(out var ti)) total = ti;
                    else if (tv2.ValueKind == System.Text.Json.JsonValueKind.String && int.TryParse(tv2.GetString(), out var ts)) total = ts;
                }
                var chTitle = S("title");
                var chUploader = S("uploader");
                var chAvatar = S("avatar");
                var chSource = S("source");
                if (!string.IsNullOrWhiteSpace(chTitle) || !string.IsNullOrWhiteSpace(chUploader)
                    || !string.IsNullOrWhiteSpace(chAvatar) || total > 0)
                {
                    channel = new PlaylistChannelData(chTitle, chUploader, chAvatar, total, chSource, false, "");
                }
            }
            var hasMore = root.TryGetProperty("hasMore", out var hm) &&
                (hm.ValueKind == System.Text.Json.JsonValueKind.True ||
                 (hm.ValueKind == System.Text.Json.JsonValueKind.Number && hm.TryGetInt32(out var hi) && hi != 0));
            var nextCursor = root.TryGetProperty("nextCursor", out var nc) && nc.ValueKind == System.Text.Json.JsonValueKind.String
                ? nc.GetString() ?? "" : "";
            return new PlaylistPageData(items, channel, hasMore, nextCursor);
        }
        catch (Exception ex)
        {
            if (!silent) Status = "合集读取失败：" + ex.Message;
            return null;
        }
    }

    private PreviewQueueItem BuildPlaylistQueueItem((string Url, string Title) entry)
    {
        var url = entry.Url;
        var title = string.IsNullOrWhiteSpace(entry.Title) ? url : entry.Title;
        return new PreviewQueueItem(title, async ct =>
        {
            var json = await _services.Engine.PreviewInfoAsync(url, "", "", true, ct,
                _services.Settings.ProxyUrl, _services.Settings.CookieFile);
            using var doc = System.Text.Json.JsonDocument.Parse(json);
            var root = doc.RootElement;
            var direct = root.TryGetProperty("url", out var uv) ? uv.GetString() ?? "" : "";
            var audio = root.TryGetProperty("audioUrl", out var av) ? av.GetString() ?? "" : "";
            var ext = root.TryGetProperty("ext", out var ev) ? ev.GetString() ?? "" : "";
            var error = root.TryGetProperty("error", out var er) ? er.GetString() ?? "" : "";
            if (!string.IsNullOrWhiteSpace(error)) throw new Exception(error);
            if (string.IsNullOrWhiteSpace(direct)) throw new Exception("没有可播放地址");
            var referer = RefererPolicy.For(direct);
            if (string.IsNullOrEmpty(referer)) referer = url;
            var local = _services.Preview.Register(direct, referer);
            var localAudio = "";
            if (!string.IsNullOrWhiteSpace(audio) &&
                !string.Equals(audio, direct, StringComparison.OrdinalIgnoreCase))
                localAudio = _services.Preview.Register(audio, referer);
            var isAudio = MediaUtil.IsAudio(direct) || MediaUtil.IsAudio("x." + ext);
            return new PreviewRequest(title, local, false, isAudio, "", url, localAudio, url);
        });
    }

    private async Task DownloadDanmakuAsync()
    {
        if (_result is null) return;
        var pageUrl = string.IsNullOrWhiteSpace(_result.WebpageUrl) ? Url : _result.WebpageUrl;
        Status = "正在下载弹幕…";
        try
        {
            var json = await _services.Engine.DanmakuAsync(
                pageUrl, _result.Title, DownloadDir, _services.Settings.NameTemplate,
                PrimaryQuality, _result.Uploader, _result.Id, _result.Source,
                CancellationToken.None);
            var (name, _) = ParseFileResult(json);
            Status = $"弹幕已保存：{name}";
        }
        catch (Exception ex) { Status = "弹幕下载失败：" + ex.Message; }
    }

    private static string PreferredSubtitleCode(ParseResult result)
    {
        if (result.Subtitles.Count == 0) return "";
        var prefs = new[] { "zh-hans", "zh-cn", "zh", "ai-zh", "zh-hant", "en", "en-us", "en-gb" };
        foreach (var pref in prefs)
        {
            foreach (var item in result.Subtitles)
            {
                var code = (item.Code ?? "").Trim().ToLowerInvariant();
                if (code == pref || (pref.Length <= 5 && code.StartsWith(pref, StringComparison.Ordinal)))
                    return item.Code ?? "";
            }
        }
        return result.Subtitles[0].Code;
    }

    private async Task AutoDownloadSubtitleAsync(MediaFormat format)
    {
        if (_result is not { } result) return;
        var pageUrl = string.IsNullOrWhiteSpace(result.WebpageUrl) ? Url : result.WebpageUrl;
        var lang = PreferredSubtitleCode(result);
        try
        {
            var json = await _services.Engine.SubtitlesAsync(
                pageUrl, result.Title, lang, DownloadDir, _services.Settings.NameTemplate,
                format.Quality, result.Uploader, result.Id, result.Source,
                CancellationToken.None);
            var (name, _) = ParseFileResult(json);
            Status = $"{Status}；已自动保存字幕：{name}";
        }
        catch
        {
            
        }
    }

    private async Task DownloadSubtitlesAsync()
    {
        if (_result is null) return;
        var items = _result.Subtitles.Count > 0
            ? _result.Subtitles.ToList()
            : new List<SubtitleOption> { new() { Code = "", Name = "自动选择（优先中文）" } };
        if (MainWindowOrNull() is not { } owner) return;
        var picker = new SubtitleWindow(items, _services.Settings.AutoSubtitles);
        var pick = await picker.ShowDialog<SubtitlePick?>(owner);
        if (pick is null) { Status = "已取消"; return; }
        _services.Settings.AutoSubtitles = pick.AutoSubtitles;

        var pageUrl = string.IsNullOrWhiteSpace(_result.WebpageUrl) ? Url : _result.WebpageUrl;
        Status = "正在下载在线字幕…";
        var saved = new List<string>();
        var errors = new List<string>();
        foreach (var lang in pick.Langs)
        {
            try
            {
                var json = await _services.Engine.SubtitlesAsync(
                    pageUrl, _result.Title, lang, DownloadDir, _services.Settings.NameTemplate,
                    PrimaryQuality, _result.Uploader, _result.Id, _result.Source,
                    CancellationToken.None);
                var (name, _) = ParseFileResult(json);
                saved.Add(name);
            }
            catch (Exception ex) { errors.Add(ex.Message); }
        }
        if (saved.Count > 0)
            Status = $"字幕已保存：{string.Join("、", saved)}"
                     + (errors.Count > 0 ? $"（{errors.Count} 个失败：{errors[0]}）" : "");
        else
            Status = "字幕下载失败：" + (errors.FirstOrDefault() ?? "未知错误");
    }

    private static (string Name, string Path) ParseFileResult(string json)
    {
        using var doc = System.Text.Json.JsonDocument.Parse(json);
        var root = doc.RootElement;
        if (root.TryGetProperty("status", out var state) && state.GetString() == "error")
            throw new Exception(root.TryGetProperty("error", out var err) ? err.GetString() : "引擎返回失败");
        var name = root.TryGetProperty("name", out var n) ? n.GetString() ?? "" : "";
        var path = root.TryGetProperty("path", out var p) ? p.GetString() ?? "" : "";
        if (string.IsNullOrWhiteSpace(name)) name = Path.GetFileName(path);
        return (name, path);
    }

    public async Task PreviewAsync(MediaFormat format)
    {
        if (_result is not { } result)
        {
            if (format.IsImage) ShowPreview(new PreviewRequest(format.DisplayName, format.Url, true));
            else ShowPreview(BuildOnlineRequest(new ParseResult(), format));
            await Task.CompletedTask;
            return;
        }
        try
        {
            IReadOnlyList<MediaFormat> list = format.IsImage
                ? result.Images
                : result.Audios.Contains(format) ? result.Audios : result.Videos;
            if (list.Count == 0) list = [format];
            var queue = new List<PreviewQueueItem>();
            foreach (var item in list)
            {
                var captured = item;
                queue.Add(new PreviewQueueItem(captured.DisplayName,
                    _ => Task.FromResult(BuildOnlineRequest(result, captured))));
            }
            var index = 0;
            for (var i = 0; i < list.Count; i++)
            {
                if (ReferenceEquals(list[i], format)) { index = i; break; }
            }
            await ShowPreviewQueueAsync(queue, index);
        }
        catch (Exception ex) { Status = "失败：无法启动预览：" + ex.Message; }
        await Task.CompletedTask;
    }

    private PreviewRequest BuildOnlineRequest(ParseResult result, MediaFormat format)
    {
        if (format.IsImage) return new PreviewRequest(format.DisplayName, format.Url, true);
        var referer = RefererPolicy.For(format.Url);
        if (string.IsNullOrEmpty(referer) && !string.IsNullOrEmpty(result.WebpageUrl))
            referer = result.WebpageUrl;
        var localUrl = _services.Preview.Register(format.Url, referer);
        var audioUrl = "";
        if (!string.IsNullOrWhiteSpace(format.AudioUrl) &&
            !string.Equals(format.AudioUrl, format.Url, StringComparison.OrdinalIgnoreCase))
        {
            try { audioUrl = _services.Preview.Register(format.AudioUrl, referer); } catch { }
        }
        var isAudio = result.Audios.Contains(format);
        var pageUrl = string.IsNullOrWhiteSpace(result.WebpageUrl) ? Url : result.WebpageUrl;
        var resumeKey = $"{pageUrl}#{format.FormatId}|{format.Quality}";
        return new PreviewRequest(format.DisplayName, localUrl, false, isAudio,
            format.Thumbnail, resumeKey, audioUrl, pageUrl,
            "", result.Chapters.Count > 0 ? result.Chapters.ToList() : null);
    }

    private PreviewRequest BuildLocalRequest(LocalMedia media)
    {
        var fullPath = Path.GetFullPath(media.Path);
        var isImage = MediaUtil.IsImage(fullPath);
        var isAudio = !isImage && MediaUtil.IsAudio(fullPath);
        
        
        var url = new Uri(fullPath).AbsoluteUri;
        return new PreviewRequest(media.Name, url, isImage, isAudio, "", fullPath,
            "", "", fullPath);
    }

    public async Task PreviewLocalAsync(LocalMedia media)
    {
        await Task.CompletedTask;
        try
        {
            var fullPath = Path.GetFullPath(media.Path);
            var isImage = MediaUtil.IsImage(fullPath);
            var sources = new List<LocalMedia>();
            var found = false;
            foreach (var item in LocalItems)
            {
                var p = item.Media.Path;
                if (MediaUtil.IsImage(p) != isImage) continue;
                sources.Add(item.Media);
                if (string.Equals(Path.GetFullPath(p), fullPath, StringComparison.OrdinalIgnoreCase))
                    found = true;
            }
            if (!found) sources.Insert(0, media);
            var queue = new List<PreviewQueueItem>();
            var index = 0;
            for (var i = 0; i < sources.Count; i++)
            {
                var captured = sources[i];
                if (string.Equals(Path.GetFullPath(captured.Path), fullPath, StringComparison.OrdinalIgnoreCase))
                    index = i;
                queue.Add(new PreviewQueueItem(captured.Name,
                    _ => Task.FromResult(BuildLocalRequest(captured))));
            }
            await ShowPreviewQueueAsync(queue, index);
        }
        catch (Exception ex)
        {
            Status = "失败：无法预览本地文件：" + ex.Message;
        }
    }

    private async Task ShowPreviewQueueAsync(IReadOnlyList<PreviewQueueItem> queue, int index)
    {
        if (queue.Count == 0) return;
        index = Math.Clamp(index, 0, queue.Count - 1);
        var item = queue[index];
        PreviewRequest request;
        try
        {
            request = item.Resolve is null
                ? new PreviewRequest(item.Title, "", false)
                : await item.Resolve(CancellationToken.None);
        }
        catch (Exception ex)
        {
            Status = "预览准备失败：" + ex.Message;
            return;
        }
        ShowPreview(request, queue, index);
    }

    private void ShowPreview(PreviewRequest request, IReadOnlyList<PreviewQueueItem>? queue = null, int queueIndex = 0)
    {
        DisposePreview();
        if (_page != 5) _returnPage = _page;
        var vm = new PreviewViewModel(request, _services.Playback, _services.Settings, queue, queueIndex,
            _services.Engine, _services.Settings.ProxyUrl, _services.Settings.CookieFile);
        vm.CloseRequested += ClosePreview;
        vm.PropertyChanged += (_, e) =>
        {
            if (e.PropertyName == nameof(PreviewViewModel.IsFullScreen)) IsPlayerFullScreen = vm.IsFullScreen;
        };
        Preview = vm;
        App.SetMediaKeysActive(true);
        Go(5);
    }

    public void OpenPreview(PreviewRequest request) => ShowPreview(request);

    private void ClosePreview()
    {
        DisposePreview();
        RefreshRecentPlayed();
        Go(_returnPage);
    }

    private void DisposePreview()
    {
        App.SetMediaKeysActive(false);
        if (Preview is not { } vm) return;
        vm.CloseRequested -= ClosePreview;
        Preview = null;
        vm.Dispose();
        IsPlayerFullScreen = false;
    }

    
    internal void HandleMediaKey(int action)
    {
        if (Preview is not { } vm) return;
        switch (action)
        {
            case 0: vm.PlayPauseCommand.Execute(null); break;
            case 1: vm.NextCommand.Execute(null); break;
            case 2: vm.PreviousCommand.Execute(null); break;
            case 3: vm.StopCommand.Execute(null); break;
        }
    }

    public void ShowToast(string text)
    {
        if (string.IsNullOrWhiteSpace(text)) return;
        Dispatch(() =>
        {
            ToastText = text;
            ToastVisible = true;
            if (_toastTimer is null)
            {
                _toastTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(2.6) };
                _toastTimer.Tick += (_, _) =>
                {
                    _toastTimer?.Stop();
                    ToastVisible = false;
                };
            }
            _toastTimer.Stop();
            _toastTimer.Start();
        });
    }

    private void PauseAllTasks()
    {
        var n = _services.Downloads.PauseAll();
        RebuildTasks();
        ShowToast(n > 0 ? $"已暂停 {n} 个任务" : "没有正在下载的任务");
    }

    private void ResumeAllTasks()
    {
        var n = _services.Downloads.ResumeAll();
        RebuildTasks();
        ShowToast(n > 0 ? $"已继续 {n} 个任务" : "没有已暂停的任务");
    }

    private async Task ClearDoneTasksAsync()
    {
        var count = _services.Downloads.Tasks.Count(t => t.Status == "done");
        if (count == 0) { ShowToast("没有已完成的任务"); return; }
        if (MainWindowOrNull() is { } owner)
        {
            var confirm = new ConfirmWindow("清理已完成记录",
                $"将移除 {count} 条已完成的队列记录，已下载的文件不会被删除。", "清理");
            if (await confirm.ShowDialog<bool>(owner) != true) return;
        }
        var n = _services.Downloads.ClearDone();
        RebuildTasks();
        ShowToast($"已清理 {n} 条已完成记录");
    }

    private async Task ClearFailedTasksAsync()
    {
        var count = _services.Downloads.Tasks.Count(t => t.Status == "error");
        if (count == 0) { ShowToast("没有失败的任务"); return; }
        if (MainWindowOrNull() is { } owner)
        {
            var confirm = new ConfirmWindow("清理失败记录",
                $"将移除 {count} 条失败的任务记录，不会删除已下载的部分文件。", "清理",
                danger: true);
            if (await confirm.ShowDialog<bool>(owner) != true) return;
        }
        var n = _services.Downloads.ClearFailed();
        RebuildTasks();
        ShowToast($"已清理 {n} 条失败记录");
    }

    private void RebuildTaskView()
    {
        var query = _taskQuery.Trim();
        VisibleTaskItems.Clear();
        foreach (var item in TaskItems)
        {
            if (_taskFailedOnly && item.Task.Status != "error") continue;
            if (query.Length > 0 &&
                !item.Title.Contains(query, StringComparison.OrdinalIgnoreCase) &&
                !item.Task.Uploader.Contains(query, StringComparison.OrdinalIgnoreCase))
                continue;
            VisibleTaskItems.Add(item);
        }
        Raise(nameof(HasVisibleTasks));
        Raise(nameof(ShowTaskNoMatch));
        Raise(nameof(HasTaskFilter));
        Raise(nameof(HasTaskQuery));
        Raise(nameof(ShowTaskFailedChip));
        Raise(nameof(HasRunningTasks));
        Raise(nameof(HasPausedTasks));
        Raise(nameof(HasDoneTasks));
    }

    private void RebuildTasks()
    {
        foreach (var old in TaskItems) old.Dispose();
        TaskItems.Clear();
        foreach (var task in _services.Downloads.Tasks)
        {
            TaskItems.Add(new TaskItemViewModel(this, task));
            task.PropertyChanged -= OnTaskProgress;
            task.PropertyChanged += OnTaskProgress;
        }
        RebuildTaskView();
        Raise(nameof(HasNoTasks));
        Raise(nameof(HasAnyTask));
        Raise(nameof(TaskSummary));
    }

    private void OnTaskProgress(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName == nameof(DownloadTaskInfo.Status))
        {
            
            foreach (var item in TaskItems) item.RefreshQueueState();
            Raise(nameof(HasNoTasks));
        Raise(nameof(HasAnyTask));
            Raise(nameof(TaskSummary));
            Raise(nameof(HasFailedTasks));
            RebuildTaskView();
        }
        FormatTasksChanged?.Invoke();
    }

    private void RebuildRecent()
    {
        RecentItems.Clear();
        foreach (var url in _services.Settings.Recent) RecentItems.Add(new RecentItemViewModel(this, url));
        Raise(nameof(HasRecent));
        Raise(nameof(RecentSummary));
    }

    private void RebuildHistory()
    {
        var query = _historyQuery.Trim();
        HistoryItems.Clear();
        foreach (var entry in _services.Settings.History)
        {
            if (_historyFavoritesOnly && !entry.Favorite) continue;
            if (query.Length > 0 &&
                !entry.Url.Contains(query, StringComparison.OrdinalIgnoreCase) &&
                !entry.Title.Contains(query, StringComparison.OrdinalIgnoreCase) &&
                !entry.Uploader.Contains(query, StringComparison.OrdinalIgnoreCase) &&
                !entry.Source.Contains(query, StringComparison.OrdinalIgnoreCase))
                continue;
            HistoryItems.Add(new HistoryItemViewModel(this, entry));
        }
        Raise(nameof(HasHistory));
        Raise(nameof(HasHistoryAny));
        Raise(nameof(HasUnfavoritedHistory));
        Raise(nameof(HistorySummary));
        Raise(nameof(HistoryEmptyText));
        Raise(nameof(HistoryFavoritesLabel));
        Raise(nameof(HasHistoryQuery));
        RebuildHomeRecent();
    }

    private void RebuildHomeRecent()
    {
        HomeRecentItems.Clear();
        foreach (var entry in _services.Settings.History.Take(3))
            HomeRecentItems.Add(new HistoryItemViewModel(this, entry));
        Raise(nameof(HasHomeRecent));
    }

    private void ShowHistory()
    {
        var lifetime = Application.Current?.ApplicationLifetime as IClassicDesktopStyleApplicationLifetime;
        var window = new Views.HistoryWindow(this);
        if (lifetime?.MainWindow is { } owner) window.ShowDialog(owner);
        else window.Show();
    }

    private void ClearHistory()
    {
        _services.Settings.ClearHistory();
        RebuildRecent();
        RebuildHistory();
    }

    private void ClearUnfavoritedHistory()
    {
        _services.Settings.ClearUnfavoritedHistory();
        RebuildRecent();
        RebuildHistory();
    }

    public void ToggleHistoryFavorite(string url)
    {
        _services.Settings.ToggleHistoryFavorite(url);
        RebuildHistory();
    }

    public void RemoveHistoryItem(string url)
    {
        _services.Settings.RemoveHistory(url);
        RebuildRecent();
        RebuildHistory();
    }

    
    public async Task ExportHistoryAsync(string path)
    {
        var csv = HistoryExport.ToCsv(_services.Settings.History);
        await File.WriteAllTextAsync(path, csv, new UTF8Encoding(true));
    }

    public void UseRecent(string url)
    {
        Url = url;
        _ = ParseAsync();
        HistoryItemPicked?.Invoke();
    }

    
    public void HandleCommandLine(string[] args)
    {
        foreach (var arg in args)
        {
            var value = arg.Trim().Trim('"');
            if (string.IsNullOrWhiteSpace(value)) continue;

            
            if (value.StartsWith("vsp://", StringComparison.OrdinalIgnoreCase))
            {
                string targetUrl = "", sharedText = "";
                var q = value.IndexOf('?');
                var query = q >= 0 ? value[(q + 1)..] : "";
                foreach (var pair in query.Split('&', StringSplitOptions.RemoveEmptyEntries))
                {
                    var eq = pair.IndexOf('=');
                    var key = (eq >= 0 ? pair[..eq] : pair).Trim();
                    var raw = eq >= 0 ? pair[(eq + 1)..] : "";
                    var decoded = Uri.UnescapeDataString(raw.Replace('+', ' ')).Trim();
                    if (key.Equals("url", StringComparison.OrdinalIgnoreCase)) targetUrl = decoded;
                    else if (key.Equals("text", StringComparison.OrdinalIgnoreCase)) sharedText = decoded;
                }
                var picked = UrlExtractor.FirstHttpUrl(targetUrl);
                if (picked.Length == 0) picked = UrlExtractor.FirstHttpUrl(sharedText);
                if (picked.Length > 0)
                {
                    UseRecent(picked);
                    return;
                }
                continue;
            }

            if (Uri.TryCreate(value, UriKind.Absolute, out var uri) &&
                (uri.Scheme == Uri.UriSchemeHttp || uri.Scheme == Uri.UriSchemeHttps))
            {
                UseRecent(value);
                return;
            }

            
            var textUrl = UrlExtractor.FirstHttpUrl(value);
            if (textUrl.Length > 0 && !File.Exists(value))
            {
                UseRecent(textUrl);
                return;
            }

            if (File.Exists(value))
            {
                var info = new FileInfo(value);
                _ = PreviewLocalAsync(new LocalMedia
                {
                    Path = value,
                    Length = info.Length,
                    Modified = info.LastWriteTime,
                });
                return;
            }
        }
    }

    public void PauseTask(DownloadTaskInfo task) => _services.Downloads.Pause(task.TaskId);
    public void ResumeTask(DownloadTaskInfo task) => _services.Downloads.Resume(task.TaskId);
    public void CancelTask(DownloadTaskInfo task) => _services.Downloads.Cancel(task.TaskId);
    public void RetryTask(DownloadTaskInfo task) => _services.Downloads.Retry(task.TaskId);
    public void RemoveTask(DownloadTaskInfo task)
    {
        _services.Downloads.Remove(task.TaskId);
        var item = TaskItems.FirstOrDefault(i => ReferenceEquals(i.Task, task));
        if (item is not null)
        {
            item.Dispose();
            TaskItems.Remove(item);
            foreach (var remaining in TaskItems) remaining.RefreshQueueState();
        }
        Raise(nameof(HasNoTasks));
        Raise(nameof(HasAnyTask));
        Raise(nameof(TaskSummary));
        Raise(nameof(HasFailedTasks));
        RebuildTaskView();
    }
    public int QueuePositionFor(DownloadTaskInfo task) => _services.Downloads.QueuePosition(task.TaskId);
    public bool CanMoveTask(DownloadTaskInfo task, int delta) => _services.Downloads.CanMove(task.TaskId, delta);
    public void MoveTask(DownloadTaskInfo task, int delta)
    {
        if (!_services.Downloads.Move(task.TaskId, delta)) return;
        
        var desired = _services.Downloads.Tasks;
        for (var target = 0; target < desired.Count; target++)
        {
            var item = TaskItems.FirstOrDefault(i => ReferenceEquals(i.Task, desired[target]));
            if (item is null) continue;
            var current = TaskItems.IndexOf(item);
            if (current >= 0 && current != target) TaskItems.Move(current, target);
        }
        foreach (var item in TaskItems) item.RefreshQueueState();
    }
    public void RetryFailedTasks()
    {
        var count = _services.Downloads.RetryAllFailed();
        if (count <= 0) { ShowToast("没有失败的任务"); return; }
        RebuildTasks();
        ShowToast($"已重新排队 {count} 个失败任务");
    }
    public void OpenFile(DownloadTaskInfo task)
    {
        try
        {
            string? target = null;
            if (task.IsDirectoryOutput)
            {
                var dir = Path.Combine(task.SaveDir, task.Filename);
                if (Directory.Exists(dir)) target = dir;
                else
                {
                    foreach (var rel in task.OutputFiles)
                    {
                        var p = Path.Combine(task.SaveDir, rel);
                        if (File.Exists(p)) { target = Path.GetDirectoryName(p); break; }
                    }
                }
                if (target is null && Directory.Exists(task.SaveDir)) target = task.SaveDir;
            }
            else
            {
                var path = Path.Combine(task.SaveDir, task.Filename);
                if (File.Exists(path)) target = Path.GetFullPath(path);
                else
                {
                    foreach (var rel in task.OutputFiles)
                    {
                        var p = Path.Combine(task.SaveDir, rel);
                        if (File.Exists(p)) { target = Path.GetFullPath(p); break; }
                    }
                }
            }
            if (string.IsNullOrEmpty(target)) return;
            System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo
            {
                FileName = target,
                UseShellExecute = true,
            });
        }
        catch (Exception ex) { Status = "打开失败：" + ex.Message; }
    }

    
    private void OpenLanFile(LanFileEntry? entry)
    {
        if (entry is null || string.IsNullOrEmpty(entry.LocalPath) || !File.Exists(entry.LocalPath)) return;
        try
        {
            System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo
            {
                FileName = entry.LocalPath,
                UseShellExecute = true
            });
        }
        catch (Exception ex)
        {
            LanStatus = "打开失败：" + ex.Message;
        }
    }

    
    private void RevealLanFile(LanFileEntry? entry)
    {
        if (entry is null || string.IsNullOrEmpty(entry.LocalPath) || !File.Exists(entry.LocalPath)) return;
        try
        {
            System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo
            {
                FileName = "explorer.exe",
                Arguments = $"/select,\"{entry.LocalPath}\"",
                UseShellExecute = true
            });
        }
        catch (Exception ex)
        {
            LanStatus = "无法打开所在位置：" + ex.Message;
        }
    }

    private void RefreshLocal()
    {
        _localCache = _services.Local.Scan(DownloadDir);
        ApplyLocalFilter();
        RefreshRecentPlayed();
        RefreshStorage();
    }

    private void ApplyLocalFilter()
    {
        _localTotal = _localCache.Count;
        var query = _localQuery.Trim();
        IEnumerable<LocalMedia> files = query.Length > 0
            ? _localCache.Where(m => m.Name.Contains(query, StringComparison.OrdinalIgnoreCase))
            : _localCache;
        IEnumerable<LocalMedia> sorted = LocalSortIndex switch
        {
            1 => files.OrderBy(m => m.Name, StringComparer.CurrentCultureIgnoreCase),
            2 => files.OrderByDescending(m => m.Length),
            _ => files.OrderByDescending(m => m.Modified),
        };

        LocalItems.Clear();
        foreach (var media in sorted) LocalItems.Add(new LocalItemViewModel(this, media));
        Raise(nameof(HasNoLocal)); Raise(nameof(LocalSummary));
        Raise(nameof(HasLocalQuery)); Raise(nameof(LocalEmptyText)); Raise(nameof(LocalEmptyHint));
        Raise(nameof(HasLocalSelection)); Raise(nameof(LocalSelectionText));
    }

    public void NotifyLocalSelectionChanged()
    {
        Raise(nameof(HasLocalSelection));
        Raise(nameof(LocalSelectionText));
    }

    private void ClearLocalSelection()
    {
        foreach (var item in LocalItems) item.IsSelected = false;
        NotifyLocalSelectionChanged();
    }

    private void SelectAllLocal()
    {
        foreach (var item in LocalItems) item.IsSelected = true;
        NotifyLocalSelectionChanged();
    }

    private void RefreshRecentPlayed()
    {
        RecentPlayedItems.Clear();
        foreach (var entry in _services.Playback.Recent)
        {
            if (!File.Exists(entry.Key)) continue;
            RecentPlayedItems.Add(new RecentPlayedItemViewModel(this, entry));
            if (RecentPlayedItems.Count >= 8) break;
        }
        Raise(nameof(HasRecentPlayed));
    }

    public async Task PlayRecentAsync(PlaybackEntry entry)
    {
        if (!File.Exists(entry.Key))
        {
            _services.Playback.RemoveKey(entry.Key);
            RefreshRecentPlayed();
            Status = "文件已不存在，已从最近播放移除";
            return;
        }
        var info = new FileInfo(entry.Key);
        await PreviewLocalAsync(new LocalMedia
        {
            Path = entry.Key,
            Length = info.Length,
            Modified = info.LastWriteTime,
        });
    }

    public void RevealLocal(LocalMedia media)
    {
        try
        {
            System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo
            {
                FileName = "explorer.exe",
                Arguments = $"/select,\"{media.Path}\"",
                UseShellExecute = true,
            });
        }
        catch (Exception ex)
        {
            Status = "无法打开所在位置：" + ex.Message;
        }
    }

    private Window? MainWindowOrNull() =>
        (Application.Current?.ApplicationLifetime as IClassicDesktopStyleApplicationLifetime)?.MainWindow;

    private async Task BatchRenameLocalAsync()
    {
        var selected = LocalItems.Where(i => i.IsSelected).Select(i => i.Media.Path).ToList();
        if (selected.Count == 0) { Status = "请先勾选要重命名的文件"; return; }
        if (MainWindowOrNull() is not { } owner) return;

        var prompt = new PromptWindow(
            "批量重命名",
            $"将 {selected.Count} 个文件按「前缀 + 序号」重命名，扩展名保持不变。",
            "新名称前缀，例如：旅行视频",
            "重命名");
        var prefix = await prompt.ShowDialog<string?>(owner);
        if (string.IsNullOrWhiteSpace(prefix)) return;
        prefix = SanitizeFileName(prefix.Trim());
        if (prefix.Length == 0) { Status = "前缀不能只包含非法字符"; return; }

        var result = await Task.Run(() => RenameLocalFiles(selected, prefix));
        foreach (var (oldPath, newPath) in result.Moved)
            _services.Playback.RenameKey(oldPath, newPath);

        ClearLocalSelection();
        RefreshLocal();
        Status = result.Error is null
            ? $"已重命名 {result.Moved.Count} 个文件"
            : $"已重命名 {result.Moved.Count} 个文件，其余失败：{result.Error}";
    }

    private static (List<(string Old, string New)> Moved, string? Error) RenameLocalFiles(
        List<string> paths, string prefix)
    {
        var moved = new List<(string, string)>();
        var allSelected = new HashSet<string>(paths, StringComparer.OrdinalIgnoreCase);
        var groups = paths.GroupBy(p => Path.GetDirectoryName(p) ?? "");
        foreach (var group in groups)
        {
            var dir = group.Key;
            if (string.IsNullOrEmpty(dir)) continue;
            var used = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            var plan = new List<(string Old, string Temp, string Target)>();
            var index = 1;
            foreach (var oldPath in group.OrderBy(Path.GetFileName, StringComparer.CurrentCultureIgnoreCase))
            {
                var ext = Path.GetExtension(oldPath);
                var baseName = $"{prefix} {index:00}";
                var target = Path.Combine(dir, baseName + ext);
                var n = 2;
                while ((File.Exists(target) && !allSelected.Contains(target)) || used.Contains(target))
                {
                    target = Path.Combine(dir, $"{baseName} ({n}){ext}");
                    n++;
                }
                used.Add(target);
                plan.Add((oldPath, oldPath + ".vsp-tmp-" + Guid.NewGuid().ToString("N")[..6], target));
                index++;
            }

            try
            {
                foreach (var item in plan) File.Move(item.Old, item.Temp);
                foreach (var item in plan)
                {
                    File.Move(item.Temp, item.Target);
                    moved.Add((item.Old, item.Target));
                }
            }
            catch (Exception ex)
            {
                foreach (var item in plan)
                {
                    try
                    {
                        if (File.Exists(item.Temp) && !File.Exists(item.Old)) File.Move(item.Temp, item.Old);
                    }
                    catch { }
                }
                return (moved, ex.Message);
            }
        }
        return (moved, null);
    }

    private static string SanitizeFileName(string name)
    {
        var invalid = Path.GetInvalidFileNameChars();
        var chars = name.Select(c => invalid.Contains(c) ? '_' : c).ToArray();
        return new string(chars).Trim().TrimEnd('.');
    }

    private async Task BatchDeleteLocalAsync()
    {
        var selected = LocalItems.Where(i => i.IsSelected).ToList();
        if (selected.Count == 0) { Status = "请先勾选要删除的文件"; return; }
        if (MainWindowOrNull() is not { } owner) return;

        var names = string.Join("\n", selected.Take(8).Select(i => "· " + i.Name));
        if (selected.Count > 8) names += $"\n… 以及另外 {selected.Count - 8} 个文件";
        var confirm = new ConfirmWindow(
            "删除文件",
            $"将以下 {selected.Count} 个文件移入回收站，可在回收站中恢复：\n\n{names}",
            "移入回收站",
            danger: true);
        if (await confirm.ShowDialog<bool>(owner) != true) return;

        var deleted = 0;
        foreach (var item in selected)
        {
            try
            {
                if (_services.Trash.MoveToTrash(item.Media.Path))
                {
                    _services.Playback.RemoveKey(item.Media.Path);
                    deleted++;
                }
            }
            catch { }
        }
        ClearLocalSelection();
        RefreshLocal();
        RefreshStorage();
        Status = deleted == selected.Count
            ? $"已将 {deleted} 个文件移入回收站"
            : $"已将 {deleted} 个文件移入回收站，{selected.Count - deleted} 个被占用或不可移动";
    }

    private void RefreshStorage()
    {
        var disk = _services.Storage.Disk(DownloadDir);
        long downloadBytes = 0;
        foreach (var item in LocalItems) downloadBytes += item.Media.Length;
        var cacheBytes = _services.Storage.CacheBytes();

        
        static string Size(long bytes) => bytes <= 0 ? "0 B" : MediaUtil.FormatSize(bytes);

        StorageDiskText = disk.Total > 0
            ? $"已用 {MediaUtil.FormatSize(disk.Used)} / 共 {MediaUtil.FormatSize(disk.Total)}"
            : "无法读取磁盘容量";
        StoragePercentText = disk.Total > 0 ? $"{disk.UsagePercent:0.#}%" : "";
        StorageUsage = disk.UsagePercent;
        StorageDownloadText = $"{Size(downloadBytes)} · {LocalItems.Count} 个文件";
        StorageCacheText = Size(cacheBytes);
        StorageTotalText = Size(downloadBytes + cacheBytes);
        HasCache = cacheBytes > 0;

        var stats = StorageMaintenance.BuildStats(DownloadDir, _services.Trash);
        var lines = new List<string>();
        if (stats.Folders.Count > 0)
            lines.Add("目录：" + string.Join(" · ", stats.Folders.Take(6).Select(f => $"{f.Name} {Size(f.Size)}（{f.Count}）")));
        if (stats.Extensions.Count > 0)
            lines.Add("类型：" + string.Join(" · ", stats.Extensions.Take(6).Select(f => $"{f.Name} {Size(f.Size)}")));
        StorageBreakdownText = lines.Count == 0 ? "下载目录中还没有文件" : string.Join("\n", lines);
        StorageTrashText = stats.TrashCount == 0
            ? "回收站为空"
            : $"回收站 {stats.TrashCount} 项 · {Size(stats.TrashBytes)}";
    }

    private void ClearCache()
    {
        _services.Storage.ClearCache();
        RefreshStorage();
        Status = "预览缓存已清空";
    }

    private async Task PickFolderAsync()
    {
        var lifetime = Application.Current?.ApplicationLifetime as IClassicDesktopStyleApplicationLifetime;
        if (lifetime?.MainWindow?.StorageProvider is not { } storage) return;
        var folders = await storage.OpenFolderPickerAsync(new FolderPickerOpenOptions { AllowMultiple = false });
        if (folders.Count > 0)
        {
            DownloadDir = folders[0].TryGetLocalPath() ?? DownloadDir;
            Directory.CreateDirectory(DownloadDir);
            RefreshLocal();
        }
    }

    private async Task PickCustomIconAsync()
    {
        var lifetime = Application.Current?.ApplicationLifetime as IClassicDesktopStyleApplicationLifetime;
        if (lifetime?.MainWindow?.StorageProvider is not { } storage) return;
        var files = await storage.OpenFilePickerAsync(new FilePickerOpenOptions
        {
            Title = "选择应用图标",
            AllowMultiple = false,
            FileTypeFilter =
            [
                new FilePickerFileType("图片")
                {
                    Patterns = ["*.png", "*.jpg", "*.jpeg", "*.bmp", "*.webp", "*.ico"],
                },
            ],
        });
        var path = files.Count > 0 ? files[0].TryGetLocalPath() : null;
        if (string.IsNullOrWhiteSpace(path)) return;
        SetAppIcon("custom", path);
        Status = "已换成自定义图标";
    }

    private void ToggleTheme() => IsDarkTheme = !IsDarkTheme;

    private async Task ShowRulesAsync()
    {
        Status = "正在读取站点规则…";
        var json = await _services.Engine.DescribeRulesAsync(DownloadDir);
        string body;
        try
        {
            using var doc = System.Text.Json.JsonDocument.Parse(json);
            
            var root = doc.RootElement;
            var list = root.ValueKind == System.Text.Json.JsonValueKind.Array
                ? root
                : root.TryGetProperty("rules", out var arr) ? arr : default;
            var lines = new List<string>();
            if (list.ValueKind == System.Text.Json.JsonValueKind.Array)
            {
                foreach (var rule in list.EnumerateArray())
                {
                    var name = rule.TryGetProperty("name", out var n) ? n.GetString() : null;
                    var hosts = new List<string>();
                    if (rule.TryGetProperty("hosts", out var hs) && hs.ValueKind == System.Text.Json.JsonValueKind.Array)
                        hosts.AddRange(hs.EnumerateArray().Select(x => x.GetString()).Where(x => !string.IsNullOrWhiteSpace(x))!);
                    if (hosts.Count == 0)
                    {
                        if (rule.TryGetProperty("host", out var h) && h.GetString() is { Length: > 0 } single) hosts.Add(single);
                        else if (rule.TryGetProperty("pattern", out var p) && p.GetString() is { Length: > 0 } pat) hosts.Add(pat);
                    }
                    var isBuiltin = rule.TryGetProperty("builtin", out var b) && b.ValueKind == System.Text.Json.JsonValueKind.True;
                    var tail = hosts.Count == 0 ? "" : "    " + string.Join(" / ", hosts);
                    lines.Add($"· {name}{(isBuiltin ? "" : "（自定义）")}{tail}");
                }
            }
            body = lines.Count == 0
                ? "没有读到任何站点规则。\n\n可以放一份 vsp_rules.json 到下载目录，重启后生效。"
                : $"共 {lines.Count} 条规则（内置规则 + 下载目录下的 vsp_rules.json 覆盖）：\n\n"
                  + string.Join("\n", lines);
            Status = $"站点规则：共 {lines.Count} 条";
        }
        catch
        {
            body = "站点规则读取失败，请检查下载目录里的 vsp_rules.json 是否为合法 JSON。";
            Status = "站点规则读取失败";
        }
        OpenInfo("站点规则", body);
    }

    private async Task ScanDuplicatesAsync()
    {
        Status = "正在扫描重复文件…";
        var groups = await _services.Metadata.ScanDuplicatesAsync(DownloadDir);
        var files = groups.Sum(g => g.Paths.Count);
        string body;
        if (groups.Count == 0)
        {
            body = $"在 {DownloadDir} 下没有发现重复文件。\n\n判定方式：先按文件大小预筛，再对同大小的文件做 SHA-256 全量比对。";
        }
        else
        {
            var sb = new System.Text.StringBuilder();
            sb.AppendLine($"扫描目录：{DownloadDir}");
            sb.AppendLine($"共 {groups.Count} 组、{files} 个文件，每组只保留一个即可省下 "
                          + FormatSize(groups.Sum(g => g.Size * (g.Paths.Count - 1))) + "。");
            sb.AppendLine();
            var i = 1;
            foreach (var g in groups.OrderByDescending(g => g.Size * (g.Paths.Count - 1)))
            {
                sb.AppendLine($"第 {i++} 组 · {FormatSize(g.Size)} · {g.Paths.Count} 份");
                foreach (var p in g.Paths) sb.AppendLine("   " + p);
                sb.AppendLine();
            }
            body = sb.ToString();
        }
        Status = groups.Count == 0
            ? "未发现重复文件"
            : $"发现 {groups.Count} 组重复文件，共 {files} 个文件（每组保留一份即可）";
        if (groups.Count == 0)
        {
            OpenInfo("查找重复文件", body);
            return;
        }
        OpenInfo("查找重复文件", body, "清理重复文件（移入回收站）", () => CleanupDuplicates(groups));
    }

    private void CleanupDuplicates(IReadOnlyList<DuplicateGroup> groups)
    {
        var deletePaths = groups.SelectMany(g => g.Paths.Skip(1)).ToList();
        var errors = new List<string>();
        var moved = StorageMaintenance.CleanDuplicates(DownloadDir, deletePaths, _services.Trash, errors);
        var freed = groups.Sum(g => g.Size * (g.Paths.Count - 1));
        RefreshLocal();
        RefreshStorage();
        Status = $"已清理 {moved} 个重复文件，移入回收站（约 {FormatSize(freed)}）";
        if (errors.Count > 0)
            OpenInfo("重复文件清理结果",
                $"已移入回收站：{moved} 个文件。\n\n以下 {errors.Count} 个未能处理：\n" + string.Join("\n", errors.Take(20)));
    }

    private async Task ShowTrashAsync()
    {
        if (MainWindowOrNull() is not { } owner) return;
        var window = new Views.TrashWindow(_services.Trash);
        await window.ShowDialog(owner);
        RefreshLocal();
        RefreshStorage();
    }

    private async Task ExportM3uAsync()
    {
        if (MainWindowOrNull() is not { } owner) return;
        var (content, count) = StorageMaintenance.BuildM3u(DownloadDir);
        if (count == 0)
        {
            Status = "下载目录中没有可导出的媒体文件";
            return;
        }
        try
        {
            var file = await owner.StorageProvider.SaveFilePickerAsync(new FilePickerSaveOptions
            {
                Title = "导出 M3U 播放列表",
                SuggestedFileName = "vsp-playlist.m3u8",
                DefaultExtension = "m3u8",
                FileTypeChoices =
                [
                    new FilePickerFileType("M3U 播放列表") { Patterns = ["*.m3u", "*.m3u8"] },
                ],
            });
            var path = file?.TryGetLocalPath();
            if (string.IsNullOrWhiteSpace(path)) return;
            await File.WriteAllTextAsync(path, content, new System.Text.UTF8Encoding(false));
            Status = $"已导出 {count} 个媒体条目到 {Path.GetFileName(path)}";
        }
        catch (Exception ex) { Status = "导出 M3U 失败：" + ex.Message; }
    }

    private async Task ImportM3uAsync()
    {
        if (MainWindowOrNull() is not { } owner) return;
        try
        {
            var files = await owner.StorageProvider.OpenFilePickerAsync(new FilePickerOpenOptions
            {
                Title = "导入 M3U 播放列表",
                AllowMultiple = false,
                FileTypeFilter =
                [
                    new FilePickerFileType("M3U 播放列表") { Patterns = ["*.m3u", "*.m3u8", "*.txt"] },
                ],
            });
            var path = files.Count > 0 ? files[0].TryGetLocalPath() : null;
            if (string.IsNullOrWhiteSpace(path)) return;
            var urls = StorageMaintenance.ParseM3uUrls(await File.ReadAllTextAsync(path), 200);
            if (urls.Count == 0)
            {
                Status = "播放列表中没有找到 http(s) 链接";
                return;
            }
            int added = 0, duplicate = 0;
            foreach (var u in urls)
            {
                if (HasActiveTask(u, "best")) { duplicate++; continue; }
                var title = MediaUtil.SafeFileName("M3U 条目 " + (added + duplicate + 1));
                _services.Downloads.Start(new DownloadRequest(
                    u, "best", "", title, "video", DownloadDir, "", "", "m3u"));
                added++;
            }
            RebuildTasks();
            Status = $"已从 M3U 加入 {added} 个链接" + (duplicate > 0 ? $"，{duplicate} 个已在队列" : "");
        }
        catch (Exception ex) { Status = "导入 M3U 失败：" + ex.Message; }
    }

    private static string FormatSize(long bytes)
    {
        if (bytes >= 1L << 30) return (bytes / 1024d / 1024d / 1024d).ToString("0.##") + " GB";
        if (bytes >= 1L << 20) return (bytes / 1024d / 1024d).ToString("0.#") + " MB";
        if (bytes >= 1024) return (bytes / 1024d).ToString("0.#") + " KB";
        return bytes + " B";
    }

    
    private void OpenInfo(string title, string body, string? actionLabel = null, Action? action = null)
    {
        var owner = (Application.Current?.ApplicationLifetime
                     as IClassicDesktopStyleApplicationLifetime)?.MainWindow;
        if (owner is null) return;
        Avalonia.Threading.Dispatcher.UIThread.Post(() =>
        {
            var window = new Views.InfoWindow(title, body, actionLabel, action);
            window.ShowDialog(owner);
        });
    }

    private async Task CheckUpdateAsync()
    {
        UpdateStatus = "正在检查更新…";
        try
        {
            var (info, reached) = await _services.Updates.CheckAsync();
            _update = info;
            var hasNew = info is not null && UpdateService.Compare(info.Version, UpdateService.Version) > 0;
            
            UpdateStatus = !reached
                ? "检查更新失败：连不上更新服务器，请检查网络后重试"
                : info is null
                    ? $"当前已是最新版本 {AppVersion}"
                    : hasNew
                        ? $"发现新版本 v{info.Version}（{FormatSize(info.Size)}）"
                        : $"当前已是最新版本 {AppVersion}";
            
            if (reached && info is not null)
            {
                var notes = string.IsNullOrWhiteSpace(info.Notes) ? "本次更新没有附带说明。" : info.Notes;
                if (hasNew)
                    OpenInfo($"发现新版本 v{info.Version}",
                        $"当前版本 {AppVersion} → 最新版本 {info.Version}\n安装包大小 {FormatSize(info.Size)}\n\n" + notes,
                        "下载并安装", () => _ = DownloadUpdateAsync());
                else
                    OpenInfo("检查更新",
                        $"当前版本 {AppVersion}，已是最新版本。\n\n本次版本说明：\n" + notes);
            }
        }
        catch (Exception ex) { UpdateStatus = "检查更新失败：" + ex.Message; }
        Raise(nameof(HasUpdate));
    }

    private async Task DownloadUpdateAsync()
    {
        if (_update is null || IsUpdating) return;
        IsUpdating = true;
        UpdateProgress = 0;
        var target = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile),
                                  "Downloads", $"VSP-Setup-v{_update.Version}.msi");
        try
        {
            UpdateStatus = "正在下载桌面版安装包…";
            var statusProgress = new Progress<string>(s => UpdateStatus = s);
            await _services.Updates.DownloadAsync(_update, target,
                new Progress<double>(p => UpdateProgress = p), statusProgress, CancellationToken.None);
            UpdateStatus = "安装包已下载，正在启动安装程序…";
            try
            {
                
                
                System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo
                {
                    FileName = "msiexec.exe",
                    Arguments = $"/i \"{target}\"",
                    UseShellExecute = true,
                });
            }
            catch (Exception ex)
            {
                UpdateStatus = "安装包已下载，但启动安装失败：" + ex.Message + "（文件：" + target + "）";
                LocalLibrary.OpenFolder(Path.GetDirectoryName(target)!);
            }
        }
        catch (Exception ex) { UpdateStatus = "下载失败：" + ex.Message; }
        finally { IsUpdating = false; }
    }

    

    private void LoadAvatar()
    {
        AvatarImage = null;
        try
        {
            if (!File.Exists(AvatarFile)) return;
            using var fs = File.OpenRead(AvatarFile);
            AvatarImage = new Bitmap(fs);
        }
        catch { }
    }

    private async Task ChangeAvatarAsync()
    {
        var lifetime = Application.Current?.ApplicationLifetime as IClassicDesktopStyleApplicationLifetime;
        if (lifetime?.MainWindow?.StorageProvider is not { } storage) return;
        var files = await storage.OpenFilePickerAsync(new FilePickerOpenOptions
        {
            AllowMultiple = false,
            Title = "选择头像图片",
            FileTypeFilter = [FilePickerFileTypes.ImageAll],
        });
        var path = files.FirstOrDefault()?.TryGetLocalPath();
        if (string.IsNullOrWhiteSpace(path)) return;
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(AvatarFile)!);
            File.Copy(path!, AvatarFile, true);
            LoadAvatar();
            Status = "头像已更新";
        }
        catch (Exception ex) { Status = "头像更新失败：" + ex.Message; }
    }

    private void ResetAvatar()
    {
        try { if (File.Exists(AvatarFile)) File.Delete(AvatarFile); } catch { }
        AvatarImage = null;
        Status = "已恢复默认头像";
    }

    
    private async Task ShowDownloadSettingsAsync()
    {
        var lifetime = Application.Current?.ApplicationLifetime as IClassicDesktopStyleApplicationLifetime;
        var owner = lifetime?.MainWindow;
        if (owner is null) return;
        var dialog = new Views.DownloadSettingsWindow(NameTemplate, ParseTtlSeconds,
            _services.Settings.ProxyUrl, _services.Settings.CookieFile,
            SubtitleDelayMs, SubtitleFontScalePct, SubtitleStroke, SubtitleBg,
            SubtitleBottomPct, QueueMode);
        var saved = await dialog.ShowDialog<bool>(owner);
        if (!saved) return;
        NameTemplate = dialog.ResultTemplate;
        ParseTtlSeconds = dialog.ResultTtl;
        _services.Settings.ProxyUrl = dialog.ResultProxy;
        _services.Settings.CookieFile = dialog.ResultCookieFile;
        SubtitleDelayMs = dialog.ResultSubtitleDelayMs;
        SubtitleFontScalePct = dialog.ResultSubtitleFontScalePct;
        SubtitleStroke = dialog.ResultSubtitleStroke;
        SubtitleBg = dialog.ResultSubtitleBg;
        SubtitleBottomPct = dialog.ResultSubtitleBottomPct;
        QueueMode = dialog.ResultQueueMode;
        Status = "下载、字幕与播放设置已保存";
    }

    
    private async Task ShowAiSettingsAsync()
    {
        var lifetime = Application.Current?.ApplicationLifetime as IClassicDesktopStyleApplicationLifetime;
        var owner = lifetime?.MainWindow;
        if (owner is null) return;
        var baseUrl = "https://api.openai.com/v1";
        var chatModel = "gpt-4o-mini";
        var transcribeModel = "whisper-1";
        var hasKey = false;
        var masked = "";
        try
        {
            var json = await _services.Engine.GetAiConfigAsync();
            using var doc = System.Text.Json.JsonDocument.Parse(json);
            var root = doc.RootElement;
            if (root.TryGetProperty("baseUrl", out var b) && b.ValueKind == System.Text.Json.JsonValueKind.String)
                baseUrl = b.GetString() ?? baseUrl;
            if (root.TryGetProperty("chatModel", out var c) && c.ValueKind == System.Text.Json.JsonValueKind.String)
                chatModel = c.GetString() ?? chatModel;
            if (root.TryGetProperty("transcribeModel", out var t) && t.ValueKind == System.Text.Json.JsonValueKind.String)
                transcribeModel = t.GetString() ?? transcribeModel;
            if (root.TryGetProperty("hasKey", out var h) &&
                (h.ValueKind == System.Text.Json.JsonValueKind.True ||
                 (h.ValueKind == System.Text.Json.JsonValueKind.Number && h.TryGetInt32(out var hi) && hi != 0)))
                hasKey = true;
            if (root.TryGetProperty("apiKeyMasked", out var m) && m.ValueKind == System.Text.Json.JsonValueKind.String)
                masked = m.GetString() ?? "";
        }
        catch { }
        var dialog = new Views.AiSettingsWindow(_services.Engine, _services.Settings.ProxyUrl,
            _services.Settings.CookieFile, baseUrl, hasKey, masked, chatModel, transcribeModel);
        var saved = await dialog.ShowDialog<bool>(owner);
        if (saved) Status = "AI 配置已保存";
    }

    
    private async Task ExportConfigAsync()
    {
        var lifetime = Application.Current?.ApplicationLifetime as IClassicDesktopStyleApplicationLifetime;
        var storage = lifetime?.MainWindow?.StorageProvider;
        if (storage is null) return;
        try
        {
            var file = await storage.SaveFilePickerAsync(new FilePickerSaveOptions
            {
                Title = "导出配置备份",
                SuggestedFileName = $"VSP配置-{DateTime.Now:yyyyMMdd}.json",
                DefaultExtension = "json",
                FileTypeChoices = [new FilePickerFileType("JSON 配置") { Patterns = ["*.json"] }],
            });
            var path = file?.TryGetLocalPath();
            if (string.IsNullOrWhiteSpace(path)) return;
            await File.WriteAllTextAsync(path, _services.Settings.ExportConfigJson(), new UTF8Encoding(false));
            Status = "配置备份已导出（不含 Cookie / 代理 / 令牌）";
        }
        catch (Exception ex)
        {
            Status = "导出配置备份失败：" + ex.Message;
        }
    }

    
    private async Task ImportConfigAsync()
    {
        var lifetime = Application.Current?.ApplicationLifetime as IClassicDesktopStyleApplicationLifetime;
        var storage = lifetime?.MainWindow?.StorageProvider;
        if (storage is null) return;
        try
        {
            var files = await storage.OpenFilePickerAsync(new FilePickerOpenOptions
            {
                Title = "导入配置备份",
                AllowMultiple = false,
                FileTypeFilter = [new FilePickerFileType("JSON 配置") { Patterns = ["*.json"] }],
            });
            var path = files.FirstOrDefault()?.TryGetLocalPath();
            if (string.IsNullOrWhiteSpace(path)) return;
            var json = await File.ReadAllTextAsync(path);
            if (json.Length > 4 * 1024 * 1024) throw new Exception("配置文件过大");
            var merged = _services.Settings.ImportConfigJson(json);
            ApplySyncedSettingsUi();
            Raise(nameof(AutomationSummary));
            _services.Automation.RequestCheck();
            Status = $"已导入配置备份：历史 {merged.History?.Count ?? 0} 条，进度 {merged.Progress?.Count ?? 0} 条，"
                + $"订阅 {merged.Subscriptions?.Count ?? 0} 条，定时 {merged.Schedules?.Count ?? 0} 条";
        }
        catch (Exception ex)
        {
            Status = "导入配置备份失败：" + ex.Message;
        }
    }

    
    private async Task ShowAutomationAsync()
    {
        var lifetime = Application.Current?.ApplicationLifetime as IClassicDesktopStyleApplicationLifetime;
        var owner = lifetime?.MainWindow;
        if (owner is null) return;
        try
        {
            var dialog = new Views.AutomationWindow(_services.Automation, DownloadDir);
            await dialog.ShowDialog(owner);
            Raise(nameof(AutomationSummary));
            if (dialog.HadChanges) Status = "订阅与定时已更新";
        }
        catch (Exception ex)
        {
            Status = "打开订阅与定时失败：" + ex.Message;
        }
    }

    

    private void StartLan()
    {
        try
        {
            _lan = new LanService(Environment.MachineName, DownloadDir)
            {
                TransferEnabled = LanTransferEnabled,
                RemoteEnabled = LanRemoteEnabled,
            };
            _lan.SyncMerge = remote =>
            {
                var merged = _services.Settings.MergeSyncSnapshot(remote);
                if (merged is null) return null;
                
                Avalonia.Threading.Dispatcher.UIThread.Post(() =>
                {
                    if (Application.Current is null) return;
                    try
                    {
                        ApplySyncedSettingsUi();
                    }
                    catch { }
                });
                return merged;
            };
            _lan.DevicesChanged += () => Dispatch(() => RefreshLanDevices());
            _lan.ConnectionChanged += () => Dispatch(OnLanConnectionChanged);
            _lan.PairRequested += req => Dispatch(() =>
            {
                
                if (_lan.IsConnectedTo(req.Id)) return;
                IncomingPair = req;
                RequestPairDialog?.Invoke();
            });
            _lan.ControlRequested += req => Dispatch(() =>
            {
                
                if (!_lan.IsConnectedTo(req.Id)) return;
                
                if (IncomingControl is not null) { _lan.DecideControl(req.RequestId, false); return; }
                IncomingControl = req;
                RequestControlDialog?.Invoke();
            });
            _lan.FileIncoming += (name, received, total) => Dispatch(() =>
            {
                LanTransferring = true;
                LanTransferProgress = total > 0 ? Math.Clamp((double)received / total, 0, 1) : 0;
                LanStatus = $"正在接收 {name} · {LanTransferProgress:P0}";
            });
            _lan.FileReceived += (name, total) => Dispatch(() =>
            {
                LanTransferring = false;
                LanTransferProgress = 0;
                LanStatus = "";
                ShowLanToast($"已接收：{name}");
                LanNotification?.Invoke($"已接收：{name}", Path.Combine(_lan.ShareRoot, name));
                if (LanFilesVisible) LoadReceivedFiles();
                RefreshLocal();
            });
            _lan.TextReceived += text => Dispatch(() =>
            {
                _ = SetClipboardTextAsync(text);
                var shown = (text ?? "").Trim().Replace("\r", " ").Replace("\n", " ");
                if (shown.Length > 40) shown = shown[..40] + "…";
                LanStatus = "";
                ShowLanToast("收到文本，已复制到剪贴板");
                LanNotification?.Invoke($"收到文本：{shown}", null);
            });
            _lan.EnqueueRequested += req => Dispatch(() =>
                _ = EnqueueFromLanAsync(req.Url, req.Title));
            _lan.Start();
            StartLanStatsTimer();
            Dispatch(() => { Raise(nameof(LanLocalIp)); LanStatus = "正在发现附近设备…"; });
        }
        catch (Exception ex)
        {
            Dispatch(() => LanStatus = "局域网服务启动失败：" + ex.Message);
        }
    }

    
    private async Task EnqueueFromLanAsync(string rawUrl, string titleHint)
    {
        var url = (rawUrl ?? "").Trim();
        var shownTitle = string.IsNullOrWhiteSpace(titleHint) ? url : titleHint.Trim();
        if (url.Length < 8) return;
        Status = $"收到手机入队请求，正在解析：{shownTitle}";
        LanStatus = $"正在处理入队请求：{shownTitle}";
        try
        {
            var json = await _services.Engine.ParseAsync(url, CancellationToken.None,
                _services.Settings.ParseTtlSeconds,
                _services.Settings.ProxyUrl, _services.Settings.CookieFile);
            var result = ParseResult.Parse(json);
            if (result.IsEmpty)
                throw new Exception(string.IsNullOrEmpty(result.Error) ? "没有找到可下载内容" : result.Error);
            var formats = BatchFormats(result);
            if (formats.Count == 0) throw new Exception("没有可下载内容");
            int added = 0, duplicate = 0;
            foreach (var format in formats)
            {
                if (HasActiveTask(url, format.FormatId)) { duplicate++; continue; }
                var title = string.IsNullOrWhiteSpace(result.Title) ? url : result.Title;
                if (format.IsImage && !string.IsNullOrWhiteSpace(format.Quality)
                    && !string.Equals(format.Quality, "封面", StringComparison.Ordinal))
                    title += " " + format.Quality;
                _services.Downloads.Start(new DownloadRequest(
                    url, format.FormatId, format.Url, MediaUtil.SafeFileName(title),
                    format.IsImage ? "image" : "video", DownloadDir,
                    result.Id, result.Uploader, result.Source));
                added++;
            }
            Url = url;
            ApplyResult(result);
            RebuildTasks();
            FormatTasksChanged?.Invoke();
            var msg = added > 0
                ? $"手机入队：{result.Title} · 已加入 {added} 个任务"
                : $"手机入队：{result.Title} · 已在队列中";
            if (duplicate > 0 && added > 0) msg += $"（{duplicate} 个重复）";
            Status = msg;
            LanStatus = "";
            ShowLanToast(msg);
            LanNotification?.Invoke(msg, null);
        }
        catch (Exception ex)
        {
            Status = "手机入队失败：" + ex.Message;
            LanStatus = "";
            ShowLanToast("入队失败：" + ex.Message);
            LanNotification?.Invoke("入队失败：" + ex.Message, null);
        }
    }

    
    private void StartLanStatsTimer()
    {
        _lanStatsTimer ??= new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
        _lanStatsTimer.Tick -= OnLanStatsTick;
        _lanStatsTimer.Tick += OnLanStatsTick;
        _lanStatsTimer.Start();
    }

    private void OnLanStatsTick(object? sender, EventArgs e)
    {
        var stats = _lan?.GetScreenStats();
        if (stats is null || stats.Clients <= 0)
        {
            LanHostStatsVisible = false;
            LanHostStatsText = "";
            return;
        }

        var mbps = stats.BytesPerSecond / 1024d / 1024d;
        LanHostStatsText = $"被控中 · 采集 {stats.CaptureFps:0} / 编码 {stats.EncodeFps:0} / 发送 {stats.SendFps:0} fps · {mbps:0.0} MB/s · {(stats.Dxgi ? "DXGI" : "GDI")}";
        LanHostStatsVisible = true;
    }

    
    private async Task LanConnectAsync(LanDevice dev)
    {
        if (_lan is null) return;
        if (_lan.IsConnectedTo(dev.Id))
        {
            SelectedLanDevice = dev;
            LanStatus = "";
            RequestCloseLanDevices?.Invoke();
            return;
        }
        _lanConnectCts?.Cancel();
        var cts = new CancellationTokenSource();
        _lanConnectCts = cts;
        LanPairing = true;
        LanStatus = $"正在请求连接 {dev.Name}，等待对方同意…";
        try
        {
            var sent = await _lan.RequestPairAsync(dev);
            if (!sent)
            {
                if (!cts.IsCancellationRequested)
                {
                    ShowLanToast("连接申请发送失败，请确认对方在线");
                    ResetLanStatus();
                }
                LanPairing = false;
                return;
            }
            for (var i = 0; i < 120 && !cts.IsCancellationRequested; i++) 
            {
                await Task.Delay(1000, cts.Token);
                var result = await _lan.PollPairAsync(dev);
                if (result == "ok" || _lan.IsConnectedTo(dev.Id))
                {
                    
                    LanPairing = false;
                    RequestCloseLanDevices?.Invoke();
                    return;
                }
                if (result == "no")
                {
                    ShowLanToast("对方拒绝了连接申请");
                    ResetLanStatus();
                    LanPairing = false;
                    return;
                }
            }
            if (!cts.IsCancellationRequested)
            {
                ShowLanToast("对方未响应，连接超时");
                ResetLanStatus();
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception ex)
        {
            ShowLanToast("连接失败：" + ex.Message);
            ResetLanStatus();
        }
        LanPairing = false;
    }

    
    private void OnLanConnectionChanged()
    {
        var peer = _lan?.ConnectedPeer;
        LanPairing = false;
        if (peer is not null)
        {
            if (!ReferenceEquals(SelectedLanDevice, peer))
            {
                _lanConnectCts?.Cancel();
                SelectedLanDevice = peer;
            }
            _lanConnectedName = peer.Name;
            _lanLocalDisconnect = false;
            LanDisconnectConfirmVisible = false;
            
            LanDevicePageVisible = true;
            LanStatus = "";
            RequestCloseLanDevices?.Invoke();
            if (IsSelectedLanConnected) _ = RefreshLanFilesAsync();
            LanSyncStatus = "";
            _lanSyncFailureToastShown = false;
            if (LanSyncEnabled && !string.Equals(peer.Kind, "web", StringComparison.OrdinalIgnoreCase))
                _ = SyncLanAsync(peer, false);
        }
        else
        {
            
            var droppedName = SelectedLanDevice?.Name ?? _lanConnectedName ?? "对方";
            var hadPeer = SelectedLanDevice is not null || _lanConnectedName is not null;
            _lanConnectedName = null;
            var local = _lanLocalDisconnect;
            _lanLocalDisconnect = false;
            LanDisconnectConfirmVisible = false;
            AbortLanControl();
            if (SelectedLanDevice is not null) SelectedLanDevice = null;
            LanDevicePageVisible = false;
            _lanSyncGeneration++;
            _lanSyncing = false;
            LanSyncing = false;
            LanSyncStatus = "";
            if (local)
            {
                ShowLanToast("已断开连接");
            }
            else
            {
                ShowLanToast($"{droppedName} 已断开连接");
                if (hadPeer) LanNotification?.Invoke($"{droppedName} 已断开连接", null);
            }
            ResetLanStatus();
        }
        Raise(nameof(IsSelectedLanConnected));
        Raise(nameof(CanRemoteControl));
        Raise(nameof(CanLanSync));
        Raise(nameof(SelectedLanMeta));
        RefreshLanDevices();
    }

    
    private async Task SyncLanAsync(LanDevice? dev, bool manual)
    {
        if (_lan is null) return;
        dev ??= _lan.ConnectedPeer ?? SelectedLanDevice;
        if (dev is null || !_lan.IsConnectedTo(dev.Id))
        {
            if (manual) ShowLanToast("请先连接设备");
            return;
        }
        if (!LanSyncEnabled)
        {
            if (manual) ShowLanToast("同步已关闭，可在连接设置中开启");
            return;
        }
        if (string.Equals(dev.Kind, "web", StringComparison.OrdinalIgnoreCase))
        {
            if (manual) ShowLanToast("网页端会主动发起同步");
            return;
        }
        if (_lanSyncing)
        {
            if (manual) ShowLanToast("正在同步，请稍候…");
            return;
        }
        _lanSyncing = true;
        LanSyncing = true;
        var gen = ++_lanSyncGeneration;
        LanSyncStatus = "同步中…";
        try
        {
            var snapshot = _services.Settings.CreateSyncSnapshot();
            var merged = await _lan.SyncAsync(dev, snapshot);
            if (gen != _lanSyncGeneration) return;
            if (merged is null)
            {
                LanSyncStatus = "";
                if (manual || !_lanSyncFailureToastShown)
                {
                    _lanSyncFailureToastShown = true;
                    ShowLanToast("同步失败：对方未开启同步或连接已断开");
                }
                return;
            }
            _services.Settings.ApplyMergedSyncSnapshot(merged);
            Dispatch(() =>
            {
                if (gen != _lanSyncGeneration) return;
                ApplySyncedSettingsUi();
                var history = _services.Settings.History;
                var fav = history.Count(h => h.Favorite);
                LanSyncStatus = "";
                _lanSyncFailureToastShown = false;
                if (manual)
                    ShowLanToast($"同步完成：{history.Count} 条历史" + (fav > 0 ? $"，{fav} 条收藏" : ""));
            });
        }
        catch (Exception ex)
        {
            if (gen == _lanSyncGeneration)
            {
                LanSyncStatus = "";
                if (manual) ShowLanToast("同步失败：" + ex.Message);
            }
        }
        finally
        {
            if (gen == _lanSyncGeneration)
            {
                _lanSyncing = false;
                LanSyncing = false;
            }
        }
    }

    
    private void ApplySyncedSettingsUi()
    {
        App.ApplyTheme(_services.Settings.Theme);
        Raise(nameof(IsDarkTheme));
        Raise(nameof(ThemeText));
        Raise(nameof(ThemeIcon));
        Raise(nameof(IsPinkAccent));
        Raise(nameof(IsAmberAccent));
        Raise(nameof(NameTemplate));
        Raise(nameof(ParseTtlSeconds));
        Raise(nameof(SubtitleDelayMs));
        Raise(nameof(SubtitleFontScalePct));
        Raise(nameof(SubtitleStroke));
        Raise(nameof(SubtitleBg));
        Raise(nameof(SubtitleBottomPct));
        Raise(nameof(QueueMode));
        RebuildRecent();
        RebuildHistory();
    }

    
    private void ShowLanDevicesPage()
    {
        StopLanControl();
        SelectedLanDevice = null;
        LanFilesVisible = false;
        LanDevicePageVisible = false;
    }

    
    private void ShowLanToast(string text)
    {
        if (string.IsNullOrWhiteSpace(text)) return;
        Dispatch(() =>
        {
            LanToastText = text;
            LanToastVisible = true;
            if (_lanToastTimer is null)
            {
                _lanToastTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(5) };
                _lanToastTimer.Tick += (_, _) =>
                {
                    _lanToastTimer?.Stop();
                    LanToastVisible = false;
                };
            }
            _lanToastTimer.Stop();
            _lanToastTimer.Start();
        });
    }

    
    private void ResetLanStatus()
    {
        if (_lan?.ConnectedPeer is not null)
        {
            LanStatus = "";
            return;
        }
        LanStatus = LanDevices.Count == 0 ? "正在发现附近设备…" : "点设备发起连接";
    }

    
    private void RequestDisconnectLan()
    {
        if (_lan?.ConnectedPeer is null && SelectedLanDevice is null) return;
        
        RequestCloseLanDevices?.Invoke();
        LanDisconnectConfirmVisible = true;
    }

    
    private void DisconnectLan()
    {
        _lanConnectCts?.Cancel();
        _lanLocalDisconnect = true;
        _lan?.Disconnect();
        if (_lan?.ConnectedPeer is null)
        {
            _lanConnectedName = null;
            SelectedLanDevice = null;
            LanDevicePageVisible = false;
            ShowLanToast("已断开连接");
            ResetLanStatus();
        }
    }

    private void DecideIncomingPair(bool accept)
    {
        if (_lan is null || IncomingPair is null) return;
        var req = IncomingPair;
        IncomingPair = null;
        RequestClosePairDialog?.Invoke();
        _lan.DecidePair(req.Id, accept); 
        if (!accept) ShowLanToast($"已拒绝 {req.Name} 的连接申请");
        else LanStatus = $"正在连接 {req.Name}…";
    }

    
    private void DecideIncomingControl(bool accept)
    {
        if (_lan is null || IncomingControl is null) return;
        var req = IncomingControl;
        IncomingControl = null;
        RequestCloseControlDialog?.Invoke();
        if (!_lan.DecideControl(req.RequestId, accept))
        {
            ShowLanToast("该远控申请已失效");
            return;
        }
        ShowLanToast(accept
            ? $"已允许 {req.Name} 远程控制本机"
            : $"已拒绝 {req.Name} 的远控申请");
    }

    
    public event Action? RequestCloseLanDevices;
    
    public event Action? RequestClosePairDialog;

    private void RefreshLanDevices()
    {
        if (_lan is null) return;
        var list = _lan.Devices;
        
        for (var i = LanDevices.Count - 1; i >= 0; i--)
        {
            var latest = list.FirstOrDefault(d => d.Id == LanDevices[i].Id);
            if (latest is null) LanDevices.RemoveAt(i);
            else if (!ReferenceEquals(latest, LanDevices[i]))
            {
                LanDevices[i].Name = latest.Name;
                LanDevices[i].Kind = latest.Kind;
                LanDevices[i].Ip = latest.Ip;
                LanDevices[i].Port = latest.Port;
                LanDevices[i].LastSeen = latest.LastSeen;
                LanDevices[i].IsConnected = latest.IsConnected;
            }
        }
        foreach (var d in list)
            if (!LanDevices.Any(x => x.Id == d.Id)) LanDevices.Add(d);
        
        
        if (_selectedLan is not null && !LanDevices.Contains(_selectedLan))
        {
            var match = LanDevices.FirstOrDefault(d => d.Id == _selectedLan.Id);
            if (match is not null) { _selectedLan = match; Raise(nameof(SelectedLanDevice)); }
        }
        Raise(nameof(HasNoLanDevices));
        Raise(nameof(IsSelectedLanConnected));
        Raise(nameof(CanRemoteControl));
        Raise(nameof(SelectedLanMeta));

        
        var added = false;
        foreach (var d in list) if (_lanKnownDeviceIds.Add(d.Id)) added = true;
        if (!_lanDevicesSeeded) { _lanDevicesSeeded = true; return; }
        if (added && LanNotifyAvailable && _lan.ConnectedPeer is null)
            LanNotification?.Invoke("附近有设备可以连接，打开互传与远控查看", null);
    }

    
    private void LoadReceivedFiles()
    {
        LanRemoteFiles.Clear();
        LanFilesMessage = "";
        if (_lan is null) return;
        try
        {
            var root = _lan.ShareRoot;
            if (!Directory.Exists(root))
            {
                LanFilesMessage = "还没有收到文件";
                return;
            }
            foreach (var file in Directory.GetFiles(root)
                         .Select(f => new FileInfo(f))
                         .OrderByDescending(f => f.LastWriteTime))
            {
                LanRemoteFiles.Add(new LanFileEntry
                {
                    Name = file.Name,
                    Path = "",
                    LocalPath = file.FullName,
                    IsDir = false,
                    Size = file.Length
                });
            }
            if (LanRemoteFiles.Count == 0) LanFilesMessage = "还没有收到文件";
        }
        catch (Exception ex)
        {
            LanFilesMessage = "读取失败：" + ex.Message;
        }
    }

    private async Task RefreshLanFilesAsync()
    {
        LanRemoteFiles.Clear();
        LanFilesMessage = "";
        if (_lan is null || SelectedLanDevice is null) return;
        LanBusy = true;
        LanStatus = "正在读取对方文件…";
        try
        {
            var dir = _lanDirStack.Count == 0 ? "" : EncodeLan(string.Join("/", _lanDirStack));
            var files = await _lan.ListRemoteAsync(SelectedLanDevice, dir);
            if (files is null)
            {
                
                LanFilesMessage = "读取失败，请检查连接后重试";
                LanStatus = LanFilesMessage;
                return;
            }
            foreach (var f in files) LanRemoteFiles.Add(f);
            if (files.Count == 0)
            {
                LanFilesMessage = "该目录为空";
                LanStatus = "该目录为空";
            }
            else
            {
                LanStatus = $"文件 {files.Count} 项";
            }
        }
        catch (Exception ex)
        {
            LanFilesMessage = "读取失败：" + ex.Message;
            LanStatus = LanFilesMessage;
        }
        finally { LanBusy = false; }
    }

    private async Task DownloadLanAsync(LanFileEntry entry)
    {
        if (_lan is null || SelectedLanDevice is null) return;
        LanBusy = true;
        LanTransferring = true;
        LanTransferProgress = 0;
        LanStatus = $"正在接收 {entry.Name}…";
        try
        {
            var local = Path.Combine(DownloadDir, entry.Name);
            var ok = await _lan.DownloadAsync(SelectedLanDevice, entry, local,
                new Progress<double>(p =>
                {
                    LanTransferProgress = Math.Clamp(p, 0, 1);
                    LanStatus = $"正在接收 {entry.Name} · {p:P0}";
                }));
            LanStatus = ok ? $"已接收：{entry.Name}" : "接收失败";
            if (ok) RefreshLocal();
        }
        finally { LanBusy = false; LanTransferring = false; }
    }

    private async Task UploadLanAsync()
    {
        if (_lan is null || SelectedLanDevice is null) return;
        if (!_lan.IsConnectedTo(SelectedLanDevice.Id)) { LanStatus = "请先连接设备，再发送文件"; return; }
        var lifetime = Application.Current?.ApplicationLifetime as IClassicDesktopStyleApplicationLifetime;
        if (lifetime?.MainWindow?.StorageProvider is not { } storage) return;
        var files = await storage.OpenFilePickerAsync(new FilePickerOpenOptions { AllowMultiple = true, Title = "选择要发送的文件" });
        var paths = files.Select(f => f.TryGetLocalPath()).Where(p => !string.IsNullOrEmpty(p)).ToList();
        if (paths.Count == 0) return;
        LanBusy = true;
        try
        {
            foreach (var path in paths)
            {
                var name = Path.GetFileName(path!);
                LanStatus = $"正在发送 {name}…";
                LanTransferring = true;
                LanTransferProgress = 0;
                var ok = await _lan.UploadAsync(SelectedLanDevice, path!,
                    new Progress<double>(p =>
                    {
                        LanTransferProgress = Math.Clamp(p, 0, 1);
                        LanStatus = $"正在发送 {name} · {p:P0}";
                    }));
                LanStatus = ok ? $"已发送：{name}" : "发送失败";
            }
            await RefreshLanFilesAsync();
        }
        finally { LanBusy = false; LanTransferring = false; }
    }

    private async Task SendLanTextAsync(string text)
    {
        if (_lan is null) return;
        var dev = SelectedLanDevice ?? _lan.ConnectedPeer;
        if (dev is null) { LanStatus = "请先连接一台设备"; return; }
        if (!_lan.IsConnectedTo(dev.Id)) { LanStatus = "请先连接设备，再发送文本"; return; }
        if (string.IsNullOrWhiteSpace(text)) { LanStatus = "请先输入要发送的文本"; return; }
        LanStatus = "正在发送文本…";
        var ok = await _lan.SendTextAsync(dev, text);
        LanStatus = ok ? "已发送，对方已写入剪贴板" : "发送失败，请确认对方在线";
        if (ok) LanTextDraft = "";
    }

    private async Task PasteClipboardToLanDraftAsync()
    {
        var text = await ReadClipboardTextAsync();
        if (string.IsNullOrEmpty(text)) { LanStatus = "剪贴板里没有文本"; return; }
        LanTextDraft = text;
    }

    private static async Task<string> ReadClipboardTextAsync()
    {
        try
        {
            if (Application.Current?.ApplicationLifetime is IClassicDesktopStyleApplicationLifetime
                { MainWindow: { Clipboard: { } clipboard } })
                return await clipboard.TryGetTextAsync() ?? "";
        }
        catch { }
        return "";
    }

    private static async Task SetClipboardTextAsync(string text)
    {
        try
        {
            if (Application.Current?.ApplicationLifetime is IClassicDesktopStyleApplicationLifetime
                { MainWindow: { Clipboard: { } clipboard } })
                await clipboard.SetTextAsync(text);
        }
        catch { }
    }

    private async Task StartLanControlAsync()
    {
        if (_lan is null || SelectedLanDevice is null) return;
        if (IsRemoteControlling || LanControlPending) return;
        var dev = SelectedLanDevice;
        
        if (!_lan.IsConnectedTo(dev.Id))
        {
            LanStatus = "请先连接设备，再发起远程控制";
            return;
        }
        LanFilesVisible = false;
        _lanControlCts?.Cancel();
        var cts = new CancellationTokenSource();
        _lanControlCts = cts;
        LanControlPending = true;
        LanStatus = $"正在请求 {dev.Name} 授权远程控制…";
        try
        {
            var start = await _lan.RequestControlAsync(dev);
            if (cts.IsCancellationRequested)
            {
                if (start is not null) await _lan.StopControlAsync(dev, start.Cid);
                return;
            }
            if (start is null) { LanStatus = "远控请求发送失败，请确认对方在线"; return; }
            if (start.Result == "busy") { LanStatus = $"{dev.Name} 正在被其他设备控制"; return; }
            if (start.Result != "ok" && start.Result != "wait")
            {
                LanStatus = "对方没有允许远程控制";
                return;
            }

            _lanControlCid = start.Cid;
            var result = start.Result;
            if (result != "ok")
                LanStatus = $"已发送远控申请，等待 {dev.Name} 同意…";

            var deadline = DateTime.UtcNow.AddSeconds(60);
            while (result != "ok")
            {
                if (cts.IsCancellationRequested) return;
                if (DateTime.UtcNow >= deadline)
                {
                    LanStatus = "等待对方授权超时";
                    return;
                }
                try { await Task.Delay(700, cts.Token); }
                catch (OperationCanceledException) { return; }
                result = await _lan.PollControlAsync(dev, start.Cid);
                if (result == "no") { LanStatus = "对方拒绝或未完成屏幕共享授权"; return; }
                if (result == "busy") { LanStatus = "对方正在被其他设备控制"; return; }
            }

            if (cts.IsCancellationRequested) return;
            IsRemoteControlling = true;
            LanStatus = "远控中 · 实时画面";
            
            var useH264 = true;
            var h264Worked = false;
            var usedStream = false;
            var reconnectFailures = 0;
            while (IsRemoteControlling && !cts.IsCancellationRequested)
            {
                var streamCts = CancellationTokenSource.CreateLinkedTokenSource(cts.Token);
                _lanStreamCts = streamCts;
                try
                {
                    bool gotFrame;
                    if (useH264)
                    {
                        StartLanH264Pipeline();
                        
                        if (!h264Worked)
                        {
                            _ = Task.Run(async () =>
                            {
                                try
                                {
                                    await Task.Delay(4000, streamCts.Token);
                                    if (!_lanH264EverDecoded) streamCts.Cancel();
                                }
                                catch { }
                            });
                        }
                        var h264 = await _lan.StreamScreenH264Async(dev, (bytes, length, keyframe) =>
                        {
                            if (IsRemoteControlling && !cts.IsCancellationRequested)
                                SubmitLanH264(bytes, length, keyframe);
                            return Task.CompletedTask;
                        }, LanQuality, LanFps, streamCts.Token);
                        gotFrame = h264.GotFrame;
                        if (cts.IsCancellationRequested || !IsRemoteControlling) return;
                        
                        if (streamCts.IsCancellationRequested)
                        {
                            if (_lanH264Fatal || (!h264Worked && !_lanH264EverDecoded))
                                useH264 = false;
                            reconnectFailures = 0;
                            continue;
                        }
                        if (!h264.Supported)
                        {
                            
                            useH264 = false;
                            reconnectFailures = 0;
                            continue;
                        }
                        if (gotFrame)
                        {
                            h264Worked = true;
                            usedStream = true;
                            reconnectFailures = 0;
                        }
                        else if (!h264Worked)
                        {
                            
                            useH264 = false;
                            reconnectFailures = 0;
                            continue;
                        }
                    }
                    else
                    {
                        gotFrame = await _lan.StreamScreenAsync(dev, (bytes, length) =>
                        {
                            if (IsRemoteControlling && !cts.IsCancellationRequested)
                                ShowLanScreenFrame(bytes, length, pooled: true);
                            else
                                System.Buffers.ArrayPool<byte>.Shared.Return(bytes);
                            return Task.CompletedTask;
                        }, LanQuality, LanFps, streamCts.Token);
                        if (cts.IsCancellationRequested || !IsRemoteControlling) return;
                        
                        if (streamCts.IsCancellationRequested)
                        {
                            reconnectFailures = 0;
                            continue;
                        }
                        if (gotFrame)
                        {
                            usedStream = true;
                            reconnectFailures = 0;
                        }
                    }

                    
                    var state = await _lan.PollControlAsync(dev, start.Cid);
                    if (cts.IsCancellationRequested || !IsRemoteControlling) return;
                    if (state == "no") { LanStatus = "对方已停止屏幕共享"; return; }
                    if (state == "busy") { LanStatus = "对方正在被其他设备控制"; return; }

                    if (!usedStream) break; 
                    if (++reconnectFailures >= 5) { LanStatus = "远控画面连接中断"; return; }
                    try { await Task.Delay(400, cts.Token); }
                    catch (OperationCanceledException) { return; }
                }
                finally
                {
                    StopLanH264Pipeline();
                    if (ReferenceEquals(_lanStreamCts, streamCts)) _lanStreamCts = null;
                    streamCts.Dispose();
                }
            }

            if (cts.IsCancellationRequested || !IsRemoteControlling) return;
            var ticks = 0;
            while (IsRemoteControlling && !cts.IsCancellationRequested)
            {
                var bytes = await _lan.GetScreenAsync(dev, LanQuality);
                if (cts.IsCancellationRequested || !IsRemoteControlling) break;
                if (bytes is not null) ShowLanScreenFrame(bytes, bytes.Length, pooled: false);
                
                if (++ticks % 8 == 0)
                {
                    var polled = await _lan.PollControlAsync(dev, start.Cid);
                    if (cts.IsCancellationRequested || !IsRemoteControlling) break;
                    if (polled == "no")
                    {
                        LanStatus = "对方已停止屏幕共享";
                        break;
                    }
                }
                try { await Task.Delay(250, cts.Token); }
                catch (OperationCanceledException) { break; }
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception ex) { LanStatus = "远控失败：" + ex.Message; }
        finally
        {
            LanControlPending = false;
            IsRemoteControlling = false;
            ClearLanScreenFrame();
            
            var cid = _lanControlCid;
            _lanControlCid = null;
            if (cid is not null) _ = _lan.StopControlAsync(dev, cid);
        }
    }

    private void StopLanControl()
    {
        _lanControlCts?.Cancel();
        _lanControlCts = null;
        try { _lanStreamCts?.Cancel(); } catch { }
        _lanStreamCts = null;
        var cid = _lanControlCid;
        _lanControlCid = null;
        var dev = SelectedLanDevice;
        IsRemoteControlling = false;
        LanControlPending = false;
        ClearLanScreenFrame();
        if (cid is not null && dev is not null && _lan is not null)
            _ = _lan.StopControlAsync(dev, cid);
        LanStatus = "已停止远控";
    }

    
    private void SaveLanScreenshot()
    {
        var frame = _lanScreenFrame;
        if (frame is null)
        {
            LanStatus = "远控画面还没有准备好";
            return;
        }
        try
        {
            var dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyPictures), "VSP");
            Directory.CreateDirectory(dir);
            var path = Path.Combine(dir, $"远控截图_{DateTime.Now:yyyyMMdd_HHmmss_fff}.png");
            frame.Save(path, PngBitmapEncoderOptions.Default);
            LanStatus = "远控截图已保存：" + path;
            LanNotification?.Invoke("远控截图已保存", path);
        }
        catch (Exception ex)
        {
            LanStatus = "截图保存失败：" + ex.Message;
        }
    }

    
    private void AbortLanControl()
    {
        _lanControlCts?.Cancel();
        _lanControlCts = null;
        try { _lanStreamCts?.Cancel(); } catch { }
        _lanStreamCts = null;
        _lanControlCid = null;
        LanControlPending = false;
        IsRemoteControlling = false;
        ClearLanScreenFrame();
    }

    private async Task LanTapAsync(object? p)
    {
        if (_lan is null || SelectedLanDevice is null) return;
        
        if (p is not ValueTuple<double, double> xy) return;
        await _lan.SendInputAsync(SelectedLanDevice, new { a = "tap", x = xy.Item1, y = xy.Item2 });
    }

    private async Task LanSwipeAsync(object? p)
    {
        if (_lan is null || SelectedLanDevice is null) return;
        
        if (p is not ValueTuple<double, double, double, double> s) return;
        await _lan.SendInputAsync(SelectedLanDevice,
            new { a = "swipe", x1 = s.Item1, y1 = s.Item2, x2 = s.Item3, y2 = s.Item4 });
    }

    private async Task LanSendKeyAsync(string key)
    {
        if (_lan is null || SelectedLanDevice is null) return;
        await _lan.SendInputAsync(SelectedLanDevice, new { a = "key", k = key });
    }

    private static string EncodeLan(string s) => Convert.ToBase64String(System.Text.Encoding.UTF8.GetBytes(s));
    private static string? DecodeLan(string? s)
    {
        if (string.IsNullOrEmpty(s)) return null;
        try { return System.Text.Encoding.UTF8.GetString(Convert.FromBase64String(s)); } catch { return null; }
    }

    private void StartLanH264Pipeline()
    {
        lock (_lanH264Lock)
        {
            if (_lanH264Running) return;
            _lanH264Queue.Clear();
            _lanH264NeedKey = false;
            _lanH264Fatal = false;
            _lanH264EverDecoded = false;
            _lanH264Units = 0;
            _lanH264Running = true;
            var generation = ++_lanH264Generation;
            _lanH264Thread = new Thread(() => LanH264Loop(generation))
            {
                IsBackground = true,
                Name = "vsp-h264-decode"
            };
            _lanH264Thread.Start();
        }
    }

    private void StopLanH264Pipeline()
    {
        Thread? thread;
        lock (_lanH264Lock)
        {
            if (!_lanH264Running && _lanH264Thread is null) return;
            _lanH264Running = false;
            _lanH264Generation++;
            _lanH264Queue.Clear();
            Monitor.PulseAll(_lanH264Lock);
            thread = _lanH264Thread;
            _lanH264Thread = null;
        }
        if (thread is not null && thread != Thread.CurrentThread)
        {
            try { thread.Join(800); } catch { }
        }
    }

    
    private void SubmitLanH264(byte[] data, int length, bool keyframe)
    {
        if (length <= 0) return;
        var copy = new byte[length];
        Buffer.BlockCopy(data, 0, copy, 0, length);
        lock (_lanH264Lock)
        {
            if (!_lanH264Running) return;
            if (_lanH264Queue.Count > 90)
            {
                _lanH264Queue.Clear();
                _lanH264NeedKey = true;
            }
            if (_lanH264NeedKey)
            {
                if (!keyframe) return;
                _lanH264NeedKey = false;
            }
            _lanH264Queue.Enqueue(new LanH264Unit(copy, length, keyframe));
            Monitor.PulseAll(_lanH264Lock);
        }
    }

    private void LanH264Loop(int generation)
    {
        H264MfDecoder? decoder = null;
        try
        {
            while (true)
            {
                LanH264Unit? unit;
                lock (_lanH264Lock)
                {
                    while (_lanH264Running && _lanH264Queue.Count == 0)
                        Monitor.Wait(_lanH264Lock, 50);
                    if (!_lanH264Running || generation != _lanH264Generation) break;
                    unit = _lanH264Queue.Dequeue();
                }
                if (!IsRemoteControlling) break;
                if (decoder is null)
                {
                    try { decoder = new H264MfDecoder(720, 1280, Math.Clamp(LanFps, 30, 120)); }
                    catch { continue; }
                }
                var ok = false;
                try
                {
                    ok = decoder.Decode(unit.Data, unit.Length, unit.Keyframe,
                        IsLanH264FrameWanted, (bgra, width, height, stride) =>
                            ShowLanH264Frame(generation, bgra, width, height, stride));
                }
                catch { ok = false; }
                if (decoder.OutputCount > 0) _lanH264EverDecoded = true;
                _lanH264Units++;
                if (ok && !_lanH264EverDecoded && _lanH264Units >= 120)
                {
                    
                    ok = false;
                }
                if (ok) continue;
                if (generation != Volatile.Read(ref _lanH264Generation)) break;
                _lanH264Fatal = true;
                try { _lanStreamCts?.Cancel(); } catch { }
                try { decoder.Dispose(); } catch { }
                decoder = null;
                lock (_lanH264Lock)
                {
                    _lanH264NeedKey = true;
                    _lanH264Queue.Clear();
                }
                
                break;
            }
        }
        finally
        {
            try { decoder?.Dispose(); } catch { }
        }
    }

    
    private bool IsLanH264FrameWanted()
    {
        lock (_lanFrameLock)
        {
            return _lanPendingFrame is null && !_lanFrameUiScheduled;
        }
    }

    private void ShowLanH264Frame(int generation, byte[] bgra, int width, int height, int sourceStride)
    {
        if (!IsRemoteControlling || width <= 0 || height <= 0) return;
        lock (_lanH264Lock)
        {
            
            if (generation != _lanH264Generation) return;
        }
        WriteableBitmap? bitmap = null;
        try
        {
            bitmap = new WriteableBitmap(new PixelSize(width, height), new Vector(96, 96),
                PixelFormat.Bgra8888, AlphaFormat.Opaque);
            using (var frame = bitmap.Lock())
            {
                var rowBytes = width * 4;
                for (var y = 0; y < height; y++)
                {
                    Marshal.Copy(bgra, y * sourceStride,
                        IntPtr.Add(frame.Address, y * frame.RowBytes), rowBytes);
                }
            }
        }
        catch
        {
            bitmap?.Dispose();
            return;
        }

        lock (_lanFrameLock)
        {
            if (!IsRemoteControlling)
            {
                bitmap.Dispose();
                return;
            }
            var old = _lanPendingFrame;
            _lanPendingFrame = bitmap;
            if (old is not null && !ReferenceEquals(old, bitmap)) old.Dispose();
            if (!_lanFrameUiScheduled)
            {
                _lanFrameUiScheduled = true;
                Dispatcher.UIThread.Post(ApplyPendingLanFrame, DispatcherPriority.Render);
            }
        }
    }

    
    
    
    
    private void ShowLanScreenFrame(byte[] bytes, int length, bool pooled)
    {
        var next = new EncodedLanFrame(bytes, length, pooled);
        var old = Interlocked.Exchange(ref _lanLatestFrame, next);
        if (old is not null) ReturnLanFrame(old);
        if (Interlocked.CompareExchange(ref _lanDecodeBusy, 1, 0) != 0) return;
        _ = Task.Run(DecodeLatestLanFrame);
    }

    private static void ReturnLanFrame(EncodedLanFrame frame)
    {
        
        if (frame.Pooled) System.Buffers.ArrayPool<byte>.Shared.Return(frame.Data);
    }

    
    private void DecodeLatestLanFrame()
    {
        try
        {
            while (true)
            {
                var pending = Interlocked.Exchange(ref _lanLatestFrame, null);
                if (pending is null || !IsRemoteControlling)
                {
                    if (pending is not null) ReturnLanFrame(pending);
                    return;
                }

                Bitmap? decoded = null;
                try
                {
                    using var ms = new MemoryStream(pending.Data, 0, pending.Length, writable: false);
                    decoded = new Bitmap(ms);
                }
                catch { }
                finally
                {
                    ReturnLanFrame(pending);
                }
                if (decoded is null) continue;

                var frame = decoded;
                lock (_lanFrameLock)
                {
                    
                    
                    while (_lanPendingFrame is not null && IsRemoteControlling)
                        Monitor.Wait(_lanFrameLock, 20);
                    if (!IsRemoteControlling)
                    {
                        frame.Dispose();
                        return;
                    }
                    _lanPendingFrame = frame;
                    if (!_lanFrameUiScheduled)
                    {
                        _lanFrameUiScheduled = true;
                        Dispatcher.UIThread.Post(ApplyPendingLanFrame, DispatcherPriority.Render);
                    }
                }
            }
        }
        finally
        {
            Volatile.Write(ref _lanDecodeBusy, 0);
            
            if (Volatile.Read(ref _lanLatestFrame) is not null &&
                Interlocked.CompareExchange(ref _lanDecodeBusy, 1, 0) == 0)
                _ = Task.Run(DecodeLatestLanFrame);
        }
    }

    private void ApplyPendingLanFrame()
    {
        Bitmap? frame;
        lock (_lanFrameLock)
        {
            frame = _lanPendingFrame;
            _lanPendingFrame = null;
            _lanFrameUiScheduled = false;
            
            Monitor.PulseAll(_lanFrameLock);
        }
        if (frame is null) return;
        if (!IsRemoteControlling)
        {
            frame.Dispose();
            return;
        }
        var old = _lanScreenFrame;
        LanScreenFrame = frame;
        
        if (old is not null)
            Dispatcher.UIThread.Post(() => { try { old.Dispose(); } catch { } }, DispatcherPriority.Background);
        CountLanFrame();
    }

    private void CountLanFrame()
    {
        var now = Environment.TickCount64;
        if (_lanFpsWindowStart == 0) _lanFpsWindowStart = now;
        _lanFpsFrames++;
        var elapsed = now - _lanFpsWindowStart;
        if (elapsed < 1000) return;
        LanStreamFps = (int)Math.Round(_lanFpsFrames * 1000.0 / elapsed);
        _lanFpsWindowStart = now;
        _lanFpsFrames = 0;
    }

    private void ClearLanScreenFrame()
    {
        StopLanH264Pipeline();
        var latest = Interlocked.Exchange(ref _lanLatestFrame, null);
        if (latest is not null) ReturnLanFrame(latest);
        Bitmap? pending;
        lock (_lanFrameLock)
        {
            pending = _lanPendingFrame;
            _lanPendingFrame = null;
            _lanFrameUiScheduled = false;
            Monitor.PulseAll(_lanFrameLock);
        }
        if (pending is not null) pending.Dispose();
        Dispatch(() =>
        {
            var old = _lanScreenFrame;
            LanScreenFrame = null;
            LanStreamFps = 0;
            _lanFpsWindowStart = 0;
            _lanFpsFrames = 0;
            if (old is not null)
                Avalonia.Threading.Dispatcher.UIThread.Post(() => { try { old.Dispose(); } catch { } }, Avalonia.Threading.DispatcherPriority.Background);
        });
    }

    private static void Dispatch(Action a)
    {
        
        
        if (Application.Current is null) return;
        try
        {
            var disp = Avalonia.Threading.Dispatcher.UIThread;
            if (disp.CheckAccess()) a();
            else disp.Invoke(a);
        }
        catch
        {
            
        }
    }
}
