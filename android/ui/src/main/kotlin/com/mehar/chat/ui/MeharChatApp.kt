package com.mehar.chat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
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
fun MeharChatApp(rt: ChatRuntime, openChat: String?, onOpened: () -> Unit, openPage: String?, invite: Invite?, onInviteUsed: () -> Unit, theme: ThemeChoice, setTheme: (ThemeChoice) -> Unit) {
    val login by rt.login.collectAsStateWithLifecycle()
    var chat by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(openChat, login) { if (openChat != null && login is Login.In) { chat = openChat; onOpened() } }
    when (val l = login) {
        Login.Loading -> Surface(Modifier.fillMaxSize()) {}
        Login.Out -> if (rt.ready) AuthScreens(rt, null, invite, onInviteUsed) else NotReady(rt)
        is Login.NeedsPin -> AuthScreens(rt, l.phone, invite, onInviteUsed)
        is Login.In -> chat?.let { ChatScreen(rt, it, l.userId) { chat = null } } ?: Home(rt, openPage, theme, setTheme) { chat = it }
    }
    CrashQuestion(rt)
    if (invite != null && login is Login.In) AlertDialog(onInviteUsed, { TextButton(onInviteUsed) { Text("OK") } }, title = { Text("You are already signed in") }, text = { Text("Invitations are for phones without an account. This one was not used.") })
}

/** Honest stop: without an approved encryption library the app does not pretend to work. */
@Composable
private fun NotReady(rt: ChatRuntime) = Page("MEHAR CHAT is not set up yet",
    listOfNotNull("This build has no encryption library.".takeIf { rt.config.crypto === EncryptionNotApproved }, "The server address has not been set.".takeIf { rt.config.serverUrl.isEmpty() }).joinToString("\n") + "\n\nMessages are never sent without encryption, so accounts cannot be activated in this build.")

internal fun explain(e: Exception) = when {
    e is IOException -> "No connection to the server. Check your internet and try again."
    e is ApiException && e.code == "weak_pin" -> "Choose a stronger password."
    e is ApiException && e.code == "invalid_activation" -> "This code is wrong, already used or expired. Ask for a new invitation."
    e is ApiException && e.code == "other_account_here" -> "This phone already has another account."
    e is ApiException && e.code == "already_joined" -> "This person already has an account."
    e is ApiException && e.code == "wrong_pin" -> "Wrong password."
    e is ApiException && e.code == "user_disabled" -> "This account is switched off."
    e is ApiException && e.code == "daily_lookup_limit" -> "Contacts were checked too often today. Try again tomorrow."
    e is ApiException && e.code == "invalid_login" -> "Wrong number or password."
    e is ApiException && e.code == "code_needed" -> "On a new phone a PIN is not enough. Tap \"Forgot password?\" once to choose a password."
    e is MediaProblem -> e.message!!
    e is SignedOut -> "You are signed out. Sign in again."
    e is ApiException && e.code == "file_damaged" -> "This file is damaged and cannot be opened."
    e is ApiException && e.code == "invalid_phone" -> "Enter a complete mobile number."
    e is ApiException && e.status == 429 -> "Too many tries. Wait about " + ((e.retryAfterMs ?: 60_000) / 60_000 + 1) + " minutes."
    e is ApiException -> "The server refused this (${e.code})."
    else -> "Something went wrong. Try again."
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Home(rt: ChatRuntime, openPage: String?, theme: ThemeChoice, setTheme: (ThemeChoice) -> Unit, open: (String) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current; var askBackground by remember { mutableStateOf(rt.stayConnected && !rt.batteryAsked && !rt.batteryAllowed) }
    var tab by rememberSaveable { mutableIntStateOf(0) }; var archived by rememberSaveable { mutableStateOf(false) }; var query by rememberSaveable { mutableStateOf<String?>(null) }; var new by rememberSaveable { mutableStateOf(false) }; var page by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(openPage) { if (openPage != null) page = openPage }; val asked by rt.asked.collectAsStateWithLifecycle(); val typing by rt.typing.collectAsStateWithLifecycle()
    if (new) { NewChatScreen(rt, { new = false }) { new = false; open(it) }; return }
    page?.let { p -> SettingsPage(rt, p, { page = it }, { page = null; open(it) }) { page = if (p == "blocked") "privacy" else null }; return }
    val chats by remember(archived) { rt.chats(archived) }.collectAsStateWithLifecycle(null)
    var onlyUnread by rememberSaveable { mutableStateOf(false) }; val stored by remember { rt.chats(true) }.collectAsStateWithLifecycle(emptyList())
    var hits by remember { mutableStateOf<List<MessageRow>>(emptyList()) }
    LaunchedEffect(query) { val q = query; hits = if (q.isNullOrBlank()) emptyList() else { delay(200); rt.search(q) } }
    // WhatsApp-style chat-list selection: long-press a chat → a contextual action bar in the header (not a bottom sheet).
    var selected by remember { mutableStateOf<Chat?>(null) }; var selMenu by remember { mutableStateOf(false) }
    var confirmDel by remember { mutableStateOf<Chat?>(null) }; var confirmClear by remember { mutableStateOf<Chat?>(null) }
    val selScope = rememberSafeScope(rt)
    fun act(run: suspend () -> Unit) { selected = null; selScope.launch { runCatching { run(); rt.awaitEngine()?.sync() } } }
    LaunchedEffect(chats) { selected?.let { s -> selected = chats?.firstOrNull { it.id == s.id } } }
    BackHandler(selected != null || tab != 0 || archived || query != null) { when { selected != null -> selected = null; query != null -> query = null; archived -> archived = false; else -> tab = 0 } }
    Scaffold(
        topBar = {
            val q = query
            if (q != null && tab == 0) TopAppBar({
                val focus = remember { FocusRequester() }; LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                TextField(q, { query = it }, Modifier.fillMaxWidth().focusRequester(focus), placeholder = { Text("Search chats and messages") }, singleLine = true, colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
            }, navigationIcon = { IconButton({ query = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close search") } }, actions = { if (q.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Filled.Close, "Clear") } })
            else if (selected != null && tab == 0) { val s = selected!!; val sMuted = (s.mutedUntil ?: 0) > System.currentTimeMillis(); val sFresh = s.unread > 0 || s.markedUnread
                TopAppBar({ Text("1") }, colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    navigationIcon = { IconButton({ selected = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Cancel selection") } },
                    actions = {
                        IconButton({ act { rt.api.updateChat(s.id, pinned = s.pinnedAt == null) } }) { Icon(MIcons.Pin, if (s.pinnedAt == null) "Pin" else "Unpin") }
                        IconButton({ act { rt.api.updateChat(s.id, unmute = sMuted, mutedUntil = if (sMuted) null else System.currentTimeMillis() + 8 * 3_600_000L) } }) { Icon(if (sMuted) MIcons.Unmute else MIcons.Mute, if (sMuted) "Unmute" else "Mute") }
                        IconButton({ act { rt.api.updateChat(s.id, archived = !s.archived) } }) { Icon(MIcons.Archive, if (s.archived) "Unarchive" else "Archive") }
                        IconButton({ confirmDel = s; selected = null }) { Icon(Icons.Filled.Delete, "Delete") }
                        IconButton({ selMenu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                        DropdownMenu(selMenu, { selMenu = false }) {
                            if (sFresh) DropdownMenuItem({ Text("Mark as read") }, { selMenu = false; act { rt.markRead(s.id, true) } })
                            else DropdownMenuItem({ Text("Mark as unread") }, { selMenu = false; act { rt.api.updateChat(s.id, unread = true) } })
                            DropdownMenuItem({ Text("Clear chat") }, { selMenu = false; confirmClear = s; selected = null })
                        }
                    })
            }
            else TopAppBar({ Text(if (tab == 1) "Settings" else if (archived) "Archived" else "MEHAR CHAT", fontWeight = FontWeight.Bold) }, navigationIcon = { if (tab == 0 && archived) IconButton({ archived = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
        },
        // Calls is reserved for a future upgrade and is not shown until it works.
        bottomBar = { NavigationBar { NavigationBarItem(tab == 0, { tab = 0 }, { Icon(MIcons.Chats, null) }, label = { Text("Chats") }); NavigationBarItem(tab == 1, { tab = 1 }, { BadgedBox({ if (asked > 0) Badge() }) { Icon(Icons.Filled.Settings, null) } }, label = { Text("Settings") }) } },
        floatingActionButton = { if (tab == 0 && !archived && query == null) FloatingActionButton({ new = true }) { Icon(MIcons.NewChat, "New chat") } },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            if (tab == 1) SettingsTab(rt, theme, setTheme) { page = it }
            else {
                val all = chats; val q = query.orEmpty()
                // WhatsApp-style: the list shows only real conversations (a message exists, or a draft / pinned / unread).
                // Empty contact stubs created by opening a chat without sending anything stay out until the first message.
                val shown = all.orEmpty().filter { c ->
                    val real = c.lastMessageId != null || c.draft.isNotEmpty() || c.pinnedAt != null || c.markedUnread || c.unread > 0
                    real && (if (q.isNotBlank()) c.name.contains(q, true) else archived || query != null || !onlyUnread || c.unread > 0 || c.markedUnread)
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    if (!archived && query == null) item("search") {
                        Column(Modifier.padding(horizontal = 12.dp)) {
                            Surface({ query = "" }, Modifier.fillMaxWidth().padding(vertical = 6.dp).height(52.dp), shape = RoundedCornerShape(26.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Filled.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(14.dp)); Text("Search", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge) }
                            }
                            Row(Modifier.padding(vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
                                @Composable fun chip(label: String, on: Boolean, set: () -> Unit) = FilterChip(on, set, { Text(label) }, shape = RoundedCornerShape(18.dp))
                                chip("All", !onlyUnread) { onlyUnread = false }; chip("Unread", onlyUnread) { onlyUnread = true }
                            }
                        }
                    }
                    if (!archived && q.isBlank() && askBackground) item("battery") {
                        Surface(Modifier.fillMaxWidth().padding(12.dp), shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                            Column(Modifier.padding(16.dp, 12.dp, 8.dp, 4.dp)) {
                                Text("Get messages at once, also when the app is closed", fontWeight = FontWeight.SemiBold); Text("Allow MEHAR CHAT to work in the background.", style = MaterialTheme.typography.bodyMedium)
                                Row(Modifier.align(Alignment.End)) { TextButton({ askBackground = false; rt.batteryAsked = true }) { Text("Not now") }; TextButton({ askBackground = false; rt.batteryAsked = true; askBattery(context, rt) }) { Text("Allow") } }
                            }
                        }
                    }
                    if (!archived && query == null && stored.isNotEmpty()) item("archive") { ListItem({ Text("Archived", fontWeight = FontWeight.SemiBold) }, Modifier.clickable { archived = true }, leadingContent = { Icon(MIcons.Archive, null, Modifier.padding(horizontal = 12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }, trailingContent = { Text("${stored.size}") }) }
                    items(shown, { it.id }, { "chat" }) { c -> ChatItem(c, rt, typingNow(typing[c.id]), selected?.id == c.id, { selected = it }, if (selected != null) { { selected = c } } else open) }
                    if (hits.isNotEmpty()) item("h") { Text("Messages", Modifier.padding(16.dp, 12.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
                    items(hits, { it.row }, { "hit" }) { m -> ListItem({ Text(all.orEmpty().firstOrNull { it.id == m.chatId }?.name ?: "Chat") }, Modifier.clickable { open(m.chatId) }, supportingContent = { Text(m.text, maxLines = 2, overflow = TextOverflow.Ellipsis) }, trailingContent = { Text(listTime(m.at)) }) }
                }
                // After the list, so that screen readers can reach it.
                if (all != null && shown.isEmpty() && hits.isEmpty()) Text(if (q.isNotBlank()) "Nothing found" else if (archived) "No archived chats" else if (onlyUnread && query == null) "No unread chats" else "No chats yet. Tap + to start one.", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    confirmDel?.let { s -> AlertDialog({ confirmDel = null }, { TextButton({ confirmDel = null; act { rt.api.updateChat(s.id, remove = true) } }) { Text("Delete chat") } }, dismissButton = { TextButton({ confirmDel = null }) { Text("Cancel") } }, title = { Text("Delete chat with ${s.name}?") }, text = { Text("All messages, photos and files in this chat are deleted for you, on all your phones. ${s.name} keeps their copy. This cannot be undone.") }) }
    confirmClear?.let { s -> AlertDialog({ confirmClear = null }, { TextButton({ confirmClear = null; act { rt.api.updateChat(s.id, clear = true) } }) { Text("Clear chat") } }, dismissButton = { TextButton({ confirmClear = null }) { Text("Cancel") } }, title = { Text("Clear this chat?") }, text = { Text("All messages in the chat with ${s.name} are removed from this account. The chat stays in your list.") }) }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ChatItem(c: Chat, rt: ChatRuntime?, typing: String? = null, selectedNow: Boolean = false, onSelect: (Chat) -> Unit = {}, open: (String) -> Unit) {
    val muted = (c.mutedUntil ?: 0) > System.currentTimeMillis(); val fresh = c.unread > 0 || c.markedUnread
    ListItem(
        colors = ListItemDefaults.colors(containerColor = if (selectedNow) MaterialTheme.colorScheme.primary.copy(alpha = .14f) else Color.Transparent),
        headlineContent = { Text(c.name, fontWeight = if (fresh) FontWeight.Bold else FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (typing != null) Text(typing, color = MaterialTheme.colorScheme.primary)
                else {
                    if (c.draft.isNotEmpty()) Text("Draft: ", color = MaterialTheme.colorScheme.error) else c.lastState?.let { Ticks(it); Spacer(Modifier.width(4.dp)) }
                    val lt = c.draft.ifEmpty { c.lastText }
                    // WhatsApp-style: show a proper mic glyph for a voice note instead of the raw emoji.
                    if (c.draft.isEmpty() && lt.startsWith("🎤 ")) {
                        Icon(MIcons.Mic, null, Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(3.dp))
                        Text(lt.removePrefix("🎤 "), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } else Text(lt, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        },
        leadingContent = { PeekPhoto(rt, c.name, c.peerId, c.avatar) { open(c.id) } },
        trailingContent = {
            Column(horizontalAlignment = Alignment.End) {
                Text(listTime(c.lastAt), color = if (fresh) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val marks = listOfNotNull("Pinned".takeIf { c.pinnedAt != null }, "Muted".takeIf { muted }).joinToString(" · ")
                    if (marks.isNotEmpty()) Text(marks, style = MaterialTheme.typography.labelSmall)
                    if (fresh) { Spacer(Modifier.width(6.dp)); Badge(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) { Text(if (c.unread > 999) "999+" else if (c.unread > 0) "${c.unread}" else " ") } }
                }
            }
        },
        modifier = Modifier.combinedClickable(onClick = { open(c.id) }, onLongClick = { if (rt != null) onSelect(c) }),
    )
    problem?.let { AlertDialog({ problem = null }, { TextButton({ problem = null }) { Text("OK") } }, text = { Text(it) }) }
}

/** Asked once after a crash. Nothing is sent without a yes. */
@Composable
private fun CrashQuestion(rt: ChatRuntime) {
    var ask by remember { mutableStateOf(rt.crashes.waiting) }; var text by remember { mutableStateOf(false) }; val scope = rememberSafeScope(rt)
    if (ask) AlertDialog({}, { TextButton({ ask = false; scope.launch { attempt { rt.crashes.send(rt.api) } } }) { Text("Send report") } }, dismissButton = { TextButton({ ask = false; rt.crashes.forget() }) { Text("No") } }, title = { Text("MEHAR CHAT had a problem") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text("Send a report to your own server so that it can be fixed? It says where in the app it happened and which phone this is. It holds no messages, numbers or passwords."); TextButton({ text = !text }) { Text(if (text) "Hide report" else "Show report") }; if (text) Text(rt.crashes.text(), style = MaterialTheme.typography.bodySmall) } })
}
