using Avalonia;
using Avalonia.Controls;
using Avalonia.Layout;
using Avalonia.Media;

namespace VSP.Desktop.Views;

/// <summary>合集 / 频道条目选择：默认全选，可取消不要的条目后加入下载队列。</summary>
public sealed class PlaylistWindow : Window
{
    private readonly List<(string Url, string Title, CheckBox Box)> _rows = new();
    private readonly TextBlock _countText = new();
    private readonly Button _okButton = new();
    private readonly bool _playMode;

    public PlaylistWindow(IReadOnlyList<(string Url, string Title)> items, bool playMode = false)
    {
        _playMode = playMode;
        Title = playMode ? "选择要播放的合集条目" : "选择合集条目";
        Width = 580;
        Height = 640;
        MinWidth = 460;
        MinHeight = 420;
        CanResize = true;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Background = Application.Current?.FindResource("AppBackground") as IBrush;

        var root = new Grid
        {
            RowDefinitions = new RowDefinitions("Auto,*,Auto"),
            Margin = new Thickness(24, 20, 24, 18),
        };

        var header = new Grid { ColumnDefinitions = new ColumnDefinitions("*,Auto") };
        header.Children.Add(new TextBlock
        {
            Text = playMode
                ? $"选择要播放的合集条目（共 {items.Count} 个）"
                : $"选择合集条目（共 {items.Count} 个）",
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
        var index = 1;
        foreach (var (url, title) in items)
        {
            var text = string.IsNullOrWhiteSpace(title) ? url : title;
            var box = new CheckBox
            {
                IsChecked = true,
                Margin = new Thickness(0, 2),
                Content = new TextBlock
                {
                    Text = $"{index++}. {text}",
                    TextTrimming = TextTrimming.CharacterEllipsis,
                    MaxWidth = 490,
                },
            };
            box.Click += (_, _) => UpdateCount();
            _rows.Add((url, title ?? "", box));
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
        _okButton.Content = _playMode ? "播放所选" : "加入所选";
        _okButton.MinWidth = 110;
        _okButton.Classes.Add("primary");
        _okButton.Click += (_, _) =>
        {
            var picked = _rows
                .Where(r => r.Box.IsChecked == true)
                .Select(r => (r.Url, r.Title))
                .ToList();
            if (picked.Count > 0) Close(picked);
        };
        buttons.Children.Add(cancel);
        buttons.Children.Add(_okButton);
        Grid.SetColumn(buttons, 1);
        footer.Children.Add(buttons);
        Grid.SetRow(footer, 2);
        root.Children.Add(footer);

        Content = root;
        UpdateCount();
    }

    private void SetAll(bool value)
    {
        foreach (var row in _rows) row.Box.IsChecked = value;
        UpdateCount();
    }

    private void UpdateCount()
    {
        var selected = _rows.Count(r => r.Box.IsChecked == true);
        _countText.Text = $"已选择 {selected} / {_rows.Count} 个";
        _okButton.Content = $"{(_playMode ? "播放所选" : "加入所选")} ({selected})";
        _okButton.IsEnabled = selected > 0;
    }
}
