package xyz.draumaz.tabletop

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * Shows an ongoing notification while tabletop has apps open on the computer.
 *
 * tabletop starts it with [ACTION_START] when it opens an app and sends
 * [ACTION_STOP] when the window closes. If tabletop never gets to say so (the
 * computer sleeps, the connection drops), the virtual displays scrcpy made go
 * away with it, and the notification goes too.
 */
class MirrorService : Service() {

    private val apps = linkedSetOf<String>()
    /** When the first app opened, for the notification's timer. */
    private val since = System.currentTimeMillis()
    private lateinit var displays: DisplayManager

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {
            if (displays.displays.none { it.name == SCRCPY_DISPLAY }) finish()
        }
    }

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(CHANNEL, "Open on computer", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Shown while tabletop has apps from this phone open on a computer"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        displays = getSystemService(DisplayManager::class.java)
        displays.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = intent?.getStringExtra(EXTRA_APP)
        when (intent?.action) {
            ACTION_START -> app?.let(apps::add)
            ACTION_STOP -> if (app != null) apps.remove(app) else apps.clear()
        }
        if (apps.isEmpty()) {
            finish()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification())
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        displays.unregisterDisplayListener(displayListener)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun finish() {
        apps.clear()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun notification(): Notification {
        val names = apps.map(::label)
        val one = names.singleOrNull()
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tabletop)
            .setContentTitle(if (one != null) "$one is open on your computer" else "${names.size} apps are open on your computer")
            .setContentText(if (one != null) "In a tablet-sized window, through tabletop" else names.joinToString())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setWhen(since)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            // Ask for a Live Update. Android shows it as one if the user allows.
            builder
                .setShortCriticalText(one ?: "${names.size} apps")
                .setFlag(Notification.FLAG_PROMOTED_ONGOING, true)
                .addExtras(android.os.Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true) })
        }
        return builder.build()
    }

    private fun label(pkg: String): String = try {
        packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        pkg
    }

    companion object {
        const val ACTION_START = "xyz.draumaz.tabletop.START"
        const val ACTION_STOP = "xyz.draumaz.tabletop.STOP"
        const val EXTRA_APP = "app"

        /** The name scrcpy gives the virtual displays it makes. */
        private const val SCRCPY_DISPLAY = "scrcpy"
        private const val CHANNEL = "open"
        private const val NOTIFICATION_ID = 1
        private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
    }
}
