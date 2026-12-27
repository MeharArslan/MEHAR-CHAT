package com.mehar.monitor.rtc

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.webrtc.AudioTrack
import org.webrtc.IceCandidate
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.RtpReceiver
import org.webrtc.VideoTrack

/** [rtt] in ms, [kbps] incoming. */
data class Health(val rtt: Int = 0, val kbps: Int = 0, val relay: Boolean = false)

/** The parent's side: only receives, never opens this phone's own camera or microphone. */
class Receiver(rtc: Rtc, ice: JsonElement?, send: (JsonObject) -> Unit, private val failed: (String) -> Unit) {
    private val ui = Handler(Looper.getMainLooper()); private var closed = false
    private val _videos = MutableStateFlow<List<VideoTrack>>(emptyList()); val videos: StateFlow<List<VideoTrack>> = _videos
    private val _up = MutableStateFlow(false); val up: StateFlow<Boolean> = _up
    private val _health = MutableStateFlow(Health()); val health: StateFlow<Health> = _health
    private var sound: AudioTrack? = null; private var muted = false; private var lastBytes = 0L; private var lastAt = 0L
    private val shake = Handshake({ d -> ui.post { if (!closed) send(d) } }, { r -> ui.post { if (!closed) failed(r) } })

    private val pc: PeerConnection? = rtc.factory.createPeerConnection(rtc.config(ice), object : Watcher() {
        override fun onIceCandidate(candidate: IceCandidate) = shake.candidate(candidate)
        override fun onConnectionChange(s: PeerConnection.PeerConnectionState) { ui.post { if (!closed) _up.value = s == PeerConnection.PeerConnectionState.CONNECTED } }
        override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>?) {
            val t = receiver.track(); ui.post { if (closed) return@post; when (t) { is VideoTrack -> if (_videos.value.none { it.id() == t.id() }) _videos.value += t; is AudioTrack -> { sound = t; t.setEnabled(!muted) } } }
        }
    })?.also { shake.pc = it }
    private val tick = object : Runnable { override fun run() { if (closed) return; readStats(); ui.postDelayed(this, 2_000) } }
    init { if (pc == null) failed("The stream could not be opened.") else ui.postDelayed(tick, 2_000) }

    fun onSignal(m: JsonObject) { if (!closed && pc != null) shake.receive(m) }
    fun mute(on: Boolean) { muted = on; sound?.setEnabled(!on) }

    private fun readStats() = pc?.getStats { r ->
        var bytes = 0L; var rtt = 0; var relay = false; val all = r.statsMap
        all.values.forEach { s -> if (s.type == "inbound-rtp") bytes += (s.members["bytesReceived"] as? Number)?.toLong() ?: 0 }
        val pair = all.values.firstOrNull { it.type == "transport" }?.members?.get("selectedCandidatePairId")?.let { all[it.toString()] }
        if (pair != null) { rtt = (((pair.members["currentRoundTripTime"] as? Number)?.toDouble() ?: 0.0) * 1000).toInt(); relay = listOf("localCandidateId", "remoteCandidateId").any { all[pair.members[it].toString()]?.members?.get("candidateType") == "relay" } }
        ui.post { if (closed) return@post; val now = System.currentTimeMillis(); val kbps = if (lastAt == 0L || now == lastAt) 0 else ((bytes - lastBytes) * 8 / (now - lastAt)).toInt().coerceAtLeast(0); lastBytes = bytes; lastAt = now; _health.value = Health(rtt, kbps, relay) }
    }

    fun close() { if (closed) return; closed = true; ui.removeCallbacksAndMessages(null); _videos.value = emptyList(); _up.value = false; sound = null; pc?.dispose() }
}
