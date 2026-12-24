package com.mehar.chat.core

import kotlinx.serialization.json.*
import java.util.UUID

/** Memory store with real all-or-nothing behaviour, so crash tests mean something. */
class MemoryStore : Store {
    private data class S(
        val account: ByteArray? = null, val identity: ByteArray? = null, val sessions: Map<String, List<ByteArray>> = emptyMap(), val known: Map<String, RemoteDevice> = emptyMap(), val active: Map<String, Set<String>> = emptyMap(),
        val cursor: Long = 0, val seen: Set<String> = emptySet(), val chats: Map<String, Chat> = emptyMap(), val messages: Map<String, Message> = emptyMap(), val outbox: Map<String, OutboxItem> = emptyMap())
    private var s = S(); private var depth = 0
    var crashBeforeCommit = false
    override suspend fun <T> atomically(block: suspend () -> T): T {
        val before = s; depth++
        try { val r = block(); if (crashBeforeCommit && depth == 1) { crashBeforeCommit = false; throw IllegalStateException("power cut") }; return r }
        catch (e: Throwable) { s = before; throw e } finally { depth-- }
    }
    override suspend fun account() = s.account
    override suspend fun saveAccount(state: ByteArray) { s = s.copy(account = state) }
    override suspend fun identity() = s.identity
    override suspend fun saveIdentity(identity: ByteArray) { s = s.copy(identity = identity) }
    override suspend fun setVerified(deviceId: String, verified: Boolean) { s = s.copy(known = s.known + (deviceId to s.known.getValue(deviceId).let { RemoteDevice(it.deviceId, it.userId, it.suite, it.identity, verified) })) }
    override suspend fun sessions(deviceId: String) = s.sessions[deviceId].orEmpty()
    override suspend fun saveSessions(deviceId: String, sessions: List<ByteArray>) { s = s.copy(sessions = s.sessions + (deviceId to sessions)) }
    override suspend fun devices(userId: String) = s.active[userId]?.map { s.known.getValue(it) }
    override suspend fun knownDevices(userId: String) = s.known.values.filter { it.userId == userId }
    override suspend fun saveDevices(userId: String, devices: List<RemoteDevice>) { s = s.copy(known = s.known + devices.associate { d -> d.deviceId to RemoteDevice(d.deviceId, d.userId, d.suite, d.identity, s.known[d.deviceId]?.verified ?: false) }, active = s.active + (userId to devices.map { it.deviceId }.toSet())) }
    override suspend fun markDevicesStale(userId: String) { s = s.copy(active = s.active - userId) }
    override suspend fun cursor() = s.cursor
    override suspend fun saveCursor(value: Long) { s = s.copy(cursor = value) }
    override suspend fun wasSeen(messageId: String) = messageId in s.seen
    override suspend fun markSeen(messageId: String) { s = s.copy(seen = s.seen + messageId) }
    override suspend fun chat(id: String) = s.chats[id]
    override suspend fun chats() = s.chats.values.toList()
    override suspend fun saveChat(chat: Chat) { s = s.copy(chats = s.chats + (chat.id to chat)) }
    override suspend fun message(id: String) = s.messages[id]
    override suspend fun saveMessage(message: Message) { s = s.copy(messages = s.messages + (message.id to message)) }
    override suspend fun newest(chatId: String) = list(chatId).lastOrNull()
    override suspend fun newestSeq(chatId: String) = list(chatId).mapNotNull { it.seq }.maxOrNull() ?: 0
    override suspend fun countAfter(chatId: String, seq: Long) = list(chatId).count { !it.mine && (it.seq ?: 0) > seq }
    override suspend fun clearMessages(chatId: String, upTo: Long): Message? { s = s.copy(messages = s.messages.filterValues { it.chatId != chatId || (it.seq ?: Long.MAX_VALUE) > upTo }); return list(chatId).lastOrNull() }
    private val heard = LinkedHashSet<String>()
    override suspend fun playedWaiting() = heard.toList()
    override suspend fun addPlayed(id: String) { heard += id }
    override suspend fun removePlayed(ids: List<String>) { heard -= ids.toSet() }
    override suspend fun outbox() = s.outbox.values.sortedBy { it.createdAt }
    override suspend fun saveOutbox(item: OutboxItem) { s = s.copy(outbox = s.outbox + (item.id to item)) }
    override suspend fun removeOutbox(id: String) { s = s.copy(outbox = s.outbox - id) }
    fun list(chatId: String) = s.messages.values.filter { it.chatId == chatId }.sortedBy { it.sortKey }
}

/**
 * NOT ENCRYPTION. A test double that behaves like a ratchet: every message uses the next counter, and a counter can be
 * opened only once. That is enough to prove the engine never loses, repeats or rolls back session state.
 */
class CounterDouble : E2ee {
    override val suite = "test-double"
    private fun j(b: ByteArray) = Json.parseToJsonElement(b.decodeToString()).jsonObject
    private fun o(vararg p: Pair<String, Any>) = JsonObject(p.associate { (k, v) -> k to if (v is Number) JsonPrimitive(v) else JsonPrimitive(v.toString()) }).toString().encodeToByteArray()
    private fun keys(id: String, n: Int) = List(n) { val k = UUID.randomUUID().toString(); PublicKeyData("one-time", k, o("owner" to id, "k" to k)) }
    override fun createAccount(oneTimeKeys: Int): NewAccount { val id = UUID.randomUUID().toString(); return NewAccount(o("id" to id, "used" to 0), o("id" to id), PublicKeys(listOf(PublicKeyData("fallback", "f", o("owner" to id, "k" to "f"))), keys(id, oneTimeKeys))) }
    override fun moreKeys(account: ByteArray, oneTimeKeys: Int, rotateReusable: Boolean) = AccountUpdate(account, PublicKeys(emptyList(), keys(j(account).need("id"), oneTimeKeys)))
    override fun markPublished(account: ByteArray) = account
    override fun startSession(account: ByteArray, bundle: RemoteBundle): ByteArray {
        val owner = j(bundle.device.identity).need("id"); val k = bundle.keys.oneTime.firstOrNull() ?: bundle.keys.reusable.first()
        if (j(k.data).need("owner") != owner) throw UntrustedKey("bad signature")
        return o("sid" to UUID.randomUUID(), "peer" to owner, "me" to j(account).need("id"), "out" to 0, "in" to -1)
    }
    override fun encrypt(session: ByteArray, plaintext: ByteArray): Sealed {
        val s = j(session); val n = s.long("out")!!
        return Sealed(o("sid" to s.need("sid"), "peer" to s.need("peer"), "me" to s.need("me"), "out" to n + 1, "in" to s.long("in")!!), if (s.long("in") == -1L) 0 else 1,
            o("sid" to s.need("sid"), "to" to s.need("peer"), "from" to s.need("me"), "n" to n, "b" to Api.b64(plaintext)))
    }
    override fun decrypt(account: ByteArray, sessions: List<ByteArray>, sender: RemoteDevice, type: Int, ciphertext: ByteArray): Opened {
        val c = try { j(ciphertext) } catch (e: Exception) { throw CannotDecrypt("damaged") }; val a = j(account)
        if (c.need("to") != a.need("id")) throw CannotDecrypt("not for this phone")
        if (c.need("from") != j(sender.identity).need("id")) throw UntrustedKey("wrong sender")
        val old = sessions.firstOrNull { j(it).need("sid") == c.need("sid") }
        if (old == null && type != 0) throw CannotDecrypt("no session")
        val s = old?.let(::j); val n = c.long("n")!!
        if (s != null && n <= s.long("in")!!) throw CannotDecrypt("already used")
        val next = o("sid" to c.need("sid"), "peer" to c.need("from"), "me" to c.need("to"), "out" to (s?.long("out") ?: 0), "in" to n)
        return Opened(Api.unb64(c.need("b")), listOf(next) + sessions.filter { it !== old }, if (old == null) account else null)
    }
    override fun fingerprint(identity: ByteArray) = j(identity).need("id")
}

class MemoryCredentials : CredentialStore { var c: Credentials? = null; override suspend fun load() = c; override suspend fun save(c: Credentials?) { this.c = c } }
