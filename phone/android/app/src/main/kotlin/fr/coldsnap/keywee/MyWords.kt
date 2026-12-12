package fr.coldsnap.keywee

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The words Keywee learnt from you, kept on the phone only. Like Gboard, a word gets learnt three ways: you tap it as
 * you typed it in the top row, you type it (unchanged) a second time, or you undo its autocorrection with Backspace.
 * A learnt word is never autocorrected and shows in suggestions, the ones you use most first. Hold it in the top row
 * to forget it.
 */
class MyWords(private val c: Context) {
    /** [form] as you write it (Mouans, iPhone), [uses] how often you typed it, [learnt] once it counts as a word. */
    private class Entry(var form: String, var uses: Int, var learnt: Boolean)

    // by lowercase spelling, oldest first (so the oldest words never learnt are the first to go when it fills up)
    private val entries = LinkedHashMap<String, Entry>()

    /** Learnt words, lowercase: autocorrect leaves them alone. */
    val learnt: Set<String> get() = entries.filterValues { it.learnt }.keys

    init { reload() }

    /** Settings can wipe the list: read it again when a field opens. */
    fun reload() {
        entries.clear()
        plainCache = null
        val prefs = c.getSharedPreferences("keywee", Context.MODE_PRIVATE)
        try {
            prefs.getString("lexicon", null)?.let { raw ->
                val o = JSONObject(raw)
                for (k in o.keys()) { val a = o.getJSONArray(k); entries[k] = Entry(a.getString(0), a.getInt(1), a.getBoolean(2)) }
            }
        } catch (_: Exception) { entries.clear() }
        // words kept before 2.7.2 (by undoing a correction), lowercase only
        prefs.getStringSet("myWords", null)?.let { old ->
            for (w in old) if (w !in entries) entries[w] = Entry(w, 1, true)
            save()
            prefs.edit().remove("myWords").apply()
        }
    }

    private fun save() {
        plainCache = null
        // keep it small: the oldest words seen once and never learnt go first
        if (entries.size > 2000) {
            val drop = entries.entries.filter { !it.value.learnt }.take(entries.size - 2000).map { it.key }
            drop.forEach { entries.remove(it) }
        }
        val o = JSONObject()
        for ((k, e) in entries) o.put(k, JSONArray().put(e.form).put(e.uses).put(e.learnt))
        c.getSharedPreferences("keywee", Context.MODE_PRIVATE).edit().putString("lexicon", o.toString()).apply()
    }

    fun isLearnt(w: String) = entries[w.lowercase()]?.learnt == true

    /** You said this is a word (tapped it as typed, or undid its correction): learnt now. */
    fun learn(w: String) {
        val k = w.lowercase()
        val e = entries.remove(k) ?: Entry(w, 0, true)
        e.form = formOf(e.form, w); e.uses++; e.learnt = true
        entries[k] = e
        save()
    }

    /**
     * A word you finished and kept as typed. [unknown]: not in Keywee's list, so typing it a second time learns it.
     * A word already learnt just counts one more use (it rises in suggestions).
     */
    fun typed(w: String, unknown: Boolean) {
        val k = w.lowercase()
        val e = entries[k]
        if (e == null) { if (unknown) { entries[k] = Entry(w, 1, false); save() }; return }
        e.uses++
        e.form = formOf(e.form, w)
        if (!e.learnt && e.uses >= 2) e.learnt = true
        save()
    }

    /** How to write it from now on: as last typed, except a capital that only started a sentence (Bonjour → bonjour stays). */
    private fun formOf(old: String, w: String) = if (old.isNotEmpty() && w == old.replaceFirstChar { it.uppercase() }) old else w

    fun forget(w: String): Boolean {
        if (entries.remove(w.lowercase()) == null) return false
        save()
        return true
    }

    /** Learnt words that [typed] starts (and are longer), most used first, written as you write them. */
    fun complete(typed: String, n: Int = 3): List<String> {
        val p = GlideDecoder.plainOf(typed)
        if (p.isEmpty()) return emptyList()
        return entries.values.filter { it.learnt && it.form.length > typed.length && GlideDecoder.plainOf(it.form).startsWith(p) }
            .sortedByDescending { it.uses }.take(n)
            .map { if (typed[0].isUpperCase()) it.form.replaceFirstChar { ch -> ch.uppercase() } else it.form }
    }

    /** The learnt words, as tapped (for which letter likely comes next). */
    fun plains(): List<String> = plainCache ?: entries.values.filter { it.learnt }.map { GlideDecoder.plainOf(it.form) }
        .filter { it.isNotEmpty() }.also { plainCache = it }
    private var plainCache: List<String>? = null
}
