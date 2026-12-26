using Avalonia.Threading;
using VSP.Core;

namespace VSP.Desktop;


public sealed class AppServices : IDisposable
{
    public SettingsService Settings { get; }
    public PythonEngine Engine { get; }
    public DownloadManager Downloads { get; }
    public AutomationService Automation { get; }
    public PreviewProxy Preview { get; }
    public UpdateService Updates { get; }
    public LocalLibrary Local { get; }
    public StorageService Storage { get; }
    public TrashService Trash { get; }
    public MetadataService Metadata { get; }
    public PlaybackStore Playback { get; }

    public AppServices()
    {
        Settings = new SettingsService();
        Directory.CreateDirectory(Settings.DownloadDir);
        Engine = new PythonEngine(AppContext.BaseDirectory)
        {
            StateDirectory = Path.Combine(Settings.DataDir, "engine"),
        };
        Metadata = new MetadataService(Settings);
        Downloads = new DownloadManager(Engine, Settings, Metadata.PostProcessAsync);
        
        Automation = new AutomationService(Engine, Downloads, Settings, request =>
            Dispatcher.UIThread.CheckAccess()
                ? Downloads.Start(request)
                : Dispatcher.UIThread.Invoke(() => Downloads.Start(request)));
        Preview = new PreviewProxy();
        Updates = new UpdateService();
        Local = new LocalLibrary();
        Storage = new StorageService();
        Trash = new TrashService(Settings.DataDir);
        Playback = new PlaybackStore();
        Settings.Playback = Playback;
        Settings.AutomationDefsExport = Engine.SyncDefsExport;
        Settings.AutomationDefsMerge = Engine.SyncDefsMerge;
        Settings.AutomationDefsApply = Engine.SyncDefsApply;
    }

    public void Dispose()
    {
        try { Automation.Dispose(); } catch { }
        Preview.Dispose();
    }
}
