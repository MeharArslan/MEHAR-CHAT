package com.mehar.chat.data

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import androidx.work.*
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.mehar.chat.core.Chat
import com.mehar.chat.core.FlushResult
import com.mehar.chat.core.Message
import com.mehar.chat.core.preview
import java.util.concurrent.TimeUnit

/** Runs only when there is work and internet. No permanent background service. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val r = ChatRuntime.getOrNull()?.takeIf { it.ready } ?: return Result.success()
        return if (r.round() is FlushResult.RetryIn) Result.retry() else Result.success()
    }
    override suspend fun getForegroundInfo() = ForegroundInfo(1, ChatRuntime.get().notifications.syncing()) // Android 11 and older only

    companion object {
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        fun start(c: Context) {
            val w = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(online).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build()
            WorkManager.getInstance(c).enqueueUniqueWork("mehar-sync", ExistingWorkPolicy.APPEND_OR_REPLACE, w)
        }
        /** Safety net for phones whose battery settings drop a push. */
        fun keepAlive(c: Context, push: Boolean) = WorkManager.getInstance(c).enqueueUniquePeriodicWork("mehar-periodic", ExistingPeriodicWorkPolicy.UPDATE, PeriodicWorkRequestBuilder<SyncWorker>(if (push) 360 else 15, TimeUnit.MINUTES).setConstraints(online).build())
    }
}

/** FCM only. No Analytics, Authentication, Firestore or google-services plugin. */
object Push {
    fun start(c: Context, p: PushConfig) {
        if (FirebaseApp.getApps(c).isEmpty()) FirebaseApp.initializeApp(c, FirebaseOptions.Builder().setProjectId(p.projectId).setApplicationId(p.appId).setApiKey(p.apiKey).setGcmSenderId(p.senderId).build())
        FirebaseMessaging.getInstance().token.addOnSuccessListener { ChatRuntime.getOrNull()?.newPushToken(it) }
    }
}
class PushService : FirebaseMessagingService() {
    override fun onNewToken(token: String) { ChatRuntime.getOrNull()?.newPushToken(token) }
    /** The push holds no content. It only wakes the app, which fetches, decrypts and shows the notification itself. */
    override fun onMessageReceived(message: RemoteMessage) { SyncWorker.start(this) }
}

class Notifications(private val c: Context) {
    private val prefs = c.getSharedPreferences("mehar_chat_notify", Context.MODE_PRIVATE)
    /** Off by default: sender and text stay hidden on the lock screen. */
    var showOnLockScreen: Boolean get() = prefs.getBoolean("lock", false); set(v) = prefs.edit().putBoolean("lock", v).apply()
    var showPreview: Boolean get() = prefs.getBoolean("preview", true); set(v) = prefs.edit().putBoolean("preview", v).apply()

    init {
        c.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
            NotificationChannel(MESSAGES, "Messages", NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true); lockscreenVisibility = Notification.VISIBILITY_PRIVATE },
            NotificationChannel(SYNC, "Checking for messages", NotificationManager.IMPORTANCE_MIN)))
    }
    fun message(chat: Chat, m: Message) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = c.packageManager.getLaunchIntentForPackage(c.packageName)?.putExtra(EXTRA_CHAT, chat.id)?.setAction("chat:${chat.id}") ?: return
        val tap = PendingIntent.getActivity(c, chat.id.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val nm = NotificationManagerCompat.from(c)
        // One notification per chat; earlier unread lines are kept.
        val old = nm.activeNotifications.firstOrNull { it.tag == chat.id }?.notification?.let { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(it) }
        val style = (old ?: NotificationCompat.MessagingStyle(Person.Builder().setName("You").build()))
            .addMessage(if (showPreview) preview(m) else "New message", m.at, Person.Builder().setName(chat.name).setKey(chat.peerId).build())
        val hidden = base(MESSAGES).setContentTitle("MEHAR CHAT").setContentText("New message").build()
        nm.notify(chat.id, 2, base(MESSAGES).setStyle(style).setContentIntent(tap).setAutoCancel(true).setWhen(m.at).setShowWhen(true).setNumber(chat.unread)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE).setPriority(NotificationCompat.PRIORITY_HIGH).setPublicVersion(hidden)
            .setVisibility(if (showOnLockScreen) NotificationCompat.VISIBILITY_PUBLIC else NotificationCompat.VISIBILITY_PRIVATE).build())
    }
    fun codeRequest() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = c.packageManager.getLaunchIntentForPackage(c.packageName)?.putExtra(EXTRA_PAGE, "people")?.setAction("people") ?: return
        NotificationManagerCompat.from(c).notify(3, base(MESSAGES).setContentTitle("Someone asked for a code").setContentText("Open Invite people to answer").setAutoCancel(true).setContentIntent(PendingIntent.getActivity(c, 3, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
    }
    fun syncing(): Notification = base(SYNC).setContentTitle("Checking for messages").build()
    fun clear(chatId: String) = NotificationManagerCompat.from(c).cancel(chatId, 2)
    fun clearAll() = NotificationManagerCompat.from(c).cancelAll()
    private fun base(channel: String) = NotificationCompat.Builder(c, channel).setSmallIcon(R.drawable.ic_mehar_notify).setColor(0xFF0B7A5B.toInt())
    companion object { const val EXTRA_CHAT = "mehar.chatId"; const val EXTRA_PAGE = "mehar.page"; private const val MESSAGES = "messages"; private const val SYNC = "sync" }
}
