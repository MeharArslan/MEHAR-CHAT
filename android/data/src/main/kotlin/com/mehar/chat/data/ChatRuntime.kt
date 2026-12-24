package com.mehar.chat.data

import android.content.Context
import android.os.Build
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import android.net.ConnectivityManager
import android.net.Network
import androidx.paging.InvalidatingPagingSourceFactory
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.room.InvalidationTracker
import androidx.room.Room
import com.mehar.chat.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

class ChatConfig(val serverUrl: String, val crypto: E2ee, val push: PushConfig? = null, val version: String = "")
class PushConfig(val projectId: String, val appId: String, val apiKey: String, val senderId: String)

/**
 * The whole messenger behind one object. MEHAR FINANCE can later create the same object and show the same screens;
 * nothing here knows which app it runs in.
 */
class ChatRuntime private constructor(private val context: Context, val config: ChatConfig) {
    val crashes = CrashLog(context, config.version)
    /** Last net under everything that runs by itself: the problem is recorded and the app goes on. Screens use it too. */
    val guard = CoroutineExceptionHandler { _, e -> if (e is Error) throw e; crashes.survived(e) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + guard)
    private val box = SecretBox(context)
    private val creds = SecureCredentials(context, box)
    val db: ChatDatabase = Room.databaseBuilder(context, ChatDatabase::class.java, "mehar-chat.db").addMigrations(ChatDatabase.FROM_1, ChatDatabase.FROM_2, ChatDatabase.FROM_3).build()
    private val http = OkHttpPort(config.serverUrl)
    val api = Api(http, creds)
    private val ui = context.getSharedPreferences("mehar_chat_media", Context.MODE_PRIVATE)
    val media = MediaFiles(context, api, http)
    val recorder = VoiceRecorder(context, media)
    val player = SoundPlayer(context, scope)
    val places = PlaceFinder(context)
    val tiles = MapTiles(context, config.version)
    private val store = RoomStore(db, box, media::remove)
    private val live = LiveSocket(config.serverUrl, api, creds) { front.value }
    val notifications = Notifications(context)
    val phoneBook = PhoneBook(context)
    val appLock = AppLock(context)
    /** People from my contacts who have an account, by user ID. */
    val known: StateFlow<Map<String, ContactRow>> = db.contacts().watchUsers().map { l -> l.associateBy { it.userId!! } }.stateIn(scope, SharingStarted.Eagerly, emptyMap())
    val contacts: Flow<List<ContactRow>> = db.contacts().watch()
    private val _me = MutableStateFlow<Me?>(null)
    val me: StateFlow<Me?> = _me
    /** Goes up each time the live connection is made, so that screens can load again what may be old. */
    private val _connections = MutableStateFlow(0)
    val connections: StateFlow<Int> = _connections

    private val _user = MutableStateFlow<Login>(Login.Loading)
    val login: StateFlow<Login> = _user
    private val front = MutableStateFlow(false)
    /** True while [StayConnected] runs. */
    internal val background = MutableStateFlow(false)
    /** Receive messages at once while the app is closed, without Google's push. On until push is set up. */
    var stayConnected: Boolean get() = ui.getBoolean("stay", config.push == null)
        set(v) { ui.edit().putBoolean("stay", v).apply(); if (v) stayReachable() else StayConnected.stop(context) }
    /** Android may put the connection to sleep unless the person allows the app to work in the background. */
    val batteryAllowed get() = context.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    var batteryAsked: Boolean get() = ui.getBoolean("battery", false); set(v) = ui.edit().putBoolean("battery", v).apply()
    fun stayReachable() { if (stayConnected && login.value is Login.In) StayConnected.start(context) }
    private val _online = MutableStateFlow<Set<String>>(emptySet())
    val online: StateFlow<Set<String>> = _online
    /** chatId -> time the signal ends by itself. */
    private val _typing = MutableStateFlow<Map<String, Typing>>(emptyMap())
    val typing: StateFlow<Map<String, Typing>> = _typing
    @Volatile var openChatId: String? = null
        set(v) { field = v; engine?.reading = v }
    /** Goes up when somebody asked for a code; only for people who may invite. */
    private val _asked = MutableStateFlow(0)
    val asked: StateFlow<Int> = _asked
    private var engine: ChatEngine? = null
    private val flushing = AtomicBoolean()

    /** What was really compiled in, read from the native library. */
    val cryptoVersion: String by lazy { (config.crypto as? com.mehar.chat.olm.OlmE2ee)?.version?.substringBefore(' ') ?: "none" }
    val ready: Boolean get() = config.serverUrl.isNotEmpty() && config.crypto !== EncryptionNotApproved

    init {
        crashes.install()
        scope.launch { setUser(creds.load()); if (login.value !is Login.In) StayConnected.stop(context) }
        scope.launch(Dispatchers.Main.immediate) {
            ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) { front.value = true; live.front(true); stayReachable() }
                override fun onStop(owner: LifecycleOwner) { front.value = false; live.front(false) }
            })
            // Connected while the app is on the screen, and also while the background connection is switched on.
            combine(login, front, background) { l, f, b -> (l as? Login.In)?.takeIf { f || b } }.distinctUntilChanged().collectLatest { if (it != null) withContext(Dispatchers.Default) { live.run(::onLive) } }
        }
        // Text shown while the phone was open is hidden again when it is locked, and comes back when it is opened.
        androidx.core.content.ContextCompat.registerReceiver(context, object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) { if (notifications.showPreview && !notifications.showOnLockScreen) redrawNotifications(i.action == android.content.Intent.ACTION_SCREEN_OFF) }
        }, android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF).apply { addAction(android.content.Intent.ACTION_USER_PRESENT) }, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        // Mobile data or Wi-Fi came back or changed: connect now instead of waiting for the next try.
        context.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var last: Network? = null; private var lost = false
            override fun onAvailable(network: Network) { val again = lost || last != null && last != network; last = network; lost = false; if (again) live.reconnect() }
            override fun onLost(network: Network) { if (network == last) lost = true }
        })
    }

    private fun setUser(c: Credentials?) {
        engine = c?.let { ChatEngine(it.userId, api, store, config.crypto, uploader = media, onNotice = { notifications.codeRequest(); _asked.update { n -> n + 1 } }) { chat, m -> if (openChatId != chat.id && (chat.mutedUntil ?: 0) < System.currentTimeMillis()) notifyAbout(chat) } }
        if (c == null || c.accessToken.isEmpty()) _me.value = null
        _user.value = when { c == null -> Login.Out; c.accessToken.isEmpty() -> Login.NeedsPin(c.phone); else -> Login.In(c.userId) }
    }
    /** [again]: the same messages, only shown differently (lock screen, switches in Settings). */
    private suspend fun notifyAbout(chat: Chat, again: Boolean = false, locked: Boolean? = null) {
        val lines = db.messages().unread(chat.id, chat.lastReadSeq, 6).map { it.toCore() }.reversed()
        if (lines.isEmpty()) return notifications.clear(chat.id)
        val c = named(chat); val face = roundFace(chat.avatar?.let { a -> withTimeoutOrNull(4_000) { photo(chat.peerId, a) } }, c.name, c.peerId)
        if (locked == null) notifications.chat(c, lines, face, again) else notifications.chat(c, lines, face, again, locked)
    }
    fun redrawNotifications(locked: Boolean? = null) { scope.launch { for (id in notifications.shown()) db.chats().get(id)?.toCore()?.let { notifyAbout(it, true, locked) } } }
    suspend fun markPlayed(messageId: String) { try { awaitEngine()?.markPlayed(messageId) } catch (_: IOException) {} catch (_: ApiException) {} catch (_: SignedOut) {} }
    suspend fun awaitEngine(): ChatEngine? { login.first { it != Login.Loading }; return engine.takeIf { login.value is Login.In } }

    // ---------- account ----------

    /** One-time code from an invitation: a new account, or a new password for a forgotten one. */
    suspend fun activate(phone: String, code: String, password: String) = join(phone) { name, a -> api.activate(phone, code, password, name, config.crypto.suite, a) }
    /** An account that already exists, on this phone for the first time. */
    suspend fun signIn(phone: String, password: String) {
        if (creds.load()?.phone == phone) return loginWithPin(password)
        join(phone) { name, a -> api.loginNewPhone(phone, password, name, config.crypto.suite, a) }
    }
    private suspend fun join(phone: String, call: suspend (String, NewAccount) -> Credentials) {
        check(ready) { "not configured" }
        val before = creds.load()
        if (before != null && before.phone != phone) throw ApiException(409, "other_account_here") // its messages are on this phone
        val oldAccount = store.account(); val oldIdentity = store.identity()
        val a = withContext(Dispatchers.Default) { config.crypto.createAccount(100) }
        store.atomically { store.saveAccount(a.state); store.saveIdentity(a.identity) } // private keys are on disk before the public ones leave the phone
        val c = try { call("${Build.MANUFACTURER} ${Build.MODEL}".take(60), a) } catch (e: Exception) {
            withContext(NonCancellable) { store.atomically { oldAccount?.let { store.saveAccount(it) }; oldIdentity?.let { store.saveIdentity(it) } } }
            throw e
        }
        store.atomically { db.state().forgetSessions(); db.state().forgetEnvelopes(); db.state().forgetDeviceLists() }
        store.saveAccount(config.crypto.markPublished(checkNotNull(store.account())))
        db.state().saveNumber(NumberRow(FALLBACK_AT, System.currentTimeMillis()))
        setUser(c)
        config.push?.let { Push.start(context, it) }
        stayReachable(); SyncWorker.start(context); SyncWorker.keepAlive(context, config.push != null)
    }
    suspend fun loginWithPin(pin: String) { setUser(api.login(pin)); config.push?.let { Push.start(context, it) }; SyncWorker.start(context) } // logout removed the push token
    /** Keeps messages and keys on this phone; the PIN opens them again. */
    suspend fun logout() { try { api.logout() } catch (_: IOException) {} catch (_: SignedOut) {} catch (_: ApiException) {}; lock() }
    private suspend fun lock() { StayConnected.stop(context); notifications.clearAll(); creds.load()?.let { val c = it.with("", ""); creds.save(c); setUser(c) } }

    // ---------- messages ----------

    fun chats(archived: Boolean = false): Flow<List<Chat>> = db.chats().watch(archived).combine(known) { l, k -> l.map { it.toCore().let { c -> c.copy(name = k[c.peerId]?.name ?: c.name) } } }.flowOn(Dispatchers.Default)
    fun chat(id: String): Flow<Chat?> = db.chats().watchOne(id).combine(known) { r, k -> r?.toCore()?.let { c -> c.copy(name = k[c.peerId]?.name ?: c.name) } }
    /** Like the lists: the name saved on this phone comes first. */
    private fun named(c: Chat) = c.copy(name = known.value[c.peerId]?.name ?: c.name)
    /** Where to start reading so that this message is on the screen with a few newer ones below it. Null = not on this phone. */
    suspend fun startFor(chatId: String, id: String): Long? = db.messages().get(id)?.let { m -> db.messages().newer(chatId, m.sortKey, 12).lastOrNull()?.sortKey ?: m.sortKey }
    fun messages(chatId: String, startAt: Long? = null): Flow<PagingData<MessageRow>> = channelFlow {
        val f = InvalidatingPagingSourceFactory { MessagePages(db.messages(), chatId) }
        launch { changes("messages").collect { f.invalidate() } }
        Pager(PagingConfig(pageSize = 40, prefetchDistance = 30, initialLoadSize = 80, enablePlaceholders = false, maxSize = 400), initialKey = startAt, pagingSourceFactory = f).flow.collect { send(it) }
    }
    private fun changes(table: String): Flow<Unit> = callbackFlow {
        val o = object : InvalidationTracker.Observer(table) { override fun onInvalidated(tables: Set<String>) { trySend(Unit) } }
        withContext(Dispatchers.IO) { db.invalidationTracker.addObserver(o) }
        awaitClose { scope.launch(Dispatchers.IO) { db.invalidationTracker.removeObserver(o) } }
    }.conflate()

    suspend fun send(chatId: String, text: String, replyTo: String? = null, files: List<FileRef> = emptyList(), place: Place? = null) { awaitEngine()?.compose(chatId, text, replyTo, files, place = place); push() }
    suspend fun forward(ids: List<String>, chats: List<String>) { val e = awaitEngine() ?: return; for (c in chats) for (id in ids) e.forward(id, c); push() }
    suspend fun message(id: String): Message? = db.messages().get(id)?.toCore()
    /** Messages with files around [m], oldest first, for swiping through them. */
    suspend fun pictures(m: Message): List<Message> = (db.messages().filesBefore(m.chatId, m.sortKey, 300).reversed() + db.messages().filesAfter(m.chatId, m.sortKey, 300)).map { it.toCore() }
    /** Small things load by themselves; video and documents wait for a tap. */
    fun autoLoad(f: FileRef) {
        if (media.has(f) || f.local || f.id in media.failed.value || f.id in media.progress.value || f.kind == FileKind.VIDEO || f.kind == FileKind.DOCUMENT || f.kind == FileKind.AUDIO) return
        if (autoLoadOn == 0 || autoLoadOn == 1 && context.getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered) return
        scope.launch { load(f) }
    }
    /** 0 never, 1 only on Wi-Fi, 2 always. */
    var autoLoadOn: Int get() = ui.getInt("auto", 2); set(v) = ui.edit().putInt("auto", v).apply()
    /** Size of the text in messages, 1 = normal. */
    var textScale: Float get() = ui.getFloat("text", 1f); set(v) = ui.edit().putFloat("text", v).apply()
    /** Null when it worked, else the reason. */
    suspend fun load(f: FileRef): String? = try { media.fetch(f); null } catch (_: IOException) { "No connection. Try again." } catch (e: ApiException) { if (e.status == 404) "This file is no longer on the server." else "This file cannot be opened." } catch (_: SignedOut) { "Signed out." }
    suspend fun edit(id: String, text: String) { awaitEngine()?.edit(id, text); push() }
    suspend fun react(id: String, emoji: String) { awaitEngine()?.react(id, emoji); push() }
    suspend fun retry(id: String) { awaitEngine()?.retry(id); push() }
    suspend fun deleteForEveryone(id: String) { awaitEngine()?.deleteForEveryone(id) }
    suspend fun deleteForMe(id: String) {
        val m = message(id) ?: return
        db.state().removeOutbox(id); db.messages().deleteForMe(id); media.remove(m.files.filter { db.messages().usesFile(it.id) == 0 })
        db.chats().get(m.chatId)?.takeIf { it.lastMessageId == id || it.lastMessageId?.endsWith(":$id") == true }?.let { c -> val n = db.messages().from(m.chatId, Long.MAX_VALUE, 1).firstOrNull()?.toCore(); db.chats().save(c.copy(lastText = n?.let(::preview).orEmpty(), lastMine = n?.mine ?: false, lastState = n?.takeIf { it.mine && !it.deleted }?.state?.ordinal, lastMessageId = n?.id)) }
    }
    suspend fun saveDraft(chatId: String, text: String) = db.chats().draft(chatId, text)
    /** [mark] also removes a mark the person set by hand, without opening the chat. */
    suspend fun markRead(chatId: String, mark: Boolean = false) { notifications.clear(chatId); try { awaitEngine()?.let { e -> if (mark) e.reading = chatId; e.markRead(chatId); if (mark && openChatId != chatId) e.reading = openChatId } } catch (_: IOException) { SyncWorker.start(context) } catch (_: ApiException) { SyncWorker.start(context) } catch (_: SignedOut) { lock() } }
    fun typing(chatId: String, on: Boolean, audio: Boolean = false) = live.typing(chatId, on, audio)
    /** Words are matched by their beginning. Quotes stop search operators from being interpreted. */
    suspend fun search(text: String, chatId: String? = null) = text.split(Regex("""\s+""")).map { it.replace("\"", "") }.filter { it.isNotBlank() }.joinToString(" ") { "\"$it*\"" }
        .let { if (it.isEmpty()) emptyList() else if (chatId == null) db.messages().search(it, 100) else db.messages().searchIn(chatId, it, 200) }
    suspend fun fingerprints(chatId: String) = awaitEngine()?.fingerprints(chatId)
    suspend fun setVerified(chatId: String, k: PeerKey, yes: Boolean) { awaitEngine()?.setVerified(chatId, k.deviceId, k.fingerprint, yes) }
    suspend fun acceptNewKeys(chatId: String) { awaitEngine()?.acceptNewKeys(chatId); push() }
    suspend fun startChat(number: String): String? {
        val e164 = normalizePhone(number) ?: return null
        val found = api.lookup(listOf(phoneHash(e164))).firstOrNull() ?: return null
        return openChatWith(found.id)
    }
    suspend fun openChatWith(userId: String): String = api.openChat(userId).also { awaitEngine()?.refreshChats() }

    // ---------- contacts, invitations ----------

    private val syncingContacts = kotlinx.coroutines.sync.Mutex()
    /**
     * Finds which of the phone's contacts have an account. New numbers are asked for at once; the whole list only when [all] is set
     * or enough time has passed for the list's size, because the server limits lookups per day to stop number guessing.
     */
    suspend fun syncContacts(all: Boolean = false) {
        if (!phoneBook.allowed) { if (db.contacts().all().isNotEmpty()) db.contacts().replace(emptyList()); return }
        if (login.value !is Login.In || !syncingContacts.tryLock()) return
        try {
            val mine = creds.load()?.phone; val book = withContext(Dispatchers.IO) { phoneBook.read() }.filterKeys { it != mine }
            val old = db.contacts().all().associateBy { it.phone }; val now = System.currentTimeMillis()
            val wait = maxOf(10 * 60_000L, book.size * 86_400_000L / 8_000)
            val whole = all || old.isEmpty() || now - (db.state().number(CONTACTS_AT) ?: 0) > wait
            // Names show up even without internet.
            if (old.isEmpty()) { db.state().saveNumber(NumberRow(CONTACTS_AT, 0)); db.contacts().replace(book.map { (p, n) -> ContactRow(p, n, null, null) }) }
            val ask = book.keys.filter { whole || it !in old }; val found = HashMap<String, FoundUser>()
            for (part in ask.chunked(500)) {
                val byHash = part.associateBy { java.util.Base64.getEncoder().encodeToString(phoneHash(it)) }
                api.lookup(part.map(::phoneHash)).forEach { f -> byHash[f.hash]?.let { found[it] = f } }
            }
            val asked = ask.toSet()
            db.contacts().replace(book.map { (p, n) -> if (p in asked) ContactRow(p, n, found[p]?.id, found[p]?.avatar) else ContactRow(p, n, old[p]?.userId, old[p]?.avatar) })
            if (whole) db.state().saveNumber(NumberRow(CONTACTS_AT, now))
        } finally { syncingContacts.unlock() }
    }
    /** The part after # is never sent to a server by a browser. */
    fun inviteLink(i: Invite) = "${config.serverUrl}/i#p=${i.phone.filter(Char::isDigit)}&c=${i.code.filter(Char::isLetterOrDigit)}"

    // ---------- profile, privacy ----------

    suspend fun loadMe() { _me.value = api.me() }
    suspend fun updateMe(name: String? = null, about: String? = null, lastSeen: Audience? = null, online: Audience? = null, photo: Audience? = null, aboutVisible: Audience? = null, readReceipts: Boolean? = null, typing: Boolean? = null) {
        api.updateMe(name, about, lastSeen, online, photo, aboutVisible, readReceipts, typing); loadMe()
    }
    /** A finished JPEG, or null to remove the photo. */
    suspend fun setPhoto(data: ByteArray?) {
        api.withToken { t -> if (data == null) http.bytes("DELETE", "/v1/me/avatar", t) else http.bytes("PUT", "/v1/me/avatar", t, "image/jpeg", data) }
        loadMe()
    }
    /** The photo as a file in the app's private cache, or null. [avatar] changes with every new photo. */
    suspend fun photo(userId: String, avatar: String): java.io.File? = withContext(Dispatchers.IO) {
        if (!avatar.all { it.isLetterOrDigit() || it == '-' }) return@withContext null
        val f = java.io.File(context.cacheDir, "photos/$avatar"); if (f.exists()) return@withContext f
        try {
            val b = api.withToken { http.bytes("GET", "/v1/users/$userId/avatar", it) }
            f.parentFile!!.mkdirs(); val t = java.io.File.createTempFile("photo", null, f.parentFile); t.writeBytes(b); t.renameTo(f); f
        } catch (_: IOException) { null } catch (_: ApiException) { null } catch (_: SignedOut) { null } // a missing photo is never a reason to stop
    }
    suspend fun profile(userId: String): Profile = api.profile(userId).also { p -> _online.update { if (p.online == true) it + userId else it - userId } }
    suspend fun block(userId: String, on: Boolean) { api.block(userId, on); awaitEngine()?.refreshChats() }

    /** Sends now if possible. The worker finishes the job if the app is closed or the connection is bad. */
    private fun push() {
        SyncWorker.start(context)
        if (!flushing.compareAndSet(false, true)) return
        scope.launch { try { while (sendAll() is FlushResult.RetryIn) delay(3_000) } finally { flushing.set(false) }; if (db.state().outbox().any { it.envelopes == null } && live.connected) push() }
    }

    private suspend fun sendAll(): FlushResult { val e = awaitEngine() ?: return FlushResult.NeedsLogin; val r = e.flush(); if (r != FlushResult.Done) return r; val u = e.uploadPending(); return if (u == FlushResult.Done) e.flush() else u }

    /** One full round: receive, send, look after keys. Used by the worker and after a push. */
    suspend fun round(): FlushResult {
        val e = awaitEngine() ?: return FlushResult.NeedsLogin
        return try { e.sync(); e.sendReads(); e.sendPlayed(); val r = sendAll(); lookAfterKeys(e); uploadPushToken(); r }
        catch (_: SignedOut) { lock(); FlushResult.NeedsLogin }
        catch (_: IOException) { FlushResult.RetryIn(0) }
        catch (x: ApiException) { FlushResult.RetryIn(x.retryAfterMs ?: 0) }
    }

    /** One-time keys are refilled when low; the reusable fallback key is replaced every week. */
    private suspend fun lookAfterKeys(e: ChatEngine) {
        val now = System.currentTimeMillis(); val due = now - (db.state().number(FALLBACK_AT) ?: 0) > 7 * 86_400_000L
        e.topUpKeys(rotateReusable = due)
        if (due) db.state().saveNumber(NumberRow(FALLBACK_AT, now))
    }

    private suspend fun onLive(x: Live) {
        val e = engine ?: return
        try {
            when (x) {
                Live.Connected -> {
                    _online.value = emptySet(); _typing.value = emptyMap(); _connections.update { it + 1 }; round()
                    e.refreshChats(); loadMe(); syncContacts() // names, photos and blocks changed while away
                }
                Live.SignedOutByServer -> lock()
                is Live.Event -> when (x.type) {
                    "typing_start", "typing_stop" -> x.data["conversationId"]?.jsonPrimitive?.content?.let { c -> _typing.update { if (x.type == "typing_start") it + (c to Typing(System.currentTimeMillis() + 6_000, x.data["what"]?.jsonPrimitive?.content == "audio")) else it - c } }
                    "user_online", "user_offline" -> x.data["userId"]?.jsonPrimitive?.content?.let { u -> _online.update { if (x.type == "user_online") it + u else it - u } }
                    else -> if (!e.onEvent(x.type, x.data)) e.sync()
                }
            }
        } catch (_: IOException) { SyncWorker.start(context) } catch (_: ApiException) { SyncWorker.start(context) } catch (_: SignedOut) { lock() }
    }

    // ---------- push ----------

    private val prefs = context.getSharedPreferences("mehar_chat_push", Context.MODE_PRIVATE)
    fun newPushToken(token: String) { prefs.edit().putString("new", token).apply(); SyncWorker.start(context) }
    private suspend fun uploadPushToken() { prefs.getString("new", null)?.let { api.pushToken(it); prefs.edit().remove("new").apply() } }

    companion object {
        private const val FALLBACK_AT = "fallback-key-at"
        private const val CONTACTS_AT = "contacts-at"
        @Volatile private var current: ChatRuntime? = null
        fun start(context: Context, config: ChatConfig): ChatRuntime = synchronized(this) {
            current ?: ChatRuntime(context.applicationContext, config).also { current = it; it.config.push?.let { p -> Push.start(context.applicationContext, p) } }
        }
        fun get(): ChatRuntime = checkNotNull(current) { "ChatRuntime.start was not called" }
        internal fun getOrNull() = current
    }
}

data class Typing(val until: Long, val audio: Boolean)

sealed interface Login {
    data object Loading : Login
    data object Out : Login
    data class NeedsPin(val phone: String) : Login
    data class In(val userId: String) : Login
}
