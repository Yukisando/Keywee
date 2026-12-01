using System.Drawing.Drawing2D;
using System.Runtime.InteropServices;

namespace ShareKM;

public enum ToastKind { Info, Warning, Error }

// What a toast shows and what clicks on it do. Every action is optional; a click always closes the toast after its
// action runs (except a middle click with no MiddleClick, which does nothing).
public sealed record ToastOptions
{
    public Bitmap? Picture { get; init; }          // big picture on top (a capture, the app icon); none = compact notice
    public bool Checkerboard { get; init; }        // draw the picture over a checkerboard (images with transparency)
    public Action? Click { get; init; }
    public Action? RightClick { get; init; }
    public Action? MiddleClick { get; init; }
    public string? Link { get; init; }             // small link at the right of the title row ("Show in folder")
    public Action? LinkClick { get; init; }
    public ToastKind Kind { get; init; } = ToastKind.Info;
    public int ShowMs { get; init; } = 5000;
    public Point? Near { get; init; }              // a screen point: the toast goes on that monitor (default: primary)
}

// ColdSnap's toast (shared skeleton, from Cropodile): a small owner-drawn card in the corner of a monitor that never
// takes focus, fades in, waits while the pointer is on it, then fades away. One at a time: a new one replaces it.
// Two layouts: a card with a picture on top, or a compact notice (app icon, title, a few lines). Drawn at the scale of
// the monitor it sits on, in the theme's colours and font. Set Toast.AppIcon once at startup for notices.
sealed class Toast : Form
{
    const int FadeMs = 180;
    static Toast? _current;
    internal static Toast? Current => _current; // for previews

    // Renders the app icon at a pixel size, for compact notices.
    public static Func<int, Bitmap>? AppIcon { get; set; }

    readonly ToastOptions _o;
    readonly string _title, _detail;
    readonly Bitmap? _picture;
    readonly float _s;
    readonly System.Windows.Forms.Timer _timer = new() { Interval = 15 };
    Rectangle _pictureRect, _iconRect, _linkRect, _closeRect, _detailRect;
    long _shownAt, _fadeFrom;
    bool _hover, _hoverLink, _hoverClose, _closing;

    public static void Show(string title, string detail, ToastOptions? options = null)
    {
        _current?.Close();
        _current = new Toast(title, detail, options ?? new ToastOptions());
        _current.FormClosed += (s, _) => { if (_current == s) _current = null; };
        _current.Show();
    }

    public static void CloseCurrent() => _current?.Close();

    Toast(string title, string detail, ToastOptions o)
    {
        _o = o;
        _title = title;
        _detail = detail;
        var screen = ScreenFor(o.Near);
        _s = ScaleOf(screen);
        AutoScaleMode = AutoScaleMode.None;
        FormBorderStyle = FormBorderStyle.None;
        ShowInTaskbar = false;
        TopMost = true;
        StartPosition = FormStartPosition.Manual;
        Text = Application.ProductName;
        SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.UserPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true);
        Cursor = o.Click != null ? Cursors.Hand : Cursors.Default;
        Opacity = 0;

        var titleFont = Theme.PixelFont(14 * _s, true);
        var small = Theme.PixelFont(12.5f * _s);
        int pad = Px(12), width = Px(o.Picture != null ? 320 : 340), inner = width - 2 * pad;
        int linkW = o.Link != null ? TextRenderer.MeasureText(o.Link, Theme.PixelFont(12 * _s), Size.Empty, TextFormatFlags.NoPadding).Width : 0;
        int height;
        if (o.Picture is { } pic)
        {
            int maxH = Px(170);
            float fit = Math.Min(1f, Math.Min(inner / (float)pic.Width, maxH / (float)pic.Height));
            var size = new Size(Math.Max(1, (int)(pic.Width * fit)), Math.Max(1, (int)(pic.Height * fit)));
            _picture = new Bitmap(size.Width, size.Height);
            using (var g = Graphics.FromImage(_picture))
            {
                g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                g.PixelOffsetMode = PixelOffsetMode.HighQuality;
                g.DrawImage(pic, new Rectangle(Point.Empty, size));
            }
            _pictureRect = new Rectangle(pad, pad, inner, Math.Max(size.Height, Px(60)));
            int top = _pictureRect.Bottom + Px(10);
            _detailRect = new Rectangle(pad, top + titleFont.Height + Px(2), inner, small.Height + Px(2));
            height = _detailRect.Bottom + pad;
            if (linkW > 0) _linkRect = new Rectangle(width - pad - linkW, top + Px(2), linkW, titleFont.Height);
        }
        else
        {
            int icon = Px(32);
            _iconRect = new Rectangle(pad, pad + Px(2), icon, icon);
            int x = _iconRect.Right + Px(12), textW = width - x - pad; // the close button only covers the title row
            var flags = TextFormatFlags.WordBreak | TextFormatFlags.NoPrefix | TextFormatFlags.NoPadding;
            // At most 3 lines, measured as real lines (line spacing is taller than Font.Height, so 3 x Height cut the last one).
            int threeLines = TextRenderer.MeasureText("A\nA\nA", small, new Size(textW, 0), flags).Height;
            int dh = _detail.Length == 0 ? 0 : Math.Min(TextRenderer.MeasureText(_detail, small, new Size(textW, 0), flags).Height, threeLines);
            _detailRect = new Rectangle(x, pad + titleFont.Height + Px(3), textW, dh);
            height = Math.Max(_iconRect.Bottom, _detailRect.Bottom) + pad + Px(2);
            if (linkW > 0) { _linkRect = new Rectangle(x, _detailRect.Bottom + Px(6), linkW, small.Height); height = _linkRect.Bottom + pad; }
        }
        _closeRect = new Rectangle(width - pad - Px(24), pad, Px(24), Px(24));
        var wa = screen.WorkingArea;
        Bounds = new Rectangle(wa.Right - width - Px(16), wa.Bottom - height - Px(16), width, height);
        _timer.Tick += (_, _) => Tick();
    }

    int Px(float v) => (int)Math.Round(v * _s);

    static Screen ScreenFor(Point? near) => near is { } p ? Screen.FromPoint(p) : Screen.PrimaryScreen ?? Screen.AllScreens[0];

    // The display scale (1 = 100 %) of the monitor a toast near this point would use: size pictures with it.
    public static float ScaleAt(Point? near = null) => ScaleOf(ScreenFor(near));

    static float ScaleOf(Screen screen)
    {
        try
        {
            var c = new POINT { x = screen.Bounds.X + screen.Bounds.Width / 2, y = screen.Bounds.Y + screen.Bounds.Height / 2 };
            var mon = MonitorFromPoint(c, 2);
            if (GetDpiForMonitor(mon, 0, out uint dpi, out _) == 0) return dpi / 96f;
        }
        catch { }
        return 1;
    }

    protected override bool ShowWithoutActivation => true;

    protected override CreateParams CreateParams
    {
        get
        {
            var cp = base.CreateParams;
            cp.ExStyle |= 0x80 | 0x08000000; // WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE
            cp.ClassStyle |= 0x20000;        // CS_DROPSHADOW
            return cp;
        }
    }

    protected override void OnHandleCreated(EventArgs e)
    {
        base.OnHandleCreated(e);
        int round = 2; // DWMWCP_ROUND
        DwmSetWindowAttribute(Handle, 33, ref round, sizeof(int));
        int dark = Theme.Current.Dark ? 1 : 0;
        DwmSetWindowAttribute(Handle, 20, ref dark, sizeof(int));
        SetWindowPos(Handle, new IntPtr(-1), Bounds.X, Bounds.Y, Bounds.Width, Bounds.Height, 0x10); // topmost, no activate
    }

    protected override void WndProc(ref Message m)
    {
        if (m.Msg == 0x02E0) { m.Result = IntPtr.Zero; return; } // WM_DPICHANGED: already drawn for its monitor
        if (m.Msg == 0x21) { m.Result = 3; return; }             // WM_MOUSEACTIVATE: never take focus
        base.WndProc(ref m);
    }

    protected override void OnShown(EventArgs e)
    {
        base.OnShown(e);
        _shownAt = Environment.TickCount64;
        _timer.Start();
    }

    void Tick()
    {
        long now = Environment.TickCount64;
        if (_closing)
        {
            double t = (now - _fadeFrom) / (double)FadeMs;
            if (t >= 1) { Close(); return; }
            Opacity = 1 - t;
            return;
        }
        if (Opacity < 1) Opacity = Math.Min(1, (now - _shownAt) / (double)FadeMs);
        if (_hover) _shownAt = Math.Max(_shownAt, now - _o.ShowMs + 1500); // after leaving it, it stays a moment longer
        else if (now - _shownAt > _o.ShowMs) FadeOut();
    }

    void FadeOut()
    {
        if (_closing) return;
        _closing = true;
        _fadeFrom = Environment.TickCount64;
    }

    protected override void OnMouseMove(MouseEventArgs e)
    {
        bool link = _o.Link != null && _linkRect.Contains(e.Location), close = _closeRect.Contains(e.Location);
        if (!_hover || link != _hoverLink || close != _hoverClose) { _hover = true; _hoverLink = link; _hoverClose = close; Invalidate(); }
        Cursor = link || close || _o.Click != null ? Cursors.Hand : Cursors.Default;
        if (_closing) { _closing = false; Opacity = 1; }
    }

    protected override void OnMouseLeave(EventArgs e) { _hover = _hoverLink = _hoverClose = false; Invalidate(); }

    protected override void OnMouseUp(MouseEventArgs e)
    {
        if (_closeRect.Contains(e.Location)) { Close(); return; }
        Action? action = e.Button switch
        {
            MouseButtons.Left when _o.Link != null && _linkRect.Contains(e.Location) => _o.LinkClick,
            MouseButtons.Left => _o.Click,
            MouseButtons.Right => _o.RightClick,
            MouseButtons.Middle => _o.MiddleClick,
            _ => null,
        };
        if (e.Button == MouseButtons.Middle && action == null) return;
        try { action?.Invoke(); } catch { }
        Close();
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        var p = Theme.Current;
        var g = e.Graphics;
        g.Clear(_hover ? Theme.Blend(p.Card, p.Text, 0.96f) : p.Card);
        using (var border = new Pen(p.CardBorder)) g.DrawRectangle(border, 0, 0, Width - 1, Height - 1);
        var titleFont = Theme.PixelFont(14 * _s, true);
        var small = Theme.PixelFont(12.5f * _s);
        var line = TextFormatFlags.SingleLine | TextFormatFlags.NoPrefix | TextFormatFlags.EndEllipsis | TextFormatFlags.NoPadding;
        var kindColor = _o.Kind switch { ToastKind.Error => Color.FromArgb(0xE0, 0x4B, 0x3F), ToastKind.Warning => Color.FromArgb(0xE8, 0x9A, 0x1E), _ => (Color?)null };

        if (_picture != null)
        {
            var t = new Rectangle(_pictureRect.X + (_pictureRect.Width - _picture.Width) / 2, _pictureRect.Y + (_pictureRect.Height - _picture.Height) / 2, _picture.Width, _picture.Height);
            var state = g.Save();
            using (var clip = Ui.Rounded(_pictureRect, Px(6))) g.SetClip(clip);
            using (var bg = new SolidBrush(p.Dark ? Color.FromArgb(0x1A, 0x1A, 0x1A) : Color.FromArgb(0xEE, 0xEE, 0xEE))) g.FillRectangle(bg, _pictureRect);
            if (_o.Checkerboard)
                using (var check = new HatchBrush(HatchStyle.LargeCheckerBoard, p.Dark ? Color.FromArgb(0x30, 0x30, 0x30) : Color.FromArgb(0xDD, 0xDD, 0xDD), Color.Transparent))
                    g.FillRectangle(check, t);
            g.DrawImage(_picture, t);
            g.Restore(state);
            int top = _pictureRect.Bottom + Px(10), pad = _pictureRect.X;
            int right = _o.Link != null ? _linkRect.Left - Px(8) : Width - pad;
            TextRenderer.DrawText(g, _title, titleFont, new Rectangle(pad, top, right - pad, titleFont.Height), kindColor ?? p.Text, line);
            TextRenderer.DrawText(g, _detail, small, _detailRect, p.TextSecondary, line);
        }
        else
        {
            if (AppIcon != null)
                using (var icon = AppIcon(_iconRect.Width)) g.DrawImage(icon, _iconRect);
            if (kindColor is Color kc) // a small badge on the icon for warnings and errors
            {
                g.SmoothingMode = SmoothingMode.AntiAlias;
                float d = Px(12);
                using var b = new SolidBrush(kc);
                using var ring = new Pen(p.Card, Math.Max(1.5f, 2 * _s));
                var r = new RectangleF(_iconRect.Right - d + Px(3), _iconRect.Bottom - d + Px(3), d, d);
                g.FillEllipse(b, r);
                g.DrawEllipse(ring, r);
            }
            int x = _detailRect.X;
            TextRenderer.DrawText(g, _title, titleFont, new Rectangle(x, _iconRect.Y - Px(2), _closeRect.Left - x - Px(4), titleFont.Height), p.Text, line);
            TextRenderer.DrawText(g, _detail, small, _detailRect, p.TextSecondary,
                TextFormatFlags.WordBreak | TextFormatFlags.NoPrefix | TextFormatFlags.NoPadding | TextFormatFlags.EndEllipsis);
        }
        if (_o.Link != null)
        {
            using var u = new Font(Theme.PixelFont(12 * _s), _hoverLink ? FontStyle.Underline : FontStyle.Regular);
            TextRenderer.DrawText(g, _o.Link, u, _linkRect, _hoverLink ? p.Text : (_picture != null ? p.TextSecondary : p.Accent), line | TextFormatFlags.VerticalCenter);
        }
        if (_hover)
        {
            Ui.FillRounded(g, Color.FromArgb(_hoverClose ? 200 : 120, 0, 0, 0), null, _closeRect, Px(4));
            using var pen = new Pen(Color.White, Math.Max(1, 1.5f * _s));
            int c = Px(7);
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.DrawLine(pen, _closeRect.Left + c, _closeRect.Top + c, _closeRect.Right - c, _closeRect.Bottom - c);
            g.DrawLine(pen, _closeRect.Right - c, _closeRect.Top + c, _closeRect.Left + c, _closeRect.Bottom - c);
        }
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing) { _timer.Dispose(); _picture?.Dispose(); }
        base.Dispose(disposing);
    }

    [StructLayout(LayoutKind.Sequential)] struct POINT { public int x, y; }
    [DllImport("user32.dll")] static extern IntPtr MonitorFromPoint(POINT pt, uint flags);
    [DllImport("shcore.dll")] static extern int GetDpiForMonitor(IntPtr hmon, int type, out uint dpiX, out uint dpiY);
    [DllImport("dwmapi.dll")] static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int value, int size);
    [DllImport("user32.dll")] static extern bool SetWindowPos(IntPtr hwnd, IntPtr after, int x, int y, int cx, int cy, uint flags);
}
