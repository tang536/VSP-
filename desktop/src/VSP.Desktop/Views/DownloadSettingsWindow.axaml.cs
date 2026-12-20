using Avalonia.Controls;
using Avalonia.Platform.Storage;

namespace VSP.Desktop.Views;

public partial class DownloadSettingsWindow : Window
{
    public string ResultTemplate { get; private set; }
    public int ResultTtl { get; private set; }
    public string ResultProxy { get; private set; }
    public string ResultCookieFile { get; private set; }
    public int ResultSubtitleDelayMs { get; private set; }
    public int ResultSubtitleFontScalePct { get; private set; }
    public bool ResultSubtitleStroke { get; private set; }
    public bool ResultSubtitleBg { get; private set; }
    public int ResultSubtitleBottomPct { get; private set; }
    public int ResultQueueMode { get; private set; }

    public DownloadSettingsWindow() : this("{title} [{quality}]", 600, "", "") { }

    public DownloadSettingsWindow(string template, int ttl, string proxy, string cookieFile,
        int subtitleDelayMs = 0, int subtitleFontScalePct = 100, bool subtitleStroke = true,
        bool subtitleBg = true, int subtitleBottomPct = 46, int queueMode = 0)
    {
        InitializeComponent();
        ResultTemplate = template;
        ResultTtl = ttl;
        ResultProxy = proxy;
        ResultCookieFile = cookieFile;
        ResultSubtitleDelayMs = subtitleDelayMs;
        ResultSubtitleFontScalePct = subtitleFontScalePct;
        ResultSubtitleStroke = subtitleStroke;
        ResultSubtitleBg = subtitleBg;
        ResultSubtitleBottomPct = subtitleBottomPct;
        ResultQueueMode = Math.Clamp(queueMode, 0, 2);
        TemplateBox.Text = template;
        TtlBox.Value = ttl;
        ProxyBox.Text = proxy;
        CookieBox.Text = cookieFile;
        SubtitleDelayBox.Value = Math.Clamp(subtitleDelayMs, -30000, 30000);
        SubtitleScaleBox.Value = Math.Clamp(subtitleFontScalePct, 70, 180);
        SubtitleBottomBox.Value = Math.Clamp(subtitleBottomPct, 0, 100);
        SubtitleStrokeBox.IsChecked = subtitleStroke;
        SubtitleBgBox.IsChecked = subtitleBg;
        QueueModeBox.SelectedIndex = ResultQueueMode;
    }

    private async void BrowseCookie_Click(object? sender, Avalonia.Interactivity.RoutedEventArgs e)
    {
        try
        {
            var files = await StorageProvider.OpenFilePickerAsync(new FilePickerOpenOptions
            {
                Title = "选择 cookies.txt",
                AllowMultiple = false,
                FileTypeFilter = [new FilePickerFileType("Cookie 文件") { Patterns = ["*.txt"] }],
            });
            var path = files.FirstOrDefault()?.TryGetLocalPath();
            if (!string.IsNullOrEmpty(path)) CookieBox.Text = path;
        }
        catch { }
    }

    private void Save_Click(object? sender, Avalonia.Interactivity.RoutedEventArgs e)
    {
        var t = TemplateBox.Text?.Trim();
        ResultTemplate = string.IsNullOrEmpty(t) ? "{title} [{quality}]" : t;
        ResultTtl = (int)Math.Clamp(TtlBox.Value ?? 600, 0, 864000);
        ResultProxy = ProxyBox.Text?.Trim() ?? "";
        ResultCookieFile = CookieBox.Text?.Trim() ?? "";
        ResultSubtitleDelayMs = (int)Math.Clamp(SubtitleDelayBox.Value ?? 0, -30000, 30000);
        ResultSubtitleFontScalePct = (int)Math.Clamp(SubtitleScaleBox.Value ?? 100, 70, 180);
        ResultSubtitleBottomPct = (int)Math.Clamp(SubtitleBottomBox.Value ?? 46, 0, 100);
        ResultSubtitleStroke = SubtitleStrokeBox.IsChecked != false;
        ResultSubtitleBg = SubtitleBgBox.IsChecked != false;
        ResultQueueMode = Math.Clamp(QueueModeBox.SelectedIndex, 0, 2);
        Close(true);
    }

    private void Cancel_Click(object? sender, Avalonia.Interactivity.RoutedEventArgs e) => Close(false);
}
