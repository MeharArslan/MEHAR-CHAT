package com.mehar.monitor.rtc

import android.content.Context
import android.media.AudioAttributes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.CopyOnWriteArraySet

/** Shared WebRTC engine. The sound that is played can also be listened to, which is how recordings get their audio. */
class Rtc(context: Context) {
    val egl: EglBase = EglBase.create()
    val heard = CopyOnWriteArraySet<(JavaAudioDeviceModule.AudioSamples) -> Unit>()
    private val audio: JavaAudioDeviceModule
    val factory: PeerConnectionFactory

    init {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions())
        audio = JavaAudioDeviceModule.builder(context.applicationContext)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setPlaybackSamplesReadyCallback { s -> heard.forEach { it(s) } }
            .createAudioDeviceModule()
        factory = PeerConnectionFactory.builder().setAudioDeviceModule(audio)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true)).setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext)).createPeerConnectionFactory()
    }

    fun config(ice: JsonElement?): PeerConnection.RTCConfiguration {
        val servers = (ice as? JsonArray).orEmpty().map { e ->
            val o = e.jsonObject
            PeerConnection.IceServer.builder(o["urls"]!!.jsonArray.map { it.jsonPrimitive.content }).apply {
                o["username"]?.jsonPrimitive?.contentOrNull?.let { setUsername(it) }; o["credential"]?.jsonPrimitive?.contentOrNull?.let { setPassword(it) }
            }.createIceServer()
        }
        return PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN; continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE; rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
        }
    }
}

/** Offer, answer and network candidates as they travel through the server. Candidates wait until the description is known. */
class Handshake(private val send: (JsonObject) -> Unit, private val failed: (String) -> Unit) {
    private val early = ArrayList<IceCandidate>(); private var known = false
    lateinit var pc: PeerConnection

    fun candidate(c: IceCandidate) = send(buildJsonObject { put("type", "candidate"); put("mid", c.sdpMid); put("line", c.sdpMLineIndex); put("sdp", c.sdp) })
    fun offer(restart: Boolean) { pc.createOffer(sdp { d -> local(d) }, MediaConstraints().apply { if (restart) mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true")) }) }
    private fun local(d: SessionDescription) = pc.setLocalDescription(sdp { }.also { it.onSet = { send(buildJsonObject { put("type", d.type.canonicalForm()); put("sdp", d.description) }) } }, d)

    fun receive(m: JsonObject) {
        fun s(k: String) = m[k]?.jsonPrimitive?.contentOrNull.orEmpty()
        when (val type = s("type")) {
            "candidate" -> { val c = IceCandidate(s("mid"), m["line"]?.jsonPrimitive?.intOrNull ?: 0, s("sdp")); synchronized(early) { if (!known) { early += c; return } }; pc.addIceCandidate(c) }
            "offer", "answer" -> {
                synchronized(early) { known = false }
                pc.setRemoteDescription(sdp { }.also { it.onSet = {
                    val waiting = synchronized(early) { known = true; early.toList().also { early.clear() } }; waiting.forEach(pc::addIceCandidate)
                    if (type == "offer") pc.createAnswer(sdp { d -> local(d) }, MediaConstraints())
                } }, SessionDescription(SessionDescription.Type.fromCanonicalForm(type), s("sdp")))
            }
        }
    }
    private fun sdp(made: (SessionDescription) -> Unit) = Sdp(made, failed)
    private class Sdp(val made: (SessionDescription) -> Unit, val failed: (String) -> Unit) : SdpObserver {
        var onSet: () -> Unit = {}
        override fun onCreateSuccess(d: SessionDescription) = made(d)
        override fun onSetSuccess() = onSet()
        override fun onCreateFailure(e: String?) = failed("Could not prepare the stream.")
        override fun onSetFailure(e: String?) = failed("Could not agree on a stream format.")
    }
}

/** Only the few callbacks we use. */
abstract class Watcher : PeerConnection.Observer {
    override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
    override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {}
    override fun onIceConnectionReceivingChange(b: Boolean) {}
    override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {}
    override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
    override fun onAddStream(s: org.webrtc.MediaStream?) {}
    override fun onRemoveStream(s: org.webrtc.MediaStream?) {}
    override fun onDataChannel(d: org.webrtc.DataChannel?) {}
    override fun onRenegotiationNeeded() {}
}
