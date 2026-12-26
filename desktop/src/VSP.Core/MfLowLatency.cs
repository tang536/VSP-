using System.Runtime.InteropServices;
using Vortice.MediaFoundation;

namespace VSP.Core;








internal static class MfTransformLowLatency
{
    private static readonly Guid MfLowLatencyGuid = new("9c27891a-ed7a-40e1-88e8-b22727a024ee");

    [UnmanagedFunctionPointer(CallingConvention.StdCall)]
    private delegate int GetAttributesDelegate(IntPtr self, out IntPtr attributes);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)]
    private delegate int SetUInt32Delegate(IntPtr self, ref Guid key, uint value);

    public static void Enable(IMFTransform transform)
    {
        try
        {
            var native = transform.NativePointer;
            if (native == IntPtr.Zero) return;
            var vtbl = Marshal.ReadIntPtr(native);
            if (vtbl == IntPtr.Zero) return;
            var getAttributes = Marshal.GetDelegateForFunctionPointer<GetAttributesDelegate>(
                Marshal.ReadIntPtr(vtbl, 8 * IntPtr.Size));
            if (getAttributes(native, out var attrs) != 0 || attrs == IntPtr.Zero) return;
            try
            {
                var attrVtbl = Marshal.ReadIntPtr(attrs);
                if (attrVtbl == IntPtr.Zero) return;
                var setUInt32 = Marshal.GetDelegateForFunctionPointer<SetUInt32Delegate>(
                    Marshal.ReadIntPtr(attrVtbl, 21 * IntPtr.Size));
                var key = MfLowLatencyGuid;
                setUInt32(attrs, ref key, 1u);
            }
            finally
            {
                Marshal.Release(attrs);
            }
        }
        catch { }
    }
}
