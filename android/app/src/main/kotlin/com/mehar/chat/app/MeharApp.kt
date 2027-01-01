package com.mehar.chat.app

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mehar.chat.core.Invite
import com.mehar.chat.core.normalizePhone
import com.mehar.chat.data.*
import com.mehar.chat.olm.OlmE2ee
import com.mehar.chat.ui.MeharChatApp
import com.mehar.chat.ui.MeharTheme
import com.mehar.chat.ui.ThemeChoice

class MeharApp : Application() {
    override fun onCreate() {
        super.onCreate()
        installResilience()
        val push = if (BuildConfig.FCM_PROJECT.isEmpty()) null else PushConfig(BuildConfig.FCM_PROJECT, BuildConfig.FCM_APP, BuildConfig.FCM_KEY, BuildConfig.FCM_SENDER)
        ChatRuntime.start(this, ChatConfig(BuildConfig.SERVER_URL, OlmE2ee(), push, BuildConfig.VERSION_NAME))
    }

    /** Generic crash/ANR/OOM resilience (no monitoring dependency). Disables the finalizer-timeout watchdog,
     *  records uncaught crashes to a file, and silently restarts the app on a UI hang or memory spike. */
    private fun installResilience() {
        try {
            val cls = Class.forName("java.lang.Daemons\$FinalizerWatchdogDaemon")
            val inst = cls.getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
            cls.superclass.getDeclaredMethod("stop").apply { isAccessible = true }.invoke(inst)
        } catch (_: Throwable) {}
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = java.io.StringWriter(); e.printStackTrace(java.io.PrintWriter(sw))
                filesDir.resolve("last_crash.txt").writeText("${java.util.Date()}\n\n$sw")
            } catch (_: Throwable) {}
            val oom = try { generateSequence(e as Throwable?) { it.cause }.any { it is OutOfMemoryError } } catch (_: Throwable) { false }
            if (oom) { restartApp(); try { android.os.Process.killProcess(android.os.Process.myPid()) } catch (_: Throwable) {}; kotlin.system.exitProcess(10) }
            prev?.uncaughtException(t, e)
        }
        startMainWatchdog()
    }

    @Volatile private var mainTick = 0L
    private fun startMainWatchdog() {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            try { Thread.sleep(20_000) } catch (_: InterruptedException) { return@Thread }
            while (true) {
                try {
                    val before = mainTick; main.post { mainTick++ }; Thread.sleep(7000)
                    val rt = Runtime.getRuntime(); val used = rt.totalMemory() - rt.freeMemory()
                    if (mainTick == before || used > rt.maxMemory() / 100 * 88) {
                        try { filesDir.resolve("last_crash.txt").writeText("${java.util.Date()}\nAUTO-RECOVER: app was restarted") } catch (_: Throwable) {}
                        restartApp(); android.os.Process.killProcess(android.os.Process.myPid()); kotlin.system.exitProcess(10)
                    }
                } catch (_: InterruptedException) { return@Thread } catch (_: Throwable) {}
                try { Thread.sleep(3000) } catch (_: InterruptedException) { return@Thread }
            }
        }.apply { isDaemon = true; name = "mehar-watchdog" }.start()
    }

    private fun restartApp() {
        try {
            val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            val pi = android.app.PendingIntent.getActivity(this, 0, intent, android.app.PendingIntent.FLAG_ONE_SHOT or android.app.PendingIntent.FLAG_IMMUTABLE)
            (getSystemService(ALARM_SERVICE) as android.app.AlarmManager).set(android.app.AlarmManager.RTC, System.currentTimeMillis() + 600, pi)
        } catch (_: Throwable) {}
    }
}

class MainActivity : ComponentActivity() {
    private var openChat by mutableStateOf<String?>(null)
    private var page by mutableStateOf<String?>(null)
    private var invite by mutableStateOf<Invite?>(null)
    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val unlock = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { if (it.resultCode == RESULT_OK) locked = false }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val rt = ChatRuntime.get(); val prefs = getSharedPreferences("mehar_ui", MODE_PRIVATE)
        if (fresh) { fresh = false; locked = rt.appLock.on }
        if (savedInstanceState == null) { take(intent); if (Build.VERSION.SDK_INT >= 33 && rt.ready) { rt.appLock.expectReturn = true; askNotify.launch(Manifest.permission.POST_NOTIFICATIONS) } }
        var theme by mutableStateOf(ThemeChoice.entries[prefs.getInt("theme", 0)])
        setContent {
            MeharTheme(theme) {
                val kept = rememberSaveableStateHolder() // the open chat is still open after unlocking
                if (locked) LockScreen(::askUnlock)
                else kept.SaveableStateProvider("app") { MeharChatApp(rt, openChat, { openChat = null }, page, invite, { invite = null }, theme) { theme = it; prefs.edit().putInt("theme", it.ordinal).apply() } }
            }
        }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); take(intent) }
    private fun take(i: Intent) {
        openChat = i.getStringExtra(Notifications.EXTRA_CHAT) ?: openChat; page = i.getStringExtra(Notifications.EXTRA_PAGE)
        val u = i.data ?: return
        if (u.scheme != "meharchat" || u.host != "activate" || i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val phone = normalizePhone("+" + u.getQueryParameter("p").orEmpty()); val code = u.getQueryParameter("c").orEmpty()
        if (phone != null && Regex("[0-9]{6}").matches(code)) invite = Invite(phone, code)
    }

    override fun onStart() {
        super.onStart()
        val lock = ChatRuntime.get().appLock
        if (left > 0 && lock.on && !lock.expectReturn && SystemClock.elapsedRealtime() - left >= lock.after * 60_000L) locked = true
        left = 0
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!lock.on)
    }
    override fun onResume() { super.onResume(); ChatRuntime.get().appLock.expectReturn = false }
    override fun onStop() { super.onStop(); if (!isChangingConfigurations) left = SystemClock.elapsedRealtime() }

    @Suppress("DEPRECATION") // still the only call that offers fingerprint, face, PIN and pattern on every supported version
    private fun askUnlock() {
        val i = getSystemService(KeyguardManager::class.java).createConfirmDeviceCredentialIntent("MEHAR CHAT", "Unlock to see your messages")
        if (i == null) locked = false /* the phone's own lock was removed */ else unlock.launch(i)
    }
    private companion object { var fresh = true; var left = 0L; var locked by mutableStateOf(false) }
}

@Composable
private fun LockScreen(ask: () -> Unit) {
    LaunchedEffect(Unit) { ask() }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
            Text("MEHAR CHAT is locked", style = MaterialTheme.typography.titleLarge); Spacer(Modifier.height(16.dp)); Button(ask) { Text("Unlock") }
        }
    }
}
