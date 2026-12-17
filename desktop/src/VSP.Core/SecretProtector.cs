using System.Runtime.InteropServices;
using System.Text;

namespace VSP.Core;

/// <summary>
/// 本机敏感配置加密：Windows 上走 DPAPI（CurrentUser 范围，重装系统/换用户无法解密），
/// 密文统一带 <c>dpapi:</c> 前缀。非 Windows 或加密失败时原样返回明文，绝不丢配置。
/// </summary>
public static class SecretProtector
{
    private const string Prefix = "dpapi:";

    [StructLayout(LayoutKind.Sequential)]
    private struct DataBlob
    {
        public int Size;
        public IntPtr Data;
    }

    [DllImport("crypt32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    private static extern bool CryptProtectData(
        ref DataBlob dataIn, string? description, IntPtr entropy, IntPtr reserved,
        IntPtr prompt, int flags, out DataBlob dataOut);

    [DllImport("crypt32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    private static extern bool CryptUnprotectData(
        ref DataBlob dataIn, IntPtr description, IntPtr entropy, IntPtr reserved,
        IntPtr prompt, int flags, out DataBlob dataOut);

    [DllImport("kernel32.dll")]
    private static extern IntPtr LocalFree(IntPtr memory);

    public static bool IsProtected(string? value) =>
        !string.IsNullOrEmpty(value) && value.StartsWith(Prefix, StringComparison.Ordinal);

    public static string Protect(string? plain)
    {
        var text = plain ?? "";
        if (text.Length == 0 || IsProtected(text) || !OperatingSystem.IsWindows()) return text;
        try
        {
            var bytes = Encoding.UTF8.GetBytes(text);
            var inputPtr = Marshal.AllocHGlobal(bytes.Length);
            var output = default(DataBlob);
            try
            {
                Marshal.Copy(bytes, 0, inputPtr, bytes.Length);
                var input = new DataBlob { Size = bytes.Length, Data = inputPtr };
                if (!CryptProtectData(ref input, "VSP解析", IntPtr.Zero, IntPtr.Zero,
                        IntPtr.Zero, 0, out output))
                    return text;
                var encrypted = new byte[output.Size];
                Marshal.Copy(output.Data, encrypted, 0, encrypted.Length);
                return Prefix + Convert.ToBase64String(encrypted);
            }
            finally
            {
                if (output.Data != IntPtr.Zero) LocalFree(output.Data);
                Marshal.FreeHGlobal(inputPtr);
            }
        }
        catch
        {
            return text;
        }
    }

    public static string Unprotect(string? stored)
    {
        var text = stored ?? "";
        if (!IsProtected(text)) return text;
        try
        {
            var bytes = Convert.FromBase64String(text[Prefix.Length..]);
            var inputPtr = Marshal.AllocHGlobal(bytes.Length);
            var output = default(DataBlob);
            try
            {
                Marshal.Copy(bytes, 0, inputPtr, bytes.Length);
                var input = new DataBlob { Size = bytes.Length, Data = inputPtr };
                if (!CryptUnprotectData(ref input, IntPtr.Zero, IntPtr.Zero, IntPtr.Zero,
                        IntPtr.Zero, 0, out output))
                    return "";
                var plain = new byte[output.Size];
                Marshal.Copy(output.Data, plain, 0, plain.Length);
                return Encoding.UTF8.GetString(plain);
            }
            finally
            {
                if (output.Data != IntPtr.Zero) LocalFree(output.Data);
                Marshal.FreeHGlobal(inputPtr);
            }
        }
        catch
        {
            return "";
        }
    }
}
