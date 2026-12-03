using System.Drawing.Imaging;
using System.Runtime.InteropServices;
using System.Security.Cryptography;

namespace Keywee;

// One clipboard entry shared between PCs and phones: text, or an image as PNG bytes.
// Hash identifies it, so an entry that comes back (A -> B -> A, or a phone linked to both PCs) is not sent again.
sealed record ClipItem(string? Text, byte[]? Png)
{
    public const int MaxText = 1024 * 1024, MaxPng = 24 * 1024 * 1024;

    public string Hash { get; } = Convert.ToHexString(SHA256.HashData(Png ?? System.Text.Encoding.UTF8.GetBytes("t:" + Text)));

    public static ClipItem FromText(string text) => new(text, null);
    public static ClipItem FromPng(byte[] png) => new(null, png);

    // Reads the Windows clipboard on the UI (STA) thread. Retries while another app holds it open.
    public static async Task<ClipItem?> Read()
    {
        for (int i = 0; i < 5; i++)
        {
            try
            {
                if (Clipboard.ContainsText())
                {
                    var text = Clipboard.GetText();
                    return text.Length is > 0 and < MaxText ? FromText(text) : null;
                }
                // Prefer the PNG format (keeps transparency, and it is the exact bytes we put there ourselves).
                if (Clipboard.GetData("PNG") is MemoryStream ms && ms.Length is > 0 and < MaxPng) return FromPng(ms.ToArray());
                if (Clipboard.ContainsImage() && Clipboard.GetImage() is { } img)
                    using (img)
                    {
                        var png = ToPng(img);
                        return png.Length < MaxPng ? FromPng(png) : null;
                    }
                return null;
            }
            catch (ExternalException) { await Task.Delay(100); }
        }
        return null;
    }

    // Puts it on the Windows clipboard. Returns what is really there now: a JPEG (from a phone or a big picture from
    // the other PC) is stored as PNG, so the caller remembers that hash too and does not send it back.
    public async Task<ClipItem?> Write()
    {
        var item = this;
        if (Png != null && !IsPng(Png))
        {
            try
            {
                using var src = Image.FromStream(new MemoryStream(Png));
                item = FromPng(ToPng(src));
            }
            catch (ArgumentException) { return null; } // not a picture GDI+ can read
        }
        for (int i = 0; i < 10; i++)
        {
            try
            {
                if (item.Text != null) Clipboard.SetText(item.Text);
                else if (item.Png != null)
                {
                    using var img = Image.FromStream(new MemoryStream(item.Png));
                    var data = new DataObject();
                    data.SetData("PNG", false, new MemoryStream(item.Png));
                    data.SetImage(new Bitmap(img)); // CF_DIB for apps that do not read PNG
                    Clipboard.SetDataObject(data, true);
                }
                return item;
            }
            catch (ExternalException) { await Task.Delay(100); } // no Thread.Sleep: it would stall the hooks
            catch (ArgumentException) { return null; }
        }
        return null;
    }

    static bool IsPng(byte[] b) => b.Length > 8 && b[0] == 0x89 && b[1] == (byte)'P' && b[2] == (byte)'N' && b[3] == (byte)'G';

    public static byte[] ToPng(Image img)
    {
        using var ms = new MemoryStream();
        img.Save(ms, ImageFormat.Png);
        return ms.ToArray();
    }

    // For the other PC (4 MiB frames): the PNG if it fits, else a high-quality JPEG, else nothing.
    public byte[]? ForPeer(int limit)
    {
        if (Png == null) return null;
        if (Png.Length <= limit) return Png;
        try
        {
            using var img = Image.FromStream(new MemoryStream(Png));
            var jpeg = ImageCodecInfo.GetImageEncoders().First(c => c.FormatID == ImageFormat.Jpeg.Guid);
            using var ps = new EncoderParameters(1);
            ps.Param[0] = new EncoderParameter(Encoder.Quality, 90L);
            using var ms = new MemoryStream();
            img.Save(ms, jpeg, ps);
            return ms.Length <= limit ? ms.ToArray() : null;
        }
        catch { return null; }
    }
}
