package com.mehar.monitor

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.mehar.monitor.data.Live
import com.mehar.monitor.data.MonitorDb
import com.mehar.monitor.data.Net
import com.mehar.monitor.data.Role
import com.mehar.monitor.data.Store
import com.mehar.monitor.monitor.MonitorService
import com.mehar.monitor.monitor.Notices
import com.mehar.monitor.parent.AlertWorker
import com.mehar.monitor.parent.ParentRepo
import com.mehar.monitor.rtc.Rtc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** Everything the app shares. Built once, by hand: small enough not to need a DI library. */
open class App : Application(), androidx.work.Configuration.Provider {
    // WorkManager must initialize on-demand in the :mon process (the default initializer only runs in the main process).
    override val workManagerConfiguration: androidx.work.Configuration
        get() = androidx.work.Configuration.Builder().setMinimumLoggingLevel(android.util.Log.ERROR).build()

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var store: Store; private set
    lateinit var db: MonitorDb; private set
    lateinit var net: Net; private set
    lateinit var live: Live; private set
    lateinit var notices: Notices; private set
    lateinit var repo: ParentRepo; private set
    val rtc by lazy { Rtc(this) }

    /** The "FinalizerWatchdogDaemon" kills the app with a TimeoutException when a finalize() runs long — which happens
     *  under GC pressure or when Android freezes the process on low battery. It is a known false-positive crash; stopping
     *  the watchdog is the standard mitigation and does not affect normal operation. */
    private fun disableFinalizerWatchdog() {
        try {
            val cls = Class.forName("java.lang.Daemons\$FinalizerWatchdogDaemon")
            val inst = cls.getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
            val stop = cls.superclass.getDeclaredMethod("stop").apply { isAccessible = true }
            stop.invoke(inst)
        } catch (_: Throwable) {}
    }

    @Volatile private var mainTick = 0L
    /** Background watchdog for the finance (main) process. Runs off the main thread, so it still works when the main
     *  thread is frozen. If the UI hangs (ANR) or memory is about to fill, it relaunches the app instead of letting it
     *  freeze or crash. This is what makes auto-restart work for a hang, which the crash handler alone cannot catch. */
    private fun startMainWatchdog() {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            try { Thread.sleep(20_000) } catch (_: InterruptedException) { return@Thread }
            while (true) {
                try {
                    val before = mainTick
                    main.post { mainTick++ }
                    Thread.sleep(7000)
                    val hung = mainTick == before
                    val rt = Runtime.getRuntime()
                    val used = rt.totalMemory() - rt.freeMemory()
                    val critical = used > rt.maxMemory() / 100 * 88
                    if (hung || critical) {
                        try { filesDir.resolve("last_crash.txt").writeText("${java.util.Date()}\nproc=main role=n/a v1\n\nAUTO-RECOVER: ${if (hung) "UI hung (ANR)" else "memory ${used / 1048576}MB critical"} — app was restarted") } catch (_: Throwable) {}
                        restartApp()
                        android.os.Process.killProcess(android.os.Process.myPid())
                        kotlin.system.exitProcess(10)
                    }
                } catch (_: InterruptedException) { return@Thread } catch (_: Throwable) {}
                try { Thread.sleep(3000) } catch (_: InterruptedException) { return@Thread }
            }
        }.apply { isDaemon = true; name = "mf-watchdog" }.start()
    }

    /** Relaunches the finance app shortly after the process exits, so an OOM becomes a silent restart, not a crash. */
    private fun restartApp() {
        try {
            val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            val flags = PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
            val pi = PendingIntent.getActivity(this, 0, intent, flags)
            (getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager)
                .set(android.app.AlarmManager.RTC, System.currentTimeMillis() + 600, pi)
        } catch (_: Throwable) {}
    }

    fun inMonitorProcess(): Boolean = try {
        val pid = android.os.Process.myPid()
        val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        (am.runningAppProcesses?.firstOrNull { it.pid == pid }?.processName ?: packageName).endsWith(":mon")
    } catch (_: Exception) { true }

    override fun onCreate() {
        super.onCreate()
        disableFinalizerWatchdog() // stops the "GcWatcher.finalize() timed out" watchdog crash under GC/battery pressure
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = java.io.StringWriter(); e.printStackTrace(java.io.PrintWriter(sw))
                val role = try { if (::store.isInitialized) store.role.value.toString() else "n/a" } catch (_: Throwable) { "n/a" }
                val proc = try { if (inMonitorProcess()) "mon" else "main" } catch (_: Throwable) { "?" }
                filesDir.resolve("last_crash.txt").writeText("${java.util.Date()}\nproc=$proc role=$role v1\n\n$sw")
            } catch (_: Throwable) {}
            // A sudden memory spike (big image/render) can OOM before the guard reacts. Instead of showing the
            // "app stopped" dialog, restart the main app silently so it keeps working.
            val oom = try { generateSequence(e as Throwable?) { it.cause }.any { it is OutOfMemoryError } } catch (_: Throwable) { false }
            if (oom && try { !inMonitorProcess() } catch (_: Throwable) { false }) {
                restartApp()
                try { android.os.Process.killProcess(android.os.Process.myPid()) } catch (_: Throwable) {}
                kotlin.system.exitProcess(10)
            }
            prev?.uncaughtException(t, e)
        }
        // Single-process build: monitoring and chat share the one main process, exactly like the standalone Mehar Monitor
        // app (where the camera works). The old :mon secondary process native-crashed the instant the camera/mic opened.
        startMainWatchdog()
        trace(this, "mon-start pid=${android.os.Process.myPid()}")
        store = Store(this); db = MonitorDb.open(this); notices = Notices(this)
        net = Net(store) { scope.launch { signedOut() } }
        live = Live(this, net, store, scope); repo = ParentRepo(this)
        org.osmdroid.config.Configuration.getInstance().apply { userAgentValue = packageName; osmdroidBasePath = filesDir.resolve("osm"); osmdroidTileCache = cacheDir.resolve("tiles") }
        scope.launch { store.role.collect { if (it == Role.PARENT) AlertWorker.start(this@App) else AlertWorker.stop(this@App); if (it == Role.DEVICE) com.mehar.monitor.monitor.KeepAliveWorker.start(this@App) else com.mehar.monitor.monitor.KeepAliveWorker.stop(this@App) } }
        // The parent's connection lives only while the app is on screen.
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { if (store.role.value == Role.PARENT) repo.open() }
            override fun onStop(owner: LifecycleOwner) { repo.close() }
        })
    }

    /** Called after logout, unlink, or when the server no longer accepts this phone. */
    suspend fun signedOut() {
        val was = store.role.value; if (was == Role.NONE) return
        store.signOut(); repo.close(); MonitorService.stop(this); notices.clearAll()
        db.dao().clearDevices(); db.dao().clearPlaces()
    }
}
val Context.app: App get() = applicationContext as App

/**
 * Lifecycle breadcrumbs for diagnosing the camera "did not answer" / screen-reset with NO crash.
 * Appends one timestamped line to filesDir/trace.txt (keeps the last 40). Shown in the Mehar Chat
 * "Last error" card alongside last_crash.txt. A sequence like svc-destroy -> mon-start -> act-create
 * during a session means the :mon process was killed/restarted (low-memory SIGKILL, no crash trace).
 */
fun trace(c: android.content.Context, tag: String) {
    try {
        val f = c.filesDir.resolve("trace.txt")
        val old = if (f.exists()) f.readText().lines().takeLast(39).joinToString("\n") else ""
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        f.writeText((if (old.isBlank()) "" else old + "\n") + "$t $tag")
    } catch (_: Throwable) {}
}
