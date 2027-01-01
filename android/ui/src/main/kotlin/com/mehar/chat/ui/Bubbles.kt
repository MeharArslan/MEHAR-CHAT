package com.mehar.chat.ui

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemKey
import com.mehar.chat.core.*
import com.mehar.chat.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a message can do on screen. All optional, so the performance test can show the same list without an app behind it. */
internal class BubbleActions(
    val rt: ChatRuntime? = null, val peer: String = "", val me: String = "",
    val open: (Message, FileRef) -> Unit = { _, _ -> }, val load: (FileRef) -> Unit = {}, val place: (Place) -> Unit = {},
    val reply: (Message) -> Unit = {}, val jump: (String) -> Unit = {}, val reactions: (Message) -> Unit = {}, val tap: ((Message) -> Boolean) = { false },
    val forward: (Message) -> Unit = {}, val selecting: () -> Boolean = { false }, val face: @Composable (Boolean) -> Unit = {}, val bounds: (androidx.compose.ui.geometry.Rect) -> Unit = {},
)

/** Also used by the performance test, so what is measured is what ships. */
@Composable
fun MessageList(rows: LazyPagingItems<MessageRow>, state: LazyListState, modifier: Modifier = Modifier, onPick: (Message) -> Unit) = Messages(rows, state, modifier, BubbleActions(), null, 0, emptySet(), null, onPick)

@Composable
internal fun Messages(rows: LazyPagingItems<MessageRow>, state: LazyListState, modifier: Modifier, act: BubbleActions, unreadAfter: Long?, unreadCount: Int, marked: Set<String>, flash: String?, onPick: (Message) -> Unit) =
    LazyColumn(modifier.fillMaxSize(), state, reverseLayout = true, contentPadding = PaddingValues(vertical = 8.dp)) {
        items(rows.itemCount, key = rows.itemKey { it.row }, contentType = { "m" }) { i ->
            val r = rows[i] ?: return@items
            val older = if (i + 1 < rows.itemCount) rows.peek(i + 1) else null
            val m = remember(r) { r.toCore() }; val day = remember(r.at) { dayOf(r.at) }
            Column {
                if (older == null || dayOf(older.at) != day) DayChip(dayLabel(day))
                if (unreadAfter != null && !m.mine && (m.seq ?: 0) > unreadAfter && (older == null || (older.seq ?: 0) <= unreadAfter)) UnreadLine(unreadCount)
                Bubble(m, act, m.id == flash, m.id in marked, marked.size == 1, onPick)
            }
        }
    }

@Composable
private fun DayChip(label: String) = Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), Alignment.Center) {
    Text(label, Modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
@Composable
private fun UnreadLine(n: Int) = Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh), Alignment.Center) {
    Text(if (n == 1) "1 unread message" else "$n unread messages", Modifier.padding(6.dp), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bubble(m: Message, act: BubbleActions, flash: Boolean, chosen: Boolean, only: Boolean, onPick: (Message) -> Unit) {
    val colors = LocalChatColors.current; val slide = remember { Animatable(0f) }; val scope = rememberCoroutineScope(); val haptic = LocalHapticFeedback.current
    val canReply = act.rt != null && !m.deleted && m.seq != null
    val latest by rememberUpdatedState(m); val pickNow by rememberUpdatedState(onPick)
    val light by androidx.compose.animation.animateColorAsState(MaterialTheme.colorScheme.primary.copy(alpha = if (flash || chosen) .28f else 0f), androidx.compose.animation.core.tween(if (flash || chosen) 90 else 350), label = "flash")
    Row(
        Modifier.fillMaxWidth().then(if (chosen && only) Modifier.onGloballyPositioned { act.bounds(it.boundsInRoot()) } else Modifier).background(light).pressAnywhere(m.id, act.selecting, { haptic.performHapticFeedback(HapticFeedbackType.LongPress); pickNow(latest) }) { act.tap(latest) }.padding(horizontal = 10.dp, vertical = 1.5.dp).then(if (!canReply) Modifier else Modifier.pointerInput(m.id) {
            val far = 64.dp.toPx(); var armed = false
            detectHorizontalDragGestures(onDragStart = { armed = false }, onDragCancel = { scope.launch { slide.animateTo(0f) } }, onDragEnd = { if (slide.value >= far) act.reply(latest); scope.launch { slide.animateTo(0f) } }) { change, dx ->
                val to = (slide.value + dx).coerceIn(0f, far * 1.3f); if (to > 0) change.consume()
                if (to >= far && !armed) { armed = true; haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
                scope.launch { slide.snapTo(to) }
            }
        }).graphicsLayer { translationX = slide.value }, if (m.mine) Arrangement.End else Arrangement.Start, Alignment.CenterVertically) {
        val quiet = m.deleted || m.unreadable; val media = !quiet && act.rt != null && m.files.any { it.kind == FileKind.IMAGE || it.kind == FileKind.VIDEO }
        val sound = !quiet && act.rt != null && m.files.size == 1 && (m.files[0].kind == FileKind.VOICE || m.files[0].kind == FileKind.AUDIO)
        @Composable fun quick() { if (media && m.seq != null && m.files.none { it.local } && !act.selecting()) Box(Modifier.padding(horizontal = 8.dp).size(34.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable { act.forward(m) }, Alignment.Center) { Icon(MIcons.Forward, "Quick forward", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) } }
        if (m.mine) quick()
        Column(horizontalAlignment = if (m.mine) Alignment.End else Alignment.Start) {
            Column(
                Modifier.widthIn(max = 300.dp).width(IntrinsicSize.Max).clip(RoundedCornerShape(16.dp, 16.dp, if (m.mine) 4.dp else 16.dp, if (m.mine) 16.dp else 4.dp)).background(if (m.mine) colors.mine else colors.theirs)
                    .then(if (m.state == MessageState.FAILED) Modifier.clickable { onPick(m) } else Modifier).padding(if (media) PaddingValues(3.dp) else PaddingValues(horizontal = 9.dp, vertical = 6.dp)),
            ) {
                if (m.forwarded && !quiet) Row(Modifier.padding(if (media) 6.dp else 0.dp, 2.dp), verticalAlignment = Alignment.CenterVertically) { Icon(MIcons.Forward, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant); Text(" Forwarded", style = MaterialTheme.typography.labelMedium, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (m.replyTo != null && act.rt != null && !quiet) Quote(act.rt, m.replyTo!!, act.peer) { act.jump(m.replyTo!!) }
                val body = if (!quiet) m.text else if (m.deleted) (if (m.mine) "You deleted this message" else "This message was deleted") else preview(m)
                val time = (if (m.edited && !m.deleted) "edited  " else "") + clock(m.at); val ticks = m.mine && !m.deleted
                @Composable fun foot(at: Modifier, ink: Color = MaterialTheme.colorScheme.onSurfaceVariant) = Row(at, verticalAlignment = Alignment.CenterVertically) {
                    Text(time, style = MaterialTheme.typography.labelSmall, maxLines = 1, color = ink)
                    if (ticks) { Spacer(Modifier.width(4.dp)); Ticks(m.state) }
                }
                if (!quiet && act.rt != null) {
                    if (media) for (f in m.files) Box {
                        Attachment(act.rt, m, f, act)
                        // Nothing written below: the time lies on the picture, on a soft shadow.
                        if (body.isEmpty() && f == m.files.last()) Box(Modifier.align(Alignment.BottomEnd).fillMaxWidth().clip(RoundedCornerShape(bottomStart = 13.dp, bottomEnd = 13.dp)).background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .5f)))).padding(8.dp, 14.dp, 8.dp, 5.dp)) { foot(Modifier.align(Alignment.CenterEnd), Color.White) }
                    } else if (sound) Sound(act.rt, m, m.files[0], act, { act.load(m.files[0]) }) { foot(Modifier) }
                    else for (f in m.files) Attachment(act.rt, m, f, act)
                    m.place?.let { PlaceCard(it) { act.place(it) } }
                }
                val style = MaterialTheme.typography.bodyLarge.let { val k = (act.rt?.textScale ?: 1f) * if (!quiet && m.files.isEmpty() && onlyEmoji(m.text)) 2.1f else 1f; it.copy(fontSize = it.fontSize * k, lineHeight = it.lineHeight * k) }
                val ink = if (quiet) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface; val slant = if (quiet) FontStyle.Italic else null
                // The time sits at the end of the last line when it fits. Urdu and Arabic end on the left, where that would cover text.
                val rightToLeft = remember(body) { body.any { val d = Character.getDirectionality(it); d == Character.DIRECTIONALITY_RIGHT_TO_LEFT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC } }
                val side = if (media) 7.dp else 2.dp
                if (body.isEmpty() && (media || sound)) Unit
                else if (body.isEmpty() || rightToLeft) { if (body.isNotEmpty()) Text(body, Modifier.padding(horizontal = side), style = style, fontStyle = slant, color = ink); foot(Modifier.align(Alignment.End).padding(horizontal = side)) }
                else Box(Modifier.fillMaxWidth().padding(top = if (media) 3.dp else 0.dp, bottom = if (media) 3.dp else 0.dp)) {
                    val room = with(LocalDensity.current) { (time.length * 6.4f + 8).sp.toPx().plus(if (ticks) 24.dp.toPx() else 0f).toSp() }
                    Text(buildAnnotatedString { append(body); appendInlineContent("time", " ") }, Modifier.padding(horizontal = side), style = style, fontStyle = slant, color = ink, inlineContent = mapOf("time" to InlineTextContent(Placeholder(room, 12.sp, PlaceholderVerticalAlign.TextBottom)) {}))
                    foot(Modifier.align(Alignment.BottomEnd).padding(end = if (media) 6.dp else 0.dp))
                }
            }
            if (m.reactions.isNotEmpty()) Row(Modifier.padding(horizontal = 6.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(onClickLabel = "Who reacted") { act.reactions(m) }.padding(horizontal = 8.dp, vertical = 2.dp)) {
                m.reactions.values.groupingBy { it }.eachCount().forEach { (e, n) -> Text(if (n > 1) "$e $n" else e); Spacer(Modifier.width(2.dp)) }
            }
        }
        if (!m.mine) quick()
    }
}

/** One to three emoji and nothing else are shown large. */
private fun onlyEmoji(t: String): Boolean {
    if (t.isEmpty() || t.length > 40 || t.any { it.isLetterOrDigit() || it.isWhitespace() || it.code < 0x2000 && it.code != 0x200d }) return false
    val b = android.icu.text.BreakIterator.getCharacterInstance(); b.setText(t); var n = 0; while (b.next() != android.icu.text.BreakIterator.DONE) n++
    return n <= 3
}

/**
 * Press and hold anywhere on the row, also on a picture, a voice message or the empty space beside the bubble. This looks at the finger before
 * the things inside do, so none of them can swallow the press. While messages are being selected, a tap anywhere on the row adds or removes it.
 */
private fun Modifier.pressAnywhere(key: Any, selecting: () -> Boolean, long: () -> Unit, tap: () -> Unit): Modifier = semantics { onLongClick("Select") { long(); true } }.pointerInput(key) {
    awaitEachGesture {
        val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial); val start = first.position; val slop = viewConfiguration.touchSlop * 1.25f; val choosing = selecting()
        // true = lifted, false = moved or taken over, null = still holding
        val end = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            var r: Boolean? = null
            while (r == null) {
                val e = awaitPointerEvent(PointerEventPass.Initial); val p = e.changes.firstOrNull { it.id == first.id }
                r = when { p == null || e.changes.size > 1 -> false; !p.pressed -> { if (choosing) p.consume(); true }; (p.position - start).getDistance() > slop -> false; else -> null }
            }
            r
        }
        if (end == null) {
            if (choosing) tap() else long()
            do { val e = awaitPointerEvent(PointerEventPass.Initial); e.changes.forEach { it.consume() } } while (e.changes.any { it.pressed })
        } else if (end && choosing) tap()
    }
}

/** The quoted message is looked up on this phone, so it also shows when it was changed or deleted. */
@Composable
private fun Quote(rt: ChatRuntime, id: String, peer: String, go: () -> Unit) {
    val q by produceState<Message?>(null, id) { value = rt.message(id) }
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp).height(IntrinsicSize.Min).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = .07f)).clickable(onClickLabel = "Go to message", onClick = go)) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
        QuoteText(q, peer, Modifier.weight(1f).padding(8.dp, 4.dp)); q?.files?.firstOrNull()?.thumb?.let { Thumb(it, Modifier.size(44.dp)) }
    }
}
@Composable
internal fun QuoteText(q: Message?, peer: String, modifier: Modifier) = Column(modifier) {
    Text(if (q == null) "Message" else if (q.mine) "You" else peer, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary, maxLines = 1)
    Text(q?.let(::preview) ?: "Not on this phone", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private val thumbs = android.util.LruCache<String, ImageBitmap>(150)
@Composable
internal fun Thumb(data: String, modifier: Modifier) {
    val b = remember(data) { thumbs.get(data) ?: runCatching { Base64.decode(data, Base64.DEFAULT).let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap() }.getOrNull()?.also { thumbs.put(data, it) } }
    if (b != null) Image(b, null, modifier, contentScale = ContentScale.Crop) else Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest))
}
private val pictures = object : android.util.LruCache<String, ImageBitmap>(48 * 1024) { override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height / 256 }

/** Progress while moving, the action while waiting, nothing when it is here. */
@Composable
private fun Transfer(rt: ChatRuntime, m: Message, f: FileRef, here: Boolean, dark: Boolean, load: () -> Unit) {
    val p by rt.media.progress.collectAsStateWithLifecycle(); val failed by rt.media.failed.collectAsStateWithLifecycle(); val now = p[f.id]; val ink = if (dark) Color.White else MaterialTheme.colorScheme.primary
    val back = if (dark) Color.Black.copy(alpha = .5f) else Color.Transparent
    if (now != null) Box(Modifier.size(46.dp).clip(CircleShape).background(back).semantics { contentDescription = "${(now * 100).toInt()} percent" }, Alignment.Center) { CircularProgressIndicator({ now }, Modifier.size(38.dp), color = ink, trackColor = ink.copy(alpha = .25f)); Text("${(now * 100).toInt()}", style = MaterialTheme.typography.labelSmall, color = ink) }
    else if (!here && !f.local) Box(Modifier.size(46.dp).clip(CircleShape).background(back).clickable(onClickLabel = if (f.id in failed) "Try again" else "Download", onClick = load), Alignment.Center) { Icon(if (f.id in failed) Icons.Filled.Refresh else MIcons.Download, if (f.id in failed) "Try again" else "Download", tint = ink) }
    else if (f.local && m.state == MessageState.PENDING) Box(Modifier.size(46.dp).clip(CircleShape).background(back), Alignment.Center) { CircularProgressIndicator(Modifier.size(34.dp), color = ink) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Attachment(rt: ChatRuntime, m: Message, f: FileRef, act: BubbleActions) {
    val moving by rt.media.progress.collectAsStateWithLifecycle(); val arrived by rt.media.arrived.collectAsStateWithLifecycle(); val here = remember(f.id, arrived) { rt.media.has(f) }
    LaunchedEffect(f.id) { rt.autoLoad(f) }
    when (f.kind) {
        FileKind.IMAGE, FileKind.VIDEO -> {
            val ratio = if (f.width > 0 && f.height > 0) (f.width.toFloat() / f.height).coerceIn(.6f, 1.8f) else 1.3f
            Box(Modifier.width(270.dp).aspectRatio(ratio).clip(RoundedCornerShape(13.dp)).semantics { contentDescription = if (f.kind == FileKind.VIDEO) "Video" else "Photo" }.clickable { if (here) act.open(m, f) else act.load(f) }, Alignment.Center) {
                f.thumb?.let { Thumb(it, Modifier.fillMaxSize()) } ?: Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHighest))
                if (f.kind == FileKind.IMAGE && here) { val b by produceState(pictures.get(f.id), f.id) { if (value == null) value = rt.media.image(f, 900)?.asImageBitmap()?.also { pictures.put(f.id, it) } }; b?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }
                if (f.kind == FileKind.VIDEO && here && f.id !in moving) Box(Modifier.size(50.dp).clip(CircleShape).background(Color.Black.copy(alpha = .5f)), Alignment.Center) { Icon(Icons.Filled.PlayArrow, "Play video", tint = Color.White) }
                Transfer(rt, m, f, here, true) { act.load(f) }
                if (f.kind == FileKind.VIDEO) Text(duration(f.durationMs) + if (here) "" else " · " + size(f.size), Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = .5f)).padding(6.dp, 2.dp), color = Color.White, style = MaterialTheme.typography.labelSmall)
            }
        }
        FileKind.VOICE, FileKind.AUDIO -> Sound(rt, m, f, act, { act.load(f) }) {}
        FileKind.DOCUMENT -> Row(Modifier.width(260.dp).clip(RoundedCornerShape(8.dp)).clickable { if (here) act.open(m, f) else act.load(f) }.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(MIcons.Document, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) { Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis); Text(size(f.size) + " · " + f.name.substringAfterLast('.', "file").uppercase().take(6), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Transfer(rt, m, f, here, false) { act.load(f) }
        }
    }
}
internal fun size(n: Long) = when { n >= 1_048_576 -> "%.1f MB".format(n / 1_048_576.0); n >= 1024 -> "${n / 1024} KB"; else -> "$n B" }

/** Play, waveform with a blue dot, length and time on one line. The face gives way to the speed while it plays. */
@Composable
private fun Sound(rt: ChatRuntime, m: Message, f: FileRef, act: BubbleActions, load: () -> Unit, foot: @Composable () -> Unit) {
    val arrived by rt.media.arrived.collectAsStateWithLifecycle(); val here = remember(f.id, arrived) { rt.media.has(f) }; LaunchedEffect(f.id) { rt.autoLoad(f) }
    val now by rt.player.now.collectAsStateWithLifecycle(); val mine = now?.takeIf { it.id == f.id }; val ink = MaterialTheme.colorScheme.onSurfaceVariant
    // Gray until it was listened to: by me, or by the other person if I sent it.
    val heard = if (m.played) LocalChatColors.current.read else ink; val scope = rememberCoroutineScope()
    Column(Modifier.width(272.dp)) {
        if (!f.voice) Row(Modifier.padding(4.dp, 2.dp), verticalAlignment = Alignment.CenterVertically) { Icon(MIcons.Music, null, Modifier.size(16.dp), tint = ink); Text(" " + f.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            @Composable fun side() = Box(Modifier.width(54.dp), Alignment.Center) {
                if (mine != null && (mine.on || mine.at > 0)) Box(Modifier.size(48.dp, 28.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurface.copy(alpha = .16f)).clickable(onClickLabel = "Change speed") { rt.player.nextSpeed() }, Alignment.Center) { Text((if (mine.speed == 1f) "1" else if (mine.speed == 2f) "2" else "1.5") + "×", style = MaterialTheme.typography.labelLarge) }
                else Box { act.face(m.mine); Box(Modifier.align(Alignment.BottomEnd).offset(4.dp, 2.dp).size(20.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface), Alignment.Center) { Icon(MIcons.Mic, if (m.played) "Played" else "Not played yet", Modifier.size(15.dp), tint = heard) } }
            }
            if (m.mine) side()
            if (here) Box(Modifier.size(44.dp).clip(CircleShape).clickable { if (!m.mine && !m.played) scope.launch { rt.markPlayed(m.id) }; rt.player.toggle(f.id) { rt.media.source(f) } }, Alignment.Center) { Icon(if (mine?.on == true) MIcons.Pause else Icons.Filled.PlayArrow, if (mine?.on == true) "Pause" else "Play", Modifier.size(34.dp), tint = ink) }
            else Transfer(rt, m, f, here, false, load)
            Column(Modifier.weight(1f).padding(top = 6.dp)) {
                Wave(f.wave, if (mine != null && mine.length > 0) mine.at.toFloat() / mine.length else 0f, Modifier.fillMaxWidth().height(28.dp), heard, if (mine != null) ({ rt.player.seek(it) }) else null)
                Row(Modifier.fillMaxWidth().padding(top = 2.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) { Text(duration(if (mine != null && (mine.on || mine.at > 0)) mine.at else f.durationMs), style = MaterialTheme.typography.labelSmall, color = ink); foot() }
            }
            if (!m.mine) side()
            if (here && f.local && m.state == MessageState.PENDING) Transfer(rt, m, f, here, false, load)
        }
    }
}
/** Bars from the recording's loudness. With [seek], a tap or a drag moves the dot. */
@Composable
internal fun Wave(levels: List<Int>, part: Float, modifier: Modifier, dot: Color = LocalChatColors.current.read, seek: ((Float) -> Unit)? = null) {
    val done = MaterialTheme.colorScheme.onSurface.copy(alpha = .85f); val rest = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .45f); val go by rememberUpdatedState(seek)
    Canvas(if (seek == null) modifier else modifier.pointerInput(Unit) { detectTapGestures { go?.invoke(it.x / size.width) } }.pointerInput(Unit) { detectHorizontalDragGestures { c, _ -> c.consume(); go?.invoke((c.position.x / size.width).coerceIn(0f, 1f)) } }) {
        val src = levels.ifEmpty { List(44) { 3 + it * 7 % 5 } }; val top = maxOf(6, src.max())
        // WhatsApp-style: many thin bars filling the width, resampled from the recorded loudness samples.
        val pad = 6.dp.toPx(); val w = 2.5.dp.toPx(); val step = w + 1.5.dp.toPx()
        val n = (((size.width - 2 * pad) / step).toInt()).coerceIn(8, 80)
        for (i in 0 until n) {
            val v = src[(i * src.size / n).coerceIn(0, src.size - 1)]
            val h = maxOf(w, size.height * (.12f + .88f * v / top))
            drawRoundRect(if ((i + .5f) / n <= part) done else rest, Offset(pad + i * step, (size.height - h) / 2), Size(w, h), CornerRadius(w / 2))
        }
        if (part > 0f || seek != null || levels.isNotEmpty()) drawCircle(dot, 6.dp.toPx(), Offset(pad + (size.width - 2 * pad) * part, size.height / 2))
    }
}

/** WhatsApp-style LIVE recording waveform: fixed-width bars anchored to the right, newest on the far right, older
 *  scrolling off to the left as you keep speaking. Height follows the microphone loudness. */
@Composable
internal fun LiveWave(levels: List<Int>, modifier: Modifier, color: Color) {
    Canvas(modifier) {
        val barW = 2.5.dp.toPx(); val step = barW + 2.dp.toPx()
        val n = (size.width / step).toInt().coerceAtLeast(1)
        val shown = levels.takeLast(n); if (shown.isEmpty()) return@Canvas
        val top = maxOf(6, shown.max())
        val base = n - shown.size
        shown.forEachIndexed { k, v ->
            val h = maxOf(barW, size.height * (.14f + .86f * v / top))
            drawRoundRect(color, Offset((base + k) * step, (size.height - h) / 2), Size(barW, h), CornerRadius(barW))
        }
    }
}

@Composable
private fun PlaceCard(p: Place, open: () -> Unit) = Column(Modifier.width(260.dp).clip(RoundedCornerShape(10.dp)).clickable(onClickLabel = "Open map", onClick = open)) {
    Box(Modifier.fillMaxWidth().height(140.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest), Alignment.Center) { p.thumb?.let { Thumb(it, Modifier.fillMaxSize()) }; Icon(Icons.Filled.LocationOn, "Location", Modifier.size(40.dp), tint = Color(0xFFD32F2F)) }
    Text(p.label.ifBlank { "%.5f, %.5f".format(p.lat, p.lng) }, Modifier.padding(vertical = 4.dp)); Text("Open in maps", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
}
