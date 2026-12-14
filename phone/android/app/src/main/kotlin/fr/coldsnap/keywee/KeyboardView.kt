package fr.coldsnap.keywee

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Draws the keyboard and reads touches. Letters follow Gboard's QWERTZ (Nathan's muscle memory) without its number
 * row: hold a top-row key for its digit, any letter for its accents and symbol. Glide over letters to type a word,
 * hold Backspace to repeat, slide on Space to move the cursor, hold Space for your shortcuts.
 */
@SuppressLint("ViewConstructor")
class KeyboardView(context: Context, private val ime: KeyweeKeyboard) : View(context) {
    companion object { const val NUM = 3 }

    private enum class T { CHAR, SHIFT, BACK, SYM1, SYM2, ABC, EMOJI, SPACE, ENTER }

    private class Key(val t: T, val text: String = "", val w: Float = 1f, val pops: List<String> = emptyList(), val gap: Float = 0f) {
        val rect = RectF()
    }

    private fun letters(chars: String, hints: String, acc: Map<Char, String> = accents) = chars.mapIndexed { i, ch ->
        val pops = mutableListOf<String>()
        hints.getOrNull(i)?.takeIf { it != ' ' }?.let { pops += it.toString() }
        acc[ch]?.forEach { pops += it.toString() }
        Key(T.CHAR, ch.toString(), 1f, pops)
    }

    private fun sym(chars: String, acc: Map<Char, String> = emptyMap()) = letters(chars, "", acc)

    private val accents = mapOf(
        'e' to "éèêë", 'u' to "ùûüú", 'i' to "îïí", 'o' to "ôöœó", 'a' to "àâäæá", 's' to "ß", 'c' to "ç",
        'n' to "ñ", 'y' to "ÿ",
    )

    private val pages: List<List<List<Key>>> = listOf(
        listOf(
            letters("qwertzuiop", "1234567890"),
            // the middle row sits half a key in, like Gboard
            listOf(Key(T.CHAR, "", 0.5f, gap = 1f)) + letters("asdfghjkl", "@#%-&_+()") + listOf(Key(T.CHAR, "", 0.5f, gap = 1f)),
            listOf(Key(T.SHIFT, "", 1.5f)) + letters("yxcvbnm", "*\"':;!?") + listOf(Key(T.BACK, "⌫", 1.5f)),
            listOf(Key(T.SYM1, "?123", 1.5f), Key(T.CHAR, ",", 1f, listOf(";", ":", "'", "\"")), Key(T.EMOJI, "", 1f), Key(T.SPACE, "Keywee", 4f),
                Key(T.CHAR, ".", 1f, listOf("…", "!", "?", "@", "-")), Key(T.ENTER, "", 1.5f)),
        ),
        listOf(
            sym("1234567890", mapOf('0' to "°", '1' to "¹½", '2' to "²", '3' to "³")),
            sym("@#%_&-+()/", mapOf('%' to "‰", '-' to "–—", '(' to "[{<", ')' to "]}>")),
            listOf(Key(T.SYM2, "=\\<", 1.5f)) + sym("*\"':;!?", mapOf('"' to "«»“”", '\'' to "’‘", '!' to "¡", '?' to "¿")) + listOf(Key(T.BACK, "⌫", 1.5f)),
            listOf(Key(T.ABC, "ABC", 1.5f), Key(T.CHAR, ","), Key(T.SPACE, "", 5f), Key(T.CHAR, "."), Key(T.ENTER, "", 1.5f)),
        ),
        listOf(
            sym("~`|•√π÷×§∆"),
            sym("£¥$¢^°={}\\"),
            listOf(Key(T.SYM1, "?123", 1.5f)) + sym("€©®™✓[]", mapOf('€' to "$£¥¢")) + listOf(Key(T.BACK, "⌫", 1.5f)),
            listOf(Key(T.ABC, "ABC", 1.5f), Key(T.CHAR, "<"), Key(T.SPACE, "", 5f), Key(T.CHAR, ">"), Key(T.ENTER, "", 1.5f)),
        ),
        // NUM: the num pad, for number, phone and date fields. Hold 0 for +, hold − for the other signs these need.
        listOf(
            listOf(Key(T.CHAR, "1", 2.6f), Key(T.CHAR, "2", 2.6f), Key(T.CHAR, "3", 2.6f), Key(T.CHAR, "-", 2.2f, listOf("+", "/", ":", "(", ")", "*", "#"))),
            listOf(Key(T.CHAR, "4", 2.6f), Key(T.CHAR, "5", 2.6f), Key(T.CHAR, "6", 2.6f), Key(T.SPACE, "␣", 2.2f)),
            listOf(Key(T.CHAR, "7", 2.6f), Key(T.CHAR, "8", 2.6f), Key(T.CHAR, "9", 2.6f), Key(T.BACK, "⌫", 2.2f)),
            listOf(Key(T.SYM1, "#+=", 2.6f), Key(T.CHAR, "0", 2.6f, listOf("+")), Key(T.CHAR, ".", 2.6f, listOf(",")), Key(T.ENTER, "", 2.2f)),
        ),
    )

    private var page = 0
    private var enterLabel = "⏎"

    private enum class Shift { OFF, ONCE, LOCK }
    private var shift = Shift.OFF
    private var lastShiftTap = 0L
    private var shiftHeld = false
    private var typedWhileShiftHeld = false
    // Symbols opened with ?123: one symbol typed and the letters come back (digits and ^ don't count). Held ?123: they come back on release.
    // (A field that opens on symbols, like a phone number, stays there.)
    private var symAutoBack = false
    private var symHeld = false
    /** The page the symbols were opened from (letters or the num pad): where they go back to. */
    private var symFrom = 0
    private var typedWhileSymHeld = false

    // ---- sizes (measured from Gboard on the S24) and look ----
    private val dp = resources.displayMetrics.density
    private val stripH = 48 * dp
    private val rowH = 52 * dp
    private val side = 3 * dp
    private val padX = 2.8f * dp
    private val padY = 5 * dp
    private val radius = 8 * dp
    private var navInset = 0
    /** Air between the bottom row and the gesture bar, in dp (Settings > Keyboard height; default 8). */
    private var lift = 8 * dp
    private val prefs = context.getSharedPreferences("keywee", Context.MODE_PRIVATE)
    // Settings' height slider moves the open keyboard while you slide (same process, so the change arrives live)
    private val prefWatch = android.content.SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
        if (key == "kbLift") { lift = p.getFloat("kbLift", 8f).coerceIn(0f, 40f) * dp; requestLayout() }
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        prefs.registerOnSharedPreferenceChangeListener(prefWatch)
        requestApplyInsets()
    }
    override fun onDetachedFromWindow() { prefs.unregisterOnSharedPreferenceChangeListener(prefWatch); super.onDetachedFromWindow() }

    private val font: Typeface = try {
        Typeface.createFromAsset(context.assets, "flutter_assets/assets/fonts/Cooldown-SemiBold.ttf")
    } catch (_: Exception) { Typeface.DEFAULT_BOLD }

    private val dark get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    private val navy = 0xFF1F2350.toInt()
    private val cream = 0xFFFBF3EE.toInt()
    private val yellow = 0xFFF2B440.toInt()
    private val brown = 0xFFB86F4E.toInt()
    private val green = 0xFF4CAF7A.toInt()
    private val bg get() = if (dark) 0xFF14172B.toInt() else 0xFFEDE3DC.toInt()
    private val keyBg get() = if (dark) 0xFF2B3052.toInt() else 0xFFFFFFFF.toInt()
    private val modBg get() = if (dark) 0xFF20243F.toInt() else 0xFFDCCFC6.toInt()
    private val pressedBg get() = if (dark) 0xFF4A527F.toInt() else 0xFFF3DCC6.toInt()
    private val ink get() = if (dark) cream else navy
    private fun faded(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font; textAlign = Paint.Align.CENTER }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    // ---- haptics: a short buzz, its strength set in Keywee's Settings (Key vibration) ----
    private val vibrator: Vibrator? = context.getSystemService(Vibrator::class.java)
    private var tick: VibrationEffect? = null
    /** How long a key is held before its symbol pops up (Settings > Hold for symbols). */
    private var holdMs = 180L
    private fun loadHaptic() {
        val prefs = context.getSharedPreferences("keywee", Context.MODE_PRIVATE)
        tick = keyBuzz(vibrator, prefs.getFloat("keyVibration", 0.35f))
        holdMs = prefs.getFloat("holdDelay", 180f).toLong().coerceIn(80L, 800L)
        lift = prefs.getFloat("kbLift", 8f).coerceIn(0f, 40f) * dp
        loadAim(prefs.getString("aim", null))
    }
    private fun haptic() { try { tick?.let { vibrator?.vibrate(it) } } catch (_: Exception) {} }

    // ---- touch state ----
    private class Ptr(val id: Int, var key: Key?, val downX: Float, val downY: Float, var lastX: Float) {
        var consumed = false
        var cursorMoved = false
        var long: Runnable? = null
        var gliding = false
        var lastY = downY
        var repeated = false     // backspace held long enough to repeat
        var swipeDelete = false  // backspace slid left: words get selected, deleted on release
        var words = 0
        val trace = ArrayList<PointF>()
        val visited = HashSet<Key>()
    }
    private val ptrs = HashMap<Int, Ptr>()
    /** A held key's choices. The first (a top-row key's digit) stays picked until the finger really slides from
     *  where it was when the popup opened: a wobble, or a popup pushed left at the screen edge, never picks another. */
    private class Popup(val ptr: Int, val options: List<String>, val rect: RectF, val openX: Float) { var sel = 0; var slid = false }
    private var popup: Popup? = null
    private val handler = Handler(Looper.getMainLooper())
    private var repeat: Runnable? = null

    // press animation: a key glows and its letter pops up, then both fade
    private val released = HashMap<Key, Long>()
    private val fadeMs = 140L

    // glide trail (kept briefly after the finger lifts, fading)
    private var trail: List<PointF> = emptyList()
    private var trailEnd = 0L

    // top row: recent copies, or the alternatives right after a glide
    private class Chip(val entry: Hub.Recent?, val alt: String?, val rect: RectF, val action: String? = null, val sug: String? = null)
    private val chips = mutableListOf<Chip>()
    private var chipDown: Chip? = null
    private var alts: List<String> = emptyList()
    /** Words to finish the one being typed; the back arrow before them goes back to the copies. */
    private var sugg: List<String> = emptyList()

    fun start(startPage: Int, enter: String) {
        wordTaps.clear()
        loadHaptic() // the strength may have changed in Settings
        page = startPage
        symAutoBack = false
        symHeld = false
        symFrom = 0
        enterLabel = enter
        shift = Shift.OFF // caps lock too: each opening starts fresh
        shiftHeld = false
        alts = emptyList()
        cancelAll()
        // the gesture bar's height again: a keyboard made anew (light/dark switch) may not have been told yet
        rootWindowInsets?.let { bottomInset(it) }?.takeIf { it > 0 }?.let { navInset = it }
        requestApplyInsets()
        requestLayout()
        invalidate()
    }

    fun autoCap(on: Boolean) {
        if (shift == Shift.LOCK || shiftHeld) return
        val s = if (on && page == 0) Shift.ONCE else Shift.OFF
        if (s != shift) { shift = s; invalidate() }
    }

    fun showAlts(list: List<String>) { alts = list; invalidate() }
    /** [keep]: the word as you typed it, shown in quotes (Keywee doesn't know it; a tap keeps and learns it). */
    fun showSuggestions(list: List<String>, keep: String? = null) {
        if (list != sugg || keep != suggKeep) { sugg = list; suggKeep = keep; invalidate() }
    }
    private var suggKeep: String? = null
    /** Whether the top row may show the copies (the field is empty): else it stays empty between suggestions. */
    private var copies = true
    fun showCopies(on: Boolean) { if (on != copies) { copies = on; invalidate() } }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val bottom = bottomInset(insets)
        android.util.Log.i("KeyweeInsets", "bottom=$bottom dp=$dp")
        if (bottom != navInset) { navInset = bottom; requestLayout() }
        return insets
    }

    /** The larger of the navigation bar and the zone where a swipe-up goes home: touches there are the system's. */
    private fun bottomInset(insets: WindowInsets) = if (Build.VERSION.SDK_INT >= 30) maxOf(
            insets.getInsets(WindowInsets.Type.navigationBars()).bottom,
            insets.getInsets(WindowInsets.Type.tappableElement()).bottom,
            insets.getInsets(WindowInsets.Type.mandatorySystemGestures()).bottom)
        else @Suppress("DEPRECATION") maxOf(insets.systemWindowInsetBottom,
            if (Build.VERSION.SDK_INT >= 29) insets.mandatorySystemGestureInsets.bottom else 0)

    /**
     * Room kept for the gesture bar. Now and then Android tells the keyboard 0 (seen on the S24, 2026-12-11) and the
     * bottom row sat on the bar: upright, 0 is never right, so the system's own navigation bar height stands in.
     */
    private val navRoom: Int get() {
        if (navInset > 0 || resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT) return navInset
        val id = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (id != 0) resources.getDimensionPixelSize(id) else (24 * dp).toInt()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (stripH + rowH * 4 + 8 * dp + lift).toInt() + navRoom)
    }

    /** Height of the key area (where the shortcuts panel goes). */
    val keysTop get() = stripH
    val keysHeight get() = rowH * 4 + 8 * dp

    private fun layoutKeys() {
        val rows = pages[page]
        val unitW = (width - 2 * side) / 10f
        rows.forEachIndexed { i, r ->
            val rowW = r.sumOf { it.w.toDouble() }.toFloat() * unitW
            var x = (width - rowW) / 2
            val y = stripH + i * rowH
            r.forEach { k -> k.rect.set(x, y, x + k.w * unitW, y + rowH); x += k.w * unitW }
        }
    }

    private fun keyW() = (width - 2 * side) / 10f

    // ---- typing aid: where you really aim for each letter, and which letter likely comes next ----

    /** Your average tap point on each letter, as a share of a key's width and height from its middle. */
    private val aim = HashMap<Char, FloatArray>() // [dx, dy, samples]
    private var aimDirty = 0
    private var pendingAim: Pair<Char, PointF>? = null

    private fun loadAim(json: String?) {
        aim.clear(); pendingAim = null
        try {
            val o = org.json.JSONObject(json ?: return)
            for (k in o.keys()) { val a = o.getJSONArray(k); aim[k[0]] = floatArrayOf(a.getDouble(0).toFloat(), a.getDouble(1).toFloat(), a.getDouble(2).toFloat()) }
        } catch (_: Exception) {}
    }

    fun saveAim() {
        if (aimDirty == 0) return
        aimDirty = 0
        val o = org.json.JSONObject()
        for ((c, a) in aim) o.put(c.toString(), org.json.JSONArray().put(a[0].toDouble()).put(a[1].toDouble()).put(a[2].toDouble()))
        context.getSharedPreferences("keywee", Context.MODE_PRIVATE).edit().putString("aim", o.toString()).apply()
    }

    /** The tap before was kept (you typed on): learn from it. */
    private fun acceptAim() {
        val (c, u) = pendingAim ?: return
        pendingAim = null
        if (abs(u.x) > 0.8f || abs(u.y) > 0.8f) return // a slip, not your aim
        val a = aim.getOrPut(c) { floatArrayOf(0f, 0f, 0f) }
        a[2] += 1f
        val rate = max(1f / (a[2] + 4f), 0.03f) // careful at first, then a slow follow
        a[0] = (a[0] + rate * (u.x - a[0])).coerceIn(-0.4f, 0.4f)
        a[1] = (a[1] + rate * (u.y - a[1])).coerceIn(-0.4f, 0.4f)
        if (++aimDirty >= 12) saveAim()
    }

    private fun aimCenter(k: Key): PointF {
        val a = aim[k.text[0]]
        return PointF(k.rect.centerX() + (a?.get(0) ?: 0f) * k.rect.width(), k.rect.centerY() + (a?.get(1) ?: 0f) * rowH)
    }

    private fun isLetter(k: Key?) = k != null && k.t == T.CHAR && k.text.length == 1 && k.text[0] in 'a'..'z'

    /**
     * The letter a tap at x,y most likely meant: near your usual aim for each key, nudged toward the letters that
     * fit the word being typed. A tap in the middle of a key stays that key unless the other is far more likely.
     */
    private fun resolveTap(geo: Key, x: Float, y: Float): Key {
        if (page != 0 || !isLetter(geo)) return geo
        val odds = ime.letterOdds()
        val kw = keyW()
        var best = geo
        var bestScore = -Float.MAX_VALUE
        for (r in pages[0]) for (k in r) {
            if (!isLetter(k)) continue
            val c = aimCenter(k)
            val ux = (x - c.x) / kw; val uy = (y - c.y) / rowH
            val dd = ux * ux + uy * uy
            if (dd > 2.2f) continue
            var s = -dd / (2 * 0.42f * 0.42f)
            if (odds != null) s += 0.5f * ln(0.7f * odds[k.text[0] - 'a'] + 0.3f / 26f) // a tap in a key's middle keeps it
            if (s > bestScore) { bestScore = s; best = k }
        }
        return best
    }

    /** Where each letter of the word being typed was tapped (for autocorrect on space). */
    val wordTaps = ArrayList<PointF>()

    /** Each letter key's middle as you aim for it, and a key's size, for autocorrect. */
    fun aimCenters(): Triple<Map<Char, PointF>, Float, Float> {
        val m = HashMap<Char, PointF>()
        for (r in pages[0]) for (k in r) if (isLetter(k)) m[k.text[0]] = aimCenter(k)
        return Triple(m, keyW(), rowH)
    }

    /** A letter typed by a plain tap: resolve it, remember the tap for learning and autocorrect. */
    private fun tapLetter(p: Ptr, k: Key) {
        val geo = keyAt(p.downX, p.downY)
        val use = if (geo === k) resolveTap(k, p.downX, p.downY) else k // slid to a neighbour: that one, as asked
        if (isLetter(use)) {
            acceptAim()
            pendingAim = use.text[0] to PointF((p.downX - use.rect.centerX()) / use.rect.width(), (p.downY - use.rect.centerY()) / rowH)
            wordTaps += PointF(p.downX, p.downY)
            commitChar(use.text)
        } else {
            // a sign ends the word: autocorrect still needs its taps while the sign goes in
            acceptAim()
            commitChar(use.text)
            wordTaps.clear()
        }
    }

    // the emoji key: a round smiley in the key's ink, Cooldown-weight stroke
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private fun smiley(canvas: Canvas, box: RectF) {
        val r = 10 * dp
        val cx = box.centerX(); val cy = box.centerY()
        iconPaint.color = ink
        iconPaint.strokeWidth = 2.2f * dp
        iconPaint.style = Paint.Style.STROKE
        canvas.drawCircle(cx, cy, r, iconPaint)
        canvas.drawArc(RectF(cx - r * 0.55f, cy - r * 0.45f, cx + r * 0.55f, cy + r * 0.55f), 25f, 130f, false, iconPaint)
        iconPaint.style = Paint.Style.FILL
        canvas.drawCircle(cx - r * 0.36f, cy - r * 0.28f, 1.5f * dp, iconPaint)
        canvas.drawCircle(cx + r * 0.36f, cy - r * 0.28f, 1.5f * dp, iconPaint)
    }

    /** [s] made to fit [room] px with the text paint: first a smaller size (down to 11dp), then cut with "…". */
    private fun fit(s: String, room: Float, shrink: Boolean = true): String {
        if (shrink) while (text.textSize > 11 * dp && text.measureText(s) > room) text.textSize -= 0.5f * dp
        if (text.measureText(s) <= room) return s
        var t = s
        while (t.length > 1 && text.measureText("$t…") > room) t = t.dropLast(1)
        return "$t…"
    }

    // ---- drawing ----

    override fun onDraw(canvas: Canvas) {
        layoutKeys()
        canvas.drawColor(bg)
        drawStrip(canvas)
        val now = SystemClock.uptimeMillis()
        var animating = false
        val held = ptrs.values.filter { !it.gliding }.mapNotNull { it.key }.toSet()
        for (r in pages[page]) for (k in r) {
            if (k.gap > 0) continue
            val box = box(k)
            val base = when {
                k.t == T.ENTER -> yellow
                k.t == T.SHIFT && shift == Shift.LOCK -> yellow
                k.t == T.CHAR || k.t == T.SPACE -> keyBg
                else -> modBg
            }
            val glow = when {
                k in held -> 1f
                released[k] != null -> (1f - (now - released[k]!!).toFloat() / fadeMs).also { if (it > 0) animating = true }
                else -> 0f
            }.coerceIn(0f, 1f)
            fill.color = if (glow > 0f && k.t != T.ENTER) blend(base, pressedBg, glow) else base
            canvas.drawRoundRect(box, radius, radius, fill)
            val label = label(k)
            text.color = when {
                k.t == T.ENTER || (k.t == T.SHIFT && shift == Shift.LOCK) -> navy
                k.t == T.SHIFT && shift == Shift.ONCE -> if (dark) yellow else brown
                k.t == T.SPACE -> faded(ink, 0x66)
                else -> ink
            }
            text.textSize = when {
                k.t == T.CHAR && label.length == 1 -> 23 * dp
                k.t == T.SHIFT || k.t == T.BACK -> 24 * dp
                k.t == T.ENTER && label == "⏎" -> 24 * dp
                k.t == T.SPACE -> 13 * dp
                else -> 15 * dp
            }
            // action words (Search, Send...) shrink to fit their key
            while (text.textSize > 9 * dp && text.measureText(label) > box.width() - 8 * dp) text.textSize -= dp
            if (k.t == T.EMOJI) smiley(canvas, box)
            else canvas.drawText(label, box.centerX(), box.centerY() - (text.descent() + text.ascent()) / 2, text)
            // the symbol or digit a long-press gives, top right
            val hint = k.pops.firstOrNull()?.takeIf { k.t == T.CHAR && ((page == 0 && k.text[0].isLetter()) || (page == NUM && k.text == "0")) }
            if (hint != null) {
                text.textSize = 10 * dp
                text.color = faded(ink, 0x80)
                canvas.drawText(hint, box.right - 6 * dp, box.top + 11 * dp, text)
            }
        }
        released.entries.removeAll { now - it.value > fadeMs }
        // letter preview above the finger (not while gliding or choosing an accent)
        if (popup == null) for (p in ptrs.values) {
            val k = p.key ?: continue
            if (!p.gliding && k.t == T.CHAR && k.text.isNotEmpty() && !p.consumed) drawPreview(canvas, k)
        }
        if (drawTrail(canvas, now)) animating = true
        popup?.let { drawPopup(canvas, it) }
        if (animating) postInvalidateOnAnimation()
    }

    private fun box(k: Key) = RectF(k.rect.left + padX, k.rect.top + padY, k.rect.right - padX, k.rect.bottom - padY)

    private fun label(k: Key) = when (k.t) {
        T.ENTER -> if (ime.draft != null) "Add" else enterLabel
        T.SHIFT -> when (shift) { Shift.OFF -> "⇧"; Shift.ONCE -> "⬆"; Shift.LOCK -> "⇪" }
        T.CHAR -> if (shift != Shift.OFF && page == 0) k.text.uppercase() else k.text
        else -> k.text
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(c: Int, s: Int) = (c shr s) and 0xFF
        fun mix(s: Int) = (ch(a, s) + (ch(b, s) - ch(a, s)) * t).toInt() shl s
        return (0xFF shl 24) or mix(16) or mix(8) or mix(0)
    }

    private fun drawPreview(canvas: Canvas, k: Key) {
        val b = box(k)
        val w = b.width() * 1.25f
        val h = b.height() * 1.35f
        val cx = b.centerX().coerceIn(w / 2 + 2 * dp, width - w / 2 - 2 * dp)
        val bottom = b.top - 4 * dp
        val r = RectF(cx - w / 2, bottom - h, cx + w / 2, bottom)
        if (r.top < 0) r.offset(0f, -r.top)
        fill.color = faded(0xFF000000.toInt(), if (dark) 0x55 else 0x22)
        canvas.drawRoundRect(RectF(r.left, r.top + 2 * dp, r.right, r.bottom + 2 * dp), radius * 1.4f, radius * 1.4f, fill)
        fill.color = if (dark) 0xFF3A4170.toInt() else 0xFFFFFFFF.toInt()
        canvas.drawRoundRect(r, radius * 1.4f, radius * 1.4f, fill)
        text.color = ink
        text.textSize = 30 * dp
        canvas.drawText(label(k), r.centerX(), r.centerY() - (text.descent() + text.ascent()) / 2, text)
    }

    /** The glide trail: thick near the finger, thinning and fading toward its tail. Returns true while it fades. */
    private fun drawTrail(canvas: Canvas, now: Long): Boolean {
        val live = ptrs.values.firstOrNull { it.gliding }
        val pts = live?.trace ?: trail
        if (pts.size < 2) return false
        val fade = if (live != null) 1f else (1f - (now - trailEnd) / 220f)
        if (fade <= 0f) { trail = emptyList(); return false }
        val n = pts.size
        val from = max(1, n - 60)
        for (i in from until n) {
            val t = (i - from + 1).toFloat() / (n - from)
            trailPaint.strokeWidth = (2 + 5 * t) * dp
            trailPaint.color = faded(if (dark) yellow else brown, (230 * t * fade).toInt())
            canvas.drawLine(pts[i - 1].x, pts[i - 1].y, pts[i].x, pts[i].y, trailPaint)
        }
        return live == null
    }

    private fun drawStrip(canvas: Canvas) {
        chips.clear()
        val top = 7 * dp
        val h = stripH - 12 * dp
        var x = 8 * dp
        val right = width - 72 * dp
        text.textSize = 14 * dp
        drawMic(canvas, top, h)
        if (ime.dictating) {
            // dictating: what has been heard so far, or a prompt
            text.textAlign = Paint.Align.LEFT
            text.textSize = 15 * dp
            text.color = if (ime.heard.isEmpty()) faded(ink, 0x88) else ink
            // FR / EN: tap to listen in the other language. Only when the recognizer can't hear both by itself.
            var end = right
            if (!ime.bilingual) {
                val lw = 42 * dp
                val lr = RectF(right - lw - 2 * dp, top, right - 2 * dp, top + h)
                fill.color = if (chipDown?.action == "lang") pressedBg else keyBg
                canvas.drawRoundRect(lr, h / 2, h / 2, fill)
                text.textAlign = Paint.Align.CENTER
                text.textSize = 13 * dp
                text.color = ink
                canvas.drawText(if (ime.dictLang.startsWith("fr")) "FR" else "EN", lr.centerX(), lr.centerY() - (text.descent() + text.ascent()) / 2, text)
                chips += Chip(null, null, lr, "lang")
                end = lr.left
            }
            text.textAlign = Paint.Align.LEFT
            text.textSize = 15 * dp
            text.color = if (ime.heard.isEmpty()) faded(ink, 0x88) else ink
            var shown = ime.heard.ifEmpty { if (ime.dictNote.isNotEmpty()) "Listening… (${ime.dictNote})" else "Listening… tap the mic to stop" }
            while (shown.isNotEmpty() && text.measureText(shown) > end - 6 * dp - x) shown = shown.drop(1)
            canvas.drawText(shown, x + 4 * dp, top + h / 2 + 5 * dp, text)
            text.textAlign = Paint.Align.CENTER
            fill.color = if (Hub.connectedCount() > 0) green else 0xFF8A8A9A.toInt()
            canvas.drawCircle(width - 15 * dp, stripH / 2, 5 * dp, fill)
            return
        }
        val draft = ime.draft
        if (draft != null) {
            // writing a new shortcut: a field with what you type, then Cancel and Add
            val bw = 64 * dp
            val add = RectF(width - 8 * dp - bw, top, width - 8 * dp, top + h)
            val cancel = RectF(add.left - 6 * dp - h, top, add.left - 6 * dp, top + h)
            val field = RectF(x, top, cancel.left - 6 * dp, top + h)
            fill.color = keyBg
            canvas.drawRoundRect(field, h / 2, h / 2, fill)
            text.textAlign = Paint.Align.LEFT
            val suggestion = if (draft.isEmpty()) ime.draftSuggestion else null
            if (suggestion != null) {
                val chip = RectF(field.left + 4 * dp, field.top + 4 * dp, field.right - 4 * dp, field.bottom - 4 * dp)
                fill.color = if (chipDown?.action == "fill") pressedBg else faded(yellow, 0x55)
                canvas.drawRoundRect(chip, chip.height() / 2, chip.height() / 2, fill)
                text.color = ink
                text.textSize = 13 * dp
                var shown = "Use your copy: " + suggestion.replace('\n', ' ')
                val room = chip.width() - 20 * dp
                if (text.measureText(shown) > room) {
                    while (shown.length > 4 && text.measureText("$shown…") > room) shown = shown.dropLast(1)
                    shown += "…"
                }
                canvas.drawText(shown, chip.left + 10 * dp, chip.centerY() - (text.descent() + text.ascent()) / 2, text)
                chips += Chip(null, null, chip, "fill")
            } else {
                text.textSize = 15 * dp
                val avail = field.width() - 28 * dp
                var shown = draft.toString().replace('\n', ' ')
                while (shown.isNotEmpty() && text.measureText(shown) > avail) shown = shown.drop(1)
                text.color = if (draft.isEmpty()) faded(ink, 0x80) else ink
                val tx = field.left + 14 * dp
                val ty = field.centerY() - (text.descent() + text.ascent()) / 2
                canvas.drawText(if (draft.isEmpty()) "New shortcut" else shown, tx, ty, text)
                // caret
                val cx = if (draft.isEmpty()) tx else tx + text.measureText(shown) + 2 * dp
                fill.color = if (dark) yellow else brown
                canvas.drawRect(cx, field.top + 9 * dp, cx + 2 * dp, field.bottom - 9 * dp, fill)
            }
            text.textAlign = Paint.Align.CENTER
            fill.color = if (chipDown?.action == "cancel") pressedBg else modBg
            canvas.drawRoundRect(cancel, h / 2, h / 2, fill)
            text.color = ink
            text.textSize = 20 * dp
            canvas.drawText("×", cancel.centerX(), cancel.centerY() - (text.descent() + text.ascent()) / 2, text)
            fill.color = if (chipDown?.action == "save") pressedBg else yellow
            canvas.drawRoundRect(add, h / 2, h / 2, fill)
            text.color = navy
            text.textSize = 15 * dp
            canvas.drawText("Add", add.centerX(), add.centerY() - (text.descent() + text.ascent()) / 2, text)
            chips += Chip(null, null, cancel, "cancel")
            chips += Chip(null, null, add, "save")
            return
        }
        val words = alts.ifEmpty { sugg }
        if (words.isNotEmpty()) {
            // after a glide: the word typed and the next best guesses, tap one to swap. While typing: words to
            // finish this one. The arrow first goes back to the copies.
            val back = RectF(x, top, x + h, top + h)
            fill.color = if (chipDown?.action == "back") pressedBg else modBg
            canvas.drawRoundRect(back, h / 2, h / 2, fill)
            drawBackArrow(canvas, back)
            chips += Chip(null, null, back, "back")
            x += h + 6 * dp
            val glided = alts.isNotEmpty()
            val w = (right - x - 6 * dp * (words.size - 1)) / words.size
            words.forEachIndexed { i, a ->
                val r = RectF(x, top, x + w, top + h)
                val down = chipDown?.let { if (glided) it.alt == a else it.sug == a } == true
                fill.color = if (down) pressedBg else if (i == 0) faded(yellow, 0x55) else keyBg
                canvas.drawRoundRect(r, h / 2, h / 2, fill)
                text.color = ink
                val size = text.textSize
                val label = a.replace(Regex("\\s+"), " ").trim()
                val shown = fit(if (!glided && a == suggKeep) "“$label”" else label, w - 14 * dp)
                canvas.drawText(shown, r.centerX(), r.centerY() - (text.descent() + text.ascent()) / 2, text)
                text.textSize = size
                chips += if (glided) Chip(null, a, r) else Chip(null, null, r, sug = a)
                x += w + 6 * dp
            }
        } else if (copies) {
            val recent = Hub.recentClips
            text.textSize = 13 * dp
            if (recent.isEmpty()) {
                text.color = faded(ink, 0x88)
                text.textAlign = Paint.Align.LEFT
                canvas.drawText("Your copies show here", x + 4 * dp, top + h / 2 + 5 * dp, text)
                text.textAlign = Paint.Align.CENTER
            }
            for (e in recent) {
                val raw = if (e.item.sensitive) "••••••" else e.item.text?.replace(Regex("\\s+"), " ")?.trim()
                    ?.let { if (it.length > 16) it.take(15) + "…" else it }
                val w = if (raw != null) min(text.measureText(raw) + 24 * dp, 170 * dp) else h * 1.4f
                val label = raw?.let { fit(it, w - 20 * dp, shrink = false) }
                if (x + w > right) break
                val r = RectF(x, top, x + w, top + h)
                fill.color = if (chipDown?.entry === e) pressedBg else keyBg
                canvas.drawRoundRect(r, h / 2, h / 2, fill)
                if (label != null) {
                    text.color = ink
                    canvas.drawText(label, r.centerX(), r.centerY() - (text.descent() + text.ascent()) / 2, text)
                } else thumb(e)?.let { bmp ->
                    val ir = RectF(r.left + 6 * dp, r.top + 4 * dp, r.right - 6 * dp, r.bottom - 4 * dp)
                    canvas.save()
                    canvas.clipPath(Path().apply { addRoundRect(ir, 6 * dp, 6 * dp, Path.Direction.CW) })
                    val s = max(ir.width() / bmp.width, ir.height() / bmp.height)
                    val dw = bmp.width * s; val dh = bmp.height * s
                    canvas.drawBitmap(bmp, null, RectF(ir.centerX() - dw / 2, ir.centerY() - dh / 2, ir.centerX() + dw / 2, ir.centerY() + dh / 2), null)
                    canvas.restore()
                }
                chips += Chip(e, null, r)
                x += w + 6 * dp
            }
        }
        fill.color = if (Hub.connectedCount() > 0) green else 0xFF8A8A9A.toInt()
        canvas.drawCircle(width - 15 * dp, stripH / 2, 5 * dp, fill)
    }

    /** A drawn "back" chevron (no emoji or font glyph), centred in [r]. */
    private fun drawBackArrow(canvas: Canvas, r: RectF) {
        iconPaint.color = ink
        iconPaint.strokeWidth = 2.2f * dp
        iconPaint.style = Paint.Style.STROKE
        iconPaint.strokeCap = Paint.Cap.ROUND
        iconPaint.strokeJoin = Paint.Join.ROUND
        val cx = r.centerX(); val cy = r.centerY(); val a = 5 * dp
        canvas.drawPath(Path().apply { moveTo(cx + a * 0.5f, cy - a); lineTo(cx - a * 0.5f, cy); lineTo(cx + a * 0.5f, cy + a) }, iconPaint)
    }

    /** The mic, left of the link dot: a round button, yellow while listening. */
    private fun drawMic(canvas: Canvas, top: Float, h: Float) {
        if (ime.draft != null) return // writing a shortcut: Cancel and Add sit there
        val cx = width - 46 * dp
        val cy = top + h / 2
        val r = RectF(cx - h / 2, top, cx + h / 2, top + h)
        fill.color = when { ime.dictating -> yellow; chipDown?.action == "mic" -> pressedBg; else -> keyBg }
        canvas.drawRoundRect(r, h / 2, h / 2, fill)
        iconPaint.color = if (ime.dictating) navy else ink
        iconPaint.strokeWidth = 2 * dp
        iconPaint.style = Paint.Style.STROKE
        val bw = 3.6f * dp; val bh = 6.5f * dp
        canvas.drawRoundRect(RectF(cx - bw, cy - bh - 2 * dp, cx + bw, cy + bh - 5 * dp), bw, bw, iconPaint)
        canvas.drawArc(RectF(cx - 6.5f * dp, cy - 7 * dp, cx + 6.5f * dp, cy + 5.5f * dp), 20f, 140f, false, iconPaint)
        canvas.drawLine(cx, cy + 5.5f * dp, cx, cy + 8.5f * dp, iconPaint)
        chips += Chip(null, null, r, "mic")
    }

    private fun thumb(e: Hub.Recent): Bitmap? = e.thumbnail()

    private fun drawPopup(canvas: Canvas, p: Popup) {
        fill.color = faded(0xFF000000.toInt(), if (dark) 0x66 else 0x26)
        canvas.drawRoundRect(RectF(p.rect.left, p.rect.top + 3 * dp, p.rect.right, p.rect.bottom + 3 * dp), 12 * dp, 12 * dp, fill)
        fill.color = if (dark) 0xFF3A4170.toInt() else 0xFFFFFFFF.toInt()
        canvas.drawRoundRect(p.rect, 12 * dp, 12 * dp, fill)
        val w = p.rect.width() / p.options.size
        p.options.forEachIndexed { i, o ->
            val r = RectF(p.rect.left + i * w, p.rect.top, p.rect.left + (i + 1) * w, p.rect.bottom)
            if (i == p.sel) {
                fill.color = yellow
                canvas.drawRoundRect(RectF(r.left + 4 * dp, r.top + 4 * dp, r.right - 4 * dp, r.bottom - 4 * dp), 9 * dp, 9 * dp, fill)
            }
            text.color = if (i == p.sel) navy else ink
            text.textSize = 22 * dp
            canvas.drawText(o, r.centerX(), r.centerY() - (text.descent() + text.ascent()) / 2, text)
        }
    }

    // ---- touch ----

    private fun keyAt(x: Float, y: Float): Key? {
        if (y < stripH) return null
        val rows = pages[page]
        val ri = ((y - stripH) / rowH).toInt().coerceIn(0, rows.size - 1)
        val row = rows[ri].filter { it.gap == 0f }
        // a gap at the row's ends (the middle row's half keys) belongs to the nearest key: no dead zones
        return row.firstOrNull { x >= it.rect.left && x < it.rect.right } ?: row.minByOrNull { abs(it.rect.centerX() - x) }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                val x = e.getX(i); val y = e.getY(i)
                if (y < stripH && e.actionMasked == MotionEvent.ACTION_DOWN) {
                    chipDown = chips.firstOrNull { it.rect.contains(x, y) }
                    chipX = x; chipY = y
                    // hold a word you taught Keywee: it forgets it
                    chipDown?.sug?.let { w ->
                        val c = chipDown
                        handler.postDelayed({ if (chipDown === c && ime.forgetSuggestion(w)) { haptic(); chipDown = null; invalidate() } }, 500)
                    }
                    // hold a copy still (pulling it is a drag): it leaves your copies
                    chipDown?.entry?.let { entry ->
                        val c = chipDown
                        handler.postDelayed({
                            if (chipDown === c) { haptic(); chipDown = null; Hub.forget(entry); ime.removedCopy(); invalidate() }
                        }, 500)
                    }
                    invalidate()
                    return true
                }
                down(e.getPointerId(i), x, y)
            }
            MotionEvent.ACTION_MOVE -> if (chipDown != null) {
                // a copy pulled out of the top row: drag it into the app (an image field, a chat, a note)
                val c = chipDown!!
                if (c.entry != null && hypot(e.x - chipX, e.y - chipY) > 12 * dp) {
                    chipDown = null
                    invalidate()
                    dragOut(c)
                }
            } else for (i in 0 until e.pointerCount) {
                val id = e.getPointerId(i)
                for (h in 0 until e.historySize) move(id, e.getHistoricalX(i, h), e.getHistoricalY(i, h))
                move(id, e.getX(i), e.getY(i))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val i = e.actionIndex
                chipDown?.let { c ->
                    if (c.rect.contains(e.getX(i), e.getY(i))) {
                        haptic()
                        when {
                            c.action == "mic" -> ime.toggleDictation()
                            c.action == "lang" -> ime.switchDictationLanguage()
                            c.action == "fill" -> ime.draftSuggestion?.let { ime.fillDraft(it) }
                            c.action == "cancel" -> ime.cancelDraft()
                            c.action == "save" -> ime.saveDraft()
                            c.action == "back" -> { if (alts.isNotEmpty()) alts = emptyList() else ime.hideSuggestions() }
                            c.alt != null -> { ime.swapGlide(c.alt); alts = emptyList() }
                            c.sug != null -> { wordTaps.clear(); pendingAim = null; ime.pickSuggestion(c.sug); sugg = emptyList() }
                            else -> c.entry?.let { ime.paste(it) }
                        }
                    }
                    chipDown = null
                    invalidate()
                    return true
                }
                up(e.getPointerId(i))
            }
            MotionEvent.ACTION_CANCEL -> { cancelAll(); chipDown = null; invalidate() }
        }
        return true
    }

    private var chipX = 0f
    private var chipY = 0f

    /** Starts a drag of a recent copy that other apps may drop: a picture (read through Keywee's file share) or text. */
    private fun dragOut(c: Chip) {
        val item = c.entry!!.item
        if (item.sensitive) return // a password stays a tap-to-paste
        val data = if (item.text != null) android.content.ClipData.newPlainText("Keywee", item.text)
        else {
            val (uri, mime) = try { ClipboardBridge.fileFor(context, item) } catch (_: Exception) { return }
            android.content.ClipData(android.content.ClipDescription("Screenshot", arrayOf(mime)), android.content.ClipData.Item(uri))
        }
        val bmp = c.entry.thumb
        val side = (72 * dp).toInt()
        val shadow = object : View.DragShadowBuilder(this) {
            val w = if (bmp != null) (side * bmp.width / max(bmp.height, 1)).coerceIn(side / 2, side * 2) else min(c.rect.width().toInt(), side * 3)
            val h = if (bmp != null) side else c.rect.height().toInt()
            override fun onProvideShadowMetrics(size: android.graphics.Point, touch: android.graphics.Point) {
                size.set(w, h); touch.set(w / 2, h / 2)
            }
            override fun onDrawShadow(canvas: Canvas) {
                val r = RectF(0f, 0f, w.toFloat(), h.toFloat())
                canvas.clipPath(Path().apply { addRoundRect(r, 8 * dp, 8 * dp, Path.Direction.CW) })
                if (bmp != null) canvas.drawBitmap(bmp, null, r, null)
                else {
                    fill.color = keyBg
                    canvas.drawRect(r, fill)
                    text.color = ink
                    text.textSize = 13 * dp
                    canvas.drawText(fit(item.text!!.replace(Regex("\\s+"), " "), w - 16 * dp, shrink = false), r.centerX(), r.centerY() - (text.descent() + text.ascent()) / 2, text)
                }
            }
        }
        haptic()
        startDragAndDrop(data, shadow, null, View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ)
    }

    private fun down(id: Int, x: Float, y: Float) {
        val key = keyAt(x, y) ?: return
        if (alts.isNotEmpty()) { alts = emptyList() }
        // Fast typing: a new finger lands while another still holds a letter: that letter counts now.
        if (popup == null) ptrs.values.forEach { p ->
            if (!p.consumed && !p.gliding && p.key?.t == T.CHAR) {
                p.long?.let { handler.removeCallbacks(it) }
                tapLetter(p, p.key!!)
                released[p.key!!] = SystemClock.uptimeMillis()
                p.consumed = true
            }
        }
        val p = Ptr(id, key, x, y, x)
        p.trace += PointF(x, y)
        p.visited += key
        ptrs[id] = p
        haptic()
        when (key.t) {
            T.BACK -> {
                // deleted on release (a slide left selects words instead); held, it repeats
                val r = object : Runnable { override fun run() { p.repeated = true; wordTaps.clear(); pendingAim = null; ime.backspace(); haptic(); handler.postDelayed(this, 55) } }
                repeat = r
                handler.postDelayed(r, 420)
            }
            T.SHIFT -> {
                val now = SystemClock.uptimeMillis()
                // a double tap locks caps whatever the first tap did (at a sentence start the keyboard is
                // already on ONCE, so the first tap turns it off and the second must still lock)
                val was = shift
                shift = when {
                    was == Shift.LOCK -> Shift.OFF
                    now - lastShiftTap < 400 -> Shift.LOCK
                    was == Shift.OFF -> Shift.ONCE
                    else -> Shift.OFF
                }
                lastShiftTap = if (was == Shift.LOCK || shift == Shift.LOCK) 0L else now
                shiftHeld = true
                typedWhileShiftHeld = false
            }
            // the symbols open as the finger lands, so another finger can type one while this one holds the key
            T.SYM1, T.SYM2 -> {
                if (page == 0 || page == NUM) { symAutoBack = true; symFrom = page; if (shift != Shift.LOCK) shift = Shift.OFF }
                page = if (key.t == T.SYM1) 1 else 2
                symHeld = true
                typedWhileSymHeld = false
            }
            else -> {}
        }
        if (key.pops.isNotEmpty() || key.t == T.SPACE) {
            val r = Runnable { longPress(p) }
            p.long = r
            handler.postDelayed(r, if (key.t == T.SPACE) 330 else holdMs)
        }
        invalidate()
    }

    private fun longPress(p: Ptr) {
        val k = p.key ?: return
        if (p.gliding) return
        if (k.t == T.SPACE) {
            if (p.cursorMoved) return
            p.consumed = true
            haptic()
            ime.showShortcuts()
            return
        }
        val upper = shift != Shift.OFF && page == 0
        val options = k.pops.map { if (upper) it.uppercase() else it }
        val ow = k.rect.width().coerceAtLeast(40 * dp)
        val w = ow * options.size
        val left = (k.rect.centerX() - ow / 2).coerceAtMost(width - w - 4 * dp).coerceAtLeast(4 * dp)
        val top = (k.rect.top - 52 * dp).coerceAtLeast(0f)
        popup = Popup(p.id, options, RectF(left, top, left + w, top + 52 * dp), p.trace.lastOrNull()?.x ?: p.downX)
        haptic()
        invalidate()
    }

    private fun move(id: Int, x: Float, y: Float) {
        val p = ptrs[id] ?: return
        val pop = popup
        if (pop != null && pop.ptr == id) {
            val w = pop.rect.width() / pop.options.size
            if (!pop.slid && abs(x - pop.openX) < w * 0.5f) return
            pop.slid = true
            val s = ((x - pop.rect.left) / w).toInt().coerceIn(0, pop.options.size - 1)
            if (s != pop.sel) { pop.sel = s; haptic(); invalidate() }
            return
        }
        val k = p.key ?: return
        if (k.t == T.BACK && !p.repeated) {
            // slide left from backspace: select word after word back from the cursor, delete them on release
            val kw = keyW()
            val dx = p.downX - x
            if (!p.swipeDelete && dx > kw * 0.6f) {
                p.swipeDelete = true
                wordTaps.clear(); pendingAim = null
                repeat?.let { handler.removeCallbacks(it) }; repeat = null
                ime.deleteSwipeBegin()
            }
            if (p.swipeDelete) {
                val n = if (dx < kw * 0.6f) 0 else 1 + ((dx - kw * 0.6f) / (kw * 0.55f)).toInt()
                if (n != p.words) { p.words = ime.deleteSwipe(n); haptic() }
            }
            return
        }
        if (k.t == T.SHIFT) return
        if (k.t == T.SPACE) {
            if (p.consumed) return
            val step = 14 * dp
            while (abs(x - p.lastX) >= step) {
                val dir = if (x > p.lastX) 1 else -1
                ime.moveCursor(dir)
                wordTaps.clear()
                p.lastX += dir * step
                if (!p.cursorMoved) { p.cursorMoved = true; p.long?.let { handler.removeCallbacks(it) } }
                haptic()
            }
            return
        }
        if (k.t != T.CHAR || p.consumed) return
        p.trace += PointF(x, y)
        // Gliding: the finger travels over letters on the letters page (one finger only).
        if (!p.gliding && page == 0 && ptrs.size == 1 && k.text[0].isLetter()) {
            val far = hypot(x - p.downX, y - p.downY) > keyW() * 0.75f
            keyAt(x, y)?.let { if (it.t == T.CHAR && it.text.isNotEmpty() && it.text[0].isLetter()) p.visited += it }
            if (far && p.visited.size >= 2) {
                p.gliding = true
                p.long?.let { handler.removeCallbacks(it) }
            }
        }
        if (p.gliding) {
            val n = keyAt(x, y)
            if (n != null && n !== p.key && n.t == T.CHAR) { p.key = n; haptic() }
            invalidate()
            return
        }
        // Sliding a finger to the neighbouring letter before lifting it types that letter instead.
        val n = keyAt(x, y)
        if (n != null && n !== k && n.t == T.CHAR) {
            p.long?.let { handler.removeCallbacks(it) }
            p.key = n
            if (n.pops.isNotEmpty()) { val r = Runnable { longPress(p) }; p.long = r; handler.postDelayed(r, holdMs) }
            invalidate()
        }
    }

    private fun up(id: Int) {
        val p = ptrs.remove(id) ?: return
        p.long?.let { handler.removeCallbacks(it) }
        val now = SystemClock.uptimeMillis()
        p.key?.let { released[it] = now }
        val pop = popup
        if (pop != null && pop.ptr == id) {
            popup = null
            pendingAim = null
            val picked = pop.options[pop.sel]
            // an accent (é on e) stays part of the word, tapped on its key; anything else ends it
            if (picked.length == 1 && picked[0].isLetter()) p.key?.let { wordTaps += PointF(it.rect.centerX(), it.rect.centerY()) }
            commitChar(picked, already = true)
            if (!(picked.length == 1 && picked[0].isLetter())) wordTaps.clear()
            invalidate()
            return
        }
        if (p.gliding) {
            wordTaps.clear(); pendingAim = null
            trail = p.trace.toList()
            trailEnd = now
            val centers = HashMap<Char, PointF>()
            for (r in pages[0]) for (k in r) if (k.t == T.CHAR && k.text.length == 1 && k.text[0] in 'a'..'z')
                centers[k.text[0]] = PointF(k.rect.centerX(), k.rect.centerY())
            val caps = shift
            ime.glide(p.trace.toList(), centers, keyW()) { word ->
                when (caps) { Shift.LOCK -> word.uppercase(); Shift.ONCE -> word.replaceFirstChar { it.uppercase() }; else -> word }
            }
            if (shift == Shift.ONCE && !shiftHeld) shift = Shift.OFF
            invalidate()
            return
        }
        if (p.swipeDelete) {
            ime.deleteSwipeEnd()
            invalidate()
            return
        }
        val k = p.key
        if (k != null && !p.consumed) when (k.t) {
            T.CHAR -> if (k.text.isNotEmpty()) tapLetter(p, k)
            T.SPACE -> if (!p.cursorMoved) { acceptAim(); ime.space(); wordTaps.clear() }
            T.BACK -> if (!p.repeated) { pendingAim = null; if (wordTaps.isNotEmpty()) wordTaps.removeAt(wordTaps.size - 1); ime.backspace() }
            T.SHIFT -> {}
            T.SYM1, T.SYM2 -> {}
            T.ABC -> { page = 0; symAutoBack = false }
            T.EMOJI -> ime.showEmoji()
            T.ENTER -> { acceptAim(); wordTaps.clear(); ime.enter() }
        }
        if (k?.t == T.BACK) { repeat?.let { handler.removeCallbacks(it) }; repeat = null }
        if (k?.t == T.SYM1 || k?.t == T.SYM2) {
            symHeld = false
            if (typedWhileSymHeld && symAutoBack) { page = symFrom; symAutoBack = false }
        }
        if (k?.t == T.SHIFT) {
            shiftHeld = false
            if (typedWhileShiftHeld && shift != Shift.LOCK) shift = Shift.OFF
        }
        invalidate()
    }

    private fun commitChar(s: String, already: Boolean = false) {
        val upper = !already && shift != Shift.OFF && page == 0
        ime.type(if (upper) s.uppercase() else s)
        if (shiftHeld) typedWhileShiftHeld = true
        else if (shift == Shift.ONCE) shift = Shift.OFF
        if (page != 0 && page != NUM) {
            if (symHeld) typedWhileSymHeld = true
            // digits and ^ keep the symbols open (a number is several keys); the next real symbol still goes back
            else if (symAutoBack && !staysOnSymbols(s)) { page = symFrom; symAutoBack = false }
        }
        invalidate()
    }

    private fun staysOnSymbols(s: String) = s.isNotEmpty() && s.all { it.isDigit() || it == '^' }

    // last, so every field it fills (the aim table included) already exists
    init { loadHaptic() }

    private fun cancelAll() {
        ptrs.values.forEach { p -> p.long?.let { handler.removeCallbacks(it) } }
        ptrs.clear()
        repeat?.let { handler.removeCallbacks(it) }
        repeat = null
        popup = null
        shiftHeld = false
        symHeld = false
    }
}

/** The key buzz at [level] (0 = off, 1 = strongest): also played by Settings while you move the slider. */
fun keyBuzz(v: Vibrator?, level: Float): VibrationEffect? = when {
    v == null || !v.hasVibrator() || level <= 0.01f -> null
    v.hasAmplitudeControl() -> VibrationEffect.createOneShot(14, (level * 255).toInt().coerceIn(1, 255))
    Build.VERSION.SDK_INT >= 29 -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
    else -> VibrationEffect.createOneShot(10, VibrationEffect.DEFAULT_AMPLITUDE)
}
