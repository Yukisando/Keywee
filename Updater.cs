using System.Diagnostics;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text.Json;

namespace ShareKM;

// Updates from the latest GitHub release: download ShareKM.exe next to the running one as ShareKM.exe.new, check its
// SHA-256 against the digest GitHub publishes, start it and quit. The new copy (same elevation: we start it) waits for
// this one to exit, copies itself over ShareKM.exe and starts that (FinishUpdate).
// Never rename the running exe: a single-file .NET app loads parts of itself from its own file the first time they are
// needed, so after a rename those loads fail with FileNotFoundException (seen in Cropodile 1.5.0, same code here).
static class Updater
{
    public const string Repo = "Yukisando/ShareKM", AssetName = "ShareKM.exe";
    public sealed record Release(Version Version, string Tag, string Url, string? Sha256, long Size);

    public static Version Current { get; } = Parse(Application.ProductVersion) ?? new Version(0, 0);

    static readonly HttpClient Http = MakeClient(); // after Current: static fields initialise in order

    static HttpClient MakeClient()
    {
        var h = new HttpClient { Timeout = TimeSpan.FromSeconds(30) };
        h.DefaultRequestHeaders.UserAgent.Add(new ProductInfoHeaderValue("ShareKM", Current.ToString()));
        return h;
    }

    static string ExePath => Environment.ProcessPath!;
    static string OldPath => ExePath + ".old";
    static string NewPath => ExePath + ".new";

    // "v1.2.0", "1.2.0+abc" -> 1.2.0
    public static Version? Parse(string? s)
    {
        if (string.IsNullOrWhiteSpace(s)) return null;
        s = s.Trim().TrimStart('v', 'V');
        int cut = s.IndexOfAny(['+', '-', ' ']);
        if (cut >= 0) s = s[..cut];
        return Version.TryParse(s, out var v) ? new Version(v.Major, v.Minor, Math.Max(0, v.Build)) : null;
    }

    // The latest release, or null if it has no ShareKM.exe. Throws on network errors.
    public static async Task<Release?> Latest(CancellationToken ct = default)
    {
        using var req = new HttpRequestMessage(HttpMethod.Get, $"https://api.github.com/repos/{Repo}/releases/latest");
        req.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue("application/vnd.github+json"));
        using var res = await Http.SendAsync(req, ct);
        res.EnsureSuccessStatusCode();
        using var doc = JsonDocument.Parse(await res.Content.ReadAsStringAsync(ct));
        var root = doc.RootElement;
        var tag = root.TryGetProperty("tag_name", out var t) ? t.GetString() : null;
        if (Parse(tag) is not Version v || !root.TryGetProperty("assets", out var assets)) return null;
        foreach (var a in assets.EnumerateArray())
        {
            if (!string.Equals(a.GetProperty("name").GetString(), AssetName, StringComparison.OrdinalIgnoreCase)) continue;
            var digest = a.TryGetProperty("digest", out var d) && d.ValueKind == JsonValueKind.String ? d.GetString() : null;
            var sha = digest?.StartsWith("sha256:", StringComparison.OrdinalIgnoreCase) == true ? digest[7..].ToLowerInvariant() : null;
            return new Release(v, tag!, a.GetProperty("browser_download_url").GetString()!, sha, a.GetProperty("size").GetInt64());
        }
        return null;
    }

    // Downloads and swaps in the new exe. Returns an error message, or null when the new exe is in place
    // (the caller then restarts). progress gets 0..1.
    public static async Task<string?> Install(Release r, IProgress<double>? progress = null)
    {
        try
        {
            try { File.Delete(NewPath); } catch { }
            using (var res = await Http.GetAsync(r.Url, HttpCompletionOption.ResponseHeadersRead))
            {
                res.EnsureSuccessStatusCode();
                long total = res.Content.Headers.ContentLength ?? r.Size;
                await using var src = await res.Content.ReadAsStreamAsync();
                await using var dst = new FileStream(NewPath, FileMode.Create, FileAccess.Write, FileShare.None);
                var buf = new byte[81920];
                long done = 0;
                int n;
                while ((n = await src.ReadAsync(buf)) > 0)
                {
                    await dst.WriteAsync(buf.AsMemory(0, n));
                    done += n;
                    if (total > 0) progress?.Report(Math.Min(1, done / (double)total));
                }
            }
            if (r.Sha256 != null)
            {
                await using var f = File.OpenRead(NewPath);
                var hash = Convert.ToHexStringLower(await SHA256.HashDataAsync(f));
                if (hash != r.Sha256)
                {
                    File.Delete(NewPath);
                    return "The download was damaged (checksum mismatch). Try again.";
                }
            }
            return null; // ShareKM.exe.new is ready; StartNew hands over to it
        }
        catch (UnauthorizedAccessException)
        {
            try { File.Delete(NewPath); } catch { }
            return $"ShareKM cannot write to {Path.GetDirectoryName(ExePath)}. Move ShareKM.exe to a folder you own, or turn on Run as administrator.";
        }
        catch (Exception e)
        {
            try { File.Delete(NewPath); } catch { }
            return "Update failed: " + e.Message;
        }
    }

    public const string FinishFlag = "--finish-update";

    // Starts the downloaded ShareKM.exe.new (at this copy's elevation), which finishes the update once we have quit.
    public static string? StartNew()
    {
        Elevation.SetMarker(); // the final ShareKM.exe takes it: "this start is a restart"
        try
        {
            Process.Start(new ProcessStartInfo(NewPath) { ArgumentList = { FinishFlag, ExePath }, UseShellExecute = false })?.Dispose();
            return null;
        }
        catch (Exception e)
        {
            Elevation.ClearMarker();
            try { File.Delete(NewPath); } catch { }
            return "The new version did not start: " + e.Message;
        }
    }

    // Runs in ShareKM.exe.new: wait for the old ShareKM to exit, copy this exe over it, start it. If the copy keeps
    // failing, the old version starts again (it offers the update again later).
    public static void FinishUpdate(string target)
    {
        using (var m = SingleInstance.Acquire(15000)) { try { m?.ReleaseMutex(); } catch { } }
        var self = Environment.ProcessPath!;
        for (int i = 0; i < 40; i++)
        {
            try { File.Copy(self, target, overwrite: true); break; }
            catch { Thread.Sleep(250); } // the old process may still hold its file for a moment
        }
        try { Process.Start(new ProcessStartInfo(target, Elevation.RelaunchFlag) { UseShellExecute = false })?.Dispose(); } catch { }
    }

    // Leftovers: ShareKM.exe.new (the helper that finished the update) and .old (from versions before 1.5.0).
    public static void CleanUp()
    {
        try { File.Delete(OldPath); } catch { }
        try { File.Delete(NewPath); } catch { }
    }

    // Opens a web page in the default browser. From an elevated copy, Explorer starts it so the browser is not elevated.
    public static void OpenUrl(string url)
    {
        try
        {
            if (Elevation.IsElevated)
            {
                var explorer = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows), "explorer.exe");
                Process.Start(new ProcessStartInfo(explorer) { ArgumentList = { url }, UseShellExecute = false })?.Dispose();
            }
            else Process.Start(new ProcessStartInfo(url) { UseShellExecute = true })?.Dispose();
        }
        catch { }
    }
}
