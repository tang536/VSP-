using Avalonia.Controls;
using Avalonia.Input;
using VSP.Desktop;

namespace VSP.Desktop.Views;

public partial class HomeView : UserControl
{
    public HomeView() => InitializeComponent();

    private void UrlBox_KeyDown(object? sender, KeyEventArgs e)
    {
        if (DataContext is not MainViewModel vm) return;
        if (e.Key == Key.Escape)
        {
            if (vm.HasUrl) vm.ClearUrlCommand.Execute(null);
            e.Handled = true;
            return;
        }
        if (e.Key != Key.Enter) return;
        vm.ParseCommand.Execute(null);
    }
}
