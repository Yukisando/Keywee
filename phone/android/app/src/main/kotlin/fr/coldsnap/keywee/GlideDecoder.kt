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
        /** Letters as tapped one by one: accents dropped, double letters kept ("bonjour", "aller"). */
        val plain = plainOf(text)
        /** How common for someone writing French with weight [lambda] (and English with the rest). */
        fun freq(lambda: Float): Float {
            val p = (if (fr > 0) lambda * exp(fr.toDouble()) else 0.0) + (if (en > 0) (1 - lambda) * exp(en.toDouble()) else 0.0)
            return if (p > 0) ln(p).toFloat() else 0f
        }
    }

    // words by (first key, last key) of their key path, and by spelling (to tell which language you are writing)
    private val buckets = HashMap<Int, MutableList<Word>>()
    private val byText = HashMap<String, Word>()
    // for taps: words sorted by their tapped letters, with running totals of how common they are (which letter
    // likely comes next), and words by length (autocorrect)
    private var sorted: Array<Word> = emptyArray()
    private var cumFr = DoubleArray(1)
    private var cumEn = DoubleArray(1)
    private val byLen = HashMap<Int, MutableList<Word>>()
    // words written with accents or an apostrophe (déjà, c'est), by the letters they are tapped with (deja, cest)
    private val dressed = HashMap<String, MutableList<Word>>()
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
                        if (word.plain.isNotEmpty()) byLen.getOrPut(word.plain.length) { ArrayList() }.add(word)
                        if (word.plain.isNotEmpty() && word.plain != w) dressed.getOrPut(word.plain) { ArrayList() }.add(word)
                        if (word.keys.length < 2) continue
                        buckets.getOrPut(bucket(word.keys.first(), word.keys.last())) { ArrayList() }.add(word)
                    }
                }
                // FrequencyWords has no one-letter words: the ones a run-together sentence needs (il y a, à demain, I mean)
                for ((t, fr, en) in listOf(Triple("a", 13.3f, 13.3f), Triple("à", 13.1f, 0f), Triple("y", 11.8f, 0f), Triple("i", 0f, 13.9f))) {
                    if (t in byText) continue
                    val word = Word(t, keysOf(t), fr, en)
                    byText[t] = word
                    byLen.getOrPut(1) { ArrayList() }.add(word)
                    if (word.plain != t) dressed.getOrPut(word.plain) { ArrayList() }.add(word)
                }
                val all = byText.values.filter { it.plain.isNotEmpty() }.sortedBy { it.plain }.toTypedArray()
                val fr = DoubleArray(all.size + 1); val en = DoubleArray(all.size + 1)
                for (i in all.indices) {
                    fr[i + 1] = fr[i] + (if (all[i].fr > 0) exp(all[i].fr.toDouble()) else 0.0)
                    en[i + 1] = en[i] + (if (all[i].en > 0) exp(all[i].en.toDouble()) else 0.0)
                }
                sorted = all; cumFr = fr; cumEn = en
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
        /** French elisions, written with an apostrophe before the next word (c'est, j'ai, qu'il). */
        private val ELISIONS = setOf("c", "d", "j", "l", "m", "n", "s", "t", "qu", "jusqu", "lorsqu", "puisqu")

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

        /** The letters a word is tapped with: accents dropped, ligatures split, apostrophes left out ("" if other signs). */
        fun plainOf(w: String): String {
            val sb = StringBuilder()
            for (ch in w.lowercase()) when (ch) {
                'à', 'â', 'ä', 'á' -> sb.append('a'); 'é', 'è', 'ê', 'ë' -> sb.append('e'); 'î', 'ï', 'í', 'ì' -> sb.append('i')
                'ô', 'ö', 'ó', 'ò' -> sb.append('o'); 'ù', 'û', 'ü', 'ú' -> sb.append('u'); 'ç' -> sb.append('c')
                'ÿ' -> sb.append('y'); 'ñ' -> sb.append('n'); 'æ' -> sb.append("ae"); 'œ' -> sb.append("oe"); 'ß' -> sb.append("ss")
                '\'', '’' -> {}
                else -> if (ch in 'a'..'z') sb.append(ch) else return ""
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

    // ---- taps ----

    /** Is [w] a word Keywee knows (the list, or one you kept by undoing a correction)? */
    fun known(w: String, mine: Set<String>) = w.lowercase().let { it in byText || it in mine }

    /**
     * A word typed without its accents or apostrophe that the list knows anyway (subtitles are full of "deja",
     * "tres", "cest") becomes its written form when that form is far more common for what you are writing:
     * deja → déjà, cest → c'est, but "ou" stays (où is not much more common) and "role" stays in English.
     */
    fun accentFix(typed: String, french: Float): String? {
        if (!ready) return null
        val w = byText[typed.lowercase()] ?: return null
        if (w.plain != w.text) return null // already written with its accents
        val best = dressed[w.plain]?.maxByOrNull { it.freq(french) } ?: return null
        return if (best.freq(french) - w.freq(french) >= 2f) finish(best.text, typed) else null
    }

    private fun lowerBound(key: String): Int {
        var lo = 0; var hi = sorted.size
        while (lo < hi) { val m = (lo + hi) ushr 1; if (sorted[m].plain < key) lo = m + 1 else hi = m }
        return lo
    }

    /**
     * Words for the word being typed ([typed], as tapped), most likely first: the typed word itself when it is a word
     * (or with its accents, déjà for deja), then the most common words it starts. At most [n].
     */
    fun complete(typed: String, french: Float, n: Int = 3): List<String> {
        if (!ready) return emptyList()
        val prefix = plainOf(typed)
        if (prefix.isEmpty()) return emptyList()
        val out = ArrayList<String>(n)
        // the word as typed and its accented form first (ou, où): tapping one just finishes the word
        byText[typed.lowercase()]?.takeIf { it.plain == prefix }?.let { out += it.text }
        dressed[prefix]?.maxByOrNull { it.freq(french) }?.let { if (it.text !in out) out += it.text }
        val lo = lowerBound(prefix)
        val hi = lowerBound("$prefix{") // '{' sorts right after 'z'
        val best = java.util.PriorityQueue<Word>(n + 1, compareBy { it.freq(french) })
        for (i in lo until hi) {
            val w = sorted[i]
            if (w.plain == prefix || w.freq(french) <= 0f) continue
            best += w
            if (best.size > n) best.poll()
        }
        best.sortedByDescending { it.freq(french) }.forEach { if (out.size < n && it.text !in out) out += it.text }
        return out.take(n).map { caseLike(it, typed) }
    }

    /** [w] in the case [typed] was written in: Bonj → Bonjour, BONJ → BONJOUR. */
    private fun caseLike(w: String, typed: String) = when {
        typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() } -> w.uppercase()
        typed[0].isUpperCase() -> w.replaceFirstChar { it.uppercase() }
        else -> w
    }

    /**
     * How likely each letter a..z is to come next after [prefix] (tapped letters of the word so far), for someone
     * writing French with weight [french]. Your own words ([mine], as tapped) count too: a word you taught Keywee
     * (Mouans) keeps its letters even where the list knows nothing like it. Null when no word starts that way.
     */
    fun nextLetters(prefix: String, french: Float, mine: List<String> = emptyList()): FloatArray? {
        if (!ready) return null
        val out = FloatArray(26)
        var total = 0.0
        var lo = lowerBound(prefix + 'a')
        for (c in 0 until 26) {
            val hi = lowerBound(prefix + ('a' + c + 1))
            val w = french * (cumFr[hi] - cumFr[lo]) + (1 - french) * (cumEn[hi] - cumEn[lo])
            out[c] = w.toFloat(); total += w
            lo = hi
        }
        val own = FloatArray(26)
        var owned = 0
        for (w in mine) if (w.length > prefix.length && w.startsWith(prefix)) {
            val c = w[prefix.length] - 'a'
            if (c in 0..25) { own[c]++; owned++ }
        }
        if (total <= 0 && owned == 0) return null
        for (c in 0 until 26) {
            val dict = if (total > 0) (out[c] / total).toFloat() else 0f
            val yours = if (owned > 0) own[c] / owned else 0f
            out[c] = when { owned == 0 -> dict; total <= 0 -> yours; else -> 0.6f * dict + 0.4f * yours }
        }
        return out
    }

    /**
     * Autocorrect for a typed word Keywee doesn't know: [taps] are where each letter was tapped, [centers] where each
     * key's middle is for you (both in pixels, keys [sx] wide and [sy] tall). Returns a better word, or null to keep it.
     */
    fun correct(typed: String, taps: List<PointF>, centers: Map<Char, PointF>, sx: Float, sy: Float, french: Float): String? {
        if (!ready) return null
        val p = plainOf(typed)
        val n = p.length
        if (n < 2 || taps.size != n) return null
        val two = 2 * 0.5f * 0.5f
        fun d(t: Int, ch: Char): Float {
            val c = centers[ch] ?: return 9f
            val dx = (taps[t].x - c.x) / sx; val dy = (taps[t].y - c.y) / sy
            return (dx * dx + dy * dy) / two
        }
        val base = -(0 until n).sumOf { d(it, p[it]).toDouble() }.toFloat() + 0.8f * 3f
        var best: Word? = null
        // short words (often chat shorthand: mdr, jsp, tkt) need a much clearer case
        var bestScore = base + if (n >= 4) 1.2f else 2.5f
        // same length: each tap was meant for a nearby key
        for (w in byLen[n].orEmpty()) {
            val bonus = 0.8f * w.freq(french)
            var cost = 0f
            for (i in 0 until n) { cost += d(i, w.plain[i]); if (bonus - cost < bestScore) break }
            if (bonus - cost > bestScore) { bestScore = bonus - cost; best = w }
        }
        // words run together, up to four: a letter above the space bar hit instead of it, as often as it happened
        // ("bonjournca" → "bonjour ça", "ilnyna" → "il y a", "cnestnbon" → "c'est bon"), or the space missed
        // altogether ("thankyou" → "thank you"). Every part must be a word as typed. Tuned offline with
        // tools/autocorrect_tune.py (2026-12-11).
        var split: String? = null
        if (n >= 4) {
            fun pick(ws: List<Word>) = ws.maxByOrNull { it.freq(french) }?.takeIf { it.freq(french) >= 3.5f }
            fun word(from: Int, to: Int): Word? {
                val pl = p.substring(from, to)
                // one-letter words: à, a, y in French, I in English; never a stray letter, never in a short string
                if (pl.length == 1 && (n < 5 || pl !in setOf("a", "y", "i") || (pl == "i" && french > 0.5f) || (pl == "y" && french < 0.3f))) return null
                return pick(listOfNotNull(byText[pl]) + dressed[pl].orEmpty())
            }
            // c n est → c'est: an elision, the letter tapped for the space, the rest of the word
            fun elided(from: Int, at: Int, to: Int) = pick(dressed[p.substring(from, at) + p.substring(at + 1, to)].orEmpty().filter { '\'' in it.text })
            // a tap on the space bar's row of letters, low on its key, may have been meant for space
            fun spaceCost(i: Int): Float? {
                // bounds first: an elision ending the string ("mouans" → mou a·s) asks about the letter after the last
                if (i >= n - 1 || p[i] !in "xcvbnm") return null
                val c = centers[p[i]] ?: return null
                val down = ((taps[i].y - c.y) / sy).coerceIn(0f, 0.5f)
                return maxOf(0.3f, 1.4f - 2.4f * down)
            }
            val all = (0 until n).sumOf { d(it, p[it]).toDouble() }.toFloat()
            val parts = ArrayList<String>()
            var budget = 5000
            // [from] starts the next word; [rarest] is the least common word so far (very common ones capped, so
            // "si te" can't beat "site"), [cost] what the spaces cost, [skipped] the aim cost of the letters taken
            // as spaces (no longer part of any word), [spaces] how many letters were
            lateinit var walk: (Int, Float, Float, Float, Int) -> Unit
            fun step(from: Int, to: Int, w: Word, rarest: Float, cost: Float, skipped: Float, elision: Boolean, spaces: Int) {
                val f = minOf(rarest, w.freq(french), 8.5f)
                val text = if (w.text == "i") "I" else w.text
                if (to == n) {
                    if (parts.isEmpty() && !elision) return
                    val s = 0.8f * f + (if (spaces > 0) 1.2f else 0f) - (all - skipped) - cost
                    if (s > bestScore) { bestScore = s; best = null; split = (parts + text).joinToString(" ") }
                    return
                }
                if (parts.size >= 3) return
                parts += text
                spaceCost(to)?.let { walk(to + 1, f, cost + it, skipped + d(to, p[to]), spaces + 1) }
                // or no space at all between two words of 2+ letters
                if (n >= 6 && to - from >= 2 && n - to >= 2) walk(to, f, cost + 2.5f, skipped, spaces)
                parts.removeAt(parts.size - 1)
            }
            walk = { from, rarest, cost, skipped, spaces ->
                for (to in from + 1..n) {
                    if (--budget < 0) break
                    if (p.substring(from, to) in ELISIONS) spaceCost(to)?.let { sc ->
                        for (end in to + 2..n) elided(from, to, end)?.let { step(from, end, it, rarest, cost + sc, skipped + d(to, p[to]), true, spaces + 1) }
                    }
                    word(from, to)?.let { step(from, to, it, rarest, cost, skipped, false, spaces) }
                }
            }
            walk(0, Float.MAX_VALUE, 0f, 0f, 0)
        }
        // Longer words: several slips at once, like Gboard ("atenzik" → "attention": a doubled letter and the last one
        // never tapped, two near misses). A weighted edit distance against words one letter shorter (two from 8
        // letters) to two longer. Tuned offline against typos and names that must stay (2026-12-07).
        if (n < 5) return finish(best?.text ?: split, typed)
        // a long string Keywee doesn't know is more likely a typo than meant
        bestScore -= 0.6f * (n - 5)
        val first = p[0]
        for (len in (if (n >= 8) n - 2 else n - 1)..n + 2) for (w in byLen[len].orEmpty()) {
            if (w.plain[0] != first && d(0, w.plain[0]) > 2.6f) continue // the first letter, or its neighbour
            // very common words (vous, dire) must not swallow anything by sheer frequency
            val bonus = 0.8f * minOf(w.freq(french), 8.5f)
            if (bonus <= bestScore) continue
            val cost = align(w.plain, n, ::d, first)
            if (bonus - cost > bestScore) { bestScore = bonus - cost; best = w; split = null }
        }
        return finish(best?.text ?: split, typed)
    }

    /**
     * What it costs to have typed the [n] taps (aim cost [d]) when you meant [w]: near misses cost by distance, a letter
     * never tapped 1.4 (0.3 when it doubles the one before: atention), a stray tap 1.8 (0.3 when it repeats the
     * last letter), two letters swapped 0.8. The first letter is never dropped or added, and costs 1 more if it
     * differs.
     */
    private fun align(w: String, n: Int, d: (Int, Char) -> Float, first: Char): Float {
        val m = w.length
        val inf = Float.MAX_VALUE / 4
        val sub = { i: Int, j: Int -> minOf(0.55f * d(i, w[j]), 2.4f) }
        val D = Array(n + 1) { FloatArray(m + 1) { inf } }
        D[1][1] = sub(0, 0) + if (w[0] != first) 1f else 0f
        for (i in 1..n) {
            for (j in 1..m) {
                val v = D[i][j]
                if (v >= inf) continue
                if (i < n && j < m) D[i + 1][j + 1] = minOf(D[i + 1][j + 1], v + sub(i, j))
                if (j < m) D[i][j + 1] = minOf(D[i][j + 1], v + if (w[j] == w[j - 1]) 0.3f else 1.4f)
                if (i < n) D[i + 1][j] = minOf(D[i + 1][j], v + if (d(i, w[j - 1]) < 0.6f && d(i - 1, w[j - 1]) < 0.6f) 0.3f else 1.8f)
                if (i + 1 < n && j + 1 < m && w[j] != w[j + 1])
                    D[i + 2][j + 2] = minOf(D[i + 2][j + 2], v + 0.8f + sub(i, j + 1) + sub(i + 1, j))
            }
        }
        return D[n][m]
    }

    private fun finish(fix: String?, typed: String): String? {
        if (fix == null || fix.equals(typed, true)) return null
        return when {
            typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() } -> fix.uppercase()
            typed[0].isUpperCase() -> fix.replaceFirstChar { it.uppercase() }
            else -> fix
        }
    }
}
