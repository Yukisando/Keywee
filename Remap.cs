using System.Text.Json;

namespace Keywee;

// A key with the modifiers held with it (either side counts: Alt is left or right Alt). Saved as "Alt+Right".
readonly record struct Chord(Keys Mods, Keys Key)
{
    public const Keys ModMask = Keys.Control | Keys.Shift | Keys.Alt | Keys.LWin; // LWin stands for "Windows key"

    public static Chord? Parse(string? text)
    {
        if (string.IsNullOrWhiteSpace(text)) return null;
        Keys mods = Keys.None, key = Keys.None;
        foreach (var raw in text.Split('+', StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries))
        {
            switch (raw.ToLowerInvariant())
            {
                case "ctrl" or "control": mods |= Keys.Control; break;
                case "shift": mods |= Keys.Shift; break;
                case "alt": mods |= Keys.Alt; break;
                case "win" or "windows": mods |= Keys.LWin; break;
                default:
                    if (!Enum.TryParse<Keys>(raw, true, out var k) || (k & Keys.KeyCode) == Keys.None) return null;
                    key = k & Keys.KeyCode;
                    break;
            }
        }
        return key == Keys.None ? null : new Chord(mods, key);
    }

    public override string ToString()
    {
        var parts = new List<string>();
        if (Mods.HasFlag(Keys.Control)) parts.Add("Ctrl");
        if (Mods.HasFlag(Keys.Alt)) parts.Add("Alt");
        if (Mods.HasFlag(Keys.Shift)) parts.Add("Shift");
        if (Mods.HasFlag(Keys.LWin)) parts.Add("Win");
        parts.Add(Key.ToString());
        return string.Join("+", parts);
    }

    // For people: "Alt + →".
    public string Display()
    {
        var parts = new List<string>();
        if (Mods.HasFlag(Keys.Control)) parts.Add("Ctrl");
        if (Mods.HasFlag(Keys.Alt)) parts.Add("Alt");
        if (Mods.HasFlag(Keys.Shift)) parts.Add("Shift");
        if (Mods.HasFlag(Keys.LWin)) parts.Add("Win");
        parts.Add(KeyLabel(Key));
        return string.Join(" + ", parts);
    }

    static string KeyLabel(Keys k) => k switch
    {
        Keys.Left => "←", Keys.Right => "→", Keys.Up => "↑", Keys.Down => "↓",
        >= Keys.D0 and <= Keys.D9 => ((char)('0' + (k - Keys.D0))).ToString(),
        Keys.OemMinus => "-", Keys.Oemplus => "=", Keys.Oemcomma => ",", Keys.OemPeriod => ".",
        Keys.Space => "Space", Keys.Back => "Backspace", Keys.Delete => "Del",
        _ => TrayApp.KeyName(k),
    };
}

// One remap: a chord typed somewhere turns into text (a character or a few) or into another chord.
sealed record Remap(Chord From, string? Text, Chord? To)
{
    public string OutputDisplay => Text != null ? Text : To?.Display() ?? "";

    public static List<Remap> ReadAll(JsonElement v)
    {
        var list = new List<Remap>();
        if (v.ValueKind != JsonValueKind.Array) return list;
        foreach (var e in v.EnumerateArray())
        {
            if (e.ValueKind != JsonValueKind.Object) continue;
            Chord? from = null, to = null;
            string? text = null;
            foreach (var p in e.EnumerateObject())
            {
                if (p.Value.ValueKind != JsonValueKind.String) continue;
                switch (p.Name.ToLowerInvariant())
                {
                    case "from": from = Chord.Parse(p.Value.GetString()); break;
                    case "to": to = Chord.Parse(p.Value.GetString()); break;
                    case "text": text = p.Value.GetString(); break;
                }
            }
            if (from is not { } f) continue;
            if (!string.IsNullOrEmpty(text)) list.Add(new Remap(f, text, null));
            else if (to != null) list.Add(new Remap(f, null, to));
        }
        return list;
    }

    public static List<Dictionary<string, string>> WriteAll(IEnumerable<Remap> remaps) =>
        [.. remaps.Select(r => r.Text != null
            ? new Dictionary<string, string> { ["From"] = r.From.ToString(), ["Text"] = r.Text }
            : new Dictionary<string, string> { ["From"] = r.From.ToString(), ["To"] = r.To!.Value.ToString() })];
}
