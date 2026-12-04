using System.Buffers.Binary;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;

namespace Keywee;

// Pairing two PCs without typing the passphrase (2.4). The PC you sit at (the asker) dials the other one on TCP
// port + 3 (24803); both show the same 6-digit code, and when the other PC's user presses Pair, it sends its
// passphrase over the exchange, so the asker joins it (phones already paired with the other PC keep working).
//
// Numeric comparison over ECDH P-256 with a commitment, so a machine in the middle cannot pick keys that make
// the two codes match (it would have to guess the 1-in-a-million code before seeing the other key):
//   asker -> other: "KWPAIR1", SHA-256(askerKey || nonce), asker name
//   other -> asker: other key, other name
//   asker -> other: asker key, nonce            (other checks the commitment)
//   both:           secret = ECDH; code and key = HKDF(secret, SHA-256(askerKey || otherKey || nonce))
//   other -> asker: [1] + AES-GCM(passphrase) once its user presses Pair, or [0]
// Frames: uint16 little-endian length + bytes, at most 1 KiB each.
sealed class PairService
{
    public const int PortOffset = 3;
    const int MaxFrame = 1024;
    static readonly byte[] Magic = "KWPAIR1"u8.ToArray(), Aad = "Keywee pair v1"u8.ToArray(),
        InfoKey = "Keywee pair v1 key"u8.ToArray(), InfoCode = "Keywee pair v1 code"u8.ToArray();
    static readonly TimeSpan StepTimeout = TimeSpan.FromSeconds(10), AnswerTimeout = TimeSpan.FromSeconds(120);

    public sealed class PairFailed(string message) : Exception(message);

    // Shows the request to this PC's user: (asker name, asker address, code, cancelled when the asker gives up) -> Pair?
    public Func<string, string, string, CancellationToken, Task<bool>>? Ask { get; set; }
    // This PC's passphrase, sent when the user accepts (made first if there is none).
    public Func<Task<string>>? Secret { get; set; }
    public event Action<string>? Error;

    readonly SemaphoreSlim _one = new(1);

    public void Start(int pcPort, IPAddress? listenOn = null) => _ = Task.Run(() => ListenLoop(pcPort + PortOffset, listenOn));

    async Task ListenLoop(int port, IPAddress? listenOn)
    {
        for (int attempt = 0; ; attempt++)
        {
            TcpListener listener;
            try
            {
                listener = new TcpListener(listenOn ?? IPAddress.Any, port);
                listener.Start();
            }
            catch (Exception e)
            {
                if (attempt == 3) Error?.Invoke($"Pairing cannot use TCP port {port}: {e.Message}");
                await Task.Delay(TimeSpan.FromSeconds(Math.Min(30, 2 + attempt * 2)));
                continue;
            }
            while (true)
            {
                TcpClient client;
                try { client = await listener.AcceptTcpClientAsync(); }
                catch { break; }
                _ = Task.Run(() => Answer(client));
            }
        }
    }

    // ---- the other PC: someone asks to pair with us ----

    async Task Answer(TcpClient client)
    {
        using var conn = client;
        if (!await _one.WaitAsync(0)) return; // one request at a time; the rest are dropped
        try
        {
            client.NoDelay = true;
            var s = client.GetStream();
            using var step = new CancellationTokenSource(StepTimeout);
            if (!(await Read(s, step.Token)).AsSpan().SequenceEqual(Magic)) return;
            var commit = await Read(s, step.Token);
            var askerName = Name(await Read(s, step.Token));
            if (commit.Length != 32) return;

            using var me = ECDiffieHellman.Create(ECCurve.NamedCurves.nistP256);
            var myKey = me.ExportSubjectPublicKeyInfo();
            await Write(s, myKey, step.Token);
            await Write(s, Encoding.UTF8.GetBytes(Environment.MachineName), step.Token);

            var askerKey = await Read(s, step.Token);
            var nonce = await Read(s, step.Token);
            if (nonce.Length != 16 || !CryptographicOperations.FixedTimeEquals(commit, SHA256.HashData((byte[])[.. askerKey, .. nonce]))) return;
            var (code, key) = Derive(me, askerKey, askerKey, myKey, nonce);

            var ip = (client.Client.RemoteEndPoint as IPEndPoint)?.Address is { } a ? (a.IsIPv4MappedToIPv6 ? a.MapToIPv4() : a).ToString() : "?";
            using var gone = new CancellationTokenSource(AnswerTimeout);
            _ = s.ReadAsync(new byte[1], gone.Token).AsTask().ContinueWith(_ => { try { gone.Cancel(); } catch (ObjectDisposedException) { } });// the asker cancelled or left
            bool yes = Ask != null && await Ask(askerName, ip, code, gone.Token);
            if (gone.IsCancellationRequested) return;
            using var send = new CancellationTokenSource(StepTimeout);
            if (!yes || Secret == null) { await Write(s, [0], send.Token); return; }
            var secret = Encoding.UTF8.GetBytes(await Secret());
            await Write(s, [1, .. Seal(key, secret)], send.Token);
        }
        catch { } // a broken or rude request: nothing to tell the user
        finally { _one.Release(); }
    }

    // ---- this PC asks another one ----

    // Returns the other PC's passphrase. showCode gets (code, other PC's name) once both sides know it.
    public static async Task<string> Request(string host, int pcPort, Action<string, string> showCode, CancellationToken ct)
    {
        using var client = new TcpClient();
        using (var connect = CancellationTokenSource.CreateLinkedTokenSource(ct))
        {
            connect.CancelAfter(StepTimeout);
            try { await client.ConnectAsync(host, pcPort + PortOffset, connect.Token); }
            catch (OperationCanceledException) when (!ct.IsCancellationRequested) { throw new PairFailed("The other computer did not answer. Is Keywee 2.4 or newer running on it?"); }
            catch (SocketException) { throw new PairFailed("The other computer did not answer. Update Keywee on it to 2.4 or newer, or check its firewall."); }
        }
        client.NoDelay = true;
        var s = client.GetStream();
        try
        {
            using var me = ECDiffieHellman.Create(ECCurve.NamedCurves.nistP256);
            var myKey = me.ExportSubjectPublicKeyInfo();
            var nonce = RandomNumberGenerator.GetBytes(16);
            using var step = CancellationTokenSource.CreateLinkedTokenSource(ct);
            step.CancelAfter(StepTimeout);
            await Write(s, Magic, step.Token);
            await Write(s, SHA256.HashData((byte[])[.. myKey, .. nonce]), step.Token);
            await Write(s, Encoding.UTF8.GetBytes(Environment.MachineName), step.Token);
            var otherKey = await Read(s, step.Token);
            var otherName = Name(await Read(s, step.Token));
            await Write(s, myKey, step.Token);
            await Write(s, nonce, step.Token);
            var (code, key) = Derive(me, otherKey, myKey, otherKey, nonce);
            showCode(code, otherName);

            using var wait = CancellationTokenSource.CreateLinkedTokenSource(ct);
            wait.CancelAfter(AnswerTimeout + StepTimeout);
            var answer = await Read(s, wait.Token);
            if (answer.Length == 0 || answer[0] != 1) throw new PairFailed($"{otherName} did not accept.");
            var secret = Pairing.Normalize(Encoding.UTF8.GetString(Open(key, answer.AsSpan(1))));
            if (secret.Length < Pairing.MinLength) throw new PairFailed("The other computer sent no passphrase.");
            return secret;
        }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested) { throw new PairFailed("The other computer stopped answering."); }
        catch (Exception e) when (e is IOException or SocketException or EndOfStreamException) { throw new PairFailed("The other computer cancelled, or the connection dropped."); }
        catch (CryptographicException) { throw new PairFailed("Pairing failed: the reply could not be checked. Try again."); }
    }

    // ---- shared ----

    static (string code, byte[] key) Derive(ECDiffieHellman me, byte[] otherKey, byte[] askerKey, byte[] answerKey, byte[] nonce)
    {
        using var other = ECDiffieHellman.Create();
        other.ImportSubjectPublicKeyInfo(otherKey, out _);
        var secret = me.DeriveRawSecretAgreement(other.PublicKey);
        var salt = SHA256.HashData((byte[])[.. askerKey, .. answerKey, .. nonce]);
        var n = BinaryPrimitives.ReadUInt32BigEndian(LinkCrypto.Hkdf(secret, salt, InfoCode, 4)) % 1_000_000;
        var digits = n.ToString("D6");
        return ($"{digits[..3]} {digits[3..]}", LinkCrypto.Hkdf(secret, salt, InfoKey, 32));
    }

    static byte[] Seal(byte[] key, byte[] plain)
    {
        using var aes = new AesGcm(key, 16);
        var nonce = RandomNumberGenerator.GetBytes(12);
        var ct = new byte[plain.Length];
        var tag = new byte[16];
        aes.Encrypt(nonce, plain, ct, tag, Aad);
        return [.. nonce, .. ct, .. tag];
    }

    static byte[] Open(byte[] key, ReadOnlySpan<byte> box)
    {
        if (box.Length < 28) throw new CryptographicException("short");
        using var aes = new AesGcm(key, 16);
        var plain = new byte[box.Length - 28];
        aes.Decrypt(box[..12], box[12..^16], box[^16..], plain, Aad);
        return plain;
    }

    static string Name(byte[] b)
    {
        var n = Encoding.UTF8.GetString(b).Trim();
        n = new string(n.Where(c => !char.IsControl(c)).ToArray());
        return n.Length == 0 ? "?" : n.Length > 64 ? n[..64] : n;
    }

    static async Task Write(Stream s, byte[] data, CancellationToken ct)
    {
        var frame = new byte[2 + data.Length];
        BinaryPrimitives.WriteUInt16LittleEndian(frame, (ushort)data.Length);
        data.CopyTo(frame, 2);
        await s.WriteAsync(frame, ct);
    }

    static async Task<byte[]> Read(Stream s, CancellationToken ct)
    {
        var len = new byte[2];
        await s.ReadExactlyAsync(len, ct);
        int n = BinaryPrimitives.ReadUInt16LittleEndian(len);
        if (n > MaxFrame) throw new IOException("frame too large");
        var data = new byte[n];
        await s.ReadExactlyAsync(data, ct);
        return data;
    }
}
