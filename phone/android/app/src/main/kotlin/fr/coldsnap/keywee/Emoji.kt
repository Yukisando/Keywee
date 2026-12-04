package fr.coldsnap.keywee

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray

/** The emoji key's panel: pick by category, your recent ones first. Drawn by Android's own emoji font. */
@SuppressLint("ViewConstructor")
class EmojiPanel(context: Context, private val onPick: (String) -> Unit, private val onBack: () -> Unit,
                 private val onClose: () -> Unit) : FrameLayout(context) {
    private val look = Look(context)
    private val prefs = context.getSharedPreferences("keywee", Context.MODE_PRIVATE)
    private val grid = GridLayout(context).apply { columnCount = COLS }
    private val scroll = ScrollView(context)
    private val tabs = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private var current = 0

    companion object {
        private const val COLS = 8
        private val CATEGORIES: List<Pair<String, String>> = listOf(
            "😀" to "😀 😃 😄 😁 😆 😅 🤣 😂 🙂 🙃 😉 😊 😇 🥰 😍 🤩 😘 😗 😚 😙 🥲 😋 😛 😜 🤪 😝 🤑 🤗 🤭 🤫 🤔 🤐 🤨 😐 😑 😶 😏 😒 🙄 😬 😮‍💨 🤥 😌 😔 😪 🤤 😴 😷 🤒 🤕 🤢 🤮 🤧 🥵 🥶 🥴 😵 🤯 🤠 🥳 🥸 😎 🤓 🧐 😕 😟 🙁 😮 😯 😲 😳 🥺 😦 😧 😨 😰 😥 😢 😭 😱 😖 😣 😞 😓 😩 😫 🥱 😤 😡 😠 🤬 😈 👿 💀 💩 🤡 👻 👽 🤖 😺 😸 😹 😻 😼 😽 🙀 😿 😾",
            "👍" to "👋 🤚 🖐️ ✋ 🖖 👌 🤌 🤏 ✌️ 🤞 🤟 🤘 🤙 👈 👉 👆 👇 ☝️ 👍 👎 ✊ 👊 🤛 🤜 👏 🙌 👐 🤲 🤝 🙏 ✍️ 💅 🤳 💪 🦾 👀 👁️ 👅 👄 🧠 👶 🧒 👦 👧 🧑 👨 👩 🧓 👴 👵 🙋 🙅 🙆 🤷 🤦 💁 🙇 🧑‍💻 🧑‍🍳 🧑‍🎨 🏃 💃 🕺 👯 🧘 🛌 👫 👬 👭 💏 💑 👪",
            "❤️" to "❤️ 🧡 💛 💚 💙 💜 🤎 🖤 🤍 💔 ❣️ 💕 💞 💓 💗 💖 💘 💝 💟 ♥️ 💋 💌 💐 🌹 🥀 🌷 ✨ 🌟 ⭐ 💫 🔥 💥 💯 💢 💦 💨 🎉 🎊 🎁 🎈",
            "🐶" to "🐶 🐱 🐭 🐹 🐰 🦊 🐻 🐼 🐨 🐯 🦁 🐮 🐷 🐸 🐵 🙈 🙉 🙊 🐔 🐧 🐦 🐤 🦆 🦅 🦉 🐺 🐗 🐴 🦄 🐝 🐛 🦋 🐌 🐞 🐢 🐍 🦖 🐙 🦑 🦀 🐠 🐟 🐬 🐳 🦈 🐊 🐘 🦒 🐪 🐄 🐑 🐐 🦌 🐕 🐈 🐓 🦃 🕊️ 🐇 🦔 🥝 🌵 🎄 🌲 🌳 🌴 🌱 🌿 🍀 🍁 🍂 🍄 🌸 🌼 🌻 🌞 🌝 🌚 🌙 🌍 🪐 ☀️ ⛅ ☁️ 🌧️ ⛈️ ❄️ ☃️ 🌈 🌊",
            "🍕" to "🍏 🍎 🍐 🍊 🍋 🍌 🍉 🍇 🍓 🫐 🍒 🍑 🥭 🍍 🥥 🥝 🍅 🥑 🍆 🥔 🥕 🌽 🌶️ 🥒 🥦 🧄 🧅 🍄 🥜 🍞 🥐 🥖 🥨 🧀 🥚 🍳 🥞 🧇 🥓 🍗 🍖 🌭 🍔 🍟 🍕 🥪 🌮 🌯 🥗 🍝 🍜 🍲 🍣 🍱 🥟 🍤 🍙 🍚 🍰 🎂 🧁 🍫 🍬 🍭 🍮 🍩 🍪 🍿 ☕ 🍵 🧃 🥤 🍺 🍻 🥂 🍷 🥃 🍸 🍹 🍾 🧊",
            "⚽" to "⚽ 🏀 🏈 ⚾ 🎾 🏐 🏉 🎱 🏓 🏸 🥊 🎯 ⛳ 🎣 🎿 🏂 🏄 🚴 🏆 🥇 🥈 🥉 🎮 🕹️ 🎲 🧩 🎨 🎬 🎤 🎧 🎹 🥁 🎸 🎻 🎺 🚗 🚕 🚌 🏎️ 🚓 🚑 🚒 🚲 🛴 🏍️ ✈️ 🚀 🛸 🚁 ⛵ 🚢 🚆 🚇 🗺️ 🏔️ 🏕️ 🏖️ 🏝️ 🏠 🏡 🏢 🏰 🗼 🗽 ⛪ 🎡 🎢 🌃 🌆 🌅",
            "💡" to "⌚ 📱 💻 ⌨️ 🖥️ 🖨️ 🖱️ 💾 📷 📸 📹 🎥 📞 ☎️ 📺 📻 ⏰ ⏳ 🔋 🔌 💡 🔦 🕯️ 💸 💵 💶 💳 💎 🔧 🔨 🛠️ 🔩 ⚙️ 🧲 🔫 💣 🔪 🛡️ 🔮 💊 💉 🩹 🧻 🧼 🛁 🔑 🗝️ 🚪 🛋️ 🛏️ 🧸 🎀 📦 ✉️ 📩 📝 📁 📅 📌 📎 ✂️ 🔒 🔓 📖 📚 🔍",
            "✅" to "✅ ☑️ ✔️ ❌ ❎ ➕ ➖ ➗ ✖️ ♾️ ‼️ ⁉️ ❓ ❔ ❗ ❕ ⚠️ 🚫 ⛔ 📵 🔞 ♻️ 🔰 ⭕ 🛑 💤 🆗 🆕 🆒 🆓 🆙 🆘 ℹ️ 🔝 🔜 ▶️ ⏸️ ⏹️ ⏺️ ⏭️ ⏮️ 🔀 🔁 🔂 ⬆️ ⬇️ ⬅️ ➡️ ↩️ ↪️ 🔃 🔄 🎵 🎶 💲 ©️ ®️ ™️ 🔴 🟠 🟡 🟢 🔵 🟣 ⚫ ⚪ 🟤 🏁 🚩 🏳️ 🏴 🏳️‍🌈 🇫🇷 🇨🇭 🇧🇪 🇨🇦 🇬🇧 🇺🇸 🇪🇸 🇮🇹 🇩🇪 🇵🇹 🇯🇵",
        )
    }

    init {
        visibility = GONE
        setBackgroundColor(look.bg)
        isClickable = true
        val dp = look.dp
        scroll.apply {
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength((14 * dp).toInt())
            addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((4 * dp).toInt(), 0, (4 * dp).toInt(), (2 * dp).toInt())
            addView(button("ABC", 15f) { onClose() }, LinearLayout.LayoutParams((58 * dp).toInt(), (40 * dp).toInt()))
            addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(tabs)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            addView(button("⌫", 22f) { onBack() }.apply { typeface = look.font() },
                LinearLayout.LayoutParams((58 * dp).toInt(), (40 * dp).toInt()))
        }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (46 * dp).toInt()))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun button(label: String, size: Float, onTap: () -> Unit) = TextView(context).apply {
        text = label
        typeface = look.font()
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(look.ink)
        background = look.round(look.card, 10f)
        setOnClickListener { onTap() }
    }

    private fun recent(): List<String> = try {
        JSONArray(prefs.getString("emojiRecent", "[]")).let { a -> List(a.length()) { a.getString(it) } }
    } catch (_: Exception) { emptyList() }

    private fun used(e: String) =
        prefs.edit().putString("emojiRecent", JSONArray((listOf(e) + recent().filter { it != e }).take(COLS * 3)).toString()).apply()

    private fun tabList(): List<Pair<String, List<String>>> {
        val r = recent()
        val cats = CATEGORIES.map { it.first to it.second.split(' ') }
        return if (r.isEmpty()) cats else listOf("🕘" to r) + cats
    }

    val isOpen get() = visibility == VISIBLE

    fun open() {
        current = 0
        fillTabs()
        show(0)
        visibility = VISIBLE
        alpha = 0f
        translationY = 24 * look.dp
        animate().alpha(1f).translationY(0f).setDuration(160).setInterpolator(DecelerateInterpolator(1.6f)).start()
    }

    fun close() {
        if (!isOpen) return
        animate().alpha(0f).translationY(18 * look.dp).setDuration(120).withEndAction { visibility = GONE }.start()
    }

    private fun fillTabs() {
        tabs.removeAllViews()
        val dp = look.dp
        tabList().forEachIndexed { i, (icon, _) ->
            tabs.addView(TextView(context).apply {
                text = icon
                textSize = 19f
                gravity = Gravity.CENTER
                alpha = if (i == current) 1f else 0.55f
                background = if (i == current) look.round((look.yellow and 0x00FFFFFF) or 0x55000000, 10f) else null
                setOnClickListener { current = i; fillTabs(); show(i) }
            }, LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt()).apply { setMargins((2 * dp).toInt(), 0, (2 * dp).toInt(), 0) })
        }
    }

    private fun show(i: Int) {
        grid.removeAllViews()
        val dp = look.dp
        val cell = (resources.displayMetrics.widthPixels - (8 * dp).toInt()) / COLS
        for (e in tabList().getOrNull(i)?.second.orEmpty()) grid.addView(TextView(context).apply {
            text = e
            textSize = 25f
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            foreground = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf((look.yellow and 0x00FFFFFF) or 0x66000000), null, look.round(0xFFFFFFFF.toInt(), 10f))
            setOnClickListener { used(e); onPick(e) }
        }, GridLayout.LayoutParams().apply { width = cell; height = (46 * dp).toInt() })
        grid.setPadding((4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), 0)
        scroll.scrollTo(0, 0)
    }
}
