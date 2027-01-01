package com.mehar.chat.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import com.mehar.chat.core.*
import com.mehar.chat.data.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException

private class Unread(val after: Long, val count: Int)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(rt: ChatRuntime, chatId: String, me: String, back: () -> Unit) {
    val scope = rememberSafeScope(rt); val context = LocalContext.current
    val chat by remember(chatId) { rt.chat(chatId) }.collectAsStateWithLifecycle(null)
    /** Set while looking at an old message; null = the newest are at the bottom. */
    var startAt by remember(chatId) { mutableStateOf<Long?>(null) }
    val rows = remember(chatId, startAt) { rt.messages(chatId, startAt) }.collectAsLazyPagingItems()
    // Auto-play the next voice note when one finishes (WhatsApp style): find the clip that ended, then play the
    // nearest newer single-voice message (newer = lower index in this newest-first list).
    DisposableEffect(chatId) {
        rt.player.onFinished = onFinished@{ fileId ->
            val items = rows.itemSnapshotList.items.map { it.toCore() }
            val i = items.indexOfFirst { msg -> msg.files.any { it.id == fileId } }
            if (i <= 0) return@onFinished
            val next = (i - 1 downTo 0).map { items[it] }.firstOrNull { it.files.size == 1 && it.files[0].voice } ?: return@onFinished
            val f = next.files[0]
            scope.launch(kotlinx.coroutines.Dispatchers.Main) {
                if (!next.mine && !next.played) rt.markPlayed(next.id)
                rt.player.toggle(f.id) { rt.media.source(f) }
            }
        }
        onDispose { rt.player.onFinished = null }
    }
    val online by rt.online.collectAsStateWithLifecycle(); val typing by rt.typing.collectAsStateWithLifecycle()
    val list = rememberLazyListState(); val snack = remember { SnackbarHostState() }; val clip = LocalClipboardManager.current
    var verify by remember { mutableStateOf(false) }; var info by remember { mutableStateOf(false) }
    val connection by rt.connections.collectAsStateWithLifecycle(); var peer by remember(chatId) { mutableStateOf<Profile?>(null) }
    var marked by remember { mutableStateOf<List<Message>>(emptyList()) }; var react by remember { mutableStateOf<Message?>(null) }; var who by remember { mutableStateOf<String?>(null) }
    var reply by remember { mutableStateOf<Message?>(null) }; var editing by remember { mutableStateOf<Message?>(null) }; var delete by remember { mutableStateOf<List<Message>>(emptyList()) }; var forward by remember { mutableStateOf<List<String>>(emptyList()) }; var about by remember { mutableStateOf<Message?>(null) }
    var text by remember(chatId) { mutableStateOf<TextFieldValue?>(null) }; var flash by remember { mutableStateOf<String?>(null) }; var target by remember { mutableStateOf<String?>(null) }
    var attach by remember { mutableStateOf(false) }; var preview by remember { mutableStateOf<List<Picked>>(emptyList()) }; var place by remember { mutableStateOf(false) }; var viewer by remember { mutableStateOf<Pair<Message, FileRef>?>(null) }; var photo by remember { mutableStateOf(false) }
    var unread by remember(chatId) { mutableStateOf<Unread?>(null) }; var shown by remember(chatId) { mutableStateOf(false) }; var front by remember { mutableStateOf(false) }; var spot by remember { mutableStateOf<Rect?>(null) }; var area by remember { mutableStateOf(Rect.Zero) }; var menu by remember { mutableStateOf(false) }; var search by remember { mutableStateOf(false) }; var panel by remember { mutableStateOf(false) }; var clearChat by remember { mutableStateOf(false) }
    val c = chat; val name = c?.name.orEmpty()
    fun say(t: String) { scope.launch { snack.showSnackbar(t) } }
    fun act(run: suspend () -> Unit) { scope.launch { attempt(run)?.let { snack.showSnackbar(it) } } }

    // Loaded again on each connection and when the person goes offline, for "last seen".
    LaunchedEffect(c?.peerId, connection, c?.peerId in online) { if (c != null && connection > 0) attempt { peer = rt.profile(c.peerId) } }
    LaunchedEffect(c?.id) { if (c != null && text == null) text = TextFieldValue(c.draft, TextRange(c.draft.length)); if (c != null && !shown) { shown = true; if (c.unread > 0) unread = Unread(c.lastReadSeq, c.unread) } }
    LaunchedEffect(text?.text) { val t = text ?: return@LaunchedEffect; if (editing == null) { delay(400); rt.saveDraft(chatId, t.text) } }
    // Read = this chat is in front of the person. Also runs on return to the app, when nothing new has arrived.
    LifecycleResumeEffect(chatId) { rt.openChatId = chatId; front = true; onPauseOrDispose { rt.openChatId = null; front = false } }
    LaunchedEffect(front, c?.lastSeq, c?.unread, c?.markedUnread, connection) { if (front && c != null) rt.markRead(chatId) }
    // Follow new messages only when already at the bottom, or when the new one is mine.
    val newest = if (rows.itemCount > 0) rows.peek(0) else null
    LaunchedEffect(newest?.id) { if (startAt == null && newest != null && (list.firstVisibleItemIndex <= 2 || newest.mine && newest.seq == null)) list.animateScrollToItem(0) }
    // Jump to a quoted message, wherever it is among thousands.
    LaunchedEffect(target, rows.itemCount) {
        val t = target ?: return@LaunchedEffect; val i = rows.itemSnapshotList.items.indexOfFirst { it.id == t }
        if (i >= 0) { if (list.layoutInfo.visibleItemsInfo.none { it.index == i }) list.scrollToItem(maxOf(0, i - 2)); flash = t; target = null }
    }
    // Apart from the search above: that one restarts as soon as the message is found, and would never get to switch the light off.
    LaunchedEffect(flash) { if (flash != null) { delay(1500); flash = null } }
    fun jump(id: String) { flash = null; scope.launch { if (rows.itemSnapshotList.items.any { it.id == id }) target = id else { val k = rt.startFor(chatId, id); if (k == null) snack.showSnackbar("The original message is not on this phone.") else { target = id; startAt = k } } } }
    // Typing: start once, stop after three quiet seconds.
    var typed by remember { mutableStateOf(false) }
    LaunchedEffect(text?.text) { if (typed && !text?.text.isNullOrEmpty()) { rt.typing(chatId, true); delay(3_000) }; if (typed) { rt.typing(chatId, false); typed = false } }
    BackHandler { if (marked.isNotEmpty()) marked = emptyList() else back() }

    fun choose(uris: List<Uri>) { if (uris.isNotEmpty()) act { preview = uris.take(10).map { rt.media.look(it) } } }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { choose(it) }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { choose(it) }
    var shot by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> shot?.let { if (ok) choose(listOf(Uri.parse(it))) }; shot = null }
    fun leaveFor(run: () -> Unit) { attach = false; rt.appLock.expectReturn = true; try { run() } catch (_: android.content.ActivityNotFoundException) { say("No app on this phone can do this.") } }

    fun takePicture() = leaveFor { val u = rt.media.shareUri(rt.media.tempFile(".jpg")); shot = u.toString(); camera.launch(u) }

    // Full-screen pages lie over the chat, which stays where it was.
    if (preview.isNotEmpty()) { SendPreview(rt, preview, name, { preview = emptyList() }) { files, caption -> val r = reply?.id; reply = null; preview = emptyList(); startAt = null; act { files.forEachIndexed { i, f -> rt.send(chatId, if (i == 0) caption else "", if (i == 0) r else null, listOf(f)) } } }; return }
    if (place) { PlacePicker(rt, { place = false }) { p -> place = false; startAt = null; val r = reply?.id; reply = null; act { rt.send(chatId, "", r, place = p) } }; return }
    viewer?.let { (m, f) -> MediaViewer(rt, chatId, name, me, c != null && !c.blocked, m, f, { viewer = null; jump(it) }, { viewer = null; forward = listOf(it.id) }) { viewer = null }; return }
    if (photo && c?.avatar != null) { PhotoViewer(rt, name, c.peerId, c.avatar!!) { photo = false }; return }
    if (search) { ChatSearch(rt, chatId, name, { search = false }) { search = false; jump(it) }; return }
    if (forward.isNotEmpty()) { ForwardScreen(rt, forward, { forward = emptyList() }) { n -> forward = emptyList(); marked = emptyList(); say(if (n == 1) "Forwarded" else "Forwarded to $n chats") }; return }

    Scaffold(
        containerColor = LocalChatColors.current.canvas, contentWindowInsets = WindowInsets(0), snackbarHost = { SnackbarHost(snack) },
        topBar = {
            if (marked.isNotEmpty()) TopAppBar({ Text("${marked.size}") }, colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), navigationIcon = { IconButton({ marked = emptyList() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Cancel selection") } }, actions = {
                val m = marked.singleOrNull(); val list = marked.sortedBy { it.sortKey }; var more by remember { mutableStateOf(false) }
                fun end() { marked = emptyList() }
                val copy = marked.any { it.text.isNotEmpty() }; val info = m != null && m.mine && !m.deleted && m.seq != null
                val edit = info && m!!.files.isEmpty() && m.place == null && System.currentTimeMillis() - m.at < 15 * 60_000; val again = m != null && m.mine && m.state == MessageState.FAILED
                if (m != null && !m.deleted && m.seq != null) IconButton({ end(); editing = null; reply = m }) { Icon(MIcons.Reply, "Reply") }
                // WhatsApp-style: Edit is a direct pencil in the selection bar (not hidden in the 3-dot).
                if (edit) IconButton({ end(); reply = null; editing = m; text = TextFieldValue(m!!.text, TextRange(m.text.length)) }) { Icon(MIcons.Edit, "Edit") }
                if (copy) IconButton({ clip.setText(AnnotatedString(list.mapNotNull { it.text.ifEmpty { null } }.joinToString("\n"))); end(); say("Copied") }) { Icon(MIcons.Copy, "Copy") }
                IconButton({ delete = marked }) { Icon(Icons.Filled.Delete, "Delete") }
                if (marked.none { it.deleted || it.unreadable || it.files.any { f -> f.local } }) IconButton({ forward = list.map { it.id } }) { Icon(MIcons.Forward, "Forward") }
                if (info || again) IconButton({ more = true }) { Icon(Icons.Filled.MoreVert, "More") }
                DropdownMenu(more, { more = false }) {
                    if (again) DropdownMenuItem({ Text("Send again") }, { more = false; end(); act { rt.retry(m!!.id) } })
                    if (info) DropdownMenuItem({ Text("Info") }, { more = false; end(); about = m })
                }
            }) else TopAppBar(
                navigationIcon = { IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    if (c != null) Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Contact info") { info = true }, verticalAlignment = Alignment.CenterVertically) {
                        Box(if (c.avatar != null) Modifier.clickable(onClickLabel = "Show photo") { photo = true } else Modifier) { PersonPhoto(rt, c.name, c.peerId, c.avatar, 40.dp) }; Spacer(Modifier.width(12.dp))
                        Column {
                            Text(c.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val t = typingNow(typing[chatId])
                            val status = when { t != null -> t; c.peerId in online -> "online"; else -> peer?.lastSeen?.let(::lastSeenText) }
                            if (status != null) Text(status, style = MaterialTheme.typography.bodySmall, maxLines = 1, color = if (status.startsWith("last")) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
                        }
                    }
                },
                actions = {
                    IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "More options") }
                    DropdownMenu(menu, { menu = false }) {
                        val quiet = (c?.mutedUntil ?: 0) > System.currentTimeMillis()
                        DropdownMenuItem({ Text("Contact info") }, { menu = false; info = true })
                        DropdownMenuItem({ Text("Search in chat") }, { menu = false; search = true })
                        DropdownMenuItem({ Text(if (quiet) "Unmute" else "Mute for 8 hours") }, { menu = false; act { rt.api.updateChat(chatId, unmute = quiet, mutedUntil = if (quiet) null else System.currentTimeMillis() + 8 * 3_600_000L); rt.awaitEngine()?.sync() } })
                        DropdownMenuItem({ Text("Clear chat") }, { menu = false; clearChat = true })
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().navigationBarsPadding().then(if (panel) Modifier else Modifier.imePadding())) {
            if (c?.securityNotice == true) Surface(color = MaterialTheme.colorScheme.primaryContainer) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (c.hold) "${c.name}'s security key changed after you verified it. Nothing is being sent. Check with them before you continue." else "${c.name} is using a new phone or key. Confirm with them if you did not expect this.", Modifier.weight(1f).padding(vertical = 10.dp), style = MaterialTheme.typography.bodySmall)
                    TextButton({ verify = true }) { Text("Check") }
                    TextButton({ act { rt.acceptNewKeys(chatId) } }) { Text(if (c.hold) "Send anyway" else "OK") }
                }
            }
            Box(Modifier.weight(1f).clipToBounds().onGloballyPositioned { area = it.boundsInRoot() }) {
                val actions = remember(chatId, name, me, c?.avatar) {
                    BubbleActions(rt, name, me, open = { m, f -> if (f.kind == FileKind.IMAGE || f.kind == FileKind.VIDEO) viewer = m to f else act { openElsewhere(context, rt, f, false) } }, load = { f -> scope.launch { rt.load(f)?.let { snack.showSnackbar(it) } } }, place = { openMap(context, rt, it) },
                        reply = { editing = null; reply = it }, jump = ::jump, reactions = { who = it.id }, tap = { m -> if (marked.isEmpty()) false else { marked = if (marked.any { it.id == m.id }) marked.filter { it.id != m.id } else marked + m; true } },
                        forward = { forward = listOf(it.id) }, selecting = { marked.isNotEmpty() }, bounds = { spot = it }, face = { mine -> val my by rt.me.collectAsStateWithLifecycle(); if (mine) PersonPhoto(rt, my?.name ?: "Me", me, my?.avatar, 42.dp) else PersonPhoto(rt, name, c?.peerId ?: "", c?.avatar, 42.dp) })
                }
                Messages(rows, list, Modifier, actions, unread?.after, unread?.count ?: 0, marked.map { it.id }.toSet(), flash) { m -> spot = null; if (marked.isEmpty()) marked = listOf(m) else actions.tap(m) }
                val one = marked.singleOrNull()?.takeIf { !it.deleted && !it.unreadable && it.seq != null }; val at = spot
                if (one != null && at != null) ReactionPill(one.reactions[me], at, area, { e -> marked = emptyList(); act { rt.react(one.id, if (one.reactions[me] == e) "" else e) } }) { marked = emptyList(); react = one }
                if (rows.loadState.refresh is LoadState.Loading && rows.itemCount == 0) CircularProgressIndicator(Modifier.align(Alignment.Center))
                if (rows.itemCount == 0 && rows.loadState.refresh is LoadState.NotLoading) Text("Messages here are end-to-end encrypted.\nSay salam to start.", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
                val away by remember { derivedStateOf { list.firstVisibleItemIndex > 8 } }
                if (away || startAt != null) BadgedBox({ if ((c?.unread ?: 0) > 0) Badge(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) { Text("${c?.unread}") } }, Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 12.dp)) {
                    Surface({ scope.launch { startAt = null; list.scrollToItem(0) } }, Modifier.size(42.dp), shape = androidx.compose.foundation.shape.CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 4.dp, tonalElevation = 2.dp) {
                        Box(contentAlignment = Alignment.Center) { Icon(Icons.Filled.KeyboardArrowDown, "Latest messages", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
            val quoted = editing ?: reply
            val answer: (@Composable () -> Unit)? = if (quoted == null) null else ({
                AnswerCard(quoted, name, editing != null) { if (editing != null) text = TextFieldValue(c?.draft.orEmpty()); editing = null; reply = null }
            })
            if (c?.blocked == true) Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.clickable { act { rt.block(c.peerId, false) } }.padding(20.dp, 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("You blocked ${c.name}", fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold); Text("You cannot send or receive messages in this chat.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Tap to unblock", Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                }
            }
            else Composer(rt, text ?: TextFieldValue(), { if (it.text != text?.text) typed = true; text = it }, editing != null, (editing ?: reply)?.id, { attach = true }, ::takePicture, ::say, { on -> rt.typing(chatId, on, true) }, { panel = it }, answer,
                { take -> val r = reply?.id; reply = null; startAt = null; act { rt.send(chatId, "", r, listOf(rt.media.prepareVoice(take.file, take.ms, take.wave))) } }) {
                val t = text?.text.orEmpty().trim(); val e = editing; val r = reply
                if (t.isNotEmpty()) { text = TextFieldValue(); editing = null; reply = null; unread = null; act { if (e != null) { rt.edit(e.id, t); text = TextFieldValue(c?.draft.orEmpty()) } else { startAt = null; rt.send(chatId, t, r?.id) } } }
            }
        }
    }

    if (info && c != null) ContactSheet(rt, c, peer, { info = false }, { info = false; photo = true }) { info = false; verify = true }
    if (verify && c != null) VerifySheet(rt, chatId, c.name) { verify = false }
    if (attach) ModalBottomSheet({ attach = false }) {
        FlowRow(Modifier.fillMaxWidth().padding(16.dp).navigationBarsPadding(), Arrangement.SpaceEvenly) {
            AttachItem("Gallery", MIcons.Photo) { leaveFor { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) } }
            AttachItem("Camera", MIcons.Camera) { takePicture() }
            AttachItem("Document", MIcons.Document) { leaveFor { documents.launch(arrayOf("*/*")) } }
            AttachItem("Audio", MIcons.Music) { leaveFor { documents.launch(arrayOf("audio/*")) } }
            AttachItem("Location", Icons.Filled.LocationOn) { attach = false; place = true }
        }
    }
    react?.let { m -> ModalBottomSheet({ react = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) { EmojiPicker(Modifier.fillMaxWidth().fillMaxHeight(.7f).navigationBarsPadding()) { e -> react = null; act { rt.react(m.id, e) } } } }
    who?.let { id ->
        val m by produceState<Message?>(null, id, newest) { value = rt.message(id) }
        ModalBottomSheet({ who = null }) {
            Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
                Text("Reactions", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.titleMedium)
                m?.reactions?.forEach { (u, e) -> ListItem({ Text(if (u == me) "You" else name) }, if (u == me) Modifier.clickable { who = null; act { rt.react(id, "") } } else Modifier, supportingContent = if (u == me) ({ Text("Tap to remove") }) else null, trailingContent = { Text(e, style = MaterialTheme.typography.headlineSmall) }, colors = ListItemDefaults.colors(containerColor = Color.Transparent)) }
            }
        }
    }
    about?.let { m ->
        val i by produceState<Pair<MessageInfo?, String?>>(null to null) { var r: MessageInfo? = null; val p = attempt { r = rt.api.messageInfo(m.id) }; value = r to p }
        AlertDialog({ about = null }, { TextButton({ about = null }) { Text("Close") } }, title = { Text("Message info") }, text = {
            Column { val x = i.first; fun t(v: Long?) = v?.let { dayLabel(dayOf(it)) + ", " + clock(it) } ?: "Not yet"
                if (i.second != null) Text(i.second!!) else if (x == null) CircularProgressIndicator() else { Text("Sent: " + t(x.sentAt)); Text("Delivered: " + t(x.deliveredAt)); Text("Read: " + if (x.readAt == null && rt.me.value?.readReceipts == false) "Read receipts are off" else t(x.readAt)); if (m.files.any { f -> f.voice }) Text("Played: " + t(x.playedAt)) } }
        })
    }
    if (clearChat) AlertDialog({ clearChat = false }, { TextButton({ clearChat = false; act { rt.api.updateChat(chatId, clear = true); rt.awaitEngine()?.sync() } }) { Text("Clear chat") } }, dismissButton = { TextButton({ clearChat = false }) { Text("Cancel") } }, title = { Text("Clear this chat?") }, text = { Text("All messages in this chat are removed from this account. The chat stays in your list.") })
    if (delete.isNotEmpty()) {
        val l = delete; val own = l.all { it.mine && !it.deleted }; val my by rt.me.collectAsStateWithLifecycle(); val all = own && (my?.special == true || l.all { System.currentTimeMillis() - it.at < DELETE_WINDOW })
        AlertDialog({ delete = emptyList() }, {
            Column(horizontalAlignment = Alignment.End) {
                if (all) TextButton({ delete = emptyList(); marked = emptyList(); scope.launch {
                    val p = try { l.forEach { rt.deleteForEveryone(it.id) }; null } catch (_: IOException) { "No internet. The message was not deleted." } catch (_: SignedOut) { "Signed out." } catch (_: ApiException) { "Older than 30 minutes: this can only be deleted for you." }
                    p?.let { snack.showSnackbar(it) }
                } }) { Text("Delete for everyone") }
                TextButton({ delete = emptyList(); marked = emptyList(); act { l.forEach { rt.deleteForMe(it.id) } } }) { Text("Delete for me") }
                TextButton({ delete = emptyList() }) { Text("Cancel") }
            }
        }, title = { Text(if (l.size == 1) "Delete message?" else "Delete ${l.size} messages?") }, text = { Text(if (all) "\"For everyone\" also removes it from $name's phone." + (if (my?.special == true) "" else " It works for 30 minutes after sending.") else if (own) "It was sent more than 30 minutes ago, so it can only be removed from this phone." else "It is removed from this phone only.") })
    }
}

/** "typing…" that ends by itself, even when the other phone lost its connection. */
@Composable
internal fun typingNow(t: Typing?): String? {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }; val until = t?.until ?: 0
    LaunchedEffect(until) { now = System.currentTimeMillis(); delay((until - now).coerceAtLeast(0)); now = System.currentTimeMillis() }
    return if (until > now) (if (t!!.audio) "recording audio…" else "typing…") else null
}

@Composable
private fun AttachItem(label: String, icon: ImageVector, go: () -> Unit) = Column(Modifier.width(96.dp).clickable(onClick = go).padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Surface(Modifier.size(56.dp), androidx.compose.foundation.shape.CircleShape, MaterialTheme.colorScheme.primaryContainer) { Box(contentAlignment = Alignment.Center) { Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer) } }
    Spacer(Modifier.height(6.dp)); Text(label, style = MaterialTheme.typography.labelMedium)
}

/** Floats above the selected message, or below it when there is no room. */
@Composable
private fun ReactionPill(mine: String?, message: Rect, list: Rect, pick: (String) -> Unit, more: () -> Unit) {
    val d = androidx.compose.ui.platform.LocalDensity.current; val high = with(d) { 60.dp.toPx() }; if (list.height < high) return
    val above = message.top - list.top - high; val y = if (above >= 0) above else (message.bottom - list.top).coerceAtMost(list.height - high)
    Surface(Modifier.padding(horizontal = 10.dp).fillMaxWidth().offset { androidx.compose.ui.unit.IntOffset(0, y.toInt()) }.height(56.dp), androidx.compose.foundation.shape.CircleShape, MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 6.dp) {
        Row(Modifier.padding(horizontal = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            for (e in listOf("👍", "❤️", "😂", "😮", "😢", "🙏")) Box(Modifier.size(46.dp).clip(androidx.compose.foundation.shape.CircleShape).background(if (mine == e) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent).clickable { pick(e) }, Alignment.Center) { Text(e, style = MaterialTheme.typography.headlineMedium) }
            Box(Modifier.size(38.dp).clip(androidx.compose.foundation.shape.CircleShape).background(MaterialTheme.colorScheme.onSurface.copy(alpha = .16f)).clickable(onClick = more), Alignment.Center) { Icon(Icons.Filled.Add, "More emoji") }
        }
    }
}

/** The message being answered, inside the same rounded box as the text. */
@Composable
private fun AnswerCard(m: Message, peer: String, editing: Boolean, cancel: () -> Unit) = Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 6.dp).height(IntrinsicSize.Min).clip(androidx.compose.foundation.shape.RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = .07f))) {
    Box(Modifier.width(5.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
    if (editing) Column(Modifier.weight(1f).padding(10.dp, 8.dp)) { Text("Edit message", style = MaterialTheme.typography.labelMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary); Text(preview(m), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    else QuoteText(m, peer, Modifier.weight(1f).padding(10.dp, 8.dp))
    (m.files.firstOrNull()?.thumb ?: m.place?.thumb)?.let { Thumb(it, Modifier.width(52.dp).fillMaxHeight()) }
    IconButton(cancel, Modifier.size(40.dp)) { Icon(Icons.Filled.Close, "Cancel reply", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
}

/** Searches this chat only; a tap goes to the message. */
@Composable
private fun ChatSearch(rt: ChatRuntime, chatId: String, name: String, close: () -> Unit, go: (String) -> Unit) {
    var q by rememberSaveable { mutableStateOf("") }; var hits by remember { mutableStateOf<List<MessageRow>?>(null) }
    LaunchedEffect(q) { if (q.isBlank()) hits = null else { delay(200); hits = rt.search(q, chatId) } }
    SubPage("Search: $name", close) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
            OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(16.dp, 8.dp), placeholder = { Text("Search messages") }, singleLine = true)
            LazyColumn(Modifier.weight(1f)) {
                items(hits.orEmpty(), { it.row }) { m -> ListItem({ Text(m.text, maxLines = 2, overflow = TextOverflow.Ellipsis) }, Modifier.clickable { go(m.id) }, supportingContent = { Text((if (m.mine) "You, " else "$name, ") + listTime(m.at)) }) }
                if (hits?.isEmpty() == true) item { Text("Nothing found", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

/** Choose one or more chats. The file itself is not uploaded again. */
@Composable
private fun ForwardScreen(rt: ChatRuntime, ids: List<String>, close: () -> Unit, done: (Int) -> Unit) {
    val chats by remember { rt.chats() }.collectAsStateWithLifecycle(emptyList()); var to by remember { mutableStateOf<Set<String>>(emptySet()) }; val scope = rememberSafeScope(rt); var problem by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }
    SubPage("Forward to…", close, actions = { TextButton({ busy = true; scope.launch { problem = attempt { rt.forward(ids, to.toList()) }; busy = false; if (problem == null) done(to.size) } }, enabled = to.isNotEmpty() && !busy) { Text("Send (${to.size})") } }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            problem?.let { item("p") { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) } }
            items(chats.filter { !it.blocked }, { it.id }) { c -> ListItem({ Text(c.name) }, Modifier.clickable { to = if (c.id in to) to - c.id else if (to.size < 5) to + c.id else to }, leadingContent = { PersonPhoto(rt, c.name, c.peerId, c.avatar) }, trailingContent = { Checkbox(c.id in to, null) }) }
        }
    }
}

/** Two people compare these keys face to face or on a call. That is what rules out a dishonest server. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun VerifySheet(rt: ChatRuntime, chatId: String, name: String, close: () -> Unit) {
    var keys by remember { mutableStateOf<Fingerprints?>(null) }; var problem by remember { mutableStateOf<String?>(null) }; var round by remember { mutableIntStateOf(0) }; val scope = rememberSafeScope(rt)
    LaunchedEffect(round) { try { keys = rt.fingerprints(chatId) } catch (e: IOException) { problem = "No internet. Try again." } catch (e: ApiException) { problem = "$name's keys are not available." } catch (e: SignedOut) { problem = "Signed out." } catch (e: UntrustedKey) { problem = "The server returned a key that does not check out. Do not send anything private." } }
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        // Full height from the start: a sheet that grows when the keys arrive could stay half below the screen.
        Column(Modifier.fillMaxHeight(.92f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).navigationBarsPadding().padding(bottom = 16.dp)) {
            Text("Verify $name", style = MaterialTheme.typography.titleLarge); Spacer(Modifier.height(8.dp))
            Text("Open this screen on both phones. Your key here must match what $name sees for you, and the other way round.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            problem?.let { Text(it, Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.error) }
            keys?.let { k ->
                KeyText("Your key", k.mine)
                k.theirs.forEachIndexed { i, x ->
                    KeyText(if (k.theirs.size == 1) "$name's key" else "$name's key ${i + 1}", x.fingerprint)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("I compared it and it matches", Modifier.weight(1f))
                        Switch(x.verified, { yes -> scope.launch { try { rt.setVerified(chatId, x, yes) } catch (e: IllegalStateException) { problem = "The key changed while you were comparing. Look again." }; round++ } })
                    }
                }
            }
        }
    }
}
@Composable
private fun KeyText(label: String, key: String) { Spacer(Modifier.height(16.dp)); Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary); Text(key, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) }

