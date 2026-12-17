using System.ComponentModel;
using System.Diagnostics;
using Microsoft.Win32;

namespace Keywee;

// Uninstall: everything Keywee put on this PC.
//   - Start with Windows: the Run entry and the administrator scheduled task (also ShareKM's, from before 2.0),
//   - the firewall rules Windows made when it asked to let Keywee on the network: this exe's, and those of older
//     copies (keywee.exe / sharekm.exe) whose file is gone,
//   - its settings and pairings (%APPDATA%\Keywee, and %APPDATA%\ShareKM),
//   - the exe itself, with its .new / .old update leftovers.
// The task and the firewall rules need administrator rights: when there are any and Keywee is not elevated, one UAC
// prompt covers them, and cancelling it removes nothing. A running exe cannot delete itself, so a hidden PowerShell
// waits for this process to exit, then removes the files.
static class Uninstaller
{
    public enum Result { Done, Cancelled, Failed }

    static string Exe => Environment.ProcessPath!;
    const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
    static readonly string[] Names = [Autostart.TaskName, Autostart.LegacyName];
    const string OldCopy = @"^(keywee|sharekm)( \(\d+\))?\.exe$"; // "sharekm (2).exe": a second download

    static string Q(string s) => "'" + s.Replace("'", "''") + "'";

    // Step 1 (off the UI thread: it may wait on the UAC prompt). Nothing else is touched until this succeeds.
    public static (Result, string?) RemoveAdminParts()
    {
        bool task = Autostart.TaskExists() || Autostart.LegacyTaskExists();
        if (!task && !HasFirewallRules()) return (Result.Done, null);
        var script =
            string.Concat(Names.Select(n => $"schtasks.exe /Delete /TN {Q(n)} /F 2>$null | Out-Null; ")) +
            $"$exe = {Q(Exe)}; " +
            "Get-NetFirewallApplicationFilter -ErrorAction SilentlyContinue | Where-Object { " +
            "$p = [Environment]::ExpandEnvironmentVariables([string]$_.Program); " +
            $"($p -ieq $exe) -or ((Split-Path $p -Leaf) -match {Q(OldCopy)} -and -not (Test-Path -LiteralPath $p)) }} | " +
            "Get-NetFirewallRule -ErrorAction SilentlyContinue | Remove-NetFirewallRule -ErrorAction SilentlyContinue; exit 0";
        var psi = PowerShell(script);
        if (!Elevation.IsElevated)
        {
            psi.UseShellExecute = true; // needed for the "runas" verb (the UAC prompt)
            psi.Verb = "runas";
        }
        try
        {
            using var p = Process.Start(psi);
            if (p != null && !p.WaitForExit(60000)) return (Result.Failed, "Removing the startup task and firewall rules took too long.");
            return (Result.Done, null);
        }
        catch (Win32Exception e) when (e.NativeErrorCode == 1223) { return (Result.Cancelled, null); } // ERROR_CANCELLED
        catch (Exception e) { return (Result.Failed, "Could not remove the startup task and firewall rules: " + e.Message); }
    }

    // Step 2, right before quitting: the per-user parts, then hand the exe over to the cleanup script.
    public static string? RemoveUserParts()
    {
        try
        {
            using var key = Registry.CurrentUser.CreateSubKey(RunKey);
            foreach (var n in Names) key.DeleteValue(n, false);
        }
        catch { }
        // A config from KEYWEE_CONFIG (trials) may sit in a shared folder: then only that file goes.
        if (Environment.GetEnvironmentVariable("KEYWEE_CONFIG") is { Length: > 0 })
            try { File.Delete(Config.FilePath); } catch { }
        else
            foreach (var n in new[] { "Keywee", "ShareKM" })
                try { Directory.Delete(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), n), true); } catch { }
        foreach (var f in SafeFiles(Path.GetTempPath(), "Keywee-task-*.xml")) try { File.Delete(f); } catch { }

        var script =
            $"try {{ Wait-Process -Id {Environment.ProcessId} -Timeout 30 -ErrorAction SilentlyContinue }} catch {{}}; " +
            $"foreach ($i in 1..20) {{ Remove-Item -LiteralPath {Q(Exe)} -Force -ErrorAction SilentlyContinue; " +
            $"if (-not (Test-Path -LiteralPath {Q(Exe)})) {{ break }}; Start-Sleep -Milliseconds 250 }}; " +
            $"Remove-Item -LiteralPath {Q(Exe + ".new")},{Q(Exe + ".old")} -Force -ErrorAction SilentlyContinue";
        try
        {
            Process.Start(PowerShell(script))?.Dispose();
            return null;
        }
        catch (Exception e)
        {
            return $"Keywee is removed, except Keywee.exe, which could not delete itself ({e.Message}). Delete {Exe} by hand.";
        }
    }

    static ProcessStartInfo PowerShell(string script)
    {
        var psi = new ProcessStartInfo("powershell.exe") { UseShellExecute = false, CreateNoWindow = true, WindowStyle = ProcessWindowStyle.Hidden };
        foreach (var a in new[] { "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-WindowStyle", "Hidden", "-Command", script })
            psi.ArgumentList.Add(a);
        return psi;
    }

    static string[] SafeFiles(string dir, string pattern)
    {
        try { return Directory.GetFiles(dir, pattern); } catch { return []; }
    }

    // Reading the firewall needs no elevation. On any doubt, say yes: the UAC prompt is the safe side.
    static bool HasFirewallRules()
    {
        try
        {
            dynamic fw = Activator.CreateInstance(Type.GetTypeFromProgID("HNetCfg.FwPolicy2")!)!;
            foreach (dynamic r in fw.Rules)
            {
                string? app = r.ApplicationName;
                if (string.IsNullOrEmpty(app)) continue;
                app = Environment.ExpandEnvironmentVariables(app);
                if (app.Equals(Exe, StringComparison.OrdinalIgnoreCase)) return true;
                if (System.Text.RegularExpressions.Regex.IsMatch(Path.GetFileName(app), OldCopy, System.Text.RegularExpressions.RegexOptions.IgnoreCase)
                    && !File.Exists(app)) return true;
            }
            return false;
        }
        catch { return true; }
    }
}
