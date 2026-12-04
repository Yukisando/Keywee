namespace Keywee;

// Pairing two PCs (PairService): the same 6-digit code shows on both screens.
//   Outgoing: on the PC you sit at, after pressing Pair. Waits for the other PC's answer, then closes with OK.
//   Incoming: on the other PC. Pair sends this PC's passphrase to the asker.
sealed class PairDialog : Form
{
    const int Width0 = 360;

    readonly TableLayoutPanel _root;
    readonly Label _title, _body, _code, _note;
    readonly ModernButton _yes, _no;
    readonly CancellationTokenSource _cancel = new();
    public bool Accepted { get; private set; }
    public string? Secret { get; private set; }

    PairDialog(string title)
    {
        SuspendLayout();
        AutoScaleDimensions = new SizeF(96f / Theme.RenderScale, 96f / Theme.RenderScale);
        AutoScaleMode = AutoScaleMode.Dpi;
        Text = "Pair with a computer";
        Icon = TrayApp.AppIcon();
        Font = Theme.Body;
        FormBorderStyle = FormBorderStyle.FixedSingle;
        MaximizeBox = MinimizeBox = false;
        AutoSize = true;
        AutoSizeMode = AutoSizeMode.GrowAndShrink;
        KeyPreview = true;

        _root = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 1, Padding = new Padding(24, 16, 24, 24), Dock = DockStyle.Fill };
        _title = SettingsForm.Lbl(title, Theme.Subtitle, false, Width0, new Padding(0, 0, 0, 8));
        _body = SettingsForm.Lbl("", Theme.Body, true, Width0, Padding.Empty);
        _code = SettingsForm.Lbl("", Theme.Font(26f, true, true), false, Width0, new Padding(0, 16, 0, 16));
        _code.Anchor = AnchorStyles.None;
        _code.Visible = false;
        _note = SettingsForm.Lbl("", Theme.Caption, true, Width0, new Padding(0, 0, 0, 0));
        _note.Visible = false;
        _yes = new ModernButton { Text = "&Pair", Primary = true, Font = Theme.Body, Margin = new Padding(8, 0, 0, 0) };
        _no = new ModernButton { Text = "Cancel", Font = Theme.Body, Margin = Padding.Empty };
        var buttons = new FlowLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, WrapContents = false, Anchor = AnchorStyles.Right, Margin = new Padding(0, 20, 0, 0) };
        buttons.Controls.Add(_no);
        buttons.Controls.Add(_yes);
        _root.Controls.Add(_title);
        _root.Controls.Add(_body);
        _root.Controls.Add(_code);
        _root.Controls.Add(_note);
        _root.Controls.Add(buttons);
        Controls.Add(_root);
        _no.Click += (_, _) => Close();
        CancelButton = _no;
        FormClosed += (_, _) => _cancel.Cancel();
        ResumeLayout();
        ApplyTheme();
    }

    void ApplyTheme()
    {
        var p = Theme.Current;
        BackColor = _root.BackColor = p.Window;
        SettingsForm.PaintTree(_root, p.Window);
        Theme.ApplyChrome(this);
    }

    void ShowCode(string code)
    {
        _code.Text = code;
        _code.Visible = true;
    }

    // ---- the other PC asked us ----

    public static PairDialog Incoming(string name, string ip, string code)
    {
        var d = new PairDialog($"Pair with {name}?")
        {
            StartPosition = FormStartPosition.CenterScreen,
            TopMost = true,
        };
        d._body.Text = $"{name} ({ip}) wants to share one keyboard, mouse and clipboard with this computer. " +
                       "Press Pair only if it shows the same code:";
        d.ShowCode(code);
        d._no.Text = "&Don't pair";
        d._yes.Click += (_, _) => { d.Accepted = true; d.Close(); };
        d.AcceptButton = d._yes;
        System.Media.SystemSounds.Asterisk.Play();
        return d;
    }

    // ---- we ask the other PC ----

    public static PairDialog Outgoing(string name, string address, int port, bool phonesWillReset)
    {
        var d = new PairDialog($"Pair with {name}") { StartPosition = FormStartPosition.CenterParent, ShowInTaskbar = false };
        d._body.Text = $"Asking {name}...";
        d._yes.Visible = false;
        if (phonesWillReset)
        {
            d._note.Text = "This computer takes the other one's passphrase, so phones paired with this computer will need to scan its code again.";
            d._note.Visible = true;
        }
        d.Shown += async (_, _) =>
        {
            try
            {
                var secret = await PairService.Request(address, port, (code, other) => d.BeginInvoke(() =>
                {
                    if (d.IsDisposed) return;
                    d._title.Text = $"Pair with {other}";
                    d._body.Text = $"{other} shows a pairing request. Check it shows this code, and press Pair there.";
                    d.ShowCode(code);
                }), d._cancel.Token);
                if (d.IsDisposed) return;
                d.Secret = secret;
                d.Accepted = true;
                d.DialogResult = DialogResult.OK;
                d.Close();
            }
            catch (OperationCanceledException) { }
            catch (PairService.PairFailed e) when (!d.IsDisposed) { d.Fail(e.Message); }
            catch (Exception e) when (!d.IsDisposed) { d.Fail($"Pairing failed: {e.Message}"); }
        };
        return d;
    }

    void Fail(string message)
    {
        _title.Text = "Not paired";
        _body.Text = message;
        _code.Visible = false;
        _no.Text = "Close";
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing) _cancel.Dispose();
        base.Dispose(disposing);
    }
}
