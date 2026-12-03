using System.Drawing.Drawing2D;
using System.Drawing.Imaging;

namespace Keywee;

// The app glyph: the kiwi holding a K key (Assets\keywee.png). Render(size) is the plain logo (cards, toasts);
// Render(size, color) adds a status dot in the bottom-left corner for the tray icon.
static class Glyph
{
    public static readonly Color Blue = Color.FromArgb(0x23, 0x9B, 0xD8);

    static readonly Lazy<Bitmap?> Logo = new(() =>
    {
        using var s = typeof(Glyph).Assembly.GetManifestResourceStream("keywee.png");
        return s == null ? null : new Bitmap(s);
    });

    public static Bitmap Render(int size) => Draw(size, null);

    public static Bitmap Render(int size, Color color) => Draw(size, color == Blue ? null : color);

    static Bitmap Draw(int size, Color? dot)
    {
        var bmp = new Bitmap(size, size, PixelFormat.Format32bppArgb);
        using var g = Graphics.FromImage(bmp);
        g.SmoothingMode = SmoothingMode.AntiAlias;
        g.InterpolationMode = InterpolationMode.HighQualityBicubic;
        g.PixelOffsetMode = PixelOffsetMode.HighQuality;
        if (Logo.Value is { } logo) g.DrawImage(logo, new Rectangle(0, 0, size, size));
        if (dot is { } c)
        {
            float d = size * (size <= 24 ? 0.50f : 0.42f), ring = Math.Max(1.5f, size * 0.07f);
            var r = new RectangleF(0, size - d, d, d);
            using (var white = new SolidBrush(Color.White)) g.FillEllipse(white, r);
            r.Inflate(-ring, -ring);
            using var fill = new SolidBrush(c);
            g.FillEllipse(fill, r);
        }
        return bmp;
    }
}
