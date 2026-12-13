using Avalonia;
using Avalonia.Controls;
using Avalonia.Interactivity;
using Avalonia.Platform;
using Avalonia.Platform.Storage;

namespace VSP.Desktop.Views;

public partial class HistoryWindow : Window
{
    // XAML 运行时加载器要求公共无参构造；实际使用走带 MainViewModel 的构造函数。
    public HistoryWindow() => InitializeComponent();

    public HistoryWindow(MainViewModel owner)
    {
        InitializeComponent();
        DataContext = owner;
        try
        {
            using var stream = AssetLoader.Open(new Uri("avares://VSP.Desktop/Assets/app.png"));
            Icon = new WindowIcon(stream);
        }
        catch { }

        void OnPicked()
        {
            owner.HistoryItemPicked -= OnPicked;
            Close();
        }
        owner.HistoryItemPicked += OnPicked;
        Closing += (_, _) => owner.HistoryItemPicked -= OnPicked;
    }

    private void Close_Click(object? sender, RoutedEventArgs e) => Close();

    private async void Export_Click(object? sender, RoutedEventArgs e)
    {
        if (DataContext is not MainViewModel owner) return;
        try
        {
            var file = await StorageProvider.SaveFilePickerAsync(new FilePickerSaveOptions
            {
                Title = "导出历史记录",
                SuggestedFileName = $"VSP历史-{DateTime.Now:yyyyMMdd}.csv",
                DefaultExtension = "csv",
                FileTypeChoices =
                [
                    new FilePickerFileType("CSV 表格") { Patterns = ["*.csv"] },
                ],
            });
            if (file?.Path.LocalPath is { Length: > 0 } path)
                await owner.ExportHistoryAsync(path);
        }
        catch { }
    }
}
