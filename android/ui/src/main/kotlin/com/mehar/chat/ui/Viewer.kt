package com.mehar.chat.ui

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.Build
import android.view.Surface as VideoSurface
import android.view.TextureView
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mehar.chat.core.*
import com.mehar.chat.data.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/** One video being looked at. Starts by itself as soon as it is ready. Used on the main thread only. */
private class Film(c: Context) {
    val player = MediaPlayer()
    var ready by mutableStateOf(false); private set
    var on by mutableStateOf(false); private set
    var at by mutableIntStateOf(0)
    var length by mutableIntStateOf(1); private set
    var ratio by mutableFloatStateOf(0f); private set
    var bad by mutableStateOf(false); private set
    var speed by mutableFloatStateOf(1f); private set
    private var wanted = true; private var closed = false
    private val sound = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
    private val audio = c.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(sound).setOnAudioFocusChangeListener { if (it <= AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause() }.build()

    fun open(source: () -> MediaDataSource) = safely {
        player.setAudioAttributes(sound); player.setDataSource(source())
        player.setOnPreparedListener { length = it.duration.coerceAtLeast(1); size(it.videoWidth, it.videoHeight); ready = true; if (wanted) play() else safely { it.seekTo(1) } }
        player.setOnVideoSizeChangedListener { _, w, h -> size(w, h) }
        player.setOnCompletionListener { on = false; wanted = false; at = 0; safely { player.seekTo(1) }; audio.abandonAudioFocusRequest(focus) }
        player.setOnErrorListener { _, what, extra -> android.util.Log.w("MEHAR", "video error $what $extra"); on = false; bad = true; true }
        player.prepareAsync()
    }
    private fun size(w: Int, h: Int) { if (w > 0 && h > 0) ratio = w.toFloat() / h }
    fun play() { wanted = true; if (ready && !closed && !bad) safely { audio.requestAudioFocus(focus); player.start(); if (speed != 1f) player.playbackParams = player.playbackParams.setSpeed(speed); on = true } }
    fun pause() { wanted = false; if (on && !closed) safely { player.pause() }; on = false; audio.abandonAudioFocusRequest(focus) }
    fun seek(part: Float) { if (ready && !closed) safely { at = (length * part.coerceIn(0f, 1f)).toInt(); player.seekTo(at) } }
    fun nextSpeed() { speed = when (speed) { 1f -> 1.5f; 1.5f -> 2f; else -> 1f }; if (on) safely { player.playbackParams = player.playbackParams.setSpeed(speed) } }
    fun look() { if (on && !closed) safely { at = player.currentPosition } }
    fun close() { closed = true; on = false; audio.abandonAudioFocusRequest(focus); player.release() }
    private inline fun safely(run: () -> Unit) { try { run() } catch (e: Exception) { android.util.Log.w("MEHAR", "video ${e.javaClass.name}"); on = false; if (!ready) bad = true } }
}

/** Thin line with a dot; a tap or a drag moves it. */
@Composable
internal fun SeekLine(part: Float, modifier: Modifier, seek: (Float) -> Unit) {
    val go by rememberUpdatedState(seek); val green = Color(0xFF25C26E)
    Canvas(modifier.height(40.dp).semantics { contentDescription = "Position" }.pointerInput(Unit) { detectTapGestures { go(it.x / size.width) } }.pointerInput(Unit) { detectHorizontalDragGestures { c, _ -> c.consume(); go((c.position.x / size.width).coerceIn(0f, 1f)) } }) {
        val y = size.height / 2; val r = 7.dp.toPx(); val x = r + (size.width - 2 * r) * part.coerceIn(0f, 1f)
        drawLine(Color.White.copy(alpha = .85f), Offset(r, y), Offset(size.width - r, y), 3.dp.toPx(), StrokeCap.Round); drawLine(green, Offset(r, y), Offset(x, y), 3.dp.toPx(), StrokeCap.Round); drawCircle(green, r, Offset(x, y))
    }
}

/**
 * Photos and videos of the chat over the whole screen: swipe for the next one, videos start by themselves, and everything except the picture
 * goes away after some seconds. A tap brings it back.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MediaViewer(rt: ChatRuntime, chatId: String, name: String, me: String, canReply: Boolean, first: Message, file: FileRef, jump: (String) -> Unit, forward: (Message) -> Unit, close: () -> Unit) {
    BackHandler(onBack = close)
    val pages by produceState<List<Pair<Message, FileRef>>?>(null) {
        val all = rt.pictures(first).flatMap { m -> m.files.filter { it.kind == FileKind.IMAGE || it.kind == FileKind.VIDEO }.map { m to it } }
        value = if (all.any { (m, f) -> m.id == first.id && f.id == file.id }) all else listOf(first to file)
    }
    val list = pages
    if (list == null) { Box(Modifier.fillMaxSize().background(Color.Black)); return }
    val pager = rememberPagerState(list.indexOfFirst { (m, f) -> m.id == first.id && f.id == file.id }) { list.size }
    val (m, f) = list[pager.currentPage.coerceIn(0, list.size - 1)]
    val c = LocalContext.current; val scope = rememberSafeScope(rt); val focus = LocalFocusManager.current
    var bars by remember { mutableStateOf(true) }; var film by remember { mutableStateOf<Film?>(null) }; var draft by remember { mutableStateOf("") }; var writing by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }; var sheet by remember { mutableStateOf(false) }; var touched by remember { mutableIntStateOf(0) }; var note by remember { mutableStateOf<String?>(null) }
    fun act(done: String?, run: suspend () -> Unit) { scope.launch { note = attempt(run) ?: done } }
    LaunchedEffect(note) { if (note != null) { delay(2_500); note = null } }
    LaunchedEffect(Unit) { rt.player.pause() }

    // The phone's own bars come and go together with ours.
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        val w = window ?: return@DisposableEffect onDispose {}
        val k = WindowCompat.getInsetsController(w, w.decorView); val status = k.isAppearanceLightStatusBars; val nav = k.isAppearanceLightNavigationBars
        k.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; k.isAppearanceLightStatusBars = false; k.isAppearanceLightNavigationBars = false
        // The picture must not jump when the status bar goes: use the space beside the camera hole all the time.
        val cutout = if (Build.VERSION.SDK_INT >= 28) w.attributes.layoutInDisplayCutoutMode else 0
        if (Build.VERSION.SDK_INT >= 28) w.attributes = w.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        onDispose {
            k.show(WindowInsetsCompat.Type.systemBars()); k.isAppearanceLightStatusBars = status; k.isAppearanceLightNavigationBars = nav
            if (Build.VERSION.SDK_INT >= 28) w.attributes = w.attributes.apply { layoutInDisplayCutoutMode = cutout }
        }
    }
    LaunchedEffect(bars, window) { window?.let { w -> WindowCompat.getInsetsController(w, w.decorView).run { if (bars) show(WindowInsetsCompat.Type.systemBars()) else hide(WindowInsetsCompat.Type.systemBars()) } } }
    val playing = film?.on == true; val busy = writing || draft.isNotEmpty() || menu || sheet
    LaunchedEffect(bars, playing, busy, pager.settledPage, touched) {
        // A person who listens to the screen needs the buttons to stay.
        if (bars && !busy && (playing || f.kind == FileKind.IMAGE) && !c.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled) { delay(3_500); bars = false }
    }
    LaunchedEffect(film, playing) { while (playing) { film?.look(); delay(200) } }
    LaunchedEffect(pager.settledPage) { draft = ""; focus.clearFocus() }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(f.mime)) { to -> if (to != null) act("Saved") { rt.media.saveTo(f, to) } }
    Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
        Box(Modifier.fillMaxSize()) {
            HorizontalPager(pager, Modifier.fillMaxSize(), key = { i -> list[i].first.id + list[i].second.id }, pageSpacing = 12.dp) { i ->
                Looked(rt, list[i].second, pager.settledPage == i, { bars = !bars }) { new, old -> if (new != null || film === old) film = new }
            }
            AnimatedVisibility(bars, Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
                Row(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = .5f)).statusBarsPadding().height(60.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    Column(Modifier.weight(1f)) { Text(if (m.mine) "You" else name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium); Text(dayLabel(dayOf(m.at)) + ", " + clock(m.at), maxLines = 1, style = MaterialTheme.typography.bodySmall) }
                    if (!f.local) {
                        IconButton({ rt.appLock.expectReturn = true; film?.pause(); save.launch(f.name) }) { Icon(MIcons.Download, "Save") }
                        IconButton({ forward(m) }) { Icon(MIcons.Forward, "Forward") }
                    }
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Share") }, { menu = false; film?.pause(); act(null) { openElsewhere(c, rt, f, true) } })
                            DropdownMenuItem({ Text("Show in chat") }, { menu = false; jump(m.id) })
                        }
                    }
                }
            }
            film?.let { v -> if (!v.bad && v.ready) AnimatedVisibility(bars || !v.on, Modifier.align(Alignment.Center), enter = fadeIn(), exit = fadeOut()) {
                Box(Modifier.size(70.dp).clip(CircleShape).background(Color.Black.copy(alpha = .5f)).clickable { touched++; if (v.on) { v.pause(); bars = true } else v.play() }, Alignment.Center) { Icon(if (v.on) MIcons.Pause else Icons.Filled.PlayArrow, if (v.on) "Pause" else "Play", Modifier.size(42.dp)) }
            } }
            AnimatedVisibility(bars, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
                Column(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = .5f)).navigationBarsPadding().imePadding().padding(top = 6.dp)) {
                    note?.let { Text(it, Modifier.padding(20.dp, 4.dp), style = MaterialTheme.typography.bodyMedium) }
                    if (m.text.isNotEmpty()) Text(m.text, Modifier.padding(20.dp, 6.dp), maxLines = 4, overflow = TextOverflow.Ellipsis)
                    film?.let { v -> if (v.ready && !v.bad) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(duration(v.at.toLong()), style = MaterialTheme.typography.labelLarge); SeekLine(v.at.toFloat() / v.length, Modifier.weight(1f).padding(horizontal = 10.dp)) { touched++; v.seek(it) }
                        Text(duration(v.length.toLong()), style = MaterialTheme.typography.labelLarge)
                        TextButton({ touched++; v.nextSpeed() }, contentPadding = PaddingValues(start = 10.dp, end = 0.dp)) { Text(String.format(Locale.US, "%.1fx", v.speed), color = Color.White, fontWeight = FontWeight.SemiBold) }
                    } }
                    if (canReply && m.seq != null) {
                        fun send() { val t = draft.trim(); if (t.isNotEmpty()) { draft = ""; focus.clearFocus(); act("Reply sent") { rt.send(chatId, t, m.id) } } }
                        fun react(e: String) { touched++; act(null) { val now = rt.message(m.id)?.reactions?.get(me); rt.react(m.id, if (now == e) "" else e); note = if (now == e) "Reaction removed" else "You reacted $e" } }
                        TextField(draft, { draft = it }, Modifier.fillMaxWidth().padding(12.dp, 6.dp, 12.dp, 10.dp).onFocusChanged { writing = it.isFocused }, placeholder = { Text("Reply") }, maxLines = 4, shape = RoundedCornerShape(28.dp),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions { send() },
                            trailingIcon = {
                                if (draft.isNotBlank()) IconButton(::send) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
                                else Row(Modifier.padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    for (e in listOf("❤️", "👍")) Box(Modifier.size(44.dp).clip(CircleShape).clickable(onClickLabel = "React") { react(e) }, Alignment.Center) { Text(e, fontSize = 25.sp) }
                                    IconButton({ focus.clearFocus(); sheet = true }) { Icon(MIcons.Emoji, "More emoji") }
                                }
                            },
                            colors = TextFieldDefaults.colors(focusedContainerColor = BAR, unfocusedContainerColor = BAR, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                                cursorColor = Color.White, focusedPlaceholderColor = DIM, unfocusedPlaceholderColor = DIM, focusedTrailingIconColor = Color.White, unfocusedTrailingIconColor = Color.White))
                        if (sheet) ModalBottomSheet({ sheet = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) { EmojiPicker(Modifier.fillMaxWidth().fillMaxHeight(.7f).navigationBarsPadding()) { e -> sheet = false; react(e) } }
                    }
                }
            }
        }
    }
}
private val BAR = Color(0xFF1F2A2E); private val DIM = Color(0xFF93A1A8)

/** One page. The film exists only while its page is the one being looked at. */
@Composable
private fun Looked(rt: ChatRuntime, f: FileRef, current: Boolean, toggle: () -> Unit, film: (Film?, Film?) -> Unit) {
    val arrived by rt.media.arrived.collectAsStateWithLifecycle(); val here = remember(f.id, arrived) { rt.media.has(f) }; val tap by rememberUpdatedState(toggle)
    val shape = if (f.width > 0 && f.height > 0) f.width.toFloat() / f.height else 1f
    @Composable fun soft() { f.thumb?.let { Thumb(it, Modifier.aspectRatio(shape)) } }
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { tap() } }, Alignment.Center) {
        if (!here) {
            var problem by remember { mutableStateOf<String?>(null) }; var again by remember { mutableIntStateOf(0) }; val moving by rt.media.progress.collectAsStateWithLifecycle()
            LaunchedEffect(current, again) { if (current && !f.local) { problem = null; problem = rt.load(f) } }
            soft()
            if (problem != null) Column(Modifier.clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = .6f)).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) { Text(problem!!); TextButton({ again++ }) { Text("Try again", color = Color.White) } }
            else moving[f.id]?.let { p -> CircularProgressIndicator({ p }, color = Color.White) } ?: CircularProgressIndicator(color = Color.White)
        } else if (f.kind == FileKind.IMAGE) {
            val b by produceState<Pair<Boolean, ImageBitmap?>>(false to null) { value = true to rt.media.image(f, 2400)?.asImageBitmap() }
            b.second?.let { Zoomable(it, Modifier.fillMaxSize()) { tap() } } ?: if (b.first) Text("This photo cannot be opened.") else soft()
        } else if (!current) { soft() }
        else {
            val c = LocalContext.current; val v = remember { Film(c.applicationContext) }
            DisposableEffect(v) { film(v, null); v.open { rt.media.source(f) }; onDispose { v.close(); film(null, v) } }
            LifecycleStartEffect(v) { onStopOrDispose { v.pause() } }
            if (v.bad) Text("This video cannot be played on this phone.")
            else {
                if (!v.ready) soft()
                AndroidView({ x -> TextureView(x).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        private var s: VideoSurface? = null
                        override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) { s = VideoSurface(t); runCatching { v.player.setSurface(s) } }
                        override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) {}
                        override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean { runCatching { v.player.setSurface(null) }; s?.release(); s = null; return true }
                        override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}
                    }
                } }, Modifier.aspectRatio(if (v.ratio > 0f) v.ratio else shape).semantics { contentDescription = if (v.on) "Video playing" else "Video stopped" }, update = { it.keepScreenOn = v.on })
                if (!v.ready) CircularProgressIndicator(color = Color.White)
            }
        }
    }
}
