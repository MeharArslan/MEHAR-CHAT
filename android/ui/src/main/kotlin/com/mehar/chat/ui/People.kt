package com.mehar.chat.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mehar.chat.core.*
import com.mehar.chat.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Runs [block] and gives back the text to show when it fails. */
internal suspend fun attempt(block: suspend () -> Unit): String? = try { block(); null } catch (e: CancellationException) { throw e } catch (e: Exception) { explain(e) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SubPage(title: String, back: () -> Unit, snack: SnackbarHostState = remember { SnackbarHostState() }, actions: @Composable RowScope.() -> Unit = {}, content: @Composable (PaddingValues) -> Unit) {
    BackHandler(onBack = back)
    Scaffold(snackbarHost = { SnackbarHost(snack) }, topBar = { TopAppBar({ Text(title, fontWeight = FontWeight.SemiBold) }, navigationIcon = { IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }, actions = actions) }, content = content)
}

/** The phone's contacts: first those with an account, then, for people allowed to invite, everyone else. */
@Composable
internal fun NewChatScreen(rt: ChatRuntime, back: () -> Unit, open: (String) -> Unit) {
    val scope = rememberSafeScope(rt); val snack = remember { SnackbarHostState() }; val context = LocalContext.current
    val contacts by rt.contacts.collectAsStateWithLifecycle(null); val me by rt.me.collectAsStateWithLifecycle()
    var allowed by remember { mutableStateOf(rt.phoneBook.allowed) }; var refused by rememberSaveable { mutableStateOf(false) }; var busy by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }; var byNumber by remember { mutableStateOf(false) }; var inviting by remember { mutableStateOf<Pair<String, String>?>(null) }
    fun refresh(all: Boolean) { scope.launch { busy = true; try { attempt { rt.syncContacts(all) }?.let { snack.showSnackbar(it) } } finally { busy = false } } }
    fun start(find: suspend () -> String?) { scope.launch { busy = true; val e = try { attempt { find()?.let(open) } } finally { busy = false }; e?.let { snack.showSnackbar(it) } } }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes -> allowed = yes; refused = !yes; if (yes) refresh(true) }
    LifecycleResumeEffect(Unit) { val now = rt.phoneBook.allowed; allowed = now; if (now) refresh(false); onPauseOrDispose { } } // also after a change in the phone's settings

    SubPage("New chat", back, snack, { if (allowed) IconButton({ refresh(true) }, enabled = !busy) { Icon(Icons.Filled.Refresh, "Refresh contacts") } }) { pad ->
        val all = contacts.orEmpty().filter { query.isBlank() || it.name.contains(query, true) || it.phone.contains(query.filter(Char::isDigit).trimStart('0').ifEmpty { "-" }) }
        val here = all.filter { it.userId != null }; val others = if (me?.canInvite == true) all.filter { it.userId == null } else emptyList()
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            item("busy") { Box(Modifier.fillMaxWidth().height(4.dp)) { if (busy) LinearProgressIndicator(Modifier.fillMaxWidth()) } }
            if (allowed) item("search") { OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), placeholder = { Text("Search name or number") }, singleLine = true) }
            else item("ask") {
                Column(Modifier.padding(16.dp)) {
                    Text("Find people you know", style = MaterialTheme.typography.titleMedium); Spacer(Modifier.height(4.dp))
                    Text("MEHAR CHAT checks which of your contacts have an account. Names never leave your phone. Numbers are sent as codes (hashes), are not saved on the server and are used only for this check.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                    if (refused) Button({ rt.appLock.expectReturn = true; context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }) { Text("Open phone settings") }
                    else Button({ rt.appLock.expectReturn = true; ask.launch(Manifest.permission.READ_CONTACTS) }) { Text("Allow contacts") }
                }
            }
            item("number") { ListItem({ Text("Enter a number") }, Modifier.clickable { byNumber = true }, leadingContent = { Icon(Icons.Filled.Add, null) }) }
            if (here.isNotEmpty()) item("h1") { Heading("On MEHAR CHAT") }
            items(here, { it.phone }, { "person" }) { p ->
                ListItem({ Text(p.name) }, Modifier.clickable(enabled = !busy) { start { rt.openChatWith(p.userId!!) } }, supportingContent = { Text(p.phone) }, leadingContent = { PeekPhoto(rt, p.name, p.userId!!, p.avatar) { start { rt.openChatWith(p.userId!!) } } })
            }
            if (allowed && here.isEmpty() && query.isBlank() && !busy) item("none") { Text("None of your contacts has an account yet.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (others.isNotEmpty()) item("h2") { Heading("Invite to MEHAR CHAT") }
            items(others, { it.phone }, { "other" }) { p ->
                ListItem({ Text(p.name) }, supportingContent = { Text(p.phone) }, leadingContent = { Avatar(p.name, p.phone) }, trailingContent = { TextButton({ inviting = p.phone to p.name }) { Text("Invite") } })
            }
        }
    }
    if (byNumber) {
        var number by remember { mutableStateOf("") }; var problem by remember { mutableStateOf<String?>(null) }; var wait by remember { mutableStateOf(false) }; var missing by remember { mutableStateOf<String?>(null) }
        AlertDialog({ byNumber = false }, {
            val m = missing
            if (m != null && me?.canInvite == true) TextButton({ byNumber = false; inviting = m to "" }) { Text("Invite") }
            else TextButton({ wait = true; problem = null; scope.launch {
                val n = normalizePhone(number)
                problem = if (n == null) "Enter a complete mobile number." else attempt { rt.startChat(n)?.let(open) ?: run { missing = n } } ?: missing?.let { "$it is not on MEHAR CHAT." }
                wait = false
            } }, enabled = !wait && number.isNotBlank()) { Text("Start chat") }
        }, dismissButton = { TextButton({ byNumber = false }) { Text("Cancel") } }, title = { Text("Enter a number") }, text = { Column { Field("Mobile number", number, KeyboardType.Phone) { number = it; missing = null; problem = null }; Problem(problem) } })
    }
    inviting?.let { (phone, name) -> InviteDialog(rt, phone, name, false) { inviting = null } }
}

@Composable
internal fun Heading(text: String) = Text(text, Modifier.padding(16.dp, 16.dp, 16.dp, 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

/** Makes a one-time link and hands it to WhatsApp or any other app. [recovery] = the person has an account but lost the phone or the PIN. */
@Composable
internal fun InviteDialog(rt: ChatRuntime, phone: String, savedName: String, recovery: Boolean, now: Boolean = false, close: () -> Unit) {
    val scope = rememberSafeScope(rt); val context = LocalContext.current
    var name by remember { mutableStateOf(savedName) }; var pin by remember { mutableStateOf("") }; var link by remember { mutableStateOf<String?>(null) }; var code by remember { mutableStateOf<String?>(null) }; var problem by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }
    fun share(whatsApp: Boolean) {
        rt.appLock.expectReturn = true
        sendInvite(context, phone, codeText(code!!, link!!), whatsApp)
    }
    fun make() { busy = true; problem = null; scope.launch {
            problem = attempt { val i = if (recovery) rt.api.recoveryInvite(phone, pin) else rt.api.invite(phone, name.trim()); code = i.code; link = rt.inviteLink(i); share(true) }; busy = false
    } }
    LaunchedEffect(Unit) { if (now && !recovery && name.isNotBlank()) make() }
    AlertDialog(close, {
        if (link == null) TextButton(::make, enabled = !busy && if (recovery) pin.length >= 6 else name.isNotBlank()) { Text(if (busy) "Please wait…" else "Send on WhatsApp") }
        else TextButton({ share(true) }) { Text("WhatsApp") }
    }, dismissButton = { if (link == null) TextButton(close) { Text("Cancel") } else Row { TextButton(close) { Text("Done") }; TextButton({ share(false) }) { Text("Other app") } } },
        title = { Text(if (recovery) "New code for $savedName" else "Invite ${savedName.ifEmpty { phone }}") },
        text = {
            Column {
                if (link != null) { Text("Send this code only to $phone. It works once and for one day."); Spacer(Modifier.height(12.dp)); SelectionContainer { Text(code!!, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold) } }
                else if (recovery) { Text("Use this for a lost phone or a forgotten password. When the code is used, their old phone is signed out. Make sure it is really them who asked, then enter YOUR password."); Spacer(Modifier.height(12.dp)); PasswordField("Your password", pin) { pin = it } }
                else { Text("An account is made for $phone. They get a 6-digit code and a link that fills it in."); Spacer(Modifier.height(12.dp)); Field("Name", name, KeyboardType.Text) { name = it.take(60) } }
                Problem(problem)
            }
        })
}

private fun codeText(code: String, link: String) = "*$code* is your MEHAR CHAT code.\n\nDo not share it with anyone. It works once and for one day.\n\nOpen the app or install it here:\n$link"

private fun sendInvite(c: Context, phone: String, text: String, whatsApp: Boolean) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    if (whatsApp) for (app in listOf("com.whatsapp", "com.whatsapp.w4b")) try {
        // Opens this person's chat. If WhatsApp ignores the extra, it shows its own list to choose from.
        c.startActivity(Intent(send).setPackage(app).putExtra("jid", phone.filter(Char::isDigit) + "@s.whatsapp.net")); return
    } catch (_: ActivityNotFoundException) {}
    c.startActivity(Intent.createChooser(send, "Send invitation"))
}

/** For people the admin allowed to invite: everyone with an account or an open invitation. */
@Composable
internal fun PeoplePage(rt: ChatRuntime, open: (String) -> Unit, back: () -> Unit) {
    var list by remember { mutableStateOf<List<Person>?>(null) }; var asked by remember { mutableStateOf<List<CodeRequest>>(emptyList()) }; val news by rt.asked.collectAsStateWithLifecycle(); val scope = rememberSafeScope(rt); var problem by remember { mutableStateOf<String?>(null) }; var pick by remember { mutableStateOf<Person?>(null) }; var quick by remember { mutableStateOf(false) }; var add by remember { mutableStateOf(false) }
    fun load() { scope.launch { problem = attempt { rt.api.people().let { (a, b) -> asked = a; list = b } } } }
    LaunchedEffect(pick, add, news) { load() }
    if (add) { NewChatScreen(rt, { add = false }, open); return }
    SubPage("Invite people", back) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            item("add") { ListItem({ Text("Invite someone new") }, Modifier.clickable { add = true }, supportingContent = { Text("Choose from contacts or enter a number") }, leadingContent = { Icon(Icons.Filled.Add, null) }) }
            problem?.let { item("p") { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) } }
            if (asked.isNotEmpty()) item("rh") { Heading("Asked for a code") }
            items(asked, { "r" + it.phone }) { r ->
                ListItem({ Text(r.name.ifBlank { r.phone }) }, supportingContent = { Column { Text(r.phone + if (r.member) " · forgot password or new phone" else " · wants to join"); Row { TextButton({ quick = true; pick = Person(r.phone, r.name.ifBlank { r.phone }, if (r.member) "active" else "pending") }) { Text("Send code") }; TextButton({ scope.launch { problem = attempt { rt.api.dismissRequest(r.phone) }; load() } }) { Text("Ignore") } } } }, leadingContent = { Avatar(r.name.ifBlank { "?" }, r.phone) })
            }
            item("ph") { Heading("People") }
            items(list.orEmpty(), { it.phone }) { p ->
                ListItem({ Text(p.name) }, supportingContent = { Text(p.phone + when (p.status) { "pending" -> " · invited, not joined yet"; "disabled" -> " · switched off"; else -> "" }) }, leadingContent = { Avatar(p.name, p.phone) },
                    trailingContent = { if (p.status != "disabled") TextButton({ pick = p }) { Text("New code") } })
            }
        }
    }
    pick?.let { p -> InviteDialog(rt, p.phone, p.name, p.status == "active", quick) { pick = null; quick = false } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ContactSheet(rt: ChatRuntime, c: Chat, p: Profile?, close: () -> Unit, photo: () -> Unit, verify: () -> Unit) {
    val known by rt.known.collectAsStateWithLifecycle(); val scope = rememberSafeScope(rt); var sure by remember { mutableStateOf(false) }; var problem by remember { mutableStateOf<String?>(null) }
    val clear = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent)
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(if (c.avatar != null) Modifier.clickable(onClickLabel = "Show photo", onClick = photo) else Modifier) { PersonPhoto(rt, c.name, c.peerId, c.avatar, 128.dp) }; Spacer(Modifier.height(12.dp))
                Text(c.name, style = MaterialTheme.typography.titleLarge)
                known[c.peerId]?.let { Text(it.phone, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (p != null && p.name != c.name) Text("~ ${p.name}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!p?.about.isNullOrBlank()) ListItem({ Text(p!!.about) }, supportingContent = { Text("About") }, colors = clear)
            ListItem({ Text("Verify security key") }, Modifier.clickable(onClick = verify), supportingContent = { Text("Messages are end-to-end encrypted") }, colors = clear)
            ListItem({ Text(if (c.blocked) "Unblock ${c.name}" else "Block ${c.name}", color = MaterialTheme.colorScheme.error) }, Modifier.clickable { if (c.blocked) scope.launch { problem = attempt { rt.block(c.peerId, false) }; if (problem == null) close() } else sure = true }, colors = clear)
            problem?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
        }
    }
    if (sure) AlertDialog({ sure = false }, { TextButton({ sure = false; scope.launch { problem = attempt { rt.block(c.peerId, true) }; if (problem == null) close() } }) { Text("Block") } }, dismissButton = { TextButton({ sure = false }) { Text("Cancel") } },
        title = { Text("Block ${c.name}?") }, text = { Text("You will not get each other's messages. They are not told: their messages stay at one tick and never reach you. They also do not see your photo, about, online or last seen.") })
}
