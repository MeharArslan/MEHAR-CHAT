@file:OptIn(ExperimentalMaterial3Api::class)
package com.mehar.monitor.parent

import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import com.mehar.monitor.rtc.MediaSaver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.put
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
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

private val kinds = listOf("All" to null, "Sessions" to "camera_started,camera_ended,microphone_started,microphone_ended,connection_failed", "Location" to "location,location_sharing", "Battery" to "battery,low_battery", "Online" to "online,offline", "Photos and video" to "image_captured,recording_saved", "Linking" to "paired,unlinked,permissions_changed")
private fun words(t: String) = when (t) { "paired" -> "Phone linked"; "unlinked" -> "Phone unlinked"; "online" -> "Came online"; "offline" -> "Went offline"; "battery" -> "Battery"; "low_battery" -> "Low battery"; "location" -> "Location updated"; "location_sharing" -> "Location sharing"; "camera_started" -> "Camera opened"; "camera_ended" -> "Camera closed"; "microphone_started" -> "Microphone opened"; "microphone_ended" -> "Microphone closed"; "image_captured" -> "Photo saved"; "recording_saved" -> "Recording saved"; "permissions_changed" -> "Permissions changed"; "connection_failed" -> "Session did not start"; else -> t.replace('_', ' ').replaceFirstChar { it.uppercase() } }
private fun iconOf(t: String) = when { t.startsWith("camera") -> Icons.Rounded.Videocam; t.startsWith("micro") -> Icons.Rounded.Mic; t.startsWith("location") -> Icons.Rounded.LocationOn; "battery" in t -> Icons.Rounded.BatteryFull; t == "online" -> Icons.Rounded.Wifi; t == "offline" -> Icons.Rounded.WifiOff; t == "paired" -> Icons.Rounded.AddLink; t == "unlinked" -> Icons.Rounded.LinkOff; t == "image_captured" -> Icons.Rounded.PhotoCamera; t == "recording_saved" -> Icons.Rounded.VideoFile; t == "connection_failed" -> Icons.Rounded.ErrorOutline; else -> Icons.Rounded.Security }
@Composable private fun colorOf(t: String) = LocalSignals.current.let { when { t.endsWith("_started") || t == "low_battery" -> it.live; t == "online" || t == "paired" -> it.good; t == "connection_failed" -> it.warn; t == "offline" || t.endsWith("_ended") -> MaterialTheme.colorScheme.outline; else -> it.info } }
@Composable fun HappeningLine(h: Happening) = Line(iconOf(h.type), words(h.type), listOf(h.deviceName, h.detail).filter { it.isNotBlank() }.joinToString("  ·  "), colorOf(h.type)) { Text(ago(h.at, now(30_000)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }

@Composable fun ActivityScreen(devices: List<Device>) {
    val app = LocalContext.current.app; val scope = rememberCoroutineScope(); var kind by rememberSaveable { mutableIntStateOf(0) }; var device by rememberSaveable { mutableStateOf<String?>(null) }; var day by rememberSaveable { mutableStateOf<Long?>(null) }
    var list by remember { mutableStateOf<List<Happening>?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var more by remember { mutableStateOf(false) }; var pickDay by remember { mutableStateOf(false) }; var pickDevice by remember { mutableStateOf(false) }; var clear by remember { mutableStateOf(false) }; val recent by app.repo.recent.collectAsStateWithLifecycle()
    suspend fun load(before: Long?) {
        val start = day?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }; val zone = ZoneId.systemDefault(); fun at(d: LocalDate) = d.atStartOfDay(zone).toInstant().toString()
        attempt { app.net.api.activity(device, kinds[kind].second, start?.let(::at), start?.plusDays(1)?.let(::at), before) }.onSuccess { list = if (before == null) it else list.orEmpty() + it; more = it.size == 50; error = null }.onFailure { error = it.message }
    }
    LaunchedEffect(kind, device, day, recent.firstOrNull()?.id) { load(null) }
    ListPage("Activity", actions = { if (list?.isNotEmpty() == true) TextButton({ clear = true }) { Icon(Icons.Rounded.DeleteSweep, null); Spacer(Modifier.width(4.dp)); Text("Clear") } }) {
        item("f") { Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box { FilterChip(device != null, { pickDevice = true }, { Text(devices.firstOrNull { it.id == device }?.name ?: "All phones") }, leadingIcon = { Icon(Icons.Rounded.PhoneAndroid, null, Modifier.size(18.dp)) }); DropdownMenu(pickDevice, { pickDevice = false }) { DropdownMenuItem({ Text("All phones") }, { device = null; pickDevice = false }); devices.forEach { d -> DropdownMenuItem({ Text(d.name) }, { device = d.id; pickDevice = false }) } } }
            FilterChip(day != null, { if (day != null) day = null else pickDay = true }, { Text(day?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString() } ?: "Any day") }, leadingIcon = { Icon(if (day != null) Icons.Rounded.Close else Icons.Rounded.CalendarMonth, null, Modifier.size(18.dp)) })
            kinds.forEachIndexed { i, k -> FilterChip(kind == i, { kind = i }, { Text(k.first) }) }
        } }
        error?.let { e -> item("e") { ErrorNote(e) { scope.launch { load(null) } } } }
        val l = list
        if (l == null) { if (error == null) item("l") { Loading() } } else if (l.isEmpty()) item("n") { Empty(Icons.Rounded.History, "Nothing here", "No activity matches these filters.") } else items(l, { it.id }) { h -> Panel { HappeningLine(h); Text(stamp(h.at), Modifier.padding(start = 56.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        if (more && l != null) item("m") { OutlinedButton({ scope.launch { load(l.lastOrNull()?.id) } }, Modifier.fillMaxWidth()) { Text("Load more") } }
    }
    if (pickDay) { val st = rememberDatePickerState(); DatePickerDialog({ pickDay = false }, { TextButton({ day = st.selectedDateMillis; pickDay = false }) { Text("Show") } }) { DatePicker(st) } }
    if (clear) Ask("Clear the activity log?", "Every entry is removed from the server. Alerts, saved places and battery history are kept. This cannot be undone.", "Clear", true, { clear = false }) { scope.launch { attempt { app.net.api.clearActivity() }.onSuccess { list = emptyList(); app.repo.refresh() } } }
}

@Composable fun AlertsScreen() {
    val app = LocalContext.current.app; val scope = rememberCoroutineScope(); val list by app.repo.notices.collectAsStateWithLifecycle(); val loaded by app.repo.loaded.collectAsStateWithLifecycle(); var clear by remember { mutableStateOf(false) }
    LaunchedEffect(list.firstOrNull()?.id) { app.repo.markRead() }
    ListPage("Alerts", actions = { if (list.isNotEmpty()) TextButton({ clear = true }) { Icon(Icons.Rounded.DeleteSweep, null); Spacer(Modifier.width(4.dp)); Text("Clear") } }) {
        if (list.isEmpty()) item { if (loaded == null) Loading() else Empty(Icons.Rounded.NotificationsNone, "No alerts", "Low battery, online changes and every session appear here.") }
        items(list, { it.id }) { n -> Panel(color = if (n.readAt == null) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer) { Line(iconOf(n.type), n.title, n.body, colorOf(n.type)) { Text(ago(n.at, now(30_000)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } } }
    }
    if (clear) Ask("Clear all alerts?", "Every alert is removed. This cannot be undone.", "Clear", true, { clear = false }) { scope.launch { app.repo.clearNotices() } }
}

@Composable fun LocationScreen(d: Device, back: () -> Unit) {
    val app = LocalContext.current.app; val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }; var places by remember { mutableStateOf<List<Place>>(emptyList()) }; var pick by remember { mutableStateOf(false) }; val s = LocalSignals.current; val color = MaterialTheme.colorScheme.primary.toArgb(); val fresh = d.locationIsFresh
    LaunchedEffect(d.locationAt) { attempt { app.net.api.places(d.id) }.onSuccess { places = it } }
    fun patch(p: DevicePatch) { scope.launch { app.repo.patch(d.id, p).onFailure { snack.showSnackbar(it.message ?: "It did not work.") } } }
    ListPage("Where is ${d.name}", back, snack) {
        item("map") {
            if (d.lat == null || d.lng == null) Panel { Empty(Icons.Rounded.LocationOff, "No location yet", if (d.can("location")) "It appears here after the first update." else "Location access is off on ${d.name}. Only the person using it can switch it on.") }
            else Card { AndroidView({ c -> MapView(c).apply { setTileSource(TileSourceFactory.MAPNIK); setMultiTouchControls(true); zoomController.setVisibility(CustomZoomButtonsController.Visibility.SHOW_AND_FADEOUT); minZoomLevel = 3.0; controller.setZoom(16.0); setOnTouchListener { v, _ -> v.parent.requestDisallowInterceptTouchEvent(true); false }; onResume() } }, Modifier.fillMaxWidth().height(330.dp), onRelease = { it.onPause(); it.onDetach() }) { m ->
                val p = GeoPoint(d.lat, d.lng); m.overlays.clear()
                if (places.size > 1) m.overlays.add(Polyline(m).apply { setPoints(places.map { GeoPoint(it.lat, it.lng) }); outlinePaint.color = color; outlinePaint.alpha = 150; outlinePaint.strokeWidth = 7f })
                d.accuracy?.let { a -> m.overlays.add(Polygon(m).apply { points = Polygon.pointsAsCircle(p, a.toDouble().coerceIn(5.0, 5000.0)); fillPaint.color = color; fillPaint.alpha = 40; outlinePaint.color = color; outlinePaint.strokeWidth = 2f }) }
                m.overlays.add(Marker(m).apply { position = p; setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM); title = d.name }); if (m.tag != d.locationAt) { m.tag = d.locationAt; m.controller.setCenter(p) }; m.invalidate()
            } }
        }
        if (d.lat != null) item("now") { Panel {
            Row(verticalAlignment = Alignment.CenterVertically) { Text(if (fresh) "Current location" else "Last known location", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium); if (fresh) Pill("Up to date", s.good) else Pill("Old", s.warn) }
            Fact("Recorded", "${stamp(d.locationAt)}\n${ago(d.locationAt, now(30_000))}"); Fact("Coordinates", "%.5f, %.5f".format(java.util.Locale.US, d.lat, d.lng)); Fact("Accuracy", d.accuracy?.let { "about ${it.toInt()} m" } ?: "Unknown")
            val c = LocalContext.current; TextButton({ try { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${d.lat},${d.lng}?q=${d.lat},${d.lng}"))) } catch (_: Exception) { scope.launch { snack.showSnackbar("No maps app is installed.") } } }, contentPadding = PaddingValues(0.dp)) { Text("Open in a maps app") }
        } }
        item("ask") { BigButton("Update now", enabled = d.online && d.locationOn && d.can("location")) { app.live.send("location.request") { put("deviceId", d.id) }; scope.launch { snack.showSnackbar("Asked the phone. It can take up to a minute.") } } }
        item("set") { Panel {
            Line(Icons.Rounded.MyLocation, "Location updates", if (!d.can("location")) "Switched off on that phone" else if (d.locationOn) "Running" else "Stopped") { Switch(d.locationOn, { patch(DevicePatch(locationOn = it)) }) }; HorizontalDivider(Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Box { Row(Modifier.fillMaxWidth().clickable { pick = true }) { Line(Icons.Rounded.Timer, "How often", every(d.locationIntervalS)) { Icon(Icons.Rounded.ExpandMore, "Change") } }; DropdownMenu(pick, { pick = false }) { listOf(60, 300, 900, 1800, 3600).forEach { v -> DropdownMenuItem({ Text(every(v) + if (v == 60) ", uses more battery" else "") }, { pick = false; patch(DevicePatch(locationIntervalS = v)) }) } } }
        } }
        if (places.isNotEmpty()) { item("h") { Heading("History") }; item("hist") { Panel { places.take(40).forEach { Fact(stamp(it.at), "%.4f, %.4f".format(java.util.Locale.US, it.lat, it.lng)) } } } }
    }
}
private fun every(s: Int) = when { s < 60 -> "Every $s seconds"; s == 60 -> "Every minute"; s < 3600 -> "Every ${s / 60} minutes"; s == 3600 -> "Every hour"; else -> "Every ${s / 3600} hours" }

@Composable fun BatteryScreen(d: Device, back: () -> Unit) {
    val app = LocalContext.current.app; val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }; var list by remember { mutableStateOf<List<Charge>>(emptyList()) }; var low by remember(d.lowBattery) { mutableFloatStateOf(d.lowBattery.toFloat()) }; val line = MaterialTheme.colorScheme.primary; val grid = MaterialTheme.colorScheme.outlineVariant; val warn = LocalSignals.current.live
    LaunchedEffect(d.batteryAt) { attempt { app.net.api.batteryHistory(d.id) }.onSuccess { list = it.reversed() } }
    ListPage("Battery of ${d.name}", back, snack) {
        item { Panel { Text(d.battery?.let { "$it%" } ?: "-", style = MaterialTheme.typography.displaySmall, color = batteryColor(d)); Text(when (d.charging) { true -> "Charging"; false -> "Not charging"; null -> "Unknown" }, color = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.height(12.dp)); LinearProgressIndicator({ (d.battery ?: 0) / 100f }, Modifier.fillMaxWidth().height(10.dp).clip(CircleShape), color = if (d.battery != null && d.battery <= d.lowBattery && d.charging != true) warn else line, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, drawStopIndicator = {}) } }
        item { Panel { Fact("Temperature", d.batteryTemp?.let { "%.1f °C".format(it) } ?: "Not reported by this phone"); Fact("Health", d.batteryHealth ?: "Not reported by this phone"); Fact("Last update", "${stamp(d.batteryAt)}\n${ago(d.batteryAt, now(30_000))}") } }
        if (list.size > 1) { item { Heading("Last 7 days") }; item { Panel { val from = millis(list.first().at); val span = (millis(list.last().at) - from).coerceAtLeast(1)
            Canvas(Modifier.fillMaxWidth().height(150.dp)) { for (i in 0..4) { val y = size.height * i / 4; drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx()) }; val p = Path(); list.forEachIndexed { i, c -> val x = size.width * (millis(c.at) - from) / span; val y = size.height * (100 - c.level) / 100f; if (i == 0) p.moveTo(x, y) else p.lineTo(x, y) }; drawPath(p, line, style = Stroke(2.5.dp.toPx())) }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.SpaceBetween) { Text(stamp(list.first().at), style = MaterialTheme.typography.bodySmall); Text("0 to 100%", style = MaterialTheme.typography.bodySmall); Text("Now", style = MaterialTheme.typography.bodySmall) } } } }
        item { Panel { Text("Alert me at ${low.toInt()}%", style = MaterialTheme.typography.titleMedium); Slider(low, { low = it }, valueRange = 5f..50f, steps = 8, onValueChangeFinished = { scope.launch { app.repo.patch(d.id, DevicePatch(lowBattery = low.toInt())).onFailure { snack.showSnackbar(it.message ?: "It did not work.") } } }) } }
    }
}

@Composable fun MediaScreen(back: () -> Unit) {
    val c = LocalContext.current; val app = c.app; val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }; var kind by rememberSaveable { mutableIntStateOf(0) }; val sets = listOf("All" to listOf("image", "video", "audio"), "Photos" to listOf("image"), "Video" to listOf("video"), "Sound" to listOf("audio")); val list by remember(kind) { app.db.dao().media(sets[kind].second) }.collectAsStateWithLifecycle(null); var remove by remember { mutableStateOf<MediaRow?>(null) }
    ListPage("Photos and recordings", back, snack) {
        item("f") { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { sets.forEachIndexed { i, x -> FilterChip(kind == i, { kind = i }, { Text(x.first) }) } } }
        if (list?.isEmpty() == true) item("n") { Empty(Icons.Rounded.PhotoLibrary, "Nothing saved yet", "Take a photo or record during a live session. Files are saved in your gallery, folder Mehar Monitor.") }
        items(list.orEmpty(), { it.id }) { m -> Panel(onClick = { try { c.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(m.uri), when (m.kind) { "image" -> "image/jpeg"; "video" -> "video/mp4"; else -> "audio/mp4" }).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) } catch (_: Exception) { scope.launch { snack.showSnackbar("This file cannot be opened. It may have been deleted.") } } }) {
            Line(when (m.kind) { "image" -> Icons.Rounded.Image; "video" -> Icons.Rounded.VideoFile; else -> Icons.Rounded.AudioFile }, m.deviceName, listOfNotNull(stamp(Instant.ofEpochMilli(m.at).toString()), if (m.durationMs > 0) clock(m.durationMs) else null, Formatter.formatShortFileSize(c, m.bytes)).joinToString("  ·  ")) { IconButton({ remove = m }) { Icon(Icons.Rounded.DeleteOutline, "Delete") } }
        } }
    }
    remove?.let { m -> Ask("Delete this file?", "${m.name} is deleted from this phone. This cannot be undone.", "Delete", true, { remove = null }) { scope.launch { withContext(Dispatchers.IO) { MediaSaver.delete(c, Uri.parse(m.uri)) }; app.db.dao().dropMedia(m.id) } } }
}

@Composable fun SessionsScreen(back: () -> Unit) {
    val app = LocalContext.current.app; var list by remember { mutableStateOf<List<PastSession>?>(null) }; var error by remember { mutableStateOf<String?>(null) }; LaunchedEffect(Unit) { attempt { app.net.api.sessions(null, null) }.onSuccess { list = it }.onFailure { error = it.message } }
    ListPage("Session history", back) { error?.let { item { ErrorNote(it) } }; val l = list; if (l == null) { if (error == null) item { Loading() } } else if (l.isEmpty()) item { Empty(Icons.Rounded.Timer, "No sessions yet", "Every camera and microphone session is listed here, and on the other phone too.") } else items(l, { it.id }) { Panel { SessionLine(it, true) } } }
}

@Composable fun SettingsScreen(back: () -> Unit) {
    val app = LocalContext.current.app; val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }; val theme by app.store.theme.collectAsStateWithLifecycle(); var user by remember { mutableStateOf<User?>(null) }; var name by remember { mutableStateOf(false) }; var out by remember { mutableStateOf(false) }; var del by remember { mutableStateOf(false) }; var keep by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { attempt { app.net.api.me() }.onSuccess { user = it } }
    fun patch(p: MePatch) { scope.launch { attempt { app.net.api.patchMe(p) }.onSuccess { user = it; app.store.name = it.name }.onFailure { snack.showSnackbar(it.message ?: "It did not work.") } } }
    ListPage("Settings", back, snack) {
        item { Panel(onClick = { name = true }) { Line(Icons.Rounded.Person, user?.name ?: app.store.name, app.store.email) { Icon(Icons.Rounded.Edit, "Change name") } } }
        item { Panel { Text("Appearance", style = MaterialTheme.typography.titleMedium); Spacer(Modifier.height(10.dp)); SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) { listOf("Phone", "Light", "Dark").forEachIndexed { i, t -> SegmentedButton(theme == i, { app.store.setTheme(i) }, SegmentedButtonDefaults.itemShape(i, 3)) { Text(t) } } } } }
        item { Panel(onClick = { keep = true }) { Line(Icons.Rounded.AutoDelete, "Keep history for", "${user?.retentionDays ?: "-"} days. Older activity, places and battery values are deleted.") { Icon(Icons.Rounded.ExpandMore, null); DropdownMenu(keep, { keep = false }) { listOf(7, 30, 90, 365).forEach { n -> DropdownMenuItem({ Text("$n days") }, { keep = false; patch(MePatch(retentionDays = n)) }) } } } } }
        item { OutlinedButton({ out = true }, Modifier.fillMaxWidth().height(50.dp)) { Text("Sign out") } }
        item { TextButton({ del = true }, Modifier.fillMaxWidth()) { Text("Delete account and all data", color = MaterialTheme.colorScheme.error) } }
    }
    if (name) AskText("Your name", "Name", "Save", user?.name ?: app.store.name, onNo = { name = false }) { patch(MePatch(name = it.take(80))) }
    if (out) Ask("Sign out?", "Linked phones stay linked. Photos and recordings stay on this phone.", "Sign out", onNo = { out = false }) { app.scope.launch { attempt { app.net.api.logout() }; app.signedOut() } }
    if (del) AskText("Delete everything?", "Password", "Delete", type = KeyboardType.Password, text = "Your account, all linked phones and all history are deleted from the server. This cannot be undone.", onNo = { del = false }) { pw -> scope.launch { attempt { app.net.api.deleteAccount(PasswordBody(pw)) }.onSuccess { app.scope.launch { app.signedOut() } }.onFailure { snack.showSnackbar(it.message ?: "It did not work.") } } }
}

@Composable fun SecurityScreen(back: () -> Unit) {
    val app = LocalContext.current.app; val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }; var logins by remember { mutableStateOf<List<LoginRow>>(emptyList()) }; var events by remember { mutableStateOf<List<SecurityRow>>(emptyList()) }; var tick by remember { mutableIntStateOf(0) }; var change by remember { mutableStateOf(false) }; var old by remember { mutableStateOf<String?>(null) }; var newCode by remember { mutableStateOf(false) }; var code by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tick) { attempt { app.net.api.logins() }.onSuccess { logins = it }; attempt { app.net.api.securityEvents() }.onSuccess { events = it } }
    ListPage("Security", back, snack) {
        item { Panel(onClick = { change = true }) { Line(Icons.Rounded.Password, "Change password", "Signs out all your other phones") } }
        item { Panel(onClick = { newCode = true }) { Line(Icons.Rounded.Key, "New recovery code", "The old one stops working") } }
        if (logins.isNotEmpty()) { item { Heading("Signed-in phones") }; items(logins, { it.id }) { l -> Panel { Line(Icons.Rounded.PhoneAndroid, l.label.ifBlank { "Phone" }, if (l.current) "This phone" else "Last used ${ago(l.lastUsed)}") { if (!l.current) TextButton({ scope.launch { attempt { app.net.api.endLogin(l.id) }.onFailure { snack.showSnackbar(it.message ?: "It did not work.") }; tick++ } }) { Text("Sign out") } } } } }
        if (events.isNotEmpty()) { item { Heading("Security events") }; item { Panel { events.take(20).forEach { Fact(it.type.replace('_', ' ').replaceFirstChar { c -> c.uppercase() }, "${stamp(it.at)}\n${it.ip.orEmpty()}") } } } }
    }
    if (change) AskText("Change password", "Current password", "Next", type = KeyboardType.Password, onNo = { change = false }) { old = it }
    old?.let { o -> AskText("Change password", "New password", "Save", type = KeyboardType.Password, text = "At least 8 characters.", onNo = { old = null }) { n -> scope.launch { if (n.length < 8) snack.showSnackbar("The new password needs at least 8 characters.") else attempt { app.net.api.changePassword(ChangePasswordBody(o, n)) }.onSuccess { tick++; snack.showSnackbar("Password changed.") }.onFailure { snack.showSnackbar(it.message ?: "It did not work.") } } } }
    if (newCode) AskText("New recovery code", "Password", "Create", type = KeyboardType.Password, onNo = { newCode = false }) { p -> scope.launch { attempt { app.net.api.newRecoveryCode(PasswordBody(p)) }.onSuccess { code = it.recoveryCode }.onFailure { snack.showSnackbar(it.message ?: "It did not work.") } } }
    code?.let { RecoveryCode(it) { code = null } }
}

private fun dur(sec: Long) = when { sec >= 3600 -> "${sec / 3600}h ${(sec % 3600) / 60}m"; sec >= 60 -> "${sec / 60}m"; else -> "${sec}s" }

@Composable fun UsageScreen(d: Device, back: () -> Unit) {
    val app = LocalContext.current.app; val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }; var usage by remember { mutableStateOf<Usage?>(null) }; var error by remember { mutableStateOf<String?>(null) }; val bar = MaterialTheme.colorScheme.primary
    LaunchedEffect(d.id) { attempt { app.net.api.usage(d.id) }.onSuccess { usage = it }.onFailure { error = it.message } }
    ListPage("Screen time on ${d.name}", back, snack) {
        val u = usage
        if (u == null) { if (error == null) item { Loading() } else item { ErrorNote(error!!) { scope.launch { attempt { app.net.api.usage(d.id) }.onSuccess { usage = it } } } } }
        else if (u.items.isEmpty()) item { Empty(Icons.Rounded.Apps, "No screen-time data yet", "Turn on \"App usage\" on ${d.name}. Android asks for a one-time usage-access permission there, and the apps used today appear here.") }
        else {
            item { Text("Today, so far" + (u.at?.let { "  ·  updated ${ago(it, now(30_000))}" } ?: ""), Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            val top = u.items.sortedByDescending { it.seconds }; val max = (top.firstOrNull()?.seconds ?: 1).coerceAtLeast(1)
            item { Panel { top.take(30).forEach { a ->
                Column(Modifier.padding(vertical = 6.dp)) {
                    Row { Text(a.label.ifBlank { a.pkg }, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium); Text(dur(a.seconds), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Spacer(Modifier.height(4.dp)); LinearProgressIndicator({ a.seconds.toFloat() / max }, Modifier.fillMaxWidth().height(6.dp).clip(CircleShape), color = bar, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, drawStopIndicator = {})
                }
            } } }
        }
    }
}

@Composable fun GeofenceScreen(d: Device, back: () -> Unit) {
    val app = LocalContext.current.app; val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }; var zones by remember { mutableStateOf<List<Geofence>>(emptyList()) }; var add by remember { mutableStateOf(false) }; var remove by remember { mutableStateOf<Geofence?>(null) }
    suspend fun load() { attempt { app.net.api.geofences(d.id) }.onSuccess { zones = it } }
    LaunchedEffect(d.id) { load() }
    ListPage("Places for ${d.name}", back, snack) {
        item { Panel { Text("Get an alert when ${d.name} arrives at or leaves a place. The phone must have location sharing on.", color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        item { BigButton("Add this phone's current location", enabled = d.lat != null) { if (d.lat == null) scope.launch { snack.showSnackbar("No location yet for ${d.name}.") } else add = true } }
        if (zones.isNotEmpty()) { item { Heading("Places") }; items(zones, { it.id }) { g -> Panel { Line(Icons.Rounded.MyLocation, g.name, "Within ${if (g.radiusM >= 1000) "%.1f km".format(g.radiusM / 1000.0) else "${g.radiusM} m"}") { IconButton({ remove = g }) { Icon(Icons.Rounded.DeleteOutline, "Delete") } } } } }
    }
    if (add && d.lat != null && d.lng != null) {
        var name by remember { mutableStateOf("") }; var radius by remember { mutableIntStateOf(300) }
        AlertDialog({ add = false }, confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { add = false; scope.launch { attempt { app.net.api.addGeofence(d.id, GeofenceBody(name.trim(), d.lat, d.lng, radius)) }.onSuccess { load() }.onFailure { snack.showSnackbar(it.message ?: "It did not work.") } } }) { Text("Add") } },
            dismissButton = { TextButton({ add = false }) { Text("Cancel") } }, title = { Text("New place") },
            text = { Column { OutlinedTextField(name, { name = it.take(60) }, label = { Text("Name, e.g. Home or School") }, singleLine = true, modifier = Modifier.fillMaxWidth()); Spacer(Modifier.height(12.dp)); Text("Radius", style = MaterialTheme.typography.labelLarge); Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(150, 300, 500, 1000, 2000).forEach { r -> FilterChip(radius == r, { radius = r }, { Text(if (r >= 1000) "${r / 1000}km" else "${r}m") }) } } } })
    }
    remove?.let { g -> Ask("Delete \"${g.name}\"?", "You will no longer get alerts for this place.", "Delete", true, { remove = null }) { scope.launch { attempt { app.net.api.deleteGeofence(g.id) }.onSuccess { load() }.onFailure { snack.showSnackbar(it.message ?: "It did not work.") } } } }
}
