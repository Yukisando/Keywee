package fr.coldsnap.keywee

import android.content.ClipboardManager
import android.content.Context
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import kotlin.concurrent.thread

/**
 * The Keywee keyboard (Swiss French QWERTZ). Being the phone's selected keyboard is the one way Android 10+ lets an
 * app read the clipboard in the background, so every copy made on the phone goes to the PCs by itself. Its top row
 * shows the last copies (phone and PCs), one tap to paste. Nothing typed is stored or sent anywhere.
 */
class KeyweeKeyboard : InputMethodService() {
    private var view: KeyboardView? = null
    private var lastSpace = 0L

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { sendCopy() }
    private val hubListener: () -> Unit = { view?.postInvalidate() }

    override fun onCreate() {
        super.onCreate()
        Hub.init(this)
        KeyweeService.start(this)
        if (Hub.hasPcs) Hub.start() // the links live in this process too, should the service not be allowed to start
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).addPrimaryClipChangedListener(clipListener)
        Hub.addListener(hubListener)
    }

    override fun onDestroy() {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).removePrimaryClipChangedListener(clipListener)
        Hub.removeListener(hubListener)
        super.onDestroy()
    }

    /** A copy on the phone: read it (allowed: we are the selected keyboard) and hand it to every connected PC. */
    private fun sendCopy() = thread(isDaemon = true) {
        try { Hub.shareClipboardNow(this) } catch (_: Exception) {}
    }

    override fun onCreateInputView(): View = KeyboardView(this, this).also { view = it }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val numeric = cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE || cls == InputType.TYPE_CLASS_DATETIME
        view?.start(if (numeric) 1 else 0, enterLabel(info))
        autoCap()
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        autoCap()
    }

    override fun onEvaluateFullscreenMode() = false

    private fun autoCap() {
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
        currentInputConnection?.commitText(s, 1)
        lastSpace = 0
    }

    /** Space; a quick second space after a word becomes ". " like other phone keyboards. */
    fun space() {
        val ic = currentInputConnection ?: return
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
        val ic = currentInputConnection ?: return
        if (!ic.getSelectedText(0).isNullOrEmpty()) ic.commitText("", 1)
        else sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL) // a key event works in every field, emoji pairs included
        lastSpace = 0
    }

    fun moveCursor(dir: Int) = sendDownUpKeyEvents(if (dir < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT)

    fun enter() {
        val a = action(currentInputEditorInfo)
        if (a == EditorInfo.IME_ACTION_NONE || a == EditorInfo.IME_ACTION_UNSPECIFIED) sendKeyChar('\n')
        else currentInputConnection?.performEditorAction(a)
        lastSpace = 0
    }

    /** Globe key: back to the keyboard used before (Samsung's, for voice typing...). */
    fun nextKeyboard() {
        val switched = Build.VERSION.SDK_INT >= 28 && switchToPreviousInputMethod()
        if (!switched) pickKeyboard()
    }

    fun pickKeyboard() = (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()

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
