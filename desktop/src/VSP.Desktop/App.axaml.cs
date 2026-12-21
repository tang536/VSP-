using Avalonia;
using Avalonia.Controls;
using Avalonia.Controls.ApplicationLifetimes;
using Avalonia.Input.Platform;
using Avalonia.Markup.Xaml;
using Avalonia.Media;
using Avalonia.Platform;
using Avalonia.Styling;
using Avalonia.Threading;
using Avalonia.VisualTree;
using LibVLCSharp.Shared;
using System.Runtime.InteropServices;
using VSP.Core;

namespace VSP.Desktop;

public partial class App : Application
{
    public static AppServices Services { get; private set; } = null!;
    private static TrayIcon? _tray;
    private static TrayIcons? _trayIcons;
    private static bool _exitRequested;
    internal static bool IsTrayHidden { get; private set; }

    // 桌面端增强：剪贴板链接监听 + 全局热键。都只在主窗创建后启动，
    // 关闭对应开关立即停止，不需要重启。
    private static MainWindow? _mainWindow;
    private static MainViewModel? _mainViewModel;
    private static DispatcherTimer? _clipboardTimer;
    private static bool _clipboardBusy;
    private static string _lastClipboardText = "";
    private static Thread? _hotkeyThread;
    private static volatile bool _hotkeyRunning;
    private static volatile bool _globalHotkeyEnabled;
    private static volatile bool _mediaKeysActive;
    private static uint _hotkeyThreadId;
    private static ManualResetEventSlim? _hotkeyReady;
    private const int HotkeyId = 0x5653; // "VS"
    private const int MediaPlayPauseId = 0x5654;
    private const int MediaNextId = 0x5655;
    private const int MediaPrevId = 0x5656;
    private const int MediaStopId = 0x5657;
    private const uint MOD_ALT = 0x0001;
    private const uint MOD_CONTROL = 0x0002;
    private const uint VK_V = 0x56;
    private const uint VK_MEDIA_NEXT_TRACK = 0xB0;
    private const uint VK_MEDIA_PREV_TRACK = 0xB1;
    private const uint VK_MEDIA_STOP = 0xB2;
    private const uint VK_MEDIA_PLAY_PAUSE = 0xB3;
    private const uint WM_HOTKEY = 0x0312;
    private const uint WM_APP_STOP = 0x8001;

    [StructLayout(LayoutKind.Sequential)]
    private struct MSG
    {
        public IntPtr hwnd;
        public uint message;
        public UIntPtr wParam;
        public IntPtr lParam;
        public uint time;
        public int ptX;
        public int ptY;
    }

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool RegisterHotKey(IntPtr hWnd, int id, uint fsModifiers, uint vk);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool UnregisterHotKey(IntPtr hWnd, int id);

    [DllImport("user32.dll")]
    private static extern int GetMessage(out MSG lpMsg, IntPtr hWnd, uint wMsgFilterMin, uint wMsgFilterMax);

    [DllImport("user32.dll")]
    private static extern bool PostThreadMessage(uint idThread, uint msg, UIntPtr wParam, IntPtr lParam);

    [DllImport("kernel32.dll")]
    private static extern uint GetCurrentThreadId();

    /// <summary>窗口收进托盘时，接收通知至少能通过托盘提示文本让用户看见。</summary>
    public static void SetTrayHint(string message)
    {
        if (_tray is not null)
        {
            _tray.ToolTipText = "全能工具箱 · " + message;
            if (!_tray.IsVisible) _tray.IsVisible = true;
        }
    }

    public override void Initialize() => AvaloniaXamlLoader.Load(this);

    /// <summary>换图标时同步通知区图标，托盘菜单不用重开。</summary>
    public static void RefreshTrayIcon(WindowIcon? icon)
    {
        if (_tray is null || icon is null) return;
        try { _tray.Icon = icon; } catch { }
    }

    /// <summary>
    /// 旧版引擎在没有私有目录时把 vsp_tasks.json / vsp_control.json 写进了下载目录，
    /// 用户会以为是自己下载的文件。任务快照搬到 APPDATA 继续用（保留未完成队列），
    /// 控制文件是一次性的暂停标记，直接删掉。
    /// </summary>
    private static void CleanupLegacyEngineFiles(string? downloadDir)
    {
        if (string.IsNullOrWhiteSpace(downloadDir) || !Directory.Exists(downloadDir)) return;
        var dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "VSP解析");
        try { Directory.CreateDirectory(dir); } catch { }
        foreach (var name in new[] { "vsp_tasks.json", "vsp_rules.json" })
        {
            try
            {
                var path = Path.Combine(downloadDir, name);
                if (!File.Exists(path)) continue;
                var target = Path.Combine(dir, name);
                if (!File.Exists(target)) File.Move(path, target);
                else File.Delete(path);
            }
            catch { }
        }
        try
        {
            var control = Path.Combine(downloadDir, "vsp_control.json");
            if (File.Exists(control)) File.Delete(control);
        }
        catch { }
    }

    public override void OnFrameworkInitializationCompleted()
    {
        Services = new AppServices();
        ApplyTheme(Services.Settings.Theme);
        try { CleanupLegacyEngineFiles(Services.Settings.DownloadDir); } catch { }
        try
        {
            var vlcDir = Path.Combine(AppContext.BaseDirectory, "libvlc", "win-x64");
            LibVLCSharp.Shared.Core.Initialize(Directory.Exists(vlcDir) ? vlcDir : AppContext.BaseDirectory);
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine("VLC init failed: " + ex.Message);
        }

        if (ApplicationLifetime is IClassicDesktopStyleApplicationLifetime desktop)
        {
            // 上一轮换图标留下的 exe 备份，启动成功后可以删。
            IconTheme.CleanupAfterSwap();
            try { IconTheme.Build(Services.Settings.AppIconTheme, Services.Settings.AppIconCustomPath); }
            catch (Exception ex) { System.Diagnostics.Debug.WriteLine("icon build failed: " + ex.Message); }

            // 之后新开的弹窗（更新说明 / 站点规则 / 重复文件…）自动继承应用图标。
            Window.WindowOpenedEvent.AddClassHandler<Window>((w, _) =>
            {
                try { if (IconTheme.CurrentIcon is not null) w.Icon = IconTheme.CurrentIcon; } catch { }
            });

            var vm = new MainViewModel(Services);
            var window = new MainWindow { DataContext = vm };
            desktop.MainWindow = window;
            desktop.Exit += (_, _) =>
            {
                try { Services.Automation.Dispose(); } catch { }
                try { Services.Downloads.FlushQueue(); } catch { }
                Services.Dispose();
                IconTheme.SwapOnExit();
            };

            SetupTray(desktop, window);
            SetupIntegration(window, vm);
            try { Services.Automation.Start(); } catch { }
            // 冷启动进场动画：先显示 Splash，播完后再显示主窗口。
            var splash = new SplashWindow();
            splash.Show();
            _ = ShowMainWindowAsync(desktop, splash, window);
        }
        base.OnFrameworkInitializationCompleted();
    }

    /// <summary>
    /// 点关闭只把窗口收进托盘：后台下载 / 局域网服务继续运行，托盘菜单可以重新打开或退出。
    /// </summary>
    private static void SetupTray(IClassicDesktopStyleApplicationLifetime desktop, MainWindow window)
    {
        window.Closing += (_, e) =>
        {
            if (_exitRequested) return;
            e.Cancel = true;
            HideToTray(window);
        };

        var created = false;
        window.Opened += (_, _) =>
        {
            if (created) return;
            created = true;
            CreateTray(desktop, window);
        };
    }

    private static void HideToTray(Window window)
    {
        IsTrayHidden = true;
        window.WindowState = WindowState.Normal;
        window.ShowInTaskbar = false;
        window.Hide();
    }

    internal static void RestoreFromTray(Window window)
    {
        IsTrayHidden = false;
        window.Show();
        window.WindowState = WindowState.Normal;
        window.ShowInTaskbar = true;
        window.Activate();
        window.Focus();
    }

    private static void CreateTray(IClassicDesktopStyleApplicationLifetime desktop, MainWindow window)
    {
        var menu = new NativeMenu();
        var open = new NativeMenuItem("打开主界面");
        open.Click += (_, _) => RestoreFromTray(window);
        var exit = new NativeMenuItem("退出");
        exit.Click += (_, _) =>
        {
            _exitRequested = true;
            desktop.Shutdown();
        };
        menu.Add(open);
        menu.Add(new NativeMenuItemSeparator());
        menu.Add(exit);

        var tray = new TrayIcon { Menu = menu, ToolTipText = "全能工具箱" };
        tray.Clicked += (_, _) => RestoreFromTray(window);
        // 先设图标再设 IsVisible，顺序反了 Windows 上有机会注册出无图标的空白托盘项。
        try
        {
            if (IconTheme.CurrentIcon is not null)
            {
                tray.Icon = IconTheme.CurrentIcon;
            }
            else
            {
                using var stream = AssetLoader.Open(new Uri("avares://VSP.Desktop/Assets/app.png"));
                tray.Icon = new WindowIcon(stream);
            }
        }
        catch (Exception ex)
        {
            System.Diagnostics.Debug.WriteLine("tray icon failed: " + ex.Message);
        }

        // Avalonia 12 的托盘图标只有挂到 Application.Icons 上才会创建平台实现；
        // 单独 new TrayIcon + IsVisible=true 只是改了一个属性，不会在通知区注册任何图标。
        _tray = tray;
        _trayIcons = new TrayIcons { tray };
        TrayIcon.SetIcons(Current!, _trayIcons);
        tray.IsVisible = true;

        desktop.Exit += (_, _) =>
        {
            _tray = null;
            _trayIcons = null;
            tray.IsVisible = false;
        };
    }

    /// <summary>主窗就绪后挂上剪贴板监听和全局热键；两者都由设置页即时开关。</summary>
    private static void SetupIntegration(MainWindow window, MainViewModel vm)
    {
        _mainWindow = window;
        _mainViewModel = vm;
        ApplyIntegrationSettings();
    }

    internal static void ApplyIntegrationSettings()
    {
        if (Services?.Settings is not { } settings) return;
        ApplyClipboardWatch(settings.ClipboardWatch);
        ApplyGlobalHotkey(settings.GlobalHotkey);
    }

    private static void ApplyClipboardWatch(bool enabled)
    {
        if (!enabled)
        {
            if (_clipboardTimer is not null)
            {
                _clipboardTimer.Stop();
                _clipboardTimer.Tick -= OnClipboardTick;
                _clipboardTimer = null;
            }
            return;
        }
        if (_clipboardTimer is not null) return;
        _clipboardSeeded = false;
        _clipboardTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(900) };
        _clipboardTimer.Tick += OnClipboardTick;
        _clipboardTimer.Start();
    }

    private static bool _clipboardSeeded;

    private static async void OnClipboardTick(object? sender, EventArgs e)
    {
        if (_clipboardBusy || _mainWindow is null) return;
        _clipboardBusy = true;
        try
        {
            var clipboard = TopLevel.GetTopLevel(_mainWindow)?.Clipboard;
            if (clipboard is null) return;
            var text = (await clipboard.TryGetTextAsync())?.Trim() ?? "";
            // 启动后的第一次读取只作为基线，不把旧剪贴板内容硬塞给用户。
            if (!_clipboardSeeded)
            {
                _clipboardSeeded = true;
                _lastClipboardText = text;
                return;
            }
            if (text.Length == 0 || string.Equals(text, _lastClipboardText, StringComparison.Ordinal))
                return;
            _lastClipboardText = text;
            // 智能剪贴板：不再要求整段文本只能是纯链接；论坛/分享文案里带的第一条 http(s) 链接也能识别。
            var link = UrlExtractor.FirstHttpUrl(text);
            if (link.Length == 0) return;
            _mainViewModel?.ApplyClipboardLink(link);
        }
        catch
        {
            // 剪贴板被其他程序占用时忽略这一轮，下一轮继续。
        }
        finally
        {
            _clipboardBusy = false;
        }
    }

    private static void ApplyGlobalHotkey(bool enabled)
    {
        if (_globalHotkeyEnabled == enabled && _hotkeyThread is { IsAlive: true }) return;
        _globalHotkeyEnabled = enabled;
        RestartHotkeyThread();
    }

    /// <summary>预览打开期间注册系统媒体键；关闭预览后立即注销，不抢占其他播放器。</summary>
    internal static void SetMediaKeysActive(bool active)
    {
        if (_mediaKeysActive == active) return;
        _mediaKeysActive = active;
        RestartHotkeyThread();
    }

    private static void RestartHotkeyThread()
    {
        StopHotkeyThread();
        if (!_globalHotkeyEnabled && !_mediaKeysActive) return;
        _hotkeyRunning = true;
        _hotkeyReady = new ManualResetEventSlim(false);
        _hotkeyThread = new Thread(HotkeyLoop)
        {
            IsBackground = true,
            Name = "vsp-global-hotkey",
        };
        _hotkeyThread.Start();
    }

    private static void StopHotkeyThread()
    {
        if (_hotkeyThread is null) return;
        _hotkeyRunning = false;
        try { _hotkeyReady?.Wait(300); } catch { }
        var id = _hotkeyThreadId;
        if (id != 0)
            PostThreadMessage(id, WM_APP_STOP, UIntPtr.Zero, IntPtr.Zero);
        try { _hotkeyThread.Join(800); } catch { }
        _hotkeyThread = null;
        _hotkeyThreadId = 0;
        _hotkeyReady = null;
    }

    private static void HotkeyLoop()
    {
        _hotkeyThreadId = GetCurrentThreadId();
        if (!_hotkeyRunning)
        {
            _hotkeyReady?.Set();
            _hotkeyThreadId = 0;
            return;
        }
        // 注册到线程消息队列，不依赖窗口句柄；托盘隐藏时热键仍然有效。
        bool globalRegistered = _globalHotkeyEnabled &&
            RegisterHotKey(IntPtr.Zero, HotkeyId, MOD_CONTROL | MOD_ALT, VK_V);
        bool playRegistered = _mediaKeysActive &&
            RegisterHotKey(IntPtr.Zero, MediaPlayPauseId, 0, VK_MEDIA_PLAY_PAUSE);
        bool nextRegistered = _mediaKeysActive &&
            RegisterHotKey(IntPtr.Zero, MediaNextId, 0, VK_MEDIA_NEXT_TRACK);
        bool prevRegistered = _mediaKeysActive &&
            RegisterHotKey(IntPtr.Zero, MediaPrevId, 0, VK_MEDIA_PREV_TRACK);
        bool stopRegistered = _mediaKeysActive &&
            RegisterHotKey(IntPtr.Zero, MediaStopId, 0, VK_MEDIA_STOP);
        _hotkeyReady?.Set();
        if (!globalRegistered && !playRegistered && !nextRegistered && !prevRegistered && !stopRegistered)
        {
            _hotkeyRunning = false;
            _hotkeyThreadId = 0;
            return;
        }
        try
        {
            while (_hotkeyRunning && GetMessage(out var msg, IntPtr.Zero, 0, 0) > 0)
            {
                if (msg.message == WM_APP_STOP) break;
                if (msg.message != WM_HOTKEY) continue;
                var id = unchecked((int)msg.wParam.ToUInt64());
                if (id == HotkeyId)
                {
                    if (!_globalHotkeyEnabled) continue;
                    Dispatcher.UIThread.Post(() =>
                    {
                        if (_mainWindow is null) return;
                        RestoreFromTray(_mainWindow);
                        FocusUrlBox(_mainWindow);
                    });
                }
                else if (id == MediaPlayPauseId)
                    PostMediaKey(0);
                else if (id == MediaNextId)
                    PostMediaKey(1);
                else if (id == MediaPrevId)
                    PostMediaKey(2);
                else if (id == MediaStopId)
                    PostMediaKey(3);
            }
        }
        finally
        {
            if (globalRegistered) UnregisterHotKey(IntPtr.Zero, HotkeyId);
            if (playRegistered) UnregisterHotKey(IntPtr.Zero, MediaPlayPauseId);
            if (nextRegistered) UnregisterHotKey(IntPtr.Zero, MediaNextId);
            if (prevRegistered) UnregisterHotKey(IntPtr.Zero, MediaPrevId);
            if (stopRegistered) UnregisterHotKey(IntPtr.Zero, MediaStopId);
            _hotkeyThreadId = 0;
        }
    }

    private static void PostMediaKey(int action)
    {
        var vm = _mainViewModel;
        Dispatcher.UIThread.Post(() => vm?.HandleMediaKey(action));
    }

    private static void FocusUrlBox(Window window)
    {
        try
        {
            var box = window.GetVisualDescendants().OfType<TextBox>()
                .FirstOrDefault(t => t.Name == "UrlBox");
            box?.Focus();
        }
        catch { }
    }

    private static async System.Threading.Tasks.Task ShowMainWindowAsync(
        IClassicDesktopStyleApplicationLifetime desktop, SplashWindow splash, MainWindow window)
    {
        await splash.PlayAsync();
        window.Show();
        try { splash.Close(); } catch { /* 进场窗关闭失败不影响主窗 */ }
        // 冷启动带参数（vsp:// 协议、文件关联、右键「用 VSP 解析」）时直接交给主流程。
        var startupArgs = desktop.Args ?? [];
        if (startupArgs.Length > 0 && window.DataContext is MainViewModel startupVm)
        {
            try { startupVm.HandleCommandLine(startupArgs); } catch { /* 参数解析失败不阻塞启动 */ }
        }
    }

    /// <summary>
    /// Web 端用 CSS 变量切换主题；桌面端用同名调色板替换 DynamicResource。
    /// 两套颜色值取自 Web/front/src/App.css 与 Android res/values。
    /// </summary>
    public static void ApplyTheme(string theme)
    {
        var dark = string.Equals(theme, "Dark", StringComparison.OrdinalIgnoreCase);
        var palette = new Dictionary<string, string>();
        void Add(string key, string hex) => palette[key] = hex;

        if (dark)
        {
            Add("AppBackground", "#12110E");
            Add("Surface", "#1A1915");
            Add("Surface2", "#24211A");
            Add("Ink", "#F4F0E4");
            Add("InkDim", "#A29C8C");
            Add("Line", "#302D24");
            Add("Accent", "#FFC400");
            Add("Accent2", "#FFC400");
            Add("AccentPress", "#EFB500");
            Add("AccentSoft", "#3B320F");
            Add("AccentInk", "#FFD54D");
            Add("AccentLine", "#5A4A14");
            Add("Danger", "#FF6B5E");
            Add("DangerSoft", "#3A1D1B");
            Add("Ok", "#57C777");
            Add("OkSoft", "#16301F");
            Add("ChipBg", "#24211A");
            Add("OnAccent", "#1D1B13");
            Add("PlayerBar", "#E6192231");
        }
        else
        {
            Add("AppBackground", "#F6F6F4");
            Add("Surface", "#FFFFFF");
            Add("Surface2", "#F1F1EE");
            Add("Ink", "#1A1A18");
            Add("InkDim", "#6F6F6C");
            Add("Line", "#E7E7E3");
            Add("Accent", "#FFC400");
            Add("Accent2", "#FFC400");
            Add("AccentPress", "#EFB500");
            Add("AccentSoft", "#FFF3C4");
            Add("AccentInk", "#7A5600");
            Add("AccentLine", "#ECDA9B");
            Add("Danger", "#C42B1C");
            Add("DangerSoft", "#FDE7E5");
            Add("Ok", "#2F7D32");
            Add("OkSoft", "#E8F3E8");
            Add("ChipBg", "#F1F1EE");
            Add("OnAccent", "#1D1B13");
            Add("PlayerBar", "#E6192231");
        }

        // 主题色（琥珀黄 / 樱花粉）与深浅色独立组合。
        if (string.Equals(Services?.Settings.AccentTheme, "pink", StringComparison.OrdinalIgnoreCase))
        {
            if (dark)
            {
                palette["Accent"] = "#FF6FA5";
                palette["Accent2"] = "#FF6FA5";
                palette["AccentPress"] = "#E85C91";
                palette["AccentSoft"] = "#3A1F2A";
                palette["AccentInk"] = "#FFA9C8";
                palette["AccentLine"] = "#5A2C3E";
                palette["OnAccent"] = "#2B0A17";
            }
            else
            {
                palette["Accent"] = "#FF6FA5";
                palette["Accent2"] = "#FF6FA5";
                palette["AccentPress"] = "#EB5C93";
                palette["AccentSoft"] = "#FFE7F0";
                palette["AccentInk"] = "#A81D53";
                palette["AccentLine"] = "#F5C6D8";
                palette["OnAccent"] = "#2B0A17";
            }
        }

        // 只覆盖调色板键，保留 XAML 里定义的图标几何等静态资源。
        var res = Current!.Resources;
        foreach (var (key, hex) in palette) res[key] = B(hex);
        // 品牌色保持纯黄平涂，不再使用蓝紫渐变。
        res["AccentGradient"] = B((string)palette["Accent"]);
        Current.RequestedThemeVariant = dark ? ThemeVariant.Dark : ThemeVariant.Light;
    }

    private static SolidColorBrush B(string hex)
    {
        var h = hex.TrimStart('#');
        if (h.Length == 6) h = "FF" + h;
        return new SolidColorBrush(Color.FromUInt32(Convert.ToUInt32(h, 16)));
    }
}
