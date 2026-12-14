package fr.coldsnap.keywee

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray

/** Nathan's own snippets (e-mail addresses, long words...), typed in one tap from the keyboard. Kept on the phone. */
object Shortcuts {
    private fun prefs(c: Context) = c.getSharedPreferences("keywee", Context.MODE_PRIVATE)

    // read once, then kept until the list changes (the keyboard asks on every letter)
    private var cache: List<String>? = null
    private var wordCache: Set<String>? = null

    fun list(c: Context): List<String> {
        cache?.let { return it }
        val raw = prefs(c).getString("shortcuts", null)
        val l = if (raw == null) emptyList() else try { JSONArray(raw).let { a -> List(a.length()) { a.getString(it) } } } catch (_: Exception) { emptyList() }
        cache = l
        return l
    }

    private fun save(c: Context, items: List<String>) {
        cache = items; wordCache = null
        prefs(c).edit().putString("shortcuts", JSONArray(items).toString()).apply()
    }

    /** Every word inside your shortcuts, lowercase: autocorrect never touches them ("soht" stays "soht"). */
    fun words(c: Context): Set<String> = wordCache ?: list(c).flatMap { s ->
        Regex("[\\p{L}'’]+").findAll(s.lowercase()).map { it.value.trim('\'', '’') }.filter { it.isNotEmpty() }.toList()
    }.toSet().also { wordCache = it }

    /** Shortcuts that start with the word being typed (2 letters at least), most recently used first. */
    fun starting(c: Context, typed: String): List<String> {
        if (typed.length < 2) return emptyList()
        return list(c).filter { it.length >= typed.length && it.startsWith(typed, ignoreCase = true) }
    }

    fun add(c: Context, s: String) {
        val t = s.trim()
        if (t.isEmpty()) return
        save(c, listOf(t) + list(c).filter { it != t })
    }

    fun remove(c: Context, s: String) = save(c, list(c).filter { it != s })

    /** Most recently used first, so the ones you need float to the top. */
    fun used(c: Context, s: String) { if (list(c).firstOrNull() != s) add(c, s) }
}

/** Shared look for the keyboard's own panels: Keywee colours, Cooldown, light/dark like the phone. */
internal class Look(private val c: Context) {
    val dp = c.resources.displayMetrics.density
    val dark = (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val bg = if (dark) 0xFF14172B.toInt() else 0xFFEDE3DC.toInt()
    val card = if (dark) 0xFF2B3052.toInt() else 0xFFFFFFFF.toInt()
    val ink = if (dark) 0xFFFBF3EE.toInt() else 0xFF1F2350.toInt()
    val dim = (ink and 0x00FFFFFF) or 0x99000000.toInt()
    val yellow = 0xFFF2B440.toInt()
    val navy = 0xFF1F2350.toInt()
    fun font(semi: Boolean = true): Typeface = try {
        Typeface.createFromAsset(c.assets, "flutter_assets/assets/fonts/Cooldown-${if (semi) "SemiBold" else "Regular"}.ttf")
    } catch (_: Exception) { Typeface.DEFAULT }
    fun round(color: Int, r: Float) = GradientDrawable().apply { setColor(color); cornerRadius = r * dp }
}

/**
 * Hold Space: your shortcuts slide in over the keys. Scroll, tap one to type it; + adds a new one. The Clipboard tab
 * beside them lists your recent copies, there even while the top row keeps them out of the way.
 */
@SuppressLint("ViewConstructor")
class ShortcutPanel(context: Context, private val onPick: (String) -> Unit, private val onAdd: () -> Unit,
                    private val onSettings: () -> Unit, private val onApp: () -> Unit, private val onClose: () -> Unit,
                    private val onPaste: (Hub.Recent) -> Unit) : FrameLayout(context) {
    private val look = Look(context)
    private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var clipTab = false
    private lateinit var tabShortcuts: TextView
    private lateinit var tabClips: TextView
    private lateinit var addButton: View
    private lateinit var addGap: View

    init {
        visibility = GONE
        setBackgroundColor(look.bg)
        isClickable = true // keep touches from reaching the keys underneath
        val dp = look.dp
        tabShortcuts = tab("Shortcuts") { showTab(false) }
        tabClips = tab("Clipboard") { showTab(true) }
        val tabs = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = look.round(look.card, 19f)
            val pad = (3 * dp).toInt(); setPadding(pad, pad, pad, pad)
            addView(tabShortcuts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            addView(tabClips, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((10 * dp).toInt(), (6 * dp).toInt(), (8 * dp).toInt(), (2 * dp).toInt())
            addView(tabs, LinearLayout.LayoutParams(0, (38 * dp).toInt(), 1f))
            addView(View(context), LinearLayout.LayoutParams((8 * dp).toInt(), 1))
            // the app itself: mouse and keys for the PC, one tap away
            addView(iconButton(R.drawable.kw_mouse, "Open Keywee") { onApp() })
            addView(View(context), LinearLayout.LayoutParams((6 * dp).toInt(), 1))
            addView(iconButton(R.drawable.kw_settings, "Keyboard settings") { onSettings() })
            addGap = View(context)
            addView(addGap, LinearLayout.LayoutParams((6 * dp).toInt(), 1))
            addButton = roundButton("+", look.yellow, look.navy) { onAdd() }
            addView(addButton)
            addView(View(context), LinearLayout.LayoutParams((6 * dp).toInt(), 1))
            addView(roundButton("×", look.card, look.ink) { onClose() })
        }
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength((18 * dp).toInt())
            addView(list)
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (50 * dp).toInt()))
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun tab(label: String, onTap: () -> Unit) = TextView(context).apply {
        text = label
        typeface = look.font()
        textSize = 14f
        maxLines = 1
        gravity = Gravity.CENTER
        setOnClickListener { onTap() }
    }

    private fun iconButton(icon: Int, what: String, onTap: () -> Unit) = android.widget.ImageView(context).apply {
        setImageResource(icon)
        setColorFilter(look.ink)
        val pad = (8 * look.dp).toInt(); setPadding(pad, pad, pad, pad)
        background = look.round(look.card, 18f)
        contentDescription = what
        setOnClickListener { onTap() }
        layoutParams = LinearLayout.LayoutParams((36 * look.dp).toInt(), (36 * look.dp).toInt())
    }

    private fun roundButton(label: String, bg: Int, fg: Int, onTap: () -> Unit) = TextView(context).apply {
        text = label
        typeface = look.font()
        textSize = 22f
        gravity = Gravity.CENTER
        setTextColor(fg)
        background = look.round(bg, 18f)
        layoutParams = LinearLayout.LayoutParams((36 * look.dp).toInt(), (36 * look.dp).toInt())
        setOnClickListener { onTap() }
    }

    val isOpen get() = visibility == VISIBLE

    /** Opens on the shortcuts; the Clipboard tab is one tap away. */
    fun open() {
        setTab(false)
        visibility = VISIBLE
        alpha = 0f
        translationY = 28 * look.dp
        animate().alpha(1f).translationY(0f).setDuration(170).setInterpolator(DecelerateInterpolator(1.6f)).start()
        cascade()
    }

    private fun showTab(clips: Boolean) { if (clips != clipTab) { setTab(clips); cascade() } }

    private fun setTab(clips: Boolean) {
        clipTab = clips
        for ((t, on) in listOf(tabShortcuts to !clips, tabClips to clips)) {
            t.background = if (on) look.round(look.yellow, 16f) else null
            t.setTextColor(if (on) look.navy else look.dim)
        }
        // + adds a shortcut: no use on the copies
        addButton.visibility = if (clips) GONE else VISIBLE
        addGap.visibility = addButton.visibility
        if (clips) fillClips() else fill()
    }

    /** Cards follow one after the other. */
    private fun cascade() {
        for (i in 0 until list.childCount) {
            val v = list.getChildAt(i)
            v.alpha = 0f
            v.translationY = 14 * look.dp
            v.animate().alpha(1f).translationY(0f).setStartDelay(40L + 28L * min(i, 8)).setDuration(180)
                .setInterpolator(DecelerateInterpolator()).start()
        }
    }

    private fun min(a: Int, b: Int) = if (a < b) a else b

    fun close() {
        if (!isOpen) return
        animate().alpha(0f).translationY(20 * look.dp).setDuration(130).withEndAction { visibility = GONE }.start()
    }

    private fun note(s: String) = TextView(context).apply {
        text = s
        typeface = look.font(false)
        textSize = 14f
        setLineSpacing(0f, 1.25f)
        setTextColor(look.dim)
        val dp = look.dp
        setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), 0)
    }

    /** A tappable card: Keywee's card colour, a yellow ripple. */
    private fun View.asCard(onTap: () -> Unit) {
        background = look.round(look.card, 12f)
        foreground = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf((look.yellow and 0x00FFFFFF) or 0x66000000), null, look.round(0xFFFFFFFF.toInt(), 12f))
        setOnClickListener { onTap() }
    }

    private fun cardParams(h: Float) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (h * look.dp).toInt()).apply {
        val dp = look.dp
        setMargins((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
    }

    private fun fill() {
        list.removeAllViews()
        val dp = look.dp
        val items = Shortcuts.list(context)
        if (items.isEmpty()) {
            list.addView(note("No shortcuts yet. Tap + to add your e-mail addresses, phone number or anything long to type: " +
                "they come back here every time you hold the space bar."))
            return
        }
        for (s in items) list.addView(TextView(context).apply {
            text = s.replace('\n', ' ')
            typeface = look.font()
            textSize = 16f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(look.ink)
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * dp).toInt(), 0, (16 * dp).toInt(), 0)
            asCard { onPick(s) }
        }, cardParams(50f))
    }

    /** Hold a copy: it leaves the list. */
    private fun View.forgetOnHold(e: Hub.Recent) = setOnLongClickListener {
        Hub.forget(e)
        android.widget.Toast.makeText(context, "Removed from your copies", android.widget.Toast.LENGTH_SHORT).show()
        fillClips()
        true
    }

    /** Your recent copies, newest first: tap one to put it in the field; hold one to remove it. */
    private fun fillClips() {
        list.removeAllViews()
        val dp = look.dp
        val clips = Hub.recentClips
        if (clips.isEmpty()) {
            list.addView(note("Nothing copied yet. What you copy on this phone or on your PCs shows here."))
            return
        }
        for (e in clips) {
            val t = e.item.text
            if (t == null) {
                val bmp = e.thumbnail() ?: continue
                list.addView(FrameLayout(context).apply {
                    val pad = (6 * dp).toInt(); setPadding(pad, pad, pad, pad)
                    addView(android.widget.ImageView(context).apply {
                        setImageBitmap(bmp)
                        scaleType = android.widget.ImageView.ScaleType.FIT_START
                        adjustViewBounds = true
                        contentDescription = "Copied picture"
                    }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
                    asCard { onPaste(e) }
                    forgetOnHold(e)
                }, cardParams(84f))
                continue
            }
            list.addView(TextView(context).apply {
                text = if (e.item.sensitive) "••••••••" else t.trim().replace(Regex("\\s+"), " ")
                typeface = look.font()
                textSize = 15f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(look.ink)
                gravity = Gravity.CENTER_VERTICAL
                setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
                asCard { onPaste(e) }
                forgetOnHold(e)
                minHeight = (50 * dp).toInt()
            }, cardParams(0f).apply { height = ViewGroup.LayoutParams.WRAP_CONTENT })
        }
    }
}
