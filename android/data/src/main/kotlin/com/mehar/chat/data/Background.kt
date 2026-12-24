package com.mehar.chat.data

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import android.graphics.*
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
    override fun onMessageReceived(message: RemoteMessage) {
        // Fetch right here, in the seconds Android grants: the sender gets the second tick at once. Android may hold a job back.
        val r = ChatRuntime.getOrNull()?.takeIf { it.ready }?.let { rt -> kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(8_000) { rt.round() } } }
        if (r !is FlushResult.Done) SyncWorker.start(this)
    }
    /** Too many waited while the phone was off. */
    override fun onDeletedMessages() { SyncWorker.start(this) }
}

class Notifications(private val c: Context) {
    private val prefs = c.getSharedPreferences("mehar_chat_notify", Context.MODE_PRIVATE)
    /** Off by default: sender and text stay hidden on the lock screen. */
    var showOnLockScreen: Boolean get() = prefs.getBoolean("lock", false); set(v) = prefs.edit().putBoolean("lock", v).apply()
    var showPreview: Boolean get() = prefs.getBoolean("preview", true); set(v) = prefs.edit().putBoolean("preview", v).apply()

    init {
        c.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
            NotificationChannel(MESSAGES, "Messages", NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true); lockscreenVisibility = Notification.VISIBILITY_PRIVATE },
            NotificationChannel(SYNC, "Checking for messages", NotificationManager.IMPORTANCE_MIN),
            NotificationChannel(STAY, "Background connection", NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) }))
    }
    /**
     * One notification per chat, always written anew from the unread messages [lines] (oldest first), so that text hidden later does not stay behind.
     * [again] = only the look changes: no sound.
     */
    fun chat(chat: Chat, lines: List<Message>, face: Bitmap, again: Boolean = false, locked: Boolean = c.getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
        if (lines.isEmpty() || Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = c.packageManager.getLaunchIntentForPackage(c.packageName)?.putExtra(EXTRA_CHAT, chat.id)?.setAction("chat:${chat.id}") ?: return
        val tap = PendingIntent.getActivity(c, chat.id.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val who = Person.Builder().setName(chat.name).setKey(chat.peerId).setIcon(IconCompat.createWithBitmap(face)).build()
        // Makes it a conversation for Android 11 and later: then the photo also shows while the notification is folded. Android also lists
        // the newest names at the app's icon on a long press, so with the app lock on this is left out.
        if (AppLock(c).on) try { ShortcutManagerCompat.removeAllDynamicShortcuts(c) } catch (_: RuntimeException) {}
        else try {
            ShortcutManagerCompat.pushDynamicShortcut(c, ShortcutInfoCompat.Builder(c, chat.id).setLongLived(true).setShortLabel(chat.name.ifBlank { "Chat" }).setPerson(who).setIcon(IconCompat.createWithBitmap(face)).setIntent(open)
                .setCategories(setOf("android.shortcut.conversation")).build())
        } catch (_: RuntimeException) {}
        val style = NotificationCompat.MessagingStyle(Person.Builder().setName("You").build()); val count = maxOf(chat.unread, lines.size)
        if (showPreview && (showOnLockScreen || !locked)) lines.forEach { style.addMessage(preview(it), it.at, who) }
        else style.addMessage(if (count > 1) "$count new messages" else "New message", lines.last().at, who)
        val hidden = base(MESSAGES).setContentTitle("MEHAR CHAT").setContentText("New message").build()
        NotificationManagerCompat.from(c).notify(chat.id, 2, base(MESSAGES).setStyle(style).setShortcutId(chat.id).setLargeIcon(face).setContentIntent(tap).setAutoCancel(true).setWhen(lines.last().at).setShowWhen(true).setNumber(count)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE).setPriority(NotificationCompat.PRIORITY_HIGH).setPublicVersion(hidden).setOnlyAlertOnce(again).setSilent(again)
            .setVisibility(if (showOnLockScreen) NotificationCompat.VISIBILITY_PUBLIC else NotificationCompat.VISIBILITY_PRIVATE).build())
    }
    /** Chats that have a notification now. */
    fun shown(): List<String> = NotificationManagerCompat.from(c).activeNotifications.filter { it.id == 2 }.mapNotNull { it.tag }
    fun codeRequest() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = c.packageManager.getLaunchIntentForPackage(c.packageName)?.putExtra(EXTRA_PAGE, "people")?.setAction("people") ?: return
        NotificationManagerCompat.from(c).notify(3, base(MESSAGES).setContentTitle("Someone asked for a code").setContentText("Open Invite people to answer").setAutoCancel(true).setContentIntent(PendingIntent.getActivity(c, 3, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
    }
    /** Android asks for a visible notice while an app stays connected. It is silent and can be hidden in the phone's settings. */
    fun connected(): Notification = base(STAY).setContentTitle("Ready for new messages").setOngoing(true).setSilent(true).setPriority(NotificationCompat.PRIORITY_MIN).build()
    fun syncing(): Notification = base(SYNC).setContentTitle("Checking for messages").build()
    fun clear(chatId: String) = NotificationManagerCompat.from(c).cancel(chatId, 2)
    fun clearAll() { NotificationManagerCompat.from(c).cancelAll(); try { ShortcutManagerCompat.removeAllDynamicShortcuts(c) } catch (_: RuntimeException) {} }
    private fun base(channel: String) = NotificationCompat.Builder(c, channel).setSmallIcon(R.drawable.ic_mehar_notify).setColor(0xFF0B7A5B.toInt())
    companion object { const val EXTRA_CHAT = "mehar.chatId"; internal const val STAY = "stay"; const val EXTRA_PAGE = "mehar.page"; private const val MESSAGES = "messages"; private const val SYNC = "sync" }
}

/** Colours behind a first letter, the same everywhere. */
val PERSON_COLOURS = listOf(0xFF0B7A5B, 0xFF1565C0, 0xFF8E24AA, 0xFFC2410C, 0xFF00838F, 0xFFAD1457)
/** A round picture for the notification: the photo, or the first letter as in the app. */
internal fun roundFace(photo: java.io.File?, name: String, id: String, px: Int = 192): Bitmap {
    val out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888); val canvas = Canvas(out); val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG); val r = px / 2f
    val b = photo?.let { BitmapFactory.decodeFile(it.path) }
    if (b != null) {
        val k = px.toFloat() / minOf(b.width, b.height)
        paint.shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(Matrix().apply { setScale(k, k); postTranslate((px - b.width * k) / 2, (px - b.height * k) / 2) }) }
        canvas.drawCircle(r, r, r, paint)
    } else {
        paint.color = PERSON_COLOURS[Math.floorMod(id.hashCode(), PERSON_COLOURS.size)].toInt(); canvas.drawCircle(r, r, r, paint)
        paint.color = android.graphics.Color.WHITE; paint.textSize = px * .46f; paint.textAlign = Paint.Align.CENTER; paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        canvas.drawText(name.trim().take(1).uppercase(), r, r - (paint.ascent() + paint.descent()) / 2, paint)
    }
    return out
}

/** Keeps the connection open while the app is closed, so that messages arrive at once and the sender gets two ticks. */
class StayConnected : android.app.Service() {
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val rt = ChatRuntime.getOrNull()
        try { androidx.core.app.ServiceCompat.startForeground(this, 2, (rt ?: return END.also { stopSelf() }).notifications.connected(), if (Build.VERSION.SDK_INT >= 34) android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING else 0) }
        catch (_: RuntimeException) { stopSelf(); return END } // not allowed right now; the next start of the app tries again
        // Only after startForeground: stopping earlier makes Android end the whole app.
        if (!rt.ready || !rt.stayConnected) { stopSelf(); return END }
        rt.background.value = true
        return START_STICKY
    }
    override fun onDestroy() { ChatRuntime.getOrNull()?.background?.value = false; super.onDestroy() }
    companion object {
        private const val END = START_NOT_STICKY
        /**
         * While the app is in front a plain start is allowed. It carries no deadline; with startForegroundService Android ends the app when a busy
         * phone needs more than some seconds, or when the service is stopped at once.
         */
        fun start(c: Context) {
            val i = Intent(c, StayConnected::class.java)
            try { c.startService(i) } catch (_: IllegalStateException) { try { ContextCompat.startForegroundService(c, i) } catch (_: RuntimeException) {} }
        }
        fun stop(c: Context) { c.stopService(Intent(c, StayConnected::class.java)) }
    }
}

/** After the phone restarts or the app is updated. */
class StartAgain : android.content.BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { if (i.action == Intent.ACTION_BOOT_COMPLETED || i.action == Intent.ACTION_MY_PACKAGE_REPLACED) { ChatRuntime.getOrNull()?.takeIf { it.ready && it.stayConnected }?.let { StayConnected.start(c) }; SyncWorker.start(c) } }
}
