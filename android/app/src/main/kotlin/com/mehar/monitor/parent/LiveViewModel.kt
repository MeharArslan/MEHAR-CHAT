package com.mehar.monitor.parent

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mehar.monitor.app
import com.mehar.monitor.data.MediaBody
import com.mehar.monitor.data.MediaRow
import com.mehar.monitor.data.attempt
import com.mehar.monitor.data.text
import com.mehar.monitor.rtc.Health
import com.mehar.monitor.rtc.MediaSaver
import com.mehar.monitor.rtc.Receiver
import com.mehar.monitor.rtc.Recorder
import com.mehar.monitor.rtc.Saved
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put
import org.webrtc.VideoTrack
import java.io.File

enum class Phase { IDLE, STARTING, LIVE, RECONNECTING }
data class LiveState(
    val phase: Phase = Phase.IDLE, val since: Long = 0, val videos: List<VideoTrack> = emptyList(), val muted: Boolean = false, val facing: String = "back", val quality: String = "medium",
    val health: Health = Health(), val recordingSince: Long = 0, val problem: String? = null, val note: String? = null, val dbg: String? = null,
)

/** One live session on the parent's phone, for the camera screen or the microphone screen. */
class LiveViewModel(a: Application) : AndroidViewModel(a) {
    private val app = a.app; private val _s = MutableStateFlow(LiveState()); val state: StateFlow<LiveState> = _s
    private var receiver: Receiver? = null; private var sessionId: String? = null; private var deviceId = ""; private var deviceName = ""; private var kind = ""
    private var recorder: Recorder? = null; private var recordFile: File? = null; private var watch: Job? = null; private var lost: Job? = null

    init {
        viewModelScope.launch { app.live.messages.collect { try { on(it) } catch (_: Exception) {} } }
        viewModelScope.launch { app.live.connected.collect { up -> if (!up && _s.value.phase == Phase.STARTING) over("The connection to the server was lost.") } }
    }

    fun start(id: String, name: String, what: String, facing: String = "back") {
        if (_s.value.phase != Phase.IDLE) return; deviceId = id; deviceName = name; kind = what
        _s.update { LiveState(Phase.STARTING, muted = it.muted, facing = facing, quality = it.quality) }
        val sent = app.live.send("session.start") { put("deviceId", id); put("kind", what); put("facing", facing); put("quality", _s.value.quality) }
        _s.update { it.copy(dbg = "sent=$sent conn=${app.live.connected.value} kind=$what") }
        if (!sent) over("Not connected to the server. Check the internet and try again.")
    }
    fun stop() { sessionId?.let { id -> app.live.send("session.stop") { put("sessionId", id) } }; over(null) }
    fun switchCamera() = control("switch", if (_s.value.facing == "front") "back" else "front")
    fun quality(q: String) { _s.update { it.copy(quality = q) }; control("quality", q) }
    fun mute(on: Boolean) { receiver?.mute(on); _s.update { it.copy(muted = on) } }
    fun clearNote() = _s.update { it.copy(note = null, problem = null) }
    private fun control(action: String, value: String) { val id = sessionId ?: return; app.live.send("session.control") { put("sessionId", id); put("action", action); put("value", value) } }

    private fun on(m: JsonObject) {
        val t = m.text("t")
        if (t == "session.error" && m.text("deviceId") == deviceId && _s.value.phase == Phase.STARTING && sessionId == null) { _s.update { it.copy(dbg = "svr error: ${m.text("message")}") }; return over(m.text("message")) }
        if (t == "session.starting" && m.text("deviceId") == deviceId && _s.value.phase == Phase.STARTING) {
            val id = m.text("sessionId"); sessionId = id; _s.update { it.copy(dbg = "starting id=${id.take(6)}") }
            receiver = Receiver(app.rtc, m["iceServers"], { d -> app.live.send("signal") { put("sessionId", id); put("data", d) } }, { stop(); _s.update { s -> s.copy(problem = it) } }).also { r ->
                r.mute(_s.value.muted)
                watch = viewModelScope.launch {
                    launch { r.videos.collect { v -> _s.update { it.copy(videos = v) } } }; launch { r.health.collect { h -> _s.update { it.copy(health = h) } } }
                    launch { r.up.collect { up -> connection(up) } }
                }
            }
            return
        }
        // After the parent's own connection came back, take the running session over again.
        if (t == "connected") { sessionId?.let { id -> app.live.send("session.resume") { put("sessionId", id) } }; return }
        if (sessionId == null || m.text("sessionId") != sessionId) return
        when (t) {
            "signal" -> (m["data"] as? JsonObject)?.let { receiver?.onSignal(it) }
            "session.info" -> _s.update { it.copy(facing = m.text("facing").ifEmpty { it.facing }, quality = m.text("quality").ifEmpty { it.quality }, note = m.text("message").ifEmpty { null }) }
            "session.ended" -> { _s.update { it.copy(dbg = "ended: ${m.text("reason").ifEmpty { "(empty) by=${m.text("by")}" }}") }; over(m.text("reason").ifEmpty { if (m.text("by") == "device") "The person using the phone stopped it." else null }) }
        }
    }
    private fun connection(up: Boolean) {
        lost?.cancel()
        if (up) _s.update { it.copy(phase = Phase.LIVE, since = if (it.since == 0L) System.currentTimeMillis() else it.since) }
        else if (_s.value.phase == Phase.LIVE) { _s.update { it.copy(phase = Phase.RECONNECTING) }; lost = viewModelScope.launch { delay(45_000); stop(); _s.update { it.copy(problem = "The connection could not be restored.") } } }
    }
    private fun over(problem: String?) { finishRecording(); watch?.cancel(); lost?.cancel(); val r = receiver; receiver = null; sessionId = null; _s.update { LiveState(muted = it.muted, quality = it.quality, facing = it.facing, problem = problem, dbg = it.dbg) }; r?.close() }

    fun photo(b: Bitmap) { val s = sessionId ?: return; viewModelScope.launch { val name = MediaSaver.name(deviceName, "jpg"); keep(s, "image", 0) { MediaSaver.photo(app, b, name) } } }
    fun toggleRecording() {
        if (recorder != null) return finishRecording(); if (_s.value.phase != Phase.LIVE) return
        val picture = _s.value.videos.firstOrNull(); val f = File(app.cacheDir, MediaSaver.name(deviceName, if (picture != null) "mp4" else "m4a"))
        try { recorder = Recorder(app.rtc, f, picture); recordFile = f; _s.update { it.copy(recordingSince = System.currentTimeMillis()) } } catch (_: Exception) { _s.update { it.copy(note = "Recording is not possible on this phone.") } }
    }
    private fun finishRecording() {
        val r = recorder ?: return; val f = recordFile!!; val s = sessionId; val video = f.extension == "mp4"; recorder = null; recordFile = null; _s.update { it.copy(recordingSince = 0) }
        // Runs on the app scope so that leaving the screen does not cut the file short.
        r.stop { ms -> app.scope.launch { if (ms == null || s == null) _s.update { it.copy(note = "Nothing was recorded.") } else try { keep(s, if (video) "video" else "audio", ms) { MediaSaver.file(app, f, f.name, if (video) "video/mp4" else "audio/mp4") } } finally { f.delete() } } }
    }
    private suspend fun keep(session: String, what: String, ms: Long, save: () -> Saved) = withContext(NonCancellable) {
        val device = deviceId; val name = deviceName
        val saved = try { withContext(Dispatchers.IO) { save() } } catch (_: Exception) { _s.update { it.copy(note = "It could not be saved. Is the storage full?") }; return@withContext }
        app.db.dao().addMedia(MediaRow(uri = saved.uri.toString(), kind = what, name = saved.name, deviceName = name, bytes = saved.bytes, durationMs = ms, at = System.currentTimeMillis()))
        _s.update { it.copy(note = if (what == "image") "Photo saved to your gallery." else "Recording saved to your gallery.") }
        attempt { app.net.api.addMedia(MediaBody(device, session, what, saved.name, saved.bytes, ms)) }
    }
    override fun onCleared() { stop() }
}
