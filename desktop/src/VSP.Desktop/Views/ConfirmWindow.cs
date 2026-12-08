using Avalonia;
using Avalonia.Controls;
using Avalonia.Layout;
using Avalonia.Media;

namespace VSP.Desktop.Views;

/// <summary>确认弹窗：删除文件等不可撤销操作先让用户看一眼具体内容。</summary>
public sealed class ConfirmWindow : Window
{
    public ConfirmWindow(string title, string message, string okLabel, bool danger = false)
    {
        Title = title;
        Width = 480;
        SizeToContent = SizeToContent.Height;
        MaxHeight = 560;
        CanResize = false;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Background = Application.Current?.FindResource("AppBackground") as IBrush;

        var root = new Grid
        {
            RowDefinitions = new RowDefinitions("Auto,*,Auto"),
            Margin = new Thickness(24, 20, 24, 18),
        };
        root.Children.Add(new TextBlock
        {
            Text = title,
            FontSize = 17,
            FontWeight = FontWeight.SemiBold,
            Margin = new Thickness(0, 0, 0, 10),
        });

        var text = new SelectableTextBlock
        {
            Text = message,
            TextWrapping = TextWrapping.Wrap,
            FontSize = 12.5,
            LineHeight = 20,
            Opacity = 0.8,
        };
        var scroll = new ScrollViewer
        {
            Content = text,
            MaxHeight = 360,
            VerticalScrollBarVisibility = Avalonia.Controls.Primitives.ScrollBarVisibility.Auto,
        };
        Grid.SetRow(scroll, 1);
        root.Children.Add(scroll);

        var buttons = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            HorizontalAlignment = HorizontalAlignment.Right,
            Spacing = 8,
            Margin = new Thickness(0, 16, 0, 0),
        };
        var cancel = new Button { Content = "取消", MinWidth = 88 };
        cancel.Classes.Add("ghost");
        cancel.Click += (_, _) => Close(false);
        var ok = new Button
        {
            Content = okLabel,
            MinWidth = 96,
            Background = danger ? new SolidColorBrush(Color.Parse("#C62828")) : null,
            Foreground = danger ? Brushes.White : null,
        };
        if (!danger) ok.Classes.Add("primary");
        ok.Click += (_, _) => Close(true);
        buttons.Children.Add(cancel);
        buttons.Children.Add(ok);
        Grid.SetRow(buttons, 2);
        root.Children.Add(buttons);

        Content = root;
    }
}
