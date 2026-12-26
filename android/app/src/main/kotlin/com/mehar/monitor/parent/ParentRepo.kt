package com.mehar.monitor.parent

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mehar.monitor.App
import com.mehar.monitor.app
import com.mehar.monitor.data.Device
import com.mehar.monitor.data.DevicePatch
import com.mehar.monitor.data.DeviceRow
import com.mehar.monitor.data.Happening
import com.mehar.monitor.data.Notice
import com.mehar.monitor.data.Role
import com.mehar.monitor.data.attempt
import com.mehar.monitor.data.json
import com.mehar.monitor.data.text
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import java.util.concurrent.TimeUnit

/** The parent's data: server first, last known copy from Room when there is no internet. */
class ParentRepo(private val app: App) {
    val devices: Flow<List<Device>> = app.db.dao().devices().map { rows -> rows.mapNotNull { try { json.decodeFromString<Device>(it.body) } catch (_: Exception) { null } } }
    private val _notices = MutableStateFlow<List<Notice>>(emptyList()); val notices: StateFlow<List<Notice>> = _notices
    private val _unread = MutableStateFlow(0); val unread: StateFlow<Int> = _unread
    private val _recent = MutableStateFlow<List<Happening>>(emptyList()); val recent: StateFlow<List<Happening>> = _recent
    /** Null until the first load ended; then the error text, or empty when it worked. */
    private val _loaded = MutableStateFlow<String?>(null); val loaded: StateFlow<String?> = _loaded
    private var reader: Job? = null; private var pending: Job? = null

    fun open() {
        app.live.hold("parent"); if (reader?.isActive == true) return
        reader = app.scope.launch {
            launch { refresh() }
            app.live.messages.collect { m -> when (m.text("t")) {
                "connected" -> refresh()
                "device.changed" -> { pending?.cancel(); pending = launch { delay(250); loadDevices() } }
                "activity" -> (m["item"] as? JsonObject)?.let { o -> val h = json.decodeFromJsonElement<Happening>(o); _recent.value = (listOf(h) + _recent.value.filter { it.id != h.id }).take(20) }
                "notification" -> (m["item"] as? JsonObject)?.let { o -> val n = json.decodeFromJsonElement<Notice>(o); _notices.value = listOf(n) + _notices.value.filter { it.id != n.id }; _unread.value++; if (n.id > app.store.lastNotified) { app.store.lastNotified = n.id; app.notices.alert(n) } }
            } }
        }
    }
    fun close() { reader?.cancel(); reader = null; app.live.release("parent"); if (app.store.role.value != Role.PARENT) { _notices.value = emptyList(); _recent.value = emptyList(); _unread.value = 0; _loaded.value = null } }

    suspend fun refresh() {
        loadDevices(); attempt { app.net.api.notices() }.onSuccess { _notices.value = it.items; _unread.value = it.unread; app.store.lastNotified = maxOf(app.store.lastNotified, it.items.firstOrNull()?.id ?: 0) }
        attempt { app.net.api.activity(null, null, null, null, null) }.onSuccess { _recent.value = it.take(20) }
    }
    private suspend fun loadDevices() { attempt { app.net.api.devices() }.onSuccess { list -> save(list); _loaded.value = "" }.onFailure { _loaded.value = it.message } }
    private suspend fun save(list: List<Device>) = app.db.dao().replaceDevices(list.mapIndexed { i, d -> DeviceRow(d.id, i, json.encodeToString(d)) })
    suspend fun patch(id: String, p: DevicePatch) = attempt { app.net.api.patchDevice(id, p) }.onSuccess { loadDevices() }
    suspend fun unlink(id: String) = attempt { app.net.api.unlink(id) }.onSuccess { loadDevices() }
    suspend fun deleteHistory(id: String) = attempt { app.net.api.deleteHistory(id) }.onSuccess { loadDevices() }
    suspend fun markRead() { if (_unread.value > 0) attempt { app.net.api.markRead() }.onSuccess { _unread.value = 0 }; app.notices.clearAlerts() }
    suspend fun clearNotices() { attempt { app.net.api.clearNotices() }.onSuccess { _notices.value = emptyList(); _unread.value = 0; app.notices.clearAlerts() } }
}

/** While the app is closed, asks the server for new alerts about every 15 minutes (Android may wait longer to save battery). */
class AlertWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        val app = applicationContext.app; if (app.store.role.value != Role.PARENT || app.live.connected.value) return Result.success()
        val first = app.store.lastNotified == 0L
        return attempt { app.net.api.notices(app.store.lastNotified) }.fold({ page ->
            page.items.maxOfOrNull { it.id }?.let { app.store.lastNotified = it }
            if (!first) page.items.filter { it.readAt == null }.sortedBy { it.id }.takeLast(8).forEach(app.notices::alert); Result.success()
        }, { Result.retry() })
    }
    companion object {
        private const val NAME = "alerts"
        fun start(c: Context) { try { WorkManager.getInstance(c).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<AlertWorker>(15, TimeUnit.MINUTES).setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()) } catch (e: Throwable) { android.util.Log.e("AlertWorker", "start failed", e) } }
        fun stop(c: Context) { try { WorkManager.getInstance(c).cancelUniqueWork(NAME) } catch (e: Throwable) { android.util.Log.e("AlertWorker", "stop failed", e) } }
    }
}
