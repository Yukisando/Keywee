using System.ComponentModel;
using System.Drawing.Drawing2D;

namespace ShareKM;

// A small round (i): hover it (or click it, or Enter/Space when focused) to see a short explanation in a themed
// popup. Keeps help text out of the cards so Settings stays compact.
sealed class InfoIcon : Control
{
    string _info = "";
    bool _hover;

    [DesignerSerializationVisibility(DesignerSerializationVisibility.Hidden)] public string Info
    {
        get => _info;
        set { _info = value; AccessibleDescription = value; }
    }

    public InfoIcon()
    {
        SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer |
                 ControlStyles.ResizeRedraw | ControlStyles.Selectable, true);
        TabStop = true;
        Size = new Size(18, 18);
        Margin = new Padding(6, 0, 0, 0);
        Anchor = AnchorStyles.Left;
        Cursor = Cursors.Hand;
        AccessibleRole = AccessibleRole.HelpBalloon;
        AccessibleName = "More information";
    }

    protected override void OnMouseEnter(EventArgs e) { _hover = true; Invalidate(); InfoTip.Show(this, pinned: false); }
    protected override void OnMouseLeave(EventArgs e) { _hover = false; Invalidate(); InfoTip.HideHover(this); }

    protected override void OnMouseUp(MouseEventArgs e)
    {
        if (e.Button == MouseButtons.Left) InfoTip.Show(this, pinned: true);
    }

    protected override void OnKeyDown(KeyEventArgs e)
    {
        if (e.KeyCode is Keys.Enter or Keys.Space) { InfoTip.Toggle(this); e.Handled = true; }
        else if (e.KeyCode == Keys.Escape && InfoTip.IsOpenFor(this)) { InfoTip.Hide(); e.Handled = true; }
        else base.OnKeyDown(e);
    }

    protected override bool IsInputKey(Keys k) => (k & Keys.KeyCode) is Keys.Enter or Keys.Space || base.IsInputKey(k);
    protected override void OnLostFocus(EventArgs e) { Invalidate(); base.OnLostFocus(e); }
    protected override void OnGotFocus(EventArgs e) { Invalidate(); base.OnGotFocus(e); }

    protected override void OnPaint(PaintEventArgs e)
    {
        var p = Theme.Current;
        var g = e.Graphics;
        g.Clear(Ui.BackOf(this));
        g.SmoothingMode = SmoothingMode.AntiAlias;
        float s = Ui.S(this), d = Math.Min(Width, Height) - 3 * s, x = (Width - d) / 2f, y = (Height - d) / 2f;
        var color = _hover || InfoTip.IsOpenFor(this) ? p.Accent : p.TextSecondary;
        using (var ring = new Pen(color, Math.Max(1, 1.3f * s))) g.DrawEllipse(ring, x, y, d, d);
        float cx = Width / 2f, w = Math.Max(1.4f, 1.6f * s);
        using (var stem = new Pen(color, w) { StartCap = LineCap.Round, EndCap = LineCap.Round })
            g.DrawLine(stem, cx, y + d * 0.46f, cx, y + d * 0.74f);
        float r = w * 0.7f;
        using (var dot = new SolidBrush(color)) g.FillEllipse(dot, cx - r, y + d * 0.28f - r, 2 * r, 2 * r);
        if (Focused && ShowFocusCues)
            using (var f = new Pen(p.Text, 1) { DashStyle = DashStyle.Dot }) g.DrawEllipse(f, 0.5f, 0.5f, Width - 1.5f, Height - 1.5f);
    }
}

// The popup an InfoIcon opens: one at a time, never takes focus, follows the theme and the icon's scale. Hover shows it
// until the pointer leaves; a click pins it until the next click anywhere in the app.
static class InfoTip
{
    static Popup? _popup;
    static InfoIcon? _owner;
    static bool _pinned;
    static readonly ClickWatcher Watcher = new();

    public static bool IsOpenFor(InfoIcon icon) => _owner == icon && _popup is { IsDisposed: false };
    internal static Form? Current => _popup; // for tools/Probe

    public static void Toggle(InfoIcon icon)
    {
        if (IsOpenFor(icon)) Hide(); else Show(icon, pinned: true);
    }

    public static void Show(InfoIcon icon, bool pinned)
    {
        if (IsOpenFor(icon)) { if (pinned) Pin(); return; }
        Hide();
        _owner = icon;
        _popup = new Popup(icon);
        _popup.Show();
        if (pinned) Pin();
        if (icon.FindForm() is { } form)
        {
            form.Move += OwnerChanged;
            form.Deactivate += OwnerChanged;
            form.FormClosed += OwnerChanged;
        }
        icon.Invalidate();
    }

    static void Pin()
    {
        if (_pinned) return;
        _pinned = true;
        Application.AddMessageFilter(Watcher);
    }

    public static void HideHover(InfoIcon icon)
    {
        if (!_pinned && _owner == icon) Hide();
    }

    static void OwnerChanged(object? sender, EventArgs e) => Hide();

    public static void Hide()
    {
        if (_pinned) Application.RemoveMessageFilter(Watcher);
        _pinned = false;
        var owner = _owner;
        if (owner?.FindForm() is { } form)
        {
            form.Move -= OwnerChanged;
            form.Deactivate -= OwnerChanged;
            form.FormClosed -= OwnerChanged;
        }
        _owner = null;
        var popup = _popup;
        _popup = null;
        popup?.Close();
        popup?.Dispose();
        owner?.Invalidate();
    }

    // While pinned, the next mouse press anywhere in the app closes it (a press on its own icon keeps it).
    sealed class ClickWatcher : IMessageFilter
    {
        public bool PreFilterMessage(ref Message m)
        {
            if (m.Msg is 0x201 or 0x204 or 0x207 or 0xA1 or 0xA4) // L/R/M button down, non-client L/R down
            {
                var owner = _owner;
                bool onIcon = owner != null && owner.IsHandleCreated && m.HWnd == owner.Handle;
                if (!onIcon && owner != null && owner.IsHandleCreated) owner.BeginInvoke(Hide);
            }
            return false;
        }
    }

    sealed class Popup : Form
    {
        const TextFormatFlags Flags = TextFormatFlags.WordBreak | TextFormatFlags.NoPrefix | TextFormatFlags.NoPadding;
        readonly string _text;
        readonly float _s;
        readonly Font _font;

        public Popup(InfoIcon icon)
        {
            _text = icon.Info;
            _s = Ui.S(icon);
            _font = Theme.PixelFont(13 * _s);
            AutoScaleMode = AutoScaleMode.None;
            FormBorderStyle = FormBorderStyle.None;
            ShowInTaskbar = false;
            TopMost = true;
            StartPosition = FormStartPosition.Manual;
            Text = Application.ProductName;
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.UserPaint | ControlStyles.OptimizedDoubleBuffer, true);
            int pad = Px(12);
            var size = TextRenderer.MeasureText(_text, _font, new Size(Px(300), 0), Flags);
            int w = size.Width + 2 * pad, h = size.Height + 2 * pad;
            var below = icon.PointToScreen(new Point(0, icon.Height + Px(6)));
            var wa = Screen.FromControl(icon).WorkingArea;
            int x = Math.Clamp(below.X - Px(12), wa.Left + Px(8), Math.Max(wa.Left + Px(8), wa.Right - w - Px(8)));
            int y = below.Y + h <= wa.Bottom ? below.Y : icon.PointToScreen(Point.Empty).Y - Px(6) - h;
            Bounds = new Rectangle(x, y, w, h);
        }

        int Px(float v) => (int)Math.Round(v * _s);

        protected override bool ShowWithoutActivation => true;

        protected override CreateParams CreateParams
        {
            get
            {
                var cp = base.CreateParams;
                cp.ExStyle |= 0x80 | 0x08000000; // WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE
                cp.ClassStyle |= 0x20000; // CS_DROPSHADOW
                return cp;
            }
        }

        protected override void OnHandleCreated(EventArgs e)
        {
            base.OnHandleCreated(e);
            int round = 3; // DWMWCP_ROUNDSMALL
            DwmSetWindowAttribute(Handle, 33, ref round, sizeof(int));
            int dark = Theme.Current.Dark ? 1 : 0;
            DwmSetWindowAttribute(Handle, 20, ref dark, sizeof(int));
            SetWindowPos(Handle, new IntPtr(-1), Bounds.X, Bounds.Y, Bounds.Width, Bounds.Height, 0x10);
        }

        protected override void WndProc(ref Message m)
        {
            if (m.Msg == 0x02E0) { m.Result = IntPtr.Zero; return; }
            if (m.Msg == 0x21) { m.Result = 3; return; } // WM_MOUSEACTIVATE: MA_NOACTIVATE
            base.WndProc(ref m);
        }

        protected override void OnMouseUp(MouseEventArgs e) => InfoTip.Hide();

        protected override void OnPaint(PaintEventArgs e)
        {
            var p = Theme.Current;
            var g = e.Graphics;
            g.Clear(p.Dark ? Color.FromArgb(0x2C, 0x2C, 0x2C) : Color.FromArgb(0xF9, 0xF9, 0xF9));
            using (var border = new Pen(p.Dark ? Color.FromArgb(0x45, 0x45, 0x45) : Color.FromArgb(0xD9, 0xD9, 0xD9)))
                g.DrawRectangle(border, 0, 0, Width - 1, Height - 1);
            int pad = Px(12);
            TextRenderer.DrawText(g, _text, _font, new Rectangle(pad, pad, Width - 2 * pad, Height - 2 * pad), p.Text, Flags);
        }

        [System.Runtime.InteropServices.DllImport("dwmapi.dll")] static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int value, int size);
        [System.Runtime.InteropServices.DllImport("user32.dll")] static extern bool SetWindowPos(IntPtr hwnd, IntPtr after, int x, int y, int cx, int cy, uint flags);
    }
}
