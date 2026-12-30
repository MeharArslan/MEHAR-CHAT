package com.mehar.monitor.monitor

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.mehar.monitor.MonitorActivity
import com.mehar.chat.app.R
import com.mehar.monitor.data.Notice

/**
 * On the monitored phone, the only notice is Android's mandatory foreground-service notification (link).
 * The live sign is Android's own green dot. There is no custom live/session notification.
 * alert() is used by the PARENT app for its own device alerts, not on the monitored phone.
 */
class Notices(private val c: Context) {
    private val nm = c.getSystemService(NotificationManager::class.java)

    init {
        nm.createNotificationChannels(listOf(
            NotificationChannel(LINK, "Monitoring", NotificationManager.IMPORTANCE_LOW).apply { description = "Shows while monitoring and backup are running on this phone."; setShowBadge(false) },
            NotificationChannel(SESSIONS, "Sessions", NotificationManager.IMPORTANCE_DEFAULT), NotificationChannel(PRESENCE, "Online and offline", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(BATTERY, "Battery", NotificationManager.IMPORTANCE_DEFAULT), NotificationChannel(SECURITY, "Linking and security", NotificationManager.IMPORTANCE_HIGH),
        ))
    }

    private fun open(tab: String? = null): PendingIntent = PendingIntent.getActivity(c, tab.hashCode(), Intent(c, MonitorActivity::class.java).putExtra("tab", tab).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun base(channel: String) = NotificationCompat.Builder(c, channel).setSmallIcon(R.drawable.ic_notice).setColor(0xFF0B7F62.toInt())

    /** The single foreground-service notification on the monitored phone. It covers both monitoring and backup and
     *  states plainly that monitoring is on, with a visible icon, so the person using the phone stays aware of it. */
    // Always-visible, non-dismissible notice so the person using this phone can plainly see monitoring is active (transparency).
    // Android also shows its own camera/mic indicator (green dot) whenever the camera or microphone is actually used.
    fun link(ready: Boolean, connected: Boolean): Notification = base(LINK).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open())
        .setContentTitle("Monitoring is on").setContentText("A parent can view this phone's camera, microphone and location. Android shows an indicator when the camera or mic is used.")
        .setStyle(NotificationCompat.BigTextStyle().bigText("A parent can view this phone's camera, microphone and location. Android shows an indicator when the camera or mic is used."))
        .setShowWhen(false)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE).build()

    /** Parent side only. */
    fun alert(n: Notice) = show(1000 + (n.id % 100_000).toInt(), base(when (n.type) {
        "online", "offline" -> PRESENCE; "low_battery" -> BATTERY; "paired", "unlinked", "security", "location_sharing" -> SECURITY; else -> SESSIONS
    }).setAutoCancel(true).setContentIntent(open("alerts")).setContentTitle(n.title).setContentText(n.body).build())

    val enabled get() = NotificationManagerCompat.from(c).areNotificationsEnabled()
    fun clearAll() = nm.cancelAll()
    /** Cancels posted alert notifications (so the launcher badge clears) without touching the foreground notice. */
    fun clearAlerts() { try { nm.activeNotifications.forEach { sb -> if (sb.notification.channelId in setOf(SESSIONS, PRESENCE, BATTERY, SECURITY)) nm.cancel(sb.id) } } catch (_: Exception) {} }
    private fun show(id: Int, n: Notification) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        nm.notify(id, n)
    }

    companion object { const val LINK = "link"; const val SESSIONS = "sessions"; const val PRESENCE = "presence"; const val BATTERY = "battery"; const val SECURITY = "security"; const val ID_LINK = 1 }
}
