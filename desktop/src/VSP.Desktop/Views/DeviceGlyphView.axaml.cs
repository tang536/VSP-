using Avalonia;
using Avalonia.Controls;

namespace VSP.Desktop.Views;

public partial class DeviceGlyphView : UserControl
{
    public static readonly StyledProperty<bool> IsPhoneProperty =
        AvaloniaProperty.Register<DeviceGlyphView, bool>(nameof(IsPhone));

    public bool IsPhone
    {
        get => GetValue(IsPhoneProperty);
        set => SetValue(IsPhoneProperty, value);
    }

    public DeviceGlyphView()
    {
        InitializeComponent();
    }
}
