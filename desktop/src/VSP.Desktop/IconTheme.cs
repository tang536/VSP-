using System.Globalization;
using System.Reflection;
using System.Runtime.InteropServices;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Media;
using Avalonia.Media.Imaging;
using Avalonia.Platform;

namespace VSP.Desktop;





public static class IconTheme
{
    private static readonly int[] Sizes = [16, 24, 32, 48, 64, 128, 256];

    private static readonly Dictionary<string, (string Bg, string Fg)> Palettes = new()
    {
        ["amber"] = ("#FFC400", "#1D1B13"),
        ["pink"] = ("#FF6FA5", "#2B0A17"),
        ["graphite"] = ("#262523", "#FFC400"),
    };

    public static string IcoPath { get; private set; } = "";

    
    public static WindowIcon? CurrentIcon { get; private set; }

    public static string Normalize(string theme) =>
        theme is "pink" or "graphite" or "custom" ? theme : "amber";

    private static readonly SemaphoreSlim HeavyGate = new(1, 1);

    
    
    
    
    
    public static void Build(string theme, string? customSource)
    {
        var dir = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "VSP解析", "icons");
        Directory.CreateDirectory(dir);

        theme = Normalize(theme);
        var target = Path.Combine(dir, theme + ".ico");
        Bitmap? custom = null;
        if (theme == "custom")
        {
            try { if (!string.IsNullOrWhiteSpace(customSource) && File.Exists(customSource)) custom = new Bitmap(customSource); }
            catch { custom = null; }
            if (custom is null) theme = "amber";
        }

        var images = new List<(int Size, byte[] Png)>();
        Bitmap? biggest = null;
        foreach (var size in Sizes)
        {
            var bmp = custom is null ? DrawTheme(theme, size) : DrawCustom(custom, size);
            using var ms = new MemoryStream();
            bmp.Save(ms, PngBitmapEncoderOptions.Default);
            images.Add((size, ms.ToArray()));
            if (size == 256) biggest = bmp; else bmp.Dispose();
        }
        custom?.Dispose();

        CurrentIcon = biggest is null ? CurrentIcon : new WindowIcon(biggest);
        IcoPath = target;

        
        ApplyToWindows();
        App.RefreshTrayIcon(CurrentIcon);

        Task.Run(() =>
        {
            HeavyGate.Wait();
            try
            {
                File.WriteAllBytes(target, BuildIco(images));
                UpdateShortcuts(target);
                TryPatchExe(target);
            }
            catch (Exception ex)
            {
                System.Diagnostics.Debug.WriteLine("icon post-processing failed: " + ex.Message);
            }
            finally { HeavyGate.Release(); }
        });
    }

    public static void ApplyToWindows()
    {
        if (CurrentIcon is null) return;
        if (Application.Current?.ApplicationLifetime is not Avalonia.Controls.ApplicationLifetimes.IClassicDesktopStyleApplicationLifetime desktop)
            return;
        foreach (var w in desktop.Windows)
        {
            try { w.Icon = CurrentIcon; } catch { }
        }
    }

    

    private static RenderTargetBitmap DrawTheme(string theme, int size)
    {
        var (bgHex, fgHex) = Palettes[Normalize(theme)];
        var rtb = new RenderTargetBitmap(new PixelSize(size, size), new Vector(96, 96));
        using var ctx = rtb.CreateDrawingContext();
        var s = size / 128.0;

        var radius = 30 * s;
        ctx.DrawRectangle(new SolidColorBrush(Color.Parse(bgHex)), null,
            new RoundedRect(new Rect(0, 0, size, size), radius));

        
        var pts = new (double X, double Y)[]
        {
            (26, 26), (55, 26), (64, 72), (73, 26), (102, 26), (80, 104), (48, 104),
        };
        var geo = new StreamGeometry();
        using (var g = geo.Open())
        {
            g.BeginFigure(new Point(pts[0].X * s, pts[0].Y * s), true);
            for (var i = 1; i < pts.Length; i++) g.LineTo(new Point(pts[i].X * s, pts[i].Y * s));
            g.EndFigure(true);
        }
        ctx.DrawGeometry(new SolidColorBrush(Color.Parse(fgHex)), null, geo);
        return rtb;
    }

    private static RenderTargetBitmap DrawCustom(Bitmap source, int size)
    {
        var rtb = new RenderTargetBitmap(new PixelSize(size, size), new Vector(96, 96));
        using var ctx = rtb.CreateDrawingContext();
        var scale = Math.Min((double)size / source.PixelSize.Width, (double)size / source.PixelSize.Height);
        var w = source.PixelSize.Width * scale;
        var h = source.PixelSize.Height * scale;
        ctx.DrawImage(source, new Rect((size - w) / 2, (size - h) / 2, w, h));
        return rtb;
    }

    
    private static byte[] BuildIco(List<(int Size, byte[] Png)> images)
    {
        using var ms = new MemoryStream();
        using var bw = new BinaryWriter(ms);
        bw.Write((ushort)0);
        bw.Write((ushort)1);
        bw.Write((ushort)images.Count);
        var offset = 6 + 16 * images.Count;
        foreach (var (size, png) in images)
        {
            bw.Write((byte)(size >= 256 ? 0 : size));
            bw.Write((byte)(size >= 256 ? 0 : size));
            bw.Write((byte)0);
            bw.Write((byte)0);
            bw.Write((ushort)1);
            bw.Write((ushort)32);
            bw.Write(png.Length);
            bw.Write(offset);
            offset += png.Length;
        }
        foreach (var (_, png) in images) bw.Write(png);
        bw.Flush();
        return ms.ToArray();
    }

    

    private static void UpdateShortcuts(string icoPath)
    {
        try
        {
            var exe = Environment.ProcessPath;
            if (string.IsNullOrEmpty(exe)) return;

            var roots = new List<string>();
            void Add(string p) { if (Directory.Exists(p)) roots.Add(p); }
            Add(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory));
            Add(Environment.GetFolderPath(Environment.SpecialFolder.CommonDesktopDirectory));
            Add(Environment.GetFolderPath(Environment.SpecialFolder.Programs));
            Add(Environment.GetFolderPath(Environment.SpecialFolder.CommonPrograms));

            var shellType = Type.GetTypeFromProgID("WScript.Shell");
            if (shellType is null) return;
            var shell = Activator.CreateInstance(shellType);

            foreach (var root in roots)
            {
                foreach (var lnk in Directory.EnumerateFiles(root, "*.lnk", SearchOption.AllDirectories))
                {
                    try
                    {
                        var shortcut = shellType.InvokeMember("CreateShortcut", BindingFlags.InvokeMethod, null,
                            shell, [lnk]);
                        if (shortcut is null) continue;
                        var target = shortcut.GetType()
                            .InvokeMember("TargetPath", BindingFlags.GetProperty, null, shortcut, null) as string;
                        if (!string.Equals(target, exe, StringComparison.OrdinalIgnoreCase)) continue;
                        shortcut.GetType().InvokeMember("IconLocation", BindingFlags.SetProperty, null,
                            shortcut, [$"{icoPath},0"]);
                        shortcut.GetType().InvokeMember("Save", BindingFlags.InvokeMethod, null, shortcut, null);
                    }
                    catch {                 }
                }
            }
        }
        catch { }
    }

    

    public static string PendingExePath => Path.Combine(AppContext.BaseDirectory, "VSP.Desktop.reicon.exe");
    private static string BakedExePath => Path.Combine(AppContext.BaseDirectory, "VSP.Desktop.prev.exe");

    
    public static void CleanupAfterSwap()
    {
        try { if (File.Exists(BakedExePath)) File.Delete(BakedExePath); } catch { }
    }

    
    public static void SwapOnExit()
    {
        try
        {
            var exe = Environment.ProcessPath;
            if (string.IsNullOrEmpty(exe) || !File.Exists(PendingExePath)) return;
            if (File.Exists(BakedExePath)) File.Delete(BakedExePath);
            File.Move(exe, BakedExePath);
            try { File.Move(PendingExePath, exe); }
            catch
            {
                File.Move(BakedExePath, exe);
            }
        }
        catch { }
    }

    private static void TryPatchExe(string icoPath)
    {
        try
        {
            var exe = Environment.ProcessPath;
            if (string.IsNullOrEmpty(exe) || !File.Exists(exe)) return;
            var ico = File.ReadAllBytes(icoPath);
            var images = ParseIco(ico);
            if (images.Count == 0) return;

            var tmp = PendingExePath;
            File.Copy(exe, tmp, true);

            var ids = GetGroupIconIds(exe);
            if (ids.Count == 0) ids.Add(32512);
            
            
            var lang = GetGroupIconLanguage(exe, ids[0]);

            var handle = BeginUpdateResourceW(tmp, false);
            if (handle == IntPtr.Zero) { TryDelete(tmp); return; }
            var ok = true;
            ushort iconId = 1;
            foreach (var img in images)
            {
                if (!UpdateResourceW(handle, 3, (IntPtr)iconId, lang, img, img.Length)) { ok = false; break; }
                iconId++;
            }
            if (ok)
            {
                var group = BuildGroupIcon(images);
                foreach (var id in ids)
                {
                    if (!UpdateResourceW(handle, 14, (IntPtr)id, lang, group, group.Length)) ok = false;
                }
            }
            EndUpdateResourceW(handle, !ok);
            if (!ok) TryDelete(tmp);
        }
        catch { TryDelete(PendingExePath); }
    }

    private static void TryDelete(string path)
    {
        try { if (File.Exists(path)) File.Delete(path); } catch { }
    }

    private static List<byte[]> ParseIco(byte[] ico)
    {
        var list = new List<byte[]>();
        try
        {
            var count = BitConverter.ToUInt16(ico, 4);
            for (var i = 0; i < count; i++)
            {
                var entry = 6 + i * 16;
                var size = BitConverter.ToInt32(ico, entry + 8);
                var offset = BitConverter.ToInt32(ico, entry + 12);
                if (size <= 0 || offset <= 0 || offset + size > ico.Length) continue;
                var data = new byte[size];
                Array.Copy(ico, offset, data, 0, size);
                list.Add(data);
            }
        }
        catch { }
        return list;
    }

    private static byte[] BuildGroupIcon(List<byte[]> images)
    {
        using var ms = new MemoryStream();
        using var bw = new BinaryWriter(ms);
        bw.Write((ushort)0);
        bw.Write((ushort)1);
        bw.Write((ushort)images.Count);
        for (var i = 0; i < images.Count; i++)
        {
            var data = images[i];
            var dim = 0;
            try
            {
                
                if (data.Length > 24 && data[0] == 0x89 && data[1] == 0x50)
                {
                    dim = (data[16] << 24) | (data[17] << 16) | (data[18] << 8) | data[19];
                }
            }
            catch { }
            var b = dim >= 256 ? 0 : dim;
            bw.Write((byte)b);
            bw.Write((byte)b);
            bw.Write((byte)0);
            bw.Write((byte)0);
            bw.Write((ushort)1);
            bw.Write((ushort)32);
            bw.Write(data.Length);
            bw.Write((ushort)(i + 1));
        }
        bw.Flush();
        return ms.ToArray();
    }

    private static List<int> GetGroupIconIds(string exe)
    {        var ids = new List<int>();
        var module = LoadLibraryExW(exe, IntPtr.Zero, 0x00000002 | 0x00000020);
        if (module == IntPtr.Zero) return ids;
        try
        {
            EnumResourceNamesW(module, (IntPtr)14, (h, type, name, param) =>
            {
                var id = name.ToInt64();
                if (id is > 0 and < 0x10000) ids.Add((int)id);
                return true;
            }, IntPtr.Zero);
        }
        finally { FreeLibrary(module); }
        return ids;
    }

    private delegate bool EnumResNameProc(IntPtr hModule, IntPtr lpszType, IntPtr lpszName, IntPtr lParam);

    private delegate bool EnumResLangProc(IntPtr hModule, IntPtr lpszType, IntPtr lpszName, ushort lang, IntPtr lParam);

    
    private static ushort GetGroupIconLanguage(string exe, int id)
    {
        var module = LoadLibraryExW(exe, IntPtr.Zero, 0x00000002 | 0x00000020);
        if (module == IntPtr.Zero) return 0;
        ushort lang = 0;
        try
        {
            EnumResourceLanguagesW(module, (IntPtr)14, (IntPtr)id, (h, t, n, l, p) =>
            {
                lang = l;
                return false;
            }, IntPtr.Zero);
        }
        finally { FreeLibrary(module); }
        return lang;
    }

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr BeginUpdateResourceW(string fileName, bool deleteExistingResources);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool UpdateResourceW(IntPtr handle, IntPtr type, IntPtr name, ushort language,
        byte[] data, int size);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool EndUpdateResourceW(IntPtr handle, bool discard);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr LoadLibraryExW(string fileName, IntPtr file, uint flags);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool FreeLibrary(IntPtr module);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool EnumResourceNamesW(IntPtr module, IntPtr type, EnumResNameProc proc, IntPtr param);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool EnumResourceLanguagesW(IntPtr module, IntPtr type, IntPtr name, EnumResLangProc proc,
        IntPtr param);
}
