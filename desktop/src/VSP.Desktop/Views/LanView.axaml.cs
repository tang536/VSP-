using Avalonia;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.Threading;

namespace VSP.Desktop.Views;

public partial class LanView : UserControl
{
    private static readonly TimeSpan OverlayIdleTimeout = TimeSpan.FromSeconds(5);

    private bool _pressing;
    private double _downX, _downY;
    private MainViewModel? _bound;
    private readonly DispatcherTimer _overlayTimer;
    private DateTime _overlayTouchedAt = DateTime.MinValue;
    private bool _overlayShown = true;

    public LanView()
    {
        InitializeComponent();
        RemoteScreen.PointerPressed += OnScreenPressed;
        RemoteScreen.PointerMoved += OnScreenMoved;
        RemoteScreen.PointerReleased += OnScreenReleased;
        RemoteScreen.DoubleTapped += (_, _) => ToggleFullscreen();

        // 鼠标一动就重新计时；5 秒无操作后把远控浮层淡出，画面保持干净。
        _overlayTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(500) };
        _overlayTimer.Tick += (_, _) => UpdateOverlayVisibility();
        PointerMoved += (_, _) => ShowOverlay();
        PointerPressed += (_, _) => ShowOverlay();

        AttachedToVisualTree += (_, _) =>
        {
            BindEvents();
            _overlayTimer.Start();
            if (DataContext is MainViewModel vm) UpdateRemoteLayout(vm.IsRemoteControlling);
            ShowOverlay();
        };
        DetachedFromVisualTree += (_, _) =>
        {
            _overlayTimer.Stop();
            SetWindowFullscreen(false);
            UnbindEvents();
        };
    }

    private void BindEvents()
    {
        if (DataContext is not MainViewModel vm || ReferenceEquals(vm, _bound)) return;
        UnbindEvents();
        _bound = vm;
        vm.RequestOpenLanDevices += OpenDevicesWindow;
        vm.RequestLanSettings += OpenLanSettingsWindow;
        vm.RequestPairDialog += OpenPairWindow;
        vm.RequestControlDialog += OpenControlWindow;
        vm.PropertyChanged += OnViewModelPropertyChanged;
        if (OwnerWindow() is { } window)
            window.PropertyChanged += OnWindowPropertyChanged;
    }

    private void UnbindEvents()
    {
        if (_bound is null) return;
        _bound.RequestOpenLanDevices -= OpenDevicesWindow;
        _bound.RequestLanSettings -= OpenLanSettingsWindow;
        _bound.RequestPairDialog -= OpenPairWindow;
        _bound.RequestControlDialog -= OpenControlWindow;
        _bound.PropertyChanged -= OnViewModelPropertyChanged;
        if (OwnerWindow() is { } window)
            window.PropertyChanged -= OnWindowPropertyChanged;
        _bound = null;
    }

    private void OnViewModelPropertyChanged(object? sender, System.ComponentModel.PropertyChangedEventArgs e)
    {
        if (e.PropertyName == nameof(MainViewModel.IsRemoteControlling))
        {
            var controlling = _bound is { IsRemoteControlling: true, IsLanPage: true };
            UpdateRemoteLayout(controlling);
            if (controlling)
            {
                ShowOverlay();
            }
            else
            {
                SetWindowFullscreen(false);
                HideOverlay();
            }
            return;
        }

        if (e.PropertyName == nameof(MainViewModel.IsLanPage) && (_bound is null || !_bound.IsLanPage))
        {
            UpdateRemoteLayout(false);
            SetWindowFullscreen(false);
            HideOverlay();
        }
    }

    /// <summary>远控时去掉页面外边距和卡片留白，让画面尽量铺满。</summary>
    private void UpdateRemoteLayout(bool controlling)
    {
        LanRoot.Margin = controlling ? new Thickness(0) : new Thickness(28, 24);
        DeviceCard.Padding = controlling ? new Thickness(0) : new Thickness(18);
        DeviceCard.BorderThickness = controlling ? new Thickness(0) : new Thickness(1);
    }

    /// <summary>显示远控浮层并重置 5 秒计时。</summary>
    private void ShowOverlay()
    {
        if (DataContext is not MainViewModel vm || !vm.IsRemoteControlling) return;
        _overlayTouchedAt = DateTime.UtcNow;
        if (_overlayShown) return;
        _overlayShown = true;
        ControlOverlay.Opacity = 1;
        ControlOverlay.IsHitTestVisible = true;
    }

    private void HideOverlay()
    {
        if (!_overlayShown) return;
        _overlayShown = false;
        ControlOverlay.Opacity = 0;
        ControlOverlay.IsHitTestVisible = false;
    }

    private void UpdateOverlayVisibility()
    {
        if (DataContext is not MainViewModel { IsRemoteControlling: true } || !_overlayShown) return;
        if (DateTime.UtcNow - _overlayTouchedAt >= OverlayIdleTimeout) HideOverlay();
    }

    private void OnWindowPropertyChanged(object? sender, AvaloniaPropertyChangedEventArgs e)
    {
        if (e.Property != Window.WindowStateProperty || sender is not Window window) return;
        UpdateFullscreenUi(window.WindowState == WindowState.FullScreen);
    }

    private static Window? OwnerWindow() =>
        Application.Current?.ApplicationLifetime is Avalonia.Controls.ApplicationLifetimes.IClassicDesktopStyleApplicationLifetime lifetime
            ? lifetime.MainWindow : null;

    private void OpenDevicesWindow()
    {
        var owner = OwnerWindow();
        if (owner is null) return;
        // 避免重复打开
        foreach (var w in owner.OwnedWindows)
            if (w is LanDevicesWindow) { w.Activate(); return; }
        new LanDevicesWindow(_bound!).Show(owner);
    }

    private void OpenLanSettingsWindow()
    {
        var owner = OwnerWindow();
        if (owner is null) return;
        foreach (var w in owner.OwnedWindows)
            if (w is LanSettingsWindow) { w.Activate(); return; }
        new LanSettingsWindow(_bound!).Show(owner);
    }

    private void OpenPairWindow()
    {
        var owner = OwnerWindow();
        if (owner is null) return;
        foreach (var w in owner.OwnedWindows)
            if (w is LanPairWindow) { w.Activate(); return; }
        new LanPairWindow(_bound!).Show(owner);
    }

    private void OpenControlWindow()
    {
        var owner = OwnerWindow();
        if (owner is null) return;
        foreach (var w in owner.OwnedWindows)
            if (w is LanControlWindow) { w.Activate(); return; }
        new LanControlWindow(_bound!).Show(owner);
    }

    private void FullScreen_Click(object? sender, RoutedEventArgs e) => ToggleFullscreen();

    private void ToggleOverlay_Click(object? sender, RoutedEventArgs e)
    {
        if (_overlayShown) HideOverlay();
        else ShowOverlay();
    }

    private void QualityLow_Click(object? sender, RoutedEventArgs e) => SetQuality("low");

    private void QualityMedium_Click(object? sender, RoutedEventArgs e) => SetQuality("medium");

    private void QualityHigh_Click(object? sender, RoutedEventArgs e) => SetQuality("high");

    private void SetQuality(string quality)
    {
        if (DataContext is not MainViewModel vm) return;
        vm.LanQuality = quality;
        ShowOverlay();
    }

    private void StopControl_Click(object? sender, RoutedEventArgs e)
    {
        if (DataContext is MainViewModel vm && (vm.IsRemoteControlling || vm.LanControlPending))
            vm.LanToggleControlCommand.Execute(null);
    }

    private void ToggleFullscreen()
    {
        if (DataContext is not MainViewModel vm || !vm.IsRemoteControlling || !vm.IsLanPage) return;
        var window = OwnerWindow();
        if (window is null) return;
        SetWindowFullscreen(window.WindowState != WindowState.FullScreen);
        ShowOverlay();
    }

    private void SetWindowFullscreen(bool enter)
    {
        var vm = DataContext as MainViewModel;
        if (enter && (vm is null || !vm.IsRemoteControlling || !vm.IsLanPage)) enter = false;
        var window = OwnerWindow();
        if (window is null) return;
        if (vm is not null) vm.IsLanFullScreen = enter;
        var wanted = enter ? WindowState.FullScreen : WindowState.Normal;
        if (window.WindowState != wanted) window.WindowState = wanted;
        UpdateFullscreenUi(enter);
    }

    private void UpdateFullscreenUi(bool fullscreen)
    {
        FullscreenEnterIcon.IsVisible = !fullscreen;
        FullscreenExitIcon.IsVisible = fullscreen;
    }

    private bool TryGetPoint(PointerEventArgs e, out double x, out double y)
    {
        x = y = 0;
        if (DataContext is not MainViewModel vm || !vm.IsRemoteControlling) return false;
        var pos = e.GetPosition(RemoteScreen);
        var w = RemoteScreen.Bounds.Width;
        var h = RemoteScreen.Bounds.Height;
        if (w <= 0 || h <= 0) return false;
        x = Math.Clamp(pos.X / w, 0, 1);
        y = Math.Clamp(pos.Y / h, 0, 1);
        return true;
    }

    private void OnScreenPressed(object? sender, PointerPressedEventArgs e)
    {
        ShowOverlay();
        if (!TryGetPoint(e, out var x, out var y)) return;
        _pressing = true;
        _downX = x;
        _downY = y;
        e.Pointer.Capture(RemoteScreen);
    }

    private void OnScreenMoved(object? sender, PointerEventArgs e)
    {
        ShowOverlay();
        // 桌面端拖拽即视为滑动：抬起时统一发送 swipe，避免每帧都发请求。
        if (!_pressing) return;
    }

    private void OnScreenReleased(object? sender, PointerReleasedEventArgs e)
    {
        if (!_pressing) return;
        _pressing = false;
        if (DataContext is not MainViewModel vm || !vm.IsRemoteControlling) return;
        if (!TryGetPoint(e, out var x, out var y)) return;
        var dx = x - _downX;
        var dy = y - _downY;
        if (Math.Abs(dx) > 0.01 || Math.Abs(dy) > 0.01)
            vm.LanSwipeCommand.Execute((_downX, _downY, x, y));
        else
            vm.LanTapCommand.Execute((x, y));
    }
}
