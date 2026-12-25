package fr.coldsnap.keywee

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Everything the app does, shared by the service, the activities and the Flutter UI: the paired PCs and their
 * links, which PC the touchpad drives, and the clipboard sync (dedup by hash so entries never bounce around).
 */
object Hub {
    private lateinit var app: Context
    lateinit var store: PcStore; private set
    private lateinit var discovery: Discovery
    private val links = ConcurrentHashMap<String, PcLink>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val recent = ArrayDeque<String>()

    /** A recent copy (phone or PC), for the keyboard's top row. Memory only: gone when the app process ends. */
    class Recent(val item: ClipItem, val fromPc: String?) {
        @Volatile var thumb: android.graphics.Bitmap? = null
        /** A small copy of the picture (about 96 px high), made once. Null for text. */
        fun thumbnail(): android.graphics.Bitmap? {
            thumb?.let { return it }
            val b = item.image ?: return null
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, o)
            var sample = 1
            while (o.outHeight / (sample * 2) >= 96) sample *= 2
            return android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size,
                android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })?.also { thumb = it }
        }
    }
    private val history = ArrayDeque<Recent>()
    val recentClips: List<Recent> get() = synchronized(history) { history.toList() }

    private fun addHistory(item: ClipItem, from: String?) {
        synchronized(history) {
            if (history.firstOrNull()?.item?.hash == item.hash) return
            history.removeAll { it.item.hash == item.hash }
            history.addFirst(Recent(item, from))
            // the Clipboard tab lists up to 20; pictures are heavy, so only the 6 latest are kept
            while (history.size > 20) history.removeLast()
            history.filter { it.item.image != null }.drop(6).forEach { history.remove(it) }
        }
        changed()
    }
    /**
     * A copy held in the top row or the Clipboard tab: it leaves the list. Its hash stays remembered, so the PC's
     * catch-up or an echo can't bring it back; copying it again does.
     */
    fun forget(e: Recent) {
        synchronized(history) { history.removeAll { it.item.hash == e.item.hash } }
        changed()
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile var lastClipNote: String? = null; private set
    @Volatile private var running = false
    /** When something was last copied on the phone itself (elapsedRealtime), 0 if not since the app started. */
    @Volatile private var lastLocalCopy = 0L
    private var netCallback: android.net.ConnectivityManager.NetworkCallback? = null
    val isRunning get() = running

    fun init(c: Context) {
        if (::app.isInitialized) return
        app = c.applicationContext
        store = PcStore(app)
        discovery = Discovery(app) { changed(); links.values.forEach { it.poke() } }
        val f = android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF).apply {
            addAction(android.content.Intent.ACTION_SCREEN_ON); addAction(android.content.Intent.ACTION_USER_PRESENT)
        }
        app.registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) = refresh(screenOff = i.action == android.content.Intent.ACTION_SCREEN_OFF)
        }, f)
    }

    val hasPcs: Boolean get() = store.load().isNotEmpty()

    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)

    private var pending = false
    /** Coalesces bursts of changes into one UI update. */
    fun changed() {
        synchronized(this) { if (pending) return; pending = true }
        main.postDelayed({ synchronized(this) { pending = false }; listeners.forEach { it() } }, 50)
    }

    private val deviceName: String
        get() = Settings.Global.getString(app.contentResolver, "device_name")?.takeIf { it.isNotBlank() } ?: Build.MODEL

    // Who needs the links: the keyboard (when it is the one in use), else the background service, and the app
    // while it is open. They stay up while anyone does and the phone is unlocked: locked, Keywee does nothing at all
    // (his ask, 2026-12-25, it drained the battery). The PC sends its latest copy again on every connect.
    private val owners = HashSet<String>()

    @Synchronized fun acquire(owner: String) {
        owners += owner
        refresh()
    }

    private fun unlocked() = app.getSystemService(android.os.PowerManager::class.java).isInteractive &&
        !app.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked

    /** Links up or down, by who needs them and whether the phone is unlocked. */
    @Synchronized private fun refresh(screenOff: Boolean = false) {
        if (owners.isEmpty() || screenOff || !unlocked()) stop()
        else if (hasPcs) start()
        else if ("app" in owners) listen() // nothing paired yet: the app lists the PCs it hears
    }

    private val stopListening = Runnable { synchronized(this) { if ("app" !in owners) discovery.stop() } }
    /** Hears the PCs' beacons for a moment (one may have a new address), or as long as the app is open. */
    private fun listen() {
        discovery.start()
        main.removeCallbacks(stopListening)
        main.postDelayed(stopListening, 20_000)
    }

    @Synchronized fun release(owner: String) {
        owners -= owner
        if (owners.isEmpty()) stop()
        else if (owner == "app") main.postDelayed(stopListening, 20_000)
    }

    /** True when the Keywee keyboard is the phone's keyboard in use. */
    fun keyboardActive(c: Context): Boolean =
        Settings.Secure.getString(c.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.startsWith(c.packageName + "/") == true

    /** Links to every paired PC, discovery on. */
    @Synchronized private fun start() {
        if (running) return
        running = true
        listen()
        store.load().forEach { open(it) }
        watchNetwork()
        changed()
    }

    /** Wi-Fi came back or changed: check the links now instead of waiting for a timeout. */
    private fun watchNetwork() {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) { main.postDelayed({ pokeAll() }, 500) }
            override fun onLost(network: android.net.Network) { main.postDelayed({ pokeAll() }, 500) }
        }
        try { cm.registerDefaultNetworkCallback(cb); netCallback = cb } catch (_: Exception) {}
    }

    @Synchronized private fun stop() {
        main.removeCallbacks(stopListening)
        discovery.stop()
        if (!running) return
        running = false
        links.values.forEach { it.stop() }
        links.clear()
        netCallback?.let { cb ->
            try { (app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).unregisterNetworkCallback(cb) } catch (_: Exception) {}
        }
        netCallback = null
        changed()
    }

    private fun open(pc: Pc) {
        links.remove(pc.id)?.stop()
        links[pc.id] = PcLink(pc, store.deviceId, deviceName, { discovery.addressesOf(pc.name) }, { changed(); if (it.state == PcLink.State.Connected) sendUnsent(it) }, ::onMessage)
    }

    /** The keyboard or the app opened, or the network changed: check the links now. */
    @Synchronized fun pokeAll() {
        refresh()
        if (!running) return
        if (connectedCount() < links.size) listen()
        links.values.forEach { it.poke() }
    }

    /** Copied on the phone while the link was still coming up (just unlocked): goes out as soon as it is. */
    private var unsent: Pair<ClipItem, Long>? = null
    private fun sendUnsent(to: PcLink) {
        val (item, at) = synchronized(this) { unsent.also { unsent = null } } ?: return
        if (android.os.SystemClock.elapsedRealtime() - at < 30_000) to.send(clipMsg(item))
    }

    /** Pairs from a QR payload or the manual form. Derives the key off the main thread; [done] gets an error or null. */
    fun pair(req: PairRequest, done: (String?) -> Unit) {
        val pass = Protocol.normalize(req.passphrase)
        if (pass.length < 8) { done("The passphrase has at least 8 characters."); return }
        if (req.hosts.isEmpty() && discovery.addressesOf(req.name).isEmpty()) { done("Enter the PC's address (shown in Keywee's Settings on the PC)."); return }
        thread(isDaemon = true) {
            val key = Protocol.deriveMaster(pass)
            val pc = store.add(req.name, req.hosts, req.port, key)
            if (store.target == null) store.target = pc.id
            synchronized(this) { if (running) open(pc) else if (owners.isNotEmpty()) start() }
            main.post { done(null); changed() }
        }
    }

    fun remove(id: String) {
        links.remove(id)?.stop()
        store.remove(id)
        if (store.target == id) store.target = store.load().firstOrNull()?.id
        changed()
    }

    fun select(id: String) { store.target = id; changed() }

    private fun target(): PcLink? {
        val t = store.target
        return (if (t != null) links[t] else null)?.takeIf { it.state == PcLink.State.Connected }
            ?: links.values.firstOrNull { it.state == PcLink.State.Connected }
    }

    // ---- input, to the selected PC ----

    fun move(dx: Int, dy: Int) { if (dx != 0 || dy != 0) target()?.send(Protocol.Msg(Protocol.M_MOVE).i32(dx).i32(dy).bytes()) }
    fun button(id: Int, down: Boolean) = target()?.send(Protocol.Msg(Protocol.M_BUTTON).u8(id).bool(down).bytes())
    fun wheel(delta: Int, horizontal: Boolean) { if (delta != 0) target()?.send(Protocol.Msg(Protocol.M_WHEEL).i32(delta).bool(horizontal).bytes()) }
    fun key(vk: Int, up: Boolean) = target()?.send(Protocol.Msg(Protocol.M_KEY).u16(vk).bool(up).bytes())
    fun text(s: String) { if (s.isNotEmpty()) target()?.send(Protocol.Msg(Protocol.M_TEXT).str(s).bytes()) }

    // ---- clipboard ----

    @Synchronized private fun remember(hash: String): Boolean {
        if (recent.contains(hash)) return false
        recent.addFirst(hash)
        while (recent.size > 8) recent.removeLast()
        return true
    }

    private fun clipMsg(item: ClipItem) =
        if (item.text != null) Protocol.Msg(Protocol.M_CLIP).str(item.text).bytes()
        else Protocol.Msg(Protocol.M_IMAGE).raw(item.image!!).bytes()

    /** Something copied on the phone: to every connected PC. False if it was already shared (or came from a PC). */
    fun share(item: ClipItem, except: PcLink? = null): Boolean {
        if (!remember(item.hash)) return false
        if (except == null) lastLocalCopy = android.os.SystemClock.elapsedRealtime()
        addHistory(item, except?.pcName)
        val msg = clipMsg(item)
        val sent = links.values.filter { it !== except && it.state == PcLink.State.Connected }
        sent.forEach { it.send(msg) }
        if (except == null) {
            synchronized(this) { unsent = if (sent.isEmpty()) item to lastLocalCopy else null }
            lastClipNote = (if (item.text != null) "Text" else "Picture") + if (sent.isEmpty()) " not sent: no PC connected" else " sent to " + sent.joinToString { it.pcName }
            changed()
        }
        return true
    }

    /** Reads the phone's clipboard (needs a focused window of ours) and shares it. Returns a short message. */
    fun shareClipboardNow(c: Context, force: Boolean = false): String {
        val item = ClipboardBridge.read(c) ?: return "Nothing to send: the clipboard is empty"
        if (force) synchronized(this) { recent.remove(item.hash) }
        addHistory(item, null)
        if (connectedCount() == 0) return "No PC connected"
        return if (share(item)) lastClipNote ?: "Sent" else "Already on your PCs"
    }

    /** A screenshot just taken on the phone: to every connected PC, the keyboard's top row and the phone's clipboard. */
    fun screenshot(item: ClipItem) {
        share(item)
        lastClipNote = "Screenshot " + if (connectedCount() == 0) "copied (no PC connected)" else "copied to " +
            links.values.filter { it.state == PcLink.State.Connected }.joinToString { it.pcName }
        changed()
        main.post { try { ClipboardBridge.write(app, item, "Screenshot") } catch (_: Exception) {} }
    }

    private fun onMessage(from: PcLink, plain: ByteArray) {
        if (plain[0].toInt() == Protocol.M_LATEST) { onLatest(from, plain); return }
        val item = when (plain[0].toInt()) {
            Protocol.M_CLIP -> ClipItem.text(Protocol.readStr(plain, 1))
            Protocol.M_IMAGE -> ClipItem.image(plain.copyOfRange(1, plain.size))
            else -> return
        }
        if (!share(item, except = from)) return // already seen: also stops echoes
        main.post {
            try { ClipboardBridge.write(app, item) } catch (_: Exception) {}
            lastClipNote = (if (item.text != null) "Text" else "Picture") + " copied from ${from.pcName}"
            changed()
        }
    }

    /**
     * The PC's latest copy, sent when the link comes up: it may have been made while the phone was asleep or the
     * link was down. Already seen: nothing. Otherwise it joins the copies list, and goes on the phone's clipboard
     * too when it is newer than anything copied on the phone (both ages are measured locally, no clock to agree on)
     * and not older than 30 minutes.
     */
    private fun onLatest(from: PcLink, plain: ByteArray) {
        if (plain.size < 6) return
        val ageMs = Protocol.le32At(plain, 2).toLong().coerceAtLeast(0) * 1000
        val item = if (plain[1].toInt() == 0) ClipItem.text(Protocol.readStr(plain, 6)) else ClipItem.image(plain.copyOfRange(6, plain.size))
        val seen = synchronized(history) { history.any { it.item.hash == item.hash } }
        if (seen || !remember(item.hash)) return
        addHistory(item, from.pcName)
        val sinceLocal = if (lastLocalCopy == 0L) Long.MAX_VALUE else android.os.SystemClock.elapsedRealtime() - lastLocalCopy
        if (ageMs > 30 * 60_000L || ageMs >= sinceLocal) return
        main.post {
            try { ClipboardBridge.write(app, item) } catch (_: Exception) {}
            lastClipNote = (if (item.text != null) "Text" else "Picture") + " copied from ${from.pcName}"
            changed()
        }
    }

    fun connectedCount() = links.values.count { it.state == PcLink.State.Connected }

    // ---- state for the UI and the notification ----

    fun stateJson(): String {
        val pcs = store.load()
        val target = target()?.pc?.id ?: store.target
        val arr = JSONArray()
        pcs.forEach { pc ->
            val l = links[pc.id]
            arr.put(JSONObject().put("id", pc.id).put("name", l?.pcName ?: pc.name)
                .put("state", l?.state?.name ?: "Off").put("problem", l?.problem ?: JSONObject.NULL)
                .put("selected", pc.id == target))
        }
        val unpaired = JSONArray()
        discovery.pcs.filter { s -> pcs.none { it.name.equals(s.name, true) } }.forEach {
            unpaired.put(JSONObject().put("name", it.name).put("address", it.address).put("port", it.pcPort + Protocol.PHONE_PORT_OFFSET))
        }
        return JSONObject().put("pcs", arr).put("found", unpaired).put("clip", lastClipNote ?: JSONObject.NULL)
            .put("speed", store.pointerSpeed).put("natural", store.naturalScroll).put("boot", store.startOnBoot)
            .put("keyVibration", store.keyVibration).put("holdDelay", store.holdDelay).put("kbLift", store.kbLift)
            .put("screenshots", store.screenshots).put("screenshotsAllowed", Screenshots.allowed(app)).toString()
    }

    fun summary(): String {
        val connected = links.values.filter { it.state == PcLink.State.Connected }.map { it.pcName }
        return if (connected.isEmpty()) "Looking for your PCs" else "Connected to " + connected.joinToString()
    }
}
