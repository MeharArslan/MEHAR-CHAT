package com.mehar.chat.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mehar.chat.core.*
import com.mehar.chat.data.*
import kotlinx.coroutines.launch

@Composable
internal fun SettingsTab(rt: ChatRuntime, theme: ThemeChoice, setTheme: (ThemeChoice) -> Unit, go: (String) -> Unit) {
    val scope = rememberSafeScope(rt); var leaving by remember { mutableStateOf(false) }; var notices by remember { mutableStateOf(false) }; val me by rt.me.collectAsStateWithLifecycle(); val context = LocalContext.current
    val lines by produceState(emptyList<String>(), notices) { if (notices && value.isEmpty()) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { context.assets.open("open-source-licences.txt").bufferedReader().readText().split("\n\n") } }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        val m = me
        if (m != null) ListItem({ Text(m.name, style = MaterialTheme.typography.titleLarge) }, Modifier.clickable { go("profile") }, supportingContent = { Text(m.about.ifBlank { m.phone }, maxLines = 1) }, leadingContent = { PersonPhoto(rt, m.name, m.id, m.avatar, 64.dp) })
        else ListItem({ Text("Your profile") }, supportingContent = { Text("Loads when you are connected") })
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        ListItem({ Text("Privacy") }, Modifier.clickable { go("privacy") }, supportingContent = { Text("Last seen, photo, read receipts, blocked contacts, app lock") })
        ListItem({ Text("Notifications") }, Modifier.clickable { go("notifications") }, supportingContent = { Text("Message text, lock screen") })
        if (m?.canInvite == true) ListItem({ Text("Invite people") }, Modifier.clickable { go("people") }, supportingContent = { Text("New accounts, lost phones, forgotten passwords") })
        ListItem({ Text("Account") }, Modifier.clickable { go("account") }, supportingContent = { Text("Change password, signed-in phones") })
        ListItem({ Text("Storage and data") }, Modifier.clickable { go("storage") }, supportingContent = { Text("Automatic download, space used") })
        ListItem({ Text("Theme") }, supportingContent = { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { ThemeChoice.entries.forEach { t -> FilterChip(t == theme, { setTheme(t) }, { Text(t.name.lowercase().replaceFirstChar(Char::uppercase)) }) } } })
        var scale by remember { mutableFloatStateOf(rt.textScale) }
        ListItem({ Text("Message text size") }, supportingContent = { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(.88f to "Small", 1f to "Normal", 1.2f to "Large", 1.45f to "Largest").forEach { (v, l) -> FilterChip(scale == v, { scale = v; rt.textScale = v }, { Text(l) }) } } })
        ListItem({ Text("Encryption") }, supportingContent = { Text("Matrix Olm, by vodozemac ${rt.cryptoVersion}") })
        ListItem({ Text("About MEHAR CHAT") }, supportingContent = { Text("Version ${rt.config.version}") })
        ListItem({ Text("Open-source licences") }, Modifier.clickable { notices = true })
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        ListItem({ Text("Mehar Enterprise") }, Modifier.clickable {
            runCatching { context.startActivity(android.content.Intent().setClassName(context, "com.mehar.chat.app.AdminActivity")) }
        }, supportingContent = { Text("Sign in with Google for monitoring, backup and vault (admin)") })
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        ListItem({ Text("Log out", color = MaterialTheme.colorScheme.error) }, Modifier.clickable { leaving = true }, supportingContent = { Text("Messages stay on this phone and open again with your password.") })
    }
    if (notices) AlertDialog({ notices = false }, { TextButton({ notices = false }) { Text("Close") } }, title = { Text("Open-source licences") }, text = { LazyColumn { items(lines) { Text(it, style = MaterialTheme.typography.bodySmall) } } })
    if (leaving) AlertDialog({ leaving = false }, { TextButton({ leaving = false; scope.launch { rt.logout() } }) { Text("Log out") } }, dismissButton = { TextButton({ leaving = false }) { Text("Cancel") } }, title = { Text("Log out of MEHAR CHAT?") })
}

@Composable
internal fun SettingsPage(rt: ChatRuntime, page: String, go: (String) -> Unit, open: (String) -> Unit, back: () -> Unit) = when (page) {
    "profile" -> ProfilePage(rt, back)
    "privacy" -> PrivacyPage(rt, go, back)
    "blocked" -> BlockedPage(rt, back)
    "account" -> AccountPage(rt, back)
    "storage" -> StoragePage(rt, back)
    "people" -> PeoplePage(rt, open, back)
    else -> NotificationsPage(rt, back)
}

@Composable
private fun ProfilePage(rt: ChatRuntime, back: () -> Unit) {
    val scope = rememberSafeScope(rt); val snack = remember { SnackbarHostState() }; val me by rt.me.collectAsStateWithLifecycle(); var busy by remember { mutableStateOf(false) }; var editing by remember { mutableStateOf<String?>(null) }
    fun run(block: suspend () -> Unit) { scope.launch { busy = true; val e = try { attempt(block) } finally { busy = false }; e?.let { snack.showSnackbar(it) } } }
    var crop by rememberSaveable { mutableStateOf<android.net.Uri?>(null) }; var look by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) crop = uri }
    crop?.let { CropPhoto(rt, it) { crop = null }; return }
    me?.let { m -> if (look && m.avatar != null) { PhotoViewer(rt, m.name, m.id, m.avatar!!) { look = false }; return } }
    SubPage("Profile", back, snack) { pad ->
        val m = me
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState())) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (m == null) { Text("Connect to the internet to see your profile.", Modifier.padding(16.dp)); return@Column }
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(if (m.avatar != null) Modifier.clickable(onClickLabel = "Show photo") { look = true } else Modifier) { PersonPhoto(rt, m.name, m.id, m.avatar, 160.dp) }
                Row {
                    TextButton({ rt.appLock.expectReturn = true; pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, enabled = !busy) { Text(if (m.avatar == null) "Add photo" else "Change photo") }
                    if (m.avatar != null) TextButton({ run { rt.setPhoto(null) } }, enabled = !busy) { Text("Remove") }
                }
            }
            ListItem({ Text(m.name) }, Modifier.clickable { editing = "Name" }, overlineContent = { Text("Name") })
            ListItem({ Text(m.about.ifBlank { "Add a few words about yourself" }) }, Modifier.clickable { editing = "About" }, overlineContent = { Text("About") })
            ListItem({ Text(m.phone) }, overlineContent = { Text("Phone") })
        }
    }
    val m = me
    editing?.let { what -> if (m != null) {
        var text by remember(what) { mutableStateOf(if (what == "Name") m.name else m.about) }; val max = if (what == "Name") 60 else 140
        AlertDialog({ editing = null }, { TextButton({ editing = null; run { if (what == "Name") rt.updateMe(name = text.trim()) else rt.updateMe(about = text.trim()) } }, enabled = what == "About" || text.isNotBlank()) { Text("Save") } },
            dismissButton = { TextButton({ editing = null }) { Text("Cancel") } }, title = { Text(what) },
            text = { OutlinedTextField(text, { text = it.take(max) }, supportingText = { Text("${text.length} of $max") }, singleLine = what == "Name", keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)) })
    } }
}

private val Audience.label get() = when (this) { Audience.EVERYONE -> "Everyone"; Audience.CHATS -> "People I chat with"; Audience.NOBODY -> "Nobody" }
private class Ask(val title: String, val options: @Composable () -> Unit)
private val LOCKS = listOf(-1 to "Off", 0 to "Immediately", 1 to "After 1 minute", 30 to "After 30 minutes")

@Composable
private fun PrivacyPage(rt: ChatRuntime, go: (String) -> Unit, back: () -> Unit) {
    val scope = rememberSafeScope(rt); val snack = remember { SnackbarHostState() }; val me by rt.me.collectAsStateWithLifecycle()
    var choosing by remember { mutableStateOf<Ask?>(null) }; var busy by remember { mutableStateOf(false) }; var lock by remember { mutableIntStateOf(if (rt.appLock.on) rt.appLock.after else -1) }
    var blocked by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) { attempt { rt.loadMe(); blocked = rt.api.blocked().size }?.let { snack.showSnackbar(it) } }
    fun save(block: suspend () -> Unit) { scope.launch { busy = true; val e = try { attempt(block) } finally { busy = false }; e?.let { snack.showSnackbar(it) } } }
    SubPage("Privacy", back, snack) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth().height(4.dp)) { if (busy) LinearProgressIndicator(Modifier.fillMaxWidth()) }
            val m = me
            if (m == null) Text("Connect to the internet to change who can see your information.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else {
                Heading("Who can see my personal info")
                @Composable fun row(title: String, now: Audience, set: suspend (Audience) -> Unit) = ListItem({ Text(title) }, Modifier.clickable(enabled = !busy) {
                    choosing = Ask(title) { Audience.entries.forEach { a -> Choice(a.label, a == now) { choosing = null; if (a != now) save { set(a) } } } }
                }, supportingContent = { Text(now.label) })
                if (!m.special) row("Last seen and online", m.lastSeen) { rt.updateMe(lastSeen = it) }
                row("Profile photo", m.photo) { rt.updateMe(photo = it) }
                row("About", m.aboutVisible) { rt.updateMe(aboutVisible = it) }
                ListItem({ Text("Read receipts") }, supportingContent = { Text("If turned off, you won't send or receive blue ticks.") }, trailingContent = { Switch(m.readReceipts, { yes -> save { rt.updateMe(readReceipts = yes) } }, enabled = !busy) })
            }
            if (m?.special == true) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp)); Heading("Special privacy, only on your account")
                @Composable fun switch(title: String, text: String, on: Boolean, set: suspend (Boolean) -> Unit) = ListItem({ Text(title) }, supportingContent = { Text(text) }, trailingContent = { Switch(on, { yes -> save { set(yes) } }, enabled = !busy) })
                fun who(yes: Boolean) = if (yes) Audience.EVERYONE else Audience.NOBODY
                switch("Show when I am online", if (m.online != Audience.NOBODY) "People you chat with see \"online\"." else if (m.lastSeen != Audience.NOBODY) "They see only your last seen, even while you are online." else "They see neither online nor last seen.", m.online != Audience.NOBODY) { rt.updateMe(online = who(it)) }
                switch("Show my last seen", if (m.lastSeen != Audience.NOBODY) "They see when you last had the app open." else "Hidden.", m.lastSeen != Audience.NOBODY) { rt.updateMe(lastSeen = who(it)) }
                switch("Show typing and recording", if (m.typing) "They see \"typing…\" and \"recording audio…\"." else "Hidden.", m.typing) { rt.updateMe(typing = it) }
                Text("What you hide from others, you also do not see of them.", Modifier.padding(16.dp, 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            ListItem({ Text("Blocked contacts") }, Modifier.clickable { go("blocked") }, supportingContent = { blocked?.let { Text(if (it == 0) "None" else "$it") } })
            ListItem({ Text("App lock") }, Modifier.clickable {
                if (!rt.appLock.possible) scope.launch { snack.showSnackbar("First set a PIN, pattern or fingerprint in your phone's settings.") }
                else choosing = Ask("App lock") { LOCKS.forEach { (min, label) -> Choice(label, min == lock) { choosing = null; lock = min; rt.appLock.after = min } } }
            }, supportingContent = { Text(LOCKS.first { it.first == lock }.second + " · uses your phone's fingerprint, face or screen lock") })
        }
    }
    choosing?.let { a -> AlertDialog({ choosing = null }, { TextButton({ choosing = null }) { Text("Cancel") } }, title = { Text(a.title) }, text = { Column { a.options() } }) }
}

@Composable
private fun Choice(label: String, on: Boolean, pick: () -> Unit) = Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(on, role = Role.RadioButton, onClick = pick), verticalAlignment = Alignment.CenterVertically) {
    RadioButton(on, null); Spacer(Modifier.width(16.dp)); Text(label)
}

@Composable
private fun BlockedPage(rt: ChatRuntime, back: () -> Unit) {
    val scope = rememberSafeScope(rt); var list by remember { mutableStateOf<List<Pair<String, String>>?>(null) }; var problem by remember { mutableStateOf<String?>(null) }; val known by rt.known.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { problem = attempt { list = rt.api.blocked() } }
    SubPage("Blocked contacts", back) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            problem?.let { item("p") { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) } }
            if (list?.isEmpty() == true) item("none") { Text("Nobody is blocked. To block someone, open the chat and tap the name at the top.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(list.orEmpty(), { it.first }) { (id, name) ->
                val shown = known[id]?.name ?: name
                ListItem({ Text(shown) }, leadingContent = { Avatar(shown, id) }, trailingContent = { TextButton({ scope.launch { problem = attempt { rt.block(id, false); list = rt.api.blocked() } } }) { Text("Unblock") } })
            }
        }
    }
}

@Composable
private fun NotificationsPage(rt: ChatRuntime, back: () -> Unit) {
    var lock by remember { mutableStateOf(rt.notifications.showOnLockScreen) }; var show by remember { mutableStateOf(rt.notifications.showPreview) }
    SubPage("Notifications", back) { pad ->
        Column(Modifier.padding(pad)) {
            ListItem({ Text("Message text in notifications") }, supportingContent = { Text(if (show) "Name, photo and text are shown." else "Only the name and \"New message\" are shown.") }, trailingContent = { Switch(show, { show = it; rt.notifications.showPreview = it; rt.redrawNotifications() }) })
            if (show) ListItem({ Text("Show messages on lock screen") }, supportingContent = { Text(if (lock) "The text can be read while the phone is locked." else "While the phone is locked: only the name and \"New message\".") }, trailingContent = { Switch(lock, { lock = it; rt.notifications.showOnLockScreen = it; rt.redrawNotifications() }) })
            HorizontalDivider(Modifier.padding(vertical = 8.dp)); Heading("When the app is closed")
            var stay by remember { mutableStateOf(rt.stayConnected) }; var battery by remember { mutableStateOf(rt.batteryAllowed) }; val context = LocalContext.current
            androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { battery = rt.batteryAllowed; onPauseOrDispose { } }
            ListItem({ Text("Receive messages at once") }, supportingContent = { Text("Stays connected in the background. You are not shown as online. Uses a little more battery, and Android shows a silent notice.") }, trailingContent = { Switch(stay, { stay = it; rt.stayConnected = it }) })
            if (stay) ListItem({ Text(if (battery) "Allowed to work in the background" else "Allow working in the background") }, if (battery) Modifier else Modifier.clickable { askBattery(context, rt) }, supportingContent = { Text(if (battery) "Android will not put the connection to sleep." else "Without this, Android may delay messages while the screen is off. Tap to allow.") })
        }
    }
}

@Composable
private fun AccountPage(rt: ChatRuntime, back: () -> Unit) {
    val scope = rememberSafeScope(rt); val snack = remember { SnackbarHostState() }; var old by remember { mutableStateOf("") }; var new by remember { mutableStateOf("") }; var again by remember { mutableStateOf("") }; var error by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }
    var phones by remember { mutableStateOf<List<SignedInPhone>>(emptyList()) }; var out by remember { mutableStateOf<SignedInPhone?>(null) }
    LaunchedEffect(Unit) { error = attempt { phones = rt.api.phones() } }
    SubPage("Account", back, snack) { pad ->
        Column(Modifier.padding(pad).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Text("Change password", style = MaterialTheme.typography.titleMedium); Spacer(Modifier.height(8.dp))
            Text("With a password you can sign in on a new phone without a code. If you still have a PIN, enter it as the current password.", color = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.height(12.dp))
            PasswordField("Current password or PIN", old) { old = it }; PasswordField("New password", new) { new = it }; PasswordField("New password again", again, androidx.compose.ui.text.input.ImeAction.Done) { again = it }; Problem(error)
            Wide(if (busy) "Saving…" else "Save password", !busy && old.isNotEmpty() && new.isNotEmpty()) {
                error = passwordProblem(new, again); if (error == null) { busy = true; scope.launch { error = attempt { rt.api.changePassword(old, new) }; busy = false; if (error == null) { old = ""; new = ""; again = ""; snack.showSnackbar("Password changed. Other phones have to sign in again.") } } }
            }
            HorizontalDivider(Modifier.padding(vertical = 20.dp)); Text("Signed-in phones", style = MaterialTheme.typography.titleMedium)
            phones.forEach { p -> ListItem({ Text(p.name) }, supportingContent = { Text(if (p.current) "This phone" else "Last used " + listTime(p.lastActive)) }, trailingContent = { if (!p.current) TextButton({ out = p }) { Text("Sign out") } }) }
        }
    }
    out?.let { p -> AlertDialog({ out = null }, { TextButton({ out = null; scope.launch { error = attempt { rt.api.signOutPhone(p.id); phones = rt.api.phones() } } }) { Text("Sign out") } }, dismissButton = { TextButton({ out = null }) { Text("Cancel") } }, title = { Text("Sign out ${p.name}?") }, text = { Text("That phone gets no more messages. Messages already on it stay there until the app is removed.") }) }
}

@Composable
private fun StoragePage(rt: ChatRuntime, back: () -> Unit) {
    var auto by remember { mutableIntStateOf(rt.autoLoadOn) }; val used by produceState<Long?>(null) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { rt.media.used() } }
    SubPage("Storage and data", back) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState())) {
            Heading("Download photos and voice messages automatically")
            Column(Modifier.padding(horizontal = 16.dp)) { listOf(2 to "Always", 1 to "Only on Wi-Fi", 0 to "Never").forEach { (v, l) -> Choice(l, v == auto) { auto = v; rt.autoLoadOn = v } } }
            Text("Videos, audio files and documents are downloaded when you tap them.", Modifier.padding(16.dp, 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ListItem({ Text("Photos, voice messages and files") }, supportingContent = { Text(used?.let(::size) ?: "Counting…") })
            Text("Files are kept encrypted on this phone. To free space, delete the messages or the chat. The server erases files after 30 days.", Modifier.padding(16.dp, 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@android.annotation.SuppressLint("BatteryLife") // a messenger that has to be reachable; the person decides
internal fun askBattery(c: android.content.Context, rt: ChatRuntime) {
    rt.appLock.expectReturn = true
    try { c.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.fromParts("package", c.packageName, null))) }
    catch (_: android.content.ActivityNotFoundException) { try { c.startActivity(android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: android.content.ActivityNotFoundException) {} }
}
