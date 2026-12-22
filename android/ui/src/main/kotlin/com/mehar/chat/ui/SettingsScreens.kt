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
    val scope = rememberCoroutineScope(); var leaving by remember { mutableStateOf(false) }; var notices by remember { mutableStateOf(false) }; val me by rt.me.collectAsStateWithLifecycle(); val context = LocalContext.current
    val lines by produceState(emptyList<String>(), notices) { if (notices && value.isEmpty()) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { context.assets.open("open-source-licences.txt").bufferedReader().readText().split("\n\n") } }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        val m = me
        if (m != null) ListItem({ Text(m.name, style = MaterialTheme.typography.titleLarge) }, Modifier.clickable { go("profile") }, supportingContent = { Text(m.about.ifBlank { m.phone }, maxLines = 1) }, leadingContent = { PersonPhoto(rt, m.name, m.id, m.avatar, 64.dp) })
        else ListItem({ Text("Your profile") }, supportingContent = { Text("Loads when you are connected") })
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        ListItem({ Text("Privacy") }, Modifier.clickable { go("privacy") }, supportingContent = { Text("Last seen, photo, read receipts, blocked contacts, app lock") })
        ListItem({ Text("Notifications") }, Modifier.clickable { go("notifications") }, supportingContent = { Text("Message text, lock screen") })
        if (m?.canInvite == true) ListItem({ Text("Invite people") }, Modifier.clickable { go("people") }, supportingContent = { Text("New accounts, lost phones, forgotten PINs") })
        ListItem({ Text("Theme") }, supportingContent = { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { ThemeChoice.entries.forEach { t -> FilterChip(t == theme, { setTheme(t) }, { Text(t.name.lowercase().replaceFirstChar(Char::uppercase)) }) } } })
        ListItem({ Text("Encryption") }, supportingContent = { Text("Matrix Olm, by vodozemac ${rt.cryptoVersion}") })
        ListItem({ Text("Open-source licences") }, Modifier.clickable { notices = true })
        ListItem({ Text("Log out", color = MaterialTheme.colorScheme.error) }, Modifier.clickable { leaving = true }, supportingContent = { Text("Messages stay on this phone and open again with your PIN.") })
    }
    if (notices) AlertDialog({ notices = false }, { TextButton({ notices = false }) { Text("Close") } }, title = { Text("Open-source licences") }, text = { LazyColumn { items(lines) { Text(it, style = MaterialTheme.typography.bodySmall) } } })
    if (leaving) AlertDialog({ leaving = false }, { TextButton({ leaving = false; scope.launch { rt.logout() } }) { Text("Log out") } }, dismissButton = { TextButton({ leaving = false }) { Text("Cancel") } }, title = { Text("Log out of MEHAR CHAT?") })
}

@Composable
internal fun SettingsPage(rt: ChatRuntime, page: String, go: (String) -> Unit, open: (String) -> Unit, back: () -> Unit) = when (page) {
    "profile" -> ProfilePage(rt, back)
    "privacy" -> PrivacyPage(rt, go, back)
    "blocked" -> BlockedPage(rt, back)
    "people" -> PeoplePage(rt, open, back)
    else -> NotificationsPage(rt, back)
}

@Composable
private fun ProfilePage(rt: ChatRuntime, back: () -> Unit) {
    val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }; val me by rt.me.collectAsStateWithLifecycle(); var busy by remember { mutableStateOf(false) }; var editing by remember { mutableStateOf<String?>(null) }
    fun run(block: suspend () -> Unit) { scope.launch { busy = true; val e = try { attempt(block) } finally { busy = false }; e?.let { snack.showSnackbar(it) } } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) run { rt.setPhoto(uri) } }
    SubPage("Profile", back, snack) { pad ->
        val m = me
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState())) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (m == null) { Text("Connect to the internet to see your profile.", Modifier.padding(16.dp)); return@Column }
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                PersonPhoto(rt, m.name, m.id, m.avatar, 128.dp)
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
    val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }; val me by rt.me.collectAsStateWithLifecycle()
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
                row("Last seen", m.lastSeen) { rt.updateMe(lastSeen = it) }
                row("Online", m.online) { rt.updateMe(online = it) }
                row("Profile photo", m.photo) { rt.updateMe(photo = it) }
                row("About", m.aboutVisible) { rt.updateMe(aboutVisible = it) }
                ListItem({ Text("Read receipts") }, supportingContent = { Text("If turned off, you won't send or receive blue ticks.") }, trailingContent = { Switch(m.readReceipts, { yes -> save { rt.updateMe(readReceipts = yes) } }, enabled = !busy) })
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
    val scope = rememberCoroutineScope(); var list by remember { mutableStateOf<List<Pair<String, String>>?>(null) }; var problem by remember { mutableStateOf<String?>(null) }; val known by rt.known.collectAsStateWithLifecycle()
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
            ListItem({ Text("Message text in notifications") }, trailingContent = { Switch(show, { show = it; rt.notifications.showPreview = it }) })
            ListItem({ Text("Show messages on lock screen") }, trailingContent = { Switch(lock, { lock = it; rt.notifications.showOnLockScreen = it }) })
        }
    }
}
