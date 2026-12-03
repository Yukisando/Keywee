package fr.coldsnap.keywee

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Updates from the latest GitHub release of Yukisando/Keywee (same as Casa): the release carries keywee.apk next to
 * Keywee.exe, tag vX.Y.Z, versionCode = X*10000 + Y*100 + Z. Installs through PackageInstaller: Android asks the
 * first time, after that Keywee is its own installer and updates without a prompt.
 */
object Updater {
    private const val REPO = "Yukisando/Keywee"
    private const val ASSET = "keywee.apk"

    @Volatile var state: String = "idle"; private set   // idle, checking, uptodate, available, downloading, installing, permission, failed
    @Volatile var detail: String = ""; private set
    @Volatile var latest: String? = null; private set
    private var onChange: () -> Unit = {}

    fun listen(c: () -> Unit) { onChange = c }

    private fun set(s: String, d: String = "") { state = s; detail = d; onChange() }

    fun installedCode(c: Context): Long = c.packageManager.getPackageInfo(c.packageName, 0).let {
        if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong()
    }

    fun installedName(c: Context): String = c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "?"

    private fun code(tag: String): Long? {
        val m = Regex("^v?(\\d+)\\.(\\d+)\\.(\\d+)").find(tag) ?: return null
        val (a, b, c) = m.destructured
        return a.toLong() * 10000 + b.toLong() * 100 + c.toLong()
    }

    private fun get(url: String, accept: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 8000; readTimeout = 20000
        setRequestProperty("Accept", accept)
        setRequestProperty("User-Agent", "Keywee-Android")
    }

    /** Checks; with [install] also downloads and installs a newer release. */
    fun run(c: Context, install: Boolean) {
        if (state in setOf("checking", "downloading", "installing")) return
        val ctx = c.applicationContext
        if (install && !ctx.packageManager.canRequestPackageInstalls()) {
            set("permission", "Allow Keywee to install updates, then tap Update again.")
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        thread(isDaemon = true) {
            try {
                set("checking")
                val conn = get("https://api.github.com/repos/$REPO/releases/latest", "application/vnd.github+json")
                if (conn.responseCode != 200) error("GitHub answered ${conn.responseCode}")
                val rel = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val tag = rel.getString("tag_name")
                latest = tag.trimStart('v')
                val code = code(tag) ?: error("Odd release tag $tag")
                if (code <= installedCode(ctx)) { set("uptodate"); return@thread }
                val assets = rel.getJSONArray("assets")
                val asset = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.getString("name") == ASSET }
                    ?: error("No phone app in release $tag")
                if (!install) { set("available", latest!!); return@thread }
                install(ctx, download(ctx, asset.getString("browser_download_url"), asset.optLong("size")))
            } catch (e: Exception) {
                Log.w("Keywee", "update", e)
                set("failed", e.message ?: "Update failed")
            }
        }
    }

    private fun download(c: Context, url: String, size: Long): File {
        set("downloading", "0")
        var conn = get(url, "application/octet-stream")
        conn.instanceFollowRedirects = true
        if (conn.responseCode != 200) error("Download failed (${conn.responseCode})")
        val total = if (size > 0) size else conn.contentLengthLong
        val file = File(c.cacheDir, "update.apk")
        conn.inputStream.use { input ->
            file.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                var last = -1
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    val pct = if (total > 0) (done * 100 / total).toInt() else 0
                    if (pct != last) { last = pct; set("downloading", pct.toString()) }
                }
            }
        }
        return file
    }

    private fun install(c: Context, apk: File) {
        set("installing")
        val installer = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(c.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite(ASSET, 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; session.fsync(out) }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            // Explicit component: the receiver has no intent filter (Casa learned this the hard way).
            val pi = PendingIntent.getBroadcast(c, id, Intent(c, InstallStatusReceiver::class.java), flags)
            session.commit(pi.intentSender)
        }
    }

    internal fun onInstallStatus(c: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> set("uptodate")
            else -> set("failed", intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Install cancelled")
        }
    }
}

class InstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Updater.onInstallStatus(context, intent)
}
