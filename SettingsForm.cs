namespace Keywee;

// What the settings window needs from the app (TrayApp implements it).
interface ISettingsHost
{
    Keys Hotkey { get; }
    bool Connected { get; }
    bool Paused { get; }
    bool Forwarding { get; }
    bool RemoteControlling { get; }
    string Peer { get; }
    string? PeerEndpoint { get; }
    string PeerLabel { get; }
    string Status { get; }
    IReadOnlyList<Discovery.Peer> Peers { get; }
    int MouseRateHz { get; }
    string ComputerName { get; }
    IReadOnlyList<string> LocalIps { get; }
    string Passphrase { get; }
    SecurityState Security { get; }
    Task<string?> ApplyPassphrase(string text);
    void SetMouseRate(int hz);
    bool MiddleClickCloses { get; }
    void SetMiddleClickCloses(bool on);
    bool FlashOnActive { get; }
    bool ChimeOnActive { get; }
    void SetActiveCues(bool flash, bool chime);
    bool IsElevated { get; }
    bool RunAsAdmin { get; }
    bool StartWithWindows { get; }
    bool Relaunching { get; }
    Task SetRunAsAdmin(bool on);
    Task RestartElevated();
    Task SetStartWithWindows(bool on);
    void SetHotkey(Keys key);
    void BeginRecord(Action<Keys?> done);
    void CancelRecord();
    void ConnectTo(string address);
    void Disconnect();
    void Resume();
    string AppVersion { get; }
    UpdateInfo Updates { get; }
    Task CheckForUpdates(bool quiet = false);
    Task InstallUpdate();
    bool Uninstalling { get; }
    Task Uninstall();
    IReadOnlyList<PhoneHub.Phone> Phones { get; }
    int PhonePort { get; }
    IReadOnlyList<Remap> Remaps { get; }
    void SetRemaps(IReadOnlyList<Remap> remaps);
    void BeginRecordChord(Action<Chord?> done);
    string KeyHint { get; }
    Task CompletePairing(string address, string secret);
}

sealed class SettingsForm : Form
{
    const int CardWidth = 400, Inner = CardWidth - 32;

    readonly ISettingsHost _app;
    public sealed record PeerItem(string Id, string Name, string Ip, bool Connected, int Port = 24800, bool NotPaired = false);
    record ConnRow(string Title, string Detail, Color Dot, string? Button, Action? Click);

    const string AndroidAppUrl = "https://coldsnap.fr/en/projects/keywee-android/";

    readonly Pill _hotkey = new() { KeyCap = true }, _secStatus = new();
    readonly Label _rateValue, _secHint, _updateHint;
    readonly ModernButton _pairPhone, _connect, _connectAddress, _record, _copy, _show, _apply, _updateButton;
    internal readonly TabStrip _deviceTabs = new() { AccessibleName = "Computers or phones" };
    readonly Card _computersCard = new(), _phonesCard = new();
    readonly TableLayoutPanel _connList = new() { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 2, Margin = Padding.Empty };
    readonly TableLayoutPanel _securitySection = Column();
    readonly TableLayoutPanel _right, _advRight;
    string? _connSig;
    string _shownPass;
    readonly InputBox _pass = new();
    readonly Card _security = new();
    readonly ToggleSwitch _admin = new() { AccessibleName = "Run as administrator" }, _startup = new() { AccessibleName = "Start with Windows" },
        _flash = new() { AccessibleName = "Glow around the screen" }, _chime = new() { AccessibleName = "Play a chime" },
        _middleClose = new() { AccessibleName = "Middle-click closes apps on the taskbar" };
    readonly Pill _adminStatus = new(), _updateBadge = new();
    readonly Label _startupHint;
    readonly ModernButton _elevate, _uninstallButton, _uninstallCancel, _uninstallGo;
    readonly TableLayoutPanel _uninstallConfirm;
    readonly PeerList _peers = new() { EmptyText = "Looking for other computers running Keywee..." };
    readonly InputBox _address = new();
    readonly ModernSlider _rate = new() { Minimum = MotionPump.MinHz, Maximum = MotionPump.MaxHz, Step = 10, AccessibleName = "Mouse update rate" };
    readonly Panel _scroller = new() { Dock = DockStyle.Fill, AutoScroll = true };
    readonly TableLayoutPanel _root, _advanced;
    readonly LinkLabel _advancedToggle;
    readonly System.Windows.Forms.Timer _timer = new() { Interval = 1000 };
    readonly string _localIp;
    bool _recording, _applying, _confirming, _loaded;
    string? _applyError;

    public SettingsForm(ISettingsHost app)
    {
        _app = app;
        SuspendLayout();
        AutoScaleDimensions = new SizeF(96f / Theme.RenderScale, 96f / Theme.RenderScale);
        AutoScaleMode = AutoScaleMode.Dpi;
        Text = "Keywee";
        Icon = TrayApp.AppIcon();
        Font = Theme.Body;
        FormBorderStyle = FormBorderStyle.FixedSingle;
        MaximizeBox = false;
        StartPosition = FormStartPosition.CenterScreen;
        DoubleBuffered = true;
        KeyPreview = true;

        _root = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 2, Padding = new Padding(24, 16, 24, 24), Location = Point.Empty };
        _root.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        _root.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));

        var header = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 2, Margin = Padding.Empty, Dock = DockStyle.Fill };
        header.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        header.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        var headerText = Column();
        headerText.Controls.Add(Lbl("Keywee", Theme.Title, false, 0, new Padding(0, 0, 0, 2)));
        headerText.Controls.Add(Lbl("Share one keyboard, mouse and clipboard between your PCs and phone.", Theme.Body, true, 0, new Padding(0, 0, 0, 0)));
        var credit = new CreditBadge { Url = "https://coldsnap.fr", Font = Theme.Caption, Anchor = AnchorStyles.Top | AnchorStyles.Right, Margin = new Padding(16, 6, 0, 0) };
        header.Controls.Add(headerText, 0, 0);
        header.Controls.Add(credit, 1, 0);
        _root.Controls.Add(header);
        _root.SetColumnSpan(header, 2);

        // ---- left column: what is connected, then what can be ----
        var left = Column();
        left.Margin = new Padding(0, 0, 16, 0);

        // Connected: every computer and phone linked to this one right now, one row each.
        var conn = new Card();
        _connList.Anchor = AnchorStyles.Left | AnchorStyles.Right;
        _connList.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        _connList.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        Span(conn, _connList, 0);
        Section(left, "Connected", conn, first: true);

        var me = new Card();
        var ips = _app.LocalIps;
        _localIp = ips.FirstOrDefault() ?? "";
        var meText = Column();
        meText.Anchor = AnchorStyles.Left;
        meText.Controls.Add(Lbl(_app.ComputerName, Theme.BodyStrong, false, Inner - 140, Padding.Empty));
        meText.Controls.Add(Lbl(ips.Count == 0 ? "No network connection" : string.Join(", ", ips), Theme.Caption, true, Inner - 140, Padding.Empty));
        _copy = MakeButton("C&opy address", false, (_, _) => CopyLocal());
        me.Controls.Add(meText, 0, 0);
        me.Controls.Add(_copy, 1, 0);
        Section(left, "This computer", me);

        // Adding a device: computers on the network show up by themselves (Connect, or Pair the first time);
        // phones pair with a QR code. Typing an address lives under Advanced.
        _deviceTabs.Tabs.Add("Computers");
        _deviceTabs.Tabs.Add("Phones");
        _deviceTabs.Anchor = AnchorStyles.Left;
        _deviceTabs.Margin = new Padding(0, 20, 0, 8);
        left.Controls.Add(_deviceTabs);

        _peers.Anchor = AnchorStyles.Left | AnchorStyles.Right;
        _peers.Margin = new Padding(0, 0, 0, 8);
        Span(_computersCard, _peers, 0);
        _peers.List.SelectedIndexChanged += (_, _) => RefreshState();
        _peers.List.DoubleClick += (_, _) => { if (_peers.List.SelectedItem is PeerItem) ConnectSelected(); };
        _connect = MakeButton("&Connect", true, (_, _) => ConnectSelected());
        var pickHint = Lbl("Computers running Keywee on this network show up here.", Theme.Caption, true, Inner - 120, Padding.Empty);
        pickHint.Anchor = AnchorStyles.Left;
        _computersCard.Controls.Add(pickHint, 0, 1);
        _computersCard.Controls.Add(_connect, 1, 1);
        AddCard(left, _computersCard);

        // Phones: the Keywee Android app. Pairing = scanning a QR code with this PC's address and the passphrase.
        var phoneText = Lbl("Use your Android phone as a touchpad and keyboard for this computer, and share the clipboard with it.", Theme.Body, false, Inner, new Padding(0, 0, 0, 12));
        Span(_phonesCard, phoneText, 0);
        var getApp = new LinkLabel { Text = "Get the Android app", AutoSize = true, Font = Theme.Body, Margin = Padding.Empty, Anchor = AnchorStyles.Left, LinkBehavior = LinkBehavior.HoverUnderline, TabStop = true };
        getApp.LinkClicked += (_, _) => Updater.OpenUrl(AndroidAppUrl);
        _pairPhone = MakeButton("Pair a p&hone", true, (_, _) => PairPhone());
        _phonesCard.Controls.Add(getApp, 0, 1);
        _phonesCard.Controls.Add(_pairPhone, 1, 1);
        AddCard(left, _phonesCard);
        _deviceTabs.SelectedChanged += (_, _) => ShowDeviceTab();
        ShowDeviceTab();

        // ---- right column: preferences ----
        var right = Column();

        // The passphrase: made by Keywee and shared by Pair, so it lives under Advanced. It comes up here only
        // while this PC has none (a saved one that could not be read). Typed or generated, applied with Apply.
        _pass.Anchor = AnchorStyles.Left | AnchorStyles.Right;
        _pass.Box.UseSystemPasswordChar = true;
        _pass.Box.Text = _shownPass = _app.Passphrase;
        _pass.Box.PlaceholderText = "Passphrase";
        _pass.Box.AccessibleName = "Shared passphrase";
        _pass.Box.TextChanged += (_, _) => { _applyError = null; RefreshState(); };
        _pass.Box.Enter += (_, _) => AcceptButton = _apply;
        _pass.Box.Leave += (_, _) => AcceptButton = _connect;
        _show = MakeButton("S&how", false, (_, _) => { _pass.Box.UseSystemPasswordChar = !_pass.Box.UseSystemPasswordChar; _show!.Text = _pass.Box.UseSystemPasswordChar ? "S&how" : "&Hide"; });
        _security.Controls.Add(_pass, 0, 0);
        _security.Controls.Add(_show, 1, 0);
        var secButtons = new FlowLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, WrapContents = false, Margin = new Padding(0, 8, 0, 0), Anchor = AnchorStyles.Left };
        var generate = MakeButton("&Generate", false, (_, _) => { _pass.Box.Text = Pairing.Generate(); _pass.Box.Focus(); });
        var copyPass = MakeButton("Co&py", false, (_, _) => { try { if (_pass.Box.Text.Length > 0) Clipboard.SetText(_pass.Box.Text); } catch { } });
        generate.Margin = new Padding(0, 0, 8, 0);
        copyPass.Margin = Padding.Empty;
        secButtons.Controls.Add(generate);
        secButtons.Controls.Add(copyPass);
        _apply = MakeButton("&Apply", true, (_, _) => Apply());
        _apply.Margin = new Padding(8, 8, 0, 0);
        _security.Controls.Add(secButtons, 0, 1);
        _security.Controls.Add(_apply, 1, 1);
        _secStatus.Font = Theme.Body;
        _secStatus.Anchor = AnchorStyles.Left;
        _secStatus.Margin = new Padding(0, 12, 0, 0);
        Span(_security, _secStatus, 3);
        _secHint = Lbl("", Theme.Caption, true, Inner, new Padding(0, 8, 0, 0));
        Span(_security, _secHint, 4);
        Section(_securitySection, "Passphrase", _security, first: true,
            info: "Everything sent between your computers and phones is encrypted with this passphrase. Keywee makes one for you, " +
                  "and Pair gives it to the other computer. To pair by hand instead, type the same passphrase on both and press Apply.");
        _right = right;

        // General: the few settings most people touch. Everything else waits under Advanced.
        var general = new Card();
        var hkLabel = Labeled("Switch hotkey", "Moves control between the PCs. Holding Esc for 3 seconds always brings it back.", Theme.Body, Padding.Empty);
        var hkRow = new FlowLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, WrapContents = false, Margin = Padding.Empty, Anchor = AnchorStyles.Right };
        _hotkey.Font = Theme.BodyStrong;
        _hotkey.MinimumSize = new Size(72, 30);
        _hotkey.Anchor = AnchorStyles.Left;
        _hotkey.Margin = new Padding(0, 1, 0, 1);
        _record = MakeButton("&Record", false, (_, _) => ToggleRecord());
        hkRow.Controls.Add(_hotkey);
        hkRow.Controls.Add(_record);
        general.Controls.Add(hkLabel, 0, 0);
        general.Controls.Add(hkRow, 1, 0);
        _startup.CheckedChanged += async (_, _) => { await _app.SetStartWithWindows(_startup.Checked); RefreshState(); };
        Span(general, ToggleRow("Start with Windows", _startup, 12), 2);
        // Which PC is active: a glow around this PC's screens and/or a sound from its speakers.
        _flash.CheckedChanged += (_, _) => _app.SetActiveCues(_flash.Checked, _chime.Checked);
        _chime.CheckedChanged += (_, _) => _app.SetActiveCues(_flash.Checked, _chime.Checked);
        Span(general, ToggleRow("Glow when switching here", _flash, 12), 3);
        Span(general, ToggleRow("Sound when switching here", _chime, 12), 4);
        // Key remaps: a shortcut typed on this keyboard becomes a character or another shortcut. Edited in its own window.
        var remapRow = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 2, Margin = new Padding(0, 12, 0, 0), Anchor = AnchorStyles.Left | AnchorStyles.Right };
        remapRow.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        remapRow.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        var remapText = Lbl("Key remaps", Theme.Body, false, 0, Padding.Empty);
        remapText.Anchor = AnchorStyles.Left;
        var editRemaps = MakeButton("&Edit...", false, (_, _) => EditRemaps());
        editRemaps.Anchor = AnchorStyles.Right;
        remapRow.Controls.Add(remapText, 0, 0);
        remapRow.Controls.Add(editRemaps, 1, 0);
        Span(general, remapRow, 5);
        Section(right, "General", general, first: true);

        var updates = new Card();
        var versionLabel = Lbl($"Version {_app.AppVersion}", Theme.Body, false, 0, Padding.Empty);
        versionLabel.Anchor = AnchorStyles.Left;
        _updateButton = MakeButton("Check for &updates", false, async (_, _) =>
        {
            if (_app.Updates.Available != null) await _app.InstallUpdate(); else await _app.CheckForUpdates();
        });
        updates.Controls.Add(versionLabel, 0, 0);
        updates.Controls.Add(_updateButton, 1, 0);
        _updateHint = Lbl("", Theme.Caption, true, Inner, new Padding(0, 8, 0, 0));
        Span(updates, _updateHint, 1);

        // ---- advanced: hidden until asked for ----
        var advLeft = Column();
        advLeft.Margin = new Padding(0, 0, 16, 0);
        var advRight = Column();

        // Run as administrator: Windows keeps normal programs away from elevated windows (UIPI), on both PCs.
        var admin = new Card();
        var adminTitle = new FlowLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, WrapContents = false, Margin = Padding.Empty, Anchor = AnchorStyles.Left };
        var shield = new PictureBox
        {
            Image = SystemIcons.GetStockIcon(StockIconId.Shield, StockIconOptions.SmallIcon).ToBitmap(),
            SizeMode = PictureBoxSizeMode.Zoom, Size = new Size(16, 16), Margin = new Padding(0, 3, 8, 0),
        };
        var adminLabel = Lbl("Run as administrator", Theme.Body, false, 0, Padding.Empty);
        adminTitle.Controls.Add(shield);
        adminTitle.Controls.Add(adminLabel);
        _admin.Anchor = AnchorStyles.Right;
        _admin.Margin = new Padding(8, 0, 0, 0);
        _admin.CheckedChanged += async (_, _) => await AdminToggled();
        admin.Controls.Add(adminTitle, 0, 0);
        admin.Controls.Add(_admin, 1, 0);
        Span(admin, Lbl("Lets Keywee control administrator windows (admin terminals, Task Manager). Windows asks once. " +
            "Turn it on on both PCs. The UAC prompt, lock screen and Ctrl+Alt+Del stay out of reach.",
            Theme.Caption, true, Inner, new Padding(0, 8, 0, 8)), 1);
        _adminStatus.Font = Theme.Caption;
        _adminStatus.MinimumSize = new Size(0, 24);
        _adminStatus.Anchor = AnchorStyles.Left;
        _elevate = MakeButton("Restart as a&dministrator", false, async (_, _) => await _app.RestartElevated());
        _elevate.Anchor = AnchorStyles.Left;
        _elevate.Margin = new Padding(12, 0, 0, 0);
        _adminStatus.Margin = new Padding(0, 4, 0, 4);
        var adminRow = new FlowLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, WrapContents = true, Margin = Padding.Empty, MaximumSize = new Size(Inner, 0) };
        adminRow.Controls.Add(_adminStatus);
        adminRow.Controls.Add(_elevate);
        Span(admin, adminRow, 2);
        _startupHint = Lbl("", Theme.Caption, true, Inner, new Padding(0, 8, 0, 0));
        Span(admin, _startupHint, 3);
        Section(advLeft, "Administrator", admin, first: true);

        // A computer that does not show up by itself (another subnet, a VPN): by address.
        var byAddress = new Card();
        _address.Anchor = AnchorStyles.Left | AnchorStyles.Right;
        _address.Box.Text = _app.Peer;
        _address.Box.PlaceholderText = "IP address or computer name";
        _address.Box.AccessibleName = "Other computer's address";
        _address.Box.Enter += (_, _) => AcceptButton = _connectAddress;
        _address.Box.Leave += (_, _) => AcceptButton = _connect;
        _connectAddress = MakeButton("Co&nnect", false, (_, _) => Connect());
        byAddress.Controls.Add(_address, 0, 0);
        byAddress.Controls.Add(_connectAddress, 1, 0);
        Section(advLeft, "Connect by address", byAddress,
            info: "For a computer that does not show up under Computers by itself, for example on another network or over a VPN. Connecting from either PC is enough, and it is remembered.");

        var perf = new Card();
        var rateLabel = Lbl("Mouse update rate", Theme.Body, false, 0, Padding.Empty);
        rateLabel.Anchor = AnchorStyles.Left;
        _rateValue = Lbl("", Theme.BodyStrong, false, 0, Padding.Empty);
        _rateValue.Anchor = AnchorStyles.Right;
        perf.Controls.Add(rateLabel, 0, 0);
        perf.Controls.Add(_rateValue, 1, 0);
        _rate.Anchor = AnchorStyles.Left | AnchorStyles.Right;
        _rate.Margin = new Padding(0, 4, 0, 0);
        _rate.Value = _app.MouseRateHz;
        _rate.ValueChanged += (_, _) => { _app.SetMouseRate(_rate.Value); _rateValue.Text = $"{_rate.Value} Hz"; };
        Span(perf, _rate, 1);
        var rateHint = Lbl("Higher = smoother, uses more Wi-Fi and CPU. Only matters on the PC you are controlling from.",
            Theme.Caption, true, Inner - 96, new Padding(0, 4, 0, 0));
        var reset = new LinkLabel { Text = "Reset to 200", AutoSize = true, Font = Theme.Caption, Margin = new Padding(8, 4, 0, 0), Anchor = AnchorStyles.Top | AnchorStyles.Right, LinkBehavior = LinkBehavior.HoverUnderline, TabStop = true };
        reset.LinkClicked += (_, _) => _rate.Value = MotionPump.DefaultHz;
        perf.Controls.Add(rateHint, 0, 2);
        perf.Controls.Add(reset, 1, 2);
        Section(advLeft, "Updates", updates);
        _advRight = advRight;
        Section(advRight, "Performance", perf);

        var taskbar = new Card();
        _middleClose.CheckedChanged += (_, _) => _app.SetMiddleClickCloses(_middleClose.Checked);
        Span(taskbar, ToggleRow("Middle-click closes apps", _middleClose, 0,
            "A middle click on an app in this PC's taskbar closes it, like Close window in its right-click menu, instead of opening it a second time. " +
            "An app with several windows on one button closes them all."), 0);
        Section(advRight, "Taskbar", taskbar);

        // Uninstall: one click shows what goes and what stays, a second (red) click does it.
        var remove = new Card();
        var removeLabel = Lbl("Remove Keywee from this PC", Theme.Body, false, 0, Padding.Empty);
        removeLabel.Anchor = AnchorStyles.Left;
        _uninstallButton = MakeButton("Uninstall...", false, (_, _) => ShowUninstallConfirm(true));
        remove.Controls.Add(removeLabel, 0, 0);
        remove.Controls.Add(_uninstallButton, 1, 0);
        _uninstallConfirm = Column();
        _uninstallConfirm.Margin = new Padding(0, 10, 0, 0);
        _uninstallConfirm.Anchor = AnchorStyles.Left | AnchorStyles.Right;
        _uninstallConfirm.Visible = false;
        _uninstallConfirm.Controls.Add(Lbl(
            "Removes Start with Windows, Keywee's firewall rules, your settings and pairings, and Keywee.exe itself, " +
            "then closes. Windows may ask for administrator permission. The phone app stays: remove it there.", Theme.Caption, true, Inner, Padding.Empty));
        var confirmRow = new FlowLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, WrapContents = false, Margin = new Padding(0, 10, 0, 0), Anchor = AnchorStyles.Right };
        _uninstallCancel = MakeButton("Cancel", false, (_, _) => ShowUninstallConfirm(false));
        _uninstallCancel.Margin = Padding.Empty;
        _uninstallGo = MakeButton("Remove Keywee", false, async (_, _) => await _app.Uninstall());
        _uninstallGo.Danger = true;
        _uninstallGo.AccessibleName = "Remove Keywee now";
        confirmRow.Controls.Add(_uninstallCancel);
        confirmRow.Controls.Add(_uninstallGo);
        _uninstallConfirm.Controls.Add(confirmRow);
        Span(remove, _uninstallConfirm, 1);
        Section(advRight, "Uninstall", remove);
        right.Controls.Add(_securitySection);
        PlaceSecurity();

        _advanced = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 2, Margin = Padding.Empty, Visible = false };
        _advanced.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        _advanced.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        _advanced.Controls.Add(advLeft, 0, 0);
        _advanced.Controls.Add(advRight, 1, 0);
        _advancedToggle = new LinkLabel { AutoSize = true, Font = Theme.Body, Margin = new Padding(0, 4, 0, 0), Anchor = AnchorStyles.Left, LinkBehavior = LinkBehavior.HoverUnderline, TabStop = true };
        _advancedToggle.LinkClicked += (_, _) => ShowAdvanced(!_advanced.Visible);
        // Updates live under Advanced, so a new version shows up here, next to the link, while it is closed.
        _updateBadge.Font = Theme.Caption;
        _updateBadge.MinimumSize = new Size(0, 24);
        _updateBadge.Anchor = AnchorStyles.Left;
        _updateBadge.Margin = new Padding(12, 0, 0, 0);
        _updateBadge.Cursor = Cursors.Hand;
        _updateBadge.Visible = false;
        _updateBadge.Click += (_, _) => ShowAdvanced(true);
        var advRow = new FlowLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, WrapContents = false, Margin = new Padding(2, 16, 0, 0) };
        advRow.Controls.Add(_advancedToggle);
        advRow.Controls.Add(_updateBadge);
        ShowAdvanced(_app.RunAsAdmin && !_app.IsElevated); // open when a restart as administrator is still waiting

        _root.Controls.Add(left, 0, 1);
        _root.Controls.Add(right, 1, 1);
        _root.Controls.Add(advRow, 0, 2);
        _root.SetColumnSpan(advRow, 2);
        _root.Controls.Add(_advanced, 0, 3);
        _root.SetColumnSpan(_advanced, 2);
        _root.SizeChanged += (_, _) => { if (_loaded) FitToContent(); }; // texts that grow or shrink later
        _scroller.Controls.Add(_root);
        Controls.Add(_scroller);
        AcceptButton = _connect;
        ResumeLayout(false);

        _timer.Tick += (_, _) => RefreshState();
        Theme.Changed += OnThemeChanged;
        FormClosed += (_, _) => { Theme.Changed -= OnThemeChanged; _timer.Dispose(); if (_recording) _app.CancelRecord(); };
        ApplyTheme();
        RefreshState();
    }

    // ---- building blocks ----

    static TableLayoutPanel Column()
    {
        var t = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 1, Margin = Padding.Empty, Anchor = AnchorStyles.Top | AnchorStyles.Left };
        t.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        return t;
    }

    static void Section(TableLayoutPanel column, string title, Card card, bool first = false, string? info = null)
    {
        column.Controls.Add(Labeled(title, info, Theme.Subtitle, new Padding(2, first ? 16 : 20, 0, 8)));
        card.MinimumSize = new Size(CardWidth, 0);
        card.MaximumSize = new Size(CardWidth, 0);
        card.Anchor = AnchorStyles.Left | AnchorStyles.Right;
        column.Controls.Add(card);
    }

    // A label, followed by an (i) with more to say when there is any (help lives there, not in caption paragraphs).
    internal static Control Labeled(string text, string? info, Font font, Padding margin)
    {
        var label = Lbl(text, font, false, 0, Padding.Empty);
        label.Anchor = AnchorStyles.Left;
        if (info == null) { label.Margin = margin; return label; }
        var row = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 2, RowCount = 1, Margin = margin, Anchor = AnchorStyles.Left };
        row.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        row.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        row.Controls.Add(label, 0, 0);
        row.Controls.Add(new InfoIcon { Info = info, AccessibleName = $"More about {text}" }, 1, 0);
        return row;
    }

    // A label on the left and a switch on the right, across the whole card.
    static TableLayoutPanel ToggleRow(string text, ToggleSwitch toggle, int top, string? info = null)
    {
        var row = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 2, Margin = new Padding(0, top, 0, 0), Anchor = AnchorStyles.Left | AnchorStyles.Right };
        row.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        row.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
        var label = Labeled(text, info, Theme.Body, Padding.Empty);
        toggle.Anchor = AnchorStyles.Right;
        toggle.Margin = new Padding(8, 0, 0, 0);
        row.Controls.Add(label, 0, 0);
        row.Controls.Add(toggle, 1, 0);
        return row;
    }

    static void AddCard(TableLayoutPanel column, Card card)
    {
        card.MinimumSize = new Size(CardWidth, 0);
        card.MaximumSize = new Size(CardWidth, 0);
        card.Anchor = AnchorStyles.Left | AnchorStyles.Right;
        column.Controls.Add(card);
    }

    static void Span(Card card, Control c, int row)
    {
        card.Controls.Add(c, 0, row);
        card.SetColumnSpan(c, 2);
    }

    internal static Label Lbl(string text, Font font, bool secondary, int maxWidth, Padding margin) => new()
    {
        Text = text, Font = font, AutoSize = true, Margin = margin, Tag = secondary ? "secondary" : null, UseMnemonic = false,
        MaximumSize = new Size(maxWidth, 0),
    };

    ModernButton MakeButton(string text, bool primary, EventHandler click)
    {
        var b = new ModernButton { Text = text, Primary = primary, Font = Theme.Body, Anchor = AnchorStyles.Right };
        b.Click += click;
        return b;
    }

    // ---- theme ----

    void OnThemeChanged()
    {
        if (IsHandleCreated && !IsDisposed) BeginInvoke(ApplyTheme);
    }

    void ApplyTheme()
    {
        var p = Theme.Current;
        BackColor = _scroller.BackColor = _root.BackColor = p.Window;
        PaintTree(_root, p.Window);
        _address.ApplyTheme();
        _pass.ApplyTheme();
        _peers.ApplyTheme();
        if (_scroller.IsHandleCreated) Native.SetWindowTheme(_scroller.Handle, p.Dark ? "DarkMode_Explorer" : "Explorer", null);
        Theme.ApplyChrome(this);
        Invalidate(true);
    }

    internal static void PaintTree(Control parent, Color back)
    {
        var p = Theme.Current;
        foreach (Control c in parent.Controls)
        {
            var bg = back;
            switch (c)
            {
                case Card: bg = p.Card; c.BackColor = back; break;
                case LinkLabel l: l.BackColor = back; l.LinkColor = l.ActiveLinkColor = p.Accent; l.VisitedLinkColor = p.Accent; break;
                case Label l: l.BackColor = back; l.ForeColor = (string?)l.Tag == "secondary" ? p.TextSecondary : p.Text; break;
                case TableLayoutPanel or FlowLayoutPanel: c.BackColor = back; break;
                default: c.BackColor = back; break;
            }
            PaintTree(c, bg);
        }
    }

    protected override void OnHandleCreated(EventArgs e)
    {
        base.OnHandleCreated(e);
        ApplyTheme();
    }

    protected override void OnLoad(EventArgs e)
    {
        base.OnLoad(e);
        _loaded = true;
        FitToContent();
        _timer.Start();
        if (_app.Updates.Available == null) _ = _app.CheckForUpdates(quiet: true); // fresh answer each time Settings opens
    }

    protected override void OnDpiChanged(DpiChangedEventArgs e)
    {
        base.OnDpiChanged(e);
        BeginInvoke(() => { ApplyTheme(); FitToContent(); });
    }

    // Sized to the content, so it only scrolls (vertically) when the screen is too short for it. Runs again whenever
    // the content changes size, and keeps the window on screen.
    void FitToContent()
    {
        var pref = _root.GetPreferredSize(Size.Empty);
        var area = Screen.FromControl(this).WorkingArea;
        int maxH = area.Height - (Height - ClientSize.Height) - 16;
        bool scroll = pref.Height > maxH;
        int w = pref.Width + (scroll ? SystemInformation.VerticalScrollBarWidth : 0);
        _scroller.AutoScroll = scroll;
        var size = new Size(Math.Min(w, area.Width - 16), Math.Min(pref.Height, maxH));
        if (ClientSize == size) return;
        ClientSize = size;
        if (Bottom > area.Bottom) Top = Math.Max(area.Top, area.Bottom - Height);
        if (Right > area.Right) Left = Math.Max(area.Left, area.Right - Width);
    }

    protected override bool ProcessCmdKey(ref Message msg, Keys keyData)
    {
        if (keyData == Keys.Escape && !_recording) { Close(); return true; }
        return base.ProcessCmdKey(ref msg, keyData);
    }

    // ---- behaviour ----

    void ShowUninstallConfirm(bool show)
    {
        _uninstallConfirm.Visible = show;
        _uninstallButton.Visible = !show;
        if (show) _uninstallCancel.Focus(); // so Enter does not remove it by accident
    }

    void ShowAdvanced(bool show)
    {
        _advanced.Visible = show;
        _advancedToggle.Text = show ? "Hide advanced settings \u25B4" : "Advanced settings \u25BE";
        RefreshBadge();
    }

    void RefreshBadge()
    {
        var up = _app.Updates;
        string? text = up.Installing ? $"Updating... {up.Percent}%" : up.Available is { } r ? $"Update available: {r.Version}" : null;
        _updateBadge.Visible = text != null && !_advanced.Visible;
        if (text != null && _updateBadge.Text != text) _updateBadge.Text = text;
        _updateBadge.Dot = Theme.Current.Accent;
    }

    void ToggleRecord()
    {
        if (_recording)
        {
            _app.CancelRecord();
            EndRecord();
            return;
        }
        _recording = true;
        _record.Text = "&Cancel";
        _hotkey.Text = "Press a key...";
        _app.BeginRecord(key =>
        {
            if (IsDisposed) return;
            if (key is Keys k) _app.SetHotkey(k);
            EndRecord();
        });
    }

    void EndRecord()
    {
        _recording = false;
        _record.Text = "&Record";
        RefreshState();
    }

    async void CopyLocal()
    {
        try { Clipboard.SetText(_localIp.Length > 0 ? _localIp : Environment.MachineName); } catch { return; }
        _copy.Text = "Copied";
        await Task.Delay(1500);
        if (!IsDisposed) _copy.Text = "C&opy address";
    }

    // Switching on asks first (every time); Cancel puts the switch back with no other effect.
    async Task AdminToggled()
    {
        bool on = _admin.Checked;
        if (on == _app.RunAsAdmin) return;
        _confirming = true;
        bool confirmed = !on || AdminWarningDialog.Confirm(this);
        _confirming = false;
        if (!confirmed)
        {
            _admin.SetSilently(false);
            return;
        }
        _admin.Enabled = false;
        await _app.SetRunAsAdmin(on); // may restart Keywee; this window then closes with the old copy
        if (IsDisposed) return;
        _admin.Enabled = true;
        RefreshState();
    }

    async void Apply()
    {
        _applying = true;
        RefreshState();
        var error = await _app.ApplyPassphrase(_pass.Box.Text);
        _applying = false;
        if (IsDisposed) return;
        if (error == null) _pass.Box.Text = _app.Passphrase;
        _applyError = error;
        RefreshState();
    }

    void Connect()
    {
        if (_address.Box.Text.Trim().Length == 0) { _address.Box.Focus(); return; }
        _app.ConnectTo(_address.Box.Text);
        RefreshState();
    }

    void ShowDeviceTab()
    {
        bool phones = _deviceTabs.Selected == 1;
        _computersCard.Visible = !phones;
        _phonesCard.Visible = phones;
    }

    void PlaceSecurity()
    {
        var target = _app.Passphrase.Length == 0 ? _right : _advRight;
        if (_securitySection.Parent == target) return;
        target.Controls.Add(_securitySection);
        target.Controls.SetChildIndex(_securitySection, 0);
        _security.Highlight = target == _right;
        _security.Invalidate();
    }

    // Connect, or Pair when the two do not share a passphrase yet.
    void ConnectSelected()
    {
        if (_peers.List.SelectedItem is not PeerItem p) { _peers.List.Focus(); return; }
        if (p.Connected) return;
        if (NeedsPairing(p)) { PairWith(p.Ip, p.Name, p.Port); return; }
        _address.Box.Text = p.Ip;
        _app.ConnectTo(p.Ip);
        RefreshState();
    }

    bool NeedsPairing(PeerItem p) =>
        _app.Passphrase.Length == 0 || p.NotPaired || (p.Ip == _app.Peer && _app.Security == SecurityState.Mismatch);

    async void PairWith(string address, string name, int port)
    {
        using (var d = PairDialog.Outgoing(name, address, port, _app.Phones.Count > 0))
        {
            if (d.ShowDialog(this) != DialogResult.OK || d.Secret is not { } secret) return;
            await _app.CompletePairing(address, secret);
        }
        if (IsDisposed) return;
        _address.Box.Text = address;
        RefreshState();
    }

    void EditRemaps()
    {
        using var f = new RemapForm(_app);
        f.ShowDialog(this);
        RefreshState();
    }

    void PairPhone()
    {
        if (_app.Passphrase.Length == 0) return;
        using var f = new PhonePairForm(_app.ComputerName, _app.LocalIps, _app.PhonePort, _app.Passphrase);
        f.ShowDialog(this);
    }

    public void RefreshState()
    {
        if (IsDisposed) return;
        _uninstallGo.Enabled = _uninstallCancel.Enabled = !_app.Uninstalling;
        _uninstallGo.Text = _app.Uninstalling ? "Removing..." : "Remove Keywee";
        // A passphrase changed elsewhere (Pair) shows here, unless the box holds the user's own edit.
        if (_app.Passphrase != _shownPass && Pairing.Normalize(_pass.Box.Text) == _shownPass) _pass.Box.Text = _app.Passphrase;
        _shownPass = _app.Passphrase;
        PlaceSecurity();
        _pairPhone.Enabled = _app.Passphrase.Length > 0;
        var key = TrayApp.KeyName(_app.Hotkey);
        if (!_recording) _hotkey.Text = key;
        var sec = _app.Security;
        var green = Color.FromArgb(0x2E, 0xA8, 0x4A);

        var (secText, secDot, secHint) = sec switch
        {
            SecurityState.NotPaired => ("No passphrase", Color.Gray, "Pair this computer with another one under Computers, or type the passphrase the other one uses and press Apply."),
            SecurityState.Applying => ("Applying...", Color.Gray, "Preparing the key."),
            SecurityState.Encrypted => ("Encrypted (AES-256-GCM)", green, "Only computers and phones with this passphrase can connect."),
            SecurityState.Mismatch => ("Passphrase mismatch", Color.DarkOrange, "The other computer uses another passphrase. Select it under Computers and press Pair."),
            SecurityState.OldPeer => ("Update needed", Color.DarkOrange, "The other computer runs an older Keywee. Update both."),
            SecurityState.NewerPeer => ("Update needed", Color.DarkOrange, "The other computer runs a newer Keywee. Update this one."),
            _ => ("Ready", Color.Gray, "Pair gives this passphrase to the other computer, or type it there by hand."),
        };
        bool dirty = Pairing.Normalize(_pass.Box.Text) != _app.Passphrase;
        _secStatus.Text = secText;
        _secStatus.Dot = secDot;
        _secHint.Text = _applyError ?? (dirty && !_applying ? (_pass.Box.Text.Length == 0 ? "Press Apply to remove the passphrase (this PC stops connecting)." : "Press Apply to use this passphrase.") : secHint);
        _apply.Enabled = dirty && !_applying;

        RefreshConnected(sec, key, green);
        _rateValue.Text = $"{_rate.Value} Hz";

        bool pending = _app.RunAsAdmin && !_app.IsElevated;
        if (!_confirming)
        {
            if (_admin.Enabled) _admin.SetSilently(_app.RunAsAdmin);
            _admin.Enabled = !_app.Relaunching;
        }
        (_adminStatus.Text, _adminStatus.Dot) = _app.Relaunching ? ("Restarting Keywee...", Color.Gray)
            : _app.IsElevated ? ("Running as administrator", Color.DodgerBlue)
            : pending ? ("Not running as administrator yet", Color.DarkOrange)
            : ("Not running as administrator", Color.Gray);
        _elevate.Visible = pending && !_app.Relaunching;
        _startup.SetSilently(_app.StartWithWindows);
        _flash.SetSilently(_app.FlashOnActive);
        _chime.SetSilently(_app.ChimeOnActive);
        _middleClose.SetSilently(_app.MiddleClickCloses);
        _startupHint.Text = !_app.StartWithWindows ? "Keywee is not started when you sign in."
            : _app.RunAsAdmin && _app.IsElevated ? "Starts as administrator when you sign in (scheduled task, no prompt)."
            : pending ? "Starts when you sign in, without administrator rights until you restart it as administrator."
            : "Starts when you sign in.";

        var up = _app.Updates;
        _updateButton.Text = up.Installing ? $"Updating... {up.Percent}%" : up.Checking ? "Checking..."
            : up.Available is { } r ? $"&Update to {r.Version}" : "Check for &updates";
        _updateButton.Primary = up.Available != null;
        _updateButton.Enabled = !up.Installing && !up.Checking && !_app.Relaunching;
        _updateButton.Invalidate();
        _updateHint.Text = up.Error ?? (up.Installing ? "Downloading from GitHub. Keywee restarts by itself."
            : up.Available is { } a ? $"Version {a.Version} is out. Keywee downloads it and restarts. Update both PCs."
            : up.UpToDate ? "You have the latest version."
            : "Updates come from the Keywee releases on GitHub.");
        RefreshBadge();

        var current = _app.Connected ? _app.PeerEndpoint : null;
        var myHint = _app.KeyHint;
        var items = _app.Peers.Select(p => new PeerItem(p.Id, p.Name, p.Address.ToString(), p.Address.ToString() == current, p.TcpPort,
            NotPaired: p.KeyHint != null && (p.KeyHint.Length == 0 || p.KeyHint != myHint))).ToList();
        _peers.SetItems(items, (_peers.List.SelectedItem as PeerItem)?.Id);
        var sel = _peers.List.SelectedItem as PeerItem;
        var connectText = sel != null && !sel.Connected && NeedsPairing(sel) ? "&Pair..." : "&Connect";
        if (_connect.Text != connectText) _connect.Text = connectText;
        _connect.Enabled = sel is { Connected: false };
    }

    // Connected: one row per computer or phone linked to this PC, with what it is doing.
    void RefreshConnected(SecurityState sec, string key, Color green)
    {
        var rows = new List<ConnRow>();
        string peer = _app.Peer.Trim();
        string peerName = _app.Peers.FirstOrDefault(p => p.Address.ToString() == peer)?.Name ?? peer;
        if (_app.Paused)
            rows.Add(new("Connections are off", "This computer does not connect to the other one until you turn them back on.", Color.Gray, "Turn &on", _app.Resume));
        else if (_app.Connected)
            rows.Add(new(_app.PeerLabel,
                _app.Forwarding ? $"Your keyboard and mouse control it. Press {key} to come back."
                : _app.RemoteControlling ? $"It is controlling this computer. Press {key} here to give control back."
                : $"Press {key} to control it.",
                _app.Forwarding ? Color.DarkOrange : _app.RemoteControlling ? Color.DodgerBlue : green,
                "&Disconnect", _app.Disconnect));
        else if (sec == SecurityState.Mismatch && peer.Length > 0)
            rows.Add(new(peerName, "Uses another passphrase. Pair the two to connect.", Color.DarkOrange, "&Pair...",
                () => PairWith(peer, peerName, _app.PhonePort - PhoneHub.PortOffset)));
        else if (sec is SecurityState.OldPeer or SecurityState.NewerPeer && peer.Length > 0)
            rows.Add(new(peerName, sec == SecurityState.OldPeer ? "Runs an older Keywee. Update it to connect." : "Runs a newer Keywee. Update this one to connect.",
                Color.DarkOrange, null, null));
        else if (peer.Length > 0 && sec != SecurityState.NotPaired)
            rows.Add(new(peerName, "Not connected. It connects by itself when Keywee runs on it.", Color.Gray, null, null));
        foreach (var ph in _app.Phones)
            rows.Add(new($"{ph.Name} ({ph.Address})", "Phone", green, null, null));

        var sig = string.Join("\n", rows.Select(r => $"{r.Title}|{r.Detail}|{r.Dot.ToArgb()}|{r.Button}"));
        if (sig == _connSig) return;
        _connSig = sig;
        _connList.SuspendLayout();
        foreach (Control c in _connList.Controls.Cast<Control>().ToList()) c.Dispose();
        _connList.Controls.Clear();
        _connList.RowStyles.Clear();
        if (rows.Count == 0)
        {
            var none = Lbl(sec == SecurityState.NotPaired ? "Nothing connected. Pair this computer with another one below."
                : "Nothing connected yet. Pick a computer or pair a phone below.", Theme.Body, true, Inner, new Padding(0, 4, 0, 4));
            _connList.Controls.Add(none, 0, 0);
            _connList.SetColumnSpan(none, 2);
        }
        // Each device: its name in a pill (with the button beside it, if any), then a line on what it is doing.
        for (int i = 0; i < rows.Count; i++)
        {
            var r = rows[i];
            int top = i == 0 ? 0 : 16;
            var pill = new Pill { Text = r.Title, Dot = r.Dot, Font = Theme.Body, Anchor = AnchorStyles.Left, Margin = new Padding(0, top, 0, 0) };
            _connList.Controls.Add(pill, 0, i * 2);
            if (r.Button != null && r.Click is { } click)
            {
                var b = MakeButton(r.Button, false, (_, _) => { click(); RefreshState(); });
                b.Anchor = AnchorStyles.Right;
                b.Margin = new Padding(8, top, 0, 0);
                _connList.Controls.Add(b, 1, i * 2);
            }
            var detail = Lbl(r.Detail, Theme.Caption, true, Inner, new Padding(2, 4, 0, 0));
            _connList.Controls.Add(detail, 0, i * 2 + 1);
            _connList.SetColumnSpan(detail, 2);
        }
        _connList.ResumeLayout();
        PaintTree(_connList, Theme.Current.Card);
    }
}
