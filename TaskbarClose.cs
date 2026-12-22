using System.Diagnostics;
using System.Globalization;
using System.Runtime.InteropServices;
using System.Text;
using Microsoft.Win32;

namespace Keywee;

// "Middle-click closes apps on the taskbar": finds the windows behind a taskbar button and closes them, like
// "Close window" / "Close all windows" in the button's right-click menu.
// The button (UI Automation) carries the app's ID; the shell's own resolver says which app ID each window has.
static class TaskbarClose
{
    // Cheap enough for the mouse hook: is this point on a taskbar?
    public static bool IsTaskbar(Native.POINT pt) => TaskbarAt(pt) != IntPtr.Zero;

    static IntPtr TaskbarAt(Native.POINT pt)
    {
        var root = GetAncestor(WindowFromPoint(pt), 2 /* GA_ROOT */);
        return ClassOf(root) is "Shell_TrayWnd" or "Shell_SecondaryTrayWnd" ? root : IntPtr.Zero;
    }

    sealed record Target(List<IntPtr> Windows, List<Process> Processes);

    // The last click, to spot a double click (UI thread only).
    static Task<Target>? _last;
    static long _lastAt;
    static Native.POINT _lastPt;

    // Returns at once. One click closes. A second one right after it ends the task, for an app that will not close:
    // always the app of the first click, as the buttons may have moved up by then. When there is nothing to close
    // there (a pinned app that is not running, empty space, the tray icons), the click is played back so Windows
    // does what it always does with it.
    public static void MiddleClick(Native.POINT pt)
    {
        long now = Environment.TickCount64;
        bool again = _last != null && now - _lastAt <= SystemInformation.DoubleClickTime
            && Math.Abs(pt.x - _lastPt.x) <= 12 && Math.Abs(pt.y - _lastPt.y) <= 12;
        (_lastAt, _lastPt) = (now, pt);
        if (again)
        {
            _last!.ContinueWith(t =>
            {
                if (t.Result.Windows.Count == 0) Native.ReplayMiddleClick();
                foreach (var p in t.Result.Processes) try { p.Kill(); } catch { } // gone already, or an administrator's
            }, TaskScheduler.Default);
            return;
        }
        var found = new TaskCompletionSource<Target>(TaskCreationOptions.RunContinuationsAsynchronously);
        _last = found.Task;
        var thread = new Thread(() =>
        {
            var target = new Target([], []);
            try
            {
                target.Windows.AddRange(WindowsAt(pt));
                target.Processes.AddRange(ProcessesOf(target.Windows)); // before closing: a window that is gone has none
            }
            catch { }
            if (target.Windows.Count == 0) Native.ReplayMiddleClick();
            foreach (var w in target.Windows) PostMessage(w, 0x112 /* WM_SYSCOMMAND */, 0xF060 /* SC_CLOSE */, 0);
            found.SetResult(target);
        }) { IsBackground = true, Name = "Taskbar close" };
        thread.SetApartmentState(ApartmentState.STA);
        thread.Start();
    }

    // The apps to end. Never Windows itself: Explorer is also the taskbar and desktop, and the frame around Store
    // apps is shared by all of them (the app is the CoreWindow inside it).
    static List<Process> ProcessesOf(List<IntPtr> windows)
    {
        var pids = new HashSet<uint>();
        foreach (var w in windows)
        {
            GetWindowThreadProcessId(Real(w), out var pid);
            pids.Add(pid);
            if (ClassOf(w) == "ApplicationFrameWindow")
                EnumChildWindows(w, (c, _) =>
                {
                    if (ClassOf(c) == "Windows.UI.Core.CoreWindow" && GetWindowThreadProcessId(c, out var app) != 0) pids.Add(app);
                    return true;
                }, 0);
        }
        pids.Remove(0);
        pids.Remove((uint)Environment.ProcessId);
        var list = new List<Process>();
        foreach (var pid in pids)
            try
            {
                var p = Process.GetProcessById((int)pid);
                if (p.ProcessName.ToLowerInvariant() is "explorer" or "applicationframehost" or "dwm" or "csrss") continue;
                try { _ = p.SafeHandle; } catch { } // held open, so its ID cannot pass to another process meanwhile
                list.Add(p);
            }
            catch { }
        return list;
    }

    // While an app hangs, Windows shows a "(Not Responding)" stand-in window of its own: the app's window behind it.
    static IntPtr Real(IntPtr h) => HungWindowFromGhostWindow(h) is var real && real != IntPtr.Zero ? real : h;

    internal static List<IntPtr> WindowsAt(Native.POINT pt)
    {
        var bar = TaskbarAt(pt);
        if (bar == IntPtr.Zero) return [];
        var uia = (IUIAutomation)Activator.CreateInstance(Type.GetTypeFromCLSID(new Guid("ff48dba4-60ef-4201-aa87-54103eef594e"))!)!;
        var walker = uia.ControlViewWalker();
        List<(IntPtr Hwnd, string Id)>? apps = null;
        // The element under the pointer can be the icon or text inside the button.
        var e = uia.ElementFromPoint(pt);
        for (int i = 0; e != null && i < 6; i++, e = walker.GetParentElement(e))
        {
            var id = e.GetCurrentPropertyValue(30011 /* AutomationId */) as string ?? "";
            // Windows 11 says which kind of button it is: "Window: 0x400e6" (one window, buttons not combined) or
            // "Appid: ..." (all the app's windows). Windows 10 gives the bare app ID for both.
            if (id.StartsWith("Window: 0x", StringComparison.OrdinalIgnoreCase))
                return long.TryParse(id[10..], NumberStyles.HexNumber, null, out var h) && IsWindow((IntPtr)h) ? [(IntPtr)h] : [];
            bool wholeApp = id.StartsWith("Appid:", StringComparison.OrdinalIgnoreCase);
            if (wholeApp) id = id[6..].Trim();
            if (id.Length == 0) continue;
            apps ??= AppWindows(bar);
            var windows = apps.Where(a => a.Id.Equals(id, StringComparison.OrdinalIgnoreCase)).Select(a => a.Hwnd).ToList();
            if (windows.Count == 0) continue;
            return wholeApp ? windows : Pick(windows, e.GetCurrentPropertyValue(30005 /* Name */) as string ?? "", bar);
        }
        return [];
    }

    // Windows 10. One button per app: all its windows. With "Combine taskbar buttons" off a button is one window, known by its
    // title; when that is unclear, nothing is closed rather than too much.
    static List<IntPtr> Pick(List<IntPtr> windows, string name, IntPtr bar)
    {
        bool main = ClassOf(bar) == "Shell_TrayWnd";
        if (windows.Count == 1 || Setting(main ? "TaskbarGlomLevel" : "MMTaskbarGlomLevel") == 0) return windows;
        var match = windows.Select(w => (Hwnd: w, Title: TitleOf(w)))
            .Where(w => w.Title.Length > 0 && (name == w.Title || name.StartsWith(w.Title + " - ", StringComparison.Ordinal)))
            .OrderByDescending(w => w.Title.Length).ToList();
        if (match.Count > 0) return [match[0].Hwnd];
        // "Combine when the taskbar is full": a combined button is named "App - 3 running windows".
        var tail = name[(name.LastIndexOf(" - ", StringComparison.Ordinal) + 1)..];
        return tail.Split(' ').Contains(windows.Count.ToString()) ? windows : [];
    }

    static int Setting(string name)
    {
        using var k = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Explorer\Advanced");
        return k?.GetValue(name) as int? ?? 0;
    }

    // The windows that taskbar shows a button for, topmost first, with their app IDs.
    static List<(IntPtr, string)> AppWindows(IntPtr bar)
    {
        // With several screens, a taskbar can be set to show only the windows on its own screen.
        int mode = Setting("MMTaskbarMode");
        bool ownScreen = FindWindowEx(IntPtr.Zero, IntPtr.Zero, "Shell_SecondaryTrayWnd", null) != IntPtr.Zero
            && (mode == 2 || mode == 1 && ClassOf(bar) != "Shell_TrayWnd");
        var screen = MonitorFromWindow(bar, 2);
        var handles = new List<IntPtr>();
        EnumWindows((h, _) => { if (HasButton(h) && (!ownScreen || MonitorFromWindow(h, 2) == screen)) handles.Add(h); return true; }, 0);

        var resolver = (IApplicationResolver)Activator.CreateInstance(Type.GetTypeFromCLSID(new Guid("660b90c8-73a9-4b58-8cae-355b7f55341b"))!)!;
        var list = new List<(IntPtr, string)>();
        foreach (var h in handles)
            if (resolver.GetAppIDForWindow(Real(h), out var p, out _, out _, out _) >= 0 && p != IntPtr.Zero)
            {
                list.Add((h, Marshal.PtrToStringUni(p)!));
                Marshal.FreeCoTaskMem(p);
            }
        return list;
    }

    static bool HasButton(IntPtr h)
    {
        if (!IsWindowVisible(h)) return false;
        long ex = GetWindowLongPtr(h, -20 /* GWL_EXSTYLE */);
        if ((ex & 0x40000 /* APPWINDOW */) == 0
            && ((ex & (0x80 /* TOOLWINDOW */ | 0x8000000 /* NOACTIVATE */)) != 0 || GetWindow(h, 4 /* GW_OWNER */) != IntPtr.Zero)) return false;
        // Cloaked: on another virtual desktop, or a suspended Store app.
        if (DwmGetWindowAttribute(h, 14 /* DWMWA_CLOAKED */, out int cloaked, 4) == 0 && cloaked != 0) return false;
        // The desktop belongs to Explorer too; closing it would offer to shut Windows down.
        return ClassOf(h) is not ("Progman" or "WorkerW" or "Shell_TrayWnd" or "Shell_SecondaryTrayWnd");
    }

    static string ClassOf(IntPtr h)
    {
        var b = new StringBuilder(256);
        return GetClassName(h, b, b.Capacity) > 0 ? b.ToString() : "";
    }

    static string TitleOf(IntPtr h)
    {
        var b = new StringBuilder(1024);
        return GetWindowText(h, b, b.Capacity) > 0 ? b.ToString() : "";
    }

    delegate bool EnumProc(IntPtr hwnd, nint param);

    [DllImport("user32.dll")] static extern IntPtr WindowFromPoint(Native.POINT pt);
    [DllImport("user32.dll")] static extern IntPtr GetAncestor(IntPtr hwnd, uint flags);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetClassName(IntPtr hwnd, StringBuilder text, int max);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetWindowText(IntPtr hwnd, StringBuilder text, int max);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern IntPtr FindWindowEx(IntPtr parent, IntPtr after, string cls, string? title);
    [DllImport("user32.dll")] static extern bool EnumWindows(EnumProc fn, nint param);
    [DllImport("user32.dll")] static extern bool EnumChildWindows(IntPtr parent, EnumProc fn, nint param);
    [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr hwnd, out uint pid);
    [DllImport("user32.dll")] static extern IntPtr HungWindowFromGhostWindow(IntPtr ghost);
    [DllImport("user32.dll")] static extern bool IsWindow(IntPtr hwnd);
    [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr hwnd);
    [DllImport("user32.dll")] static extern IntPtr GetWindow(IntPtr hwnd, uint cmd);
    [DllImport("user32.dll", EntryPoint = "GetWindowLongPtrW")] static extern nint GetWindowLongPtr(IntPtr hwnd, int index);
    [DllImport("user32.dll")] static extern IntPtr MonitorFromWindow(IntPtr hwnd, uint flags);
    [DllImport("user32.dll", EntryPoint = "PostMessageW")] static extern bool PostMessage(IntPtr hwnd, uint msg, nint w, nint l);
    [DllImport("dwmapi.dll")] static extern int DwmGetWindowAttribute(IntPtr hwnd, int attr, out int value, int size);

    // Only the methods used here; the _ ones keep the slots before them in place.
    [ComImport, Guid("30cbe57d-d9d0-452a-ab13-7ac5ac4825ee"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IUIAutomation
    {
        void _CompareElements(); void _CompareRuntimeIds(); void _GetRootElement(); void _ElementFromHandle();
        IUIAutomationElement? ElementFromPoint(Native.POINT pt);
        void _GetFocusedElement(); void _GetRootElementBuildCache(); void _ElementFromHandleBuildCache();
        void _ElementFromPointBuildCache(); void _GetFocusedElementBuildCache(); void _CreateTreeWalker();
        IUIAutomationTreeWalker ControlViewWalker();
    }

    [ComImport, Guid("4042c624-389c-4afc-a630-9df854a541fc"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IUIAutomationTreeWalker
    {
        IUIAutomationElement? GetParentElement(IUIAutomationElement element);
    }

    [ComImport, Guid("d22108aa-8ac5-49a5-837b-37bbb3d7591e"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IUIAutomationElement
    {
        void _SetFocus(); void _GetRuntimeId(); void _FindFirst(); void _FindAll();
        void _FindFirstBuildCache(); void _FindAllBuildCache(); void _BuildUpdatedCache();
        [return: MarshalAs(UnmanagedType.Struct)] object? GetCurrentPropertyValue(int propertyId);
    }

    // Undocumented, the same since Windows 8: what the taskbar itself uses to group windows.
    [ComImport, Guid("de25675a-72de-44b4-9373-05170450c140"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IApplicationResolver
    {
        void _GetAppIDForShortcut(); void _GetAppIDForShortcutObject();
        [PreserveSig] int GetAppIDForWindow(IntPtr hwnd, out IntPtr appId, out int pinningPrevented, out int explicitId, out int embeddedShortcutValid);
    }
}
