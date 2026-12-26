using System.Runtime.Versioning;
using System.Threading;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Controls.ApplicationLifetimes;
using Avalonia.Threading;

namespace VSP.Desktop;

internal static class Program
{
    
    
    private const string MutexName = @"Local\VSP.Desktop.SingleInstance";
    private const string ShowEventName = @"Local\VSP.Desktop.ShowWindow";
    
    private static readonly string HandoffPath = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "VSP解析", "incoming.txt");

    private static Mutex? _instanceMutex;
    private static EventWaitHandle? _showEvent;

    [STAThread]
    private static void Main(string[] args)
    {
        _instanceMutex = new Mutex(initiallyOwned: true, MutexName, out var createdNew);
        if (!createdNew)
        {
            WriteHandoff(args);
            if (OperatingSystem.IsWindows()) SignalExistingInstance();
            return;
        }

        _showEvent = new EventWaitHandle(false, EventResetMode.AutoReset, ShowEventName);
        var listener = new Thread(ListenForActivation)
        {
            IsBackground = true,
            Name = "vsp-single-instance",
        };
        listener.Start();

        BuildAvaloniaApp().StartWithClassicDesktopLifetime(args);
        GC.KeepAlive(_instanceMutex);
    }

    private static void WriteHandoff(string[] args)
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(HandoffPath)!);
            
            File.WriteAllLines(HandoffPath, args.Where(a => !a.StartsWith("--")).ToArray());
        }
        catch {                            }
    }

    
    public static string[] ConsumeHandoff()
    {
        try
        {
            if (!File.Exists(HandoffPath)) return [];
            var lines = File.ReadAllLines(HandoffPath);
            File.Delete(HandoffPath);
            return lines;
        }
        catch { return []; }
    }

    
    [SupportedOSPlatform("windows")]
    private static void SignalExistingInstance()
    {
        
        for (var i = 0; i < 20; i++)
        {
            try
            {
                if (EventWaitHandle.TryOpenExisting(ShowEventName, out var handle))
                {
                    handle.Set();
                    handle.Dispose();
                    return;
                }
            }
            catch
            {
                
            }
            Thread.Sleep(100);
        }
    }

    private static void ListenForActivation()
    {
        while (true)
        {
            try
            {
                _showEvent!.WaitOne();
            }
            catch
            {
                return;
            }
            Dispatcher.UIThread.Post(ActivateMainWindow);
        }
    }

    private static void ActivateMainWindow()
    {
        if (Application.Current?.ApplicationLifetime is not IClassicDesktopStyleApplicationLifetime desktop)
            return;

        var window = desktop.MainWindow;
        if (window is null) return;

        if (App.IsTrayHidden)
        {
            
            App.RestoreFromTray(window);
        }
        else if (!window.IsVisible)
        {
            
            window.Opened += OnMainWindowOpened;
            return;
        }

        BringToFront(window);

        var incoming = ConsumeHandoff();
        if (incoming.Length > 0 && window.DataContext is MainViewModel vm)
            vm.HandleCommandLine(incoming);
    }

    private static void OnMainWindowOpened(object? sender, EventArgs e)
    {
        if (sender is not Window window) return;
        window.Opened -= OnMainWindowOpened;
        BringToFront(window);

        var incoming = ConsumeHandoff();
        if (incoming.Length > 0 && window.DataContext is MainViewModel vm)
            vm.HandleCommandLine(incoming);
    }

    private static void BringToFront(Window window)
    {
        if (window.WindowState == WindowState.Minimized)
            window.WindowState = WindowState.Normal;

        window.Show();
        window.Activate();
        
        window.Topmost = true;
        window.Topmost = false;
        window.Focus();
    }

    public static AppBuilder BuildAvaloniaApp() => AppBuilder.Configure<App>()
        .UsePlatformDetect()
        .WithInterFont()
        .LogToTrace();
}
