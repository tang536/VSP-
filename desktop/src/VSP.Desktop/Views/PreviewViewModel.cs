using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Runtime.CompilerServices;
using System.Text;
using System.Text.Json;
using System.Windows.Input;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Media.Imaging;
using Avalonia.Threading;
using LibVLCSharp.Shared;
using VSP.Core;

namespace VSP.Desktop.Views;

public sealed record PreviewRequest(string Title, string Url, bool IsImage,
    bool IsAudio = false, string CoverUrl = "", string ResumeKey = "", string AudioUrl = "",
    string PageUrl = "", string LocalPath = "", IReadOnlyList<ChapterInfo>? Chapters = null);

/// <summary>队列条目：直链条目直接返回请求；合集条目在轮到它时才解析。</summary>
public sealed class PreviewQueueItem : INotifyPropertyChanged
{
    private bool _isCurrent;

    public PreviewQueueItem(string title, Func<CancellationToken, Task<PreviewRequest>>? resolve = null)
    {
        Title = title;
        Resolve = resolve;
    }

    public string Title { get; }
    public Func<CancellationToken, Task<PreviewRequest>>? Resolve { get; }
    public ICommand? SelectCommand { get; set; }
    public bool IsCurrent
    {
        get => _isCurrent;
        set
        {
            if (_isCurrent == value) return;
            _isCurrent = value;
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(IsCurrent)));
        }
    }

    public event PropertyChangedEventHandler? PropertyChanged;
}

public sealed class PreviewViewModel : INotifyPropertyChanged
{
    private PreviewRequest _request;
    private readonly PlaybackStore? _store;
    private readonly SettingsService? _settings;
    private readonly IReadOnlyList<PreviewQueueItem> _queue;
    private int _queueIndex;
    private int _queueMode;
    private int _sourceGeneration;
    private bool _switching;
    private bool _stopAfterCurrent;
    private DateTime _sleepDeadline;
    private string _sleepTimerText = "定时";
    private bool _hasSleepTimer;
    private long _pendingSeekMs;
    private bool _pendingPause;
    private int _subtitleDelayMs;
    private int _subtitleFontScalePct = 100;
    private bool _subtitleStroke = true;
    private bool _subtitleBg = true;
    private int _subtitleBottomPct = 46;
    private readonly DispatcherTimer _timer;
    private bool _resumeApplied;
    private bool _autoSubtitleTried;
    private DateTime _lastPositionSave = DateTime.MinValue;
    private string _subtitlePath = "";
    private MediaPlayer? _player;
    private Media? _media;
    private LibVLC? _libvlc;
    private bool _seeking;
    private bool _disposed;
    private string _error = "";
    private Bitmap? _imageBitmap;
    private Bitmap? _coverBitmap;
    private double _position;
    private double _volume = 100;
    private bool _isMuted;
    private bool _isPlaying;
    private bool _isFullScreen;
    private string _elapsedText = "00:00";
    private string _durationText = "00:00";
    private bool _volumePopupOpen;
    private bool _isLoading;
    private readonly DispatcherTimer _hideControlsTimer;
    private bool _controlsPressed;
    private bool _areControlsVisible = true;
    private double _controlsOpacity = 1;
    private double _playbackRate = 1.0;
    private string _snapshotMessage = "";
    private readonly DispatcherTimer _snapshotMessageTimer;
    private readonly PythonEngine? _engine;
    private readonly string _proxy;
    private readonly string _cookieFile;
    private string _clipStartInput = "";
    private string _clipEndInput = "";
    private bool _splitChapters;
    private bool _clipExporting;
    private bool _aiBusy;
    private string _aiNotice = "";
    private string _aiTargetLang = "zh-CN";
    private bool _aiBilingual;
    private string _aiSubtitleInput = "";
    private string _aiResultText = "";

    private static readonly double[] PlaybackRates = [1.0, 1.25, 1.5, 2.0, 0.75];

    public event PropertyChangedEventHandler? PropertyChanged;
    public event Action? CloseRequested;
    public event Action? SubtitleRequested;
    /// <summary>切换条目前：View 必须先摘掉 VideoView 并调用 ReleasePlayer。</summary>
    public event Action? SourceChanging;
    /// <summary>新条目已就绪：View 重新创建 Media / MediaPlayer。</summary>
    public event Action? SourceChanged;

    public string Title => _request.Title;
    public string Url => _request.Url;
    public string AudioUrl => _request.AudioUrl;
    private string ResumeKey => _request.ResumeKey ?? "";
    public bool IsImage => _request.IsImage;
    public bool IsAudio => _request.IsAudio;
    public bool IsVideo => !_request.IsImage && !_request.IsAudio;
    public ICommand PlayPauseCommand { get; }
    public ICommand StopCommand { get; }
    public ICommand ToggleMuteCommand { get; }
    public ICommand ToggleVolumePopupCommand { get; }
    public ICommand CloseCommand { get; }
    public ICommand ToggleFullScreenCommand { get; }
    public ICommand SeekBackCommand { get; }
    public ICommand SeekForwardCommand { get; }
    public ICommand CycleRateCommand { get; }
    public ICommand SnapshotCommand { get; }
    public ICommand ClipCommand { get; }
    public ICommand ChooseSubtitleCommand { get; }
    public ICommand DisableSubtitleCommand { get; }
    public ICommand NextCommand { get; }
    public ICommand PreviousCommand { get; }
    public ICommand ToggleQueueModeCommand { get; }
    public ICommand SelectQueueCommand { get; }
    public ICommand SleepTimerCommand { get; }
    public ICommand StopAfterCurrentCommand { get; }
    public ICommand CancelSleepCommand { get; }
    public ICommand AdjustSubtitleCommand { get; }
    public ICommand SplitChaptersCommand { get; }
    public ICommand AiTranscribeCommand { get; }
    public ICommand AiTranslateCommand { get; }
    public ICommand AiSummarizeCommand { get; }

    public IReadOnlyList<PreviewQueueItem> Queue => _queue;
    public bool HasQueue => _queue.Count > 1;
    public string QueueText => HasQueue ? $"{_queueIndex + 1}/{_queue.Count}" : "";
    public int QueueMode
    {
        get => _queueMode;
        set
        {
            var mode = Math.Clamp(value, 0, 2);
            if (_queueMode == mode) return;
            _queueMode = mode;
            if (_settings is not null) _settings.QueueMode = mode;
            Raise(nameof(QueueMode));
            Raise(nameof(QueueModeText));
        }
    }
    public string QueueModeText => QueueMode switch
    {
        1 => "列表循环",
        2 => "单曲循环",
        _ => "顺序播放",
    };

    public string SleepTimerText { get => _sleepTimerText; private set => Set(ref _sleepTimerText, value); }
    public bool HasSleepTimer { get => _hasSleepTimer; private set => Set(ref _hasSleepTimer, value); }

    public int SubtitleDelayMs
    {
        get => _subtitleDelayMs;
        set
        {
            var v = Math.Clamp(value, -30000, 30000);
            if (_subtitleDelayMs == v) return;
            _subtitleDelayMs = v;
            if (_settings is not null) _settings.SubtitleDelayMs = v;
            Raise(nameof(SubtitleDelayMs));
            Raise(nameof(SubtitleDelayText));
            ApplySpuDelay();
        }
    }
    public string SubtitleDelayText => $"字幕延迟 {SubtitleDelayMs / 1000.0:0.0#}s";
    public int SubtitleFontScalePct
    {
        get => _subtitleFontScalePct;
        set
        {
            var v = Math.Clamp(value, 70, 180);
            if (_subtitleFontScalePct == v) return;
            _subtitleFontScalePct = v;
            if (_settings is not null) _settings.SubtitleFontScalePct = v;
            Raise(nameof(SubtitleFontScalePct));
            Raise(nameof(SubtitleStyleText));
            ReloadForSubtitleStyle();
        }
    }
    public bool SubtitleStroke
    {
        get => _subtitleStroke;
        set
        {
            if (_subtitleStroke == value) return;
            _subtitleStroke = value;
            if (_settings is not null) _settings.SubtitleStroke = value;
            Raise(nameof(SubtitleStroke));
            Raise(nameof(SubtitleStyleText));
            ReloadForSubtitleStyle();
        }
    }
    public bool SubtitleBg
    {
        get => _subtitleBg;
        set
        {
            if (_subtitleBg == value) return;
            _subtitleBg = value;
            if (_settings is not null) _settings.SubtitleBg = value;
            Raise(nameof(SubtitleBg));
            Raise(nameof(SubtitleStyleText));
            ReloadForSubtitleStyle();
        }
    }
    public int SubtitleBottomPct
    {
        get => _subtitleBottomPct;
        set
        {
            var v = Math.Clamp(value, 0, 100);
            if (_subtitleBottomPct == v) return;
            _subtitleBottomPct = v;
            if (_settings is not null) _settings.SubtitleBottomPct = v;
            Raise(nameof(SubtitleBottomPct));
            Raise(nameof(SubtitleStyleText));
            ReloadForSubtitleStyle();
        }
    }
    public string SubtitleStyleText =>
        $"字号 {SubtitleFontScalePct}% · {(SubtitleStroke ? "描边" : "无描边")} · {(SubtitleBg ? "背景" : "无背景")} · 底部 {SubtitleBottomPct}%";

    /// <summary>截图保存目录，由 View 在挂载时注入（LibVLC 的 --snapshot-path）。</summary>
    public string SnapshotDirectory { get; set; } = "";
    public string SnapshotMessage { get => _snapshotMessage; private set { if (Set(ref _snapshotMessage, value)) Raise(nameof(HasSnapshotMessage)); } }
    public bool HasSnapshotMessage => !string.IsNullOrEmpty(SnapshotMessage);

    // ---------------- 片段导出 / 章节拆分 ----------------
    public string ClipStartInput
    {
        get => _clipStartInput;
        set => Set(ref _clipStartInput, value ?? "");
    }
    public string ClipEndInput
    {
        get => _clipEndInput;
        set => Set(ref _clipEndInput, value ?? "");
    }
    public bool SplitChapters
    {
        get => _splitChapters;
        set
        {
            if (!Set(ref _splitChapters, value)) return;
            if (value)
            {
                _clipStartInput = "";
                _clipEndInput = "";
                Raise(nameof(ClipStartInput));
                Raise(nameof(ClipEndInput));
            }
        }
    }
    public bool CanClip => !IsImage;
    public IReadOnlyList<ChapterInfo> Chapters => _request.Chapters ?? Array.Empty<ChapterInfo>();
    public bool HasChapters => Chapters.Count > 0;
    public bool ClipExporting
    {
        get => _clipExporting;
        private set
        {
            if (Set(ref _clipExporting, value))
            {
                Raise(nameof(ClipActionText));
                Raise(nameof(SplitActionText));
            }
        }
    }
    public string ClipActionText => _clipExporting ? "正在导出…" : "导出片段";
    public string SplitActionText => _clipExporting ? "正在拆分…" : "按章节拆分";
    private string OutputDirectory
    {
        get
        {
            var dir = _settings?.DownloadDir;
            if (!string.IsNullOrWhiteSpace(dir)) return dir;
            return string.IsNullOrWhiteSpace(SnapshotDirectory)
                ? Path.Combine(Path.GetTempPath(), "VSP解析") : SnapshotDirectory;
        }
    }

    // ---------------- AI 字幕 / 翻译 / 摘要 ----------------
    public bool CanUseAi => !IsImage;
    public bool AiBusy
    {
        get => _aiBusy;
        private set => Set(ref _aiBusy, value);
    }
    public string AiNotice
    {
        get => _aiNotice;
        private set { if (Set(ref _aiNotice, value ?? "")) Raise(nameof(HasAiNotice)); }
    }
    public bool HasAiNotice => !string.IsNullOrEmpty(AiNotice);
    public string AiTargetLang
    {
        get => _aiTargetLang;
        set => Set(ref _aiTargetLang, value ?? "");
    }
    public bool AiBilingual
    {
        get => _aiBilingual;
        set => Set(ref _aiBilingual, value);
    }
    public string AiSubtitleInput
    {
        get => _aiSubtitleInput;
        set => Set(ref _aiSubtitleInput, value ?? "");
    }
    public string AiResultText
    {
        get => _aiResultText;
        private set { if (Set(ref _aiResultText, value ?? "")) Raise(nameof(HasAiResult)); }
    }
    public bool HasAiResult => !string.IsNullOrEmpty(AiResultText);

    public bool HasSubtitle => !string.IsNullOrEmpty(_subtitlePath);
    public string SubtitleText => HasSubtitle ? $"字幕：{Path.GetFileName(_subtitlePath)}" : "未加载字幕";

    public string Error { get => _error; private set { if (Set(ref _error, value)) { Raise(nameof(ShowMediaError)); Raise(nameof(ShowBarError)); } } }
    public bool HasError => !string.IsNullOrEmpty(Error);
    // 图片/音频的错误用画面顶部的独立浮层，控制栏该隐藏时仍然隐藏；
    // 视频画面是原生子窗口，浮层会被盖住，所以错误仍放在下方控制条里。
    public bool ShowMediaError => HasError && !IsVideo;
    public bool ShowBarError => HasError && IsVideo;
    public bool IsLoading { get => _isLoading; private set => Set(ref _isLoading, value); }
    /// <summary>图片预览：本地文件或网络下载都统一转成 Bitmap，XAML 可直接绑定。</summary>
    public Bitmap? ImageBitmap
    {
        get => _imageBitmap;
        private set
        {
            if (ReferenceEquals(_imageBitmap, value)) return;
            var old = _imageBitmap;
            _imageBitmap = value;
            Raise(nameof(ImageBitmap));
            old?.Dispose();
        }
    }
    public Bitmap? CoverBitmap
    {
        get => _coverBitmap;
        private set
        {
            if (ReferenceEquals(_coverBitmap, value)) return;
            var old = _coverBitmap;
            _coverBitmap = value;
            Raise(nameof(CoverBitmap));
            Raise(nameof(HasCover));
            old?.Dispose();
        }
    }
    public bool HasCover => CoverBitmap is not null;

    public double Position
    {
        get => _position;
        set
        {
            if (Set(ref _position, value) && !_seeking && _player is { Length: > 0 } player)
            {
                try { player.Time = (long)(value / 100.0 * player.Length); } catch { }
            }
        }
    }

    public double Volume
    {
        get => _volume;
        set
        {
            var v = Math.Clamp(value, 0, 100);
            if (Set(ref _volume, v) && _player is not null)
            {
                try { _player.Volume = (int)Math.Round(v); } catch { }
            }
            Raise(nameof(VolumeText));
            IsMuted = v <= 0;
        }
    }

    public bool IsMuted { get => _isMuted; private set { if (Set(ref _isMuted, value)) { Raise(nameof(MuteText)); Raise(nameof(MuteIcon)); } } }
    public string MuteText => IsMuted ? "取消静音" : "静音";
    public Avalonia.Media.Geometry? MuteIcon =>
        Application.Current?.FindResource(IsMuted ? "IconMute" : "IconVolume") as Avalonia.Media.Geometry;

    public bool IsPlaying { get => _isPlaying; private set { if (Set(ref _isPlaying, value)) Raise(nameof(PlayPauseIcon)); } }
    public Avalonia.Media.Geometry? PlayPauseIcon =>
        Application.Current?.FindResource(IsPlaying ? "IconPause" : "IconPlay") as Avalonia.Media.Geometry;

    public bool IsFullScreen { get => _isFullScreen; private set { if (Set(ref _isFullScreen, value)) { Raise(nameof(FullScreenText)); Raise(nameof(ShowVideoControls)); Raise(nameof(ShowHeader)); } } }
    public string FullScreenText => IsFullScreen ? "退出全屏" : "全屏";
    // 视频控制条在画面下方单独一行（原生视频窗口无法被 Avalonia 控件覆盖）；
    // 音频控制条叠在画面底部，并支持 3 秒自动隐藏。
    public bool ShowVideoControls => IsVideo;
    public bool ShowHeader => !IsFullScreen;
    public void SetFullScreen(bool value) => IsFullScreen = value;

    /// <summary>音频控制条是否可见（也决定是否可点击）。</summary>
    public bool AreControlsVisible { get => _areControlsVisible; private set => Set(ref _areControlsVisible, value); }
    /// <summary>用于 Opacity 过渡的数值：1 显示 / 0 淡出。</summary>
    public double ControlsOpacity { get => _controlsOpacity; private set => Set(ref _controlsOpacity, value); }

    /// <summary>当前播放倍速；点击“倍速”按钮循环切换。</summary>
    public double PlaybackRate
    {
        get => _playbackRate;
        private set
        {
            if (Set(ref _playbackRate, value)) Raise(nameof(RateText));
        }
    }

    public string RateText => $"倍速 {PlaybackRate:0.0#}x";

    /// <summary>鼠标在媒体区或控制条上活动：显示控制条并重新开始 3 秒倒计时。</summary>
    public void NotifyPointerActivity()
    {
        if (!IsAudio || AreControlsVisible || _controlsPressed) return;
        // 控制条已经显示时不再重置计时器：系统偶尔重复投递 PointerMoved，
        // 若每次都续 3 秒就永远不会隐藏，这正是用户看到「鼠标不动也不消失」的原因。
        ShowControls();
    }

    /// <summary>按住控制条（拖动进度/音量）期间不自动隐藏，松开后重新计时。</summary>
    public void SetControlsPressed(bool pressed)
    {
        _controlsPressed = pressed;
        if (!IsAudio) return;
        if (pressed)
        {
            ShowControls();
            _hideControlsTimer.Stop();
        }
        else
        {
            RestartHideTimer();
        }
    }

    /// <summary>窗口重新激活时把控制条叫出来；失焦后照常由计时器隐藏。</summary>
    public void NotifyWindowActiveChanged(bool active)
    {
        if (active) ShowControls();
    }

    private void ShowControls()
    {
        AreControlsVisible = true;
        ControlsOpacity = 1;
        if (IsAudio && !_controlsPressed) RestartHideTimer();
    }

    private void RestartHideTimer()
    {
        _hideControlsTimer.Stop();
        _hideControlsTimer.Start();
    }

    private void HideControlsIfIdle()
    {
        if (!IsAudio || _controlsPressed) return;

        // 3 秒内没有鼠标操作就隐藏；即使光标停在控制条上也一样，
        // 避免鼠标恰好停在底部导致控制条永远不消失。
        _hideControlsTimer.Stop();
        AreControlsVisible = false;
        ControlsOpacity = 0;
    }

    // 手机端播放器：当前时间 / 总时长分列进度条两侧
    public string ElapsedText { get => _elapsedText; private set => Set(ref _elapsedText, value); }
    public string DurationText { get => _durationText; private set => Set(ref _durationText, value); }

    // 音量浮层：默认收起，点音量图标才在图标上方展开（与手机端一致）
    public bool IsVolumePopupOpen { get => _volumePopupOpen; private set => Set(ref _volumePopupOpen, value); }
    public string VolumeText => $"{Math.Round(Volume)}%";

    public PreviewViewModel(PreviewRequest request, PlaybackStore? store = null,
        SettingsService? settings = null,
        IReadOnlyList<PreviewQueueItem>? queue = null, int queueIndex = 0,
        PythonEngine? engine = null, string proxy = "", string cookieFile = "")
    {
        _request = request;
        _store = store;
        _settings = settings;
        _engine = engine;
        _proxy = proxy ?? "";
        _cookieFile = cookieFile ?? "";
        _queue = queue is { Count: > 0 } ? queue : [new PreviewQueueItem(request.Title)];
        _queueIndex = Math.Clamp(queueIndex, 0, _queue.Count - 1);
        for (var i = 0; i < _queue.Count; i++)
        {
            var index = i;
            _queue[i].SelectCommand = new RelayCommand(() => _ = SwitchToAsync(index));
        }
        UpdateCurrentItemFlags();
        _queueMode = Math.Clamp(settings?.QueueMode ?? 0, 0, 2);
        _subtitleDelayMs = Math.Clamp(settings?.SubtitleDelayMs ?? 0, -30000, 30000);
        _subtitleFontScalePct = Math.Clamp(settings?.SubtitleFontScalePct ?? 100, 70, 180);
        _subtitleStroke = settings?.SubtitleStroke ?? true;
        _subtitleBg = settings?.SubtitleBg ?? true;
        _subtitleBottomPct = Math.Clamp(settings?.SubtitleBottomPct ?? 46, 0, 100);
        _isLoading = !request.IsImage;
        _snapshotMessageTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(3.5) };
        _snapshotMessageTimer.Tick += (_, _) => { _snapshotMessageTimer.Stop(); SnapshotMessage = ""; };
        PlayPauseCommand = new RelayCommand(() =>
        {
            if (_player is null) return;
            try
            {
                if (_player.IsPlaying) _player.Pause(); else _player.Play();
                IsPlaying = _player.IsPlaying;
            }
            catch (Exception ex) { Error = "播放控制失败：" + ex.Message; }
        });
        StopCommand = new RelayCommand(() =>
        {
            try { _player?.Stop(); IsPlaying = false; } catch { }
        });
        ToggleMuteCommand = new RelayCommand(() =>
        {
            if (_player is null) return;
            try { _player.Mute = !_player.Mute; IsMuted = _player.Mute; } catch { }
        });
        ToggleVolumePopupCommand = new RelayCommand(() => IsVolumePopupOpen = !IsVolumePopupOpen);
        CloseCommand = new RelayCommand(() => CloseRequested?.Invoke());
        ToggleFullScreenCommand = new RelayCommand(() => IsFullScreen = !IsFullScreen);
        SeekBackCommand = new RelayCommand(() => SeekBy(-10));
        SeekForwardCommand = new RelayCommand(() => SeekBy(10));
        CycleRateCommand = new RelayCommand(CyclePlaybackRate);
        SnapshotCommand = new RelayCommand(TakeSnapshot);
        ClipCommand = new RelayCommand(() => _ = ExportClipAsync());
        ChooseSubtitleCommand = new RelayCommand(() => SubtitleRequested?.Invoke());
        DisableSubtitleCommand = new RelayCommand(DisableSubtitle);
        NextCommand = new RelayCommand(() => _ = NextAsync());
        PreviousCommand = new RelayCommand(() => _ = PreviousAsync());
        ToggleQueueModeCommand = new RelayCommand(() => QueueMode = (QueueMode + 1) % 3);
        SelectQueueCommand = new RelayCommand(parameter =>
        {
            var index = parameter is int i ? i : IndexOfQueueItem(parameter as PreviewQueueItem);
            if (index >= 0) _ = SwitchToAsync(index);
        });
        SleepTimerCommand = new RelayCommand(parameter =>
        {
            if (int.TryParse(parameter?.ToString(), out var minutes)) StartSleepTimer(minutes);
        });
        StopAfterCurrentCommand = new RelayCommand(() =>
        {
            _sleepDeadline = default;
            _stopAfterCurrent = true;
            SnapshotMessage = "已设置：播完当前条目后停止";
            _snapshotMessageTimer.Stop();
            _snapshotMessageTimer.Start();
            UpdateSleepState();
        });
        CancelSleepCommand = new RelayCommand(() =>
        {
            _sleepDeadline = default;
            _stopAfterCurrent = false;
            UpdateSleepState();
            SnapshotMessage = "已取消定时停止";
            _snapshotMessageTimer.Stop();
            _snapshotMessageTimer.Start();
        });
        AdjustSubtitleCommand = new RelayCommand(AdjustSubtitle);
        SplitChaptersCommand = new RelayCommand(() => _ = SplitChaptersAsync());
        AiTranscribeCommand = new RelayCommand(() => _ = AiTranscribeAsync());
        AiTranslateCommand = new RelayCommand(() => _ = AiTranslateAsync());
        AiSummarizeCommand = new RelayCommand(() => _ = AiSummarizeAsync());

        _hideControlsTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(3) };
        _hideControlsTimer.Tick += (_, _) => HideControlsIfIdle();
        // 音频打开后控制条先显示，3 秒内没有鼠标活动就自动隐藏。
        if (request.IsAudio) _hideControlsTimer.Start();

        _timer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(400) };
        _timer.Tick += (_, _) => RefreshPosition();
        _timer.Start();
    }

    public void ReportError(string message)
    {
        IsLoading = false;
        Error = message;
    }

    public void Attach(LibVLC libvlc, MediaPlayer player, Media media)
    {
        _libvlc = libvlc;
        _player = player;
        _media = media;
        try
        {
            player.Volume = (int)Math.Round(_volume);
            if (Math.Abs(_playbackRate - 1.0) > 0.001) player.SetRate((float)_playbackRate);
            ApplySpuDelay();
            // 字幕样式变更会重建 Media：把已经选好的字幕重新挂到新播放器上。
            if (!string.IsNullOrEmpty(_subtitlePath))
                player.AddSlave(MediaSlaveType.Subtitle, new Uri(Path.GetFullPath(_subtitlePath)).AbsoluteUri, true);
        }
        catch { }
        // LibVLC 的事件来自原生线程，必须回到 UI 线程再改绑定属性。
        player.Playing += (_, _) => Dispatcher.UIThread.Post(() =>
        {
            if (!ReferenceEquals(_player, player)) return;
            IsLoading = false;
            IsPlaying = true;
            if (!_resumeApplied)
            {
                _resumeApplied = true;
                ApplyResume();
                TryAutoSubtitle();
                if (!string.IsNullOrEmpty(ResumeKey))
                    _store?.AddRecent(ResumeKey, Title, IsAudio);
            }
            if (_pendingSeekMs > 0)
            {
                try { player.Time = _pendingSeekMs; } catch { }
                _pendingSeekMs = 0;
            }
            if (_pendingPause)
            {
                _pendingPause = false;
                try { player.Pause(); } catch { }
            }
        });
        player.Paused += (_, _) => Dispatcher.UIThread.Post(() =>
        {
            if (!ReferenceEquals(_player, player)) return;
            IsPlaying = false;
            SavePosition(true);
        });
        player.EncounteredError += (_, _) => Dispatcher.UIThread.Post(() =>
        {
            if (!ReferenceEquals(_player, player)) return;
            IsLoading = false;
            Error = "播放失败。可尝试更新到最新版解析引擎，或下载后用本地播放器打开。";
        });
        player.EndReached += (_, _) => Dispatcher.UIThread.Post(() =>
        {
            if (!ReferenceEquals(_player, player)) return;
            IsPlaying = false;
            if (!string.IsNullOrEmpty(ResumeKey)) _store?.ClearPosition(ResumeKey);
            if (_stopAfterCurrent)
            {
                _stopAfterCurrent = false;
                UpdateSleepState();
                SnapshotMessage = "已播完当前条目，按设置停止播放";
                _snapshotMessageTimer.Stop();
                _snapshotMessageTimer.Start();
                return;
            }
            if (_queue.Count > 1) _ = NextAsync(auto: true);
        });
        player.Stopped += (_, _) => Dispatcher.UIThread.Post(() =>
        {
            if (ReferenceEquals(_player, player)) IsPlaying = false;
        });
    }

    /// <summary>上次看到一半时自动续播；开头 5 秒和结尾 5 秒内不折腾。</summary>
    private void ApplyResume()
    {
        if (_store is null || string.IsNullOrEmpty(ResumeKey) || _player is null) return;
        try
        {
            var saved = _store.GetPosition(ResumeKey);
            if (saved <= 5000) return;
            var length = _player.Length;
            if (length > 0 && saved >= length - 5000)
            {
                _store.ClearPosition(ResumeKey);
                return;
            }
            _player.Time = saved;
            SnapshotMessage = $"已从上次位置继续播放（{MediaUtil.FormatDuration(saved / 1000.0)}）";
            _snapshotMessageTimer.Stop();
            _snapshotMessageTimer.Start();
        }
        catch { }
    }

    private void SavePosition(bool force)
    {
        if (_store is null || string.IsNullOrEmpty(ResumeKey) || _player is null) return;
        if (!force && DateTime.Now - _lastPositionSave < TimeSpan.FromSeconds(5)) return;
        _lastPositionSave = DateTime.Now;
        try
        {
            _store.SavePosition(ResumeKey, Math.Max(0, _player.Time), Math.Max(0, _player.Length));
        }
        catch { }
    }

    /// <summary>LibVLC 的媒体选项：字幕字号、描边、背景、底部距离。</summary>
    public string[] BuildMediaOptions()
    {
        if (IsImage) return [];
        return
        [
            $":sub-text-scale={Math.Clamp(SubtitleFontScalePct, 70, 180)}",
            $":sub-margin={(int)Math.Round(SubtitleBottomPct / 100.0 * 220)}",
            $":freetype-outline-opacity={(SubtitleStroke ? 255 : 0)}",
            ":freetype-outline-thickness=4",
            $":freetype-background-opacity={(SubtitleBg ? 166 : 0)}",
            ":freetype-background-color=0x000000",
        ];
    }

    private int IndexOfQueueItem(PreviewQueueItem? item)
    {
        if (item is null) return -1;
        for (var i = 0; i < _queue.Count; i++)
            if (ReferenceEquals(_queue[i], item)) return i;
        return -1;
    }

    private void UpdateCurrentItemFlags()
    {
        for (var i = 0; i < _queue.Count; i++)
            _queue[i].IsCurrent = i == _queueIndex;
    }

    private async Task NextAsync(bool auto = false)
    {
        if (_queue.Count <= 1 || _switching) return;
        if (auto && QueueMode == 2)
        {
            await SwitchToAsync(_queueIndex);
            return;
        }
        var next = _queueIndex + 1;
        if (next >= _queue.Count)
        {
            if (QueueMode == 1 || !auto) next = 0;
            else
            {
                IsPlaying = false;
                SnapshotMessage = "队列已播放完毕";
                _snapshotMessageTimer.Stop();
                _snapshotMessageTimer.Start();
                return;
            }
        }
        await SwitchToAsync(next);
    }

    private async Task PreviousAsync()
    {
        if (_queue.Count <= 1 || _switching) return;
        var previous = _queueIndex - 1;
        if (previous < 0) previous = _queue.Count - 1;
        await SwitchToAsync(previous);
    }

    /// <summary>切换队列条目：先解析新地址（失败时保持当前播放），再让 View 重建播放器。</summary>
    private async Task SwitchToAsync(int index)
    {
        if (_switching || _disposed || _queue.Count == 0) return;
        index = Math.Clamp(index, 0, _queue.Count - 1);
        _switching = true;
        try
        {
            var item = _queue[index];
            PreviewRequest request;
            try
            {
                request = item.Resolve is null ? _request : await item.Resolve(CancellationToken.None);
            }
            catch (Exception ex)
            {
                SnapshotMessage = "切换条目失败：" + ex.Message;
                _snapshotMessageTimer.Stop();
                _snapshotMessageTimer.Start();
                return;
            }
            if (_disposed) return;

            // 旧进度必须写在旧条目的 key 上，所以先通知 View 释放播放器，再换请求。
            SourceChanging?.Invoke();
            _sourceGeneration++;
            _request = request;
            _queueIndex = index;
            _resumeApplied = false;
            _autoSubtitleTried = false;
            _subtitlePath = "";
            _pendingSeekMs = 0;
            _pendingPause = false;
            Error = "";
            IsLoading = !request.IsImage;
            IsPlaying = false;
            _seeking = true;
            Position = 0;
            _seeking = false;
            ElapsedText = "00:00";
            DurationText = "00:00";
            ImageBitmap = null;
            CoverBitmap = null;
            SnapshotMessage = "";
            _clipStartInput = ""; _clipEndInput = ""; _splitChapters = false;
            _aiNotice = ""; _aiResultText = ""; _aiSubtitleInput = ""; _aiBusy = false;
            Raise(nameof(ClipStartInput)); Raise(nameof(ClipEndInput)); Raise(nameof(SplitChapters));
            Raise(nameof(AiNotice)); Raise(nameof(HasAiNotice));
            Raise(nameof(AiResultText)); Raise(nameof(HasAiResult));
            Raise(nameof(AiSubtitleInput)); Raise(nameof(AiBusy));
            UpdateCurrentItemFlags();
            RaiseSourceProperties();
            SourceChanged?.Invoke();
        }
        finally
        {
            _switching = false;
        }
    }

    private void RaiseSourceProperties()
    {
        Raise(nameof(Title));
        Raise(nameof(Url));
        Raise(nameof(AudioUrl));
        Raise(nameof(IsImage));
        Raise(nameof(IsAudio));
        Raise(nameof(IsVideo));
        Raise(nameof(ShowVideoControls));
        Raise(nameof(ShowHeader));
        Raise(nameof(HasCover));
        Raise(nameof(QueueText));
        Raise(nameof(HasQueue));
        Raise(nameof(Chapters));
        Raise(nameof(HasChapters));
        Raise(nameof(CanClip));
        Raise(nameof(CanUseAi));
    }

    private void StartSleepTimer(int minutes)
    {
        if (minutes <= 0) return;
        _stopAfterCurrent = false;
        _sleepDeadline = DateTime.Now.AddMinutes(minutes);
        UpdateSleepState();
        SnapshotMessage = $"已设置 {minutes} 分钟后暂停";
        _snapshotMessageTimer.Stop();
        _snapshotMessageTimer.Start();
    }

    private void UpdateSleepState()
    {
        if (_sleepDeadline != default)
        {
            var remain = _sleepDeadline - DateTime.Now;
            if (remain <= TimeSpan.Zero)
            {
                _sleepDeadline = default;
                try { _player?.Pause(); } catch { }
                SavePosition(true);
                SnapshotMessage = "定时结束，已暂停播放";
                _snapshotMessageTimer.Stop();
                _snapshotMessageTimer.Start();
            }
            else
            {
                SleepTimerText = $"定时 {remain:mm\\:ss}";
                HasSleepTimer = true;
                return;
            }
        }
        SleepTimerText = _stopAfterCurrent ? "播完当前停止" : "定时";
        HasSleepTimer = _stopAfterCurrent;
    }

    private void AdjustSubtitle(object? parameter)
    {
        switch (parameter?.ToString())
        {
            case "delay-": SubtitleDelayMs -= 500; break;
            case "delay+": SubtitleDelayMs += 500; break;
            case "scale-": SubtitleFontScalePct -= 10; break;
            case "scale+": SubtitleFontScalePct += 10; break;
            case "bottom-": SubtitleBottomPct -= 5; break;
            case "bottom+": SubtitleBottomPct += 5; break;
            case "stroke": SubtitleStroke = !SubtitleStroke; break;
            case "bg": SubtitleBg = !SubtitleBg; break;
        }
    }

    private void ApplySpuDelay()
    {
        try { _player?.SetSpuDelay(_subtitleDelayMs * 1000L); } catch { }
    }

    /// <summary>字号 / 描边 / 背景 / 底部位置是 Media 选项，只能重建 Media；保留进度和暂停状态。</summary>
    private void ReloadForSubtitleStyle()
    {
        if (_disposed || IsImage || _player is null) return;
        try
        {
            _pendingSeekMs = Math.Max(0, _player.Time);
            _pendingPause = !_player.IsPlaying;
        }
        catch
        {
            _pendingSeekMs = 0;
            _pendingPause = false;
        }
        SourceChanging?.Invoke();
        SourceChanged?.Invoke();
    }

    /// <summary>View 在 SourceChanging 中调用：保存旧进度并释放旧播放器。</summary>
    public void ReleasePlayer()
    {
        if (_player is null && _media is null) return;
        SavePosition(true);
        try { _player?.Stop(); } catch { }
        try { _player?.Dispose(); } catch { }
        try { _media?.Dispose(); } catch { }
        _player = null;
        _media = null;
    }

    /// <summary>同名字幕自动加载：下载目录里常见 video.mp4 + video.srt 的组合。</summary>
    private void TryAutoSubtitle()
    {
        if (_autoSubtitleTried || _player is null || IsImage) return;
        _autoSubtitleTried = true;
        var sidecar = FindSidecarSubtitle(_request.Url);
        if (sidecar is not null) SetSubtitle(sidecar, auto: true);
    }

    private static string? FindSidecarSubtitle(string url)
    {
        try
        {
            string? path = null;
            if (Uri.TryCreate(url, UriKind.Absolute, out var uri) && uri.IsFile)
                path = uri.LocalPath;
            else if (File.Exists(url))
                path = url;
            if (string.IsNullOrEmpty(path) || !File.Exists(path)) return null;

            var dir = Path.GetDirectoryName(path);
            if (string.IsNullOrEmpty(dir)) return null;
            var baseName = Path.GetFileNameWithoutExtension(path);
            string[] exts = [".srt", ".vtt", ".ass", ".ssa"];
            foreach (var ext in exts)
            {
                var candidate = Path.Combine(dir, baseName + ext);
                if (File.Exists(candidate)) return candidate;
            }
            foreach (var file in Directory.EnumerateFiles(dir, baseName + ".*"))
            {
                if (exts.Contains(Path.GetExtension(file), StringComparer.OrdinalIgnoreCase)) return file;
            }
        }
        catch { }
        return null;
    }

    public void SetSubtitle(string path, bool auto = false)
    {
        if (_player is null || IsImage || string.IsNullOrWhiteSpace(path)) return;
        try
        {
            _player.AddSlave(MediaSlaveType.Subtitle, new Uri(Path.GetFullPath(path)).AbsoluteUri, true);
            ApplySpuDelay();
            _subtitlePath = path;
            Raise(nameof(HasSubtitle));
            Raise(nameof(SubtitleText));
            SnapshotMessage = (auto ? "已自动加载字幕：" : "字幕已加载：") + Path.GetFileName(path);
            _snapshotMessageTimer.Stop();
            _snapshotMessageTimer.Start();
        }
        catch (Exception ex)
        {
            SnapshotMessage = "字幕加载失败：" + ex.Message;
            _snapshotMessageTimer.Stop();
            _snapshotMessageTimer.Start();
        }
    }

    private void DisableSubtitle()
    {
        try { _player?.SetSpu(-1); } catch { }
        _subtitlePath = "";
        Raise(nameof(HasSubtitle));
        Raise(nameof(SubtitleText));
        SnapshotMessage = "已关闭字幕";
        _snapshotMessageTimer.Stop();
        _snapshotMessageTimer.Start();
    }

    public async Task LoadImageAsync()
    {
        var generation = _sourceGeneration;
        var url = _request.Url;
        var bitmap = await LoadBitmapAsync(url, "image-", generation);
        if (bitmap is null) return;
        if (_disposed || generation != _sourceGeneration || !IsImage)
        {
            bitmap.Dispose();
            return;
        }
        ImageBitmap = bitmap;
    }

    public async Task LoadCoverAsync()
    {
        var generation = _sourceGeneration;
        var url = _request.CoverUrl;
        var bitmap = await LoadBitmapAsync(url, "cover-", generation);
        if (bitmap is null) return;
        if (_disposed || generation != _sourceGeneration || !IsAudio)
        {
            bitmap.Dispose();
            return;
        }
        CoverBitmap = bitmap;
    }

    private async Task<Bitmap?> LoadBitmapAsync(string url, string prefix, int generation)
    {
        if (string.IsNullOrWhiteSpace(url)) return null;
        try
        {
            // 本地文件直接读路径，不能交给 HttpClient：file:// 不是它支持的 scheme。
            if (Uri.TryCreate(url, UriKind.Absolute, out var uri) && uri.IsFile && File.Exists(uri.LocalPath))
            {
                await using var file = File.OpenRead(uri.LocalPath);
                return new Bitmap(file);
            }
            if (File.Exists(url))
            {
                await using var file = File.OpenRead(url);
                return new Bitmap(file);
            }
            using var client = new HttpClient(new HttpClientHandler { AllowAutoRedirect = true });
            using var req = new HttpRequestMessage(HttpMethod.Get, url);
            RefererPolicy.Apply(req, url);
            using var resp = await client.SendAsync(req);
            resp.EnsureSuccessStatusCode();
            await using var ms = new MemoryStream();
            await (await resp.Content.ReadAsStreamAsync()).CopyToAsync(ms);
            ms.Position = 0;
            return new Bitmap(ms);
        }
        catch (Exception ex)
        {
            // 封面只是装饰，下载失败就回退到占位图标，不要弹错误，
            // 更不要因为封面失败影响音频控制条的自动隐藏；已切换条目时也不要污染新条目状态。
            if (prefix != "cover-" && !_disposed && generation == _sourceGeneration)
                Error = "图片加载失败：" + ex.Message;
            return null;
        }
    }

    private void RefreshPosition()
    {
        UpdateSleepState();
        if (_player is null) return;
        try
        {
            var length = _player.Length;
            var time = Math.Max(0, _player.Time);
            _seeking = true;
            Position = length > 0 ? Math.Min(100, time * 100.0 / length) : 0;
            _seeking = false;
            var timeText = time > 0 ? MediaUtil.FormatDuration(time / 1000.0) : "00:00";
            var lengthText = length > 0 ? MediaUtil.FormatDuration(length / 1000.0) : "00:00";
            ElapsedText = timeText;
            DurationText = lengthText;
            IsPlaying = _player.IsPlaying;
            SavePosition(false);
        }
        catch { }
    }

    private void SeekBy(int seconds)
    {
        if (_player is not { Length: > 0 } player) return;
        try
        {
            var target = Math.Clamp(player.Time + seconds * 1000L, 0, Math.Max(0, player.Length - 500));
            player.Time = target;
            NotifyPointerActivity();
        }
        catch { }
    }

    private void CyclePlaybackRate()
    {
        var index = Array.IndexOf(PlaybackRates, PlaybackRate);
        var next = PlaybackRates[(index + 1) % PlaybackRates.Length];
        PlaybackRate = next;
        try { _player?.SetRate((float)next); } catch { }
        NotifyPointerActivity();
    }

    /// <summary>滚轮 / 上下键调整音量。</summary>
    public void ChangeVolume(double delta) => Volume += delta;

    /// <summary>用 LibVLC 快照当前视频帧；目录由 LibVLC 启动参数指定。</summary>
    private void TakeSnapshot()
    {
        if (_player is null || IsImage)
        {
            SnapshotMessage = IsImage ? "图片可直接另存" : "画面尚未就绪";
        }
        else
        {
            try
            {
                var ok = _player.TakeSnapshot(0, null, 0, 0);
                SnapshotMessage = ok
                    ? $"截图已保存到 {SnapshotDirectory}"
                    : "截图失败，请确认媒体已开始播放";
            }
            catch (Exception ex)
            {
                SnapshotMessage = "截图失败：" + ex.Message;
            }
        }
        _snapshotMessageTimer.Stop();
        _snapshotMessageTimer.Start();
        NotifyPointerActivity();
    }

    private void FlashNotice(string message)
    {
        SnapshotMessage = message;
        _snapshotMessageTimer.Stop();
        _snapshotMessageTimer.Start();
        NotifyPointerActivity();
    }

    private static string UniqueOutputPath(string path)
    {
        if (!File.Exists(path) && !Directory.Exists(path)) return path;
        var dir = Path.GetDirectoryName(path) ?? "";
        var stem = Path.GetFileNameWithoutExtension(path);
        var ext = Path.GetExtension(path);
        for (var i = 2; i < 10000; i++)
        {
            var candidate = Path.Combine(dir, $"{stem} ({i}){ext}");
            if (!File.Exists(candidate) && !Directory.Exists(candidate)) return candidate;
        }
        return path;
    }

    private static string FormatClockForFile(double seconds)
    {
        var total = Math.Max(0, seconds);
        var h = (int)(total / 3600);
        var m = (int)((total % 3600) / 60);
        var s = (int)(total % 60);
        return h > 0 ? $"{h:00}-{m:00}-{s:00}" : $"{m:00}-{s:00}";
    }

    /// <summary>用 LibVLC 的 sout 把任意起止区间封装成 mp4（不重编码）。</summary>
    private async Task<bool> RenderClipWithVlcAsync(double? start, double? end, string outPath)
    {
        if (_libvlc is null) return false;
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(outPath)!);
            var options = new List<string>();
            if (start is > 0) options.Add($":start-time={start.Value:0.000}");
            if (end.HasValue) options.Add($":stop-time={end.Value:0.000}");
            var dst = outPath.Replace('\\', '/');
            options.Add($":sout=#std{{access=file,mux=mp4,dst={dst}}}");
            options.Add(":sout-all");
            options.Add(":sout-keep");
            using var media = new Media(_libvlc, new Uri(Url), options.ToArray());
            using var clipPlayer = new MediaPlayer(_libvlc);
            var done = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
            clipPlayer.EndReached += (_, _) => done.TrySetResult(true);
            clipPlayer.EncounteredError += (_, _) => done.TrySetResult(false);
            clipPlayer.Play(media);
            var timeoutSeconds = start.HasValue && end.HasValue
                ? Math.Clamp((end.Value - start.Value) * 2 + 60, 60, 1800)
                : 1800;
            var finished = await Task.WhenAny(done.Task, Task.Delay(TimeSpan.FromSeconds(timeoutSeconds)));
            if (finished != done.Task)
            {
                try { clipPlayer.Stop(); } catch { }
                return false;
            }
            if (!done.Task.Result) return false;
            return File.Exists(outPath) && new FileInfo(outPath).Length > 0;
        }
        catch
        {
            return false;
        }
    }

    /// <summary>本地文件走引擎裁剪/拆分（ffmpeg 无损或 Android 媒体工具回退）；在线媒体走 LibVLC。</summary>
    private async Task ExportClipAsync()
    {
        if (IsImage) { FlashNotice("图片不支持片段裁剪"); return; }
        if (_clipExporting) return;
        if (!ClipTime.TryParseOptional(ClipStartInput, out var startOpt, out var err) ||
            !ClipTime.TryParseOptional(ClipEndInput, out var endOpt, out err))
        {
            FlashNotice(err);
            return;
        }
        var start = startOpt;
        if (!start.HasValue && _player is { Length: > 0 } && _player.Time >= 0)
            start = _player.Time / 1000.0;
        var startSec = Math.Max(0, start ?? 0);
        var endSec = endOpt;
        if (!endSec.HasValue && _player is { Length: > 0 })
            endSec = _player.Length / 1000.0;
        if (endSec.HasValue && endSec.Value <= startSec)
        {
            FlashNotice("片段结束时间必须大于开始时间");
            return;
        }
        if (_player is { Length: > 0 } && startSec >= _player.Length / 1000.0)
        {
            FlashNotice("开始时间超出媒体时长");
            return;
        }
        ClipExporting = true;
        try
        {
            var outputDir = OutputDirectory;
            Directory.CreateDirectory(outputDir);
            string saved;
            var local = _request.LocalPath;
            if (!string.IsNullOrWhiteSpace(local) && File.Exists(local) && _engine is not null)
            {
                var payload = new Dictionary<string, object?>
                {
                    ["source"] = local,
                    ["saveDir"] = outputDir,
                    ["title"] = Title,
                    ["startSec"] = Math.Round(startSec, 3),
                    ["endSec"] = endSec.HasValue ? Math.Round(endSec.Value, 3) : null,
                };
                var json = await _engine.ClipLocalAsync(JsonSerializer.Serialize(payload));
                using var doc = JsonDocument.Parse(json);
                var root = doc.RootElement;
                var ok = root.TryGetProperty("ok", out var okProp) && okProp.ValueKind == JsonValueKind.True;
                if (!ok)
                    throw new Exception(root.TryGetProperty("error", out var e) && e.ValueKind == JsonValueKind.String
                        ? e.GetString() ?? "导出失败" : "导出失败");
                saved = root.TryGetProperty("path", out var p) && p.ValueKind == JsonValueKind.String
                    ? p.GetString() ?? "" : "";
                if (string.IsNullOrEmpty(saved)) saved = outputDir;
            }
            else
            {
                var endLabel = endSec.HasValue ? FormatClockForFile(endSec.Value) : "结尾";
                var outPath = UniqueOutputPath(Path.Combine(outputDir,
                    $"{MediaUtil.SafeFileName(Title)} - 片段 {FormatClockForFile(startSec)}-{endLabel}.mp4"));
                if (!await RenderClipWithVlcAsync(startSec, endSec, outPath))
                    throw new Exception("片段截取超时或失败");
                saved = outPath;
            }
            FlashNotice($"片段已保存：{saved}");
        }
        catch (Exception ex)
        {
            FlashNotice("片段截取失败：" + ex.Message);
        }
        finally
        {
            ClipExporting = false;
        }
    }

    private async Task SplitChaptersAsync()
    {
        if (IsImage) { FlashNotice("图片不支持章节拆分"); return; }
        if (_clipExporting) return;
        var chapters = Chapters;
        if (chapters.Count == 0)
        {
            FlashNotice("当前视频没有章节信息，无法拆分");
            return;
        }
        ClipExporting = true;
        try
        {
            var outputDir = OutputDirectory;
            Directory.CreateDirectory(outputDir);
            var local = _request.LocalPath;
            if (!string.IsNullOrWhiteSpace(local) && File.Exists(local) && _engine is not null)
            {
                var payload = new Dictionary<string, object?>
                {
                    ["source"] = local,
                    ["saveDir"] = outputDir,
                    ["title"] = Title,
                    ["splitChapters"] = true,
                    ["chapters"] = chapters.Select(c => new Dictionary<string, object?>
                    {
                        ["start"] = c.Start,
                        ["end"] = c.End,
                        ["title"] = c.Title,
                    }).ToList(),
                };
                var json = await _engine.ClipLocalAsync(JsonSerializer.Serialize(payload));
                using var doc = JsonDocument.Parse(json);
                var root = doc.RootElement;
                var ok = root.TryGetProperty("ok", out var okProp) && okProp.ValueKind == JsonValueKind.True;
                if (!ok)
                    throw new Exception(root.TryGetProperty("error", out var e) && e.ValueKind == JsonValueKind.String
                        ? e.GetString() ?? "拆分失败" : "拆分失败");
                var outDir = root.TryGetProperty("path", out var p) && p.ValueKind == JsonValueKind.String
                    ? p.GetString() ?? "" : outputDir;
                var count = root.TryGetProperty("count", out var c) && c.TryGetInt32(out var ci) ? ci : chapters.Count;
                var failed = 0;
                if (root.TryGetProperty("errors", out var errs) && errs.ValueKind == JsonValueKind.Array)
                    failed = errs.GetArrayLength();
                FlashNotice($"已按章节拆分 {count} 个文件：{outDir}" + (failed > 0 ? $"（{failed} 个失败）" : ""));
            }
            else
            {
                if (_libvlc is null) throw new Exception("当前媒体不支持章节拆分");
                var dir = UniqueOutputPath(Path.Combine(outputDir,
                    $"{MediaUtil.SafeFileName(Title)} - 章节"));
                Directory.CreateDirectory(dir);
                int count = 0, failed = 0;
                for (var i = 0; i < chapters.Count; i++)
                {
                    var ch = chapters[i];
                    var end = ch.End > ch.Start ? ch.End : (double?)null;
                    var name = $"{i + 1:00} {MediaUtil.SafeFileName(string.IsNullOrWhiteSpace(ch.Title) ? $"章节 {i + 1}" : ch.Title, 60)} [{FormatClockForFile(ch.Start)}-{(end.HasValue ? FormatClockForFile(end.Value) : "结尾")}].mp4";
                    var outPath = UniqueOutputPath(Path.Combine(dir, name));
                    if (await RenderClipWithVlcAsync(ch.Start, end, outPath)) count++;
                    else failed++;
                }
                if (count == 0) throw new Exception(failed > 0 ? "章节拆分失败" : "没有可导出的章节");
                FlashNotice($"已按章节拆分 {count} 个文件：{dir}" + (failed > 0 ? $"（{failed} 个失败）" : ""));
            }
        }
        catch (Exception ex)
        {
            FlashNotice("章节拆分失败：" + ex.Message);
        }
        finally
        {
            ClipExporting = false;
        }
    }

    // ---------------- AI 字幕 / 翻译 / 摘要 ----------------

    private static string JsonString(JsonElement root, string name) =>
        root.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String
            ? value.GetString() ?? "" : "";

    private void FillAiSource(Dictionary<string, object?> payload)
    {
        payload["title"] = Title;
        var local = _request.LocalPath;
        if (!string.IsNullOrWhiteSpace(local) && File.Exists(local))
        {
            payload["path"] = local;
            return;
        }
        if (Uri.TryCreate(Url, UriKind.Absolute, out var uri) && uri.IsFile && File.Exists(uri.LocalPath))
        {
            payload["path"] = uri.LocalPath;
            return;
        }
        if (!string.IsNullOrWhiteSpace(_request.PageUrl) &&
            _request.PageUrl.StartsWith("http", StringComparison.OrdinalIgnoreCase))
        {
            payload["url"] = _request.PageUrl;
            return;
        }
        if (Url.StartsWith("http", StringComparison.OrdinalIgnoreCase))
            payload["url"] = Url;
    }

    private async Task<JsonDocument?> ExecuteAiAsync(Dictionary<string, object?> payload)
    {
        if (_engine is null)
        {
            AiNotice = "AI 功能需要解析引擎支持";
            return null;
        }
        AiBusy = true;
        AiNotice = "";
        try
        {
            var json = await _engine.AiOperationAsync(JsonSerializer.Serialize(payload), _proxy, _cookieFile);
            var doc = JsonDocument.Parse(json);
            var root = doc.RootElement;
            var ok = true;
            if (root.TryGetProperty("ok", out var okProp))
                ok = okProp.ValueKind == JsonValueKind.True ||
                    (okProp.ValueKind == JsonValueKind.Number && okProp.TryGetInt32(out var n) && n != 0);
            if (!ok)
            {
                var msg = JsonString(root, "error");
                AiNotice = string.IsNullOrWhiteSpace(msg) ? "AI 操作失败" : msg;
                doc.Dispose();
                return null;
            }
            return doc;
        }
        catch (Exception ex)
        {
            AiNotice = "AI 请求失败：" + ex.Message;
            return null;
        }
        finally
        {
            AiBusy = false;
        }
    }

    private string CurrentSubtitleSource()
    {
        var typed = AiSubtitleInput.Trim();
        if (typed.Length > 0) return typed;
        if (!string.IsNullOrWhiteSpace(_subtitlePath) && File.Exists(_subtitlePath))
        {
            try { return File.ReadAllText(_subtitlePath); } catch { }
        }
        return "";
    }

    private async Task AiTranscribeAsync()
    {
        if (IsImage || AiBusy) return;
        var payload = new Dictionary<string, object?>
        {
            ["action"] = "transcribe",
            ["save"] = true,
            ["outputDir"] = OutputDirectory,
        };
        FillAiSource(payload);
        if (!payload.ContainsKey("path") && !payload.ContainsKey("url"))
        {
            AiNotice = "找不到可用的媒体文件或链接";
            return;
        }
        AiResultText = "";
        using var doc = await ExecuteAiAsync(payload);
        if (doc is null) return;
        var root = doc.RootElement;
        var srt = JsonString(root, "srt");
        if (string.IsNullOrWhiteSpace(srt))
        {
            AiNotice = "AI 转写没有返回可用字幕";
            return;
        }
        AiSubtitleInput = srt;
        AiResultText = srt;
        var filename = JsonString(root, "filename");
        var savedPath = JsonString(root, "savedPath");
        AiNotice = "AI 字幕已生成" + (filename.Length > 0 ? $"并保存：{filename}" : "");
        if (savedPath.Length > 0 && File.Exists(savedPath) && _player is not null && !IsImage)
            SetSubtitle(savedPath);
    }

    private async Task AiTranslateAsync()
    {
        if (IsImage || AiBusy) return;
        var source = CurrentSubtitleSource();
        if (string.IsNullOrWhiteSpace(source))
        {
            AiNotice = "请先加载字幕文件、粘贴 SRT 内容或生成 AI 字幕，再执行翻译";
            return;
        }
        var lang = string.IsNullOrWhiteSpace(AiTargetLang) ? "zh-CN" : AiTargetLang.Trim();
        var payload = new Dictionary<string, object?>
        {
            ["action"] = "translate",
            ["srt"] = source,
            ["targetLang"] = lang,
            ["bilingual"] = AiBilingual,
            ["save"] = true,
            ["outputDir"] = OutputDirectory,
            ["title"] = Title,
        };
        AiResultText = "";
        using var doc = await ExecuteAiAsync(payload);
        if (doc is null) return;
        var root = doc.RootElement;
        var srt = JsonString(root, "srt");
        if (string.IsNullOrWhiteSpace(srt))
        {
            AiNotice = "AI 翻译没有返回可用字幕";
            return;
        }
        AiSubtitleInput = srt;
        AiResultText = srt;
        var filename = JsonString(root, "filename");
        var savedPath = JsonString(root, "savedPath");
        var targetLabel = JsonString(root, "targetLabel");
        if (targetLabel.Length == 0) targetLabel = lang;
        AiNotice = $"AI 翻译已完成（{targetLabel}{(AiBilingual ? " · 双语" : "")}）" +
                   (filename.Length > 0 ? $"并保存：{filename}" : "");
        if (savedPath.Length > 0 && File.Exists(savedPath) && _player is not null && !IsImage)
            SetSubtitle(savedPath);
    }

    private async Task AiSummarizeAsync()
    {
        if (IsImage || AiBusy) return;
        var payload = new Dictionary<string, object?>
        {
            ["action"] = "summarize",
            ["language"] = "zh-CN",
            ["save"] = true,
            ["outputDir"] = OutputDirectory,
        };
        FillAiSource(payload);
        var source = CurrentSubtitleSource();
        if (source.Length > 0) payload["srt"] = source;
        if (!payload.ContainsKey("path") && !payload.ContainsKey("url"))
        {
            AiNotice = "请先加载媒体或字幕内容，再生成摘要";
            return;
        }
        AiResultText = "";
        using var doc = await ExecuteAiAsync(payload);
        if (doc is null) return;
        var root = doc.RootElement;
        var sb = new StringBuilder();
        var summary = JsonString(root, "summary");
        if (summary.Length > 0) sb.AppendLine("【摘要】").AppendLine(summary).AppendLine();
        if (root.TryGetProperty("keyPoints", out var points) && points.ValueKind == JsonValueKind.Array)
        {
            var list = points.EnumerateArray()
                .Where(x => x.ValueKind == JsonValueKind.String)
                .Select(x => x.GetString() ?? "").Where(x => x.Trim().Length > 0).ToList();
            if (list.Count > 0)
            {
                sb.AppendLine("【要点】");
                foreach (var point in list) sb.AppendLine("• " + point);
                sb.AppendLine();
            }
        }
        if (root.TryGetProperty("chapters", out var chapters) && chapters.ValueKind == JsonValueKind.Array)
        {
            var items = chapters.EnumerateArray().Where(x => x.ValueKind == JsonValueKind.Object).ToList();
            if (items.Count > 0)
            {
                sb.AppendLine("【内容章节】");
                foreach (var ch in items)
                {
                    var title = JsonString(ch, "title");
                    var start = ch.TryGetProperty("start", out var st) && st.TryGetDouble(out var sv) ? sv : 0;
                    sb.AppendLine($"{MediaUtil.FormatDuration(Math.Max(0, start))}  {title}");
                }
                sb.AppendLine();
            }
        }
        if (root.TryGetProperty("tags", out var tags) && tags.ValueKind == JsonValueKind.Array)
        {
            var list = tags.EnumerateArray()
                .Where(x => x.ValueKind == JsonValueKind.String)
                .Select(x => x.GetString() ?? "").Where(x => x.Trim().Length > 0).ToList();
            if (list.Count > 0) sb.AppendLine("【标签】" + string.Join(" ", list.Select(t => "#" + t)));
        }
        var savedName = JsonString(root, "filename");
        var savedPath = JsonString(root, "savedPath");
        if (sb.Length == 0) sb.AppendLine(savedPath.Length > 0 ? "已保存：" + savedPath : "AI 摘要已生成");
        if (savedPath.Length > 0) sb.AppendLine().AppendLine("已保存：" + savedPath);
        AiResultText = sb.ToString().TrimEnd();
        AiNotice = "AI 摘要已生成" + (savedName.Length > 0 ? $"并保存：{savedName}" : "");
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _sourceGeneration++;
        _timer.Stop();
        _hideControlsTimer.Stop();
        _snapshotMessageTimer.Stop();
        ReleasePlayer();
        _imageBitmap?.Dispose();
        _coverBitmap?.Dispose();
        // LibVLC 是进程内共享的，这里不能释放，否则下一个预览会失败。
        _libvlc = null;
    }

    private void Raise(string name) => PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));

    private bool Set<T>(ref T field, T value, [CallerMemberName] string? name = null)
    {
        if (EqualityComparer<T>.Default.Equals(field, value)) return false;
        field = value;
        PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name!));
        if (name == nameof(Error)) Raise(nameof(HasError));
        return true;
    }
}

public sealed class RelayCommand : ICommand
{
    private readonly Action<object?> _action;
    public RelayCommand(Action action) : this(_ => action()) { }
    public RelayCommand(Action<object?> action) => _action = action;
    public event EventHandler? CanExecuteChanged;
    public bool CanExecute(object? parameter) => true;
    public void Execute(object? parameter) => _action(parameter);
    public void RaiseCanExecuteChanged() => CanExecuteChanged?.Invoke(this, EventArgs.Empty);
}
