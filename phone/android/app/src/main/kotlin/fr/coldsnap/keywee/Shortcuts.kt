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

    fun list(c: Context): List<String> {
        val raw = prefs(c).getString("shortcuts", null) ?: return emptyList()
        return try { JSONArray(raw).let { a -> List(a.length()) { a.getString(it) } } } catch (_: Exception) { emptyList() }
    }

    private fun save(c: Context, items: List<String>) =
        prefs(c).edit().putString("shortcuts", JSONArray(items).toString()).apply()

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
 * Hold Space: your shortcuts slide in over the keys. Scroll, tap one to type it; + adds a new one.
 */
@SuppressLint("ViewConstructor")
class ShortcutPanel(context: Context, private val onPick: (String) -> Unit, private val onAdd: () -> Unit,
                    private val onClose: () -> Unit) : FrameLayout(context) {
    private val look = Look(context)
    private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    init {
        visibility = GONE
        setBackgroundColor(look.bg)
        isClickable = true // keep touches from reaching the keys underneath
        val dp = look.dp
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((14 * dp).toInt(), (6 * dp).toInt(), (8 * dp).toInt(), (2 * dp).toInt())
            addView(TextView(context).apply {
                text = "Shortcuts"
                typeface = look.font()
                textSize = 16f
                setTextColor(look.ink)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(roundButton("+", look.yellow, look.navy) { onAdd() })
            addView(View(context), LinearLayout.LayoutParams((8 * dp).toInt(), 1))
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

    private fun roundButton(label: String, bg: Int, fg: Int, onTap: () -> Unit) = TextView(context).apply {
        text = label
        typeface = look.font()
        textSize = 22f
        gravity = Gravity.CENTER
        setTextColor(fg)
        background = look.round(bg, 19f)
        layoutParams = LinearLayout.LayoutParams((38 * look.dp).toInt(), (38 * look.dp).toInt())
        setOnClickListener { onTap() }
    }

    val isOpen get() = visibility == VISIBLE

    fun open() {
        fill()
        visibility = VISIBLE
        alpha = 0f
        translationY = 28 * look.dp
        animate().alpha(1f).translationY(0f).setDuration(170).setInterpolator(DecelerateInterpolator(1.6f)).start()
        // cards follow one after the other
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

    private fun fill() {
        list.removeAllViews()
        val dp = look.dp
        val items = Shortcuts.list(context)
        if (items.isEmpty()) {
            list.addView(TextView(context).apply {
                text = "No shortcuts yet. Tap + to add your e-mail addresses, phone number or anything long to type: " +
                    "they come back here every time you hold the space bar."
                typeface = look.font(false)
                textSize = 14f
                setLineSpacing(0f, 1.25f)
                setTextColor(look.dim)
                setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), 0)
            })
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
            background = look.round(look.card, 12f)
            foreground = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf((look.yellow and 0x00FFFFFF) or 0x66000000), null, look.round(0xFFFFFFFF.toInt(), 12f))
            setOnClickListener { onPick(s) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (50 * dp).toInt()).apply {
            setMargins((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
        })
    }
}

/**
 * A small sheet to add a shortcut, opened from the keyboard's +. Offers what you last copied, so adding an address
 * you just copied is one tap.
 */
class AddShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val look = Look(this)
        val dp = look.dp
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0x66000000))
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        val field = EditText(this).apply {
            hint = "e.g. nathan@example.com"
            typeface = look.font(false)
            textSize = 17f
            setTextColor(look.ink)
            setHintTextColor(look.dim)
            background = look.round(look.bg, 12f)
            setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
        }
        fun done(save: Boolean) {
            if (save) Shortcuts.add(this, field.text.toString())
            finish()
        }
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = look.round(look.card, 22f)
            setPadding((20 * dp).toInt(), (18 * dp).toInt(), (20 * dp).toInt(), (14 * dp).toInt())
            addView(TextView(context).apply {
                text = "New shortcut"
                typeface = look.font()
                textSize = 19f
                setTextColor(look.ink)
            })
            addView(TextView(context).apply {
                text = "It shows up when you hold the space bar."
                typeface = look.font(false)
                textSize = 13f
                setTextColor(look.dim)
                setPadding(0, (2 * dp).toInt(), 0, (12 * dp).toInt())
            })
            addView(field)
        }
        // what was just copied, as a one-tap fill (this window has focus, so Android lets us read it)
        val copied = try {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
        } catch (_: Exception) { null }?.trim()?.takeIf { it.isNotEmpty() && it.length <= 200 && Shortcuts.list(this).none { s -> s == it } }
        if (copied != null) sheet.addView(TextView(this).apply {
            text = "Use what you copied: ${copied.replace('\n', ' ').take(40)}"
            typeface = look.font()
            textSize = 14f
            setTextColor(look.navy)
            background = look.round((look.yellow and 0x00FFFFFF) or 0x55000000, 12f)
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener { field.setText(copied); field.setSelection(copied.length) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (10 * dp).toInt()
        })
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, (14 * dp).toInt(), 0, 0)
            fun button(label: String, bg: Int, fg: Int, onTap: () -> Unit) = TextView(context).apply {
                text = label
                typeface = look.font()
                textSize = 15f
                setTextColor(fg)
                background = look.round(bg, 20f)
                setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (10 * dp).toInt())
                setOnClickListener { onTap() }
            }
            addView(button("Cancel", look.card, look.ink) { done(false) })
            addView(View(context), LinearLayout.LayoutParams((8 * dp).toInt(), 1))
            addView(button("Add", look.yellow, look.navy) { done(true) })
        }
        sheet.addView(buttons)
        val root = FrameLayout(this).apply {
            setOnClickListener { done(false) }
            addView(sheet, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                setMargins((12 * dp).toInt(), 0, (12 * dp).toInt(), (12 * dp).toInt())
            })
        }
        sheet.isClickable = true
        setContentView(root)
        field.requestFocus()
        field.postDelayed({ (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field, 0) }, 150)
    }

    companion object {
        fun open(c: Context) = c.startActivity(Intent(c, AddShortcutActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
    }
}
