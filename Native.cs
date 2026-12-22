using System.Runtime.InteropServices;

namespace Keywee;

static class Native
{
    public delegate IntPtr HookProc(int code, IntPtr wParam, IntPtr lParam);

    public const int WH_KEYBOARD_LL = 13, WH_MOUSE_LL = 14;
    public const int WM_KEYDOWN = 0x100, WM_SYSKEYDOWN = 0x104;
    public const int WM_MOUSEMOVE = 0x200, WM_LBUTTONDOWN = 0x201, WM_LBUTTONUP = 0x202,
        WM_RBUTTONDOWN = 0x204, WM_RBUTTONUP = 0x205, WM_MBUTTONDOWN = 0x207, WM_MBUTTONUP = 0x208,
        WM_MOUSEWHEEL = 0x20A, WM_XBUTTONDOWN = 0x20B, WM_XBUTTONUP = 0x20C, WM_MOUSEHWHEEL = 0x20E;
    public const int WM_CLIPBOARDUPDATE = 0x031D;
    public const uint LLKHF_EXTENDED = 0x01, LLKHF_INJECTED = 0x10, LLMHF_INJECTED = 0x01;

    const uint INPUT_MOUSE = 0, INPUT_KEYBOARD = 1;
    const uint MOUSEEVENTF_MOVE = 0x1, LEFTDOWN = 0x2, LEFTUP = 0x4, RIGHTDOWN = 0x8, RIGHTUP = 0x10,
        MIDDLEDOWN = 0x20, MIDDLEUP = 0x40, XDOWN = 0x80, XUP = 0x100, WHEEL = 0x800, HWHEEL = 0x1000;
    const uint KEYEVENTF_EXTENDEDKEY = 0x1, KEYEVENTF_KEYUP = 0x2, KEYEVENTF_UNICODE = 0x4;

    [StructLayout(LayoutKind.Sequential)]
    public struct POINT { public int x, y; }

    [StructLayout(LayoutKind.Sequential)]
    public struct KBDLLHOOKSTRUCT { public uint vkCode, scanCode, flags, time; public UIntPtr extra; }

    [StructLayout(LayoutKind.Sequential)]
    public struct MSLLHOOKSTRUCT { public POINT pt; public uint mouseData, flags, time; public UIntPtr extra; }

    [StructLayout(LayoutKind.Sequential)]
    struct MOUSEINPUT { public int dx, dy; public uint mouseData, dwFlags, time; public UIntPtr extra; }

    [StructLayout(LayoutKind.Sequential)]
    struct KEYBDINPUT { public ushort wVk, wScan; public uint dwFlags, time; public UIntPtr extra; }

    [StructLayout(LayoutKind.Explicit)]
    struct InputUnion
    {
        [FieldOffset(0)] public MOUSEINPUT mi;
        [FieldOffset(0)] public KEYBDINPUT ki;
    }

    // Union offset is 4 on x86 and 8 on x64; sequential layout gets both right.
    [StructLayout(LayoutKind.Sequential)]
    struct INPUT { public uint type; public InputUnion u; }

    [DllImport("user32.dll", SetLastError = true)]
    public static extern IntPtr SetWindowsHookEx(int idHook, HookProc fn, IntPtr hMod, uint threadId);
    [DllImport("user32.dll")]
    public static extern bool UnhookWindowsHookEx(IntPtr hook);
    [DllImport("user32.dll")]
    public static extern IntPtr CallNextHookEx(IntPtr hook, int code, IntPtr wParam, IntPtr lParam);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
    public static extern IntPtr GetModuleHandle(string? name);
    [DllImport("user32.dll")]
    public static extern bool GetCursorPos(out POINT p);
    [DllImport("user32.dll")]
    public static extern bool SetCursorPos(int x, int y);
    [DllImport("user32.dll")]
    public static extern short GetAsyncKeyState(int vk);
    [DllImport("user32.dll", SetLastError = true)]
    static extern uint SendInput(uint n, INPUT[] inputs, int size);
    [DllImport("user32.dll", SetLastError = true)]
    public static extern bool AddClipboardFormatListener(IntPtr hwnd);
    [DllImport("user32.dll")]
    public static extern bool RemoveClipboardFormatListener(IntPtr hwnd);

    // Is the window in front running as administrator? A normal process cannot send it input (UIPI).
    [DllImport("user32.dll")]
    static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")]
    static extern uint GetWindowThreadProcessId(IntPtr hwnd, out uint pid);
    [DllImport("kernel32.dll")]
    static extern IntPtr OpenProcess(uint access, bool inherit, uint pid);
    [DllImport("advapi32.dll")]
    static extern bool OpenProcessToken(IntPtr process, uint access, out IntPtr token);
    [DllImport("advapi32.dll")]
    static extern bool GetTokenInformation(IntPtr token, int infoClass, out int info, int length, out int returned);

    // Unknown counts as elevated: the caller then leaves input alone.
    public static bool ForegroundIsElevated()
    {
        GetWindowThreadProcessId(GetForegroundWindow(), out var pid);
        if (pid == 0) return false;
        var proc = OpenProcess(0x1000 /* QUERY_LIMITED_INFORMATION */, false, pid);
        if (proc == IntPtr.Zero) return true;
        try
        {
            if (!OpenProcessToken(proc, 0x8 /* TOKEN_QUERY */, out var token)) return true;
            try { return !GetTokenInformation(token, 20 /* TokenElevation */, out int elevated, 4, out _) || elevated != 0; }
            finally { CloseHandle(token); }
        }
        finally { CloseHandle(proc); }
    }

    // Window theming
    [DllImport("dwmapi.dll")]
    public static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int value, int size);
    [DllImport("uxtheme.dll", CharSet = CharSet.Unicode)]
    public static extern int SetWindowTheme(IntPtr hwnd, string? app, string? idList);

    // Timing for the motion sender
    public const uint CREATE_WAITABLE_TIMER_HIGH_RESOLUTION = 0x2, TIMER_ALL_ACCESS = 0x1F0003, INFINITE = 0xFFFFFFFF;
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
    public static extern IntPtr CreateWaitableTimerExW(IntPtr attrs, string? name, uint flags, uint access);
    [DllImport("kernel32.dll")]
    public static extern bool SetWaitableTimer(IntPtr timer, ref long due, int period, IntPtr fn, IntPtr arg, bool resume);
    [DllImport("kernel32.dll")]
    public static extern uint WaitForSingleObject(IntPtr handle, uint ms);
    [DllImport("kernel32.dll")]
    public static extern bool CloseHandle(IntPtr handle);
    [DllImport("winmm.dll")]
    public static extern uint timeBeginPeriod(uint ms);
    [DllImport("winmm.dll")]
    public static extern uint timeEndPeriod(uint ms);

    static void Send(INPUT i) => SendInput(1, [i], Marshal.SizeOf<INPUT>());

    static void Mouse(uint flags, int dx = 0, int dy = 0, uint data = 0) =>
        Send(new INPUT { type = INPUT_MOUSE, u = new InputUnion { mi = new MOUSEINPUT { dx = dx, dy = dy, mouseData = data, dwFlags = flags } } });

    // Injected input: relative move, button 0-4 (L, R, M, X1, X2), wheel, key.
    public static void InjectMove(int dx, int dy) => Mouse(MOUSEEVENTF_MOVE, dx, dy);

    public static void InjectButton(int id, bool down)
    {
        switch (id)
        {
            case 0: Mouse(down ? LEFTDOWN : LEFTUP); break;
            case 1: Mouse(down ? RIGHTDOWN : RIGHTUP); break;
            case 2: Mouse(down ? MIDDLEDOWN : MIDDLEUP); break;
            case 3: Mouse(down ? XDOWN : XUP, data: 1); break;
            case 4: Mouse(down ? XDOWN : XUP, data: 2); break;
        }
    }

    // Marks a middle click that already went through the taskbar check, so the mouse hook lets it pass.
    public static readonly UIntPtr ReplayMark = 0x4B57;

    public static void ReplayMiddleClick()
    {
        foreach (var flag in new[] { MIDDLEDOWN, MIDDLEUP })
            Send(new INPUT { type = INPUT_MOUSE, u = new InputUnion { mi = new MOUSEINPUT { dwFlags = flag, extra = ReplayMark } } });
    }

    public static void InjectWheel(int delta, bool horizontal) =>
        Mouse(horizontal ? HWHEEL : WHEEL, data: unchecked((uint)delta));

    public static void InjectKey(ushort vk, ushort scan, bool extended, bool up) =>
        Send(new INPUT
        {
            type = INPUT_KEYBOARD,
            u = new InputUnion
            {
                ki = new KEYBDINPUT
                {
                    wVk = vk,
                    wScan = scan,
                    dwFlags = (extended ? KEYEVENTF_EXTENDEDKEY : 0) | (up ? KEYEVENTF_KEYUP : 0),
                },
            },
        });

    [DllImport("user32.dll")]
    static extern uint MapVirtualKey(uint code, uint mapType);

    // A key by virtual-key code alone (from the phone): the scan code and extended flag are looked up here.
    public static void InjectVk(ushort vk, bool up)
    {
        InjectKey(vk, ScanOf(vk), IsExtended(vk), up);
    }

    public static bool IsExtended(ushort vk) => vk is 0x21 or 0x22 or 0x23 or 0x24 or 0x25 or 0x26 or 0x27 or 0x28 or 0x2D or 0x2E
        or 0x5B or 0x5C or 0x5D or 0xA3 or 0xA5 or 0x6F or 0x90;

    public static ushort ScanOf(ushort vk) => (ushort)MapVirtualKey(vk, 0);

    // Several key events sent as one SendInput, so nothing typed in between can land in the middle (key remaps).
    public sealed class InputBatch
    {
        readonly List<INPUT> _inputs = [];

        public InputBatch Key(ushort vk, ushort scan, bool extended, bool up)
        {
            _inputs.Add(new INPUT { type = INPUT_KEYBOARD, u = new InputUnion { ki = new KEYBDINPUT { wVk = vk, wScan = scan, dwFlags = (extended ? KEYEVENTF_EXTENDEDKEY : 0) | (up ? KEYEVENTF_KEYUP : 0) } } });
            return this;
        }

        public InputBatch Vk(ushort vk, bool up) => Key(vk, ScanOf(vk), IsExtended(vk), up);

        public InputBatch Text(string text)
        {
            foreach (var ch in text)
                foreach (var up in new[] { false, true })
                    _inputs.Add(new INPUT { type = INPUT_KEYBOARD, u = new InputUnion { ki = new KEYBDINPUT { wScan = ch, dwFlags = KEYEVENTF_UNICODE | (up ? KEYEVENTF_KEYUP : 0) } } });
            return this;
        }

        public void Send()
        {
            if (_inputs.Count > 0) SendInput((uint)_inputs.Count, [.. _inputs], Marshal.SizeOf<INPUT>());
        }
    }

    // Typed text (from the phone's keyboard), as Unicode key events so any character works whatever the layout.
    // A line break is sent as Enter.
    public static void InjectText(string text)
    {
        var inputs = new List<INPUT>(text.Length * 2);
        foreach (var ch in text)
        {
            if (ch == (char)13) continue;
            if (ch == (char)10)
            {
                foreach (var up in new[] { false, true })
                    inputs.Add(new INPUT { type = INPUT_KEYBOARD, u = new InputUnion { ki = new KEYBDINPUT { wVk = 0x0D, wScan = (ushort)MapVirtualKey(0x0D, 0), dwFlags = up ? KEYEVENTF_KEYUP : 0 } } });
                continue;
            }
            foreach (var up in new[] { false, true })
                inputs.Add(new INPUT { type = INPUT_KEYBOARD, u = new InputUnion { ki = new KEYBDINPUT { wScan = ch, dwFlags = KEYEVENTF_UNICODE | (up ? KEYEVENTF_KEYUP : 0) } } });
        }
        if (inputs.Count > 0) SendInput((uint)inputs.Count, [.. inputs], Marshal.SizeOf<INPUT>());
    }
}
