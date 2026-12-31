package com.mehar.monitor.rtc

import android.content.Context
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.RtpParameters
import org.webrtc.RtpSender
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.ScreenCapturerAndroid

enum class Quality(val w: Int, val h: Int, val fps: Int, val bps: Int) {
    LOW(640, 480, 15, 400_000), MEDIUM(1280, 720, 20, 1_100_000), HIGH(1920, 1080, 24, 2_600_000);
    companion object { fun of(s: String) = entries.firstOrNull { it.name.equals(s, true) } ?: MEDIUM }
}

/** Sends this phone's camera and/or microphone straight to the parent. A microphone session never touches the camera. All calls run on the main thread. */
class Sender(private val c: Context, private val rtc: Rtc, val kind: String, private var facing: String, quality: String, private val withAudio: Boolean, ice: JsonElement?, private val events: Events, private val screenData: android.content.Intent? = null) {
    interface Events { fun signal(data: JsonObject); fun live(); fun info(facing: String, quality: String, message: String); fun failed(reason: String) }

    private class Cam(var name: String, val capturer: CameraVideoCapturer, val helper: SurfaceTextureHelper, val source: VideoSource, val track: VideoTrack, val out: RtpSender)

    private val ui = Handler(Looper.getMainLooper()); private var closed = false; private var wasLive = false
    private var quality = Quality.of(quality); private val cams = ArrayList<Cam>()
    private var mic: AudioTrack? = null; private var micSource: AudioSource? = null
    private var screen: VideoCapturer? = null; private var screenHelper: SurfaceTextureHelper? = null; private var screenSource: VideoSource? = null; private var screenOut: RtpSender? = null
    private val cameras = Camera2Enumerator(c)
    private val shake = Handshake({ d -> ui.post { if (!closed) events.signal(d) } }, { r -> ui.post { if (!closed) events.failed(r) } })
    private val retry = Runnable { restart() }

    private val pc: PeerConnection? = rtc.factory.createPeerConnection(rtc.config(ice), object : Watcher() {
        override fun onIceCandidate(candidate: IceCandidate) = shake.candidate(candidate)
        override fun onConnectionChange(s: PeerConnection.PeerConnectionState) { ui.post { onState(s) } }
    })

    fun start() {
        com.mehar.monitor.trace(c, "sender-start kind=$kind pid=${android.os.Process.myPid()}")
        val pc = pc ?: return events.failed("The phone could not start the stream."); shake.pc = pc
        try {
            if (withAudio) {
                val cons = MediaConstraints().apply { listOf("googEchoCancellation" to "false", "googNoiseSuppression" to "true", "googAutoGainControl" to "true").forEach { (k, v) -> mandatory.add(MediaConstraints.KeyValuePair(k, v)) } }
                micSource = rtc.factory.createAudioSource(cons); mic = rtc.factory.createAudioTrack("mic", micSource).also { pc.addTrack(it, listOf("live")) }
            }
            if (kind == "camera") {
                val pair = if (facing == "both") bothCameras() else null
                if (pair != null) { quality = Quality.LOW; pair.forEach { open(it, pc) } }
                else {
                    if (facing == "both") { facing = "back"; tell("This phone cannot use both cameras at the same time.") }
                    val name = find(facing) ?: cameras.deviceNames.firstOrNull() ?: return events.failed("No camera was found."); open(name, pc)
                }
            }
            if (kind == "screen") openScreen(pc)
            shake.offer(false); applyBitrate(); tell("offer sent, connecting…")
        } catch (e: Exception) { com.mehar.monitor.trace(c, "sender-EXCEPTION ${e.javaClass.simpleName}: ${e.message}"); events.failed("The ${if (kind == "camera") "camera" else "microphone"} could not be opened.") }
    }

    private fun openScreen(pc: PeerConnection) {
        val data = screenData ?: return events.failed("Screen sharing was not allowed on the phone.")
        val dm = c.resources.displayMetrics
        val cap = 1280.0; val scale = minOf(1.0, cap / maxOf(dm.widthPixels, dm.heightPixels).toDouble())
        val sw = ((dm.widthPixels * scale).toInt() / 2) * 2; val sh = ((dm.heightPixels * scale).toInt() / 2) * 2
        val capturer = ScreenCapturerAndroid(data, object : android.media.projection.MediaProjection.Callback() {
            override fun onStop() { ui.post { if (!closed) events.failed("Screen sharing was stopped on the phone.") } }
        })
        val helper = SurfaceTextureHelper.create("screen", rtc.egl.eglBaseContext); val source = rtc.factory.createVideoSource(true)
        capturer.initialize(helper, c, source.capturerObserver); capturer.startCapture(sw, sh, 15)
        val track = rtc.factory.createVideoTrack("screen", source); val out = pc.addTrack(track, listOf("live-screen"))
        screen = capturer; screenHelper = helper; screenSource = source; screenOut = out
        out.parameters?.let { pr -> if (pr.encodings.isNotEmpty()) { pr.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION; pr.encodings.forEach { it.maxBitrateBps = 2_500_000; it.maxFramerate = 15 }; out.parameters = pr } }
    }
    private fun find(f: String) = cameras.deviceNames.firstOrNull { if (f == "front") cameras.isFrontFacing(it) else cameras.isBackFacing(it) }
    private fun bothCameras(): List<String>? {
        if (Build.VERSION.SDK_INT < 30) return null; val back = find("back") ?: return null; val front = find("front") ?: return null
        val ok = try { c.getSystemService(CameraManager::class.java).concurrentCameraIds.any { back in it && front in it } } catch (_: Exception) { false }
        return if (ok) listOf(back, front) else null
    }
    private fun open(name: String, pc: PeerConnection) {
        val capturer = cameras.createCapturer(name, object : CameraVideoCapturer.CameraEventsHandler {
            override fun onCameraError(e: String?) { ui.post { if (!closed) events.failed("The camera stopped: another app may be using it.") } }
            override fun onCameraDisconnected() { ui.post { if (!closed) events.failed("Another app took the camera.") } }
            override fun onCameraFreezed(e: String?) { ui.post { tell("The camera is not giving a picture right now.") } }
            override fun onCameraOpening(n: String?) { com.mehar.monitor.trace(c, "cam-opening"); ui.post { if (!closed) tell("camera opening…") } }
            override fun onFirstFrameAvailable() { com.mehar.monitor.trace(c, "cam-frame"); ui.post { if (!closed) tell("camera has picture") } }
            override fun onCameraClosed() {}
        })
        val side = if (cameras.isFrontFacing(name)) "front" else "back"
        val helper = SurfaceTextureHelper.create("cam-$side", rtc.egl.eglBaseContext); val source = rtc.factory.createVideoSource(false)
        capturer.initialize(helper, c, source.capturerObserver); capturer.startCapture(quality.w, quality.h, quality.fps)
        val track = rtc.factory.createVideoTrack(side, source); cams += Cam(name, capturer, helper, source, track, pc.addTrack(track, listOf("live-$side")))
    }

    fun onSignal(m: JsonObject) { if (!closed) shake.receive(m) }
    fun restart() { if (!closed && pc?.signalingState() == PeerConnection.SignalingState.STABLE) shake.offer(true) else if (!closed) { ui.removeCallbacks(retry); ui.postDelayed(retry, 3_000) } }

    fun switchCamera(to: String) {
        val cam = cams.singleOrNull() ?: return; val want = if (to == "front" || to == "back") to else if (facing == "front") "back" else "front"
        val name = find(want) ?: return tell("This phone has no $want camera.")
        if (name == cam.name) return tell("")
        cam.capturer.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(front: Boolean) { ui.post { cam.name = name; facing = if (front) "front" else "back"; tell("") } }
            override fun onCameraSwitchError(e: String?) { ui.post { tell("The camera could not be switched.") } }
        }, name)
    }
    fun setQuality(q: String) { quality = Quality.of(q); cams.forEach { it.capturer.changeCaptureFormat(quality.w, quality.h, quality.fps) }; applyBitrate(); tell("") }

    /** An upper limit only. Below it WebRTC lowers and raises the bitrate by itself as the network changes. */
    private fun applyBitrate() = cams.forEach { cam ->
        val p = cam.out.parameters ?: return@forEach; if (p.encodings.isEmpty()) return@forEach
        p.degradationPreference = RtpParameters.DegradationPreference.BALANCED; p.encodings.forEach { it.maxBitrateBps = quality.bps; it.maxFramerate = quality.fps }; cam.out.parameters = p
    }
    private fun tell(message: String) { if (!closed) events.info(if (cams.size > 1) "both" else facing, quality.name.lowercase(), message) }

    private fun onState(s: PeerConnection.PeerConnectionState) {
        if (closed) return; ui.removeCallbacks(retry)
        when (s) {
            PeerConnection.PeerConnectionState.CONNECTED -> { tell("connected"); applyBitrate(); if (!wasLive) { wasLive = true; events.live() } }
            PeerConnection.PeerConnectionState.CONNECTING -> tell("connecting (ICE)…")
            PeerConnection.PeerConnectionState.DISCONNECTED -> { tell("link dropped, retrying"); ui.postDelayed(retry, 4_000) }
            PeerConnection.PeerConnectionState.FAILED -> { tell("link failed (ICE), retrying"); ui.postDelayed(retry, 500) }
            else -> tell("link: ${s.name.lowercase()}")
        }
    }

    fun close() {
        if (closed) return; closed = true; ui.removeCallbacksAndMessages(null)
        cams.forEach { try { it.capturer.stopCapture() } catch (_: InterruptedException) {} }
        pc?.dispose()
        try { screen?.stopCapture() } catch (_: InterruptedException) {}
        screen?.dispose(); screenHelper?.dispose(); screenSource?.dispose(); screen = null
        cams.forEach { it.capturer.dispose(); it.helper.dispose(); it.source.dispose() }; cams.clear(); micSource?.dispose(); mic = null
    }
}
