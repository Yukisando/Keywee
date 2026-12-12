package fr.coldsnap.keywee

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel
import org.json.JSONObject

/**
 * The Flutter UI's door to the Kotlin side (Hub). While this window has focus Android lets us read the clipboard,
 * so anything copied on the phone is sent to the PCs as soon as Keywee is open (and while it stays open).
 */
class MainActivity : FlutterActivity() {
    private var events: EventChannel.EventSink? = null
    private val listener: () -> Unit = { push() }
    private var focused = false
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { if (focused) Hub.shareClipboardNow(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        Hub.init(this)
        super.onCreate(savedInstanceState)
        // one request for everything: Android drops a second one asked while the first is showing
        val ask = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            ask += Manifest.permission.POST_NOTIFICATIONS
        if (intent?.getBooleanExtra("mic", false) == true && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            ask += Manifest.permission.RECORD_AUDIO
        // screenshots to the clipboard: asked once, the first time Keywee opens with it (Settings can ask again)
        val prefs = getSharedPreferences("keywee", Context.MODE_PRIVATE)
        if (Hub.store.screenshots && !Screenshots.allowed(this) && !prefs.getBoolean("askedShots", false)) {
            ask += Screenshots.permission
            prefs.edit().putBoolean("askedShots", true).apply()
        }
        if (ask.isNotEmpty()) requestPermissions(ask.toTypedArray(), 2)
        openSettings = intent?.getBooleanExtra("settings", false) == true
        KeyweeService.start(this)
        Updater.listen { runOnUiThread { push() } }
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).addPrimaryClipChangedListener(clipListener)
    }

    // the keyboard's cogwheel opens Keywee straight on its Settings
    private var openSettings = false
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("settings", false)) { openSettings = true; push() }
        askMic(intent)
    }

    /** The keyboard's mic asks here for the microphone (a keyboard can't show the question itself). */
    private fun askMic(i: Intent?) {
        if (i?.getBooleanExtra("mic", false) == true && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
    }

    /** The photos permission for screenshots: the question, or Keywee's page in Android settings once it was refused for good. */
    private fun askScreenshots() {
        if (getSharedPreferences("keywee", Context.MODE_PRIVATE).getBoolean("askedShots", false) && !shouldShowRequestPermissionRationale(Screenshots.permission))
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null)))
        else requestPermissions(arrayOf(Screenshots.permission), 3)
        getSharedPreferences("keywee", Context.MODE_PRIVATE).edit().putBoolean("askedShots", true).apply()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        Screenshots.refresh()
        push()
        val mic = permissions.indexOf(Manifest.permission.RECORD_AUDIO)
        if (requestCode == 2 && mic >= 0 && grantResults.getOrNull(mic) == PackageManager.PERMISSION_GRANTED) {
            android.widget.Toast.makeText(this, "Microphone allowed: tap the mic on the keyboard to dictate", android.widget.Toast.LENGTH_LONG).show()
            moveTaskToBack(true) // back to the app you were typing in
        }
    }

    override fun onDestroy() {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).removePrimaryClipChangedListener(clipListener)
        Hub.removeListener(listener)
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        Hub.acquire("app")
    }

    override fun onStop() {
        Hub.release("app")
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        Screenshots.refresh() // the photos permission may have been changed in Android settings
        KeyweeService.start(this)
        Hub.pokeAll()
        push() // the keyboard may have been turned on in Android settings meanwhile
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        focused = hasFocus
        if (hasFocus) push() // back from the keyboard picker
        if (hasFocus) window.decorView.postDelayed({ if (focused) Hub.shareClipboardNow(this) }, 300)
    }

    private fun state(): String = JSONObject(Hub.stateJson())
        .put("update", JSONObject().put("state", Updater.state).put("detail", Updater.detail)
            .put("latest", Updater.latest ?: JSONObject.NULL).put("version", Updater.installedName(this)))
        .put("keyboard", keyboardState())
        .put("shortcuts", org.json.JSONArray(Shortcuts.list(this)))
        .put("openSettings", openSettings.also { openSettings = false })
        .toString()

    /** off = not turned on in Android settings, on = turned on but another keyboard is in use, active = in use. */
    private fun keyboardState(): String {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        val mine = imm.enabledInputMethodList.firstOrNull { it.packageName == packageName } ?: return "off"
        val current = android.provider.Settings.Secure.getString(contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)
        return if (current == mine.id) "active" else "on"
    }

    private fun push() = runOnUiThread { events?.success(state()) }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val messenger = flutterEngine.dartExecutor.binaryMessenger
        EventChannel(messenger, "keywee/state").setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, sink: EventChannel.EventSink?) {
                events = sink
                Hub.addListener(listener)
                push()
            }
            override fun onCancel(arguments: Any?) { Hub.removeListener(listener); events = null }
        })
        MethodChannel(messenger, "keywee").setMethodCallHandler { call, result ->
            fun <T> arg(name: String): T = call.argument<T>(name)!!
            when (call.method) {
                "move" -> { Hub.move(arg("dx"), arg("dy")); result.success(null) }
                "button" -> { Hub.button(arg("id"), arg("down")); result.success(null) }
                "wheel" -> { Hub.wheel(arg("delta"), arg("horizontal")); result.success(null) }
                "key" -> { Hub.key(arg("vk"), arg("up")); result.success(null) }
                "text" -> { Hub.text(arg("text")); result.success(null) }
                "sendClipboard" -> result.success(Hub.shareClipboardNow(this, force = true))
                "select" -> { Hub.select(arg("id")); result.success(null) }
                "remove" -> { Hub.remove(arg("id")); result.success(null) }
                "pairQr" -> {
                    val req = PairRequest.parse(arg("payload"))
                    if (req == null) result.success("That is not a Keywee code. On the PC: Settings > Phones > Pair a phone.")
                    else Hub.pair(req) { err -> KeyweeService.start(this); result.success(err) }
                }
                "pairManual" -> {
                    // "192.168.1.20" or "192.168.1.20:24802"
                    val typed: String = arg<String>("host").trim()
                    val colon = typed.lastIndexOf(':')
                    val typedPort = if (colon > 0 && typed.count { it == ':' } == 1) typed.substring(colon + 1).toIntOrNull() else null
                    val host = if (typedPort != null) typed.substring(0, colon) else typed
                    val req = PairRequest(arg<String>("name").ifBlank { host }, listOf(host).filter { it.isNotBlank() },
                        typedPort ?: call.argument<Int>("port") ?: (Protocol.DEFAULT_PC_PORT + Protocol.PHONE_PORT_OFFSET), arg("passphrase"))
                    Hub.pair(req) { err -> KeyweeService.start(this); result.success(err) }
                }
                "settings" -> {
                    call.argument<Double>("speed")?.let { Hub.store.pointerSpeed = it }
                    call.argument<Boolean>("natural")?.let { Hub.store.naturalScroll = it }
                    call.argument<Boolean>("boot")?.let { Hub.store.startOnBoot = it }
                    call.argument<Double>("keyVibration")?.let { Hub.store.keyVibration = it }
                    call.argument<Double>("holdDelay")?.let { Hub.store.holdDelay = it }
                    call.argument<Double>("kbLift")?.let { Hub.store.kbLift = it }
                    call.argument<Boolean>("screenshots")?.let {
                        Hub.store.screenshots = it
                        Screenshots.refresh()
                        if (it && !Screenshots.allowed(this)) askScreenshots()
                    }
                    Hub.changed()
                    result.success(null)
                }
                "forgetTyping" -> {
                    getSharedPreferences("keywee", Context.MODE_PRIVATE).edit().remove("aim").remove("myWords").remove("lexicon").apply()
                    result.success(null)
                }
                "buzz" -> {
                    val vib = getSystemService(android.os.Vibrator::class.java)
                    try { keyBuzz(vib, arg<Double>("level").toFloat())?.let { vib.vibrate(it) } } catch (_: Exception) {}
                    result.success(null)
                }
                "open" -> {
                    try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(arg<String>("url")))) } catch (_: Exception) {}
                    result.success(null)
                }
                "hideNotification" -> {
                    // A blocked channel hides the notification; the background link keeps running.
                    startActivity(android.content.Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                        .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, KeyweeService.CHANNEL))
                    result.success(null)
                }
                "shortcutAdd" -> { Shortcuts.add(this, arg("text")); push(); result.success(null) }
                "shortcutRemove" -> { Shortcuts.remove(this, arg("text")); push(); result.success(null) }
                "keyboard" -> {
                    if (arg("pick")) (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showInputMethodPicker()
                    else startActivity(android.content.Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS))
                    result.success(null)
                }
                "allowScreenshots" -> { askScreenshots(); result.success(null) }
                "update" -> { Updater.run(this, install = arg("install")); result.success(null) }
                else -> result.notImplemented()
            }
        }
    }
}
