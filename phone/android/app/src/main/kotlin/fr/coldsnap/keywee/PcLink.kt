package fr.coldsnap.keywee

import android.os.SystemClock
import android.util.Log
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * One PC: dials its addresses in turn, keeps the encrypted link up (reconnects after Wi-Fi drops or PC restarts),
 * sends input and clipboard, hands what the PC sends to [onMessage].
 */
class PcLink(
    @Volatile var pc: Pc,
    private val deviceId: ByteArray,
    private val deviceName: String,
    private val hostsHint: () -> List<String>,
    private val onState: (PcLink) -> Unit,
    private val onMessage: (PcLink, ByteArray) -> Unit,
) {
    enum class State { Connecting, Connected, Failed }

    @Volatile var state = State.Connecting; private set
    @Volatile var problem: String? = null; private set
    @Volatile var pcName: String = pc.name; private set
    @Volatile private var running = true
    @Volatile private var socket: Socket? = null
    @Volatile private var session: Protocol.Session? = null
    // One queue per connection: a writer left over from a dropped connection must not eat the next one's messages.
    @Volatile private var out = LinkedBlockingQueue<ByteArray>()
    private var wake = Object()
    /** When the PC last sent anything (SystemClock.elapsedRealtime), to tell a live link from a dead socket. */
    @Volatile private var lastRx = 0L
    @Volatile private var checking = false
    @Volatile private var wasUp = false
    /** When the last connection came up (elapsedRealtime), 0 before the first. */
    @Volatile var upSince = 0L; private set

    init { thread(name = "keywee-link-${pc.name}", isDaemon = true) { loop() } }

    fun stop() {
        running = false
        try { socket?.close() } catch (_: Exception) {}
        out.offer(ByteArray(0))
    }

    /**
     * Try again now (the keyboard or the app opened, Wi-Fi came back). A link that looks connected is checked too:
     * after sleep or a Wi-Fi change the socket can be dead while it still says connected, and nothing would arrive
     * until the 45 s read timeout. The PC answers a ping at once, so no answer within 3 s means: dial again now.
     */
    fun poke() {
        synchronized(wake) { (wake as Object).notifyAll() }
        if (state != State.Connected || checking) return
        val s = socket ?: return
        val asked = SystemClock.elapsedRealtime()
        if (asked - lastRx < 2000) return // heard from it just now
        checking = true
        out.offer(Protocol.Msg(Protocol.M_PING).bytes())
        thread(isDaemon = true) {
            try {
                Thread.sleep(3000)
                if (lastRx < asked && socket === s) {
                    Log.d("Keywee", "link ${pc.name}: no answer to a ping, dialling again")
                    try { s.close() } catch (_: Exception) {}
                }
            } finally { checking = false }
        }
    }

    fun send(msg: ByteArray) {
        if (state == State.Connected) out.offer(msg)
    }

    private fun setState(s: State, why: String? = null) {
        state = s
        problem = why
        onState(this)
    }

    private fun loop() {
        var backoff = 1000L
        while (running) {
            val hosts = (hostsHint() + pc.hosts).distinct()
            var connected = false
            for (host in hosts) {
                if (!running) return
                try {
                    run(host)
                    connected = true
                    wasUp = false
                    backoff = 1000L
                    break
                } catch (e: Protocol.HandshakeException) {
                    setState(State.Failed, e.message)
                    connected = true // a wrong passphrase will not fix itself by trying other addresses
                    backoff = 15_000L
                    break
                } catch (e: Exception) {
                    Log.d("Keywee", "link $host: ${e.message}")
                    // it was up and dropped (Wi-Fi change, PC asleep): retry soon, not after an old long wait
                    if (wasUp) { wasUp = false; backoff = 500L; break }
                }
            }
            if (!running) return
            if (state == State.Connected || !connected) setState(if (problem != null && state == State.Failed) State.Failed else State.Connecting)
            synchronized(wake) { try { (wake as Object).wait(backoff) } catch (_: InterruptedException) {} }
            backoff = (backoff * 2).coerceAtMost(60_000L) // opening the keyboard or the app dials at once (poke)
        }
    }

    /** Returns when the link drops (throws before it is up). */
    private fun run(host: String) {
        val s = Socket()
        socket = s
        try {
            s.connect(InetSocketAddress(host, pc.port), 3000)
            s.tcpNoDelay = true
            s.keepAlive = true
            s.soTimeout = 6000
            val input = DataInputStream(s.getInputStream().buffered())
            val output = BufferedOutputStream(s.getOutputStream())
            val sess = Protocol.handshake(input, output, pc.key, deviceId)
            session = sess
            s.soTimeout = 45_000 // the PC answers our pings, so silence this long means it is gone
            val queue = LinkedBlockingQueue<ByteArray>()
            queue.offer(Protocol.Msg(Protocol.M_NAME).str(deviceName).bytes())
            out = queue
            lastRx = SystemClock.elapsedRealtime()
            upSince = lastRx
            wasUp = true
            setState(State.Connected)
            val writer = thread(name = "keywee-write", isDaemon = true) {
                try {
                    while (running && !s.isClosed) {
                        val m = queue.poll(15, TimeUnit.SECONDS) ?: Protocol.Msg(Protocol.M_PING).bytes()
                        if (m.isEmpty()) break
                        output.write(sess.seal(m))
                        if (queue.isEmpty()) output.flush()
                    }
                } catch (_: Exception) {}
                try { s.close() } catch (_: Exception) {}
            }
            try {
                while (running) {
                    val len = Protocol.readLe32(input)
                    if (len < 25 || len > Protocol.MAX_FRAME + 24) break
                    val body = ByteArray(len).also { input.readFully(it) }
                    lastRx = SystemClock.elapsedRealtime()
                    val plain = sess.open(body)
                    if (plain[0].toInt() == Protocol.M_NAME) pcName = Protocol.readStr(plain, 1).also { onState(this) }
                    else onMessage(this, plain)
                }
            } finally {
                session = null
                queue.offer(ByteArray(0)) // stops this connection's writer
                try { s.close() } catch (_: Exception) {}
                writer.join(500)
            }
        } finally {
            try { s.close() } catch (_: Exception) {}
            socket = null
        }
    }
}
