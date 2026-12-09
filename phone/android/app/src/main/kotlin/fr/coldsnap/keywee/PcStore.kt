package fr.coldsnap.keywee

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A paired PC: its name (as discovery announces it), addresses to try, phone port and the derived master key. */
data class Pc(val id: String, val name: String, val hosts: List<String>, val port: Int, val key: ByteArray) {
    fun toJson() = JSONObject().put("id", id).put("name", name).put("hosts", JSONArray(hosts)).put("port", port)
        .put("key", Base64.encodeToString(key, Base64.NO_WRAP))

    companion object {
        fun fromJson(o: JSONObject) = Pc(
            o.getString("id"), o.getString("name"),
            o.getJSONArray("hosts").let { a -> (0 until a.length()).map { a.getString(it) } },
            o.optInt("port", Protocol.DEFAULT_PC_PORT + Protocol.PHONE_PORT_OFFSET),
            Base64.decode(o.getString("key"), Base64.NO_WRAP),
        )
    }
}

/** What a QR code (or the manual form) says: see PhonePairForm.cs on the PC. */
data class PairRequest(val name: String, val hosts: List<String>, val port: Int, val passphrase: String) {
    companion object {
        fun parse(payload: String): PairRequest? {
            val u = Uri.parse(payload.trim())
            if (u.scheme != "keywee" || u.host != "pair") return null
            val pass = u.getQueryParameter("p") ?: return null
            return PairRequest(
                u.getQueryParameter("n") ?: "PC",
                (u.getQueryParameter("h") ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() },
                u.getQueryParameter("port")?.toIntOrNull() ?: (Protocol.DEFAULT_PC_PORT + Protocol.PHONE_PORT_OFFSET),
                pass,
            )
        }
    }
}

/** Paired PCs and small settings, in the app's private storage (backups are off for this app). */
class PcStore(context: Context) {
    private val prefs = context.getSharedPreferences("keywee", Context.MODE_PRIVATE)

    fun load(): List<Pc> = try {
        JSONArray(prefs.getString("pcs", "[]")).let { a -> (0 until a.length()).map { Pc.fromJson(a.getJSONObject(it)) } }
    } catch (e: Exception) { emptyList() }

    fun save(pcs: List<Pc>) = prefs.edit().putString("pcs", JSONArray(pcs.map { it.toJson() }).toString()).apply()

    /** Same name = same PC: re-pairing replaces it (new passphrase or addresses). */
    fun add(name: String, hosts: List<String>, port: Int, key: ByteArray): Pc {
        val pcs = load().toMutableList()
        val old = pcs.indexOfFirst { it.name.equals(name, ignoreCase = true) }
        val pc = Pc(if (old >= 0) pcs[old].id else UUID.randomUUID().toString(), name, hosts, port, key)
        if (old >= 0) pcs[old] = pc else pcs.add(pc)
        save(pcs)
        return pc
    }

    fun remove(id: String) = save(load().filter { it.id != id })

    fun updateHosts(id: String, hosts: List<String>) = save(load().map { if (it.id == id) it.copy(hosts = hosts) else it })

    var target: String?
        get() = prefs.getString("target", null)
        set(v) = prefs.edit().putString("target", v).apply()

    var pointerSpeed: Double
        get() = prefs.getFloat("speed", 1.6f).toDouble()
        set(v) = prefs.edit().putFloat("speed", v.toFloat()).apply()

    /** Strength of the Keywee keyboard's key buzz, 0 (off) to 1. Read by KeyboardView each time it opens. */
    var keyVibration: Double
        get() = prefs.getFloat("keyVibration", 0.35f).toDouble()
        set(v) = prefs.edit().putFloat("keyVibration", v.toFloat()).apply()

    /** Milliseconds a key is held before its symbol pops up on the Keywee keyboard. */
    var holdDelay: Double
        get() = prefs.getFloat("holdDelay", 180f).toDouble()
        set(v) = prefs.edit().putFloat("holdDelay", v.toFloat()).apply()

    /** Air in dp between the Keywee keyboard's bottom row and the gesture bar. */
    var kbLift: Double
        get() = prefs.getFloat("kbLift", 8f).toDouble()
        set(v) = prefs.edit().putFloat("kbLift", v.toFloat()).apply()

    /** Screenshots taken on the phone go on the clipboard (PCs and the keyboard's top row) by themselves. */
    var screenshots: Boolean
        get() = prefs.getBoolean("screenshots", true)
        set(v) = prefs.edit().putBoolean("screenshots", v).apply()

    var naturalScroll: Boolean
        get() = prefs.getBoolean("natural", true)
        set(v) = prefs.edit().putBoolean("natural", v).apply()

    var startOnBoot: Boolean
        get() = prefs.getBoolean("boot", true)
        set(v) = prefs.edit().putBoolean("boot", v).apply()

    val deviceId: ByteArray
        get() {
            val s = prefs.getString("deviceId", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("deviceId", it).apply() }
            val u = UUID.fromString(s)
            return java.nio.ByteBuffer.allocate(16).putLong(u.mostSignificantBits).putLong(u.leastSignificantBits).array()
        }
}
