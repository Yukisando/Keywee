package fr.coldsnap.keywee

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import kotlin.math.abs
import kotlin.math.min

/**
 * Draws the keyboard and reads touches. Pages: 0 letters (Swiss French QWERTZ), 1 numbers and symbols, 2 more
 * symbols. Hold a key for its accents/digit, hold Backspace to repeat, slide on Space to move the cursor.
 */
@SuppressLint("ViewConstructor")
class KeyboardView(context: Context, private val ime: KeyweeKeyboard) : View(context) {
    private enum class T { CHAR, SHIFT, BACK, SYM1, SYM2, ABC, GLOBE, SPACE, ENTER }

    private class Key(val t: T, val text: String = "", val w: Float = 1f, val pops: List<String> = emptyList()) {
        val rect = RectF()
    }

    private fun c(s: String, vararg pops: String) = Key(T.CHAR, s, 1f, pops.toList())
    private fun row(chars: String, digits: String? = null, acc: Map<Char, String> = emptyMap()) = chars.mapIndexed { i, ch ->
        val pops = mutableListOf<String>()
        digits?.getOrNull(i)?.let { pops += it.toString() }
        acc[ch]?.forEach { pops += it.toString() }
        Key(T.CHAR, ch.toString(), 1f, pops)
    }

    private val accents = mapOf(
        'e' to "éèêë", 'u' to "ùûü", 'i' to "îïì", 'o' to "ôöœò", 'a' to "àâäæá", 's' to "ß", 'c' to "ç",
        'n' to "ñ", 'y' to "ÿ", 'è' to "êëü", 'é' to "ö", 'à' to "äâ", 'z' to "", 'l' to "",
    )

    private val pages: List<List<List<Key>>> = listOf(
        listOf(
            row("qwertzuiopè", "1234567890", accents),
            row("asdfghjkléà", null, accents),
            listOf(Key(T.SHIFT, "⇧", 1.5f)) + row("yxcvbnm", null, accents) + listOf(c("'", "’", "\"", "«", "»"), Key(T.BACK, "⌫", 1.5f)),
            listOf(Key(T.SYM1, "?123", 1.5f), c(",", ";", ":", "!", "?"), Key(T.GLOBE, "🌐"), Key(T.SPACE, "Keywee", 4.5f),
                c(".", "…", "!", "?", "-"), Key(T.ENTER, "⏎", 2f)),
        ),
        listOf(
            row("1234567890", null, mapOf('0' to "°", '1' to "¹½", '2' to "²", '3' to "³")),
            row("@#€&_-+()/", null, mapOf('-' to "–—", '€' to "£$¥", '(' to "[{<", ')' to "]}>")),
            listOf(Key(T.SYM2, "1/2", 1.5f)) + row("*\"':;!?", null, mapOf('"' to "«»“”", '\'' to "’‘", '!' to "¡", '?' to "¿")) + listOf(Key(T.BACK, "⌫", 1.5f)),
            listOf(Key(T.ABC, "ABC", 1.5f), c(","), Key(T.GLOBE, "🌐"), Key(T.SPACE, "", 3.5f), c("."), Key(T.ENTER, "⏎", 2f)),
        ),
        listOf(
            row("~`|•√π÷×¶∆"),
            row("£$¥^°={}\\%"),
            listOf(Key(T.SYM1, "2/2", 1.5f)) + row("©®™[]<>") + listOf(Key(T.BACK, "⌫", 1.5f)),
            listOf(Key(T.ABC, "ABC", 1.5f), c(","), Key(T.GLOBE, "🌐"), Key(T.SPACE, "", 3.5f), c("."), Key(T.ENTER, "⏎", 2f)),
        ),
    )

    private var page = 0
    private var enterLabel = "⏎"

    private enum class Shift { OFF, ONCE, LOCK }
    private var shift = Shift.OFF
    private var lastShiftTap = 0L
    private var shiftHeld = false
    private var typedWhileShiftHeld = false

    // ---- sizes and look ----
    private val dp = resources.displayMetrics.density
    private val stripH = 46 * dp
    private val rowH = 54 * dp
    private val pad = 3 * dp
    private var navInset = 0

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
    private val pressedBg get() = if (dark) 0xFF3D4470.toInt() else 0xFFF6E7D9.toInt()
    private val ink get() = if (dark) cream else navy

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font; textAlign = Paint.Align.CENTER }

    // ---- touch state ----
    private class Ptr(val id: Int, var key: Key?, var lastX: Float) {
        var consumed = false
        var cursorMoved = false
        var long: Runnable? = null
    }
    private val ptrs = HashMap<Int, Ptr>()
    private class Popup(val ptr: Int, val options: List<String>, val rect: RectF) { var sel = 0 }
    private var popup: Popup? = null
    private val handler = Handler(Looper.getMainLooper())
    private var repeat: Runnable? = null

    private class Chip(val entry: Hub.Recent, val rect: RectF)
    private val chips = mutableListOf<Chip>()
    private var chipDown: Chip? = null

    init { isHapticFeedbackEnabled = true }

    fun start(startPage: Int, enter: String) {
        page = startPage
        enterLabel = enter
        if (shift != Shift.LOCK) shift = Shift.OFF
        cancelAll()
        requestLayout()
        invalidate()
    }

    fun autoCap(on: Boolean) {
        if (shift == Shift.LOCK || shiftHeld) return
        val s = if (on && page == 0) Shift.ONCE else Shift.OFF
        if (s != shift) { shift = s; invalidate() }
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val bottom = if (android.os.Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.navigationBars()).bottom
        else @Suppress("DEPRECATION") insets.systemWindowInsetBottom
        if (bottom != navInset) { navInset = bottom; requestLayout() }
        return insets
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (stripH + rowH * 4 + 6 * dp).toInt() + navInset)
    }

    private fun layoutKeys() {
        val rows = pages[page]
        val units = rows.maxOf { r -> r.sumOf { it.w.toDouble() } }.toFloat()
        val unitW = (width - 2 * pad) / units
        rows.forEachIndexed { i, r ->
            val rowW = r.sumOf { it.w.toDouble() }.toFloat() * unitW
            var x = (width - rowW) / 2
            val y = stripH + i * rowH
            r.forEach { k -> k.rect.set(x, y, x + k.w * unitW, y + rowH); x += k.w * unitW }
        }
    }

    // ---- drawing ----

    override fun onDraw(canvas: Canvas) {
        layoutKeys()
        canvas.drawColor(bg)
        drawStrip(canvas)
        val pressed = ptrs.values.mapNotNull { it.key }.toSet()
        for (r in pages[page]) for (k in r) {
            val box = RectF(k.rect.left + pad, k.rect.top + pad + dp, k.rect.right - pad, k.rect.bottom - pad - dp)
            val special = k.t != T.CHAR && k.t != T.SPACE
            fill.color = when {
                k in pressed -> pressedBg
                k.t == T.ENTER -> yellow
                k.t == T.SHIFT && shift == Shift.LOCK -> yellow
                special -> modBg
                else -> keyBg
            }
            canvas.drawRoundRect(box, 9 * dp, 9 * dp, fill)
            val label = when (k.t) {
                T.ENTER -> enterLabel
                T.CHAR -> if (shift != Shift.OFF && page == 0) k.text.uppercase() else k.text
                else -> k.text
            }
            text.color = when {
                k.t == T.ENTER || (k.t == T.SHIFT && shift == Shift.LOCK) -> navy
                k.t == T.SHIFT && shift == Shift.ONCE -> if (dark) yellow else brown
                k.t == T.SPACE -> (ink and 0x00FFFFFF) or 0x66000000
                else -> ink
            }
            text.textSize = when {
                k.t == T.CHAR && label.length == 1 -> 23 * dp
                k.t == T.SHIFT || k.t == T.BACK -> 22 * dp
                k.t == T.SPACE -> 13 * dp
                else -> 15 * dp
            }
            canvas.drawText(label, box.centerX(), box.centerY() - (text.descent() + text.ascent()) / 2, text)
            // the digit a long-press gives, top right (top row of letters)
            val hint = k.pops.firstOrNull()?.takeIf { page == 0 && it[0].isDigit() }
            if (hint != null) {
                text.textSize = 10 * dp
                text.color = (ink and 0x00FFFFFF) or 0x88000000.toInt()
                canvas.drawText(hint, box.right - 7 * dp, box.top + 12 * dp, text)
            }
        }
        popup?.let { drawPopup(canvas, it) }
    }

    private fun drawStrip(canvas: Canvas) {
        chips.clear()
        val recent = Hub.recentClips
        val top = 6 * dp
        val h = stripH - 10 * dp
        var x = 8 * dp
        val right = width - 30 * dp
        text.textSize = 13 * dp
        if (recent.isEmpty()) {
            text.color = (ink and 0x00FFFFFF) or 0x88000000.toInt()
            text.textAlign = Paint.Align.LEFT
            canvas.drawText("Copies show here and go to your PCs", x + 4 * dp, top + h / 2 + 5 * dp, text)
            text.textAlign = Paint.Align.CENTER
        }
        for (e in recent) {
            val label = if (e.item.sensitive) "••••••" else e.item.text?.replace(Regex("\\s+"), " ")?.trim()?.let { if (it.length > 16) it.take(15) + "…" else it }
            val w = if (label != null) min(text.measureText(label) + 24 * dp, 170 * dp) else h * 1.4f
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
                val path = android.graphics.Path().apply { addRoundRect(ir, 6 * dp, 6 * dp, android.graphics.Path.Direction.CW) }
                canvas.clipPath(path)
                val s = maxOf(ir.width() / bmp.width, ir.height() / bmp.height)
                val dw = bmp.width * s; val dh = bmp.height * s
                canvas.drawBitmap(bmp, null, RectF(ir.centerX() - dw / 2, ir.centerY() - dh / 2, ir.centerX() + dw / 2, ir.centerY() + dh / 2), null)
                canvas.restore()
            }
            chips += Chip(e, r)
            x += w + 6 * dp
        }
        // link state: green when a PC is connected
        fill.color = if (Hub.connectedCount() > 0) green else 0xFF8A8A9A.toInt()
        canvas.drawCircle(width - 15 * dp, stripH / 2, 5 * dp, fill)
    }

    private fun thumb(e: Hub.Recent): Bitmap? {
        e.thumb?.let { return it }
        val b = e.item.image ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        var sample = 1
        while (o.outHeight / (sample * 2) >= 96) sample *= 2
        return BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = sample }).also { e.thumb = it }
    }

    private fun drawPopup(canvas: Canvas, p: Popup) {
        fill.color = if (dark) 0xFF3A4068.toInt() else 0xFFFFFFFF.toInt()
        canvas.drawRoundRect(p.rect, 10 * dp, 10 * dp, fill)
        val w = p.rect.width() / p.options.size
        p.options.forEachIndexed { i, o ->
            val r = RectF(p.rect.left + i * w, p.rect.top, p.rect.left + (i + 1) * w, p.rect.bottom)
            if (i == p.sel) { fill.color = yellow; canvas.drawRoundRect(RectF(r.left + 3 * dp, r.top + 3 * dp, r.right - 3 * dp, r.bottom - 3 * dp), 8 * dp, 8 * dp, fill) }
            text.color = if (i == p.sel) navy else ink
            text.textSize = 22 * dp
            canvas.drawText(o, r.centerX(), r.centerY() - (text.descent() + text.ascent()) / 2, text)
        }
    }

    // ---- touch ----

    private fun keyAt(x: Float, y: Float): Key? {
        if (y < stripH) return null
        for (r in pages[page]) for (k in r) if (x >= k.rect.left && x < k.rect.right && y >= k.rect.top && y < k.rect.bottom) return k
        // below the last row (navigation bar area) or at the edges: the nearest key of the nearest row
        val rows = pages[page]
        val ri = ((y - stripH) / rowH).toInt().coerceIn(0, rows.size - 1)
        return rows[ri].minByOrNull { abs(it.rect.centerX() - x) }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                val x = e.getX(i); val y = e.getY(i)
                if (y < stripH && e.actionMasked == MotionEvent.ACTION_DOWN) {
                    chipDown = chips.firstOrNull { it.rect.contains(x, y) }
                    invalidate()
                    return true
                }
                down(e.getPointerId(i), x, y)
            }
            MotionEvent.ACTION_MOVE -> for (i in 0 until e.pointerCount) move(e.getPointerId(i), e.getX(i), e.getY(i))
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val i = e.actionIndex
                chipDown?.let { c ->
                    if (c.rect.contains(e.getX(i), e.getY(i))) { haptic(); ime.paste(c.entry) }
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

    private fun haptic() = performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)

    private fun down(id: Int, x: Float, y: Float) {
        val key = keyAt(x, y) ?: return
        // Fast typing: a new finger lands while another still holds a letter: that letter counts now.
        if (popup == null) ptrs.values.forEach { p ->
            if (!p.consumed && p.key?.t == T.CHAR) { p.long?.let { handler.removeCallbacks(it) }; commitChar(p.key!!.text); p.consumed = true }
        }
        val p = Ptr(id, key, x)
        ptrs[id] = p
        haptic()
        when (key.t) {
            T.BACK -> {
                ime.backspace()
                val r = object : Runnable { override fun run() { ime.backspace(); handler.postDelayed(this, 55) } }
                repeat = r
                handler.postDelayed(r, 420)
            }
            T.SHIFT -> {
                val now = SystemClock.uptimeMillis()
                shift = when {
                    shift == Shift.OFF -> Shift.ONCE
                    shift == Shift.ONCE && now - lastShiftTap < 350 -> Shift.LOCK
                    else -> Shift.OFF
                }
                lastShiftTap = now
                shiftHeld = true
                typedWhileShiftHeld = false
            }
            else -> {}
        }
        if (key.pops.isNotEmpty() || key.t == T.GLOBE) {
            val r = Runnable { longPress(p) }
            p.long = r
            handler.postDelayed(r, 380)
        }
        invalidate()
    }

    private fun longPress(p: Ptr) {
        val k = p.key ?: return
        if (k.t == T.GLOBE) { p.consumed = true; ime.pickKeyboard(); return }
        val upper = shift != Shift.OFF && page == 0
        val options = k.pops.map { if (upper) it.uppercase() else it }
        val ow = k.rect.width().coerceAtLeast(40 * dp)
        val w = ow * options.size
        val left = (k.rect.centerX() - ow / 2).coerceAtMost(width - w - 4 * dp).coerceAtLeast(4 * dp)
        val top = (k.rect.top - 50 * dp).coerceAtLeast(0f)
        popup = Popup(p.id, options, RectF(left, top, left + w, top + 50 * dp))
        haptic()
        invalidate()
    }

    private fun move(id: Int, x: Float, y: Float) {
        val p = ptrs[id] ?: return
        val pop = popup
        if (pop != null && pop.ptr == id) {
            val w = pop.rect.width() / pop.options.size
            val s = ((x - pop.rect.left) / w).toInt().coerceIn(0, pop.options.size - 1)
            if (s != pop.sel) { pop.sel = s; invalidate() }
            return
        }
        val k = p.key ?: return
        if (k.t == T.SPACE) {
            val step = 14 * dp
            while (abs(x - p.lastX) >= step) {
                val dir = if (x > p.lastX) 1 else -1
                ime.moveCursor(dir)
                p.lastX += dir * step
                if (!p.cursorMoved) { p.cursorMoved = true; haptic() }
            }
            return
        }
        // Sliding a finger to the neighbouring letter before lifting it types that letter instead.
        if (k.t == T.CHAR && !p.consumed) {
            val n = keyAt(x, y)
            if (n != null && n !== k && n.t == T.CHAR) {
                p.long?.let { handler.removeCallbacks(it) }
                p.key = n
                if (n.pops.isNotEmpty()) { val r = Runnable { longPress(p) }; p.long = r; handler.postDelayed(r, 380) }
                invalidate()
            }
        }
    }

    private fun up(id: Int) {
        val p = ptrs.remove(id) ?: return
        p.long?.let { handler.removeCallbacks(it) }
        val pop = popup
        if (pop != null && pop.ptr == id) {
            popup = null
            commitChar(pop.options[pop.sel], already = true)
            invalidate()
            return
        }
        val k = p.key
        if (k != null && !p.consumed) when (k.t) {
            T.CHAR -> commitChar(k.text)
            T.SPACE -> if (!p.cursorMoved) ime.space()
            T.BACK -> {}
            T.SHIFT -> {}
            T.SYM1 -> { page = 1; if (shift != Shift.LOCK) shift = Shift.OFF }
            T.SYM2 -> page = 2
            T.ABC -> page = 0
            T.GLOBE -> ime.nextKeyboard()
            T.ENTER -> ime.enter()
        }
        if (k?.t == T.BACK) { repeat?.let { handler.removeCallbacks(it) }; repeat = null }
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
        invalidate()
    }

    private fun cancelAll() {
        ptrs.values.forEach { p -> p.long?.let { handler.removeCallbacks(it) } }
        ptrs.clear()
        repeat?.let { handler.removeCallbacks(it) }
        repeat = null
        popup = null
        shiftHeld = false
    }
}
