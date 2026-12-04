namespace Keywee;

// Settings > General > Key remaps > Edit: record a shortcut, then say what it types (a character, or another shortcut).
// Changes apply at once and are saved.
sealed class RemapForm : Form
{
    const int Width0 = 500, Inner = Width0 - 32;

    readonly ISettingsHost _app;
    readonly List<Remap> _remaps;
    readonly TableLayoutPanel _root, _list;
    readonly Pill _from = new() { KeyCap = true }, _to = new() { KeyCap = true };
    readonly ModernButton _recordFrom, _recordTo, _add;
    readonly InputBox _text = new();
    readonly Label _hint;
    Chord? _fromChord, _toChord;
    Pill? _recordingInto;

    public RemapForm(ISettingsHost app)
    {
        _app = app;
        _remaps = [.. app.Remaps];
        SuspendLayout();
        AutoScaleDimensions = new SizeF(96f / Theme.RenderScale, 96f / Theme.RenderScale);
        AutoScaleMode = AutoScaleMode.Dpi;
        Text = "Key remaps";
        Icon = TrayApp.AppIcon();
        Font = Theme.Body;
        FormBorderStyle = FormBorderStyle.FixedSingle;
        MaximizeBox = MinimizeBox = false;
        ShowInTaskbar = false;
        StartPosition = FormStartPosition.CenterParent;
        AutoSize = true;
        AutoSizeMode = AutoSizeMode.GrowAndShrink;
        KeyPreview = true;

        _root = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 1, Padding = new Padding(24, 16, 24, 24), Dock = DockStyle.Fill };
        _root.Controls.Add(SettingsForm.Lbl("Key remaps", Theme.Title, false, 0, new Padding(0, 0, 0, 4)));
        _root.Controls.Add(SettingsForm.Lbl("A shortcut you press on this keyboard types a character or another shortcut instead. " +
            "Works in every app, and on the other PC while you control it.", Theme.Body, true, Width0, new Padding(0, 0, 0, 0)));

        // ---- the list ----
        _root.Controls.Add(SettingsForm.Lbl("Your remaps", Theme.Subtitle, false, 0, new Padding(2, 16, 0, 8)));
        var listCard = NewCard();
        _list = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 4, Margin = Padding.Empty, Anchor = AnchorStyles.Left | AnchorStyles.Right };
        _list.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        _list.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        _list.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        _list.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        listCard.Controls.Add(_list, 0, 0);
        listCard.SetColumnSpan(_list, 2);
        _root.Controls.Add(listCard);

        // ---- adding one ----
        _root.Controls.Add(SettingsForm.Lbl("Add a remap", Theme.Subtitle, false, 0, new Padding(2, 20, 0, 8)));
        var addCard = NewCard();
        _from.Font = _to.Font = Theme.BodyStrong;
        _from.MinimumSize = _to.MinimumSize = new Size(96, 30);
        _from.Margin = _to.Margin = new Padding(0, 1, 8, 1);
        _recordFrom = Button("&Record", false, (_, _) => Record(_from));
        _recordTo = Button("Re&cord", false, (_, _) => Record(_to));
        addCard.Controls.Add(Label("When I press"), 0, 0);
        addCard.Controls.Add(Row(_from, _recordFrom), 1, 0);

        _text.Box.PlaceholderText = "<";
        _text.Box.AccessibleName = "Character to type";
        _text.Box.MaxLength = 32;
        _text.Size = new Size(96, 32);
        _text.Box.TextChanged += (_, _) => { if (_text.Box.Text.Length > 0 && _toChord != null) { _toChord = null; } Refresh2(); };
        addCard.Controls.Add(Label("Type this character", 12), 0, 1);
        var textRow = Row(_text);
        textRow.Margin = new Padding(0, 12, 0, 0);
        addCard.Controls.Add(textRow, 1, 1);
        addCard.Controls.Add(Label("or this shortcut", 8), 0, 2);
        var toRow = Row(_to, _recordTo);
        toRow.Margin = new Padding(0, 8, 0, 0);
        addCard.Controls.Add(toRow, 1, 2);

        _hint = SettingsForm.Lbl("", Theme.Caption, true, Inner - 120, new Padding(0, 16, 0, 0));
        _hint.Anchor = AnchorStyles.Left;
        _add = Button("&Add", true, (_, _) => Add());
        _add.Margin = new Padding(8, 12, 0, 0);
        addCard.Controls.Add(_hint, 0, 3);
        addCard.Controls.Add(_add, 1, 3);
        _root.Controls.Add(addCard);

        var close = Button("Close", false, (_, _) => Close());
        close.Margin = new Padding(0, 20, 0, 0);
        _root.Controls.Add(close);
        CancelButton = null;
        Controls.Add(_root);
        ResumeLayout(false);

        FormClosed += (_, _) => { if (_recordingInto != null) _app.CancelRecord(); };
        RebuildList();
        Refresh2();
        ApplyTheme();
    }

    static Card NewCard() => new() { MinimumSize = new Size(Width0, 0), MaximumSize = new Size(Width0, 0), Anchor = AnchorStyles.Left | AnchorStyles.Right };

    static Label Label(string text, int top = 0)
    {
        var l = SettingsForm.Lbl(text, Theme.Body, false, 0, new Padding(0, top, 0, 0));
        l.Anchor = AnchorStyles.Left;
        return l;
    }

    static FlowLayoutPanel Row(params Control[] items)
    {
        var row = new FlowLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, WrapContents = false, Margin = Padding.Empty, Anchor = AnchorStyles.Right };
        foreach (var c in items) { c.Anchor = AnchorStyles.Left; row.Controls.Add(c); }
        if (items[^1] is ModernButton b) b.Margin = Padding.Empty;
        return row;
    }

    ModernButton Button(string text, bool primary, EventHandler click)
    {
        var b = new ModernButton { Text = text, Primary = primary, Font = Theme.Body, Anchor = AnchorStyles.Right };
        b.Click += click;
        return b;
    }

    void ApplyTheme()
    {
        var p = Theme.Current;
        BackColor = _root.BackColor = p.Window;
        SettingsForm.PaintTree(_root, p.Window);
        _text.ApplyTheme();
        Theme.ApplyChrome(this);
        Invalidate(true);
    }

    void RebuildList()
    {
        _list.SuspendLayout();
        foreach (Control c in _list.Controls.Cast<Control>().ToList()) c.Dispose();
        _list.Controls.Clear();
        _list.RowStyles.Clear();
        if (_remaps.Count == 0)
        {
            var empty = SettingsForm.Lbl("None yet. Add one below, for example Alt + ← types <.", Theme.Body, true, Inner, new Padding(0, 4, 0, 4));
            _list.Controls.Add(empty, 0, 0);
            _list.SetColumnSpan(empty, 4);
        }
        for (int i = 0; i < _remaps.Count; i++)
        {
            var r = _remaps[i];
            var top = i == 0 ? 0 : 8;
            var from = new Pill { KeyCap = true, Text = r.From.Display(), Font = Theme.BodyStrong, Anchor = AnchorStyles.Left, Margin = new Padding(0, top, 0, 0) };
            var arrow = SettingsForm.Lbl("types", Theme.Body, true, 0, new Padding(12, top, 12, 0));
            arrow.Anchor = AnchorStyles.Left;
            Control output = r.Text != null
                ? new Pill { KeyCap = true, Text = r.Text, Font = Theme.BodyStrong, MinimumSize = new Size(40, 28), Anchor = AnchorStyles.Left, Margin = new Padding(0, top, 0, 0) }
                : new Pill { KeyCap = true, Text = r.To!.Value.Display(), Font = Theme.BodyStrong, Anchor = AnchorStyles.Left, Margin = new Padding(0, top, 0, 0) };
            var remove = Button("Remove", false, (_, _) => { _remaps.Remove(r); Save(); });
            remove.Margin = new Padding(8, top, 0, 0);
            remove.AccessibleName = $"Remove {r.From.Display()}";
            _list.Controls.Add(from, 0, i);
            _list.Controls.Add(arrow, 1, i);
            _list.Controls.Add(output, 2, i);
            _list.Controls.Add(remove, 3, i);
        }
        _list.ResumeLayout(true);
        SettingsForm.PaintTree(_list, Theme.Current.Card);
    }

    void Save()
    {
        _app.SetRemaps(_remaps);
        RebuildList();
        Refresh2();
    }

    void Record(Pill into)
    {
        if (_recordingInto != null)
        {
            _app.CancelRecord();
            bool same = _recordingInto == into;
            _recordingInto = null;
            Refresh2();
            if (same) return;
        }
        _recordingInto = into;
        into.Text = "Press keys...";
        Refresh2();
        _app.BeginRecordChord(chord =>
        {
            if (IsDisposed || _recordingInto != into) return;
            _recordingInto = null;
            if (chord is { } c)
            {
                if (into == _from) _fromChord = c;
                else { _toChord = c; _text.Box.Text = ""; }
            }
            Refresh2();
        });
    }

    void Add()
    {
        if (_fromChord is not { } from) return;
        Remap r;
        if (_toChord is { } to) r = new Remap(from, null, to);
        else if (_text.Box.Text.Length > 0) r = new Remap(from, _text.Box.Text, null);
        else return;
        _remaps.RemoveAll(x => x.From == from);
        _remaps.Add(r);
        _fromChord = _toChord = null;
        _text.Box.Text = "";
        Save();
    }

    // Named so it does not hide Control.Refresh.
    void Refresh2()
    {
        if (_recordingInto != _from) _from.Text = _fromChord?.Display() ?? "—";
        if (_recordingInto != _to) _to.Text = _toChord?.Display() ?? "—";
        _recordFrom.Text = _recordingInto == _from ? "Cancel" : "&Record";
        _recordTo.Text = _recordingInto == _to ? "Cancel" : "Re&cord";
        _recordFrom.Invalidate();
        _recordTo.Invalidate();
        bool hasOutput = _toChord != null || _text.Box.Text.Length > 0;
        _add.Enabled = _fromChord != null && hasOutput && _recordingInto == null;
        bool replaces = _fromChord is { } f && _remaps.Any(x => x.From == f);
        _hint.Text = _recordingInto != null ? "Press the keys together, then let go. Esc alone cancels."
            : _fromChord == null ? "Record the shortcut you will press."
            : !hasOutput ? "Then type a character, or record the shortcut it should press."
            : replaces ? $"Replaces the remap already on {_fromChord.Value.Display()}."
            : $"{_fromChord.Value.Display()} will type {(_toChord?.Display() ?? _text.Box.Text)}.";
    }

    protected override bool ProcessCmdKey(ref Message msg, Keys keyData)
    {
        if (keyData == Keys.Escape && _recordingInto == null) { Close(); return true; }
        if (keyData == Keys.Enter && _add.Enabled && _text.Box.Focused) { Add(); return true; }
        return base.ProcessCmdKey(ref msg, keyData);
    }
}
