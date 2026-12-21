using Avalonia;
using Avalonia.Controls;
using Avalonia.Layout;
using Avalonia.Media;
using VSP.Core;

namespace VSP.Desktop.Views;

/// <summary>回收站窗口：列出已删除文件，可恢复到原路径、永久删除或清空。</summary>
public sealed class TrashWindow : Window
{
    private readonly TrashService _trash;
    private readonly StackPanel _list = new() { Spacing = 8 };
    private readonly TextBlock _summary = new() { Opacity = 0.72, FontSize = 12 };

    public TrashWindow(TrashService trash)
    {
        _trash = trash;
        Title = "回收站";
        Width = 640;
        Height = 520;
        MinWidth = 460;
        MinHeight = 320;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Background = Application.Current?.FindResource("AppBackground") as IBrush;

        var root = new Grid
        {
            RowDefinitions = new RowDefinitions("Auto,Auto,*,Auto"),
            Margin = new Thickness(20, 18, 20, 16),
        };

        var header = new TextBlock
        {
            Text = "回收站",
            FontSize = 18,
            FontWeight = FontWeight.SemiBold,
        };
        root.Children.Add(header);

        _summary.Margin = new Thickness(0, 6, 0, 8);
        Grid.SetRow(_summary, 1);
        root.Children.Add(_summary);

        var scroll = new ScrollViewer
        {
            Content = _list,
            VerticalScrollBarVisibility = Avalonia.Controls.Primitives.ScrollBarVisibility.Auto,
        };
        Grid.SetRow(scroll, 2);
        root.Children.Add(scroll);

        var footer = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            HorizontalAlignment = HorizontalAlignment.Right,
            Spacing = 8,
            Margin = new Thickness(0, 12, 0, 0),
        };
        var empty = new Button { Content = "清空回收站" };
        empty.Classes.Add("ghost");
        empty.Click += async (_, _) =>
        {
            if (_trash.List().Count == 0) return;
            var owner = this;
            var confirm = new ConfirmWindow("清空回收站", "将永久删除回收站中的全部文件，无法恢复。", "清空", danger: true);
            if (await confirm.ShowDialog<bool>(owner) != true) return;
            var (count, freed) = _trash.Empty();
            _summary.Text = $"已清空 {count} 项，释放 {MediaUtil.FormatSize(freed)}";
            Refresh();
        };
        footer.Children.Add(empty);
        Grid.SetRow(footer, 3);
        root.Children.Add(footer);

        Content = root;
        Refresh();
    }

    private void Refresh()
    {
        var items = _trash.List();
        var total = items.Sum(i => i.Size);
        _summary.Text = items.Count == 0
            ? "回收站为空。删除的下载文件会先移到这里，可随时恢复。"
            : $"共 {items.Count} 项 · {MediaUtil.FormatSize(total)}，删除的文件可恢复到原位置。";
        _list.Children.Clear();
        foreach (var item in items)
        {
            var row = new Border
            {
                BorderBrush = Application.Current?.FindResource("Line") as IBrush ?? Brushes.Gray,
                BorderThickness = new Thickness(1),
                CornerRadius = new CornerRadius(6),
                Padding = new Thickness(12, 8),
            };
            var grid = new Grid
            {
                ColumnDefinitions = new ColumnDefinitions("*,Auto"),
                ColumnSpacing = 8,
            };
            var info = new StackPanel { Spacing = 2 };
            info.Children.Add(new TextBlock
            {
                Text = string.IsNullOrWhiteSpace(item.Title) ? item.FileName : item.Title,
                FontSize = 13,
                TextTrimming = TextTrimming.CharacterEllipsis,
            });
            info.Children.Add(new TextBlock
            {
                Text = $"{item.FileName} · {MediaUtil.FormatSize(item.Size)} · {item.OriginalPath}",
                FontSize = 11,
                Opacity = 0.68,
                TextTrimming = TextTrimming.CharacterEllipsis,
                MaxWidth = 450,
            });
            grid.Children.Add(info);

            var actions = new StackPanel
            {
                Orientation = Orientation.Horizontal,
                Spacing = 6,
                VerticalAlignment = VerticalAlignment.Center,
            };
            var restore = new Button { Content = "恢复" };
            restore.Classes.Add("ghost");
            restore.Click += (_, _) =>
            {
                var (ok, path, error) = _trash.Restore(item.Id);
                _summary.Text = ok ? "已恢复：" + path : "恢复失败：" + error;
                RefreshKeepMessage(ok ? "已恢复：" + path : "恢复失败：" + error);
            };
            actions.Children.Add(restore);

            var remove = new Button { Content = "永久删除" };
            remove.Classes.Add("ghost");
            remove.Foreground = Application.Current?.FindResource("Danger") as IBrush ?? Brushes.IndianRed;
            remove.Click += (_, _) =>
            {
                var (ok, size, error) = _trash.DeletePermanent(item.Id);
                RefreshKeepMessage(ok ? $"已永久删除，释放 {MediaUtil.FormatSize(size)}" : "删除失败：" + error);
            };
            actions.Children.Add(remove);

            Grid.SetColumn(actions, 1);
            grid.Children.Add(actions);
            row.Child = grid;
            _list.Children.Add(row);
        }
    }

    private void RefreshKeepMessage(string message)
    {
        Refresh();
        _summary.Text = message;
    }
}
