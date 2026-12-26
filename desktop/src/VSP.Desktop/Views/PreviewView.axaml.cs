using System.ComponentModel;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.Platform.Storage;
using Avalonia.VisualTree;
using LibVLCSharp.Avalonia;
using LibVLCSharp.Shared;

namespace VSP.Desktop.Views;

public partial class PreviewView : UserControl
{
    
    private static readonly string SnapshotDir = InitSnapshotDir();

    private static string InitSnapshotDir()
    {
        var dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyPictures), "VSP解析");
        Directory.CreateDirectory(dir);
        return dir;
    }

    
    
    private static readonly Lazy<LibVLC> SharedVlc = new(() =>
        new LibVLC("--network-caching=1000", "--no-video-title-show", "--quiet",
            $"--snapshot-path={SnapshotDir}", "--snapshot-format=png",
            "--snapshot-prefix=vsp-", "--snapshot-sequential"));

    private PreviewViewModel? _bound;
    private Window? _window;
    private int _generation;
    private Point? _lastPointerPos;

    public PreviewView()
    {
        InitializeComponent();
        DataContextChanged += (_, _) => OnDataContextChanged();
    }

    protected override void OnAttachedToVisualTree(VisualTreeAttachmentEventArgs e)
    {
        base.OnAttachedToVisualTree(e);
        _window = TopLevel.GetTopLevel(this) as Window;
        if (_window is not null)
        {
            _window.KeyDown += OnKeyDown;
            _window.Activated += OnWindowActivated;
        }
        if (DataContext is PreviewViewModel vm) ApplyFullScreen(vm.IsFullScreen);
    }

    protected override void OnDetachedFromVisualTree(VisualTreeAttachmentEventArgs e)
    {
        if (_window is not null)
        {
            _window.KeyDown -= OnKeyDown;
            _window.Activated -= OnWindowActivated;
        }
        _window = null;
        base.OnDetachedFromVisualTree(e);
    }

    private void OnWindowActivated(object? sender, EventArgs e)
    {
        if (DataContext is PreviewViewModel vm) vm.NotifyWindowActiveChanged(true);
    }

    private void OnKeyDown(object? sender, KeyEventArgs e)
    {
        if (DataContext is not PreviewViewModel vm || e.KeyModifiers != KeyModifiers.None) return;

        switch (e.Key)
        {
            case Key.Escape:
                if (!vm.IsFullScreen) return;
                vm.SetFullScreen(false);
                break;
            case Key.Space:
                if (vm.IsImage) return;
                vm.PlayPauseCommand.Execute(null);
                break;
            case Key.Left:
                vm.SeekBackCommand.Execute(null);
                break;
            case Key.Right:
                vm.SeekForwardCommand.Execute(null);
                break;
            case Key.Up:
                vm.ChangeVolume(5);
                break;
            case Key.Down:
                vm.ChangeVolume(-5);
                break;
            case Key.M:
                vm.ToggleMuteCommand.Execute(null);
                break;
            case Key.F:
                vm.ToggleFullScreenCommand.Execute(null);
                break;
            case Key.S:
                vm.SnapshotCommand.Execute(null);
                break;
            default:
                return;
        }
        e.Handled = true;
    }

    
    private void OnMediaPointerWheel(object? sender, PointerWheelEventArgs e)
    {
        if (DataContext is not PreviewViewModel vm) return;
        vm.ChangeVolume(e.Delta.Y > 0 ? 5 : -5);
        e.Handled = true;
    }

    
    private void OnMediaDoubleTapped(object? sender, RoutedEventArgs e)
    {
        if (DataContext is not PreviewViewModel vm) return;
        vm.ToggleFullScreenCommand.Execute(null);
        e.Handled = true;
    }

    
    private void OnMediaPointerMoved(object? sender, PointerEventArgs e)
    {
        NotifyIfMoved(e);
    }

    
    private void OnMediaPointerPressed(object? sender, PointerPressedEventArgs e)
    {
        _lastPointerPos = e.GetPosition(this);
        if (DataContext is PreviewViewModel vm) vm.NotifyPointerActivity();
    }

    
    private void OnAudioBarPointerMoved(object? sender, PointerEventArgs e)
    {
        NotifyIfMoved(e);
    }

    
    
    
    
    private void NotifyIfMoved(PointerEventArgs e)
    {
        var pos = e.GetPosition(this);
        if (_lastPointerPos is { } last &&
            Math.Abs(pos.X - last.X) + Math.Abs(pos.Y - last.Y) < 3) return;
        _lastPointerPos = pos;
        if (DataContext is PreviewViewModel vm) vm.NotifyPointerActivity();
    }

    
    private void OnAudioBarPointerPressed(object? sender, PointerPressedEventArgs e)
    {
        _lastPointerPos = e.GetPosition(this);
        if (DataContext is PreviewViewModel vm) vm.SetControlsPressed(true);
    }

    private void OnAudioBarPointerReleased(object? sender, PointerReleasedEventArgs e)
    {
        if (DataContext is PreviewViewModel vm) vm.SetControlsPressed(false);
    }

    private void OnAudioBarPointerCaptureLost(object? sender, PointerCaptureLostEventArgs e)
    {
        if (DataContext is PreviewViewModel vm) vm.SetControlsPressed(false);
    }

    private void OnSubtitleRequested()
    {
        if (DataContext is PreviewViewModel vm) _ = PickSubtitleAsync(vm);
    }

    private async Task PickSubtitleAsync(PreviewViewModel vm)
    {
        try
        {
            var top = TopLevel.GetTopLevel(this);
            if (top?.StorageProvider is not { } storage) return;
            var files = await storage.OpenFilePickerAsync(new Avalonia.Platform.Storage.FilePickerOpenOptions
            {
                Title = "选择字幕文件",
                AllowMultiple = false,
                FileTypeFilter =
                [
                    new Avalonia.Platform.Storage.FilePickerFileType("字幕文件")
                    {
                        Patterns = ["*.srt", "*.vtt", "*.ass", "*.ssa"],
                    },
                ],
            });
            var path = files.FirstOrDefault()?.TryGetLocalPath();
            if (string.IsNullOrEmpty(path)) return;
            if (ReferenceEquals(DataContext, vm)) vm.SetSubtitle(path);
        }
        catch { }
    }

    private void OnDataContextChanged()
    {
        var vm = DataContext as PreviewViewModel;
        if (ReferenceEquals(vm, _bound)) return;

        if (_bound is not null)
        {
            _bound.PropertyChanged -= OnVmPropertyChanged;
            _bound.SubtitleRequested -= OnSubtitleRequested;
            _bound.SourceChanging -= OnSourceChanging;
            _bound.SourceChanged -= OnSourceChanged;
        }
        _bound = vm;
        _generation++;
        DetachPlayer();

        if (vm is null) return;

        vm.SnapshotDirectory = SnapshotDir;
        vm.PropertyChanged += OnVmPropertyChanged;
        vm.SubtitleRequested += OnSubtitleRequested;
        vm.SourceChanging += OnSourceChanging;
        vm.SourceChanged += OnSourceChanged;
        StartCurrentSource(vm);
    }

    private void OnSourceChanging()
    {
        DetachPlayer();
        _bound?.ReleasePlayer();
    }

    private void OnSourceChanged()
    {
        if (DataContext is PreviewViewModel vm && ReferenceEquals(vm, _bound))
            StartCurrentSource(vm);
    }

    private void StartCurrentSource(PreviewViewModel vm)
    {
        _generation++;
        DetachPlayer();
        if (vm.IsImage)
        {
            _ = vm.LoadImageAsync();
            return;
        }
        if (vm.IsAudio) _ = vm.LoadCoverAsync();
        _ = InitializePlayerAsync(vm, _generation);
    }

    
    
    
    
    private async Task InitializePlayerAsync(PreviewViewModel vm, int generation)
    {
        var url = vm.Url;
        var audioUrl = vm.AudioUrl;
        var options = vm.BuildMediaOptions();
        var isAudio = vm.IsAudio;
        try
        {
            var (libvlc, player, media) = await Task.Run(() =>
            {
                var vlc = SharedVlc.Value;
                var p = new MediaPlayer(vlc);
                var m = new Media(vlc, new Uri(url), options);
                if (!string.IsNullOrWhiteSpace(audioUrl))
                {
                    try { m.AddSlave(MediaSlaveType.Audio, 4, new Uri(audioUrl)); } catch { }
                }
                return (vlc, p, m);
            });

            
            if (generation != _generation || !ReferenceEquals(DataContext, vm))
            {
                media.Dispose();
                player.Dispose();
                return;
            }

            var view = this.FindControl<VideoView>("VideoView");
            
            if (view is not null && !isAudio) view.MediaPlayer = player;
            vm.Attach(libvlc, player, media);
            player.Play(media);
        }
        catch (Exception ex)
        {
            if (generation == _generation)
                vm.ReportError("播放器初始化失败：" + ex.Message);
        }
    }

    private void DetachPlayer()
    {
        var view = this.FindControl<VideoView>("VideoView");
        if (view is not null) view.MediaPlayer = null;
    }

    private void OnVmPropertyChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName == nameof(PreviewViewModel.IsFullScreen) && DataContext is PreviewViewModel vm)
            ApplyFullScreen(vm.IsFullScreen);
    }

    private void ApplyFullScreen(bool on)
    {
        if (_window is null) return;
        if (on) _window.WindowState = WindowState.FullScreen;
        else if (_window.WindowState == WindowState.FullScreen) _window.WindowState = WindowState.Normal;
    }
}
