package fr.coldsnap.keywee

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.os.Build
import android.os.PersistableBundle
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File

/** One clipboard entry: text, or a picture (PNG or JPEG bytes, as the PC accepts both). */
class ClipItem private constructor(val text: String?, val image: ByteArray?) {
    val hash: String = Protocol.sha256(image ?: ("t:" + text).toByteArray())

    companion object {
        const val MAX_TEXT = 1024 * 1024
        const val MAX_IMAGE = 24 * 1024 * 1024
        fun text(t: String) = ClipItem(t, null)
        fun image(b: ByteArray) = ClipItem(null, b)
    }
}

/**
 * The phone's clipboard. Android only lets an app read it while one of its windows has focus (Android 10+), so
 * [read] is called from MainActivity and SendClipActivity; writing works from the background service.
 */
object ClipboardBridge {
    private fun cm(c: Context) = c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    fun read(c: Context): ClipItem? {
        val clip = try { cm(c).primaryClip } catch (_: Exception) { null } ?: return null
        if (clip.itemCount == 0) return null
        val item = clip.getItemAt(0)
        val desc = clip.description
        val uri = item.uri
        if (uri != null && (0 until desc.mimeTypeCount).any { desc.getMimeType(it).startsWith("image/") } ||
            uri != null && c.contentResolver.getType(uri)?.startsWith("image/") == true) {
            return readImage(c, uri!!)
        }
        val text = item.coerceToText(c)?.toString() ?: return null
        return if (text.isNotEmpty() && text.length < ClipItem.MAX_TEXT) ClipItem.text(text) else null
    }

    private fun readImage(c: Context, uri: android.net.Uri): ClipItem? = try {
        val type = c.contentResolver.getType(uri) ?: ""
        val bytes = c.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        if (bytes.size > ClipItem.MAX_IMAGE) null
        else if (type == "image/png" || type == "image/jpeg") ClipItem.image(bytes)
        else toPng(bytes)?.let { ClipItem.image(it) } // webp, heic...: the PC reads PNG and JPEG
    } catch (_: Exception) { null }

    fun toPng(bytes: ByteArray): ByteArray? {
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** Puts a PC's entry on the phone's clipboard. Pictures go through a file this app shares (FileProvider). */
    fun write(c: Context, item: ClipItem) {
        val clip = if (item.text != null) ClipData.newPlainText("Keywee", item.text)
        else {
            val dir = File(c.cacheDir, "clip").apply { mkdirs() }
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(4)?.forEach { it.delete() }
            val jpeg = item.image!!.size > 2 && item.image[0] == 0xFF.toByte() && item.image[1] == 0xD8.toByte()
            val file = File(dir, "pc-${System.currentTimeMillis()}.${if (jpeg) "jpg" else "png"}")
            file.writeBytes(item.image)
            val uri = FileProvider.getUriForFile(c, "${c.packageName}.files", file)
            ClipData.newUri(c.contentResolver, "Picture from PC", uri)
        }
        cm(c).setPrimaryClip(clip)
    }
}
