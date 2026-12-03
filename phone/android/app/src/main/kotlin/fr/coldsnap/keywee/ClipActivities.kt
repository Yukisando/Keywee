package fr.coldsnap.keywee

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.TileService
import android.widget.Toast

/**
 * Invisible screen behind "Send clipboard" (notification button and quick-settings tile). Android only hands the
 * clipboard to an app whose window has focus, so this opens for a split second, reads it, sends it and closes.
 */
class SendClipActivity : Activity() {
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Hub.init(this)
        KeyweeService.start(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || done) return
        done = true
        // Just started: the links may need a moment to come up.
        val wait = if (Hub.connectedCount() == 0) 1500L else 0L
        Handler(Looper.getMainLooper()).postDelayed({
            Toast.makeText(this, Hub.shareClipboardNow(this, force = true), Toast.LENGTH_SHORT).show()
            finish()
            overridePendingTransition(0, 0)
        }, wait)
    }
}

/** "Share > Keywee" from any app: text or a picture goes to the PCs' clipboards. */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Hub.init(this)
        KeyweeService.start(this)
        val item = when {
            intent?.action != Intent.ACTION_SEND -> null
            intent.type?.startsWith("image/") == true -> {
                @Suppress("DEPRECATION")
                val uri: Uri? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else intent.getParcelableExtra(Intent.EXTRA_STREAM)
                uri?.let { u ->
                    try {
                        val bytes = contentResolver.openInputStream(u)?.use { it.readBytes() }
                        val type = contentResolver.getType(u) ?: intent.type
                        when {
                            bytes == null || bytes.size > ClipItem.MAX_IMAGE -> null
                            type == "image/png" || type == "image/jpeg" -> ClipItem.image(bytes)
                            else -> ClipboardBridge.toPng(bytes)?.let { ClipItem.image(it) }
                        }
                    } catch (_: Exception) { null }
                }
            }
            else -> intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotEmpty() }?.let { ClipItem.text(it) }
        }
        if (item == null) { Toast.makeText(this, "Nothing Keywee can send", Toast.LENGTH_SHORT).show(); finish(); return }
        val wait = if (Hub.connectedCount() == 0) 1500L else 0L
        Handler(Looper.getMainLooper()).postDelayed({
            val msg = if (Hub.connectedCount() == 0) "No PC connected" else { Hub.share(item); Hub.lastClipNote ?: "Sent" }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            finish()
        }, wait)
    }
}

/** Quick-settings tile: one tap sends the phone's clipboard to the PCs. */
class ClipTileService : TileService() {
    override fun onClick() {
        super.onClick()
        val i = Intent(this, SendClipActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34)
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION") startActivityAndCollapse(i)
    }
}
