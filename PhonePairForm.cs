using QRCoder;

namespace Keywee;

// "Pair a phone": a QR code the Keywee Android app scans. It holds everything the phone needs to connect:
// keywee://pair?v=1&n=<computer name>&h=<LAN IPs, comma separated>&port=<phone port>&p=<passphrase>
// The passphrase is in it, so the window warns not to show it around (same secret as Advanced settings > Passphrase > Show).
sealed class PhonePairForm : Form
{
    public static string Payload(string name, IEnumerable<string> ips, int port, string passphrase) =>
        $"keywee://pair?v=1&n={Uri.EscapeDataString(name)}&h={Uri.EscapeDataString(string.Join(",", ips))}" +
        $"&port={port}&p={Uri.EscapeDataString(passphrase)}";

    public PhonePairForm(string name, IReadOnlyList<string> ips, int port, string passphrase)
    {
        var p = Theme.Current;
        AutoScaleMode = AutoScaleMode.Dpi;
        AutoScaleDimensions = new SizeF(96f, 96f);
        Text = "Pair a phone";
        Icon = TrayApp.AppIcon();
        Font = Theme.Body;
        FormBorderStyle = FormBorderStyle.FixedSingle;
        MaximizeBox = MinimizeBox = false;
        StartPosition = FormStartPosition.CenterParent;
        BackColor = p.Window;
        ForeColor = p.Text;
        AutoSize = true;
        AutoSizeMode = AutoSizeMode.GrowAndShrink;

        var col = new TableLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, ColumnCount = 1, Padding = new Padding(24), Dock = DockStyle.Fill };
        col.Controls.Add(new Label
        {
            Text = "Open Keywee on your Android phone, tap Add a computer, and scan this code.",
            AutoSize = true, MaximumSize = new Size(320, 0), Font = Theme.Body, ForeColor = p.Text, Margin = new Padding(0, 0, 0, 12),
        });

        var png = new PngByteQRCode(new QRCodeGenerator().CreateQrCode(Payload(name, ips, port, passphrase), QRCodeGenerator.ECCLevel.M)).GetGraphic(8);
        var qr = new PictureBox
        {
            Image = Image.FromStream(new MemoryStream(png)), SizeMode = PictureBoxSizeMode.Zoom, Size = new Size(320, 320),
            BackColor = Color.White, Margin = new Padding(0, 0, 0, 12),
        };
        col.Controls.Add(qr);
        col.Controls.Add(new Label
        {
            Text = $"Or type it by hand in the app: {name} ({(ips.Count == 0 ? "no network" : string.Join(", ", ips))}), " +
                   "and the passphrase from Advanced settings > Passphrase.\n\nThe code contains your passphrase: don't show it to anyone else.",
            AutoSize = true, MaximumSize = new Size(320, 0), Font = Theme.Caption, ForeColor = p.TextSecondary,
        });
        Controls.Add(col);
        Theme.ApplyChrome(this);
    }
}
