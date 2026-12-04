package fr.coldsnap.keywee

import android.content.ClipboardManager
import android.content.Context
import android.graphics.PointF
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import kotlin.concurrent.thread

/**
 * The Keywee keyboard. Being the phone's selected keyboard is the one way Android 10+ lets an app read the clipboard
 * in the background, so every copy made on the phone goes to the PCs by itself; and since Android keeps the selected
 * keyboard running, it also holds the links to the PCs, so no notification is needed while it is in use.
 * Nothing typed is stored or sent anywhere.
 */
class KeyweeKeyboard : InputMethodService() {
    private var view: KeyboardView? = null
    private var panel: ShortcutPanel? = null
    private var emoji: EmojiPanel? = null
    private var lastSpace = 0L
    private val main = Handler(Looper.getMainLooper())
    private lateinit var decoder: GlideDecoder

    // after a glided word: the next word gets a space first; the strip offers the other guesses
    private var pendingSpace = false
    private var lastGlide: String? = null

    /** A shortcut being written (after + in the shortcuts panel): the keys type here instead of into the app. */
    var draft: StringBuilder? = null; private set

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { sendCopy() }
    private val hubListener: () -> Unit = { view?.postInvalidate() }

    override fun onCreate() {
        super.onCreate()
        Hub.init(this)
        decoder = GlideDecoder(this)
        Hub.acquire("keyboard")
        KeyweeService.stop(this) // we keep the links up now: the notification can go
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).addPrimaryClipChangedListener(clipListener)
        Hub.addListener(hubListener)
    }

    override fun onDestroy() {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).removePrimaryClipChangedListener(clipListener)
        Hub.removeListener(hubListener)
        Hub.release("keyboard")
        // another keyboard was chosen: fall back to the background service (with its notification)
        KeyweeService.start(this)
        super.onDestroy()
    }

    /** A copy on the phone: read it (allowed: we are the selected keyboard) and hand it to every connected PC. */
    private fun sendCopy() = thread(isDaemon = true) {
        try { Hub.shareClipboardNow(this) } catch (_: Exception) {}
    }

    override fun onCreateInputView(): View {
        val kb = KeyboardView(this, this)
        val sp = ShortcutPanel(this,
            onPick = { s -> Shortcuts.used(this, s); type(s); hideShortcuts() },
            onAdd = { hideShortcuts(); startDraft() },
            onSettings = {
                hideShortcuts()
                requestHideSelf(0)
                startActivity(android.content.Intent(this, MainActivity::class.java).putExtra("settings", true)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
            },
            onClose = { hideShortcuts() })
        val ep = EmojiPanel(this, onPick = { e -> type(e) }, onBack = { backspace() }, onClose = { emoji?.close() })
        view = kb
        panel = sp
        emoji = ep
        return FrameLayout(this).apply {
            addView(kb, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            // the panel covers the keys, leaving the copies row above visible
            addView(sp, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, kb.keysHeight.toInt()).apply {
                topMargin = kb.keysTop.toInt()
            })
            addView(ep, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, kb.keysHeight.toInt()).apply {
                topMargin = kb.keysTop.toInt()
            })
        }
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val numeric = cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE || cls == InputType.TYPE_CLASS_DATETIME
        view?.start(if (numeric) 1 else 0, enterLabel(info))
        panel?.visibility = View.GONE
        emoji?.visibility = View.GONE
        draft = null
        pendingSpace = false
        lastGlide = null
        autoCap()
        Hub.pokeAll() // the phone may have slept: reconnect now rather than at the next retry
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        panel?.visibility = View.GONE
        emoji?.visibility = View.GONE
        super.onFinishInputView(finishingInput)
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        autoCap()
    }

    override fun onEvaluateFullscreenMode() = false

    private fun autoCap() {
        if (draft != null) { view?.autoCap(false); return } // e-mail addresses: no capital to start
        val ic = currentInputConnection ?: return
        val type = currentInputEditorInfo?.inputType ?: 0
        view?.autoCap(type != 0 && ic.getCursorCapsMode(type) != 0)
    }

    private fun action(info: EditorInfo?): Int {
        if (info == null) return EditorInfo.IME_ACTION_NONE
        if (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return EditorInfo.IME_ACTION_NONE
        if (info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0) return EditorInfo.IME_ACTION_NONE
        return info.imeOptions and EditorInfo.IME_MASK_ACTION
    }

    private fun enterLabel(info: EditorInfo) = when (action(info)) {
        EditorInfo.IME_ACTION_GO -> "Go"
        EditorInfo.IME_ACTION_SEARCH -> "Search"
        EditorInfo.IME_ACTION_SEND -> "Send"
        EditorInfo.IME_ACTION_NEXT -> "Next"
        EditorInfo.IME_ACTION_DONE -> "Done"
        EditorInfo.IME_ACTION_PREVIOUS -> "Back"
        else -> "⏎"
    }

    // ---- what the keys do ----

    fun type(s: String) {
        draft?.let { it.append(s); view?.invalidate(); return }
        val ic = currentInputConnection ?: return
        // a letter right after a glided word starts a new word; punctuation sticks to it
        val text = if (pendingSpace && s.firstOrNull()?.isLetterOrDigit() == true) " $s" else s
        ic.commitText(text, 1)
        pendingSpace = false
        lastGlide = null
        lastSpace = 0
    }

    /** Space; a quick second space after a word becomes ". " like other phone keyboards. */
    fun space() {
        draft?.let { it.append(' '); view?.invalidate(); return }
        val ic = currentInputConnection ?: return
        pendingSpace = false
        lastGlide = null
        val now = SystemClock.uptimeMillis()
        if (now - lastSpace < 450) {
            val before = ic.getTextBeforeCursor(2, 0)
            if (before != null && before.length == 2 && before[1] == ' ' && before[0].isLetterOrDigit()) {
                ic.deleteSurroundingText(1, 0)
                ic.commitText(". ", 1)
                lastSpace = 0
                return
            }
        }
        ic.commitText(" ", 1)
        lastSpace = now
    }

    fun backspace() {
        draft?.let { if (it.isNotEmpty()) it.deleteCharAt(it.length - 1); view?.invalidate(); return }
        val ic = currentInputConnection ?: return
        val glided = lastGlide
        pendingSpace = false
        lastGlide = null
        lastSpace = 0
        view?.showAlts(emptyList())
        if (!ic.getSelectedText(0).isNullOrEmpty()) { ic.commitText("", 1); return }
        // Backspace right after a glide removes the whole word, like Gboard
        if (glided != null && ic.getTextBeforeCursor(glided.length, 0)?.toString() == glided) {
            ic.deleteSurroundingText(glided.length, 0)
            return
        }
        sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL) // a key event works in every field, emoji pairs included
    }

    fun moveCursor(dir: Int) = if (draft != null) Unit else sendDownUpKeyEvents(if (dir < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT)

    fun enter() {
        if (draft != null) { saveDraft(); return }
        pendingSpace = false
        lastGlide = null
        val a = action(currentInputEditorInfo)
        if (a == EditorInfo.IME_ACTION_NONE || a == EditorInfo.IME_ACTION_UNSPECIFIED) sendKeyChar('\n')
        else currentInputConnection?.performEditorAction(a)
        lastSpace = 0
    }

    /** A finished glide: decode it off the main thread, type the best word, offer the others. */
    fun glide(trace: List<PointF>, centers: Map<Char, PointF>, keyW: Float, case: (String) -> String) {
        // which language you are writing in, from the words before the cursor (French "d'un" beats English "fun")
        val before = currentInputConnection?.getTextBeforeCursor(160, 0)?.toString().orEmpty()
        thread(isDaemon = true) { glideDecode(trace, centers, keyW, case, before) }
    }

    private fun glideDecode(trace: List<PointF>, centers: Map<Char, PointF>, keyW: Float, case: (String) -> String, before: String) {
        val words = decoder.decode(trace, centers, keyW, decoder.frenchWeight(before)).map(case)
        main.post {
            if (words.isEmpty()) {
                if (!decoder.ready) Toast.makeText(this, "Glide typing is still loading its words", Toast.LENGTH_SHORT).show()
                return@post
            }
            draft?.let { d ->
                if (d.isNotEmpty() && !d.endsWith(" ")) d.append(' ')
                d.append(words[0])
                view?.invalidate()
                return@post
            }
            val ic = currentInputConnection ?: return@post
            val before = ic.getTextBeforeCursor(1, 0)?.toString().orEmpty()
            val space = pendingSpace || (before.isNotEmpty() && !before[0].isWhitespace() && before[0] !in "([{\"'«-/@’")
            ic.commitText((if (space) " " else "") + words[0], 1)
            lastGlide = words[0]
            pendingSpace = true
            lastSpace = 0
            view?.showAlts(words)
        }
    }

    /** One of the other guesses tapped in the strip: swap it for the word just glided. */
    fun swapGlide(word: String) {
        val ic = currentInputConnection ?: return
        val last = lastGlide ?: return
        if (ic.getTextBeforeCursor(last.length, 0)?.toString() != last) return
        ic.deleteSurroundingText(last.length, 0)
        ic.commitText(word, 1)
        lastGlide = word
        pendingSpace = true
    }

    fun showShortcuts() { emoji?.close(); panel?.open() }
    fun showEmoji() { panel?.close(); emoji?.open() }
    private fun hideShortcuts() { panel?.close() }

    // ---- writing a new shortcut right in the keyboard ----

    private fun startDraft() {
        draft = StringBuilder()
        view?.showAlts(emptyList())
        autoCap()
        view?.invalidate()
    }

    /** Your last copy, offered to fill the new shortcut in one tap (text only, not a password). */
    val draftSuggestion: String?
        get() = Hub.recentClips.firstOrNull { it.item.text != null && !it.item.sensitive }?.item?.text
            ?.trim()?.takeIf { it.isNotEmpty() && it.length <= 200 && Shortcuts.list(this).none { s -> s == it } }

    fun fillDraft(s: String) { draft?.let { it.setLength(0); it.append(s); view?.invalidate() } }

    fun saveDraft() {
        val text = draft?.toString()?.trim() ?: return
        draft = null
        if (text.isNotEmpty()) Shortcuts.add(this, text)
        autoCap()
        view?.invalidate()
        showShortcuts() // back to the list, the new one on top
    }

    fun cancelDraft() {
        draft = null
        autoCap()
        view?.invalidate()
    }

    /** A recent copy tapped in the top row. */
    fun paste(entry: Hub.Recent) {
        val item = entry.item
        if (item.text != null) { type(item.text); return }
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo
        val accepts = info != null && EditorInfoCompat.getContentMimeTypes(info).any { it == "*/*" || it.startsWith("image/") }
        if (accepts) {
            val (uri, mime) = ClipboardBridge.fileFor(this, item)
            val content = InputContentInfoCompat(uri, android.content.ClipDescription("Picture", arrayOf(mime)), null)
            if (InputConnectionCompat.commitContent(ic, info!!, content, InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)) return
        }
        try { ClipboardBridge.write(this, item) } catch (_: Exception) {}
        Toast.makeText(this, "Picture copied: hold the field and tap Paste", Toast.LENGTH_SHORT).show()
    }
}
