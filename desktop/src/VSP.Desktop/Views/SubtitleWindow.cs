using Avalonia;
using Avalonia.Controls;
using Avalonia.Layout;
using Avalonia.Media;
using VSP.Core;

namespace VSP.Desktop.Views;

public sealed record SubtitlePick(List<string> Langs, bool AutoSubtitles);

/// <summary>在线字幕语言选择：可勾选多种语言，并可设置下载视频时自动保存首选字幕。</summary>
public sealed class SubtitleWindow : Window
{
    private readonly List<(string Code, CheckBox Box)> _rows = new();
    private readonly TextBlock _countText = new();
    private readonly Button _okButton = new();
    private readonly CheckBox _autoBox = new();

    public SubtitleWindow(IReadOnlyList<SubtitleOption> items, bool autoSubtitles)
    {
        Title = "下载在线字幕";
        Width = 520;
        Height = 560;
        MinWidth = 420;
        MinHeight = 380;
        CanResize = true;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Background = Application.Current?.FindResource("AppBackground") as IBrush;

        var root = new Grid
        {
            RowDefinitions = new RowDefinitions("Auto,*,Auto,Auto"),
            Margin = new Thickness(24, 20, 24, 18),
        };

        var header = new Grid { ColumnDefinitions = new ColumnDefinitions("*,Auto") };
        header.Children.Add(new TextBlock
        {
            Text = $"选择字幕语言（共 {items.Count} 种）",
            FontSize = 17,
            FontWeight = FontWeight.SemiBold,
            VerticalAlignment = VerticalAlignment.Center,
        });
        var selectButtons = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            Spacing = 6,
        };
        var selectAll = new Button { Content = "全选" };
        selectAll.Classes.Add("ghost");
        selectAll.Classes.Add("small");
        selectAll.Click += (_, _) => SetAll(true);
        var selectNone = new Button { Content = "全不选" };
        selectNone.Classes.Add("ghost");
        selectNone.Classes.Add("small");
        selectNone.Click += (_, _) => SetAll(false);
        selectButtons.Children.Add(selectAll);
        selectButtons.Children.Add(selectNone);
        Grid.SetColumn(selectButtons, 1);
        header.Children.Add(selectButtons);
        root.Children.Add(header);

        var listPanel = new StackPanel { Spacing = 2 };
        var preferred = PreferredIndex(items);
        for (var i = 0; i < items.Count; i++)
        {
            var item = items[i];
            var box = new CheckBox
            {
                IsChecked = i == preferred,
                Margin = new Thickness(0, 2),
                Content = new TextBlock
                {
                    Text = item.DisplayName,
                    TextTrimming = TextTrimming.CharacterEllipsis,
                    MaxWidth = 430,
                },
            };
            box.Click += (_, _) => UpdateCount();
            _rows.Add((item.Code ?? "", box));
            listPanel.Children.Add(box);
        }
        var scroll = new ScrollViewer
        {
            Content = listPanel,
            Margin = new Thickness(0, 12, 0, 0),
            VerticalScrollBarVisibility = Avalonia.Controls.Primitives.ScrollBarVisibility.Auto,
        };
        Grid.SetRow(scroll, 1);
        root.Children.Add(scroll);

        _autoBox.Content = "下载视频时自动保存首选字幕（与视频同名，播放时自动加载）";
        _autoBox.IsChecked = autoSubtitles;
        _autoBox.Margin = new Thickness(0, 12, 0, 0);
        Grid.SetRow(_autoBox, 2);
        root.Children.Add(_autoBox);

        var footer = new Grid
        {
            ColumnDefinitions = new ColumnDefinitions("*,Auto"),
            Margin = new Thickness(0, 14, 0, 0),
        };
        _countText.VerticalAlignment = VerticalAlignment.Center;
        _countText.Opacity = 0.7;
        _countText.FontSize = 12.5;
        footer.Children.Add(_countText);

        var buttons = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            Spacing = 8,
            HorizontalAlignment = HorizontalAlignment.Right,
        };
        var cancel = new Button { Content = "取消", MinWidth = 88 };
        cancel.Classes.Add("ghost");
        cancel.Click += (_, _) => Close(null);
        _okButton.Content = "下载所选";
        _okButton.MinWidth = 110;
        _okButton.Classes.Add("primary");
        _okButton.Click += (_, _) =>
        {
            var picked = _rows
                .Where(r => r.Box.IsChecked == true)
                .Select(r => r.Code)
                .ToList();
            if (picked.Count > 0) Close(new SubtitlePick(picked, _autoBox.IsChecked == true));
        };
        buttons.Children.Add(cancel);
        buttons.Children.Add(_okButton);
        Grid.SetColumn(buttons, 1);
        footer.Children.Add(buttons);
        Grid.SetRow(footer, 3);
        root.Children.Add(footer);

        Content = root;
        UpdateCount();
    }

    private static int PreferredIndex(IReadOnlyList<SubtitleOption> items)
    {
        if (items.Count == 0) return -1;
        var prefs = new[] { "zh-hans", "zh-cn", "zh", "ai-zh", "zh-hant", "en", "en-us", "en-gb" };
        foreach (var pref in prefs)
        {
            for (var i = 0; i < items.Count; i++)
            {
                var code = (items[i].Code ?? "").Trim().ToLowerInvariant();
                if (code == pref || (pref.Length <= 5 && code.StartsWith(pref, StringComparison.Ordinal)))
                    return i;
            }
        }
        return 0;
    }

    private void SetAll(bool value)
    {
        foreach (var row in _rows) row.Box.IsChecked = value;
        UpdateCount();
    }

    private void UpdateCount()
    {
        var selected = _rows.Count(r => r.Box.IsChecked == true);
        _countText.Text = $"已选择 {selected} / {_rows.Count} 种";
        _okButton.Content = $"下载所选 ({selected})";
        _okButton.IsEnabled = selected > 0;
    }
}
