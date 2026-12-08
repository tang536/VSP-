using Avalonia.Controls;
using Avalonia.Platform.Storage;

namespace VSP.Desktop.Views;

public partial class DownloadSettingsWindow : Window
{
    public string ResultTemplate { get; private set; }
    public int ResultTtl { get; private set; }
    public string ResultProxy { get; private set; }
    public string ResultCookieFile { get; private set; }

    public DownloadSettingsWindow() : this("{title} [{quality}]", 600, "", "") { }

    public DownloadSettingsWindow(string template, int ttl, string proxy, string cookieFile)
    {
        InitializeComponent();
        ResultTemplate = template;
        ResultTtl = ttl;
        ResultProxy = proxy;
        ResultCookieFile = cookieFile;
        TemplateBox.Text = template;
        TtlBox.Value = ttl;
        ProxyBox.Text = proxy;
        CookieBox.Text = cookieFile;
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
        Close(true);
    }

    private void Cancel_Click(object? sender, Avalonia.Interactivity.RoutedEventArgs e) => Close(false);
}
