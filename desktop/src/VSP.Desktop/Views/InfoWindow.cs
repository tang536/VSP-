using System;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Layout;
using Avalonia.Media;

namespace VSP.Desktop.Views;





public sealed class InfoWindow : Window
{
    public InfoWindow(string title, string body, string? actionLabel = null, Action? action = null)
    {
        Title = title;
        Width = 560;
        Height = 460;
        MinWidth = 420;
        MinHeight = 320;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        CanResize = true;

        var root = new Grid
        {
            RowDefinitions = new RowDefinitions("Auto,*,Auto"),
            Margin = new Thickness(20, 18, 20, 16),
        };

        var header = new TextBlock
        {
            Text = title,
            FontSize = 18,
            FontWeight = FontWeight.SemiBold,
            Margin = new Thickness(0, 0, 0, 12),
        };
        root.Children.Add(header);

        var text = new SelectableTextBlock
        {
            Text = body,
            TextWrapping = TextWrapping.Wrap,
            FontSize = 12.5,
            LineHeight = 21,
            Opacity = 0.82,
        };
        var scroll = new ScrollViewer
        {
            Content = text,
            VerticalScrollBarVisibility = Avalonia.Controls.Primitives.ScrollBarVisibility.Auto,
        };
        Grid.SetRow(scroll, 1);
        root.Children.Add(scroll);

        
        
        if (action is not null)
        {
            var buttons = new StackPanel
            {
                Orientation = Orientation.Horizontal,
                HorizontalAlignment = HorizontalAlignment.Right,
                Spacing = 8,
                Margin = new Thickness(0, 14, 0, 0),
            };

            var primary = new Button { Content = actionLabel ?? "确定", MinWidth = 108 };
            primary.Classes.Add("primary");
            primary.Click += (_, _) =>
            {
                Close();
                action();
            };
            buttons.Children.Add(primary);

            Grid.SetRow(buttons, 2);
            root.Children.Add(buttons);
        }
        else
        {
            root.Margin = new Thickness(20, 18, 20, 18);
        }

        Content = root;
    }
}
