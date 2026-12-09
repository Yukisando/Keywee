package fr.coldsnap.keywee

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore

/**
 * Screenshots taken on the phone go on the clipboard by themselves: to every connected PC and into the keyboard's top
 * row, where they can be tapped or dragged into an app. Android tells no other app when a screenshot is taken, so this
 * watches the photo library for a new picture in a Screenshots folder (needs the photos permission, "Allow all").
 */
object Screenshots {
    private var thread: HandlerThread? = null
    private var observer: ContentObserver? = null
    private val owners = HashSet<String>()
    private val seen = ArrayDeque<Long>()
    private lateinit var app: Context

    val permission: String
        get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE

    fun allowed(c: Context) = c.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** Watch while anyone needs it (the keyboard, the background service); setting off or no permission: nothing. */
    @Synchronized fun acquire(c: Context, owner: String) {
        app = c.applicationContext
        owners += owner
        refresh()
    }

    @Synchronized fun release(owner: String) {
        owners -= owner
        refresh()
    }

    /** Starts or stops watching after the setting or the permission changed. */
    @Synchronized fun refresh() {
        if (!::app.isInitialized) return
        val want = owners.isNotEmpty() && Hub.store.screenshots && allowed(app)
        if (want && observer == null) {
            val t = HandlerThread("keywee-shots").apply { start() }
            val o = object : ContentObserver(Handler(t.looper)) {
                override fun onChange(selfChange: Boolean, uri: Uri?) { check() }
            }
            app.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, o)
            thread = t; observer = o
            // what is there now is old news
            newest()?.let { remember(it.first) }
        } else if (!want && observer != null) {
            app.contentResolver.unregisterContentObserver(observer!!)
            thread?.quitSafely()
            thread = null; observer = null
        }
    }

    private fun remember(id: Long): Boolean {
        if (id in seen) return false
        seen.addFirst(id)
        while (seen.size > 16) seen.removeLast()
        return true
    }

    /** The newest picture in a Screenshots folder, added in the last half minute: its id and whether it is complete. */
    private fun newest(): Pair<Long, Boolean>? {
        val cols = mutableListOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_ADDED)
        if (Build.VERSION.SDK_INT >= 29) { cols += MediaStore.Images.Media.RELATIVE_PATH; cols += MediaStore.Images.Media.IS_PENDING }
        else cols += MediaStore.Images.Media.DATA
        val since = System.currentTimeMillis() / 1000 - 30
        return try {
            app.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cols.toTypedArray(),
                "${MediaStore.Images.Media.DATE_ADDED} >= ?", arrayOf(since.toString()),
                "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use { c ->
                while (c.moveToNext()) {
                    val path = c.getString(2).orEmpty()
                    if (!path.contains("screenshot", ignoreCase = true)) continue
                    val pending = Build.VERSION.SDK_INT >= 29 && c.getInt(3) != 0
                    return c.getLong(0) to !pending
                }
                null
            }
        } catch (_: Exception) { null }
    }

    private fun check(tries: Int = 0) {
        val (id, done) = newest() ?: return
        if (id in seen) return
        val h = thread?.let { Handler(it.looper) } ?: return
        // the screenshot app is still writing it: look again in a moment
        if (!done) { if (tries < 20) h.postDelayed({ check(tries + 1) }, 250); return }
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        val bytes = try { app.contentResolver.openInputStream(uri)?.use { it.readBytes() } } catch (_: Exception) { null }
        if (bytes == null || bytes.isEmpty()) { if (tries < 20) h.postDelayed({ check(tries + 1) }, 250); return }
        if (!remember(id) || bytes.size > ClipItem.MAX_IMAGE) return
        val png = bytes.size > 3 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte()
        val jpeg = bytes.size > 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
        val item = if (png || jpeg) ClipItem.image(bytes) else ClipboardBridge.toPng(bytes)?.let { ClipItem.image(it) } ?: return
        Hub.screenshot(item)
    }
}
