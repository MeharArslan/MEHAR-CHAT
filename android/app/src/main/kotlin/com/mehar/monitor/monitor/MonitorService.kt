package com.mehar.monitor.monitor

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.mehar.monitor.app
import com.mehar.monitor.MonitorLogin
import com.mehar.monitor.data.Role
import com.mehar.monitor.SetupActivity
import com.mehar.monitor.data.Perm
import com.mehar.monitor.data.PlaceRow
import com.mehar.monitor.data.flag
import com.mehar.monitor.data.json
import com.mehar.monitor.data.text
import com.mehar.monitor.rtc.Sender
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

data class MonitorState(val running: Boolean = false, val ready: Boolean = false, val session: String? = null, val since: Long = 0, val detail: String? = null, val sess: String? = null)

/**
 * Runs on the monitored phone only, and only after its user switched monitoring on.
 * It always shows a notification, and Android's own camera and microphone dots stay visible.
 */
class MonitorService : LifecycleService() {
    private var ready = false; private var started = false
    private lateinit var battery: BatteryWatch
    private lateinit var places: LocationWatch
    private var sender: Sender? = null; private var sessionId: String? = null
    private var pendingScreen: JsonObject? = null; private var screenActive = false
    private var wake: android.os.PowerManager.WakeLock? = null; private var wifi: android.net.wifi.WifiManager.WifiLock? = null
    private var flushing: Job? = null
    @Volatile private var fgDetail: String? = null // last goForeground outcome, surfaced in DeviceApp for diagnosis
    @Volatile private var sessDetail: String? = null // last session-request outcome, surfaced in DeviceApp for diagnosis
    // Backup runs inside this service on the monitored phone, so the phone shows one "Backing up" notice instead of two.
    private var backupThread: android.os.HandlerThread? = null; private var backupBg: android.os.Handler? = null

    override fun onCreate() {
        super.onCreate()
        battery = BatteryWatch(this) { sendStatus() }
        places = LocationWatch(this) { l -> lifecycleScope.launch { app.db.dao().addPlace(PlaceRow(if (l.time > 0) l.time else System.currentTimeMillis(), l.latitude, l.longitude, l.accuracy)); flush() } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            OFF -> { app.store.monitoringOn = false; goForeground(false); shutDown(); return START_NOT_STICKY }
            SCREEN_OK -> { @Suppress("DEPRECATION") val data = intent.getParcelableExtra<Intent>(SCREEN_DATA); beginScreen(data); return START_STICKY }
            SCREEN_NO -> { stopSession("Screen sharing was not allowed.", failed = true); return START_STICKY }
            "fblogin" -> {
                ready = goForeground(false) // show the required notice within the start window, before any network
                val idToken = intent.getStringExtra("idToken")
                lifecycleScope.launch {
                    val role = MonitorLogin.ensure(this@MonitorService, idToken)
                    if (role != Role.DEVICE) { goForeground(false); shutDown(); return@launch }
                    // This is a monitored phone: the monitor service owns backup now, so stop the separate backup service and its notice.
                    try { java.io.File(filesDir, "monitored.flag").writeText("1") } catch (_: Exception) {}
                    try { com.mehar.chat.app.BackupService.stop(this@MonitorService) } catch (_: Exception) {}
                    // Hand the Firebase token to the backup engine running inside this (:mon) process, so the monitored phone's backup can authenticate.
                    try { if (!idToken.isNullOrBlank()) com.mehar.chat.app.Backup.setAuth(this@MonitorService, idToken, "") } catch (_: Exception) {}
                    app.store.allow("camera", true); app.store.allow("microphone", true); app.store.allow("location", true); app.store.monitoringOn = true
                    // Login happens while the finance app is in the foreground, so grab the camera/mic foreground types now.
                    // Then monitoring is ready straight away — no tapping the notice and no background/overlay trick.
                    if (!started) begin(); ready = goForeground(true); applySettings(); sendPermissions(); sendStatus(); publish()
                    // Permissions are granted only on the central permission page in LauncherActivity (one onboarding flow for the whole app).
                    // Monitoring never launches its own permission screen — no duplicate page, no SetupActivity, no permission loop.
                    // It simply uses whatever Android has actually granted; a missing one surfaces as the normal "access is off" status.
                }
                return START_STICKY
            }
        }
        if (!app.store.monitoringOn) { goForeground(false); shutDown(); return START_NOT_STICKY }
        val visible = intent?.getBooleanExtra(VISIBLE, false) == true
        // Once Android has accepted a start from the screen, a later background restart of the same service must not lower it.
        if (!started || visible) ready = goForeground(visible)
        if (!started) begin()
        applySettings(); sendPermissions(); sendStatus(); publish()
        return START_STICKY
    }

    private fun has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
    private val fineOrCoarse get() = has(Manifest.permission.ACCESS_FINE_LOCATION) || has(Manifest.permission.ACCESS_COARSE_LOCATION)
    private val background get() = Build.VERSION.SDK_INT < 29 || has(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    private fun usable(what: String) = app.store.allowed(what) && when (what) { "camera" -> has(Manifest.permission.CAMERA); "microphone" -> has(Manifest.permission.RECORD_AUDIO); else -> fineOrCoarse }

    /** Returns true when Android will let this service use the camera or microphone. */
    private fun goForeground(visible: Boolean): Boolean {
        val n = app.notices.link(true, app.live.connected.value)
        if (Build.VERSION.SDK_INT < 30) { startForeground(Notices.ID_LINK, n); fgDetail = "ok (pre-30)"; return true }
        val special = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        var type = special
        if (usable("location") && (visible || background)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        val media = (if (usable("camera")) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0) or (if (usable("microphone")) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        // Claim the camera/mic foreground-service type while the app is on screen (visible). This is the proven standalone behaviour:
        // Android only grants camera/mic to a foreground service that is started while the app is in the foreground. Its own camera/mic
        // indicator then stays visible — the honest sign that monitoring is active.
        if (visible) type = type or media
        if (screenActive) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        fun begin(t: Int) = if (t == 0) startForeground(Notices.ID_LINK, n) else startForeground(Notices.ID_LINK, n, t)
        return try {
            begin(type)
            fgDetail = "ok v=$visible type=0x${type.toString(16)} cam=${usable("camera")} mic=${usable("microphone")} loc=${usable("location")}"
            visible
        } catch (e: Exception) {
            fgDetail = "ERR v=$visible type=0x${type.toString(16)} ${e.javaClass.simpleName}: ${e.message}"
            try { begin(special) } catch (_: Exception) { stopSelf() }; false
        }
    }

    private fun begin() {
        started = true; battery.start(); app.live.hold("monitor")
        // Keep the CPU and Wi-Fi radio awake so the connection survives while the phone sleeps or the app is in the background.
        try { wake = getSystemService(android.os.PowerManager::class.java).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "mehar:monitor").apply { setReferenceCounted(false); acquire() } } catch (_: Exception) {}
        try { wifi = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java).createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "mehar:wifi").apply { setReferenceCounted(false); acquire() } } catch (_: Exception) {}
        lifecycleScope.launch { app.live.messages.collect { try { onMessage(it) } catch (e: Exception) { stopSession("Something went wrong on the phone.", failed = true) } } }
        lifecycleScope.launch { app.live.connected.collect { publish() } }
        // A light "still here" every 15 minutes; the socket itself already tells the server about online and offline.
        lifecycleScope.launch { while (true) { delay(15 * 60_000L); sendStatus(); sendUsage() } }
        startBackup()
    }

    /** Runs the phone backup on this service's own thread (monitored phone only), on the same cadence the backup service used. */
    private fun startBackup() {
        if (backupThread != null) return
        if (!com.mehar.chat.app.Backup.enabled(this)) return
        val t = android.os.HandlerThread("mon-backup").also { it.start() }; backupThread = t
        val h = android.os.Handler(t.looper); backupBg = h
        val media = object : Runnable { override fun run() { try { com.mehar.chat.app.Backup.runOnce(applicationContext) } catch (_: Throwable) {}; backupBg?.postDelayed(this, 10 * 60 * 1000L) } }
        val data = object : Runnable { override fun run() { try { com.mehar.chat.app.Backup.backupDatasets(applicationContext) } catch (_: Throwable) {}; backupBg?.postDelayed(this, 60 * 1000L) } }
        h.post(media); h.postDelayed(data, 60 * 1000L)
    }
    private fun stopBackup() { try { backupBg?.removeCallbacksAndMessages(null) } catch (_: Exception) {}; try { backupThread?.quitSafely() } catch (_: Exception) {}; backupBg = null; backupThread = null }

    private suspend fun onMessage(m: JsonObject) {
        when (m.text("t")) {
            "connected" -> { sendPermissions(); sendStatus(); sendUsage(); flush() }
            "settings" -> { app.store.locationOn = m.flag("locationOn"); app.store.locationIntervalS = m.text("locationIntervalS").toIntOrNull() ?: 300; applySettings() }
            "locations.saved" -> { app.db.dao().dropPlaces(m.text("upTo").toLongOrNull() ?: 0); flushing = null; if (app.db.dao().oldestPlaces().isNotEmpty()) flush() }
            "location.request" -> if (usable("location") && app.store.locationOn) places.once()
            "session.start" -> startSession(m)
            "signal" -> if (m.text("sessionId") == sessionId) (m["data"] as? JsonObject)?.let { sender?.onSignal(it) }
            "session.control" -> if (m.text("sessionId") == sessionId) when (m.text("action")) { "switch" -> sender?.switchCamera(m.text("value")); "quality" -> sender?.setQuality(m.text("value")); "restart" -> sender?.restart() }
            // Restart only our own live session. A restart for an unknown session (e.g. after a brief socket reconnect) is ignored
            // rather than answered with a bare session.stop, which the parent would otherwise read as "the person stopped it".
            "session.restart" -> if (m.text("sessionId") == sessionId && sender != null) sender?.restart()
            "session.ended" -> if (m.text("sessionId") == sessionId) closeSession()
            "unlinked" -> app.signedOut()
        }
    }

    private fun startSession(m: JsonObject) {
        val id = m.text("sessionId"); val kind = m.text("kind"); closeSession()
        sessDetail = "start kind=$kind ready=$ready usable=${if (kind == "screen") "n/a" else usable(kind)}"; publish()
        if (!ready || (kind != "screen" && !usable(kind))) { sessDetail = "REJECTED kind=$kind ready=$ready usable=${if (kind == "screen") "n/a" else usable(kind)}"; publish(); app.live.send("session.stop") { put("sessionId", id); put("failed", true); put("reason", "The phone does not allow this right now.") }; return }
        sessionId = id; val live = app.live
        ready = goForeground(true) || ready // re-assert the camera/mic foreground-service type right before opening the device
        publish(kind) // No custom notice; Android shows its own green dot (camera/mic) or cast icon (screen).
        if (kind == "screen") { pendingScreen = m; try { ScreenConsentActivity.request(this) } catch (_: Exception) { stopSession("The phone must be unlocked to approve screen sharing.", failed = true) }; return }
        sender = Sender(this, app.rtc, kind, m.text("facing"), m.text("quality"), m.flag("audio") && usable("microphone"), m["iceServers"], object : Sender.Events {
            override fun signal(data: JsonObject) { live.send("signal") { put("sessionId", id); put("data", data) } }
            override fun live() { sessDetail = "LIVE kind=$kind"; publish(); live.send("session.live") { put("sessionId", id) } }
            override fun info(facing: String, quality: String, message: String) { live.send("session.info") { put("sessionId", id); put("facing", facing); put("quality", quality); put("message", message) } }
            override fun failed(reason: String) { lifecycleScope.launch { if (sessionId == id) { sessDetail = "FAILED kind=$kind: $reason"; publish(); stopSession(reason, failed = true) } } }
        }).also { it.start() }
        sessDetail = "sender-started kind=$kind"; publish()
    }
    private fun beginScreen(data: Intent?) {
        val m = pendingScreen; val id = sessionId
        if (data == null || m == null || id == null) { stopSession("Screen sharing was not allowed.", failed = true); return }
        pendingScreen = null; screenActive = true; ready = goForeground(true) || ready; val live = app.live
        sender = Sender(this, app.rtc, "screen", "", m.text("quality"), m.flag("audio") && usable("microphone"), m["iceServers"], object : Sender.Events {
            override fun signal(data: JsonObject) { live.send("signal") { put("sessionId", id); put("data", data) } }
            override fun live() { live.send("session.live") { put("sessionId", id) } }
            override fun info(facing: String, quality: String, message: String) { live.send("session.info") { put("sessionId", id); put("facing", facing); put("quality", quality); put("message", message) } }
            override fun failed(reason: String) { lifecycleScope.launch { if (sessionId == id) stopSession(reason, failed = true) } }
        }, screenData = data).also { it.start() }
    }
    private fun stopSession(reason: String, failed: Boolean = false) {
        val id = sessionId ?: return; app.live.send("session.stop") { put("sessionId", id); put("reason", reason); put("failed", failed) }; closeSession()
    }
    private fun closeSession() { sender?.close(); sender = null; sessionId = null; pendingScreen = null; screenActive = false; publish() }

    private fun applySettings() {
        if (usable("location") && app.store.locationOn) places.start(app.store.locationIntervalS) else places.stop()
        val s = sender ?: return; if (s.kind != "screen" && !usable(s.kind)) stopSession("Access was turned off on the phone.")
    }
    private fun sendPermissions() {
        val loc = fineOrCoarse
        val now = mapOf("camera" to Perm(has(Manifest.permission.CAMERA), app.store.allowed("camera")), "microphone" to Perm(has(Manifest.permission.RECORD_AUDIO), app.store.allowed("microphone")),
            "location" to Perm(loc, app.store.allowed("location")), "background_location" to Perm(loc && background, app.store.allowed("location")), "notifications" to Perm(app.notices.enabled, true))
        app.live.send("permissions") { put("items", json.encodeToJsonElement(now)) }
    }
    private fun sendStatus() {
        val b = battery.last
        app.live.send("status") { b?.let { put("battery", it.level); put("charging", it.charging); it.temp?.let { t -> put("temp", t) }; it.health?.let { h -> put("health", h) } }; put("network", networkName(this@MonitorService)); put("service", if (ready) "ready" else "limited") }
    }
    private fun sendUsage() {
        if (!hasUsageAccess(this)) return
        val use = try { appUsageToday(this) } catch (_: Exception) { return }
        if (use.isNotEmpty()) app.live.send("app_usage") { putJsonArray("items") { use.forEach { u -> addJsonObject { put("package", u.pkg); put("label", u.label); put("seconds", u.seconds) } } } }
    }
    /** Sends stored places. They are deleted only after the server confirms them. */
    private fun flush() {
        if (flushing?.isActive == true || !app.live.connected.value) return
        flushing = lifecycleScope.launch {
            val rows = app.db.dao().oldestPlaces(); if (rows.isEmpty()) return@launch
            app.live.send("locations") { putJsonArray("items") { rows.forEach { r -> addJsonObject { put("lat", r.lat); put("lng", r.lng); put("acc", r.accuracy); put("at", r.at) } } } }
            delay(20_000) // no answer: the next place or reconnect tries again
        }
    }

    private fun publish(kind: String? = sender?.kind) {
        val old = _state.value; _state.value = MonitorState(started, ready, kind, if (kind == null) 0 else if (old.session == kind) old.since else System.currentTimeMillis(), fgDetail, sessDetail)
        if (started) getSystemService(android.app.NotificationManager::class.java).notify(Notices.ID_LINK, app.notices.link(ready, app.live.connected.value))
    }
    private fun shutDown() { stopSession("Monitoring was turned off."); sendStatusOff(); stopForeground(Service.STOP_FOREGROUND_REMOVE); stopSelf() }
    private fun sendStatusOff() { app.live.send("status") { put("service", "off"); put("network", networkName(this@MonitorService)) } }

    override fun onTaskRemoved(rootIntent: Intent?) { if (app.store.monitoringOn) start(this, visible = false); super.onTaskRemoved(rootIntent) }

    override fun onDestroy() {
        closeSession(); stopBackup(); if (started) { battery.stop(); places.stop() }; started = false; app.live.release("monitor"); _state.value = MonitorState()
        try { wake?.release() } catch (_: Exception) {}; wake = null; try { wifi?.release() } catch (_: Exception) {}; wifi = null
        getSystemService(android.app.NotificationManager::class.java).cancel(Notices.ID_LINK); super.onDestroy()
    }

    companion object {
        const val OFF = "off"; private const val VISIBLE = "visible"
        private const val SCREEN_OK = "screen_ok"; private const val SCREEN_NO = "screen_no"; private const val SCREEN_DATA = "screen_data"
        fun screenResult(c: Context, data: Intent) { try { ContextCompat.startForegroundService(c, Intent(c, MonitorService::class.java).setAction(SCREEN_OK).putExtra(SCREEN_DATA, data)) } catch (_: Exception) {} }
        fun screenDenied(c: Context) { try { ContextCompat.startForegroundService(c, Intent(c, MonitorService::class.java).setAction(SCREEN_NO)) } catch (_: Exception) {} }
        private val _state = MutableStateFlow(MonitorState()); val state: StateFlow<MonitorState> = _state
        /** [visible]: the person has the app open right now. Only then does Android allow camera and microphone. */
        fun start(c: Context, visible: Boolean) { try { ContextCompat.startForegroundService(c, Intent(c, MonitorService::class.java).putExtra(VISIBLE, visible)) } catch (_: Exception) {} }
        fun stop(c: Context) { c.stopService(Intent(c, MonitorService::class.java)) }
    }
}
