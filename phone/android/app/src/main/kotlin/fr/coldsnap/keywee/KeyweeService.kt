package fr.coldsnap.keywee

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Keeps the links to the PCs up while the app is in the background, so copies made on a PC land on the phone at
 * once. Its notification carries "Send clipboard" (Android does not let a background app read the clipboard).
 */
class KeyweeService : Service() {
    companion object {
        // Minimum importance: Android insists on a notification while the link runs in the background, but at this
        // level it has no status-bar icon and sits folded at the bottom of the shade. (An app cannot lower a channel
        // once made, hence the new id; the old "link" channel is deleted.)
        const val CHANNEL = "link-quiet"
        private const val ID = 1

        /** Only when the Keywee keyboard is not in use: the keyboard keeps the links up itself, without a notification. */
        fun start(c: Context) {
            Hub.init(c)
            if (!Hub.hasPcs) return
            if (Hub.keyboardActive(c)) { stop(c); return }
            try { ContextCompat.startForegroundService(c, Intent(c, KeyweeService::class.java)) } catch (_: Exception) {}
        }

        fun stop(c: Context) = c.stopService(Intent(c, KeyweeService::class.java))
    }

    private val listener: () -> Unit = { update() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Hub.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel("link")
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Connection to your PCs", NotificationManager.IMPORTANCE_MIN).apply {
            setShowBadge(false)
            description = "Shown while Keywee keeps your PCs' clipboard in sync."
        })
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        ServiceCompat.startForeground(this, ID, build(), type)
        Hub.addListener(listener)
        Hub.acquire("service")
        Screenshots.acquire(this, "service")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Hub.pokeAll()
        return START_STICKY
    }

    override fun onDestroy() {
        Hub.removeListener(listener)
        Screenshots.release("service")
        Hub.release("service")
        super.onDestroy()
    }

    private var lastText: String? = null

    private fun update() {
        if (!Hub.isRunning) return // locked: nothing to say
        val text = Hub.summary()
        if (text == lastText) return
        lastText = text
        getSystemService(NotificationManager::class.java).notify(ID, build())
    }

    private fun build(): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val send = PendingIntent.getActivity(this, 1, Intent(this, SendClipActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION), flags)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xFFB86F4E.toInt()) // kiwi brown instead of the system blue
            .setLargeIcon(android.graphics.BitmapFactory.decodeResource(resources, R.drawable.notification_logo))
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentTitle("Keywee")
            .setContentText(Hub.summary())
            .setContentIntent(open)
            .setOngoing(false) // Android 14+ lets it be swiped away; the link keeps running
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, "Send clipboard", send)
            .build()
    }
}

/** Starts the link when the phone starts (Settings: "Connect when the phone starts"). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Hub.init(context)
        if (Hub.store.startOnBoot || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) KeyweeService.start(context)
    }
}
