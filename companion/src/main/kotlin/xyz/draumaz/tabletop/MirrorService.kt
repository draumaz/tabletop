package xyz.draumaz.tabletop

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.ComponentName
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.io.FileDescriptor
import java.io.PrintWriter
import kotlin.math.roundToInt

/**
 * Shows an ongoing notification while tabletop has apps open on the computer.
 *
 * tabletop starts it with [ACTION_START] when it opens an app and sends
 * [ACTION_STOP] when the window closes. Each app is matched to the next
 * virtual display scrcpy makes, so the notification can show its id, and the
 * app is dropped when that display goes. So if tabletop never gets to send
 * the stop (the computer sleeps, the connection drops), the notification
 * still goes away with scrcpy.
 *
 * [ACTION_END] is the notification's End session button. It sets a flag that
 * [dump] reports, which tabletop reads over adb to end its scrcpy window,
 * and which then clears this service as usual.
 */
class MirrorService : Service() {

    /** An app open on a computer, and the display scrcpy shows it on, once made. */
    private class Session(val host: String?, var displayId: Int? = null)

    /** By package, in the order they were opened. */
    private val sessions = linkedMapOf<String, Session>()
    /** When the first app opened, for the notification's timer. */
    private val since = System.currentTimeMillis()
    /** Set by the End session button, read by tabletop over dumpsys. */
    private var endRequested = false
    private lateinit var displays: DisplayManager

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            if (displays.getDisplay(displayId)?.name != SCRCPY_DISPLAY) return
            val waiting = sessions.values.firstOrNull { it.displayId == null } ?: return
            waiting.displayId = displayId
            update()
        }

        override fun onDisplayChanged(displayId: Int) {}

        override fun onDisplayRemoved(displayId: Int) {
            sessions.values.removeAll { it.displayId == displayId }
            // Apps still waiting for a display only wait while scrcpy runs.
            if (displays.displays.none { it.name == SCRCPY_DISPLAY }) sessions.clear()
            update()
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
            ACTION_START -> if (app != null) sessions[app] = Session(intent.getStringExtra(EXTRA_HOST))
            ACTION_STOP -> if (app != null) sessions.remove(app) else sessions.clear()
            // Only flag it: the service must stay up for tabletop's dump to
            // see, and ends when scrcpy's displays go or the stop arrives.
            ACTION_END -> endRequested = true
        }
        if (sessions.isEmpty()) {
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

    /** What tabletop reads over adb to learn that End session was tapped. */
    override fun dump(fd: FileDescriptor, pw: PrintWriter, args: Array<String>) {
        pw.println("endRequested=$endRequested")
    }

    /** Shows the sessions as they are now, or finishes if there are none. */
    private fun update() {
        if (sessions.isEmpty()) {
            finish()
        } else {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
        }
    }

    private fun finish() {
        sessions.clear()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun notification(): Notification {
        val names = sessions.keys.map(::label)
        val one = names.singleOrNull()
        val icon = sessions.keys.singleOrNull()?.let(::appIcon)
        val builder = Notification.Builder(this, CHANNEL)
            // tabletop's own icon in the status bar, so the chip reads as tabletop's.
            .setSmallIcon(R.drawable.ic_tabletop)
            .setLargeIcon(icon?.let { Icon.createWithBitmap(render(it, dp(48))) })
            .setContentTitle(one ?: names.joinToString())
            .setContentText(where())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setWhen(since)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        // The service is the app's own, so it may call this DUMP-protected
        // service even though other apps may not. The action is delivered to
        // onStartCommand, which flags the end for tabletop to read. The flag,
        // not this button, ends the session: the notification clears itself
        // when scrcpy's display goes, so it can't be tapped twice meaningfully.
        val end = Intent(ACTION_END).setPackage(packageName)
            .setComponent(ComponentName(this, MirrorService::class.java))
        builder.addAction(
            Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_end),
                "End session",
                PendingIntent.getService(
                    this, 0, end,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            ).build()
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            // Ask for a Live Update. Android shows it as one if the user allows.
            builder
                .setShortCriticalText(one ?: "${names.size} apps")
                .setFlag(Notification.FLAG_PROMOTED_ONGOING, true)
                .addExtras(android.os.Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true) })
        }
        return builder.build()
    }

    /** Where the apps are open, e.g. "archbox · display 3". */
    private fun where(): String {
        val hosts = sessions.values.mapNotNull { it.host }.distinct()
        val ids = sessions.values.mapNotNull { it.displayId }
        return buildList {
            add(hosts.joinToString().ifEmpty { "Your computer" })
            when (ids.size) {
                0 -> {}
                1 -> add("display ${ids[0]}")
                else -> add("displays ${ids.joinToString()}")
            }
        }.joinToString(" · ")
    }

    private fun appIcon(pkg: String): Drawable? = try {
        packageManager.getApplicationIcon(pkg)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** Draws [drawable] on a [size]px square. */
    private fun render(drawable: Drawable, size: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(Canvas(bitmap))
        return bitmap
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private fun label(pkg: String): String = try {
        packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        pkg
    }

    companion object {
        const val ACTION_START = "xyz.draumaz.tabletop.START"
        const val ACTION_STOP = "xyz.draumaz.tabletop.STOP"
        const val ACTION_END = "xyz.draumaz.tabletop.END"
        const val EXTRA_APP = "app"
        /** The computer's hostname. */
        const val EXTRA_HOST = "host"

        /** The name scrcpy gives the virtual displays it makes. */
        private const val SCRCPY_DISPLAY = "scrcpy"
        private const val CHANNEL = "open"
        private const val NOTIFICATION_ID = 1
        private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
    }
}
