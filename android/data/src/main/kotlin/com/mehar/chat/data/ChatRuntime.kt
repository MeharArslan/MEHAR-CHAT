package com.mehar.chat.data

import android.content.Context
import android.os.Build
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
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

class ChatConfig(val serverUrl: String, val crypto: E2ee, val push: PushConfig? = null)
class PushConfig(val projectId: String, val appId: String, val apiKey: String, val senderId: String)

/**
 * The whole messenger behind one object. MEHAR FINANCE can later create the same object and show the same screens;
 * nothing here knows which app it runs in.
 */
class ChatRuntime private constructor(private val context: Context, val config: ChatConfig) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val box = SecretBox(context)
    private val creds = SecureCredentials(context, box)
    val db: ChatDatabase = Room.databaseBuilder(context, ChatDatabase::class.java, "mehar-chat.db").build()
    private val store = RoomStore(db, box)
    val api = Api(OkHttpPort(config.serverUrl), creds)
    private val live = LiveSocket(config.serverUrl, api, creds)
    val notifications = Notifications(context)

    private val _user = MutableStateFlow<Login>(Login.Loading)
    val login: StateFlow<Login> = _user
    private val _online = MutableStateFlow<Set<String>>(emptySet())
    val online: StateFlow<Set<String>> = _online
    /** chatId -> time the signal ends by itself. */
    private val _typing = MutableStateFlow<Map<String, Long>>(emptyMap())
    val typing: StateFlow<Map<String, Long>> = _typing
    @Volatile var openChatId: String? = null
    private var engine: ChatEngine? = null
    private val flushing = AtomicBoolean()

    /** What was really compiled in, read from the native library. */
    val cryptoVersion: String by lazy { (config.crypto as? com.mehar.chat.olm.OlmE2ee)?.version?.substringBefore(' ') ?: "none" }
    val ready: Boolean get() = config.serverUrl.isNotEmpty() && config.crypto !== EncryptionNotApproved

    init {
        scope.launch { setUser(creds.load()) }
        scope.launch(Dispatchers.Main.immediate) {
            ProcessLifecycleOwner.get().lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                login.collectLatest { if (it is Login.In) withContext(Dispatchers.Default) { live.run(::onLive) } }
            }
        }
    }

    private fun setUser(c: Credentials?) {
        engine = c?.let { ChatEngine(it.userId, api, store, config.crypto) { chat, m -> if (openChatId != chat.id && (chat.mutedUntil ?: 0) < System.currentTimeMillis()) notifications.message(chat, m) } }
        _user.value = when { c == null -> Login.Out; c.accessToken.isEmpty() -> Login.NeedsPin(c.phone); else -> Login.In(c.userId) }
    }
    suspend fun awaitEngine(): ChatEngine? { login.first { it != Login.Loading }; return engine.takeIf { login.value is Login.In } }

    // ---------- account ----------

    suspend fun activate(phone: String, code: String, pin: String) {
        check(ready) { "not configured" }
        val a = withContext(Dispatchers.Default) { config.crypto.createAccount(100) }
        store.atomically { store.saveAccount(a.state); store.saveIdentity(a.identity) } // private keys are on disk before the public ones leave the phone
        val c = api.activate(phone, code, pin, "${Build.MANUFACTURER} ${Build.MODEL}".take(60), config.crypto.suite, a)
        store.saveAccount(config.crypto.markPublished(checkNotNull(store.account())))
        db.state().saveNumber(NumberRow(FALLBACK_AT, System.currentTimeMillis()))
        setUser(c)
        SyncWorker.start(context); SyncWorker.keepAlive(context)
    }
    suspend fun loginWithPin(pin: String) { setUser(api.login(pin)); config.push?.let { Push.start(context, it) }; SyncWorker.start(context) } // logout removed the push token
    /** Keeps messages and keys on this phone; the PIN opens them again. */
    suspend fun logout() { try { api.logout() } catch (_: IOException) {} catch (_: SignedOut) {} catch (_: ApiException) {}; lock() }
    private suspend fun lock() { notifications.clearAll(); creds.load()?.let { val c = it.with("", ""); creds.save(c); setUser(c) } }

    // ---------- messages ----------

    fun chats(archived: Boolean = false): Flow<List<Chat>> = db.chats().watch(archived).map { l -> l.map { it.toCore() } }.flowOn(Dispatchers.Default)
    fun chat(id: String): Flow<Chat?> = db.chats().watchOne(id).map { it?.toCore() }
    fun messages(chatId: String): Flow<PagingData<MessageRow>> = channelFlow {
        val f = InvalidatingPagingSourceFactory { MessagePages(db.messages(), chatId) }
        launch { changes("messages").collect { f.invalidate() } }
        Pager(PagingConfig(pageSize = 40, prefetchDistance = 30, initialLoadSize = 80, enablePlaceholders = false, maxSize = 400), pagingSourceFactory = f).flow.collect { send(it) }
    }
    private fun changes(table: String): Flow<Unit> = callbackFlow {
        val o = object : InvalidationTracker.Observer(table) { override fun onInvalidated(tables: Set<String>) { trySend(Unit) } }
        withContext(Dispatchers.IO) { db.invalidationTracker.addObserver(o) }
        awaitClose { scope.launch(Dispatchers.IO) { db.invalidationTracker.removeObserver(o) } }
    }.conflate()

    suspend fun send(chatId: String, text: String, replyTo: String? = null) { awaitEngine()?.compose(chatId, text, replyTo); push() }
    suspend fun edit(id: String, text: String) { awaitEngine()?.edit(id, text); push() }
    suspend fun react(id: String, emoji: String) { awaitEngine()?.react(id, emoji); push() }
    suspend fun retry(id: String) { awaitEngine()?.retry(id); push() }
    suspend fun deleteForEveryone(id: String) { awaitEngine()?.deleteForEveryone(id) }
    suspend fun deleteForMe(id: String) = db.messages().deleteForMe(id)
    suspend fun saveDraft(chatId: String, text: String) = db.chats().draft(chatId, text)
    suspend fun markRead(chatId: String) { notifications.clear(chatId); try { awaitEngine()?.markRead(chatId) } catch (_: IOException) { SyncWorker.start(context) } catch (_: ApiException) {} }
    fun typing(chatId: String, on: Boolean) = live.typing(chatId, on)
    /** Words are matched by their beginning. Quotes stop search operators from being interpreted. */
    suspend fun search(text: String) = text.split(Regex("""\s+""")).map { it.replace("\"", "") }.filter { it.isNotBlank() }.joinToString(" ") { "\"$it*\"" }
        .let { if (it.isEmpty()) emptyList() else db.messages().search(it, 100) }
    suspend fun fingerprints(chatId: String) = awaitEngine()?.fingerprints(chatId)
    suspend fun setVerified(chatId: String, k: PeerKey, yes: Boolean) { awaitEngine()?.setVerified(chatId, k.deviceId, k.fingerprint, yes) }
    suspend fun acceptNewKeys(chatId: String) { awaitEngine()?.acceptNewKeys(chatId); push() }
    suspend fun startChat(number: String): String? {
        val e164 = normalizePhone(number) ?: return null
        val found = api.lookup(listOf(phoneHash(e164))).firstOrNull() ?: return null
        return api.openChat(found.second).also { awaitEngine()?.refreshChats() }
    }

    /** Sends now if possible. The worker finishes the job if the app is closed or the connection is bad. */
    private fun push() {
        SyncWorker.start(context)
        if (!flushing.compareAndSet(false, true)) return
        scope.launch { try { while (awaitEngine()?.flush() is FlushResult.RetryIn) delay(3_000) } finally { flushing.set(false) } }
    }

    /** One full round: receive, send, look after keys. Used by the worker and after a push. */
    suspend fun round(): FlushResult {
        val e = awaitEngine() ?: return FlushResult.NeedsLogin
        return try { e.sync(); val r = e.flush(); lookAfterKeys(e); uploadPushToken(); r }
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
                Live.Connected -> { _online.value = emptySet(); round() }
                Live.SignedOutByServer -> lock()
                is Live.Event -> when (x.type) {
                    "typing_start", "typing_stop" -> x.data["conversationId"]?.jsonPrimitive?.content?.let { c -> _typing.update { if (x.type == "typing_start") it + (c to System.currentTimeMillis() + 6_000) else it - c } }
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
        @Volatile private var current: ChatRuntime? = null
        fun start(context: Context, config: ChatConfig): ChatRuntime = synchronized(this) {
            current ?: ChatRuntime(context.applicationContext, config).also { current = it; it.config.push?.let { p -> Push.start(context.applicationContext, p) } }
        }
        fun get(): ChatRuntime = checkNotNull(current) { "ChatRuntime.start was not called" }
        internal fun getOrNull() = current
    }
}

sealed interface Login {
    data object Loading : Login
    data object Out : Login
    data class NeedsPin(val phone: String) : Login
    data class In(val userId: String) : Login
}
