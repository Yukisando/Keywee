package fr.coldsnap.keywee

import android.content.Context
import android.graphics.PointF
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln

/**
 * Glide typing: finds the words whose path over the keys looks like the finger's trace. French and English words
 * (assets/words.txt, FrequencyWords, CC BY-SA 4.0), all on the phone. A word must start near where the finger
 * landed, end near where it lifted, and pass near each of its letters in order; among those, the closest shape
 * wins, nudged by how common the word is.
 */
class GlideDecoder(context: Context) {
    /** [fr] and [en]: how common the word is in each language (natural-log scale, 0 = not used there). */
    private class Word(val text: String, val keys: String, val fr: Float, val en: Float) {
        /** How common for someone writing French with weight [lambda] (and English with the rest). */
        fun freq(lambda: Float): Float {
            val p = (if (fr > 0) lambda * exp(fr.toDouble()) else 0.0) + (if (en > 0) (1 - lambda) * exp(en.toDouble()) else 0.0)
            return if (p > 0) ln(p).toFloat() else 0f
        }
    }

    // words by (first key, last key) of their key path, and by spelling (to tell which language you are writing)
    private val buckets = HashMap<Int, MutableList<Word>>()
    private val byText = HashMap<String, Word>()
    @Volatile var ready = false; private set

    init {
        Thread {
            try {
                context.assets.open("words.txt").bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (line.startsWith("#")) continue
                        val parts = line.split(' ')
                        if (parts.size != 3) continue
                        val w = parts[0]
                        val word = Word(w, keysOf(w), (parts[1].toFloatOrNull() ?: 0f) / 10f, (parts[2].toFloatOrNull() ?: 0f) / 10f)
                        byText[w] = word
                        if (word.keys.length < 2) continue
                        buckets.getOrPut(bucket(word.keys.first(), word.keys.last())) { ArrayList() }.add(word)
                    }
                }
                ready = true
            } catch (_: Exception) {}
        }.apply { isDaemon = true; name = "keywee-words" }.start()
    }

    private fun bucket(a: Char, b: Char) = (a.code shl 16) or b.code

    companion object {
        private const val N = 40           // points both paths are resampled to
        private const val SIGMA = 0.32f    // how far (in key widths) a trace may stray before a word loses out
        private const val FREQ = 0.22f     // weight of how common a word is (per natural-log step)
        private const val NEAR = 1.15f     // a letter counts as visited within this many key widths

        /** The keys a word is typed with: accents dropped, ligatures split, double letters merged. */
        fun keysOf(w: String): String {
            val sb = StringBuilder()
            for (ch in w) {
                val k = when (ch) {
                    'à', 'â', 'ä', 'á' -> "a"; 'é', 'è', 'ê', 'ë' -> "e"; 'î', 'ï', 'í', 'ì' -> "i"
                    'ô', 'ö', 'ó', 'ò' -> "o"; 'ù', 'û', 'ü', 'ú' -> "u"; 'ç' -> "c"; 'ÿ' -> "y"; 'ñ' -> "n"
                    'æ' -> "ae"; 'œ' -> "oe"; 'ß' -> "ss"; '\'' -> ""   // d'un is glided d-u-n
                    else -> if (ch in 'a'..'z') ch.toString() else return ""
                }
                for (c in k) if (sb.isEmpty() || sb.last() != c) sb.append(c)
            }
            return sb.toString()
        }

        fun resample(pts: List<PointF>, n: Int = N): List<PointF> {
            if (pts.size < 2) return List(n) { PointF(pts[0].x, pts[0].y) }
            val total = length(pts)
            if (total < 1e-4f) return List(n) { PointF(pts[0].x, pts[0].y) }
            val step = total / (n - 1)
            val out = ArrayList<PointF>(n)
            out.add(PointF(pts[0].x, pts[0].y))
            var acc = 0f
            var prev = pts[0]
            var i = 1
            while (i < pts.size && out.size < n) {
                val cur = pts[i]
                val d = hypot(cur.x - prev.x, cur.y - prev.y)
                if (acc + d >= step && d > 0f) {
                    val t = (step - acc) / d
                    val p = PointF(prev.x + t * (cur.x - prev.x), prev.y + t * (cur.y - prev.y))
                    out.add(p)
                    prev = p
                    acc = 0f
                } else {
                    acc += d
                    prev = cur
                    i++
                }
            }
            while (out.size < n) out.add(PointF(pts.last().x, pts.last().y))
            return out
        }

        fun length(pts: List<PointF>): Float {
            var l = 0f
            for (i in 1 until pts.size) l += hypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
            return l
        }
    }

    /**
     * [trace] in pixels, [centers] each letter key's centre in pixels, [keyW] a key's width. Returns the best words,
     * most likely first (empty if nothing fits).
     */
    /**
     * How French the text just before the cursor is, from 0 (English) to 1 (French): its last words vote by how much
     * more common each is in one language, the latest counting most. With nothing to go on, French leads a little.
     */
    fun frenchWeight(before: String): Float {
        if (!ready) return 0.6f
        val words = Regex("[\\p{L}']+").findAll(before.lowercase()).map { it.value.trim('\'') }.toList().takeLast(10)
        var odds = 0.4f
        var weight = 1f
        for (w in words.asReversed()) {
            val word = byText[w] ?: continue
            val lean = ((if (word.fr > 0) word.fr else 0f) - (if (word.en > 0) word.en else 0f)).coerceIn(-3f, 3f)
            odds += lean * weight
            weight *= 0.7f
        }
        return (1f / (1f + exp(-odds.toDouble())).toFloat()).coerceIn(0.06f, 0.94f)
    }

    fun decode(trace: List<PointF>, centers: Map<Char, PointF>, keyW: Float, french: Float = 0.6f): List<String> {
        if (!ready || trace.size < 2) return emptyList()
        val g = trace.map { PointF(it.x / keyW, it.y / keyW) }
        val c = centers.mapValues { PointF(it.value.x / keyW, it.value.y / keyW) }
        val gs = resample(g)
        val gLen = length(g)

        fun nearest(p: PointF) = c.entries.map { it.key to hypot(it.value.x - p.x, it.value.y - p.y) }
            .filter { it.second < NEAR }.sortedBy { it.second }.take(3).map { it.first }
        val firsts = nearest(g.first())
        val lasts = nearest(g.last())

        val scored = ArrayList<Pair<String, Float>>()
        for (f in firsts) for (l in lasts) {
            val list = buckets[bucket(f, l)] ?: continue
            for (w in list) {
                val s = score(w, gs, gLen, c, french) ?: continue
                scored += w.text to s
            }
        }
        return scored.sortedByDescending { it.second }.map { it.first }.distinct().take(4)
    }

    private fun score(w: Word, gs: List<PointF>, gLen: Float, c: Map<Char, PointF>, french: Float): Float? {
        val tpl = ArrayList<PointF>(w.keys.length)
        for (ch in w.keys) tpl += c[ch] ?: return null
        val tLen = length(tpl)
        if (tLen > 0.5f && (gLen / tLen < 0.45f || gLen / tLen > 2.6f)) return null
        // the trace must pass near every letter, in order: each letter takes the trace's first approach to it
        // (not its closest, which for a repeated letter like the o's of "bonjour" may be the later pass)
        var from = 0
        var miss = 0f
        for (p in tpl) {
            var best = Float.MAX_VALUE
            var at = from
            for (j in from until gs.size) {
                val d = hypot(gs[j].x - p.x, gs[j].y - p.y)
                if (d < best) { best = d; at = j }
                else if (best < NEAR && d > best + 0.35f) break
            }
            if (best > NEAR) return null
            miss += best
            from = at
        }
        val ts = resample(tpl)
        var loc = 0f
        for (i in 0 until N) loc += hypot(gs[i].x - ts[i].x, gs[i].y - ts[i].y)
        loc /= N
        val cost = 0.6f * loc + 0.4f * (miss / tpl.size)
        return -(cost * cost) / (2 * SIGMA * SIGMA) + FREQ * w.freq(french)
    }
}
