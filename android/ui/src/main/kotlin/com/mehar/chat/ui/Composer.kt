package com.mehar.chat.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mehar.chat.core.duration
import com.mehar.chat.data.ChatRuntime
import com.mehar.chat.data.VoiceRecorder
import kotlinx.coroutines.delay

/** The emoji panel is as high as this phone's own keyboard, so that nothing jumps when they change places. */
private object KeyboardSize {
    var last by mutableStateOf(0.dp)
    @Composable fun Watch() { val d = androidx.compose.ui.platform.LocalDensity.current; val h = WindowInsets.ime.getBottom(d) - WindowInsets.navigationBars.getBottom(d); LaunchedEffect(h) { delay(150); if (h > 0) last = with(d) { h.toDp() } } }
}

private enum class Rec { OFF, HOLD, LOCKED }

/** Text, emoji and voice. [send] is called with trimmed text; [voice] with a finished recording. */
@Composable
internal fun Composer(rt: ChatRuntime, text: TextFieldValue, setText: (TextFieldValue) -> Unit, editing: Boolean, answering: String?, attach: () -> Unit, camera: () -> Unit, say: (String) -> Unit, recording: (Boolean) -> Unit, panel: (Boolean) -> Unit, answer: (@Composable () -> Unit)?, voice: (VoiceRecorder.Take) -> Unit, send: () -> Unit) {
    var emoji by remember { mutableStateOf(false) }; val keys = LocalSoftwareKeyboardController.current; val focus = remember { FocusRequester() }; val focusManager = androidx.compose.ui.platform.LocalFocusManager.current; val haptic = LocalHapticFeedback.current
    var rec by remember { mutableStateOf(Rec.OFF) }; var take by remember { mutableStateOf<VoiceRecorder.Take?>(null) }; var ms by remember { mutableLongStateOf(0) }; val live = remember { mutableStateListOf<Int>() }; var shift by remember { mutableFloatStateOf(0f) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes -> say(if (yes) "Now hold the microphone to record." else "Without the microphone permission voice messages cannot be recorded.") }
    var searching by remember { mutableStateOf(false) }; LaunchedEffect(emoji, searching) { panel(emoji && !searching) }
    androidx.activity.compose.BackHandler(emoji) { emoji = false }
    LaunchedEffect(answering) { if (answering != null && rec == Rec.OFF && take == null) { emoji = false; delay(150); runCatching { focus.requestFocus() }; keys?.show() } }

    fun begin(): Boolean {
        if (!rt.recorder.allowed) { rt.appLock.expectReturn = true; ask.launch(Manifest.permission.RECORD_AUDIO); return false }
        rt.player.stop(); if (!rt.recorder.start()) { say("The microphone is being used by another app."); return false }
        live.clear(); ms = 0; rec = Rec.HOLD; haptic.performHapticFeedback(HapticFeedbackType.LongPress); recording(true); return true
    }
    fun end(keep: Boolean, preview: Boolean) {
        if (rec == Rec.OFF) return
        rec = Rec.OFF; shift = 0f; recording(false); val t = rt.recorder.stop()
        if (!keep) t?.file?.delete() else if (t == null) say("Hold to record, let go to send.") else if (preview) take = t else voice(t)
    }
    LaunchedEffect(rec != Rec.OFF) { if (rec != Rec.OFF) while (true) { delay(100); live += rt.recorder.level(); if (live.size > 60) live.removeAt(0); ms = rt.recorder.ms; if (ms >= VoiceRecorder.MAX_MS - 200) { end(true, true); break } else if (ms % 3000 < 100) recording(true) } }
    // Leaving the app or the chat stops the microphone. What was said is kept for listening, or erased when the chat closes.
    LifecycleStartEffect(Unit) { onStopOrDispose { end(true, true) } }
    DisposableEffect(Unit) { onDispose { rt.recorder.cancel(); take?.file?.delete(); if (rt.player.now.value?.id == "preview") rt.player.stop() } }

    KeyboardSize.Watch()
    Column {
        val t = take
        if (t != null) Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val now by rt.player.now.collectAsStateWithLifecycle(); val p = now?.takeIf { it.id == "preview" }
            IconButton({ rt.player.stop(); t.file.delete(); take = null }) { Icon(Icons.Filled.Delete, "Delete recording", tint = MaterialTheme.colorScheme.error) }
            IconButton({ rt.player.toggle("preview") { PlainSource(t.file) } }) { Icon(if (p?.on == true) MIcons.Pause else Icons.Filled.PlayArrow, if (p?.on == true) "Pause" else "Listen", tint = MaterialTheme.colorScheme.primary) }
            Wave(t.wave, if (p != null && p.length > 0) p.at.toFloat() / p.length else 0f, Modifier.weight(1f).height(36.dp)) { rt.player.seek(it) }
            Text(duration(t.ms), Modifier.padding(horizontal = 8.dp))
            FilledIconButton({ rt.player.stop(); take = null; voice(t) }, Modifier.size(52.dp)) { Icon(Icons.AutoMirrored.Filled.Send, "Send voice message") }
        } else Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f).clip(RoundedCornerShape(26.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
            answer?.invoke()
            if (rec == Rec.OFF) TextField(text, setText, Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { if (it.isFocused) emoji = false }, placeholder = { Text("Message") }, maxLines = 6, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                leadingIcon = { IconButton({ if (emoji) { emoji = false; focus.requestFocus(); keys?.show() } else { focusManager.clearFocus(); keys?.hide(); emoji = true } }) { Icon(if (emoji) MIcons.Keyboard else MIcons.Emoji, if (emoji) "Keyboard" else "Emoji") } },
                trailingIcon = if (editing) null else ({ Row { IconButton(attach) { Icon(MIcons.Attach, "Attach") }; if (text.text.isEmpty()) IconButton(camera) { Icon(MIcons.Camera, "Take photo") } } }),
                colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
            else Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("●", color = MaterialTheme.colorScheme.error); Text(" " + duration(ms), Modifier.width(56.dp)); LiveWave(live.toList(), Modifier.weight(1f).height(32.dp), MaterialTheme.colorScheme.primary)
                if (rec == Rec.HOLD) Text(if (shift < -60) "Let go to cancel" else "‹ Slide to cancel", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall)
                else { IconButton({ end(false, false) }) { Icon(Icons.Filled.Delete, "Cancel recording", tint = MaterialTheme.colorScheme.error) }; IconButton({ end(true, true) }) { Icon(MIcons.Stop, "Stop and listen") } }
            }
            }
            Spacer(Modifier.width(8.dp))
            if (rec == Rec.LOCKED) FilledIconButton({ end(true, false) }, Modifier.size(52.dp)) { Icon(Icons.AutoMirrored.Filled.Send, "Send voice message") }
            else if (rec == Rec.OFF && (text.text.isNotBlank() || editing)) FilledIconButton(send, Modifier.size(52.dp), enabled = text.text.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
            else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (rec == Rec.HOLD) { Icon(Icons.Filled.Lock, null, Modifier.size(18.dp)); Icon(Icons.Filled.KeyboardArrowUp, "Slide up to lock") }
                Surface(Modifier.size(52.dp).pointerInput(Unit) {
                    awaitEachGesture {
                        val d = awaitFirstDown(); val t0 = System.currentTimeMillis(); if (!begin()) return@awaitEachGesture
                        while (true) {
                            val e = awaitPointerEvent(); val p = e.changes.firstOrNull { it.id == d.id } ?: break
                            val x = p.position.x - d.position.x; val y = p.position.y - d.position.y; p.consume(); shift = x / density
                            if (y < -70 * density) { rec = Rec.LOCKED; shift = 0f; return@awaitEachGesture }
                            if (!p.pressed) {
                                // WhatsApp style: a quick tap starts hands-free (locked) recording; a hold is push-to-talk (release to send).
                                val quickTap = System.currentTimeMillis() - t0 < 300 && kotlin.math.abs(shift) < 40
                                if (quickTap) { rec = Rec.LOCKED; shift = 0f } else end(shift >= -90, false)
                                return@awaitEachGesture
                            }
                        }
                        end(false, false)
                    }
                }, shape = androidx.compose.foundation.shape.CircleShape, color = if (rec == Rec.HOLD) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) { Box(contentAlignment = Alignment.Center) { Icon(MIcons.Mic, "Tap or hold to record", tint = MaterialTheme.colorScheme.onPrimary) } }
            }
        }
        if (emoji && take == null) EmojiPicker(Modifier.fillMaxWidth().height(maxOf(300.dp, KeyboardSize.last)), { searching = it }, { setText(eraseBefore(text)) }) { e ->
            val s = text.selection; setText(TextFieldValue(text.text.replaceRange(s.min, s.max, e), TextRange(s.min + e.length)))
        }
    }
}

/** Only for listening to a recording before it is sent. */
internal class PlainSource(f: java.io.File) : android.media.MediaDataSource() {
    private val r = java.io.RandomAccessFile(f, "r")
    override fun getSize() = r.length()
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int = synchronized(this) { if (position >= r.length()) -1 else { r.seek(position); r.read(buffer, offset, size) } }
    override fun close() = r.close()
}
