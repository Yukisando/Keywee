using System.Runtime.InteropServices;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Keywee;

sealed class Config
{
    public string Peer { get; set; } = "";
    public int Port { get; set; } = 24800;
    public string Hotkey { get; set; } = "Scroll";
    public int MouseRateHz { get; set; } = MotionPump.DefaultHz;
    // DPAPI-protected (current Windows user) shared passphrase, base64. See Pairing.
    public string PassphraseProtected { get; set; } = "";
    // A plain "Passphrase" typed into the file by hand is read once, then saved protected instead.
    [JsonIgnore] public string PlainPassphrase { get; set; } = "";
    // Run as administrator (opt-in). See Elevation.
    public bool RunAsAdmin { get; set; }
    // Cues when this PC's screen becomes the one the keyboard and mouse drive. See ActiveCue.
    public bool FlashOnActive { get; set; } = true;
    public bool ChimeOnActive { get; set; } = true;
    // A middle click on a taskbar button closes the app instead of opening another copy. See TaskbarClose.
    public bool MiddleClickCloses { get; set; } = true;
    // Key remaps (Settings > General > Key remaps): a chord typed on this PC's keyboard becomes text or another chord.
    public List<Dictionary<string, string>> Remaps => Remap.WriteAll(RemapList);
    [JsonIgnore] public List<Remap> RemapList { get; set; } = [];
    // The version that last ran, to say "installed" / "updated" once.
    public string LastVersion { get; set; } = "";
    [JsonIgnore] public bool IsNew { get; private set; } // no config file yet: first run

    public static readonly string FilePath = Environment.GetEnvironmentVariable("KEYWEE_CONFIG") is { Length: > 0 } f ? f
        : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "Keywee", "config.json");
    static readonly JsonSerializerOptions Json = new() { WriteIndented = true };

    public static Config Load()
    {
        try
        {
            // Before 2.0 the app was ShareKM: carry its settings over once (the passphrase stays readable, see Pairing).
            var legacy = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "ShareKM", "config.json");
            if (!File.Exists(FilePath) && File.Exists(legacy) && Environment.GetEnvironmentVariable("KEYWEE_CONFIG") is not { Length: > 0 })
            {
                Directory.CreateDirectory(Path.GetDirectoryName(FilePath)!);
                File.Copy(legacy, FilePath);
            }
            if (File.Exists(FilePath)) return Parse(File.ReadAllText(FilePath));
        }
        catch { }
        var c = new Config { IsNew = !File.Exists(FilePath) };
        if (c.IsNew) c.Save();
        return c;
    }

    // Lenient: a missing, mistyped or out-of-range value falls back to its default instead of losing the whole file.
    public static Config Parse(string json)
    {
        var c = new Config();
        try
        {
            using var doc = JsonDocument.Parse(json, new JsonDocumentOptions { AllowTrailingCommas = true, CommentHandling = JsonCommentHandling.Skip });
            if (doc.RootElement.ValueKind != JsonValueKind.Object) return c;
            foreach (var p in doc.RootElement.EnumerateObject())
            {
                var v = p.Value;
                switch (p.Name.ToLowerInvariant())
                {
                    case "peer" when v.ValueKind == JsonValueKind.String: c.Peer = v.GetString()!; break;
                    case "hotkey" when v.ValueKind == JsonValueKind.String: c.Hotkey = v.GetString()!; break;
                    case "port" when Int(v) is > 0 and < 65536: c.Port = Int(v); break;
                    case "mouseratehz": c.MouseRateHz = MotionPump.Clamp(Int(v)); break;
                    case "passphraseprotected" when v.ValueKind == JsonValueKind.String: c.PassphraseProtected = v.GetString()!; break;
                    case "passphrase" when v.ValueKind == JsonValueKind.String: c.PlainPassphrase = v.GetString()!; break;
                    case "runasadmin": c.RunAsAdmin = Bool(v, c.RunAsAdmin); break;
                    case "flashonactive": c.FlashOnActive = Bool(v, c.FlashOnActive); break;
                    case "chimeonactive": c.ChimeOnActive = Bool(v, c.ChimeOnActive); break;
                    case "middleclickcloses": c.MiddleClickCloses = Bool(v, c.MiddleClickCloses); break;
                    case "remaps": c.RemapList = Remap.ReadAll(v); break;
                    case "lastversion" when v.ValueKind == JsonValueKind.String: c.LastVersion = v.GetString()!; break;
                }
            }
        }
        catch (JsonException) { }
        return c;
    }

    static int Int(JsonElement v) =>
        v.ValueKind == JsonValueKind.Number && v.TryGetDouble(out var d) && Math.Abs(d) < int.MaxValue ? (int)Math.Round(d)
        : v.ValueKind == JsonValueKind.String && int.TryParse(v.GetString(), out var i) ? i : 0;

    static bool Bool(JsonElement v, bool fallback) => v.ValueKind switch
    {
        JsonValueKind.True => true,
        JsonValueKind.False => false,
        JsonValueKind.String when bool.TryParse(v.GetString(), out var b) => b,
        JsonValueKind.Number => Int(v) != 0,
        _ => fallback,
    };

    public void Save()
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(FilePath)!);
            File.WriteAllText(FilePath, JsonSerializer.Serialize(this, Json));
        }
        catch { }
    }
}

// Hotkey rule, same on both PCs: if this PC is forwarding -> stop; if the other PC is controlling this one ->
// tell it to stop (release); otherwise start forwarding. So the hotkey on either keyboard always ends a session.
enum SecurityState { NotPaired, Applying, Waiting, Encrypted, Mismatch, OldPeer, NewerPeer }

sealed record UpdateInfo(Updater.Release? Available, bool Checking, bool Installing, int Percent, bool UpToDate, string? Error);

sealed class TrayApp : ApplicationContext, ISettingsHost
{
    const int VkEscape = 0x1B;

    readonly Config _cfg = Config.Load();
    readonly Link _link = new();
    readonly PhoneHub _phones = new();
    readonly Discovery _discovery = new();
    readonly PairService _pair = new();
    readonly NotifyIcon _icon;
    readonly ToolStripMenuItem _status, _switch, _connectTo, _autostart;
    readonly ClipWindow _clipWindow;
    readonly SynchronizationContext _ui;
    readonly Native.HookProc _kbProc, _mouseProc;
    readonly System.Windows.Forms.Timer _watchdog = new() { Interval = 100 };
    readonly Dictionary<Color, Icon> _icons = [];
    readonly HashSet<(ushort vk, ushort scan, bool ext)> _keysDown = [];
    readonly HashSet<int> _buttonsDown = [];
    bool _taskbarMiddle; // a middle press on the taskbar was taken: its release is ours too
    readonly MotionPump _motion;
    readonly ActiveCue _cue = new();
    readonly System.Windows.Forms.Timer _saveLater = new() { Interval = 600 };
    IntPtr _kbHook, _mouseHook;
    Keys _hotkey;
    int _hotkeyVk, _swallowUpVk;
    bool _forwarding, _remoteControlling, _hotkeyHeld, _connected;
    long _hotkeyAt, _mouseAt, _escSince;
    Native.POINT _lock;
    Action<Keys?>? _record;
    Action<Chord?>? _recordChord;
    // Key remaps: modifiers physically held (vk -> scan, extended), trigger keys swallowed until released, and Alt/Win
    // keys whose release needs a masking key first (else a lone Alt opens the menu bar, a lone Win the Start menu).
    readonly Dictionary<uint, (ushort scan, bool ext)> _modsDown = [];
    readonly HashSet<uint> _remapHeld = [], _maskOnRelease = [];
    const ushort VkMask = 0xE8; // unassigned: does nothing but break an Alt or Win "tap"
    // An Alt press held back from the app in front while an Alt remap may follow (apps such as WhatsApp act on Alt
    // itself, so releasing it before the remap's text is too late). Replayed if the next key is not a remap.
    readonly Dictionary<uint, (ushort scan, bool ext)> _heldBack = [];
    bool _heldBackUsed;
    SettingsForm? _settings;
    string? _lastError;
    readonly LinkedList<string> _recentClips = new(); // hashes of the last few entries seen, newest first

    public TrayApp(bool showSettings = false, bool relaunched = false)
    {
        _hotkey = Enum.TryParse<Keys>(_cfg.Hotkey, true, out var k) && (k & Keys.KeyCode) != Keys.None
            ? k & Keys.KeyCode : Keys.Scroll;
        _hotkeyVk = (int)_hotkey;
        _motion = new MotionPump(_link.SendMove) { RateHz = _cfg.MouseRateHz };
        _saveLater.Tick += (_, _) => { _saveLater.Stop(); _cfg.Save(); };

        var menu = new ContextMenuStrip();
        _status = new ToolStripMenuItem("Not connected") { Enabled = false };
        _switch = new ToolStripMenuItem("", null, (_, _) => OnHotkey());
        _connectTo = new ToolStripMenuItem("Connect to");
        _autostart = new ToolStripMenuItem("Start with Windows", null, async (_, _) => await SetStartWithWindows(!_autostart!.Checked));
        menu.Items.AddRange([
            _status, new ToolStripSeparator(), _switch, _connectTo,
            new ToolStripMenuItem("Settings...", null, (_, _) => ShowSettings()),
            _autostart, new ToolStripSeparator(),
            new ToolStripMenuItem("Exit", null, (_, _) => Quit()),
        ]);
        menu.Opening += (_, _) => FillConnectMenu();
        _icon = new NotifyIcon { ContextMenuStrip = menu, Visible = true };
        _icon.DoubleClick += (_, _) => ShowSettings();
        _icon.BalloonTipClicked += (_, _) => ShowSettings();
        Toast.AppIcon = size => Glyph.Render(size, Glyph.Blue);
        _ui = SynchronizationContext.Current ?? new WindowsFormsSynchronizationContext();

        _clipWindow = new ClipWindow(OnLocalClipboard);

        _kbProc = KeyboardHook;
        _mouseProc = MouseHook;
        InstallHooks();
        _watchdog.Tick += (_, _) => Watchdog();
        _watchdog.Start();

        _link.ConnectionChanged += up => _ui.Post(_ => OnConnection(up), null);
        _link.ClipboardReceived += text => _ui.Post(_ => OnRemoteClipboard(ClipItem.FromText(text), _link), null);
        _link.ImageReceived += png => _ui.Post(_ => OnRemoteClipboard(ClipItem.FromPng(png), _link), null);
        _phones.ClipboardReceived += (p, text) => _ui.Post(_ => OnRemoteClipboard(ClipItem.FromText(text), p), null);
        _phones.ImageReceived += (p, png) => _ui.Post(_ => OnRemoteClipboard(ClipItem.FromPng(png), p), null);
        _phones.PhonesChanged += () => _ui.Post(_ => OnPhonesChanged(), null);
        _phones.Error += msg => _ui.Post(_ => ShowError(msg), null);
        _link.Error += msg => _ui.Post(_ => ShowError(msg), null);
        _link.RemoteControlChanged += on => _ui.Post(_ => OnRemoteControl(on), null);
        _link.ReleaseRequested += () => _ui.Post(_ => OnReleaseRequested(), null);
        _link.IssueChanged += issue => _ui.Post(_ => OnIssue(issue), null);
        _discovery.Error += msg => _ui.Post(_ => ShowError(msg), null);

        bool unreadable = LoadPassphrase();
        // 2.4: no passphrase to invent. A fresh PC makes its own; pairing (PairService) then gives one PC the other's.
        if (_passphrase.Length == 0 && !unreadable)
        {
            _passphrase = Pairing.Generate();
            _cfg.PassphraseProtected = Pairing.Protect(_passphrase);
            _cfg.Save();
        }
        _pair.Ask = AskPair;
        _pair.Secret = () => OnUi(async () => { if (_passphrase.Length == 0) await ApplyPassphrase(Pairing.Generate()); return _passphrase; });
        _pair.Error += msg => _ui.Post(_ => ShowError(msg), null);
        UpdateUi();
        // KEYWEE_LISTEN (like KEYWEE_CONFIG): bind to one address only, e.g. 127.0.0.1 for local trials.
        var bind = System.Net.IPAddress.TryParse(Environment.GetEnvironmentVariable("KEYWEE_LISTEN"), out var ip) ? ip : null;
        _link.Start(_cfg.Port, _cfg.Peer, listenOn: bind);
        _discovery.Start(_cfg.Port, bind: bind);
        _phones.Start(_cfg.Port, bind);
        _pair.Start(_cfg.Port, bind);
        if (_passphrase.Length > 0) _ = UseKey(_passphrase);

        var welcome = Welcome();
        bool warned = true;
        if (_kbHook == IntPtr.Zero || _mouseHook == IntPtr.Zero)
            Balloon("Keywee", "Could not install the keyboard/mouse hooks; switching will not work.", ToolTipIcon.Error);
        else if (_passphrase.Length == 0)
        {
            Balloon("Pair this computer again", "The saved passphrase could not be read on this PC. Open Settings to pair it again.");
            showSettings = true;
        }
        else if (_cfg.RunAsAdmin && !Elevation.IsElevated && !relaunched)
            Balloon("Not running as administrator", "Administrator mode is on, but Keywee started without it. Open Settings to restart it as administrator.");
        else
        {
            warned = false;
            if (string.IsNullOrWhiteSpace(_cfg.Peer) && welcome == null)
                Balloon("Keywee is running", "Double-click the tray icon to pick the other computer.");
        }
        if (welcome != null && !warned) _ = ShowWelcome(welcome.Value);
        _ = InitAutostart();
        _ = UpdateLoop();
        if (showSettings) ShowSettings();
    }

    // ---- welcome and update cards ----

    // First run of this version: "installed" on a fresh PC, "updated" after an update. Remembered, so it shows once.
    bool? Welcome()
    {
        var current = Updater.Current;
        bool? updated = _cfg.IsNew ? false
            : !Version.TryParse(_cfg.LastVersion, out var last) || last < current ? true
            : null;
        if (_cfg.LastVersion != current.ToString())
        {
            _cfg.LastVersion = current.ToString();
            _cfg.Save();
        }
        return updated;
    }

    static Bitmap CardIcon() => Glyph.Render((int)(88 * Toast.ScaleAt()), Glyph.Blue);

    async Task ShowWelcome(bool updated)
    {
        await Task.Delay(600); // let the tray icon settle first
        var v = Updater.Current.ToString(3);
        using var icon = CardIcon();
        if (updated)
            Toast.Show("Keywee updated!", $"Version {v}  ·  Click to see what's new", new ToastOptions
            {
                Picture = icon,
                Click = () => Updater.OpenUrl($"https://github.com/{Updater.Repo}/releases/tag/v{v}"),
                RightClick = ShowSettings,
            });
        else
            Toast.Show("Keywee installed!", "Click to pick the other computer", new ToastOptions { Picture = icon, Click = ShowSettings });
    }

    // A new release: click the card to update now (Keywee downloads it and restarts), right-click to open Settings.
    void ShowUpdateAvailable(Updater.Release r)
    {
        using var icon = CardIcon();
        Toast.Show("Update available!", $"Keywee {r.Version.ToString(3)}  ·  Click to update now", new ToastOptions
        {
            Picture = icon,
            Click = () =>
            {
                Toast.Show("Updating Keywee...", "It restarts by itself in a moment. Update the other PC too.", new ToastOptions { RightClick = ShowSettings });
                _ = InstallUpdate();
            },
            RightClick = ShowSettings,
            ShowMs = 12000,
        });
    }

    // ---- updates ----

    Updater.Release? _update;
    Version? _announced;
    bool _checking, _installing, _upToDate;
    int _updatePercent;
    string? _updateError;

    public string AppVersion => Updater.Current.ToString();
    public UpdateInfo Updates => new(_update, _checking, _installing, _updatePercent, _upToDate, _updateError);

    // Cleans up after the previous update, then checks quietly at start and once a day.
    async Task UpdateLoop()
    {
        await Task.Delay(TimeSpan.FromSeconds(5));
        Updater.CleanUp();
        while (true)
        {
            await CheckForUpdates(quiet: true);
            await Task.Delay(TimeSpan.FromHours(24));
        }
    }

    // Quiet checks only announce a new version (once) and keep network errors to themselves.
    public async Task CheckForUpdates(bool quiet = false)
    {
        if (_checking || _installing) return;
        _checking = true;
        _updateError = null;
        UpdateUi();
        try
        {
            var r = await Updater.Latest();
            _update = r != null && r.Version > Updater.Current ? r : null;
            _upToDate = _update == null;
            if (_update != null && quiet && _announced != _update.Version)
            {
                _announced = _update.Version;
                ShowUpdateAvailable(_update);
            }
        }
        catch (Exception e)
        {
            if (!quiet) _updateError = "Could not check for updates: " + e.Message;
        }
        finally
        {
            _checking = false;
            UpdateUi();
        }
    }

    // Downloads the new exe, swaps it in and restarts at the same elevation. On failure this copy keeps running.
    public async Task InstallUpdate()
    {
        if (_update is not { } r || _installing || _relaunching) return;
        _installing = true;
        _updatePercent = 0;
        _updateError = null;
        UpdateUi();
        var progress = new Progress<double>(p => { _updatePercent = (int)(p * 100); _settings?.RefreshState(); });
        var err = await Task.Run(() => Updater.Install(r, progress)) ?? Updater.StartNew();
        if (err == null)
        {
            Quit(); // the new copy is waiting for our single-instance lock
            return;
        }
        _installing = false;
        _updateError = err;
        UpdateUi();
        ShowError(err); // also when Settings is closed (the update can start from the card)
    }

    // ---- administrator mode and startup ----

    bool _autostartOn, _relaunching;

    // An elevated copy puts "Start with Windows" on the right mechanism (task when administrator mode is on).
    async Task InitAutostart()
    {
        await Task.Run(Autostart.MigrateLegacy);
        await Task.Run(Autostart.RepairMoved);
        _autostartOn = await Task.Run(Autostart.IsEnabled);
        if (_autostartOn && Elevation.IsElevated)
        {
            var err = await Task.Run(() => Autostart.Apply(Autostart.Plan(true, _cfg.RunAsAdmin), true));
            if (err != null) ShowError(err);
        }
        UpdateUi();
    }

    public bool IsElevated => Elevation.IsElevated;

    bool _uninstalling;
    public bool Uninstalling => _uninstalling;

    public async Task Uninstall()
    {
        if (_uninstalling) return;
        _uninstalling = true;
        UpdateUi();
        var (result, err) = await Task.Run(Uninstaller.RemoveAdminParts);
        if (result != Uninstaller.Result.Done)
        {
            _uninstalling = false;
            UpdateUi();
            if (result == Uninstaller.Result.Cancelled) Balloon("Uninstall cancelled", "Nothing was removed.");
            else ShowError(err!);
            return;
        }
        _saveLater.Stop(); // Quit must not write the settings back
        err = Uninstaller.RemoveUserParts();
        if (err != null) ShowError(err);
        Quit();
    }
    public bool RunAsAdmin => _cfg.RunAsAdmin;
    public bool StartWithWindows => _autostartOn;
    public bool Relaunching => _relaunching;

    public async Task SetStartWithWindows(bool on)
    {
        var mech = Autostart.Plan(on, _cfg.RunAsAdmin && Elevation.IsElevated);
        var err = await Task.Run(() => Autostart.Apply(mech, Elevation.IsElevated));
        _autostartOn = await Task.Run(Autostart.IsEnabled);
        UpdateUi();
        if (err != null) ShowError(err);
    }

    // Called after the user confirmed the warning (turning on). Restarts Keywee at the other elevation level
    // when needed; on any failure this copy keeps running and the setting is put back.
    public async Task SetRunAsAdmin(bool on)
    {
        if (_relaunching) return;
        _cfg.RunAsAdmin = on;
        _cfg.Save();
        UpdateUi();
        if (on == Elevation.IsElevated)
        {
            if (_autostartOn && on) await SetStartWithWindows(true); // already elevated: Run entry -> task
            return;
        }
        if (!on && _autostartOn) await SetStartWithWindows(true); // still elevated: task -> Run entry, while we can
        await Relaunch(elevated: on);
    }

    // Administrator mode is saved as on, but this copy is not elevated.
    public Task RestartElevated() => _relaunching || Elevation.IsElevated ? Task.CompletedTask : Relaunch(elevated: true);

    async Task Relaunch(bool elevated)
    {
        _relaunching = true;
        UpdateUi();
        try
        {
            var (result, error) = await Task.Run(() => elevated ? Elevation.StartElevated() : Elevation.StartUnelevated());
            if (result == Elevation.StartResult.Started && await Elevation.WaitForOtherInstance(8000))
            {
                Quit(); // the new copy is waiting for our single-instance lock
                return;
            }
            Elevation.ClearMarker();
            if (elevated)
            {
                _cfg.RunAsAdmin = false;
                _cfg.Save();
            }
            if (result == Elevation.StartResult.Cancelled)
                Balloon("Administrator mode not turned on", "Windows did not get permission, so Keywee keeps running normally.");
            else
                Balloon("Keywee could not restart", (error ?? "The new copy did not start.") + " This copy keeps running.", ToolTipIcon.Warning);
        }
        finally
        {
            _relaunching = false;
            UpdateUi();
        }
    }

    // ---- pairing ----

    string _passphrase = "";
    bool _deriving;

    // Returns true when a stored passphrase exists but cannot be decrypted (another Windows user or PC).
    bool LoadPassphrase()
    {
        if (_cfg.PlainPassphrase.Length > 0)
        {
            _passphrase = Pairing.Normalize(_cfg.PlainPassphrase);
            _cfg.PassphraseProtected = _passphrase.Length > 0 ? Pairing.Protect(_passphrase) : "";
            _cfg.PlainPassphrase = "";
            _cfg.Save();
            return false;
        }
        _passphrase = Pairing.Unprotect(_cfg.PassphraseProtected) ?? "";
        return _passphrase.Length == 0 && _cfg.PassphraseProtected.Length > 0;
    }

    async Task UseKey(string passphrase)
    {
        _deriving = true;
        UpdateUi();
        var key = await Task.Run(() => Pairing.DeriveMaster(passphrase)); // PBKDF2, ~0.5 s
        if (passphrase != _passphrase) return; // superseded by a newer Apply
        _deriving = false;
        _link.SetKey(key);
        _phones.SetKey(key);
        _discovery.KeyHint = Discovery.Hint(key);
        UpdateUi();
    }

    public string KeyHint => _discovery.KeyHint;

    Task<T> OnUi<T>(Func<Task<T>> work)
    {
        var tcs = new TaskCompletionSource<T>(TaskCreationOptions.RunContinuationsAsynchronously);
        _ui.Post(async _ =>
        {
            try { tcs.TrySetResult(await work()); }
            catch (Exception e) { tcs.TrySetException(e); }
        }, null);
        return tcs.Task;
    }

    // Another PC asks to pair (PairService): the user compares the code and says yes or no.
    Task<bool> AskPair(string name, string ip, string code, CancellationToken ct)
    {
        var tcs = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        _ui.Post(_ =>
        {
            var d = PairDialog.Incoming(name, ip, code);
            var reg = ct.Register(() => _ui.Post(_ => { if (!d.IsDisposed) d.Close(); }, null));
            d.FormClosed += (_, _) => { reg.Dispose(); tcs.TrySetResult(d.Accepted && !ct.IsCancellationRequested); d.Dispose(); };
            d.Show();
            d.Activate();
        }, null);
        return tcs.Task;
    }

    // After a successful pairing from Settings: take the other PC's passphrase and connect to it.
    public async Task CompletePairing(string address, string secret)
    {
        if (Pairing.Normalize(secret) != _passphrase) await ApplyPassphrase(secret);
        ConnectTo(address);
        Balloon("Paired", "The two computers now share a passphrase and connect by themselves.");
    }

    public string Passphrase => _passphrase;

    public SecurityState Security =>
        _passphrase.Length == 0 ? SecurityState.NotPaired
        : _deriving ? SecurityState.Applying
        : _link.Connected ? SecurityState.Encrypted
        : _link.Issue switch
        {
            LinkIssue.Mismatch => SecurityState.Mismatch,
            LinkIssue.OldPeer => SecurityState.OldPeer,
            LinkIssue.NewerPeer => SecurityState.NewerPeer,
            _ => SecurityState.Waiting,
        };

    // Saves (protected) and re-keys: the current link drops and reconnects with the new key. Empty = unpair.
    public async Task<string?> ApplyPassphrase(string text)
    {
        var p = Pairing.Normalize(text);
        if (p.Length > 0 && p.Length < Pairing.MinLength)
            return $"Use at least {Pairing.MinLength} characters (Generate makes a strong one).";
        StopForwarding(false, cue: false);
        _passphrase = p;
        _cfg.PassphraseProtected = p.Length > 0 ? Pairing.Protect(p) : "";
        _cfg.Save();
        _lastError = null;
        if (p.Length == 0)
        {
            _deriving = false;
            _link.SetKey(null);
            _phones.SetKey(null);
            _discovery.KeyHint = "";
            UpdateUi();
            return null;
        }
        await UseKey(p);
        return null;
    }

    void OnIssue(LinkIssue issue)
    {
        UpdateUi();
        switch (issue)
        {
            case LinkIssue.Mismatch:
                Balloon("Passphrase mismatch", "Passphrase does not match (or the other PC is not Keywee).", ToolTipIcon.Warning); break;
            case LinkIssue.OldPeer:
                Balloon("Update needed", "The other PC runs an older Keywee. Update both PCs.", ToolTipIcon.Warning); break;
            case LinkIssue.NewerPeer:
                Balloon("Update needed", "The other PC runs a newer Keywee. Update this PC.", ToolTipIcon.Warning); break;
        }
    }

    public string ComputerName => Environment.MachineName;
    public IReadOnlyList<string> LocalIps => [.. Discovery.LocalAddresses().Select(a => a.Ip.ToString())];

    // ---- used by the settings window ----

    public Keys Hotkey => _hotkey;
    public bool Connected => _link.Connected;
    public bool Paused => _link.Paused;
    public bool Forwarding => _forwarding;
    public bool RemoteControlling => _remoteControlling;
    public string Peer => _cfg.Peer;
    public string? PeerEndpoint => _link.PeerEndpoint;
    public IReadOnlyList<Discovery.Peer> Peers => _discovery.Peers;
    public string Status => StatusText();

    public int MouseRateHz => _motion.RateHz;

    public bool MiddleClickCloses => _cfg.MiddleClickCloses;

    public void SetMiddleClickCloses(bool on)
    {
        _cfg.MiddleClickCloses = on;
        _cfg.Save();
    }

    public bool FlashOnActive => _cfg.FlashOnActive;
    public bool ChimeOnActive => _cfg.ChimeOnActive;

    // Turning one on shows it once, so the choice can be judged right away.
    public void SetActiveCues(bool flash, bool chime)
    {
        bool newFlash = flash && !_cfg.FlashOnActive, newChime = chime && !_cfg.ChimeOnActive;
        _cfg.FlashOnActive = flash;
        _cfg.ChimeOnActive = chime;
        _cfg.Save();
        if (newFlash || newChime) _cue.Show(LocalColor, newFlash, newChime);
    }

    static readonly Color LocalColor = Color.FromArgb(0x2E, 0xA8, 0x4A), RemoteColor = Color.DodgerBlue;

    // This PC's screen is now the one being driven (by its own keyboard: green, by the other PC's: blue, like the tray).
    void CueActive(bool remote) => _cue.Show(remote ? RemoteColor : LocalColor, _cfg.FlashOnActive, _cfg.ChimeOnActive);

    // Applies at once (the sender reads the rate every period); the file write is debounced while a slider drags.
    public void SetMouseRate(int hz)
    {
        _motion.RateHz = hz;
        _cfg.MouseRateHz = _motion.RateHz;
        _saveLater.Stop();
        _saveLater.Start();
    }

    public void SetHotkey(Keys key)
    {
        _hotkey = key;
        _hotkeyVk = (int)key;
        _hotkeyHeld = false;
        _cfg.Hotkey = key.ToString();
        _cfg.Save();
        UpdateUi();
    }

    // The next physical key press goes to done (null = Esc, cancelled) instead of doing anything else.
    public void BeginRecord(Action<Keys?> done) { _recordChord = null; _record = done; }
    public void CancelRecord() { _record = null; _recordChord = null; }
    // Same, with the modifiers held with it (Esc alone cancels).
    public void BeginRecordChord(Action<Chord?> done) { _record = null; _recordChord = done; }

    public IReadOnlyList<Remap> Remaps => _cfg.RemapList;

    public void SetRemaps(IReadOnlyList<Remap> remaps)
    {
        _cfg.RemapList = [.. remaps];
        _cfg.Save();
    }

    public void ConnectTo(string address)
    {
        address = address.Trim();
        if (address.Length == 0) return;
        _cfg.Peer = address;
        _cfg.Save();
        bool same = _link.Connected && _link.PeerEndpoint == address;
        _link.SetPaused(false);
        if (!same) _link.SetPeer(address);
        UpdateUi();
    }

    public void Disconnect()
    {
        StopForwarding(false, cue: false);
        _link.SetPaused(true);
        UpdateUi();
    }

    public void Resume()
    {
        _link.SetPaused(false);
        UpdateUi();
    }

    public static string KeyName(Keys k) => k switch
    {
        Keys.Scroll => "Scroll Lock",
        Keys.Capital => "Caps Lock",
        Keys.NumLock => "Num Lock",
        Keys.Snapshot => "Print Screen",
        Keys.Next => "Page Down",
        Keys.Prior => "Page Up",
        Keys.Return => "Enter",
        _ => k.ToString(),
    };

    // ---- switching ----

    void OnHotkey()
    {
        if (_forwarding) StopForwarding(true);
        else if (_remoteControlling)
        {
            _link.SendRelease();
            _remoteControlling = false;
            UpdateUi();
            Balloon("Control returned", "The other computer's keyboard and mouse control it again.");
        }
        else if (_link.Connected) StartForwarding();
        else Balloon("Keywee", "Not connected to the other computer", ToolTipIcon.Warning);
    }

    void StartForwarding()
    {
        // Windows calls the newest low-level hook first. Apps started after Keywee (PowerToys, Logi Options...)
        // would otherwise see Win+ shortcuts first and act on them here; re-hooking puts Keywee back in front.
        InstallHooks();
        Native.GetCursorPos(out _lock);
        _forwarding = true;
        _mouseAt = Environment.TickCount64;
        _escSince = 0;
        _motion.Start();
        _link.SendForwarding(true);
        UpdateUi();
        Balloon("Controlling the other computer", $"Press {KeyName(_hotkey)} on either keyboard to come back (or hold Esc 3 s).");
    }

    void StopForwarding(bool notify, bool cue = true)
    {
        if (!_forwarding) return;
        _motion.Stop(); // sends any pending movement before the releases below
        foreach (var (vk, scan, ext) in _keysDown) _link.SendKey(vk, scan, ext, true);
        foreach (var b in _buttonsDown) _link.SendButton(b, false);
        _keysDown.Clear();
        _buttonsDown.Clear();
        _forwarding = false;
        _escSince = 0;
        _link.SendForwarding(false);
        UpdateUi();
        if (cue) CueActive(remote: false);
        if (notify) Balloon("Controlling this computer", $"Press {KeyName(_hotkey)} to switch again.");
    }

    void OnRemoteControl(bool on)
    {
        if (on) StopForwarding(false, cue: false); // only one side controls at a time
        if (on == _remoteControlling) return;
        _remoteControlling = on;
        UpdateUi();
        if (on) CueActive(remote: true);
        if (on) Balloon("Controlled by the other computer", $"Press {KeyName(_hotkey)} here to give control back.");
    }

    void OnReleaseRequested()
    {
        if (!_forwarding) return;
        StopForwarding(false);
        Balloon("Controlling this computer", "The hotkey was pressed on the other computer.");
    }

    void OnConnection(bool up)
    {
        if (up == _connected) { UpdateUi(); return; }
        _connected = up;
        if (!up)
        {
            StopForwarding(false);
            _remoteControlling = false;
        }
        UpdateUi();
        if (up) Balloon("Connected (encrypted)", $"Linked with {PeerLabel}. Press {KeyName(_hotkey)} to switch.");
        else Balloon("Disconnected", "Lost the link to the other computer.", ToolTipIcon.Warning);
    }

    // ---- hooks (run on the UI thread; must return fast) ----

    void InstallHooks()
    {
        if (_kbHook != IntPtr.Zero) Native.UnhookWindowsHookEx(_kbHook);
        if (_mouseHook != IntPtr.Zero) Native.UnhookWindowsHookEx(_mouseHook);
        var mod = Native.GetModuleHandle(null);
        _kbHook = Native.SetWindowsHookEx(Native.WH_KEYBOARD_LL, _kbProc, mod, 0);
        _mouseHook = Native.SetWindowsHookEx(Native.WH_MOUSE_LL, _mouseProc, mod, 0);
    }

    // Windows silently removes a low-level hook that once took too long. Detect that and recover:
    // - the hotkey is physically down but the keyboard hook did not see it -> reinstall, stop forwarding;
    // - while forwarding, the cursor left the lock point and the mouse hook is silent -> reinstall;
    // - Esc held 3 s while forwarding -> stop forwarding (failsafe that does not depend on the hotkey).
    void Watchdog()
    {
        long now = Environment.TickCount64;
        if (_record == null && Native.GetAsyncKeyState(_hotkeyVk) < 0 && now - _hotkeyAt > 1000)
        {
            _hotkeyAt = now;
            InstallHooks();
            StopForwarding(false);
            Balloon("Keywee", "The keyboard hook was lost and has been reinstalled. Controlling this computer.", ToolTipIcon.Warning);
            return;
        }
        if (!_forwarding) return;
        if (_escSince != 0 && now - _escSince > 3000)
        {
            StopForwarding(false);
            Balloon("Controlling this computer", "Esc was held for 3 seconds.");
            return;
        }
        if (now - _mouseAt > 1000 && Native.GetCursorPos(out var p) && (p.x != _lock.x || p.y != _lock.y))
        {
            _mouseAt = now;
            InstallHooks();
            Native.SetCursorPos(_lock.x, _lock.y);
            if (_mouseHook == IntPtr.Zero) StopForwarding(true);
        }
    }

    static bool IsModifier(uint vk) => vk is 0x10 or 0x11 or 0x12 or >= 0xA0 and <= 0xA5 or 0x5B or 0x5C;

    IntPtr KeyboardHook(int code, IntPtr wParam, IntPtr lParam)
    {
        if (code >= 0)
        {
            var k = Marshal.PtrToStructure<Native.KBDLLHOOKSTRUCT>(lParam);
            if ((k.flags & Native.LLKHF_INJECTED) == 0)
            {
                int msg = (int)wParam;
                bool down = msg == Native.WM_KEYDOWN || msg == Native.WM_SYSKEYDOWN;
                bool modifier = IsModifier(k.vkCode);
                if (modifier)
                {
                    if (down)
                    {
                        bool repeat = _modsDown.ContainsKey(k.vkCode);
                        var info = ((ushort)k.scanCode, (k.flags & Native.LLKHF_EXTENDED) != 0);
                        _modsDown[k.vkCode] = info;
                        if (_heldBack.ContainsKey(k.vkCode)) return 1; // its auto-repeat
                        if (!repeat && !_forwarding)
                        {
                            if (IsAlt(k.vkCode) && _heldBack.Count == 0 && AltRemapMayFollow()
                                && (Elevation.IsElevated || !Native.ForegroundIsElevated()))
                            {
                                _heldBack[k.vkCode] = info;
                                _heldBackUsed = false;
                                return 1;
                            }
                            // Ctrl or Shift joins a held Alt: keep holding only if a remap can still match.
                            if (_heldBack.Count > 0 && !AltRemapMayFollow())
                            {
                                ReplayHeldBack(new Native.InputBatch()).Key((ushort)k.vkCode, info.Item1, info.Item2, false).Send();
                                return 1;
                            }
                        }
                    }
                    else
                    {
                        _modsDown.Remove(k.vkCode);
                        if (_heldBack.Remove(k.vkCode, out var hb))
                        {
                            // Never reached the app: nothing to release. A plain Alt tap is replayed (menu bar as usual).
                            _maskOnRelease.Remove(k.vkCode);
                            if (!_heldBackUsed && !_forwarding)
                                new Native.InputBatch().Key((ushort)k.vkCode, hb.scan, hb.ext, false).Key((ushort)k.vkCode, hb.scan, hb.ext, true).Send();
                            return 1;
                        }
                        if (_maskOnRelease.Remove(k.vkCode))
                        {
                            if (!_forwarding)
                            {
                                new Native.InputBatch().Vk(VkMask, false).Vk(VkMask, true)
                                    .Key((ushort)k.vkCode, (ushort)k.scanCode, (k.flags & Native.LLKHF_EXTENDED) != 0, true).Send();
                                return 1;
                            }
                            _motion.Flush();
                            _link.SendKey(VkMask, 0, false, false);
                            _link.SendKey(VkMask, 0, false, true);
                        }
                    }
                }
                if (_recordChord != null && down && !modifier)
                {
                    var done = _recordChord;
                    _recordChord = null;
                    _swallowUpVk = (int)k.vkCode;
                    var mods = HeldMods();
                    Chord? chord = k.vkCode == VkEscape && mods == Keys.None ? null : new Chord(mods, (Keys)k.vkCode);
                    MaskHeld();
                    _ui.Post(_ => done(chord), null);
                    return 1;
                }
                if (_record != null && down && !IsModifier(k.vkCode))
                {
                    var done = _record;
                    _record = null;
                    _swallowUpVk = (int)k.vkCode;
                    Keys? key = k.vkCode == VkEscape ? null : (Keys)k.vkCode;
                    _ui.Post(_ => done(key), null);
                    return 1;
                }
                if (_swallowUpVk != 0 && k.vkCode == _swallowUpVk)
                {
                    if (!down) _swallowUpVk = 0;
                    return 1;
                }
                if (_record == null && k.vkCode == _hotkeyVk)
                {
                    long now = Environment.TickCount64;
                    if (down)
                    {
                        // Held repeats arrive every ~30 ms; a gap > 500 ms means a new press even if a key-up was missed.
                        if (!_hotkeyHeld || now - _hotkeyAt > 500) _ui.Post(_ => OnHotkey(), null);
                        _hotkeyHeld = true;
                    }
                    else _hotkeyHeld = false;
                    _hotkeyAt = now;
                    return 1;
                }
                if (!modifier && _record == null && _recordChord == null)
                {
                    if (down && FindRemap(k.vkCode) is { } remap)
                    {
                        FireRemap(remap);
                        _remapHeld.Add(k.vkCode);
                        return 1;
                    }
                    if (!down && _remapHeld.Remove(k.vkCode)) return 1;
                    if (down && _heldBack.Count > 0)
                    {
                        if (_forwarding) _heldBack.Clear(); // switched while holding Alt: it never reached either PC
                        else
                        {
                            // Not a remap: the app gets Alt, then this key, in that order (Alt+Tab, Alt+F4...).
                            ReplayHeldBack(new Native.InputBatch()).Key((ushort)k.vkCode, (ushort)k.scanCode, (k.flags & Native.LLKHF_EXTENDED) != 0, false).Send();
                            return 1;
                        }
                    }
                }
                if (_forwarding)
                {
                    if (k.vkCode == VkEscape)
                        _escSince = down ? (_escSince == 0 ? Environment.TickCount64 : _escSince) : 0;
                    var key = ((ushort)k.vkCode, (ushort)k.scanCode, (k.flags & Native.LLKHF_EXTENDED) != 0);
                    if (down) _keysDown.Add(key);
                    else if (!_keysDown.Remove(key)) goto pass; // pressed before switching: release it here
                    _motion.Flush();
                    _link.SendKey(key.Item1, key.Item2, key.Item3, !down);
                    return 1;
                }
            }
        }
    pass:
        return Native.CallNextHookEx(_kbHook, code, wParam, lParam);
    }

    // ---- key remaps ----

    Keys HeldMods()
    {
        Keys m = Keys.None;
        foreach (var vk in _modsDown.Keys)
            m |= vk switch
            {
                0xA0 or 0xA1 or 0x10 => Keys.Shift,
                0xA2 or 0xA3 or 0x11 => Keys.Control,
                0xA4 or 0xA5 or 0x12 => Keys.Alt,
                _ => Keys.LWin,
            };
        return m;
    }

    Remap? FindRemap(uint vk)
    {
        if (_cfg.RemapList.Count == 0) return null;
        // A key-up can go missing (Win+L, a lost hook): on this PC, Windows' own key state says what is really down.
        if (!_forwarding)
            foreach (var m in _modsDown.Keys.ToList())
                if (!_heldBack.ContainsKey(m) && Native.GetAsyncKeyState((int)m) >= 0) _modsDown.Remove(m); // held back: Windows never saw it
        var mods = HeldMods();
        foreach (var r in _cfg.RemapList)
            if ((uint)r.From.Key == vk && r.From.Mods == mods) return r;
        return null;
    }

    // Held Alt and Win keys get a masking key before their release, so letting go of them does not open a menu.
    // A held-back Alt needs none: it is just not replayed.
    void MaskHeld()
    {
        if (_heldBack.Count > 0) _heldBackUsed = true;
        foreach (var vk in _modsDown.Keys)
            if (vk is 0xA4 or 0xA5 or 0x12 or 0x5B or 0x5C && !_heldBack.ContainsKey(vk)) _maskOnRelease.Add(vk);
    }

    static bool IsAlt(uint vk) => vk is 0xA4 or 0xA5 or 0x12;

    // Alt is down and some remap starts with the modifiers held so far.
    bool AltRemapMayFollow()
    {
        var mods = HeldMods();
        if (!mods.HasFlag(Keys.Alt)) return false;
        foreach (var r in _cfg.RemapList)
            if ((r.From.Mods & mods) == mods) return true;
        return false;
    }

    // Presses the held-back Alt for real (before whatever the batch sends next).
    Native.InputBatch ReplayHeldBack(Native.InputBatch b)
    {
        foreach (var (vk, (scan, ext)) in _heldBack) b.Key((ushort)vk, scan, ext, false);
        _heldBack.Clear();
        return b;
    }

    // Lets go of the held modifiers, types the remap's output, then presses them again (so Alt+Right, Alt+Right
    // keeps working while Alt stays down). On the PC being controlled when forwarding, on this one otherwise.
    void FireRemap(Remap r)
    {
        var held = _modsDown.Where(m => !_heldBack.ContainsKey(m.Key)).ToList(); // a held-back Alt never reached the app
        bool mask = held.Any(h => h.Key is 0xA4 or 0xA5 or 0x12 or 0x5B or 0x5C);
        var outKeys = new List<(ushort vk, bool up)>();
        if (r.To is { } to)
        {
            var mods = new List<ushort>();
            if (to.Mods.HasFlag(Keys.Control)) mods.Add(0xA2);
            if (to.Mods.HasFlag(Keys.Shift)) mods.Add(0xA0);
            if (to.Mods.HasFlag(Keys.Alt)) mods.Add(0xA4);
            if (to.Mods.HasFlag(Keys.LWin)) mods.Add(0x5B);
            foreach (var m in mods) outKeys.Add((m, false));
            outKeys.Add(((ushort)to.Key, false));
            outKeys.Add(((ushort)to.Key, true));
            for (int i = mods.Count - 1; i >= 0; i--) outKeys.Add((mods[i], true));
        }
        if (_forwarding)
        {
            _motion.Flush();
            if (mask) { _link.SendKey(VkMask, 0, false, false); _link.SendKey(VkMask, 0, false, true); }
            foreach (var (vk, (scan, ext)) in held) _link.SendKey((ushort)vk, scan, ext, true);
            if (r.Text != null) _link.SendText(r.Text);
            foreach (var (vk, up) in outKeys) _link.SendKey(vk, Native.ScanOf(vk), Native.IsExtended(vk), up);
            foreach (var (vk, (scan, ext)) in held) _link.SendKey((ushort)vk, scan, ext, false);
        }
        else
        {
            var b = new Native.InputBatch();
            if (mask) b.Vk(VkMask, false).Vk(VkMask, true);
            foreach (var (vk, (scan, ext)) in held) b.Key((ushort)vk, scan, ext, true);
            if (r.Text != null) b.Text(r.Text);
            foreach (var (vk, up) in outKeys) b.Vk(vk, up);
            foreach (var (vk, (scan, ext)) in held) b.Key((ushort)vk, scan, ext, false);
            b.Send();
        }
        if (mask) MaskHeld();
    }

    IntPtr MouseHook(int code, IntPtr wParam, IntPtr lParam)
    {
        if (code >= 0 && !_forwarding && _heldBack.Count > 0 && (int)wParam is Native.WM_LBUTTONDOWN or Native.WM_RBUTTONDOWN
            or Native.WM_MBUTTONDOWN or Native.WM_XBUTTONDOWN or Native.WM_MOUSEWHEEL or Native.WM_MOUSEHWHEEL
            && (Marshal.PtrToStructure<Native.MSLLHOOKSTRUCT>(lParam).flags & Native.LLMHF_INJECTED) == 0)
        {
            // Alt+click, Alt+wheel: the app needs the held-back Alt first, and this event after it.
            var ev = Marshal.PtrToStructure<Native.MSLLHOOKSTRUCT>(lParam);
            ReplayHeldBack(new Native.InputBatch()).Send();
            switch ((int)wParam)
            {
                case Native.WM_LBUTTONDOWN: Native.InjectButton(0, true); break;
                case Native.WM_RBUTTONDOWN: Native.InjectButton(1, true); break;
                case Native.WM_MBUTTONDOWN: Native.InjectButton(2, true); break;
                case Native.WM_XBUTTONDOWN: Native.InjectButton((ev.mouseData >> 16) == 1 ? 3 : 4, true); break;
                default: Native.InjectWheel((short)(ev.mouseData >> 16), (int)wParam == Native.WM_MOUSEHWHEEL); break;
            }
            return 1;
        }
        // Clicks injected by the other PC or a phone count too: they are clicks on this PC's taskbar.
        if (code >= 0 && (int)wParam is Native.WM_MBUTTONDOWN or Native.WM_MBUTTONUP && (_taskbarMiddle || _cfg.MiddleClickCloses))
        {
            var ev = Marshal.PtrToStructure<Native.MSLLHOOKSTRUCT>(lParam);
            if (ev.extra != Native.ReplayMark)
            {
                bool press = (int)wParam == Native.WM_MBUTTONDOWN, injected = (ev.flags & Native.LLMHF_INJECTED) != 0;
                if (press) _taskbarMiddle = false; // a release can go missing
                if (press && (!_forwarding || injected) && TaskbarClose.IsTaskbar(ev.pt))
                {
                    _taskbarMiddle = true;
                    return 1;
                }
                if (!press && _taskbarMiddle)
                {
                    _taskbarMiddle = false;
                    if (TaskbarClose.IsTaskbar(ev.pt)) TaskbarClose.MiddleClick(ev.pt); // dragged off it: cancelled
                    return 1;
                }
            }
        }
        if (code < 0 || !_forwarding) return Native.CallNextHookEx(_mouseHook, code, wParam, lParam);
        _mouseAt = Environment.TickCount64;
        var m = Marshal.PtrToStructure<Native.MSLLHOOKSTRUCT>(lParam);
        if ((m.flags & Native.LLMHF_INJECTED) != 0) return Native.CallNextHookEx(_mouseHook, code, wParam, lParam);

        int msg = (int)wParam;
        switch (msg)
        {
            case Native.WM_MOUSEMOVE:
                int dx = m.pt.x - _lock.x, dy = m.pt.y - _lock.y;
                if (dx != 0 || dy != 0) _motion.Add(dx, dy);
                Native.SetCursorPos(_lock.x, _lock.y);
                break;
            case Native.WM_MOUSEWHEEL:
            case Native.WM_MOUSEHWHEEL:
                _motion.Flush();
                _link.SendWheel((short)(m.mouseData >> 16), msg == Native.WM_MOUSEHWHEEL);
                break;
            default:
                int id = msg switch
                {
                    Native.WM_LBUTTONDOWN or Native.WM_LBUTTONUP => 0,
                    Native.WM_RBUTTONDOWN or Native.WM_RBUTTONUP => 1,
                    Native.WM_MBUTTONDOWN or Native.WM_MBUTTONUP => 2,
                    Native.WM_XBUTTONDOWN or Native.WM_XBUTTONUP => (m.mouseData >> 16) == 1 ? 3 : 4,
                    _ => -1,
                };
                if (id < 0) break;
                bool down = msg is Native.WM_LBUTTONDOWN or Native.WM_RBUTTONDOWN or Native.WM_MBUTTONDOWN or Native.WM_XBUTTONDOWN;
                if (down) _buttonsDown.Add(id);
                else if (!_buttonsDown.Remove(id)) return Native.CallNextHookEx(_mouseHook, code, wParam, lParam);
                _motion.Flush();
                _link.SendButton(id, down);
                break;
        }
        return 1;
    }

    // ---- clipboard ----

    // Something was copied on this PC: send it to the other PC and to the phones.
    async void OnLocalClipboard()
    {
        var item = await ClipItem.Read();
        if (item != null) Share(item, source: null);
    }

    // From the other PC or a phone: put it on this PC's clipboard and pass it on to everyone else (so a phone linked
    // to one PC still reaches the other). Entries already seen are dropped, which also stops echoes.
    async void OnRemoteClipboard(ClipItem item, object source)
    {
        if (!Share(item, source)) return;
        if (await item.Write() is { } stored) Remember(stored.Hash);
    }

    bool Share(ClipItem item, object? source)
    {
        if (_recentClips.Contains(item.Hash)) return false;
        Remember(item.Hash);
        if (source != _link)
        {
            if (item.Text != null) _link.SendClipboard(item.Text);
            else if (item.ForPeer(Link.PeerSendLimit - 64) is { } png) _link.SendImage(png);
        }
        var except = source as PhoneHub.Phone;
        if (item.Text != null) _phones.SendClipboard(item.Text, except);
        else if (item.Png != null) _phones.SendImage(item.Png, except);
        return true;
    }

    void Remember(string hash)
    {
        if (_recentClips.Contains(hash)) return;
        _recentClips.AddFirst(hash);
        while (_recentClips.Count > 8) _recentClips.RemoveLast();
    }

    // ---- phones ----

    int _phoneCount;

    public IReadOnlyList<PhoneHub.Phone> Phones => _phones.Phones;
    public int PhonePort => _cfg.Port + PhoneHub.PortOffset;

    void OnPhonesChanged()
    {
        var list = _phones.Phones;
        if (list.Count > _phoneCount) Balloon("Phone connected", $"{list[^1].Name} can now use this PC's mouse, keyboard and clipboard.");
        _phoneCount = list.Count;
        UpdateUi();
    }

    // ---- tray ----

    public string PeerLabel
    {
        get
        {
            var ip = _link.PeerEndpoint;
            var name = _discovery.Peers.FirstOrDefault(p => p.Address.ToString() == ip)?.Name;
            return name == null ? ip ?? "?" : $"{name} ({ip})";
        }
    }

    string StatusText() => Security switch
    {
        SecurityState.NotPaired => "Set a passphrase to connect",
        _ when _link.Paused => "Disconnected",
        SecurityState.Applying => "Applying the passphrase",
        SecurityState.Mismatch => "Passphrase mismatch",
        SecurityState.OldPeer or SecurityState.NewerPeer => "Update Keywee on both PCs",
        _ when !_link.Connected => "Not connected",
        _ when _forwarding => $"Controlling {PeerLabel}, encrypted",
        _ when _remoteControlling => $"Controlled by {PeerLabel}, encrypted",
        _ => $"Connected to {PeerLabel}, encrypted",
    };

    void UpdateUi()
    {
        var status = StatusText();
        _status.Text = status;
        _switch.Text = _forwarding ? $"Switch back to this computer ({KeyName(_hotkey)})"
            : _remoteControlling ? $"Give control back ({KeyName(_hotkey)})"
            : $"Switch to other computer ({KeyName(_hotkey)})";
        var color = !_link.Connected ? Color.Gray
            : _forwarding ? Color.DarkOrange
            : _remoteControlling ? Color.DodgerBlue
            : Color.FromArgb(0x2E, 0xA8, 0x4A);
        _icon.Icon = DotIcon(color);
        var tip = (Elevation.IsElevated ? "Keywee (administrator): " : "Keywee: ") + status;
        _autostart.Checked = _autostartOn;
        _icon.Text = tip.Length > 63 ? tip[..63] : tip;
        _settings?.RefreshState();
    }

    void FillConnectMenu()
    {
        _connectTo.DropDownItems.Clear();
        var current = _link.Connected ? _link.PeerEndpoint : null;
        foreach (var p in _discovery.Peers)
        {
            var ip = p.Address.ToString();
            _connectTo.DropDownItems.Add(new ToolStripMenuItem($"{p.Name} ({ip})", null, (_, _) => ConnectTo(ip))
                { Checked = ip == current });
        }
        if (_connectTo.DropDownItems.Count == 0)
            _connectTo.DropDownItems.Add(new ToolStripMenuItem("(no other computers found)") { Enabled = false });
    }

    void ShowSettings()
    {
        if (_settings == null || _settings.IsDisposed)
        {
            _settings = new SettingsForm(this);
            _settings.FormClosed += (_, _) => { CancelRecord(); _settings = null; };
        }
        _settings.Show();
        _settings.Activate();
    }

    // App glyph tinted per state, drawn at the tray's real size so it stays crisp.
    Icon DotIcon(Color c)
    {
        if (_icons.TryGetValue(c, out var icon)) return icon;
        using var bmp = Glyph.Render(Math.Max(16, SystemInformation.SmallIconSize.Width), c);
        return _icons[c] = Icon.FromHandle(bmp.GetHicon());
    }

    public static Icon AppIcon()
    {
        using var s = typeof(TrayApp).Assembly.GetManifestResourceStream("Keywee.ico");
        return s != null ? new Icon(s) : SystemIcons.Application;
    }

    // Every notification is a Keywee toast (same look as Settings); a click opens Settings.
    void Balloon(string title, string text, ToolTipIcon kind = ToolTipIcon.Info) =>
        Toast.Show(title, text, new ToastOptions
        {
            Kind = kind switch { ToolTipIcon.Error => ToastKind.Error, ToolTipIcon.Warning => ToastKind.Warning, _ => ToastKind.Info },
            Click = ShowSettings,
        });

    void ShowError(string msg)
    {
        if (msg == _lastError) return;
        _lastError = msg;
        Balloon("Keywee", msg, ToolTipIcon.Error);
    }

    public void Quit()
    {
        StopForwarding(false, cue: false);
        if (_remoteControlling) _link.SendRelease();
        _watchdog.Stop();
        if (_saveLater.Enabled) _cfg.Save();
        _link.SetPaused(true); // closes the listener and the link before the next copy starts
        if (_kbHook != IntPtr.Zero) Native.UnhookWindowsHookEx(_kbHook);
        if (_mouseHook != IntPtr.Zero) Native.UnhookWindowsHookEx(_mouseHook);
        _kbHook = _mouseHook = IntPtr.Zero;
        _settings?.Close();
        _clipWindow.Dispose();
        _cue.Dispose();
        _icon.Visible = false;
        _icon.Dispose();
        ExitThread();
    }

    // Message-only window that receives WM_CLIPBOARDUPDATE.
    sealed class ClipWindow : NativeWindow, IDisposable
    {
        readonly Action _changed;

        public ClipWindow(Action changed)
        {
            _changed = changed;
            CreateHandle(new CreateParams { Parent = new IntPtr(-3) }); // HWND_MESSAGE
            Native.AddClipboardFormatListener(Handle);
        }

        protected override void WndProc(ref Message m)
        {
            if (m.Msg == Native.WM_CLIPBOARDUPDATE) _changed();
            base.WndProc(ref m);
        }

        public void Dispose()
        {
            if (Handle == IntPtr.Zero) return;
            Native.RemoveClipboardFormatListener(Handle);
            DestroyHandle();
        }
    }
}
