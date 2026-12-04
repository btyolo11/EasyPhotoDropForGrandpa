using System;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media;

namespace PhotoDrop;

internal static class ShellThumbnail
{
    internal static ImageSource? Read(string path)
    {
        Guid id = typeof(ImageFactory).GUID;
        if (SHCreateItemFromParsingName(path, IntPtr.Zero, ref id, out ImageFactory? shell) != 0 || shell == null)
            return null;
        try
        {
            // Windows provides video previews through installed thumbnail handlers.
            if (shell.GetImage(new ImageSize(72, 72), 0x08, out IntPtr bitmap) != 0 || bitmap == IntPtr.Zero)
                return null;
            try
            {
                var image = Imaging.CreateBitmapSourceFromHBitmap(bitmap, IntPtr.Zero, Int32Rect.Empty,
                    System.Windows.Media.Imaging.BitmapSizeOptions.FromEmptyOptions());
                image.Freeze();
                return image;
            }
            finally { DeleteObject(bitmap); }
        }
        finally { Marshal.ReleaseComObject(shell); }
    }

    [StructLayout(LayoutKind.Sequential)]
    private readonly struct ImageSize(int width, int height)
    {
        private readonly int Width = width, Height = height;
    }

    [ComImport, Guid("bcc18b79-ba16-442f-80c4-8a59c30c463b"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface ImageFactory
    {
        [PreserveSig] int GetImage(ImageSize size, uint flags, out IntPtr image);
    }

    [DllImport("shell32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    private static extern int SHCreateItemFromParsingName(string path, IntPtr context, ref Guid id,
        [MarshalAs(UnmanagedType.Interface)] out ImageFactory? item);

    [DllImport("gdi32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool DeleteObject(IntPtr handle);
}
