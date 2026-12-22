<img src="Assets/icon.png" width="96" alt="" align="right">

# Keywee

A tiny tray app that shares one keyboard and mouse between two Windows PCs on the same network,
plus the clipboard (text and pictures) in both directions. Press one hotkey to switch which PC you
control. No install, no account, no PowerToys: one `.exe`.

**New in 2.0: your Android phone joins in.** The Keywee app turns the phone into a touchpad and
keyboard for your PCs, and shares the clipboard with them: copy on the PC, paste on the phone, and
the other way around (text and pictures).

Keywee was called **ShareKM** until 1.5. PCs running ShareKM update to Keywee by themselves and keep
their settings and passphrase.

> **Mac version coming soon.** A macOS version that works with the Windows one (control a Mac from a PC
> and the other way around) is planned. It is not available yet.

## Download

Get `Keywee.exe` from the [latest release](https://github.com/Yukisando/Keywee/releases/latest)
and copy it to both PCs. It is a single self-contained file (no .NET install needed).

The exe is not code-signed, so Windows SmartScreen may say "Windows protected your PC" the first
time: click **More info**, then **Run anyway**. The source is all in this repo if you prefer to
build it yourself (see below).

## Setup

1. Copy `Keywee.exe` to both PCs and run it on both. It lives in the tray.
2. The first time, Windows Firewall asks about network access: allow it on **private** networks.
   Keywee uses TCP ports 24800 (the link) and 24803 (pairing) and UDP port 24801 (finding the other PC). If you
   dismissed the prompt, allow `Keywee.exe` inbound on private networks in Windows Defender Firewall.
3. **Pair the two PCs.** On the new PC, open **Settings** (double-click the tray icon). The other PC shows up under
   **Computers** within a few seconds, marked *Not paired*: pick it and press **Pair**. Both screens show the same
   6-digit code; check it and press **Pair** on the other PC. The new PC takes the other one's passphrase and connects.
   Pair once; after that they find each other by themselves.
4. Already paired? Pick the computer and press **Connect**, or use the tray menu: **Connect to >**.
   Connecting from one side is enough, and the choice is remembered for next time.
5. When the icon turns green the two are connected and the computer is listed under **Connected**.

Each PC makes its own random passphrase the first time; Pair is how two PCs come to share one without anyone typing it.
To pair by hand instead (or with a PC on Keywee 2.3 or older), open **Advanced settings > Passphrase** on both PCs and
enter the same passphrase there, then press **Apply**.

Tray icon: grey = not connected, green = connected and controlling this PC,
orange = this PC's keyboard and mouse go to the other PC, blue = the other PC is controlling this one.

## Use

- **Scroll Lock** (default) is the hotkey, and it does the same thing on either keyboard:
  - on the PC that is forwarding: come back to this PC;
  - on the PC being controlled: give control back to the other PC;
  - otherwise: start controlling the other PC.

  The hotkey key is always taken by Keywee (so the Scroll Lock light no longer toggles).
- **Failsafes**, in case you are ever stuck controlling the other PC:
  - hold **Esc for 3 seconds**: you are back on this PC (the other PC also gets that Esc press);
  - if Windows has dropped Keywee's keyboard hook, pressing the hotkey is noticed anyway: Keywee
    reinstalls the hook and gives you this PC back. A dropped mouse hook is reinstalled too;
  - if the connection drops, forwarding stops at once.
- Shortcuts with the Windows key go to the other PC too. Keywee re-installs its keyboard hook each
  time you switch, so apps started after it (PowerToys, Logi Options, ...) cannot catch them first.
  Win+L and Ctrl+Alt+Del always stay on the PC they are pressed on (Windows does not let any app take them).
- To change the hotkey, open Settings, press **Record** and then the key you want (Pause, F-keys,
  Insert, ...). Esc cancels. It applies at once. Ctrl, Shift, Alt and Windows keys can't be used.
- **Which PC is active?** When the keyboard and mouse switch to a PC, its screen edges glow briefly
  (green: its own keyboard, blue: the other PC's) and it plays a soft low sound. Turn either off in
  Settings > General.
- Copy text or a picture on either PC and paste it on the other (and on your phone, see below). This works whichever
  PC you are controlling.
- **Mouse update rate** (Settings > Advanced settings > Performance) sets how often pointer movement is sent to the
  other PC while you control it: 60 to 1000 Hz, default 200 Hz. Movement in between is added up
  and sent in one message; clicks, wheel and keys always go out after the movement before them.
  Higher is smoother but uses more Wi-Fi and CPU. It only matters on the PC you are controlling
  from, and it applies at once.
- **Disconnect** (next to the computer under **Connected**) drops the link and stops this PC accepting it until you
  press **Turn on** or restart Keywee.
- **Middle-click closes apps** (Settings > Advanced settings > Taskbar, on by default): a middle click on a running app in
  this PC's taskbar closes it, like **Close window** in its right-click menu, instead of opening a second instance.
  If one button stands for several windows, they all close (apps still ask about unsaved work). Pinned apps that are
  not running open as usual. Closing apps that run as administrator needs **Run as administrator** (below).
- **Start with Windows** (tray menu, or Settings > General) starts Keywee when you sign in.

## Your phone (Android)

1. Get `keywee.apk` from the [latest release](https://github.com/Yukisando/Keywee/releases/latest) on the phone
   and open it (Android asks once to allow installing apps from your browser). Settings > Phones > **Get the Android
   app** opens the app's page.
2. On the PC, open Settings and press **Pair a phone** (under Phones). A QR code appears.
3. In the app, tap **Add a computer** and scan it. Done: the phone connects whenever it is on the same Wi-Fi.
   No camera? Choose **Type it** and enter the PC's address (Settings > This computer) and the passphrase
   (Settings > Advanced settings > Passphrase > Show).
   Pair each PC the same way; the phone keeps a link to all of them.

On the phone:

- **Touchpad:** glide to move, tap to click, two-finger tap to right-click, two fingers to scroll,
  double-tap and hold then move to drag. Left and Right buttons below it can also be held.
- **Type** opens the phone's keyboard: what you type appears on the PC (any language, emoji too).
  **Keys** adds Esc, Tab, arrows, Home/End, Delete, media keys, and Ctrl/Alt/Shift/Win (tap one, then a key:
  Ctrl then C copies).
- With several PCs, tap one at the top to drive it.
- **Clipboard:** what you copy on a PC lands on the phone by itself, even with Keywee in the background
  (its notification keeps the link up; Settings > Hide the notification turns it off, the link keeps running).
  Android lets only the keyboard in use read the phone's clipboard in the background, so with the **Keywee
  keyboard** (Swiss French QWERTZ; Settings > Keywee keyboard) everything you copy on the phone goes to your PCs
  by itself, and its top row holds your last copies, one tap to paste. While you type a word, that row offers
  words to finish it (the arrow before them brings the copies back). Hold Space for your shortcuts, Settings and a
  button that opens Keywee. Without it, phone copies are sent as soon
  as you open Keywee, or with one tap: **Send clipboard** in Keywee's notification, the **Send clipboard**
  quick-settings tile, or **Share > Keywee** from any app (pictures too). It reaches every connected PC.
- **Updates:** Settings > Check. Keywee downloads the new version from GitHub and installs it (Android asks the
  first time).

Phones use TCP port 24802 on the PC (the PC's port + 2) and the same passphrase and encryption as the PCs.

### Run as administrator

Windows does not let a normal program see or type into windows that run as administrator (admin
terminals, Task Manager, installers): while one of them is in front, Keywee can neither read your
keyboard and mouse there (on the PC you control from) nor type into it (on the other PC). Turn on
**Run as administrator** in Settings > Advanced settings **on both PCs** to fix this.

- Turning it on shows a warning first (see [Security](#security)): an elevated Keywee lets anyone
  with your passphrase, or malware on a paired PC, type into admin windows. Use it only on a network
  you trust, and only when you need it.
- Windows then asks for permission once (UAC), and Keywee restarts as administrator. If you say
  No, nothing changes. Turning it off restarts Keywee normally.
- With **Start with Windows** on, administrator mode uses a scheduled task named "Keywee"
  (at sign-in, highest privileges, allowed on battery, no time limit) instead of the normal startup
  entry, so it starts elevated without a prompt each time. Turning administrator mode off goes back
  to the normal startup entry and removes the task.
- If administrator mode is on but Keywee was started normally, it does not ask again by itself:
  Settings shows "Not running as administrator yet" with a **Restart as administrator** button.
- Even as administrator it cannot control the UAC prompt itself, the lock or sign-in screen, or
  Ctrl+Alt+Del. That would need a signed system service, which Keywee is not.

The Settings window follows the Windows light or dark theme (and switches live when you change
it), uses your Windows accent colour, and can be used with the keyboard (Tab, Enter, Esc, and the
underlined Alt shortcuts).

### Updates

Settings > Advanced settings > Updates shows your version. Keywee checks GitHub for a newer release a few seconds after
it starts, once a day and each time Settings opens. A new version shows an **Update available!** card (click it to
update right away, right-click it to open Settings) and an **Update available** badge next to Advanced settings.
**Check for updates** asks right away; **Update to x.y.z** downloads `Keywee.exe` from the
[latest release](https://github.com/Yukisando/Keywee/releases/latest) as `Keywee.exe.new`, checks its SHA-256
against the digest GitHub publishes, starts it and quits. The new copy waits for the old one to close, copies itself
over `Keywee.exe` and starts it (as administrator if it was). The first start of a new version shows a **Keywee
updated!** card (click: what's new). Keywee needs write access to the folder the exe is in. Update both PCs.

Notifications (connected, switching, warnings) are small Keywee cards in the corner of the screen, in the same look
as Settings; click one to open Settings. The (i) next to a section or option explains it.

The only thing Keywee sends to GitHub is the request for the latest release (with a `Keywee/x.y.z`
user agent).

## Move or uninstall

**Moving `Keywee.exe`** is fine: quit it from the tray, move it, start it from its new place. Your settings and
pairings stay (they live in `%APPDATA%`). If **Start with Windows** was on, the new copy points it at its new place by
itself (in administrator mode, the next time it runs as administrator). Windows asks once more to let it on the
network, because firewall rules are made per exe path.

**Uninstall**: Settings > Advanced settings > Uninstall > **Uninstall...**, then **Remove Keywee**. It removes the
Start with Windows entry and administrator task, the firewall rules for this exe (and for old `keywee.exe` /
`sharekm.exe` copies that no longer exist), `%APPDATA%\Keywee` (and `%APPDATA%\ShareKM`), and `Keywee.exe` itself
with any `.new` / `.old` update leftovers, then closes. When the task or firewall rules exist, Windows asks once for
administrator permission; saying no removes nothing. The phone app is uninstalled from the phone.

## Config

`%APPDATA%\Keywee\config.json`, created on first run:

```json
{ "Peer": "", "Port": 24800, "Hotkey": "Scroll", "MouseRateHz": 200, "PassphraseProtected": "AQAAANCM...", "RunAsAdmin": false }
```

`Peer` is the computer this PC dials (set by Connect). `Hotkey` is a .NET `Keys` name (for
example `Scroll`, `Pause`, `F12`). Both PCs must use the same `Port`. `MouseRateHz` is the mouse
update rate (60 to 1000; a missing or invalid value means 200). `PassphraseProtected` is the
shared passphrase encrypted with Windows DPAPI for your Windows user, so it can only be read by your
account on this PC. Keywee makes one the first time; Pair or Advanced settings change it. If you write a plain `"Passphrase": "..."` into the file
instead, Keywee reads it once and replaces it with the protected form. `RunAsAdmin` is the
administrator mode (`true` or `false`; anything else means `false`); change it in Settings so the
restart and the startup task are handled. Restart Keywee after editing the file by hand.

## Security

- **Pairing:** only a PC or phone that knows the same passphrase can connect. The phone's QR code contains the
  passphrase, so don't show it to anyone else; the phone keeps only the key derived from it. On every connection both PCs
  prove they know it without sending it: the passphrase is stretched with PBKDF2-HMAC-SHA256
  (600,000 rounds), fresh session keys come from HKDF-SHA256 and random values from both sides, and
  each side checks the other's HMAC-SHA256 proof.
- **Pairing two PCs (2.4):** Pair runs an ECDH (P-256) exchange on TCP 24803 with a commitment, and both PCs show a
  6-digit code derived from it. Only when the code matches and you press Pair on the other PC does it send its
  passphrase, encrypted with AES-256-GCM under the exchanged key. A machine in the middle would show different codes.
  Discovery beacons carry an 8-byte hint derived from the key (as hard to reverse as the passphrase itself), so Settings
  can tell paired computers apart.
- **Encryption:** after that, everything on the link (keystrokes, mouse, clipboard, control
  messages) is encrypted and checked with AES-256-GCM. A frame that was changed, replayed, dropped
  or reordered ends the connection.
- **Not protected:** the discovery broadcasts on UDP 24801 are plain text and contain the computer
  name and port, so others on the network can see that Keywee runs. Which PCs talk to each other,
  and when, is also visible.
- **Choose a strong passphrase:** someone who records a handshake on your network, or tricks your
  PC into connecting to theirs, can try to guess the passphrase offline. Generate makes an 80-bit
  random one, which cannot be guessed; short or common passphrases can.
- Failed attempts are slowed down: a PC that keeps failing is refused for a while, and Keywee
  only retries every 10 seconds after a mismatch.
- **1.1 cannot connect to 1.0.** Update both PCs. Keywee tells you when the other PC runs an older
  version.
- **Administrator mode raises the stakes:** with [Run as administrator](#run-as-administrator) on,
  whoever has your passphrase (or controls a paired PC) can also type into admin windows on this
  PC. Turn it on only when you need it.

## Limitations

- **Security depends on the passphrase.** Anyone who has it, or controls one of the paired PCs, can
  type and click on the other one and read what you copy. Keep the firewall rules limited to
  private networks. See [Security](#security) above.
- Windows that run as administrator need [Run as administrator](#run-as-administrator) on
  both PCs. The UAC prompt itself and the lock or sign-in screen cannot be controlled at all.
- Ctrl+Alt+Del cannot be forwarded. It always goes to the PC the keyboard is plugged into.
- Clipboard sharing covers text (up to about 1 million characters) and pictures, not files. A picture over 4 MB
  goes to a PC on ShareKM 1.x as a JPEG, or not at all; Keywee PCs and phones take pictures up to 24 MB.
- Mouse movement is sent as relative motion, so pointer speed and acceleration depend on both PCs'
  mouse settings.
- Discovery only works on the same subnet. Networks that block broadcasts (some guest Wi-Fi and
  corporate networks) need the address typed in.
- Exactly two PCs: connecting to a third replaces the current link. Phones are extra: any number of them.
- Windows and Android only.

## Build from source

Needs the [.NET SDK](https://dotnet.microsoft.com/download) (10.0 or newer).

```
dotnet publish -c Release -r win-x64 -o publish
```

The result is `publish\Keywee.exe`. The Android app is a Flutter project in [`phone/`](phone):
`flutter build apk` there.

Releases: bump the version in `Keywee.csproj` and `phone/pubspec.yaml` (`X.Y.Z+<X*10000+Y*100+Z>`), then push a tag
`vX.Y.Z`. The [Release workflow](.github/workflows/release.yml) builds `Keywee.exe` and `keywee.apk` and publishes
both in one GitHub release (plus a copy of the exe named `ShareKM.exe` for PCs still on 1.x).

## License

[PolyForm Noncommercial 1.0.0](LICENSE): you may use, copy and modify Keywee for any
non-commercial purpose, but you may not sell it or use it commercially. This is a
source-available license, not an OSI-approved open-source one.

Copyright Nathan de Castro.
