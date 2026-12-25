package fr.coldsnap.keywee

import android.content.Context
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Hears the PCs' LAN beacons (UDP 24801, "SHAREKM1|<id>|<tcp port>|<computer name>", see Discovery.cs), so a
 * paired PC is found again when its address changes, and unpaired ones can be listed.
 */
class Discovery(private val context: Context, private val onChange: () -> Unit) {
    data class Seen(val name: String, val address: String, val pcPort: Int, val at: Long)

    private val seen = ConcurrentHashMap<String, Seen>()
    /** The listening now going on; a stopped one never comes back, even if its thread is slow to end. */
    private class Run { @Volatile var on = true; @Volatile var socket: DatagramSocket? = null }
    private var run: Run? = null
    private var lock: WifiManager.MulticastLock? = null

    val pcs: List<Seen> get() = seen.values.filter { System.currentTimeMillis() - it.at < 10_000 }.sortedBy { it.name.lowercase() }

    fun addressesOf(name: String): List<String> = pcs.filter { it.name.equals(name, ignoreCase = true) }.map { it.address }

    /**
     * Listens until [stop]. The multicast lock lets all of the Wi-Fi's chatter through to the phone and keeps waking
     * it (his battery, 2026-12-25): only ever hold it for a short while, never with the phone locked. See Hub.listen.
     */
    @Synchronized fun start() {
        if (run != null) return
        val r = Run().also { run = it }
        lock = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createMulticastLock("keywee-discovery").apply { setReferenceCounted(false); acquire() }
        thread(name = "keywee-discovery", isDaemon = true) {
            while (r.on) {
                try {
                    val s = DatagramSocket(null).apply { reuseAddress = true; broadcast = true; bind(InetSocketAddress(Protocol.DISCOVERY_PORT)) }
                    r.socket = s
                    if (!r.on) s.close()
                    val buf = ByteArray(600)
                    while (r.on) {
                        val p = DatagramPacket(buf, buf.size)
                        s.receive(p)
                        val parts = String(p.data, 0, p.length, Charsets.UTF_8).split('|', limit = 4)
                        if (parts.size != 4 || parts[0] != "SHAREKM1") continue
                        val port = parts[2].toIntOrNull() ?: continue
                        val before = seen[parts[1]]
                        seen[parts[1]] = Seen(parts[3].take(64), p.address.hostAddress ?: continue, port, System.currentTimeMillis())
                        if (before == null || before.address != p.address.hostAddress || System.currentTimeMillis() - before.at > 10_000) onChange()
                    }
                } catch (_: Exception) {
                    if (r.on) Thread.sleep(3000)
                }
            }
        }
    }

    @Synchronized fun stop() {
        val r = run ?: return
        run = null
        r.on = false
        try { r.socket?.close() } catch (_: Exception) {}
        try { lock?.release() } catch (_: Exception) {}
        lock = null
    }
}
