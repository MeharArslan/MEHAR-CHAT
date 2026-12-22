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
fun MeharChatApp(rt: ChatRuntime, openChat: String?, onOpened: () -> Unit, invite: Invite?, onInviteUsed: () -> Unit, theme: ThemeChoice, setTheme: (ThemeChoice) -> Unit) {
    val login by rt.login.collectAsStateWithLifecycle()
    var chat by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(openChat, login) { if (openChat != null && login is Login.In) { chat = openChat; onOpened() } }
    when (val l = login) {
        Login.Loading -> Surface(Modifier.fillMaxSize()) {}
        Login.Out -> if (rt.ready) Activation(rt, null, invite, onInviteUsed) else NotReady(rt)
        is Login.NeedsPin -> {
            var recover by rememberSaveable { mutableStateOf(false) }
            val mine = invite?.takeIf { it.phone == l.phone }
            if (recover || mine != null) Activation(rt, l.phone, mine) { onInviteUsed(); recover = false }
            else PinLogin(rt, l.phone, if (invite == null) null else "The invitation you opened is for another number. This phone already belongs to ${l.phone}.") { onInviteUsed(); recover = true }
        }
        is Login.In -> chat?.let { ChatScreen(rt, it, l.userId) { chat = null } } ?: Home(rt, theme, setTheme) { chat = it }
    }
    if (invite != null && login is Login.In) AlertDialog(onInviteUsed, { TextButton(onInviteUsed) { Text("OK") } }, title = { Text("You are already signed in") }, text = { Text("Invitations are for phones without an account. This one was not used.") })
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

internal fun explain(e: Exception) = when {
    e is IOException -> "No connection to the server. Check your internet and try again."
    e is ApiException && e.code == "weak_pin" -> "Choose a stronger PIN: at least 6 digits, not 123456 or 111111."
    e is ApiException && e.code == "invalid_activation" -> "This code is wrong, already used or expired. Ask for a new invitation."
    e is ApiException && e.code == "other_account_here" -> "This phone already has another account."
    e is ApiException && e.code == "already_joined" -> "This person already has an account."
    e is ApiException && e.code == "wrong_pin" -> "Wrong PIN."
    e is ApiException && e.code == "user_disabled" -> "This account is switched off."
    e is ApiException && e.code == "daily_lookup_limit" -> "Contacts were checked too often today. Try again tomorrow."
    e is ApiException && e.code == "invalid_login" -> "Wrong PIN."
    e is ApiException && e.code == "invalid_phone" -> "Enter a complete mobile number."
    e is ApiException && e.status == 429 -> "Too many tries. Wait " + ((e.retryAfterMs ?: 60_000) / 60_000 + 1) + " minutes."
    e is ApiException -> "The server refused this (${e.code})."
    else -> "Something went wrong. Try again."
}

/** [fixed] = the account whose messages are on this phone; it can only be activated again with a recovery code. */
@Composable
private fun Activation(rt: ChatRuntime, fixed: String?, invite: Invite?, cancel: () -> Unit) {
    var phone by rememberSaveable { mutableStateOf(fixed.orEmpty()) }; var code by rememberSaveable { mutableStateOf("") }; var pin by remember { mutableStateOf("") }; var again by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }; val scope = rememberCoroutineScope()
    val number = invite?.phone ?: phone; val secret = invite?.code ?: code
    Page(if (invite != null) "Welcome to MEHAR CHAT" else "Activate your account",
        if (invite != null) "Your number is ${invite.phone}. Choose a PIN to finish. You will need it if you log out." else if (fixed != null) "Enter the recovery code for $fixed, then choose a new PIN. Messages on this phone stay." else "Open the invitation link you were sent, or enter your number and code here.") {
        if (invite == null) { if (fixed == null) Field("Mobile number", phone, KeyboardType.Phone) { phone = it }; Field("Activation code", code, KeyboardType.Text) { code = it.uppercase() } }
        Field("New PIN", pin, KeyboardType.NumberPassword, true) { pin = it }; Field("PIN again", again, KeyboardType.NumberPassword, true) { again = it }
        Problem(error)
        Button({
            val e164 = normalizePhone(number)
            error = when { e164 == null -> "Enter a complete mobile number."; pin != again -> "The two PINs are different."; else -> null }
            if (error == null) { busy = true; scope.launch { try { rt.activate(e164!!, secret, pin); cancel() } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; error = explain(e) } finally { busy = false } } }
        }, Modifier.fillMaxWidth().height(52.dp), enabled = !busy && number.isNotBlank() && secret.isNotBlank() && pin.length >= 6) { Text(if (busy) "Activating…" else "Activate") }
        if (invite != null || fixed != null) TextButton(cancel, Modifier.fillMaxWidth(), enabled = !busy) { Text(if (fixed != null) "Back" else "Enter a code by hand") }
    }
}

@Composable
private fun PinLogin(rt: ChatRuntime, phone: String, note: String?, recover: () -> Unit) {
    var pin by remember { mutableStateOf("") }; var error by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }; val scope = rememberCoroutineScope()
    Page("Welcome back", "Enter your PIN for $phone.") {
        Problem(note)
        Field("PIN", pin, KeyboardType.NumberPassword, true) { pin = it }; Problem(error)
        Button({ busy = true; error = null; scope.launch { try { rt.loginWithPin(pin) } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; error = explain(e); pin = "" } finally { busy = false } } },
            Modifier.fillMaxWidth().height(52.dp), enabled = !busy && pin.length >= 6) { Text(if (busy) "Checking…" else "Log in") }
        TextButton(recover, Modifier.fillMaxWidth()) { Text("Forgot PIN? Use a recovery code") }
    }
}
@Composable
internal fun Field(label: String, value: String, type: KeyboardType, secret: Boolean = false, set: (String) -> Unit) {
    OutlinedTextField(value, set, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = type), visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)
    Spacer(Modifier.height(12.dp))
}
@Composable internal fun Problem(text: String?) { if (text != null) { Text(text, color = MaterialTheme.colorScheme.error); Spacer(Modifier.height(12.dp)) } }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Home(rt: ChatRuntime, theme: ThemeChoice, setTheme: (ThemeChoice) -> Unit, open: (String) -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }; var archived by rememberSaveable { mutableStateOf(false) }; var query by rememberSaveable { mutableStateOf<String?>(null) }; var new by rememberSaveable { mutableStateOf(false) }; var page by rememberSaveable { mutableStateOf<String?>(null) }
    if (new) { NewChatScreen(rt, { new = false }) { new = false; open(it) }; return }
    page?.let { p -> SettingsPage(rt, p, { page = it }, { page = null; open(it) }) { page = if (p == "blocked") "privacy" else null }; return }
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
        // Calls is reserved for a future upgrade and is not shown until it works.
        bottomBar = { NavigationBar { NavigationBarItem(tab == 0, { tab = 0 }, { Icon(Icons.Filled.Email, null) }, label = { Text("Chats") }); NavigationBarItem(tab == 1, { tab = 1 }, { Icon(Icons.Filled.Settings, null) }, label = { Text("Settings") }) } },
        floatingActionButton = { if (tab == 0 && !archived && query == null) FloatingActionButton({ new = true }) { Icon(Icons.Filled.Add, "New chat") } },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            if (tab == 1) SettingsTab(rt, theme, setTheme) { page = it }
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
            leadingContent = { PersonPhoto(rt, c.name, c.peerId, c.avatar) },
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
