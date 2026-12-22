package com.mehar.chat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import com.mehar.chat.core.*
import com.mehar.chat.data.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(rt: ChatRuntime, chatId: String, me: String, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val chat by remember(chatId) { rt.chat(chatId) }.collectAsStateWithLifecycle(null)
    val rows = remember(chatId) { rt.messages(chatId) }.collectAsLazyPagingItems()
    val online by rt.online.collectAsStateWithLifecycle(); val typing by rt.typing.collectAsStateWithLifecycle()
    val list = rememberLazyListState(); val snack = remember { SnackbarHostState() }; val clip = LocalClipboardManager.current
    var verify by remember { mutableStateOf(false) }; var info by remember { mutableStateOf(false) }
    val connection by rt.connections.collectAsStateWithLifecycle(); var peer by remember(chatId) { mutableStateOf<Profile?>(null) }
    var picked by remember { mutableStateOf<Message?>(null) }
    var reply by remember { mutableStateOf<Message?>(null) }; var editing by remember { mutableStateOf<Message?>(null) }
    var text by remember(chatId) { mutableStateOf<String?>(null) }
    val c = chat

    // Loaded again on each connection and when the person goes offline, for "last seen".
    LaunchedEffect(c?.peerId, connection, c?.peerId in online) { if (c != null && connection > 0) try { peer = rt.profile(c.peerId) } catch (_: IOException) {} catch (_: ApiException) { peer = null } catch (_: SignedOut) {} }
    LaunchedEffect(c?.id) { if (c != null && text == null) text = c.draft }
    LaunchedEffect(text) { val t = text ?: return@LaunchedEffect; if (editing == null) { delay(400); rt.saveDraft(chatId, t) } }
    LifecycleResumeEffect(chatId) { rt.openChatId = chatId; onPauseOrDispose { rt.openChatId = null } }
    LaunchedEffect(c?.lastSeq, c?.unread) { if (c != null && rt.openChatId == chatId) rt.markRead(chatId) }
    // Follow new messages only when already at the bottom, or when the new one is mine.
    val newest = if (rows.itemCount > 0) rows.peek(0) else null
    LaunchedEffect(newest?.id) { if (newest != null && (list.firstVisibleItemIndex <= 2 || newest.mine && newest.seq == null)) list.animateScrollToItem(0) }
    // Typing: start once, stop after three quiet seconds.
    var typed by remember { mutableStateOf(false) }
    LaunchedEffect(text) { if (typed && !text.isNullOrEmpty()) { rt.typing(chatId, true); delay(3_000) }; if (typed) { rt.typing(chatId, false); typed = false } }
    BackHandler(onBack = back)

    Scaffold(
        containerColor = LocalChatColors.current.canvas,
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    if (c != null) Row(Modifier.clickable(onClickLabel = "Contact info") { info = true }, verticalAlignment = Alignment.CenterVertically) {
                        PersonPhoto(rt, c.name, c.peerId, c.avatar, 40.dp); Spacer(Modifier.width(12.dp))
                        Column {
                            Text(c.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val until = typing[chatId] ?: 0; var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
                            LaunchedEffect(until) { now = System.currentTimeMillis(); delay((until - now).coerceAtLeast(0)); now = System.currentTimeMillis() }
                            val status = when { until > now -> "typing…"; c.peerId in online -> "online"; else -> peer?.lastSeen?.let(::lastSeenText) }
                            if (status != null) Text(status, style = MaterialTheme.typography.bodySmall, maxLines = 1, color = if (status.startsWith("last")) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
                        }
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().navigationBarsPadding().imePadding()) {
            if (c?.securityNotice == true) Surface(color = MaterialTheme.colorScheme.primaryContainer) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (c.hold) "${c.name}'s security key changed after you verified it. Nothing is being sent. Check with them before you continue." else "${c.name} is using a new phone or key. Confirm with them if you did not expect this.", Modifier.weight(1f).padding(vertical = 10.dp), style = MaterialTheme.typography.bodySmall)
                    TextButton({ verify = true }) { Text("Check") }
                    TextButton({ scope.launch { rt.acceptNewKeys(chatId) } }) { Text(if (c.hold) "Send anyway" else "OK") }
                }
            }
            Box(Modifier.weight(1f)) {
                MessageList(rows, list) { picked = it }
                if (rows.itemCount == 0 && rows.loadState.refresh is LoadState.NotLoading) Text("Messages here are end-to-end encrypted.\nSay salam to start.", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
                val away by remember { derivedStateOf { list.firstVisibleItemIndex > 8 } }
                if (away) SmallFloatingActionButton({ scope.launch { list.scrollToItem(0) } }, Modifier.align(Alignment.BottomEnd).padding(12.dp)) { Icon(Icons.Filled.KeyboardArrowDown, "Latest messages") }
            }
            (editing ?: reply)?.let { m ->
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (editing != null) "Edit message" else if (m.mine) "Reply to yourself" else "Reply to ${c?.name.orEmpty()}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(preview(m), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    }
                    IconButton({ if (editing != null) text = c?.draft.orEmpty(); editing = null; reply = null }) { Icon(Icons.Filled.Close, "Cancel") }
                }
            }
            if (c?.blocked == true) TextButton({ scope.launch { try { rt.block(c.peerId, false) } catch (e: IOException) { snack.showSnackbar(explain(e)) } catch (e: ApiException) { snack.showSnackbar(explain(e)) } } }, Modifier.fillMaxWidth().padding(8.dp)) { Text("You blocked ${c.name}. Tap to unblock.") }
            else Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.Bottom) {
                TextField(text.orEmpty(), { text = it; typed = true }, Modifier.weight(1f), placeholder = { Text("Message") }, maxLines = 6, shape = RoundedCornerShape(24.dp),
                    colors = TextFieldDefaults.colors(focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent, unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent))
                Spacer(Modifier.width(8.dp))
                FilledIconButton({
                    val t = text.orEmpty().trim(); val e = editing; val r = reply
                    if (t.isNotEmpty()) { text = ""; editing = null; reply = null; scope.launch { if (e != null) { rt.edit(e.id, t); text = c?.draft.orEmpty() } else rt.send(chatId, t, r?.id) } }
                }, Modifier.size(52.dp), enabled = !text.isNullOrBlank()) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
            }
        }
    }

    if (info && c != null) ContactSheet(rt, c, peer, { info = false }) { info = false; verify = true }
    if (verify && c != null) VerifySheet(rt, chatId, c.name) { verify = false }
    picked?.let { m ->
        val done = { picked = null }
        ModalBottomSheet(done, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            if (!m.deleted && m.seq != null) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), Arrangement.SpaceEvenly) {
                for (e in listOf("👍", "❤️", "😂", "😮", "😢", "🙏")) TextButton({ done(); scope.launch { rt.react(m.id, if (m.reactions[me] == e) "" else e) } }) { Text(e, style = MaterialTheme.typography.headlineSmall) }
            }
            @Composable fun action(label: String, run: suspend () -> Unit) = ListItem({ Text(label) }, Modifier.combinedClickable(onClick = { done(); scope.launch { run() } }), colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent))
            if (m.state == MessageState.FAILED && m.mine) action("Send again") { rt.retry(m.id) }
            if (!m.deleted) {
                if (m.seq != null) action("Reply") { editing = null; reply = m }
                if (m.text.isNotEmpty()) action("Copy") { clip.setText(AnnotatedString(m.text)) }
                if (m.mine && m.seq != null && System.currentTimeMillis() - m.at < 15 * 60_000) action("Edit") { reply = null; editing = m; text = m.text }
            }
            action("Delete for me") { rt.deleteForMe(m.id) }
            if (m.mine && !m.deleted) action("Delete for everyone") {
                val problem = try { rt.deleteForEveryone(m.id); null } catch (e: IOException) { "No internet. The message was not deleted." } catch (e: ApiException) { "This message is too old to delete for everyone." }
                problem?.let { snack.showSnackbar(it) }
            }
            Spacer(Modifier.navigationBarsPadding().height(12.dp))
        }
    }
}

/** Two people compare these keys face to face or on a call. That is what rules out a dishonest server. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VerifySheet(rt: ChatRuntime, chatId: String, name: String, close: () -> Unit) {
    var keys by remember { mutableStateOf<Fingerprints?>(null) }; var problem by remember { mutableStateOf<String?>(null) }; var round by remember { mutableIntStateOf(0) }; val scope = rememberCoroutineScope()
    LaunchedEffect(round) { try { keys = rt.fingerprints(chatId) } catch (e: IOException) { problem = "No internet. Try again." } catch (e: ApiException) { problem = "$name's keys are not available." } catch (e: UntrustedKey) { problem = "The server returned a key that does not check out. Do not send anything private." } }
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).navigationBarsPadding().padding(bottom = 16.dp)) {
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

/** Also used by the performance test, so what is measured is what ships. */
@Composable
fun MessageList(rows: LazyPagingItems<MessageRow>, state: LazyListState, modifier: Modifier = Modifier, onPick: (Message) -> Unit) =
    LazyColumn(modifier.fillMaxSize(), state, reverseLayout = true, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
        items(rows.itemCount, key = rows.itemKey { it.row }, contentType = { "m" }) { i ->
            val r = rows[i] ?: return@items
            val older = if (i + 1 < rows.itemCount) rows.peek(i + 1) else null
            val m = remember(r) { r.toCore() }; val day = remember(r.at) { dayOf(r.at) }
            Column {
                if (older == null || dayOf(older.at) != day) DayChip(dayLabel(day))
                Bubble(m, onPick)
            }
        }
    }

@Composable
private fun DayChip(label: String) = Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), Alignment.Center) {
    Text(label, Modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bubble(m: Message, onPick: (Message) -> Unit) = Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), if (m.mine) Arrangement.End else Arrangement.Start) {
    val colors = LocalChatColors.current
    Column(horizontalAlignment = if (m.mine) Alignment.End else Alignment.Start) {
        Column(
            Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(16.dp, 16.dp, if (m.mine) 4.dp else 16.dp, if (m.mine) 16.dp else 4.dp))
                .background(if (m.mine) colors.mine else colors.theirs).combinedClickable(onLongClick = { onPick(m) }, onClick = { if (m.state == MessageState.FAILED) onPick(m) }).padding(horizontal = 12.dp, vertical = 7.dp),
        ) {
            val quiet = m.deleted || m.unreadable
            Text(if (quiet) preview(m) else m.text, style = MaterialTheme.typography.bodyLarge, fontStyle = if (quiet) FontStyle.Italic else null, color = if (quiet) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                Text((if (m.edited && !m.deleted) "edited  " else "") + clock(m.at), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (m.mine && !m.deleted) { Spacer(Modifier.width(4.dp)); Ticks(m.state) }
            }
        }
        if (m.reactions.isNotEmpty()) Text(m.reactions.values.toSet().joinToString(" "), Modifier.padding(horizontal = 6.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 8.dp, vertical = 2.dp))
    }
}
