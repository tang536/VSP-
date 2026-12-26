using System.ComponentModel;
using System.Runtime.InteropServices;
using Avalonia;
using Avalonia.Animation;
using Avalonia.Controls;
using Avalonia.Controls.Notifications;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.Platform.Storage;
using Avalonia.Media.Transformation;
using Avalonia.Platform;
using Avalonia.Threading;
using VSP.Desktop.Views;

namespace VSP.Desktop;

public partial class MainWindow : Window
{
    private MainViewModel? _vm;
    private bool _ready;
    private WindowNotificationManager? _notifications;

    
    private const uint MF_STRING = 0x00000000;
    private const uint MF_SEPARATOR = 0x00000800;
    private const uint MF_ENABLED = 0x00000000;
    private const uint MF_GRAYED = 0x00000001;
    private const uint TPM_LEFTALIGN = 0x0000;
    private const uint TPM_TOPALIGN = 0x0000;
    private const uint TPM_RETURNCMD = 0x0100;
    private const uint WM_NULL = 0x0000;
    private const uint WM_SYSCOMMAND = 0x0112;
    private const uint SC_RESTORE = 0xF120;
    private const uint SC_MOVE = 0xF010;
    private const uint SC_SIZE = 0xF000;
    private const uint SC_MINIMIZE = 0xF020;
    private const uint SC_MAXIMIZE = 0xF030;
    private const uint SC_CLOSE = 0xF060;

    [DllImport("user32.dll")]
    private static extern IntPtr CreatePopupMenu();

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern bool AppendMenuW(IntPtr hMenu, uint uFlags, UIntPtr uIDNewItem, string lpNewItem);

    [DllImport("user32.dll")]
    private static extern bool DestroyMenu(IntPtr hMenu);

    [DllImport("user32.dll")]
    private static extern int TrackPopupMenu(IntPtr hMenu, uint uFlags, int x, int y, int nReserved,
        IntPtr hWnd, IntPtr prcRect);

    [DllImport("user32.dll")]
    private static extern bool GetCursorPos(out POINT pt);

    [DllImport("user32.dll")]
    private static extern bool SetForegroundWindow(IntPtr hWnd);

    [DllImport("user32.dll")]
    private static extern bool PostMessage(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam);

    [StructLayout(LayoutKind.Sequential)]
    private struct POINT
    {
        public int X;
        public int Y;
    }

    public MainWindow()
    {
        InitializeComponent();
        
        try
        {
            if (IconTheme.CurrentIcon is not null)
            {
                Icon = IconTheme.CurrentIcon;
            }
            else
            {
                using var stream = AssetLoader.Open(new Uri("avares://VSP.Desktop/Assets/app.png"));
                Icon = new WindowIcon(stream);
            }
        }
        catch { }

        
        Opened += (_, _) =>
        {
            FitToScreen();
            UpdateWindowChrome();
            PlayEntrance();
            _notifications ??= new WindowNotificationManager(this)
            {
                Position = NotificationPosition.BottomRight,
                MaxItems = 3,
            };
        };
        PropertyChanged += (_, e) =>
        {
            if (e.Property == WindowStateProperty) UpdateWindowChrome();
        };
        DataContextChanged += (_, _) => BindViewModel();
        AddHandler(DragDrop.DragOverEvent, OnDragOver);
        AddHandler(DragDrop.DropEvent, OnDrop);
    }

    private static void OnDragOver(object? sender, DragEventArgs e)
    {
        var hasFiles = e.DataTransfer.TryGetFiles()?.Length > 0;
        var hasText = !string.IsNullOrEmpty(e.DataTransfer.TryGetText());
        e.DragEffects = hasFiles || hasText ? DragDropEffects.Copy : DragDropEffects.None;
    }

    private void OnDrop(object? sender, DragEventArgs e)
    {
        if (_vm is null) return;
        var paths = e.DataTransfer.TryGetFiles()?
            .OfType<IStorageFile>()
            .Select(f => f.TryGetLocalPath())
            .Where(p => !string.IsNullOrWhiteSpace(p))
            .ToArray();
        if (paths is { Length: > 0 })
        {
            _vm.HandleCommandLine(paths!);
            e.Handled = true;
            return;
        }

        var text = e.DataTransfer.TryGetText();
        if (!string.IsNullOrWhiteSpace(text))
        {
            _vm.HandleCommandLine([text]);
            e.Handled = true;
        }
    }

    private void BindViewModel()
    {
        if (_vm is not null)
        {
            _vm.PropertyChanged -= OnViewModelPropertyChanged;
            _vm.LanNotification = null;
        }
        _vm = DataContext as MainViewModel;
        if (_vm is not null)
        {
            _vm.PropertyChanged += OnViewModelPropertyChanged;
            _vm.LanNotification = ShowLanNotification;
        }
    }

    private void ShowLanNotification(string message, string? filePath)
    {
        Dispatcher.UIThread.Post(() =>
        {
            try
            {
                var notification = new Notification("局域网互传", message, NotificationType.Success,
                    TimeSpan.FromSeconds(10));
                
                if (!string.IsNullOrEmpty(filePath) && File.Exists(filePath))
                {
                    notification.OnClick = () =>
                    {
                        try
                        {
                            System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo
                            {
                                FileName = filePath,
                                UseShellExecute = true
                            });
                        }
                        catch { }
                    };
                }
                _notifications?.Show(notification);
                
                App.SetTrayHint(message);
            }
            catch { }
        });
    }

    
    private void PlayEntrance()
    {
        _ready = true;
        RootContent.Opacity = 1;
        RootContent.RenderTransform = TransformOperations.Parse("translateY(0px)");
    }

    private void OnViewModelPropertyChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (!_ready || _vm is null) return;

        
        Control? page = e.PropertyName switch
        {
            nameof(MainViewModel.IsHome) when _vm.IsHome => PageHome,
            nameof(MainViewModel.IsLocal) when _vm.IsLocal => PageLocal,
            nameof(MainViewModel.IsMePage) when _vm.IsMePage => PageMe,
            nameof(MainViewModel.IsQueuePage) when _vm.IsQueuePage => PageQueue,
            nameof(MainViewModel.IsStoragePage) when _vm.IsStoragePage => PageStorage,
            nameof(MainViewModel.IsLanPage) when _vm.IsLanPage => PageLan,
            nameof(MainViewModel.IsPreviewPage) when _vm.IsPreviewPage => PagePreview,
            _ => null,
        };
        if (page is null) return;

        
        Dispatcher.UIThread.Post(() => AnimatePage(page), DispatcherPriority.Loaded);
    }

    private static void AnimatePage(Control page)
    {
        
        page.Transitions = null;
        page.Opacity = 0;
        page.RenderTransform = TransformOperations.Parse("translateY(10px)");
        page.Transitions = new Transitions
        {
            new DoubleTransition
            {
                Property = OpacityProperty,
                Duration = TimeSpan.FromMilliseconds(220),
            },
            new TransformOperationsTransition
            {
                Property = RenderTransformProperty,
                Duration = TimeSpan.FromMilliseconds(260),
            },
        };

        Dispatcher.UIThread.Post(() =>
        {
            page.Opacity = 1;
            page.RenderTransform = TransformOperations.Parse("translateY(0px)");
        }, DispatcherPriority.Render);
    }

    
    private void OnTitleBarPointerPressed(object? sender, PointerPressedEventArgs e)
    {
        var props = e.GetCurrentPoint(this).Properties;
        if (props.IsRightButtonPressed)
        {
            ShowSystemMenu();
            e.Handled = true;
            return;
        }
        if (!props.IsLeftButtonPressed) return;
        if (e.ClickCount == 2)
        {
            ToggleMaximize();
            return;
        }
        if (WindowState == WindowState.Normal) BeginMoveDrag(e);
    }

    private void OnSystemMenuClick(object? sender, RoutedEventArgs e) => ShowSystemMenu();

    
    
    
    
    private void ShowSystemMenu()
    {
        if (!OperatingSystem.IsWindows()) return;
        var hwnd = TryGetPlatformHandle()?.Handle ?? IntPtr.Zero;
        if (hwnd == IntPtr.Zero) return;

        var menu = CreatePopupMenu();
        if (menu == IntPtr.Zero) return;
        try
        {
            var constrained = WindowState is WindowState.Maximized or WindowState.FullScreen;
            AppendMenuW(menu, MF_STRING | (constrained ? MF_ENABLED : MF_GRAYED),
                (UIntPtr)SC_RESTORE, "还原(&R)");
            AppendMenuW(menu, MF_STRING | (constrained ? MF_GRAYED : MF_ENABLED),
                (UIntPtr)SC_MOVE, "移动(&M)");
            AppendMenuW(menu, MF_STRING | (constrained ? MF_GRAYED : MF_ENABLED),
                (UIntPtr)SC_SIZE, "大小(&S)");
            AppendMenuW(menu, MF_STRING | MF_ENABLED, (UIntPtr)SC_MINIMIZE, "最小化(&N)");
            AppendMenuW(menu, MF_STRING | (constrained ? MF_GRAYED : MF_ENABLED),
                (UIntPtr)SC_MAXIMIZE, "最大化(&X)");
            AppendMenuW(menu, MF_SEPARATOR, UIntPtr.Zero, string.Empty);
            AppendMenuW(menu, MF_STRING | MF_ENABLED, (UIntPtr)SC_CLOSE, "关闭(&C)");

            GetCursorPos(out var pt);
            SetForegroundWindow(hwnd);
            var cmd = (uint)TrackPopupMenu(menu,
                TPM_LEFTALIGN | TPM_TOPALIGN | TPM_RETURNCMD, pt.X, pt.Y, 0, hwnd, IntPtr.Zero);
            PostMessage(hwnd, WM_NULL, IntPtr.Zero, IntPtr.Zero);
            if (cmd == 0) return;

            switch (cmd)
            {
                case SC_RESTORE:
                    WindowState = WindowState.Normal;
                    break;
                case SC_MINIMIZE:
                    WindowState = WindowState.Minimized;
                    break;
                case SC_MAXIMIZE:
                    WindowState = WindowState.Maximized;
                    break;
                case SC_CLOSE:
                    Close();
                    break;
                default:
                    PostMessage(hwnd, WM_SYSCOMMAND, (IntPtr)cmd, IntPtr.Zero);
                    break;
            }
        }
        finally
        {
            DestroyMenu(menu);
        }
    }

    private void OnMinimizeClick(object? sender, RoutedEventArgs e)
        => WindowState = WindowState.Minimized;

    private void OnMaximizeClick(object? sender, RoutedEventArgs e)
        => ToggleMaximize();

    private void OnCloseClick(object? sender, RoutedEventArgs e) => Close();

    private void ToggleMaximize()
        => WindowState = WindowState == WindowState.Maximized ? WindowState.Normal : WindowState.Maximized;

    
    private void UpdateWindowChrome()
    {
        var maximized = WindowState == WindowState.Maximized;
        MaximizeGlyph.IsVisible = !maximized;
        RestoreGlyph.IsVisible = maximized;
    }

    
    
    
    
    private void FitToScreen()
    {
        var screen = Screens.Primary;
        if (screen is null) return;
        var scale = screen.Scaling <= 0 ? 1 : screen.Scaling;
        var workW = screen.WorkingArea.Width / scale;
        var workH = screen.WorkingArea.Height / scale;
        if (workW <= 0 || workH <= 0) return;

        Width = Math.Min(Width, Math.Max(900, workW - 40));
        Height = Math.Min(Height, Math.Max(600, workH - 40));
        MinWidth = Math.Min(MinWidth, Width);
        MinHeight = Math.Min(MinHeight, Height);

        
        var px = (int)Math.Round(Width * scale);
        var py = (int)Math.Round(Height * scale);
        Position = new PixelPoint(
            screen.WorkingArea.X + Math.Max(0, (screen.WorkingArea.Width - px) / 2),
            screen.WorkingArea.Y + Math.Max(0, (screen.WorkingArea.Height - py) / 2));
    }
}
