using Avalonia;
using Avalonia.Controls;
using Avalonia.Layout;
using Avalonia.Media;

namespace VSP.Desktop.Views;

/// <summary>轻量文本输入弹窗：批量重命名前缀等场景复用。</summary>
public sealed class PromptWindow : Window
{
    private readonly TextBox _input;

    public PromptWindow(string title, string message, string placeholder, string okLabel = "确定")
    {
        Title = title;
        Width = 460;
        SizeToContent = SizeToContent.Height;
        CanResize = false;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Background = Application.Current?.FindResource("AppBackground") as IBrush;

        var root = new StackPanel
        {
            Margin = new Thickness(24, 20, 24, 18),
            Spacing = 10,
        };
        root.Children.Add(new TextBlock
        {
            Text = title,
            FontSize = 17,
            FontWeight = FontWeight.SemiBold,
        });
        root.Children.Add(new TextBlock
        {
            Text = message,
            TextWrapping = TextWrapping.Wrap,
            FontSize = 12.5,
            Opacity = 0.75,
            LineHeight = 20,
        });

        _input = new TextBox
        {
            PlaceholderText = placeholder,
            Height = 36,
            Margin = new Thickness(0, 4, 0, 6),
        };
        root.Children.Add(_input);

        var buttons = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            HorizontalAlignment = HorizontalAlignment.Right,
            Spacing = 8,
        };
        var cancel = new Button { Content = "取消", MinWidth = 88 };
        cancel.Classes.Add("ghost");
        cancel.Click += (_, _) => Close(null);
        var ok = new Button { Content = okLabel, MinWidth = 96 };
        ok.Classes.Add("primary");
        ok.Click += (_, _) =>
        {
            var value = _input.Text?.Trim() ?? "";
            if (value.Length == 0) return;
            Close(value);
        };
        buttons.Children.Add(cancel);
        buttons.Children.Add(ok);
        root.Children.Add(buttons);

        Content = root;
        Opened += (_, _) => _input.Focus();
    }
}
