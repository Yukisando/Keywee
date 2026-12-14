using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Threading.Channels;

namespace Keywee;

// Phones (the Keywee Android app) connect on TCP port + 2 (24802) with the same handshake and passphrase as the
// PCs (Link.Authenticate); the phone always dials, and several phones can be connected at once.
// After the handshake, frames are sealed like the PC link (LinkCrypto). Plaintext = byte type + payload,
// little-endian, strings as .NET BinaryWriter writes them (7-bit length + UTF-8):
//   phone -> PC: 1 move (int dx, int dy), 2 button (byte 0-4, bool down), 3 wheel (int delta, bool horizontal),
//                4 key (ushort virtual-key, bool up), 11 typed text (string)
//   both ways:   5 clipboard text (string), 10 clipboard image (PNG, rest of the frame), 12 device name (string),
//                13 ping (nothing; keeps a sleeping Wi-Fi link honest)
//                14 latest copy, sent once when a phone connects: u8 kind (0 text, 1 PNG), i32 age in seconds, then
//                   the text (string) or the PNG (rest of the frame). Copies made while no phone was connected reach
//                   it this way; the phone drops what it has already seen. Older phones ignore it.
sealed class PhoneHub
{
    public const int PortOffset = 2;
    const byte MMove = 1, MButton = 2, MWheel = 3, MKey = 4, MClip = 5, MImage = 10, MText = 11, MName = 12, MPing = 13, MLatest = 14;

    public sealed class Phone(TcpClient client, byte[] tx, byte[] rx) : IDisposable
    {
        internal readonly TcpClient Client = client;
        internal readonly AesGcm Tx = new(tx, LinkCrypto.TagSize), Rx = new(rx, LinkCrypto.TagSize);
        internal readonly Channel<byte[]> Out = Channel.CreateUnbounded<byte[]>();
        internal ulong TxCounter, RxCounter;
        public string Name { get; internal set; } = "Phone";
        public string Address { get; } = (client.Client.RemoteEndPoint as IPEndPoint)?.Address is { } a
            ? (a.IsIPv4MappedToIPv6 ? a.MapToIPv4() : a).ToString() : "?";
        public void Dispose() { Client.Dispose(); Tx.Dispose(); Rx.Dispose(); Out.Writer.TryComplete(); }
    }

    readonly object _lock = new();
    readonly List<Phone> _phones = [];
    readonly byte[] _id = Guid.NewGuid().ToByteArray();
    readonly SemaphoreSlim _handshakes = new(4);
    volatile byte[]? _master;
    volatile TcpListener? _listener;
    int _port;
    IPAddress? _listenOn;
    // the last copy shared with phones (text or PNG) and when, replayed to a phone when it (re)connects
    volatile Tuple<string?, byte[]?, DateTime>? _latest;

    public event Action? PhonesChanged;
    public event Action<Phone, string>? ClipboardReceived;
    public event Action<Phone, byte[]>? ImageReceived;
    public event Action<string>? Error;

    public IInputSink Input { get; init; } = new NativeInput();
    public Action<ushort, bool> KeyByVk { get; init; } = Native.InjectVk;
    public Action<string> TypeText { get; init; } = Native.InjectText;

    public IReadOnlyList<Phone> Phones { get { lock (_lock) return [.. _phones]; } }

    public void Start(int pcPort, IPAddress? listenOn = null)
    {
        _port = pcPort + PortOffset;
        _listenOn = listenOn;
        _ = Task.Run(ListenLoop);
    }

    // Same key as the PC link. A new key (or none) drops every phone.
    public void SetKey(byte[]? master)
    {
        _master = master;
        if (master == null) try { _listener?.Stop(); } catch { }
        foreach (var p in Phones) Drop(p);
    }

    public void SendClipboard(string text, Phone? except = null)
    {
        _latest = Tuple.Create<string?, byte[]?, DateTime>(text, null, DateTime.UtcNow);
        Broadcast(MClip, w => w.Write(text), except);
    }

    public void SendImage(byte[] png, Phone? except = null)
    {
        _latest = Tuple.Create<string?, byte[]?, DateTime>(null, png, DateTime.UtcNow);
        Broadcast(MImage, w => w.Write(png), except);
    }

    static byte[]? LatestFrame(Tuple<string?, byte[]?, DateTime>? latest)
    {
        if (latest == null) return null;
        var (text, png, at) = latest;
        int age = (int)Math.Clamp((DateTime.UtcNow - at).TotalSeconds, 0, int.MaxValue);
        return Plain(MLatest, w =>
        {
            w.Write((byte)(text != null ? 0 : 1));
            w.Write(age);
            if (text != null) w.Write(text); else w.Write(png!);
        });
    }

    void Broadcast(byte type, Action<BinaryWriter> body, Phone? except)
    {
        var phones = Phones.Where(p => p != except).ToList();
        if (phones.Count == 0) return;
        var plain = Plain(type, body);
        foreach (var p in phones) p.Out.Writer.TryWrite(plain);
    }

    static byte[] Plain(byte type, Action<BinaryWriter>? body = null)
    {
        var ms = new MemoryStream();
        using (var w = new BinaryWriter(ms))
        {
            w.Write(type);
            body?.Invoke(w);
        }
        return ms.ToArray();
    }

    async Task ListenLoop()
    {
        while (true)
        {
            if (_master == null) { await Task.Delay(500); continue; }
            TcpListener? listener = null;
            try
            {
                listener = _listenOn == null ? TcpListener.Create(_port) : new TcpListener(_listenOn, _port);
                listener.Start();
                _listener = listener;
                while (_master != null) Accept(await listener.AcceptTcpClientAsync());
            }
            catch (Exception e) when (_master != null)
            {
                Error?.Invoke($"Phones cannot connect: port {_port} is busy ({e.Message})");
                await Task.Delay(10_000);
            }
            catch { }
            finally
            {
                _listener = null;
                try { listener?.Stop(); } catch { }
            }
        }
    }

    void Accept(TcpClient c)
    {
        if (!_handshakes.Wait(0)) { c.Dispose(); return; }
        _ = Task.Run(async () =>
        {
            try
            {
                var master = _master ?? throw new Link.HandshakeFailed(LinkIssue.NoPassphrase);
                var (tx, rx) = await Link.Authenticate(c, dialer: false, master, _id);
                if (!ReferenceEquals(master, _master)) { c.Dispose(); return; }
                Attach(new Phone(c, tx, rx));
            }
            catch
            {
                await Task.Delay(1000); // slow down guessing
                c.Dispose();
            }
            finally { _handshakes.Release(); }
        });
    }

    void Attach(Phone p)
    {
        try
        {
            var sock = p.Client.Client;
            sock.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.KeepAlive, true);
            sock.SetSocketOption(SocketOptionLevel.Tcp, SocketOptionName.TcpKeepAliveTime, 5);
            sock.SetSocketOption(SocketOptionLevel.Tcp, SocketOptionName.TcpKeepAliveInterval, 1);
            sock.SetSocketOption(SocketOptionLevel.Tcp, SocketOptionName.TcpKeepAliveRetryCount, 5);
        }
        catch { p.Dispose(); return; }
        lock (_lock) _phones.Add(p);
        p.Out.Writer.TryWrite(Plain(MName, w => w.Write(Environment.MachineName)));
        if (LatestFrame(_latest) is { } latest) p.Out.Writer.TryWrite(latest);
        _ = Task.Run(() => WriteLoop(p));
        _ = Task.Run(() => ReadLoop(p));
        PhonesChanged?.Invoke();
    }

    void Drop(Phone p)
    {
        bool removed;
        lock (_lock) removed = _phones.Remove(p);
        p.Dispose();
        if (removed) PhonesChanged?.Invoke();
    }

    async Task WriteLoop(Phone p)
    {
        try
        {
            var s = p.Client.GetStream();
            await foreach (var plain in p.Out.Reader.ReadAllAsync())
                await s.WriteAsync(LinkCrypto.Seal(p.Tx, p.TxCounter++, plain));
        }
        catch { }
        Drop(p);
    }

    async Task ReadLoop(Phone p)
    {
        try
        {
            var s = p.Client.GetStream();
            var head = new byte[4];
            while (true)
            {
                await s.ReadExactlyAsync(head);
                int len = BitConverter.ToInt32(head);
                if (len < LinkCrypto.CounterSize + LinkCrypto.TagSize + 1 || len > Link.MaxFrame + LinkCrypto.CounterSize + LinkCrypto.TagSize) break;
                var body = new byte[len];
                await s.ReadExactlyAsync(body);
                Dispatch(p, LinkCrypto.Open(p.Rx, p.RxCounter++, body));
            }
        }
        catch { }
        Drop(p);
    }

    void Dispatch(Phone p, byte[] body)
    {
        using var r = new BinaryReader(new MemoryStream(body));
        switch (r.ReadByte())
        {
            case MMove: Input.Move(r.ReadInt32(), r.ReadInt32()); break;
            case MButton: Input.Button(Math.Min((int)r.ReadByte(), 4), r.ReadBoolean()); break;
            case MWheel: Input.Wheel(r.ReadInt32(), r.ReadBoolean()); break;
            case MKey: KeyByVk(r.ReadUInt16(), r.ReadBoolean()); break;
            case MText: TypeText(r.ReadString()); break;
            case MClip: ClipboardReceived?.Invoke(p, r.ReadString()); break;
            case MImage: ImageReceived?.Invoke(p, r.ReadBytes(body.Length - 1)); break;
            case MName:
                var name = r.ReadString().Trim();
                p.Name = name.Length == 0 ? "Phone" : name.Length > 40 ? name[..40] : name;
                PhonesChanged?.Invoke();
                break;
            case MPing: p.Out.Writer.TryWrite([MPing]); break;
        }
    }
}
