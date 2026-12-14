package fr.coldsnap.keywee

import android.content.ClipboardManager
import android.content.Context
import android.graphics.PointF
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.Log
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
        Screenshots.acquire(this, "keyboard")
    }

    override fun onDestroy() {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).removePrimaryClipChangedListener(clipListener)
        Hub.removeListener(hubListener)
        Screenshots.release("keyboard")
        Hub.release("keyboard")
        // another keyboard was chosen: fall back to the background service (with its notification)
        KeyweeService.start(this)
        super.onDestroy()
    }

    /** A copy on the phone: read it (allowed: we are the selected keyboard) and hand it to every connected PC. */
    private fun sendCopy() = thread(isDaemon = true) {
        try { Hub.shareClipboardNow(this) } catch (_: Exception) {}
    }

    /** Light or dark, like the phone: the views below take their colours from this when they are made. */
    private val systemDark get() = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES
    private var viewsDark: Boolean? = null

    override fun onCreateInputView(): View {
        viewsDark = systemDark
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
            onApp = {
                hideShortcuts()
                requestHideSelf(0)
                startActivity(android.content.Intent(this, MainActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
            },
            onClose = { hideShortcuts() },
            onPaste = { e -> hideShortcuts(); paste(e) })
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
        // the phone went dark (or light) since the keys were made: make them again in the new colours
        if (viewsDark != null && viewsDark != systemDark) setInputView(onCreateInputView())
        super.onStartInputView(info, restarting)
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val numeric = cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE || cls == InputType.TYPE_CLASS_DATETIME
        view?.start(if (numeric) KeyboardView.NUM else 0, enterLabel(info))
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        // passwords, e-mail addresses and links are typed exactly as tapped
        smart = cls == InputType.TYPE_CLASS_TEXT && variation !in setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI)
        lastFix = null
        if (!restarting) fixes.clear()
        undo = null
        // Settings may have reset what Keywee learnt
        words.reload()
        panel?.visibility = View.GONE
        emoji?.visibility = View.GONE
        draft = null
        pendingSpace = false
        lastGlide = null
        suggestOff = false
        autoCap()
        suggest()
        Hub.pokeAll() // the phone may have slept: reconnect now rather than at the next retry
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        view?.saveAim()
        endDictation()
        panel?.visibility = View.GONE
        emoji?.visibility = View.GONE
        super.onFinishInputView(finishingInput)
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        selStart = newSelStart; selEnd = newSelEnd
        autoCap()
        suggest()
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

    // ---- dictation: the mic in the top row, Android's own speech recognition ----
    private var recognizer: android.speech.SpeechRecognizer? = null
    var dictating = false; private set
    /** What has been heard so far, shown in the top row while you speak. */
    var heard = ""; private set

    /** Tap: listen to one stretch of speech, written when you pause. Tap again to stop early. */
    fun toggleDictation() {
        if (dictating) { if (recognizer == null) endDictation() else recognizer?.stopListening() }
        else { retries = 0; cloudDictation = false; startDictation() }
    }
    private var retries = 0

    /** The language being listened for ("fr-FR" or "en-US"); the FR/EN button in the top row flips it. */
    var dictLang = "fr-FR"; private set

    fun switchDictationLanguage() {
        val other = if (dictLang == "fr-FR") "en-US" else "fr-FR"
        getSharedPreferences("keywee", MODE_PRIVATE).edit().putString("dictLang", other).apply()
        endDictation()
        dictLang = other
        dictating = true // stays "listening" while the speech service lets go of the last session
        view?.invalidate()
        main.postDelayed({ if (dictating && recognizer == null) startDictation(other) }, 350)
    }

    private fun startDictation(force: String? = null) {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Allow the microphone for Keywee, then tap the mic again", Toast.LENGTH_LONG).show()
            startActivity(android.content.Intent(this, MainActivity::class.java).putExtra("mic", true)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
            return
        }
        if (!android.speech.SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "This phone has no speech recognition to dictate with", Toast.LENGTH_LONG).show()
            return
        }
        // the language of what is already written, else the one you used last
        val before = currentInputConnection?.getTextBeforeCursor(160, 0)?.toString().orEmpty()
        val words = Regex("\\p{L}{2,}").findAll(before).count()
        val last = getSharedPreferences("keywee", MODE_PRIVATE).getString("dictLang", "fr-FR")!!
        val lang = force ?: if (words >= 2) (if (decoder.frenchWeight(before) >= 0.5f) "fr-FR" else "en-US") else last
        dictLang = lang
        val both = arrayListOf(lang, if (lang == "fr-FR") "en-US" else "fr-FR")
        // With French and English offline, Android's on-device recognizer hears whichever you speak (one language per
        // stretch); Google's online one keeps to the language asked for, so it comes with the FR/EN button.
        // First time: look which offline languages the phone has (and fetch the missing ones), then listen.
        if (offline == null && android.os.Build.VERSION.SDK_INT >= 34 && android.speech.SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
            dictating = true; heard = ""; view?.invalidate()
            // a moment after the check lets go of the speech service, else the first session is cut off (error 11)
            checkOffline { main.postDelayed({ if (dictating && recognizer == null) startDictation(force) }, 300) }
            return
        }
        val onDevice = bilingual
        val r = if (onDevice) android.speech.SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            else android.speech.SpeechRecognizer.createSpeechRecognizer(this)
        r.setRecognitionListener(object : android.speech.RecognitionListener {
            override fun onReadyForSpeech(params: android.os.Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEvent(eventType: Int, params: android.os.Bundle?) {}
            override fun onPartialResults(b: android.os.Bundle?) {
                if (recognizer !== r) return // an old session, already replaced
                b?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { heard = it; view?.invalidate() }
            }
            override fun onEndOfSpeech() {}
            override fun onResults(b: android.os.Bundle?) {
                if (recognizer !== r) return // an old session, already replaced
                val said = b?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                endDictation()
                if (said.isNotBlank()) commitDictation(said)
            }
            override fun onError(error: Int) {
                if (recognizer !== r) return // an old session, already replaced
                android.util.Log.i("KeyweeDict", "error $error onDevice=$onDevice")
                // a hiccup (the speech service restarting, the mic not free yet): try again, a few times at most
                if (error in setOf(android.speech.SpeechRecognizer.ERROR_SERVER_DISCONNECTED, android.speech.SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                        android.speech.SpeechRecognizer.ERROR_AUDIO) && retries++ < 3) {
                    r.destroy(); recognizer = null
                    main.postDelayed({ if (dictating && recognizer == null) startDictation(dictLang) }, 400)
                    return
                }
                // the offline French or English can't be used: Google's online one, with the FR/EN button
                if (onDevice && error in setOf(android.speech.SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                        android.speech.SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, android.speech.SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
                        android.speech.SpeechRecognizer.ERROR_SERVER, android.speech.SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT)) {
                    cloudDictation = true
                    r.destroy(); recognizer = null
                    main.postDelayed({ if (dictating && recognizer == null) startDictation(dictLang) }, 200)
                    return
                }
                endDictation()
                if (error != android.speech.SpeechRecognizer.ERROR_NO_MATCH && error != android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT &&
                    error != android.speech.SpeechRecognizer.ERROR_CLIENT)
                    Toast.makeText(this@KeyweeKeyboard, "Dictation stopped: speech recognition failed (error $error). Try again.", Toast.LENGTH_SHORT).show()
            }
        })
        recognizer = r
        r.startListening(android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, lang)
            .putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .apply {
                // Android 14+: let the recognizer hear French or English
                if (android.os.Build.VERSION.SDK_INT >= 34) {
                    putExtra(android.speech.RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                    putStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, both)
                    putExtra(android.speech.RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, android.speech.RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
                    putStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, both)
                }
            })
        dictating = true
        heard = ""
        view?.invalidate()
    }

    /** Set when the on-device recognizer failed: Google's online one until the keyboard is made again. */
    private var cloudDictation = false
    /** The languages the on-device recognizer has offline (lower case), null until looked at. */
    private var offline: Set<String>? = null
    private var checking = false
    /** A model being fetched for dictation, shown in the top row while listening. */
    var dictNote = ""; private set
    private var downloader: android.speech.SpeechRecognizer? = null

    /** Both French and English are offline: dictation hears either, no FR/EN button needed. */
    val bilingual get() = !cloudDictation && offline.let { it != null && "fr-fr" in it && "en-us" in it }

    private fun offlineIntent(lang: String? = null) = android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .apply { if (lang != null) putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, lang) }

    /** Which offline languages the phone has; fetches French and English in the background when one is missing. */
    @android.annotation.TargetApi(34)
    private fun checkOffline(then: () -> Unit) {
        if (checking) return
        checking = true
        val check = try { android.speech.SpeechRecognizer.createOnDeviceSpeechRecognizer(this) } catch (_: Exception) { null }
        if (check == null) { checking = false; offline = emptySet(); then(); return }
        check.checkRecognitionSupport(offlineIntent(), mainExecutor, object : android.speech.RecognitionSupportCallback {
            override fun onSupportResult(s: android.speech.RecognitionSupport) {
                check.destroy(); checking = false
                offline = s.installedOnDeviceLanguages.map { it.lowercase() }.toSet()
                val pending = s.pendingOnDeviceLanguages.map { it.lowercase() }
                val missing = listOf("fr-FR", "en-US").filter { l ->
                    l.lowercase() !in offline!! && l.lowercase() !in pending && s.supportedOnDeviceLanguages.any { it.equals(l, true) } }
                if (missing.isNotEmpty()) fetch(missing)
                then()
            }
            override fun onError(error: Int) {
                check.destroy(); checking = false
                offline = emptySet()
                then()
            }
        })
    }

    /** Downloads offline languages one after the other, quietly (no dialog over the keyboard); Google's online one serves meanwhile. */
    @android.annotation.TargetApi(34)
    private fun fetch(langs: List<String>) {
        val lang = langs.firstOrNull() ?: return
        val name = if (lang.startsWith("fr")) "French" else "English"
        val d = downloader ?: try { android.speech.SpeechRecognizer.createOnDeviceSpeechRecognizer(this) } catch (_: Exception) { return }
        downloader = d
        dictNote = "getting $name ready"
        view?.invalidate()
        fun next() { dictNote = ""; view?.invalidate(); if (langs.size > 1) fetch(langs.drop(1)) else { d.destroy(); downloader = null } }
        d.triggerModelDownload(offlineIntent(lang), mainExecutor, object : android.speech.ModelDownloadListener {
            override fun onProgress(completedPercent: Int) { dictNote = "getting $name ready $completedPercent%"; view?.invalidate() }
            override fun onSuccess() {
                offline = offline.orEmpty() + lang.lowercase()
                next()
            }
            override fun onScheduled() { next() }
            override fun onError(error: Int) { next() }
        })
    }

    private fun endDictation() {
        recognizer?.destroy()
        recognizer = null
        dictating = false
        heard = ""
        view?.invalidate()
    }

    /** The words said go in like a glided word: a space before when needed, a capital where a sentence starts. */
    private fun commitDictation(said: String) {
        draft?.let { d -> if (d.isNotEmpty() && !d.endsWith(" ")) d.append(' '); d.append(said); view?.invalidate(); return }
        val ic = currentInputConnection ?: return
        val type = currentInputEditorInfo?.inputType ?: 0
        val cap = type != 0 && ic.getCursorCapsMode(type) != 0
        val before = ic.getTextBeforeCursor(1, 0)?.toString().orEmpty()
        val space = pendingSpace || (before.isNotEmpty() && !before[0].isWhitespace() && before[0] !in "([{\"'«-/@’")
        val text = if (cap) said.replaceFirstChar { it.uppercase() } else said
        ic.commitText((if (space) " " else "") + text, 1)
        pendingSpace = true
        lastGlide = null
        lastFix = null
        lastSpace = 0
    }

    // ---- typing aid ----
    private var smart = false
    /** The last autocorrection: one backspace right after it brings your word back (and Keywee keeps that word). */
    private class Fix(val typed: String, val fixed: String, val after: String, val start: Int = -1)
    private var lastFix: Fix? = null
    /**
     * The autocorrections made in this field, newest first, with where each one starts. Tap a corrected word (or
     * just finish one) and the top row offers your word back; tapping it puts it back and Keywee learns it.
     */
    private val fixes = ArrayList<Fix>()
    /** The correction the top row offers to undo right now, and the stretch of text it covers around the cursor. */
    private class Undo(val fix: Fix, val before: Int, val after: Int, val withAfter: Boolean)
    private var undo: Undo? = null
    private val words by lazy { MyWords(this) }
    /** Words autocorrect never changes: the ones you taught Keywee, and every word of your shortcuts. */
    private fun guarded(): Set<String> = words.learnt + Shortcuts.words(this)

    /** The letters of the word being typed (after the last space or sign), as tapped. */
    private fun currentWord(before: String): String {
        var i = before.length
        while (i > 0 && before[i - 1].isLetter()) i--
        return before.substring(i)
    }

    /** How likely each letter is next, for the tap being resolved; null when it should go exactly as tapped. */
    fun letterOdds(): FloatArray? {
        if (!smart || draft != null || !decoder.ready) return null
        val before = currentInputConnection?.getTextBeforeCursor(64, 0)?.toString() ?: return null
        val word = if (pendingSpace) "" else currentWord(before)
        val prefix = GlideDecoder.plainOf(word)
        if (word.isNotEmpty() && prefix.isEmpty()) return null
        return safe(null) { decoder.nextLetters(prefix, decoder.frenchWeight(before), words.plains()) }
    }

    /**
     * On space (or a punctuation mark, or Enter: [after]): an unknown word whose taps fit a common word better becomes
     * that word, [after] typed behind it. Returns true if it did.
     */
    private fun autocorrect(after: String = " "): Boolean {
        // a bug in the guesswork must never take the keyboard down: the word then just stays as typed
        val fixed = safe(false) { fixWord(after) }
        if (!fixed) safe(Unit) { kept() }
        return fixed
    }

    /** Runs [f]; if it throws, logs it and returns [fallback] instead of crashing the keyboard (and the app you type in). */
    private inline fun <T> safe(fallback: T, f: () -> T): T =
        try { f() } catch (e: Exception) { Log.w("Keywee", "typing aid failed", e); fallback }

    /** The word just finished stays as you typed it: count it (an unknown word typed twice gets learnt). */
    private fun kept() {
        if (!smart || draft != null || !decoder.ready) return
        val before = currentInputConnection?.getTextBeforeCursor(64, 0)?.toString() ?: return
        val word = currentWord(before)
        if (word.length < 2) return
        val head = before.substring(0, before.length - word.length)
        if (head.endsWith("'") || head.endsWith("’") || head.lastOrNull()?.isLetterOrDigit() == true) return // aujourd'hui, a2b
        words.typed(word, unknown = !decoder.known(word, emptySet()) && word.lowercase() !in Shortcuts.words(this))
    }

    private fun fixWord(after: String): Boolean {
        val v = view ?: return false
        if (!smart || draft != null || !decoder.ready) return false
        val ic = currentInputConnection ?: return false
        val before = ic.getTextBeforeCursor(64, 0)?.toString() ?: return false
        val word = currentWord(before)
        if (word.length < 2) return false
        if (word.drop(1).any { it.isUpperCase() } && !word.all { it.isUpperCase() }) return false // iPhone, McDo: left alone
        val head = before.substring(0, before.length - word.length)
        if (head.endsWith("'") || head.endsWith("’")) {
            // aujourd'hui: only after a plain elision (d', l', j'...) is the part after the apostrophe a word of its own
            val token = Regex("[\\p{L}'’]+$").find(before)?.value.orEmpty()
            if (decoder.known(token, guarded())) return false
            val el = token.lowercase().substringBefore('\'').substringBefore('’')
            if (el !in setOf("d", "l", "j", "n", "s", "qu", "m", "t", "c", "jusqu", "lorsqu", "puisqu")) return false
        }
        val french = decoder.frenchWeight(head)
        val mine = guarded()
        val fix = if (word.lowercase() in mine) return false
            else if (decoder.known(word, mine)) decoder.accentFix(word, french) ?: return false
            else { val (centers, sx, sy) = v.aimCenters(); decoder.correct(word, tapsFor(word, v.wordTaps, centers), centers, sx, sy, french) ?: return false }
        // where the word starts, so a later tap on it can still find it
        val at = safe(-1) {
            ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
                ?.let { if (it.selectionStart == it.selectionEnd) it.startOffset + it.selectionStart - word.length else -1 } ?: -1
        }
        ic.beginBatchEdit()
        ic.deleteSurroundingText(word.length, 0)
        ic.commitText(fix + after, 1)
        ic.endBatchEdit()
        lastFix = Fix(word, fix, after, at)
        if (at >= 0) {
            fixes.removeAll { it.start >= at } // anything there before has just been typed over
            fixes.add(0, lastFix!!)
            while (fixes.size > 20) fixes.removeAt(fixes.size - 1)
        }
        return true
    }

    /**
     * One tap per letter of [word]. The taps kept can miss some (a letter picked from a hold popup, a held backspace):
     * those letters count as tapped right on their key, so the word still gets corrected.
     */
    private fun tapsFor(word: String, taps: List<PointF>, centers: Map<Char, PointF>): List<PointF> {
        val plain = GlideDecoder.plainOf(word)
        if (taps.size >= plain.length) return taps.takeLast(plain.length)
        val missing = plain.length - taps.size
        return plain.take(missing).map { centers[it] ?: PointF(0f, 0f) } + taps
    }

    // ---- suggestions: while a word is being typed, the top row offers words to finish it ----
    /** The back arrow was tapped: the copies stay in the top row until this word is done. */
    private var suggestOff = false

    /**
     * A correction the cursor is on: inside or at the end of the corrected word, or just after the space (or sign)
     * typed behind it. Its text must still be there, unchanged, at the same place.
     */
    private fun undoAtCursor(): Undo? {
        val ic = currentInputConnection ?: return null
        if (selStart < 0 || selStart != selEnd || draft != null || !smart) return null
        for (f in fixes) {
            if (f.start < 0) continue
            val end = f.start + f.fixed.length
            val withAfter = f.after.isNotEmpty() && selStart == end + f.after.length
            if (!withAfter && selStart !in f.start..end) continue
            val span = if (withAfter) f.fixed + f.after else f.fixed
            val before = selStart - f.start
            val after = span.length - before
            val text = ic.getTextBeforeCursor(before, 0)?.toString().orEmpty() + ic.getTextAfterCursor(after, 0)?.toString().orEmpty()
            if (text != span) continue
            return Undo(f, before, after, withAfter)
        }
        return null
    }

    private fun suggest() {
        keepChip = null
        undo = null
        val v = view ?: return
        val ic = currentInputConnection
        safe(null) { undoAtCursor() }?.let { u ->
            undo = u
            v.showCopies(false)
            v.showSuggestions(listOf(u.fix.typed), u.fix.typed)
            return
        }
        // the copies show in the top row only while the field is empty (or you asked with the back arrow):
        // typing, it stays calm. They are always in the Clipboard tab (hold Space).
        val empty = draft == null && ic != null && ic.getTextBeforeCursor(64, 0).isNullOrBlank() && ic.getTextAfterCursor(64, 0).isNullOrBlank()
        v.showCopies(empty || suggestOff)
        if (!smart || draft != null || dictating || pendingSpace || selStart != selEnd || ic == null) { v.showSuggestions(emptyList()); return }
        val before = ic.getTextBeforeCursor(64, 0)?.toString().orEmpty()
        val word = currentWord(before)
        if (word.isEmpty()) suggestOff = false
        keepChip = null
        if (word.isEmpty() || suggestOff) { v.showSuggestions(emptyList()); return }
        val list = safe(emptyList()) { suggestionsFor(word, before.dropLast(word.length)) }
        v.showSuggestions(list, keepChip)
    }

    /** The word as typed, offered when Keywee doesn't know it: tapping it keeps it and teaches it. */
    private var keepChip: String? = null

    /** Your shortcuts that start with [word] first, then (for an unknown word) the word as typed, then words that finish it. */
    private fun suggestionsFor(word: String, head: String): List<String> {
        val shortcuts = Shortcuts.starting(this, word).take(2)
        val finish = words.complete(word) + decoder.complete(word, decoder.frenchWeight(head))
        val elided = head.endsWith("'") || head.endsWith("’")
        // only once nothing Keywee knows finishes it: while you are still on the way to a word, the row stays useful
        if (decoder.ready && !elided && word.length >= 2 && finish.isEmpty() && !decoder.known(word, guarded())) keepChip = word
        val out = ArrayList<String>()
        for (w in shortcuts + listOfNotNull(keepChip) + finish) if (out.none { it.equals(w, true) }) out += w
        return out.take(3)
    }

    /** A copy held in the top row or the Clipboard tab: it was taken off the list. */
    fun removedCopy() = Toast.makeText(this, "Removed from your copies", Toast.LENGTH_SHORT).show()

    /** A learnt word held in the top row: Keywee forgets it. False if it isn't one of yours. */
    fun forgetSuggestion(w: String): Boolean {
        if (!words.isLearnt(w) || !words.forget(w)) return false
        Toast.makeText(this, "Keywee forgot \"$w\"", Toast.LENGTH_SHORT).show()
        suggest()
        return true
    }

    /** The back arrow in the top row: back to the copies (they stay until the next word). */
    fun hideSuggestions() { suggestOff = true; view?.showSuggestions(emptyList()); view?.showCopies(true) }

    /** A suggestion tapped: it replaces the word being typed, a space after it. */
    fun pickSuggestion(w: String) {
        val ic = currentInputConnection ?: return
        // your word back, in place of the correction you tapped; Keywee learns it and leaves it alone from now on
        undo?.let { u ->
            if (w != u.fix.typed) return@let
            undo = null
            fixes.remove(u.fix)
            ic.beginBatchEdit()
            ic.deleteSurroundingText(u.before, u.after)
            ic.commitText(u.fix.typed + if (u.withAfter) u.fix.after else "", 1)
            ic.endBatchEdit()
            words.learn(u.fix.typed)
            lastFix = null
            pendingSpace = false
            lastGlide = null
            lastSpace = 0
            return
        }
        when {
            w == keepChip -> words.learn(w)
            w in Shortcuts.list(this) -> Shortcuts.used(this, w)
            words.isLearnt(w) -> words.typed(w, unknown = false)
        }
        keepChip = null
        val word = currentWord(ic.getTextBeforeCursor(64, 0)?.toString().orEmpty())
        ic.beginBatchEdit()
        ic.deleteSurroundingText(word.length, 0)
        ic.commitText("$w ", 1)
        ic.endBatchEdit()
        lastFix = null
        pendingSpace = false
        lastGlide = null
        lastSpace = 0
    }

    fun type(s: String) {
        lastFix = null
        draft?.let { it.append(s); view?.invalidate(); return }
        val ic = currentInputConnection ?: return
        // a punctuation mark ends the word like a space: fix it first ("comemnt?" → "comment?")
        if (s.length == 1 && s[0] in ".,!?;:" && !pendingSpace && lastGlide == null && autocorrect(s)) {
            view?.wordTaps?.clear()
            lastSpace = 0
            return
        }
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
        val glided = lastGlide != null
        pendingSpace = false
        lastGlide = null
        lastFix = null
        val now = SystemClock.uptimeMillis()
        if (!glided && autocorrect()) { lastSpace = now; return }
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
        val fix = lastFix
        pendingSpace = false
        lastGlide = null
        lastFix = null
        lastSpace = 0
        // right after an autocorrection: your own word comes back, and Keywee leaves it alone from now on
        if (fix != null && ic.getTextBeforeCursor(fix.fixed.length + fix.after.length, 0)?.toString() == fix.fixed + fix.after) {
            ic.beginBatchEdit()
            ic.deleteSurroundingText(fix.fixed.length + fix.after.length, 0)
            ic.commitText(fix.typed, 1)
            ic.endBatchEdit()
            fixes.remove(fix)
            words.learn(fix.typed)
            return
        }
        view?.showAlts(emptyList())
        if (!ic.getSelectedText(0).isNullOrEmpty()) { ic.commitText("", 1); return }
        // Backspace right after a glide removes the whole word, like Gboard
        if (glided != null && ic.getTextBeforeCursor(glided.length, 0)?.toString() == glided) {
            ic.deleteSurroundingText(glided.length, 0)
            return
        }
        sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL) // a key event works in every field, emoji pairs included
    }

    // ---- slide left from backspace: select words back from the cursor, delete them on release ----
    private var selStart = -1
    private var selEnd = -1
    private var swipeAnchor = -1
    private var swipeBefore = ""

    fun deleteSwipeBegin() {
        val ic = currentInputConnection
        swipeAnchor = -1
        if (draft != null || ic == null) return
        if (selStart < 0 || selStart != selEnd) {
            val et = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
            if (et != null) { selStart = et.startOffset + et.selectionStart; selEnd = et.startOffset + et.selectionEnd }
        }
        if (selStart < 0 || selStart != selEnd) return
        swipeAnchor = selEnd
        swipeBefore = ic.getTextBeforeCursor(4000, 0)?.toString().orEmpty()
        pendingSpace = false; lastGlide = null; lastSpace = 0
    }

    /** Selects the last [n] words before the cursor; returns how many it could. */
    fun deleteSwipe(n: Int): Int {
        val ic = currentInputConnection ?: return 0
        if (swipeAnchor < 0) return 0
        var i = swipeBefore.length
        var got = 0
        while (got < n && i > 0) {
            while (i > 0 && swipeBefore[i - 1].isWhitespace()) i--
            while (i > 0 && !swipeBefore[i - 1].isWhitespace()) i--
            got++
        }
        val back = swipeBefore.length - i
        ic.setSelection(swipeAnchor - back, swipeAnchor)
        return got
    }

    fun deleteSwipeEnd() {
        val ic = currentInputConnection ?: return
        if (swipeAnchor < 0) return
        if (!ic.getSelectedText(0).isNullOrEmpty()) ic.commitText("", 1)
        else ic.setSelection(swipeAnchor, swipeAnchor)
        swipeAnchor = -1
    }


    fun moveCursor(dir: Int) = if (draft != null) Unit else sendDownUpKeyEvents(if (dir < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT)

    fun enter() {
        lastFix = null
        if (draft != null) { saveDraft(); return }
        // Enter ends the word too: fix it before the message goes or the line breaks
        if (!pendingSpace && lastGlide == null && autocorrect("")) lastFix = null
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
        val words = safe(emptyList()) { decoder.decode(trace, centers, keyW, decoder.frenchWeight(before)).map(case) }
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
