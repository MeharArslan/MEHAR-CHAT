package com.mehar.monitor.rtc

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import org.webrtc.EglBase
import org.webrtc.GlRectDrawer
import org.webrtc.VideoFrame
import org.webrtc.VideoFrameDrawer
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.io.File

/**
 * Saves what the parent sees and hears as MP4 (or M4A when there is no picture), on the parent's phone.
 * Everything runs on one worker thread, so the two encoders and the file never race.
 */
class Recorder(private val rtc: Rtc, private val file: File, private val video: VideoTrack?) : VideoSink {
    private class Piece(val track: Int, val data: java.nio.ByteBuffer, val info: MediaCodec.BufferInfo)

    private val thread = HandlerThread("recorder").apply { start() }; private val worker = Handler(thread.looper)
    private val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private var picture: MediaCodec? = null; private var surface: Surface? = null; private var egl: EglBase? = null; private var gl: GlRectDrawer? = null; private var frames: VideoFrameDrawer? = null
    private var sound: MediaCodec? = null; private var rate = 0; private var channels = 0; private var soundUs = -1L
    private var pictureTrack = -1; private var soundTrack = -1; private var muxing = false; private var stopped = false
    private val waiting = ArrayList<Piece>(); private val begun = System.nanoTime(); private var w = 0; private var h = 0; private var lastPictureUs = -1L
    @Volatile private var queued = 0
    private val listen: (JavaAudioDeviceModule.AudioSamples) -> Unit = { s -> val copy = s.data.clone(); val r = s.sampleRate; val n = s.channelCount; val at = nowUs(); worker.post { guard { hear(copy, r, n, at) } } }

    init { video?.addSink(this); rtc.heard += listen }
    private fun nowUs() = (System.nanoTime() - begun) / 1000
    private inline fun guard(block: () -> Unit) { if (!stopped) try { block() } catch (_: Exception) {} }

    override fun onFrame(f: VideoFrame) {
        if (queued > 3) return // a slow phone drops frames instead of filling its memory
        f.retain(); queued++; val at = nowUs()
        if (!worker.post { try { guard { see(f, at) } } finally { f.release(); queued-- } }) { f.release(); queued-- }
    }

    private fun see(f: VideoFrame, at: Long) {
        if (picture == null) {
            w = f.rotatedWidth and 1.inv(); h = f.rotatedHeight and 1.inv()
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface); setInteger(MediaFormat.KEY_BIT_RATE, (w * h * 4).coerceIn(800_000, 5_000_000)); setInteger(MediaFormat.KEY_FRAME_RATE, 24); setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            picture = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply { configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); surface = createInputSurface(); start() }
            egl = EglBase.create(rtc.egl.eglBaseContext, EglBase.CONFIG_RECORDABLE).apply { createSurface(surface); makeCurrent() }; gl = GlRectDrawer(); frames = VideoFrameDrawer()
        }
        if (at <= lastPictureUs) return; lastPictureUs = at
        // The picture can change shape when the phone is turned or the camera is switched: keep its proportions.
        val scale = minOf(w.toFloat() / f.rotatedWidth, h.toFloat() / f.rotatedHeight); val vw = (f.rotatedWidth * scale).toInt(); val vh = (f.rotatedHeight * scale).toInt()
        android.opengl.GLES20.glClearColor(0f, 0f, 0f, 1f); android.opengl.GLES20.glClear(android.opengl.GLES20.GL_COLOR_BUFFER_BIT)
        frames!!.drawFrame(f, gl!!, null, (w - vw) / 2, (h - vh) / 2, vw, vh); egl!!.swapBuffers(at * 1000); drain(picture!!, true)
    }

    private fun hear(pcm: ByteArray, r: Int, n: Int, at: Long) {
        if (sound == null) {
            rate = r; channels = n
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, r, n).apply { setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC); setInteger(MediaFormat.KEY_BIT_RATE, 64_000 * n); setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32_768) }
            sound = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply { configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); start() }
        }
        if (r != rate || n != channels) return
        // Count samples for a smooth clock, but jump forward after a gap so sound stays with the picture.
        if (soundUs < 0 || at - soundUs > 200_000) soundUs = at
        val c = sound!!; val i = c.dequeueInputBuffer(10_000); if (i < 0) return
        c.getInputBuffer(i)!!.apply { clear(); put(pcm) }; c.queueInputBuffer(i, 0, pcm.size, soundUs, 0); soundUs += pcm.size * 1_000_000L / (2L * r * n); drain(c, false)
    }

    private fun drain(c: MediaCodec, isPicture: Boolean, untilEnd: Boolean = false) {
        val info = MediaCodec.BufferInfo(); var idle = 0
        while (true) {
            val i = c.dequeueOutputBuffer(info, if (untilEnd) 10_000 else 0)
            when {
                i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { val t = muxer.addTrack(c.outputFormat); if (isPicture) pictureTrack = t else soundTrack = t; tryStart(false) }
                i >= 0 -> {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val b = c.getOutputBuffer(i)!!.apply { position(info.offset); limit(info.offset + info.size) }; val track = if (isPicture) pictureTrack else soundTrack
                        if (muxing) muxer.writeSampleData(track, b, info) else waiting += Piece(track, java.nio.ByteBuffer.allocate(info.size).apply { put(b); flip() }, MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) })
                    }
                    c.releaseOutputBuffer(i, false); if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                else -> { if (!untilEnd || ++idle > 50) return }
            }
            if (!muxing && nowUs() > 2_000_000) tryStart(true)
        }
    }
    /** The file can only start once every track is known. After two seconds it starts with what is there. */
    private fun tryStart(anyway: Boolean) {
        if (muxing || (pictureTrack < 0 && soundTrack < 0)) return
        val complete = (video == null || pictureTrack >= 0) && soundTrack >= 0; if (!complete && !(anyway && (video == null || pictureTrack >= 0))) return
        if (soundTrack < 0) { rtc.heard -= listen; sound?.release(); sound = null; rate = -1 }
        muxer.start(); muxing = true; waiting.forEach { muxer.writeSampleData(it.track, it.data, it.info) }; waiting.clear()
    }

    /** Finishes the file. Calls back on the worker thread with the length in ms, or null when nothing was recorded. */
    fun stop(done: (Long?) -> Unit) {
        video?.let { try { it.removeSink(this) } catch (_: IllegalStateException) {} }; rtc.heard -= listen; val length = nowUs() / 1000
        worker.post {
            var ok = false
            try {
                picture?.let { it.signalEndOfInputStream(); drain(it, true, true) }
                sound?.let { c -> val i = c.dequeueInputBuffer(50_000); if (i >= 0) { c.queueInputBuffer(i, 0, 0, maxOf(soundUs, 0), MediaCodec.BUFFER_FLAG_END_OF_STREAM); drain(c, false, true) } }
                if (!muxing) tryStart(true); if (muxing) { muxer.stop(); ok = true }
            } catch (_: Exception) {}
            stopped = true
            listOf<() -> Unit>({ frames?.release() }, { gl?.release() }, { egl?.release() }, { picture?.release() }, { surface?.release() }, { sound?.release() }, { muxer.release() }).forEach { try { it() } catch (_: Exception) {} }
            if (!ok) file.delete(); done(if (ok) length else null); thread.quitSafely()
        }
    }
}
