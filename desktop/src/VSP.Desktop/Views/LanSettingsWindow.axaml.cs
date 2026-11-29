using Avalonia.Controls;

namespace VSP.Desktop.Views;

public partial class LanSettingsWindow : Window
{
    public LanSettingsWindow()
    {
        InitializeComponent();
    }

    public LanSettingsWindow(MainViewModel viewModel) : this()
    {
        DataContext = viewModel;
    }
}
