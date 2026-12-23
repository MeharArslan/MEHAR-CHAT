package com.mehar.chat.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.net.Uri
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleStartEffect
import com.mehar.chat.core.*
import com.mehar.chat.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Black page used for everything that is looked at full screen. */
@Composable
private fun DarkPage(title: String, back: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = back)
    Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) { IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }; Text(title, Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.titleMedium); actions() }
            content()
        }
    }
}

// ---------- before sending ----------

/** Shows what was picked, takes a caption, and hands over encrypted files ready to send. */
@Composable
internal fun SendPreview(rt: ChatRuntime, first: List<Picked>, name: String, close: () -> Unit, send: (List<FileRef>, String) -> Unit) {
    val c = LocalContext.current; var list by remember { mutableStateOf(first) }; var at by remember { mutableIntStateOf(0) }; var caption by remember { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }; var problem by remember { mutableStateOf<String?>(null) }; val scope = rememberSafeScope(rt)
    val now = list.getOrNull(at) ?: list.firstOrNull()
    if (now == null) { LaunchedEffect(Unit) { close() }; return }
    DarkPage("Send to $name", { if (!busy) close() }) {
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            val b by produceState<ImageBitmap?>(null, now) { value = null; value = withContext(Dispatchers.IO) { runCatching { if (now.mime.startsWith("image/")) rt.media.decode(now.uri, 1600).asImageBitmap() else null }.getOrNull() } }
            when {
                now.mime.startsWith("video/") -> key(now) { Video({ it.setDataSource(c, now.uri) }, Modifier.fillMaxSize()) }
                b != null -> Image(b!!, "Preview", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                else -> Column(horizontalAlignment = Alignment.CenterHorizontally) { Icon(if (now.mime.startsWith("audio/")) MIcons.Music else if (now.mime.startsWith("image/")) MIcons.Photo else MIcons.Document, null, Modifier.size(72.dp)); Text(now.name, Modifier.padding(16.dp)); if (now.size > 0) Text(size(now.size)) }
            }
        }
        problem?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error) }
        if (list.size > 1) LazyRow(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(list) { i, p -> InputChip(i == at, { at = i }, { Text("${i + 1}") }, trailingIcon = { Icon(Icons.Filled.Close, "Remove", Modifier.size(18.dp).clickable(enabled = !busy) { list = list - p; at = at.coerceAtMost(maxOf(0, list.size - 1)) }) }) }
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextField(caption, { caption = it }, Modifier.weight(1f), placeholder = { Text("Add a caption") }, maxLines = 3, enabled = !busy, shape = RoundedCornerShape(26.dp), colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
            Spacer(Modifier.width(8.dp))
            FilledIconButton({ busy = true; problem = null; scope.launch { try { val out = list.map { rt.media.prepare(it) }; send(out, caption.trim()) } catch (e: MediaProblem) { problem = e.message } finally { busy = false } } }, Modifier.size(52.dp), enabled = !busy) {
                if (busy) CircularProgressIndicator(Modifier.size(24.dp)) else Icon(Icons.AutoMirrored.Filled.Send, "Send")
            }
        }
    }
}

// ---------- looking ----------

/** One finger moves, two fingers zoom, double tap toggles. */
@Composable
internal fun Zoomable(b: ImageBitmap, modifier: Modifier) {
    var zoom by remember { mutableFloatStateOf(1f) }; var move by remember { mutableStateOf(Offset.Zero) }; var box by remember { mutableStateOf(IntSize.Zero) }
    fun keep() { val x = box.width * (zoom - 1) / 2; val y = box.height * (zoom - 1) / 2; move = Offset(move.x.coerceIn(-x, x), move.y.coerceIn(-y, y)) }
    Image(b, "Photo", modifier.clipToBounds().onSizeChanged { box = it }
        .pointerInput(Unit) { detectTapGestures(onDoubleTap = { zoom = if (zoom > 1.2f) 1f else 2.5f; keep() }) }
        .pointerInput(Unit) { detectTransformGestures { _, pan, z, _ -> zoom = (zoom * z).coerceIn(1f, 6f); move += pan; keep() } }
        .graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = move.x; translationY = move.y }, contentScale = ContentScale.Fit)
}

/** The phone's own player on an encrypted file or a picked one. */
@Composable
internal fun Video(set: (MediaPlayer) -> Unit, modifier: Modifier) {
    val p = remember { MediaPlayer() }; var ready by remember { mutableStateOf(false) }; var on by remember { mutableStateOf(false) }; var at by remember { mutableIntStateOf(0) }; var ratio by remember { mutableFloatStateOf(1f) }; var bad by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        try { set(p); p.setOnPreparedListener { ready = true; if (it.videoHeight > 0) ratio = it.videoWidth.toFloat() / it.videoHeight; it.seekTo(1) }; p.setOnVideoSizeChangedListener { _, w, h -> if (h > 0) ratio = w.toFloat() / h }; p.setOnCompletionListener { on = false }; p.setOnErrorListener { _, what, extra -> android.util.Log.w("MEHAR", "video error $what $extra"); bad = true; true }; p.prepareAsync() } catch (e: Exception) { android.util.Log.w("MEHAR", "video error ${e.javaClass.name}"); bad = true }
        onDispose { p.release() }
    }
    LifecycleStartEffect(Unit) { onStopOrDispose { try { if (on) p.pause() } catch (_: IllegalStateException) {}; on = false } }
    LaunchedEffect(on) { while (on) { at = p.currentPosition; delay(200) } }
    if (bad) { Box(modifier, Alignment.Center) { Text("This video cannot be played on this phone.") }; return }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            AndroidView({ c -> SurfaceView(c).apply { holder.addCallback(object : SurfaceHolder.Callback { override fun surfaceCreated(h: SurfaceHolder) { runCatching { p.setDisplay(h) } }; override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, x: Int) {}; override fun surfaceDestroyed(h: SurfaceHolder) { runCatching { p.setDisplay(null) } } }) } }, Modifier.aspectRatio(ratio.coerceIn(.3f, 3.5f)))
            if (!ready) CircularProgressIndicator()
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ if (on) p.pause() else p.start(); on = !on }, enabled = ready) { Icon(if (on) MIcons.Pause else Icons.Filled.PlayArrow, if (on) "Pause" else "Play") }
            val length = if (ready) p.duration.coerceAtLeast(1) else 1
            Slider(at.toFloat() / length, { at = (it * length).toInt(); p.seekTo(at) }, Modifier.weight(1f), enabled = ready); Text(duration(at.toLong()) + " / " + duration(length.toLong()), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
internal fun MediaViewer(rt: ChatRuntime, m: Message, f: FileRef, close: () -> Unit) {
    val c = LocalContext.current; val scope = rememberSafeScope(rt); var problem by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(f.mime)) { to -> if (to != null) scope.launch { problem = attempt { rt.media.saveTo(f, to) } ?: "Saved" } }
    DarkPage(if (m.mine) "You, " + listTime(m.at) else listTime(m.at), close, {
        IconButton({ rt.appLock.expectReturn = true; save.launch(f.name) }) { Icon(MIcons.Download, "Save") }
        IconButton({ scope.launch { problem = attempt { openElsewhere(c, rt, f, true) } } }) { Icon(Icons.Filled.Share, "Share") }
    }) {
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            if (f.kind == FileKind.VIDEO) Video({ it.setDataSource(rt.media.source(f)) }, Modifier.fillMaxSize())
            else { val b by produceState<Pair<Boolean, ImageBitmap?>>(false to null) { value = true to rt.media.image(f, 2400)?.asImageBitmap() }; b.second?.let { Zoomable(it, Modifier.fillMaxSize()) } ?: if (b.first) Text("This photo cannot be opened.") else CircularProgressIndicator() }
        }
        problem?.let { Text(it, Modifier.padding(16.dp)) }; if (m.text.isNotEmpty()) Text(m.text, Modifier.padding(16.dp))
    }
}

/** Makes a readable copy for one other app. It is erased at the next start of MEHAR CHAT. */
internal suspend fun openElsewhere(c: Context, rt: ChatRuntime, f: FileRef, share: Boolean) {
    val uri = rt.media.shareUri(rt.media.readable(f)); rt.appLock.expectReturn = true
    val i = if (share) Intent(Intent.ACTION_SEND).setType(f.mime).putExtra(Intent.EXTRA_STREAM, uri) else Intent(Intent.ACTION_VIEW).setDataAndType(uri, f.mime)
    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).clipData = android.content.ClipData.newRawUri("", uri)
    try { c.startActivity(if (share) Intent.createChooser(i, "Share") else i) } catch (_: ActivityNotFoundException) { throw MediaProblem("No app on this phone can open this file.") }
}

/** Any person's photo, whole and zoomable. */
@Composable
internal fun PhotoViewer(rt: ChatRuntime, name: String, userId: String, avatar: String, close: () -> Unit) = DarkPage(name, close) {
    Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
        val b by produceState<Pair<Boolean, ImageBitmap?>>(false to null) { value = true to rt.photo(userId, avatar)?.let { f -> withContext(Dispatchers.IO) { android.graphics.BitmapFactory.decodeFile(f.path)?.asImageBitmap() } } }
        b.second?.let { Zoomable(it, Modifier.fillMaxSize()) } ?: if (b.first) Text("No connection. Try again.") else CircularProgressIndicator()
    }
}

/** A photo in a list. A tap shows it larger, another tap full screen. */
@Composable
internal fun PeekPhoto(rt: ChatRuntime?, name: String, userId: String, avatar: String?, write: () -> Unit) {
    var peek by remember { mutableStateOf(false) }; var full by remember { mutableStateOf(false) }
    Box(if (rt == null) Modifier else Modifier.clip(androidx.compose.foundation.shape.CircleShape).clickable(onClickLabel = "View photo") { peek = true }.semantics { contentDescription = "View photo" }) { PersonPhoto(rt, name, userId, avatar) }
    if (rt == null) return
    if (peek) Dialog({ peek = false }) {
        Surface(shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.width(280.dp)) {
                Box(Modifier.size(280.dp).clickable(enabled = avatar != null, onClickLabel = "Open full screen") { peek = false; full = true }.semantics { contentDescription = "Large photo" }) {
                    PersonPhoto(rt, name, userId, avatar, 280.dp, androidx.compose.ui.graphics.RectangleShape)
                    Text(name, Modifier.fillMaxWidth().background(Color.Black.copy(alpha = .35f)).padding(12.dp), color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                }
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                    if (avatar == null) Text("No profile photo", color = MaterialTheme.colorScheme.onSurfaceVariant) else TextButton({ peek = false; full = true }) { Text("Full screen") }
                    TextButton({ peek = false; write() }) { Text("Open chat") }
                }
            }
        }
    }
    if (full && avatar != null) Dialog({ full = false }, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) { PhotoViewer(rt, name, userId, avatar) { full = false } }
}

// ---------- profile photo ----------

/** Pinch, drag and a round frame. Works on a copy; the picture in the gallery is never changed. */
@Composable
internal fun CropPhoto(rt: ChatRuntime, uri: Uri, close: () -> Unit) {
    var picture by remember { mutableStateOf<Bitmap?>(null) }; var problem by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }; val scope = rememberSafeScope(rt)
    var zoom by remember { mutableFloatStateOf(1f) }; var move by remember { mutableStateOf(Offset.Zero) }; var box by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(uri) { withContext(Dispatchers.IO) { try { picture = rt.media.decode(uri, 2048) } catch (_: Exception) { problem = "This picture cannot be opened. Choose a JPEG, PNG or WebP photo." } catch (_: OutOfMemoryError) { problem = "This picture is too large for this phone." } } }
    val b = picture; val frame = minOf(box.width, box.height) * .9f
    /** Screen pixels per picture pixel; at zoom 1 the short side fills the frame. */
    fun scale() = if (b == null || frame == 0f) 1f else frame / minOf(b.width, b.height) * zoom
    fun keep() { if (b != null) { val s = scale(); val x = (b.width * s - frame) / 2; val y = (b.height * s - frame) / 2; move = Offset(move.x.coerceIn(-x, x), move.y.coerceIn(-y, y)) } }
    DarkPage("Move and zoom", { if (!busy) close() }) {
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().onSizeChanged { box = it }.pointerInput(b) { detectTransformGestures { _, pan, z, _ -> if (!busy) { val old = zoom; zoom = (zoom * z).coerceIn(1f, 6f); move = move * (zoom / old) + pan; keep() } } }, Alignment.Center) {
            if (b == null) { if (problem == null) CircularProgressIndicator() } else {
                val image = remember(b) { b.asImageBitmap() }
                Canvas(Modifier.fillMaxSize()) {
                    val s = scale(); val w = b.width * s; val h = b.height * s
                    drawImage(image, dstOffset = androidx.compose.ui.unit.IntOffset((size.width / 2 + move.x - w / 2).toInt(), (size.height / 2 + move.y - h / 2).toInt()), dstSize = IntSize(w.toInt(), h.toInt()), filterQuality = FilterQuality.Medium)
                    val hole = Path().apply { fillType = PathFillType.EvenOdd; addRect(Rect(Offset.Zero, size)); addOval(Rect(center, frame / 2)) }
                    drawPath(hole, Color.Black.copy(alpha = .6f)); drawCircle(Color.White, frame / 2, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        problem?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
        Row(Modifier.fillMaxWidth().padding(16.dp), Arrangement.SpaceBetween) {
            TextButton(close, enabled = !busy) { Text("Cancel", color = Color.White) }
            Button({
                val src = b ?: return@Button; val s = scale(); busy = true; problem = null
                scope.launch {
                    problem = attempt {
                        val jpeg = withContext(Dispatchers.Default) {
                            val side = (frame / s).toInt().coerceIn(1, minOf(src.width, src.height)); val left = (src.width / 2f - move.x / s - side / 2f).toInt().coerceIn(0, src.width - side); val top = (src.height / 2f - move.y / s - side / 2f).toInt().coerceIn(0, src.height - side)
                            val cut = Bitmap.createBitmap(src, left, top, side, side); val out = Bitmap.createScaledBitmap(cut, minOf(side, 1024), minOf(side, 1024), true)
                            ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
                        }
                        rt.setPhoto(jpeg)
                    }
                    busy = false; if (problem == null) close()
                }
            }, enabled = b != null && !busy) { Text(if (busy) "Saving…" else "Save") }
        }
    }
}
