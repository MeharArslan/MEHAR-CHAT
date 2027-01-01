package com.mehar.chat.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.asImageBitmap
import com.mehar.chat.core.MessageState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val hues = com.mehar.chat.data.PERSON_COLOURS.map { Color(it) }

@Composable
fun Avatar(name: String, id: String, size: Dp = 48.dp, shape: androidx.compose.ui.graphics.Shape = CircleShape) = Box(Modifier.size(size).clip(CircleShape).background(hues[Math.floorMod(id.hashCode(), hues.size)]), Alignment.Center) {
    Text(name.trim().take(1).uppercase(), color = Color.White, fontSize = (size.value * .42f).sp, fontWeight = FontWeight.SemiBold)
}

private val photos = android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(80)
/** The person's photo, or their first letter while there is none. */
@Composable
fun PersonPhoto(rt: com.mehar.chat.data.ChatRuntime?, name: String, id: String, avatar: String?, size: Dp = 48.dp, shape: androidx.compose.ui.graphics.Shape = CircleShape) {
    val image by androidx.compose.runtime.produceState(avatar?.let { photos.get(it) }, avatar) {
        value = avatar?.let { a -> photos.get(a) ?: rt?.photo(id, a)?.let { f -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { android.graphics.BitmapFactory.decodeFile(f.path)?.asImageBitmap() } }?.also { photos.put(a, it) } }
    }
    val i = image
    if (i == null) Avatar(name, id, size, shape) else androidx.compose.foundation.Image(i, null, Modifier.size(size).clip(shape), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
}

fun lastSeenText(ms: Long): String = "last seen " + dayOf(ms).let { d -> if (d == LocalDate.now(zone)) "today at " else if (d == LocalDate.now(zone).minusDays(1)) "yesterday at " else dayLabel(d) + ", " } + clock(ms)

/** Clock, one tick, two ticks, two blue ticks, or a red mark. Drawn only from the stored state. */
@Composable
fun Ticks(state: MessageState, modifier: Modifier = Modifier) {
    val grey = MaterialTheme.colorScheme.onSurfaceVariant; val blue = LocalChatColors.current.read; val red = MaterialTheme.colorScheme.error
    val label = when (state) { MessageState.FAILED -> "Not sent"; MessageState.PENDING -> "Waiting"; MessageState.SENT -> "Sent"; MessageState.DELIVERED -> "Delivered"; MessageState.READ -> "Read" }
    Canvas(modifier.size(20.dp, 11.dp).semantics { contentDescription = label }) {
        val w = 1.5.dp.toPx(); val line = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round); val h = size.height
        // One checkmark shaped like WhatsApp's; the double tick overlays a second one to the right.
        fun tick(x: Float, c: Color) = drawPath(Path().apply { moveTo(x, h * .52f); lineTo(x + h * .34f, h * .82f); lineTo(x + h * .95f, h * .10f) }, c, style = line)
        when (state) {
            MessageState.PENDING -> { val c = Offset(size.width * .5f, h / 2); drawCircle(grey, h * .44f, c, style = line); drawLine(grey, c, c.copy(y = h * .26f), w); drawLine(grey, c, c.copy(x = c.x + h * .22f), w) }
            MessageState.FAILED -> { val x = size.width * .5f; drawLine(red, Offset(x, h * .08f), Offset(x, h * .6f), w * 1.4f, StrokeCap.Round); drawCircle(red, w * .85f, Offset(x, h * .9f)) }
            MessageState.SENT -> tick(h * .55f, grey)
            MessageState.DELIVERED, MessageState.READ -> { val c = if (state == MessageState.READ) blue else grey; tick(0f, c); tick(h * .62f, c) }
        }
    }
}

private val zone: ZoneId get() = ZoneId.systemDefault()
private val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
private val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
fun clock(ms: Long): String = Instant.ofEpochMilli(ms).atZone(zone).format(time)
fun dayOf(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
fun dayLabel(d: LocalDate): String = when (d) { LocalDate.now(zone) -> "Today"; LocalDate.now(zone).minusDays(1) -> "Yesterday"; else -> d.format(date) }
fun listTime(ms: Long): String = if (ms == 0L) "" else dayOf(ms).let { if (it == LocalDate.now(zone)) clock(ms) else dayLabel(it) }
