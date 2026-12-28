@file:OptIn(ExperimentalMaterial3Api::class)
package com.mehar.monitor.parent

import android.view.WindowManager
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mehar.monitor.rtc.Health
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mehar.monitor.app
import com.mehar.monitor.data.*
import com.mehar.monitor.ui.*
import kotlinx.coroutines.launch

/** The parent's screen stays awake while something is live. */
@Composable private fun StayAwake(on: Boolean) { val w = (LocalContext.current as android.app.Activity).window; DisposableEffect(on) { if (on) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); onDispose { w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } } }

/** While listening, route audio like a phone call: holding the phone to the ear (proximity near) uses the earpiece; away uses the loudspeaker. */
@Composable private fun ProximityAudioRouting(active: Boolean) {
    val ctx = LocalContext.current
    DisposableEffect(active) {
        if (!active) return@DisposableEffect onDispose { }
        val am = ctx.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        val sm = ctx.getSystemService(android.content.Context.SENSOR_SERVICE) as android.hardware.SensorManager
        val prox = sm.getDefaultSensor(android.hardware.Sensor.TYPE_PROXIMITY)
        val prevMode = am.mode
        try { am.mode = android.media.AudioManager.MODE_IN_COMMUNICATION } catch (_: Throwable) {}
        fun route(near: Boolean) {
            try {
                if (android.os.Build.VERSION.SDK_INT >= 31) {
                    val want = if (near) android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE else android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    am.availableCommunicationDevices.firstOrNull { it.type == want }?.let { am.setCommunicationDevice(it) }
                } else @Suppress("DEPRECATION") { am.isSpeakerphoneOn = !near }
            } catch (_: Throwable) {}
        }
        route(false) // start on loudspeaker
        val maxR = prox?.maximumRange ?: 5f
        val listener = object : android.hardware.SensorEventListener {
            override fun onSensorChanged(e: android.hardware.SensorEvent) { route(e.values[0] < maxR && e.values[0] < 5f) }
            override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) {}
        }
        if (prox != null) sm.registerListener(listener, prox, android.hardware.SensorManager.SENSOR_DELAY_NORMAL)
        onDispose {
            try { sm.unregisterListener(listener) } catch (_: Throwable) {}
            try { if (android.os.Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice() else @Suppress("DEPRECATION") { am.isSpeakerphoneOn = false } } catch (_: Throwable) {}
            try { am.mode = prevMode } catch (_: Throwable) {}
        }
    }
}

@Composable private fun Picture(track: VideoTrack, modifier: Modifier, onView: (SurfaceViewRenderer) -> Unit) {
    val rtc = LocalContext.current.app.rtc
    AndroidView({ c -> SurfaceViewRenderer(c).apply { init(rtc.egl.eglBaseContext, null); setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT); setEnableHardwareScaler(true); try { track.addSink(this) } catch (_: Exception) {}; onView(this) } }, modifier, onRelease = { v -> try { track.removeSink(v) } catch (_: Exception) {}; v.release() })
}
@Composable private fun HealthPill(h: Health, phase: Phase) { val s = LocalSignals.current; when { phase == Phase.STARTING -> Pill("Connecting", s.warn); phase == Phase.RECONNECTING -> Pill("Reconnecting", s.warn); h.rtt > 400 || h.kbps in 1..60 -> Pill("Weak connection", s.warn); else -> Pill("Good connection", s.good) } }
@Composable private fun Control(icon: ImageVector, label: String, on: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    FilledTonalIconButton(onClick, Modifier.size(58.dp), enabled = enabled, colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = if (on) LocalSignals.current.live else MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = if (on) Color.White else MaterialTheme.colorScheme.onSurface)) { Icon(icon, label) }
    Spacer(Modifier.height(5.dp)); Text(label, style = MaterialTheme.typography.labelMedium)
}
@Composable private fun Messages(s: LiveState, vm: LiveViewModel, snack: SnackbarHostState) { LaunchedEffect(s.note) { s.note?.let { snack.showSnackbar(it); vm.clearNote() } } }

@Composable fun CameraScreen(d: Device, back: () -> Unit) {
    val vm: LiveViewModel = viewModel(); val s by vm.state.collectAsStateWithLifecycle(); val snack = remember { SnackbarHostState() }; var view by remember { mutableStateOf<SurfaceViewRenderer?>(null) }; var pick by remember { mutableStateOf(false) }; val live = s.phase == Phase.LIVE; val c = LocalContext.current
    StayAwake(s.phase != Phase.IDLE); Messages(s, vm, snack); LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.stop() }
    Page(d.name, back, snack, { Box(Modifier.padding(end = 16.dp)) { if (s.phase == Phase.IDLE) OnlinePill(d) else HealthPill(s.health, s.phase) } }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black), Alignment.Center) {
                if (s.videos.isNotEmpty()) Column(Modifier.fillMaxSize()) { s.videos.forEachIndexed { i, t -> key(System.identityHashCode(t)) { Picture(t, Modifier.fillMaxWidth().weight(1f)) { if (i == 0) view = it } } } }
                when {
                    s.phase == Phase.IDLE -> Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(if (d.can("camera")) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff, null, Modifier.size(46.dp), tint = Color(0xFF9DADC6)); Spacer(Modifier.height(14.dp))
                        Text(s.problem ?: when { !d.can("camera") -> "Camera access is off on ${d.name}. Only the person using it can switch it on."; !d.online -> "${d.name} is offline. Last seen ${ago(d.lastSeen)}."; else -> "${d.name} will show a notification as soon as you start." }, color = Color.White, textAlign = TextAlign.Center)
                        s.dbg?.let { Spacer(Modifier.height(10.dp)); Text("dbg: $it", color = Color(0xFF9DADC6), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall) }
                    }
                    !live || s.videos.isEmpty() -> CircularProgressIndicator(color = Color.White)
                }
                if (s.phase != Phase.IDLE) Row(Modifier.align(Alignment.TopStart).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { if (s.since > 0) Badge(containerColor = LocalSignals.current.live, contentColor = Color.White) { Text(" LIVE ${clock(now() - s.since)} ", Modifier.padding(3.dp)) }; if (s.recordingSince > 0) Badge(containerColor = Color.White, contentColor = Color.Black) { Text(" REC ${clock(now() - s.recordingSince)} ", Modifier.padding(3.dp)) } }
            }
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(16.dp)) {
                if (s.phase == Phase.IDLE) {
                    val ok = d.online && d.can("camera")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("Back" to "back", "Front" to "front", "Both" to "both").forEach { (label, f) -> Button({ vm.start(d.id, d.name, "camera", f) }, Modifier.weight(1f).height(54.dp), enabled = ok, contentPadding = PaddingValues(6.dp)) { Text(label) } } }
                } else {
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                        Control(if (s.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, if (s.muted) "Muted" else "Sound") { vm.mute(!s.muted) }
                        Control(Icons.Rounded.Cameraswitch, "Switch", enabled = live && s.facing != "both") { vm.switchCamera() }
                        Control(Icons.Rounded.PhotoCamera, "Photo", enabled = live) { view?.let { v -> val main = c.mainExecutor; v.addFrameListener({ b -> main.execute { vm.photo(b) } }, 1f) } }
                        Control(Icons.Rounded.FiberManualRecord, if (s.recordingSince > 0) "Stop" else "Record", on = s.recordingSince > 0, enabled = live || s.recordingSince > 0) { vm.toggleRecording() }
                        Box { Control(Icons.Rounded.HighQuality, s.quality.replaceFirstChar { it.uppercase() }, enabled = live) { pick = true }; DropdownMenu(pick, { pick = false }) { listOf("low" to "Low, saves data", "medium" to "Medium", "high" to "High").forEach { (k, l) -> DropdownMenuItem({ Text(l) }, { pick = false; vm.quality(k) }, trailingIcon = { if (s.quality == k) Icon(Icons.Rounded.Check, null) }) } } }
                    }
                    Text("${s.health.kbps} kbit/s  ·  ${s.health.rtt} ms${if (s.health.relay) "  ·  through your relay" else ""}${if (s.muted && s.recordingSince > 0) "  ·  recording without sound" else ""}", Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    BigButton("End session", danger = true) { vm.stop() }
                }
            }
        }
    }
}

@Composable fun MicScreen(d: Device, back: () -> Unit) {
    val app = LocalContext.current.app; val vm: LiveViewModel = viewModel(); val s by vm.state.collectAsStateWithLifecycle(); val snack = remember { SnackbarHostState() }; val live = s.phase == Phase.LIVE; val col = LocalSignals.current; var past by remember { mutableStateOf<List<PastSession>>(emptyList()) }
    StayAwake(s.phase != Phase.IDLE); Messages(s, vm, snack); LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.stop() }
    LaunchedEffect(s.phase) { if (s.phase == Phase.IDLE) attempt { app.net.api.sessions(d.id, "microphone") }.onSuccess { past = it } }
    ListPage("Listen to ${d.name}", back, snack) {
        item { Panel { Column(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(112.dp).clip(CircleShape).background(if (live) col.live else MaterialTheme.colorScheme.surfaceContainerHigh), Alignment.Center) { if (s.phase == Phase.STARTING) CircularProgressIndicator() else Icon(Icons.Rounded.Mic, null, Modifier.size(48.dp), tint = if (live) Color.White else MaterialTheme.colorScheme.onSurfaceVariant) }
            Spacer(Modifier.height(18.dp)); Text(if (s.since > 0) clock(now() - s.since) else "0:00", style = MaterialTheme.typography.displaySmall); Spacer(Modifier.height(8.dp))
            if (s.phase == Phase.IDLE) Text(s.problem ?: when { !d.can("microphone") -> "Microphone access is off on ${d.name}. Only the person using it can switch it on."; !d.online -> "${d.name} is offline. Last seen ${ago(d.lastSeen)}."; else -> "Sound only. The camera stays off, and ${d.name} shows a notification." }, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) else HealthPill(s.health, s.phase)
            s.dbg?.let { Spacer(Modifier.height(8.dp)); Text("dbg: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
        } } }
        item { if (s.phase == Phase.IDLE) BigButton("Start listening", enabled = d.online && d.can("microphone")) { vm.start(d.id, d.name, "microphone") } else Column {
            Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), Arrangement.SpaceEvenly) { Control(if (s.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, if (s.muted) "Muted" else "Sound") { vm.mute(!s.muted) }; Control(Icons.Rounded.FiberManualRecord, if (s.recordingSince > 0) "Stop ${clock(now() - s.recordingSince)}" else "Record", on = s.recordingSince > 0, enabled = live) { vm.toggleRecording() } }
            BigButton("Stop listening", danger = true) { vm.stop() }
        } }
        if (past.isNotEmpty()) { item { Heading("Earlier sessions") }; item { Panel { past.take(15).forEach { SessionLine(it) } } } }
    }
}
@Composable fun SessionLine(p: PastSession, withName: Boolean = false) = Line(if (p.kind == "camera") Icons.Rounded.Videocam else Icons.Rounded.Mic, if (withName) p.deviceName else if (p.state == "failed") "Did not start" else "Ended by ${when (p.endedBy) { "parent" -> "you"; "device" -> "the phone"; else -> "the connection" }}", stamp(p.requestedAt) + if (p.state == "failed") "\n${p.reason.orEmpty()}" else "", if (p.state == "failed") LocalSignals.current.warn else MaterialTheme.colorScheme.outline) { Text(if (p.state == "failed") "" else clock(p.seconds * 1000)) }

@Composable fun ScreenScreen(d: Device, back: () -> Unit) {
    val vm: LiveViewModel = viewModel(); val s by vm.state.collectAsStateWithLifecycle(); val snack = remember { SnackbarHostState() }; val live = s.phase == Phase.LIVE; var pick by remember { mutableStateOf(false) }
    StayAwake(s.phase != Phase.IDLE); Messages(s, vm, snack); LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.stop() }
    Page(d.name, back, snack, { Box(Modifier.padding(end = 16.dp)) { if (s.phase == Phase.IDLE) OnlinePill(d) else HealthPill(s.health, s.phase) } }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black), Alignment.Center) {
                if (s.videos.isNotEmpty()) Column(Modifier.fillMaxSize()) { s.videos.forEach { t -> key(System.identityHashCode(t)) { Picture(t, Modifier.fillMaxWidth().weight(1f)) {} } } }
                when {
                    s.phase == Phase.IDLE -> Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Rounded.ScreenShare, null, Modifier.size(46.dp), tint = Color(0xFF9DADC6)); Spacer(Modifier.height(14.dp))
                        Text(s.problem ?: when { !d.online -> "${d.name} is offline. Last seen ${ago(d.lastSeen)}."; else -> "${d.name} must tap once to allow screen sharing. Android shows its own cast icon while the screen is shared." }, color = Color.White, textAlign = TextAlign.Center)
                    }
                    !live || s.videos.isEmpty() -> CircularProgressIndicator(color = Color.White)
                }
                if (s.phase != Phase.IDLE) Row(Modifier.align(Alignment.TopStart).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { if (s.since > 0) Badge(containerColor = LocalSignals.current.live, contentColor = Color.White) { Text(" SCREEN ${clock(now() - s.since)} ", Modifier.padding(3.dp)) }; if (s.recordingSince > 0) Badge(containerColor = Color.White, contentColor = Color.Black) { Text(" REC ${clock(now() - s.recordingSince)} ", Modifier.padding(3.dp)) } }
            }
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(16.dp)) {
                if (s.phase == Phase.IDLE) BigButton("Share screen", enabled = d.online) { vm.start(d.id, d.name, "screen") }
                else {
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
                        Control(Icons.Rounded.FiberManualRecord, if (s.recordingSince > 0) "Stop" else "Record", on = s.recordingSince > 0, enabled = live || s.recordingSince > 0) { vm.toggleRecording() }
                        Box { Control(Icons.Rounded.HighQuality, s.quality.replaceFirstChar { it.uppercase() }, enabled = live) { pick = true }; DropdownMenu(pick, { pick = false }) { listOf("low" to "Low, saves data", "medium" to "Medium", "high" to "High").forEach { (k, l) -> DropdownMenuItem({ Text(l) }, { pick = false; vm.quality(k) }, trailingIcon = { if (s.quality == k) Icon(Icons.Rounded.Check, null) }) } } }
                    }
                    Spacer(Modifier.height(10.dp)); BigButton("End session", danger = true) { vm.stop() }
                }
            }
        }
    }
}
