package com.mehar.chat.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.PowerManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.location.Location
import android.location.LocationManager
import android.media.*
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Base64
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.location.LocationManagerCompat
import com.mehar.chat.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.*
import java.util.UUID
import kotlin.coroutines.resume

/** What the person sees when a file cannot be sent. */
class MediaProblem(message: String) : Exception(message)

/**
 * Photos, videos, sound and documents. On this phone they are kept only in encrypted form ([dir]);
 * readable bytes exist in memory while shown, or in [open] while another app shows a document.
 */
class MediaFiles(private val c: Context, private val api: Api, private val http: OkHttpPort) : Uploader {
    private val dir = File(c.filesDir, "media").apply { mkdirs() }
    private val temp = File(c.cacheDir, "work"); private val open = File(c.cacheDir, "open")
    private val _progress = MutableStateFlow<Map<String, Float>>(emptyMap())
    /** File ID to 0..1, only while a transfer runs. */
    val progress: StateFlow<Map<String, Float>> = _progress
    private val _failed = MutableStateFlow<Set<String>>(emptySet())
    val failed: StateFlow<Set<String>> = _failed
    private val _arrived = MutableStateFlow(0)
    /** Goes up with every finished transfer. Progress alone is not enough: a fast one starts and ends between two frames. */
    val arrived: StateFlow<Int> = _arrived
    private val fetching = HashMap<String, kotlinx.coroutines.sync.Mutex>()

    init { temp.deleteRecursively(); open.deleteRecursively(); temp.mkdirs(); open.mkdirs() } // left over from a crash or an old view

    fun file(f: FileRef) = File(dir, f.id.filter { it.isLetterOrDigit() || it == '-' })
    fun has(f: FileRef) = file(f).exists()
    fun tempFile(suffix: String): File = File.createTempFile("work", suffix, temp)
    fun used(): Long = dir.listFiles().orEmpty().sumOf { it.length() }
    fun shareUri(f: File): Uri = FileProvider.getUriForFile(c, c.packageName + ".files", f)
    suspend fun remove(files: List<FileRef>) = withContext(Dispatchers.IO) { files.forEach { file(it).delete() } }

    // ---------- preparing ----------

    /** Name, size and type of something picked by the person. */
    suspend fun look(uri: Uri): Picked = withContext(Dispatchers.IO) {
        var name = uri.lastPathSegment ?: "file"; var size = -1L
        runCatching { c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst()) { it.getString(0)?.let { n -> name = n }; if (!it.isNull(1)) size = it.getLong(1) } } }
        if (size < 0) size = runCatching { c.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1
        Picked(uri, name, (c.contentResolver.getType(uri) ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.').lowercase()) ?: "application/octet-stream").lowercase(), size)
    }

    /** Compresses if useful, encrypts, and returns what goes into the message. */
    suspend fun prepare(p: Picked): FileRef = withContext(Dispatchers.IO) {
        if (p.size > MAX_BYTES) throw MediaProblem("${p.name} is larger than 100 MB.")
        try {
            when {
                p.mime.startsWith("image/") && p.mime != "image/gif" && !p.mime.contains("svg") -> {
                    val b = decode(p.uri, 2048)
                    val out = ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.JPEG, 82, out)
                    seal(ByteArrayInputStream(out.toByteArray()), p.name.substringBeforeLast('.') + ".jpg", "image/jpeg") { it.copy(thumb = thumb(b), width = b.width, height = b.height) }
                }
                p.mime.startsWith("video/") -> {
                    var w = 0; var h = 0; var ms = 0L; var t: String? = null
                    MediaMetadataRetriever().let { r ->
                        try {
                            r.setDataSource(c, p.uri); fun n(k: Int) = r.extractMetadata(k)?.toLongOrNull() ?: 0
                            ms = n(MediaMetadataRetriever.METADATA_KEY_DURATION); w = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt(); h = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
                            if (n(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 == 90L) { val x = w; w = h; h = x }
                            t = r.getFrameAtTime(minOf(ms * 100, 1_000_000L), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { thumb(it) }
                        } catch (_: RuntimeException) { throw MediaProblem("This video cannot be read.") } finally { r.release() }
                    }
                    seal(input(p.uri), p.name, p.mime) { it.copy(thumb = t, width = w, height = h, durationMs = ms) }
                }
                p.mime.startsWith("audio/") -> { val ms = length { it.setDataSource(c, p.uri) }; seal(input(p.uri), p.name, p.mime) { it.copy(durationMs = ms) } }
                else -> {
                    if (p.name.substringAfterLast('.', "").lowercase() !in DOCUMENTS) throw MediaProblem("${p.name}: this type of file cannot be sent. Allowed: PDF, Word, Excel, PowerPoint, text, CSV, images and ZIP.")
                    seal(input(p.uri), p.name, p.mime) { it }
                }
            }
        } catch (e: IOException) { throw MediaProblem("${p.name} cannot be opened.") } catch (e: SecurityException) { throw MediaProblem("${p.name} cannot be opened.") } catch (e: OutOfMemoryError) { throw MediaProblem("${p.name} is too large for this phone.") }
    }
    /** The readable recording is erased as soon as the encrypted one exists. */
    suspend fun prepareVoice(rec: File, ms: Long, wave: List<Int>): FileRef = withContext(Dispatchers.IO) {
        try { seal(rec.inputStream(), "Voice message.m4a", "audio/mp4") { it.copy(durationMs = ms, wave = wave, voice = true) } } finally { rec.delete() }
    }
    private fun input(u: Uri) = c.contentResolver.openInputStream(u) ?: throw FileNotFoundException()

    private fun seal(from: InputStream, name: String, mime: String, more: (FileRef) -> FileRef): FileRef {
        val id = FileRef.LOCAL + UUID.randomUUID(); val part = File(dir, "$id.part"); var n = 0L
        try {
            val counted = object : FilterInputStream(from) { override fun read(b: ByteArray, o: Int, l: Int): Int { val r = super.read(b, o, l); if (r > 0) { n += r; if (n > MAX_BYTES) throw MediaProblem("$name is larger than 100 MB.") }; return r } }
            val s = counted.use { i -> part.outputStream().buffered().use { FileCipher.encrypt(i, it) } }
            if (n == 0L) throw MediaProblem("$name is empty.")
            if (!part.renameTo(File(dir, id))) throw IOException()
            return more(FileRef(id, b64(s.key), b64(s.iv), b64(s.sha256), name.take(120), mime, n))
        } finally { part.delete() }
    }
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun length(set: (MediaMetadataRetriever) -> Unit): Long = MediaMetadataRetriever().let { r -> try { set(r); r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0 } catch (_: RuntimeException) { 0 } finally { r.release() } }

    /** Upright, at most [max] pixels on the long side, transparent parts white. */
    fun decode(uri: Uri, max: Int): Bitmap {
        val b = if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { d, i, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE; val big = maxOf(i.size.width, i.size.height)
            if (big > max) d.setTargetSize(maxOf(1, i.size.width * max / big), maxOf(1, i.size.height * max / big))
        } else {
            val bytes = input(uri).use { it.readBytes() }; val turn = when (ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)) { 6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f }
            val raw = sampled(bytes, max) ?: throw IOException("not an image"); val s = minOf(1f, max / maxOf(raw.width, raw.height).toFloat())
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postScale(s, s); postRotate(turn) }, true)
        }
        if (!b.hasAlpha()) return b
        return Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888).also { Canvas(it).run { drawColor(Color.WHITE); drawBitmap(b, 0f, 0f, null) } }
    }
    private fun sampled(bytes: ByteArray, max: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0) return null
        o.inSampleSize = Integer.highestOneBit(maxOf(1, maxOf(o.outWidth, o.outHeight) / max)); o.inJustDecodeBounds = false
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
    }
    fun thumb(b: Bitmap, max: Int = 200): String? {
        val s = minOf(1f, max.toFloat() / maxOf(b.width, b.height)); val small = Bitmap.createScaledBitmap(b, maxOf(1, (b.width * s).toInt()), maxOf(1, (b.height * s).toInt()), true)
        for (q in listOf(55, 35, 15)) { val o = ByteArrayOutputStream(); small.compress(Bitmap.CompressFormat.JPEG, q, o); b64(o.toByteArray()).let { if (it.length <= ContentCodec.MAX_THUMB) return it } }
        return null
    }

    // ---------- moving ----------

    override suspend fun upload(f: FileRef): String = withContext(Dispatchers.IO) {
        val src = file(f); if (!src.exists()) throw ApiException(410, "file_missing")
        val note = File(dir, src.name + ".up"); val size = src.length()
        try {
            var id = note.takeIf { it.exists() }?.readText(); var done = 0L
            if (id != null) try { val (at, complete) = api.fileStatus(id); done = if (complete) size else at } catch (e: ApiException) { if (e.status == 404) id = null else throw e }
            if (id == null) id = api.createFile(size, f.sha256).also { note.writeText(it); done = 0 }
            if (done < size) api.withToken { t ->
                val body = object : RequestBody() {
                    override fun contentType() = "application/octet-stream".toMediaType()
                    override fun contentLength() = size - done
                    override fun writeTo(sink: BufferedSink) { RandomAccessFile(src, "r").use { r -> r.seek(done); val b = ByteArray(32 * 1024); var at = done; while (true) { val n = r.read(b); if (n < 0) break; sink.write(b, 0, n); at += n; show(f.id, at, size) } } }
                    override fun isOneShot() = true
                }
                http.send("PATCH", "/v1/attachments/$id", t, body, mapOf("Upload-Offset" to "$done"))
            }
            if (!api.fileStatus(id!!).second) throw IOException("upload not finished")
            // Same bytes under the new name, so what I sent opens without downloading it.
            src.copyTo(file(f.copy(id = id)), overwrite = true); src.delete(); note.delete()
            id
        } finally { _progress.update { it - f.id }; _arrived.update { it + 1 } }
    }

    /** Downloads, checks the hash, and keeps the encrypted file. Continues an interrupted download. */
    suspend fun fetch(f: FileRef) {
        if (has(f)) return
        val one = synchronized(fetching) { fetching.getOrPut(f.id) { kotlinx.coroutines.sync.Mutex() } }
        one.lock()
        try {
            if (has(f)) return
            _failed.update { it - f.id }; show(f.id, 0, 1)
            withContext(Dispatchers.IO) {
                val part = File(dir, file(f).name + ".down")
                api.withToken { t ->
                    val have = part.length()
                    http.download("/v1/attachments/${f.id}", t, have) { code, total, body ->
                        if (code == 416) { part.delete(); throw IOException("start again") }
                        val more = code == 206; var at = if (more) have else 0L
                        FileOutputStream(part, more).use { o -> val b = ByteArray(32 * 1024); while (true) { ensureActive(); val n = body.read(b); if (n < 0) break; o.write(b, 0, n); at += n; if (at > MAX_BYTES + 1024) throw IOException("too large"); show(f.id, at, if (total > 0) total + (if (more) have else 0) else f.size) } }
                    }
                }
                val hash = java.security.MessageDigest.getInstance("SHA-256"); part.inputStream().use { i -> val b = ByteArray(64 * 1024); while (true) { val n = i.read(b); if (n < 0) break; hash.update(b, 0, n) } }
                if (!java.security.MessageDigest.isEqual(hash.digest(), Base64.decode(f.sha256, Base64.DEFAULT))) { part.delete(); throw ApiException(422, "file_damaged") }
                if (!part.renameTo(file(f))) throw IOException()
            }
        } catch (e: Exception) { if (e !is CancellationException) _failed.update { it + f.id }; throw e }
        finally { _progress.update { it - f.id }; _arrived.update { it + 1 }; one.unlock() }
    }
    private fun show(id: String, at: Long, of: Long) = _progress.update { it + (id to (at.toFloat() / maxOf(1, of)).coerceIn(0f, 1f)) }

    // ---------- opening ----------

    private fun secret(f: FileRef) = FileSecret(Base64.decode(f.key, Base64.DEFAULT), Base64.decode(f.iv, Base64.DEFAULT), Base64.decode(f.sha256, Base64.DEFAULT))
    /** Never written to storage in readable form. */
    suspend fun image(f: FileRef, max: Int): Bitmap? = withContext(Dispatchers.IO) {
        if (!has(f) || f.size > 40_000_000) return@withContext null
        val o = ByteArrayOutputStream(f.size.toInt().coerceAtLeast(1024)); if (!FileCipher.decrypt(file(f), secret(f), o)) return@withContext null
        try { sampled(o.toByteArray(), max) } catch (_: OutOfMemoryError) { null }
    }
    /** Lets the phone's own player read the encrypted file, decrypting only the part it asks for. */
    fun source(f: FileRef): MediaDataSource = EncryptedSource(file(f), secret(f))
    /** Another app needs a readable copy. It is erased the next time MEHAR CHAT starts. */
    suspend fun readable(f: FileRef): File = withContext(Dispatchers.IO) {
        val out = File(File(open, UUID.randomUUID().toString()).apply { mkdirs() }, f.name.ifBlank { "file" })
        val ok = out.outputStream().buffered().use { FileCipher.decrypt(file(f), secret(f), it) }
        if (!ok) { out.delete(); throw ApiException(422, "file_damaged") }
        out
    }
    suspend fun saveTo(f: FileRef, to: Uri) = withContext(Dispatchers.IO) { val r = readable(f); try { checkNotNull(c.contentResolver.openOutputStream(to)).use { o -> r.inputStream().use { it.copyTo(o) } } } finally { r.parentFile?.deleteRecursively() } }

    companion object {
        const val MAX_BYTES = 100L * 1048576
        val DOCUMENTS = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "rtf", "odt", "ods", "odp", "zip", "gif", "svg", "vcf", "json", "xml")
    }
}
data class Picked(val uri: Uri, val name: String, val mime: String, val size: Long)

private class EncryptedSource(file: File, private val s: FileSecret) : MediaDataSource() {
    private val f = RandomAccessFile(file, "r")
    override fun getSize() = f.length()
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int = synchronized(this) {
        if (position >= f.length()) return -1
        f.seek(position); val n = f.read(buffer, offset, size); if (n <= 0) return n
        FileCipher.openPart(s, position, buffer, offset, n); n
    }
    override fun close() = f.close()
}

/** Records to the app's private cache; [stop] hands over the file to be encrypted. */
class VoiceRecorder(private val c: Context, private val media: MediaFiles) {
    private var r: MediaRecorder? = null; private var f: File? = null; private var since = 0L; private val levels = ArrayList<Int>()
    val allowed get() = ContextCompat.checkSelfPermission(c, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val running get() = r != null
    val ms get() = if (running) SystemClock.elapsedRealtime() - since else 0

    /** False when the microphone is not available, for example during a call. */
    fun start(): Boolean {
        if (!allowed || running) return false
        val out = media.tempFile(".m4a")
        @Suppress("DEPRECATION") val m = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(c) else MediaRecorder()
        return try {
            m.setAudioSource(MediaRecorder.AudioSource.MIC); m.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4); m.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            m.setAudioSamplingRate(32_000); m.setAudioEncodingBitRate(48_000); m.setMaxDuration(MAX_MS); m.setOutputFile(out.path); m.prepare(); m.start()
            r = m; f = out; since = SystemClock.elapsedRealtime(); levels.clear(); true
        } catch (_: Exception) { m.release(); out.delete(); false }
    }
    /** Call about ten times a second; returns the loudness 0..31. */
    fun level(): Int { val a = try { r?.maxAmplitude ?: 0 } catch (_: RuntimeException) { 0 }; val v = (kotlin.math.sqrt(a / 32767.0) * 31).toInt().coerceIn(0, 31); if (running) levels += v; return v }
    class Take(val file: File, val ms: Long, val wave: List<Int>)
    /** Null when it was too short or broken. */
    fun stop(): Take? {
        val m = r ?: return null; val length = ms; val file = f!!; r = null; f = null
        val ok = try { m.stop(); true } catch (_: RuntimeException) { false }; m.release()
        if (!ok || length < 700) { file.delete(); return null }
        val n = levels.size; val wave = if (n == 0) List(48) { 2 } else List(48) { i -> levels.subList(i * n / 48, maxOf(i * n / 48 + 1, (i + 1) * n / 48).coerceAtMost(n)).maxOrNull() ?: 0 }
        return Take(file, minOf(length, MAX_MS.toLong()), wave)
    }
    fun cancel() { stop()?.file?.delete() }
    companion object { const val MAX_MS = 15 * 60_000 }
}

data class Playing(val id: String, val on: Boolean, val at: Long, val length: Long, val speed: Float)
/** One sound at a time, also when the person leaves the chat. */
class SoundPlayer(private val c: Context, private val scope: CoroutineScope) {
    private val _now = MutableStateFlow<Playing?>(null); val now: StateFlow<Playing?> = _now
    private var p: MediaPlayer? = null; private var tick: Job? = null; private var speed = 1f
    private val audio = c.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setOnAudioFocusChangeListener { if (it <= AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause() }.build()

    /** Called with the finished file id when a clip plays to the end — lets the chat auto-play the next voice note (WhatsApp style). */
    var onFinished: ((String) -> Unit)? = null

    // ---- Proximity: hold the phone to the ear → earpiece + screen off, like WhatsApp -----------------
    private val sensors = c.getSystemService(SensorManager::class.java)
    private val proximity = sensors?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    @Suppress("DEPRECATION")
    private val proxLock = try { c.getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "mehar:voice") } catch (_: Throwable) { null }
    private var near = false
    private val proxListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val n = e.values.isNotEmpty() && e.values[0] < (proximity?.maximumRange ?: 5f) && e.values[0] < 5f
            if (n != near) { near = n; routeAudio() }
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }
    private fun routeAudio() {
        val m = p ?: return
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                if (near) m.preferredDevice = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                else m.preferredDevice = null
            }
        } catch (_: Throwable) {}
    }
    private fun startProximity() {
        if (proximity == null) return
        try { sensors?.registerListener(proxListener, proximity, SensorManager.SENSOR_DELAY_NORMAL) } catch (_: Throwable) {}
        try { if (proxLock?.isHeld != true) proxLock?.acquire() } catch (_: Throwable) {}
    }
    private fun stopProximity() {
        try { sensors?.unregisterListener(proxListener) } catch (_: Throwable) {}
        try { if (proxLock?.isHeld == true) proxLock?.release() } catch (_: Throwable) {}
        near = false
        try { if (Build.VERSION.SDK_INT >= 28) p?.preferredDevice = null } catch (_: Throwable) {}
    }

    /** Call on the main thread. */
    fun toggle(id: String, source: () -> MediaDataSource): Boolean {
        val cur = _now.value
        if (cur?.id == id && p != null) { if (cur.on) pause() else resume(); return true }
        stop()
        val m = MediaPlayer()
        return try {
            m.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            m.setDataSource(source()); m.prepare(); m.setOnCompletionListener { finish() }; m.setOnErrorListener { _, _, _ -> stop(); true }
            p = m; _now.value = Playing(id, false, 0, m.duration.toLong(), speed); resume(); true
        } catch (_: Exception) { m.release(); _now.value = null; false }
    }
    private fun resume() { val m = p ?: return; audio.requestAudioFocus(focus); m.start(); if (speed != 1f) m.playbackParams = m.playbackParams.setSpeed(speed); update(true); startProximity(); routeAudio(); tick?.cancel(); tick = scope.launch(Dispatchers.Main) { while (isActive) { delay(100); update(p?.isPlaying == true) } } }
    fun pause() { p?.let { if (it.isPlaying) it.pause() }; tick?.cancel(); update(false); stopProximity(); audio.abandonAudioFocusRequest(focus) }
    fun seek(part: Float) { val m = p ?: return; m.seekTo((m.duration * part.coerceIn(0f, 1f)).toInt()); update(m.isPlaying) }
    fun nextSpeed() { speed = when (speed) { 1f -> 1.5f; 1.5f -> 2f; else -> 1f }; p?.let { if (it.isPlaying) it.playbackParams = it.playbackParams.setSpeed(speed) }; update(p?.isPlaying == true) }
    private fun finish() { tick?.cancel(); p?.seekTo(0); stopProximity(); audio.abandonAudioFocusRequest(focus); val id = _now.value?.id; _now.update { it?.copy(on = false, at = 0) }; id?.let { onFinished?.invoke(it) } }
    fun stop() { tick?.cancel(); p?.release(); p = null; _now.value = null; stopProximity(); audio.abandonAudioFocusRequest(focus) }
    private fun update(on: Boolean) { val m = p ?: return; _now.update { it?.copy(on = on, at = m.currentPosition.toLong(), speed = speed) } }
}

/** Asked for only while the person shares a place. Never in the background. Uses the phone's own location service. */
class PlaceFinder(private val c: Context) {
    val allowed get() = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION).any { ContextCompat.checkSelfPermission(c, it) == PackageManager.PERMISSION_GRANTED }
    @android.annotation.SuppressLint("MissingPermission")
    suspend fun now(): Location? {
        if (!allowed) return null
        val m = c.getSystemService(LocationManager::class.java); if (!LocationManagerCompat.isLocationEnabled(m)) throw MediaProblem("Location is switched off on this phone.")
        val ways = m.getProviders(true).filter { it != LocationManager.PASSIVE_PROVIDER }.sortedByDescending { it == "fused" || it == LocationManager.NETWORK_PROVIDER }
        for (w in ways) {
            val l = withTimeoutOrNull(12_000) { suspendCancellableCoroutine<Location?> { k -> val s = android.os.CancellationSignal(); k.invokeOnCancellation { s.cancel() }; LocationManagerCompat.getCurrentLocation(m, w, s, c.mainExecutor) { if (k.isActive) k.resume(it) } } }
            if (l != null) return l
        }
        return ways.mapNotNull { m.getLastKnownLocation(it) }.maxByOrNull { it.time }
    }
}
