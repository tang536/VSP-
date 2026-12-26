using System;
using System.Threading.Tasks;
using Avalonia.Controls;
using Avalonia.Media.Transformation;

namespace VSP.Desktop;






public partial class SplashWindow : Window
{
    public SplashWindow()
    {
        InitializeComponent();
    }

    
    public async Task PlayAsync()
    {
        try
        {
            SplashIcon.Opacity = 1;
            SplashIcon.RenderTransform = TransformOperations.Parse("scale(1)");
            await Task.Delay(160);
            SplashName.Opacity = 1;
            await Task.Delay(140);
            SplashTip.Opacity = 1;
            await Task.Delay(120);
            SplashBar.Opacity = 1;
            await Task.Delay(1300);
            Root.Opacity = 0;
            await Task.Delay(360);
        }
        catch
        {
            
        }
    }
}
