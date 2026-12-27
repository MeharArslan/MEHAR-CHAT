@file:OptIn(ExperimentalMaterial3Api::class)
package com.mehar.monitor.parent

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.flow.MutableStateFlow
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

private class Tab(val route: String, val label: String, val icon: ImageVector)
private val tabs = listOf(Tab("home", "Home", Icons.Rounded.Home), Tab("devices", "Devices", Icons.Rounded.Devices), Tab("activity", "Activity", Icons.Rounded.History), Tab("alerts", "Alerts", Icons.Rounded.Notifications), Tab("more", "More", Icons.Rounded.Apps))

fun NavHostController.tab(route: String) = navigate(route) { popUpTo(graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true }

@Composable fun ParentApp(asked: MutableStateFlow<String?>) {
    val app = LocalContext.current.app; val nav = rememberNavController(); val entry by nav.currentBackStackEntryAsState(); val route = entry?.destination?.route; val unread by app.repo.unread.collectAsStateWithLifecycle(); val want by asked.collectAsStateWithLifecycle()
    val devices by app.repo.devices.collectAsStateWithLifecycle(null)
    LaunchedEffect(Unit) { app.repo.open() }
    LaunchedEffect(want) { want?.let { nav.tab(it); asked.value = null } }
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) { if (Build.VERSION.SDK_INT >= 33 && !app.notices.enabled) notify.launch(Manifest.permission.POST_NOTIFICATIONS) }
    Scaffold(contentWindowInsets = WindowInsets(0), bottomBar = {
        if (tabs.any { it.route == route }) NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) { tabs.forEach { t -> NavigationBarItem(route == t.route, { nav.tab(t.route) }, { BadgedBox({ if (t.route == "alerts" && unread > 0) Badge { Text(if (unread > 99) "99+" else "$unread") } }) { Icon(t.icon, null) } }, label = { Text(t.label) }) } }
    }) { pad ->
        val back: () -> Unit = { nav.popBackStack() }
        /** Screens about one device close by themselves when it was unlinked. */
        @Composable fun of(id: String?, content: @Composable (Device) -> Unit) { val list = devices ?: return Loading(); val d = list.firstOrNull { it.id == id }; if (d != null) content(d) else LaunchedEffect(Unit) { nav.popBackStack() } }
        NavHost(nav, "home", Modifier.padding(pad).consumeWindowInsets(pad)) {
            composable("home") { HomeScreen(devices, nav) }
            composable("devices") { DevicesScreen(devices, nav) }
            composable("activity") { ActivityScreen(devices.orEmpty()) }
            composable("alerts") { AlertsScreen() }
            composable("more") { MoreScreen(devices.orEmpty(), nav) }
            composable("pair") { PairScreen(devices, back) }
            composable("media") { MediaScreen(back) }
            composable("sessions") { SessionsScreen(back) }
            composable("settings") { SettingsScreen(back) }
            composable("security") { SecurityScreen(back) }
            composable("about") { AboutScreen(back) }
            composable("device/{id}") { e -> of(e.arguments?.getString("id")) { DeviceScreen(it, nav, back) } }
            composable("camera/{id}") { e -> of(e.arguments?.getString("id")) { CameraScreen(it, back) } }
            composable("mic/{id}") { e -> of(e.arguments?.getString("id")) { MicScreen(it, back) } }
            composable("location/{id}") { e -> of(e.arguments?.getString("id")) { LocationScreen(it, back) } }
            composable("battery/{id}") { e -> of(e.arguments?.getString("id")) { BatteryScreen(it, back) } }
            composable("screen/{id}") { e -> of(e.arguments?.getString("id")) { ScreenScreen(it, back) } }
            composable("usage/{id}") { e -> of(e.arguments?.getString("id")) { UsageScreen(it, back) } }
            composable("geofences/{id}") { e -> of(e.arguments?.getString("id")) { GeofenceScreen(it, back) } }
        }
    }
}

@Composable fun batteryColor(d: Device): Color { val s = LocalSignals.current; return when { d.battery == null -> MaterialTheme.colorScheme.outline; d.charging == true -> s.good; d.battery <= d.lowBattery -> s.live; else -> MaterialTheme.colorScheme.onSurface } }
fun batteryText(d: Device) = d.battery?.let { "$it%" + if (d.charging == true) ", charging" else "" } ?: "Unknown"
@Composable fun OnlinePill(d: Device) { val s = LocalSignals.current; if (d.session != null) Pill(when (d.session.kind) { "camera" -> "Camera live"; "screen" -> "Screen live"; else -> "Mic live" }, s.live) else if (d.online) Pill("Online", s.good) else Pill("Offline", MaterialTheme.colorScheme.outline) }

@Composable private fun Stat(modifier: Modifier, icon: ImageVector, value: String, label: String, tint: Color, onClick: () -> Unit) = Card(onClick, modifier, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) { Icon(icon, null, Modifier.size(22.dp), tint = tint); Spacer(Modifier.height(12.dp)); Text(value, style = MaterialTheme.typography.headlineSmall, maxLines = 1); Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
}

@Composable private fun HomeScreen(list: List<Device>?, nav: NavHostController) {
    val app = LocalContext.current.app; val scope = rememberCoroutineScope(); val connected by app.live.connected.collectAsStateWithLifecycle(); val recent by app.repo.recent.collectAsStateWithLifecycle(); val loaded by app.repo.loaded.collectAsStateWithLifecycle(); val s = LocalSignals.current; val devices = list.orEmpty()
    ListPage("Hello, ${app.store.name.substringBefore(' ')}", actions = { Box(Modifier.padding(end = 16.dp)) { if (connected) Pill("Server", s.good) else Pill("Connecting", s.warn) } }) {
        if (devices.isEmpty()) item("none") { if (list == null || loaded == null) Loading() else if (loaded != "") ErrorNote(loaded.orEmpty()) { scope.launch { app.repo.refresh() } } else Empty(Icons.Rounded.AddLink, "No phone linked yet", "Install this app on the other phone, choose \"This phone will be monitored\" and scan your code.", "Show my code") { nav.navigate("pair") } }
        else {
            // Whatever is live right now comes before everything else.
            items(devices.filter { it.session != null }, { "live" + it.id }) { d -> val k = d.session!!.kind
                val route = when (k) { "camera" -> "camera/"; "screen" -> "screen/"; else -> "mic/" }; val icon = when (k) { "camera" -> Icons.Rounded.Videocam; "screen" -> Icons.Rounded.ScreenShare; else -> Icons.Rounded.Mic }; val what = when (k) { "camera" -> "Camera"; "screen" -> "Screen"; else -> "Microphone" }
                Panel(onClick = { nav.navigate(route + d.id) }, color = s.live) { Row(verticalAlignment = Alignment.CenterVertically) { Icon(icon, null, tint = Color.White); Spacer(Modifier.width(12.dp)); Text("$what is live on ${d.name}", Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium); Text(clock(now() - millis(d.session.since)), color = Color.White) } } }
            item("s1") { Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Stat(Modifier.weight(1f), Icons.Rounded.Devices, "${devices.size}", "Linked phones", MaterialTheme.colorScheme.primary) { nav.tab("devices") }
                Stat(Modifier.weight(1f), Icons.Rounded.Wifi, "${devices.count { it.online }}", "Online, ${devices.count { !it.online }} offline", s.good) { nav.tab("devices") }
            } }
            item("s2") { val low = devices.filter { it.battery != null }.minByOrNull { it.battery!! }; val sharing = devices.count { it.locationOn && it.can("location") }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Stat(Modifier.weight(1f), Icons.Rounded.BatteryFull, low?.let { "${it.battery}%" } ?: "-", if (devices.size > 1) "Lowest: ${low?.name ?: "-"}" else "Battery", low?.let { batteryColor(it) } ?: s.warn) { low?.let { nav.navigate("battery/${it.id}") } }
                    Stat(Modifier.weight(1f), Icons.Rounded.LocationOn, "$sharing", "Sharing location", s.info) { (devices.firstOrNull { it.can("location") } ?: devices.first()).let { nav.navigate("location/${it.id}") } }
                } }
            item("h1") { Heading("Phones", "Add") { nav.navigate("pair") } }
            items(devices, { it.id }) { DeviceCard(it, nav) }
            if (recent.isNotEmpty()) { item("h2") { Heading("Recent activity", "See all") { nav.tab("activity") } }; item("recent") { Panel { recent.take(5).forEach { HappeningLine(it) } } } }
        }
    }
}

@Composable fun DeviceCard(d: Device, nav: NavHostController) = Panel(onClick = { nav.navigate("device/${d.id}") }) {
    Line(Icons.Rounded.PhoneAndroid, d.name, if (d.online) "${batteryText(d)}  ·  ${d.network}" else "Last seen ${ago(d.lastSeen, now(30_000))}", if (d.online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline) { OnlinePill(d) }
    Spacer(Modifier.height(12.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        @Composable fun quick(icon: ImageVector, what: String, route: String) = FilledTonalIconButton({ nav.navigate("$route/${d.id}") }, Modifier.weight(1f).height(46.dp), shape = MaterialTheme.shapes.small) { Icon(icon, "$what, ${d.name}") }
        quick(Icons.Rounded.Videocam, "Camera", "camera"); quick(Icons.Rounded.Mic, "Microphone", "mic"); quick(Icons.Rounded.LocationOn, "Location", "location"); quick(Icons.Rounded.BatteryFull, "Battery", "battery")
    }
}

@Composable private fun DevicesScreen(list: List<Device>?, nav: NavHostController) = ListPage("Devices", actions = { TextButton({ nav.navigate("pair") }) { Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(4.dp)); Text("Add") } }) {
    if (list == null) item { Loading() } else if (list.isEmpty()) item { Empty(Icons.Rounded.PhoneAndroid, "No phone linked yet", "Add a phone with a code that is valid for 10 minutes.", "Add a phone") { nav.navigate("pair") } } else items(list, { it.id }) { DeviceCard(it, nav) }
}

@Composable private fun MoreScreen(devices: List<Device>, nav: NavHostController) { var asked by remember { mutableStateOf<String?>(null) }; ListPage("More") {
    @Composable fun row(icon: ImageVector, title: String, sub: String, onClick: () -> Unit) = Panel(onClick = onClick) { Line(icon, title, sub) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) } }
    fun open(route: String) { when (devices.size) { 0 -> nav.navigate("pair"); 1 -> nav.navigate("$route/${devices[0].id}"); else -> asked = route } }
    item { row(Icons.Rounded.Videocam, "Camera", "Live picture, photos and recording") { open("camera") } }
    item { row(Icons.Rounded.Mic, "Microphone", "Listen without the camera") { open("mic") } }
    item { row(Icons.Rounded.LocationOn, "Location", "Map and history") { open("location") } }
    item { row(Icons.Rounded.BatteryFull, "Battery", "Level, temperature and alerts") { open("battery") } }
    item { row(Icons.Rounded.ScreenShare, "Screen share", "See the phone's screen") { open("screen") } }
    item { row(Icons.Rounded.Apps, "Screen time", "Which apps were used today") { open("usage") } }
    item { row(Icons.Rounded.MyLocation, "Places & alerts", "Arrive and leave alerts") { open("geofences") } }
    item { row(Icons.Rounded.PhotoLibrary, "Photos and recordings", "Saved on this phone") { nav.navigate("media") } }
    item { row(Icons.Rounded.Timer, "Session history", "Every camera and microphone session") { nav.navigate("sessions") } }
    item { row(Icons.Rounded.Settings, "Settings", "Theme, data and account") { nav.navigate("settings") } }
    item { row(Icons.Rounded.Security, "Security", "Password, signed-in phones, events") { nav.navigate("security") } }
    item { row(Icons.Rounded.Info, "About", "How it works and what Android limits") { nav.navigate("about") } }
    item { asked?.let { r -> AlertDialog({ asked = null }, { TextButton({ asked = null }) { Text("Cancel") } }, title = { Text("Which phone?") }, text = { Column { devices.forEach { d -> Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable { asked = null; nav.navigate("$r/${d.id}") }.padding(vertical = 12.dp)) { Text(d.name, Modifier.weight(1f)); OnlinePill(d) } } } }) } }
} }

@Composable private fun DeviceScreen(d: Device, nav: NavHostController, back: () -> Unit) {
    val app = LocalContext.current.app; val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }; var rename by remember { mutableStateOf(false) }; var remove by remember { mutableStateOf(false) }; var wipe by remember { mutableStateOf(false) }; var pwd by remember { mutableStateOf(false) }; val s = LocalSignals.current
    fun run(done: String?, block: suspend () -> Result<*>) { scope.launch { block().onFailure { snack.showSnackbar(it.message ?: "It did not work.") }.onSuccess { if (done != null) snack.showSnackbar(done) } } }
    ListPage(d.name, back, snack, { IconButton({ rename = true }) { Icon(Icons.Rounded.Edit, "Rename") } }) {
        item { Panel { Line(Icons.Rounded.PhoneAndroid, d.model.ifBlank { d.name }, d.android) { OnlinePill(d) }; if (d.online && d.service == "limited") { Spacer(Modifier.height(12.dp)); Text("Camera and microphone need one tap on that phone first. Android asks for this after a restart.", color = s.warn) } } }
        item { Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Stat(Modifier.weight(1f), Icons.Rounded.Videocam, "Camera", if (d.can("camera")) "Allowed" else "Not allowed", s.info) { nav.navigate("camera/${d.id}") }; Stat(Modifier.weight(1f), Icons.Rounded.Mic, "Listen", if (d.can("microphone")) "Allowed" else "Not allowed", s.info) { nav.navigate("mic/${d.id}") } } }
        item { Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Stat(Modifier.weight(1f), Icons.Rounded.LocationOn, "Location", if (!d.can("location")) "Not allowed" else if (!d.locationOn) "Stopped" else ago(d.locationAt), MaterialTheme.colorScheme.primary) { nav.navigate("location/${d.id}") }; Stat(Modifier.weight(1f), Icons.Rounded.BatteryFull, d.battery?.let { "$it%" } ?: "-", if (d.charging == true) "Charging" else "Battery", batteryColor(d)) { nav.navigate("battery/${d.id}") } } }
        item { Panel {
            Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable { nav.navigate("screen/${d.id}") }) { Line(Icons.Rounded.ScreenShare, "Screen share", "See the phone's screen (it approves once)") { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) } }; HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable { nav.navigate("usage/${d.id}") }) { Line(Icons.Rounded.Apps, "Screen time", "Which apps were used today") { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) } }; HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable { nav.navigate("geofences/${d.id}") }) { Line(Icons.Rounded.MyLocation, "Places & alerts", "Get told on arrival or leaving") { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) } }
        } }
        item { Heading("Status") }
        item { Panel { Fact("Last seen", if (d.online) "Now" else stamp(d.lastSeen)); Fact("Last synchronization", stamp(d.lastSync)); Fact("Network", d.network); Fact("Monitoring service", when (d.service) { "ready" -> "Ready"; "limited" -> "Needs a tap"; else -> "Off" }); Fact("Login email", d.email); Fact("Linked since", stamp(d.linkedAt)); Fact("Device ID", d.id.take(8)) } }
        item { Heading("Permissions") }
        item { Panel { listOf("camera" to "Camera", "microphone" to "Microphone", "location" to "Location", "background_location" to "Location after restart", "notifications" to "Notifications").forEach { (k, label) -> val p = d.permissions[k]; Fact(label, when { p == null -> "Unknown"; p.on -> "On"; !p.granted -> "Blocked by Android"; else -> "Switched off by the user" }) }; Text("These can be changed only on that phone.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        item { Spacer(Modifier.height(4.dp)); OutlinedButton({ pwd = true }, Modifier.fillMaxWidth().height(50.dp)) { Text("Change login password") } }
        item { OutlinedButton({ wipe = true }, Modifier.fillMaxWidth().height(50.dp)) { Text("Delete location and battery history") } }
        item { OutlinedButton({ remove = true }, Modifier.fillMaxWidth().height(50.dp), colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Unlink this phone") } }
    }
    if (rename) AskText("Rename", "Name", "Save", d.name, onNo = { rename = false }) { v -> run("Renamed") { app.repo.patch(d.id, DevicePatch(name = v.take(60))) } }
    if (pwd) AskText("Change login password", "New password (min 8)", "Save", type = KeyboardType.Password, text = "The monitored phone will need to sign in again with the new password.", onNo = { pwd = false }) { v -> if (v.length < 8) scope.launch { snack.showSnackbar("At least 8 characters.") } else run("Password changed") { attempt { app.net.api.setDevicePassword(d.id, DevicePasswordBody(v)) } } }
    if (wipe) Ask("Delete the history?", "All saved places and battery values of ${d.name} are deleted from the server. This cannot be undone.", "Delete", true, { wipe = false }) { run("History deleted") { app.repo.deleteHistory(d.id) } }
    if (remove) Ask("Unlink ${d.name}?", "You can no longer see this phone. To link it again you need a new code and the user's consent.", "Unlink", true, { remove = false }) { run(null) { app.repo.unlink(d.id) } }
}

@Composable private fun PairScreen(devices: List<Device>?, back: () -> Unit) {
    val app = LocalContext.current.app; val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }; var email by rememberSaveable { mutableStateOf("") }; var pw by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }; var made by remember { mutableStateOf<Pair<String, String>?>(null) }
    Form("Add a phone", back) {
        Text("Make an account for the phone you want to monitor. On that phone, install the app, choose \"This phone will be monitored\", and sign in with these details. It appears here as soon as it signs in.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Field(name, { name = it }, "Name for this phone")
        Field(email, { email = it }, "Account email", KeyboardType.Email)
        Field(pw, { pw = it }, "Password (min 8)", KeyboardType.Password, ime = ImeAction.Done)
        error?.let { ErrorNote(it) }
        BigButton("Create account", busy, name.isNotBlank() && email.isNotBlank() && pw.length >= 8) {
            busy = true; error = null
            scope.launch { attempt { app.net.api.createDevice(CreateDeviceBody(name.trim(), email.trim(), pw)) }.onSuccess { made = email.trim() to pw; app.repo.refresh() }.onFailure { error = it.message }; busy = false }
        }
    }
    made?.let { pair -> AlertDialog({ back() }, { TextButton({ back() }) { Text("Done") } }, title = { Text("Account made") }, text = {
        Column { Text("Sign in on the phone to be monitored with:"); Spacer(Modifier.height(10.dp))
            androidx.compose.foundation.text.selection.SelectionContainer { Column { Text("Server:  ${app.store.server.removePrefix("https://")}"); Text("Email:  ${pair.first}"); Text("Password:  ${pair.second}") } } }
    }) }
}

@Composable private fun AboutScreen(back: () -> Unit) = ListPage("About", back) {
    item { Panel { Text("Always open, never hidden", style = MaterialTheme.typography.titleMedium); Spacer(Modifier.height(6.dp)); Text("The other phone shows a notification while monitoring is on, a second one for every camera or microphone session, and Android's own dot. Its user can stop a session or remove the link.") } }
    item { Panel { Text("What Android limits", style = MaterialTheme.typography.titleMedium); Spacer(Modifier.height(6.dp)); Text("•  After a restart, camera and microphone need one tap on that phone.\n•  If that phone is off, offline, or the app was force-stopped, nothing can be opened.\n•  Some brands stop apps to save battery. The other phone shows how to allow it.\n•  Alerts while this app is closed can arrive 15 minutes late or more.") } }
    item { Panel { Text("Where data lives", style = MaterialTheme.typography.titleMedium); Spacer(Modifier.height(6.dp)); Text("Picture and sound go directly between the phones, or through your own relay when the networks need it. They are not stored on the server. Photos and recordings are saved only on this phone. Maps: © OpenStreetMap contributors.") } }
    item { Panel { Fact("Version", com.mehar.chat.app.BuildConfig.VERSION_NAME); Fact("Server", LocalContext.current.app.store.server.removePrefix("https://")) } }
}
