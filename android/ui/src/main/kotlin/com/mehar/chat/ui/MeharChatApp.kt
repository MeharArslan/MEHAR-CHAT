package com.mehar.chat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mehar.chat.core.*
import com.mehar.chat.data.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException

/** The whole messenger as one composable. [openChat] comes from a tapped notification. */
@Composable
fun MeharChatApp(rt: ChatRuntime, openChat: String?, onOpened: () -> Unit, theme: ThemeChoice, setTheme: (ThemeChoice) -> Unit) {
    val login by rt.login.collectAsStateWithLifecycle()
    var chat by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(openChat, login) { if (openChat != null && login is Login.In) { chat = openChat; onOpened() } }
    when (val l = login) {
        Login.Loading -> Surface(Modifier.fillMaxSize()) {}
        Login.Out -> if (rt.ready) Activation(rt) else NotReady(rt)
        is Login.NeedsPin -> PinLogin(rt, l.phone)
        is Login.In -> chat?.let { ChatScreen(rt, it, l.userId) { chat = null } } ?: Home(rt, theme, setTheme) { chat = it }
    }
}

@Composable
private fun Page(title: String, text: String, content: @Composable ColumnScope.() -> Unit = {}) = Surface(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(28.dp), Arrangement.Center) {
        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold); Spacer(Modifier.height(8.dp))
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.height(24.dp)); content()
    }
}

/** Honest stop: without an approved encryption library the app does not pretend to work. */
@Composable
private fun NotReady(rt: ChatRuntime) = Page("MEHAR CHAT is not set up yet",
    listOfNotNull("This build has no encryption library.".takeIf { rt.config.crypto === EncryptionNotApproved }, "The server address has not been set.".takeIf { rt.config.serverUrl.isEmpty() }).joinToString("\n") + "\n\nMessages are never sent without encryption, so accounts cannot be activated in this build.")

private fun explain(e: Exception) = when {
    e is IOException -> "No connection to the server. Check your internet and try again."
    e is ApiException && e.code == "weak_pin" -> "Choose a stronger PIN: at least 6 digits, not 123456 or 111111."
    e is ApiException && e.code == "invalid_activation" -> "The number, code or PIN is not right, or the code has expired."
    e is ApiException && e.code == "invalid_login" -> "Wrong PIN."
    e is ApiException && e.code == "invalid_phone" -> "Enter a complete mobile number."
    e is ApiException && e.status == 429 -> "Too many tries. Wait " + ((e.retryAfterMs ?: 60_000) / 60_000 + 1) + " minutes."
    e is ApiException -> "The server refused this (${e.code})."
    else -> "Something went wrong. Try again."
}

@Composable
private fun Activation(rt: ChatRuntime) {
    var phone by rememberSaveable { mutableStateOf("") }; var code by rememberSaveable { mutableStateOf("") }; var pin by remember { mutableStateOf("") }; var again by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }; val scope = rememberCoroutineScope()
    Page("Activate your account", "Use the mobile number and one-time code your admin gave you, then choose a PIN.") {
        Field("Mobile number", phone, KeyboardType.Phone) { phone = it }; Field("Activation code", code, KeyboardType.Text) { code = it.uppercase() }
        Field("New PIN", pin, KeyboardType.NumberPassword, true) { pin = it }; Field("PIN again", again, KeyboardType.NumberPassword, true) { again = it }
        Problem(error)
        Button({
            error = when { normalizePhone(phone) == null -> "Enter a complete mobile number."; pin != again -> "The two PINs are different."; else -> null }
            if (error == null) { busy = true; scope.launch { try { rt.activate(normalizePhone(phone)!!, code, pin) } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; error = explain(e) } finally { busy = false } } }
        }, Modifier.fillMaxWidth().height(52.dp), enabled = !busy && phone.isNotBlank() && code.isNotBlank() && pin.length >= 6) { Text(if (busy) "Activating…" else "Activate") }
    }
}

@Composable
private fun PinLogin(rt: ChatRuntime, phone: String) {
    var pin by remember { mutableStateOf("") }; var error by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }; val scope = rememberCoroutineScope()
    Page("Welcome back", "Enter your PIN for $phone. Forgot it? Ask your admin for a recovery code.") {
        Field("PIN", pin, KeyboardType.NumberPassword, true) { pin = it }; Problem(error)
        Button({ busy = true; error = null; scope.launch { try { rt.loginWithPin(pin) } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; error = explain(e); pin = "" } finally { busy = false } } },
            Modifier.fillMaxWidth().height(52.dp), enabled = !busy && pin.length >= 6) { Text(if (busy) "Checking…" else "Log in") }
    }
}
@Composable
private fun Field(label: String, value: String, type: KeyboardType, secret: Boolean = false, set: (String) -> Unit) {
    OutlinedTextField(value, set, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = type), visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)
    Spacer(Modifier.height(12.dp))
}
@Composable private fun Problem(text: String?) { if (text != null) { Text(text, color = MaterialTheme.colorScheme.error); Spacer(Modifier.height(12.dp)) } }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Home(rt: ChatRuntime, theme: ThemeChoice, setTheme: (ThemeChoice) -> Unit, open: (String) -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }; var archived by rememberSaveable { mutableStateOf(false) }; var query by rememberSaveable { mutableStateOf<String?>(null) }; var new by remember { mutableStateOf(false) }
    val chats by remember(archived) { rt.chats(archived) }.collectAsStateWithLifecycle(null)
    var hits by remember { mutableStateOf<List<MessageRow>>(emptyList()) }
    LaunchedEffect(query) { val q = query; hits = if (q.isNullOrBlank()) emptyList() else { delay(200); rt.search(q) } }
    BackHandler(tab != 0 || archived || query != null) { when { query != null -> query = null; archived -> archived = false; else -> tab = 0 } }
    Scaffold(
        topBar = {
            TopAppBar(title = {
                val q = query
                if (q != null && tab == 0) TextField(q, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search chats and messages") }, singleLine = true)
                else Text(if (tab == 1) "Settings" else if (archived) "Archived" else "MEHAR CHAT", fontWeight = FontWeight.SemiBold)
            }, actions = { if (tab == 0 && query == null) IconButton({ query = "" }) { Icon(Icons.Filled.Search, "Search") } })
        },
        // Contacts arrives with the contacts phase. Calls is reserved for a future upgrade. Neither is shown until it works.
        bottomBar = { NavigationBar { NavigationBarItem(tab == 0, { tab = 0 }, { Icon(Icons.Filled.Email, null) }, label = { Text("Chats") }); NavigationBarItem(tab == 1, { tab = 1 }, { Icon(Icons.Filled.Settings, null) }, label = { Text("Settings") }) } },
        floatingActionButton = { if (tab == 0 && !archived && query == null) FloatingActionButton({ new = true }) { Icon(Icons.Filled.Add, "New chat") } },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            if (tab == 1) SettingsTab(rt, theme, setTheme)
            else {
                val all = chats; val q = query.orEmpty(); val shown = all.orEmpty().filter { q.isBlank() || it.name.contains(q, true) }
                LazyColumn(Modifier.fillMaxSize()) {
                    if (!archived && q.isBlank()) item("archive") { ListItem({ Text("Archived", color = MaterialTheme.colorScheme.primary) }, Modifier.clickable { archived = true }) }
                    items(shown, { it.id }, { "chat" }) { c -> ChatItem(c, rt, open) }
                    if (hits.isNotEmpty()) item("h") { Text("Messages", Modifier.padding(16.dp, 12.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
                    items(hits, { it.row }, { "hit" }) { m -> ListItem({ Text(all.orEmpty().firstOrNull { it.id == m.chatId }?.name ?: "Chat") }, Modifier.clickable { open(m.chatId) }, supportingContent = { Text(m.text, maxLines = 2, overflow = TextOverflow.Ellipsis) }, trailingContent = { Text(listTime(m.at)) }) }
                }
                // After the list, so that screen readers can reach it.
                if (all != null && shown.isEmpty() && hits.isEmpty()) Text(if (q.isNotBlank()) "Nothing found" else if (archived) "No archived chats" else "No chats yet. Tap + to start one.", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (new) NewChat(rt, { new = false }) { new = false; open(it) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatItem(c: Chat, rt: ChatRuntime?, open: (String) -> Unit) {
    var menu by remember { mutableStateOf(false) }; val scope = rememberCoroutineScope()
    val muted = (c.mutedUntil ?: 0) > System.currentTimeMillis()
    Box {
        ListItem(
            headlineContent = { Text(c.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (c.draft.isNotEmpty()) Text("Draft: ", color = MaterialTheme.colorScheme.error) else c.lastState?.let { Ticks(it); Spacer(Modifier.width(4.dp)) }
                    Text(c.draft.ifEmpty { c.lastText }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            },
            leadingContent = { Avatar(c.name, c.peerId) },
            trailingContent = {
                Column(horizontalAlignment = Alignment.End) {
                    Text(listTime(c.lastAt), color = if (c.unread > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val marks = listOfNotNull("Pinned".takeIf { c.pinnedAt != null }, "Muted".takeIf { muted }).joinToString(" · ")
                        if (marks.isNotEmpty()) Text(marks, style = MaterialTheme.typography.labelSmall)
                        if (c.unread > 0) { Spacer(Modifier.width(6.dp)); Badge(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) { Text(if (c.unread > 999) "999+" else "${c.unread}") } }
                    }
                }
            },
            modifier = Modifier.combinedClickable(onClick = { open(c.id) }, onLongClick = { if (rt != null) menu = true }),
        )
        DropdownMenu(menu, { menu = false }) {
            @Composable fun item(label: String, run: suspend (Api) -> Unit) = DropdownMenuItem({ Text(label) }, { menu = false; scope.launch { try { run(rt!!.api); rt.awaitEngine()?.sync() } catch (_: IOException) {} catch (_: ApiException) {} } })
            item(if (c.pinnedAt == null) "Pin" else "Unpin") { it.updateChat(c.id, pinned = c.pinnedAt == null) }
            item(if (c.archived) "Unarchive" else "Archive") { it.updateChat(c.id, archived = !c.archived) }
            if (muted) item("Unmute") { it.updateChat(c.id, unmute = true) } else { item("Mute for 8 hours") { it.updateChat(c.id, mutedUntil = System.currentTimeMillis() + 8 * 3_600_000L) }; item("Mute for a year") { it.updateChat(c.id, mutedUntil = System.currentTimeMillis() + 365L * 86_400_000) } }
            item("Clear messages") { it.updateChat(c.id, clear = true) }
        }
    }
}
@Composable
private fun NewChat(rt: ChatRuntime, close: () -> Unit, open: (String) -> Unit) {
    var number by remember { mutableStateOf("") }; var error by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }; val scope = rememberCoroutineScope()
    AlertDialog(close, {
        TextButton({ busy = true; error = null; scope.launch { try { rt.startChat(number)?.let(open) ?: run { error = "This number is not on MEHAR CHAT." } } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; error = explain(e) } finally { busy = false } } }, enabled = !busy && number.isNotBlank()) { Text("Start chat") }
    }, dismissButton = { TextButton(close) { Text("Cancel") } }, title = { Text("New chat") }, text = { Column { Field("Mobile number", number, KeyboardType.Phone) { number = it }; Problem(error) } })
}

@Composable
private fun SettingsTab(rt: ChatRuntime, theme: ThemeChoice, setTheme: (ThemeChoice) -> Unit) {
    val scope = rememberCoroutineScope(); var lock by remember { mutableStateOf(rt.notifications.showOnLockScreen) }; var show by remember { mutableStateOf(rt.notifications.showPreview) }; var leaving by remember { mutableStateOf(false) }; var notices by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val lines by produceState(emptyList<String>(), notices) { if (notices && value.isEmpty()) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { context.assets.open("open-source-licences.txt").bufferedReader().readText().split("\n\n") } }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        ListItem({ Text("Theme") }, supportingContent = { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { ThemeChoice.entries.forEach { t -> FilterChip(t == theme, { setTheme(t) }, { Text(t.name.lowercase().replaceFirstChar(Char::uppercase)) }) } } })
        ListItem({ Text("Message text in notifications") }, trailingContent = { Switch(show, { show = it; rt.notifications.showPreview = it }) })
        ListItem({ Text("Show messages on lock screen") }, trailingContent = { Switch(lock, { lock = it; rt.notifications.showOnLockScreen = it }) })
        ListItem({ Text("Encryption") }, supportingContent = { Text("Matrix Olm, by vodozemac ${rt.cryptoVersion}") })
        ListItem({ Text("Open-source licences") }, Modifier.clickable { notices = true })
        ListItem({ Text("Log out", color = MaterialTheme.colorScheme.error) }, Modifier.clickable { leaving = true }, supportingContent = { Text("Messages stay on this phone and open again with your PIN.") })
    }
    if (notices) AlertDialog({ notices = false }, { TextButton({ notices = false }) { Text("Close") } }, title = { Text("Open-source licences") }, text = { LazyColumn { items(lines) { Text(it, style = MaterialTheme.typography.bodySmall) } } })
    if (leaving) AlertDialog({ leaving = false }, { TextButton({ leaving = false; scope.launch { rt.logout() } }) { Text("Log out") } }, dismissButton = { TextButton({ leaving = false }) { Text("Cancel") } }, title = { Text("Log out of MEHAR CHAT?") })
}
