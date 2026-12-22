package com.mehar.chat.core

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.io.IOException
import java.time.Instant
import java.util.Base64

class HttpReply(val status: Int, val body: String)
/** Throws [IOException] when there is no usable connection. */
fun interface HttpPort { suspend fun call(method: String, path: String, bearer: String?, json: String?): HttpReply }

class ApiException(val status: Int, val code: String, val retryAfterMs: Long? = null) : Exception("$status $code")
class SignedOut : Exception("signed out")

class Credentials(val userId: String, val deviceId: String, val deviceSecret: String, val phone: String, val accessToken: String, val refreshToken: String) {
    fun with(access: String, refresh: String) = Credentials(userId, deviceId, deviceSecret, phone, access, refresh)
}
/** Must be backed by the Android Keystore. */
interface CredentialStore { suspend fun load(): Credentials?; suspend fun save(c: Credentials?) }

class Envelope(val deviceId: String, val type: Int, val ciphertext: ByteArray)
class SendReply(val seq: Long, val at: Long)
class IncomingMessage(val id: String, val chatId: String, val senderId: String, val senderDeviceId: String, val seq: Long, val kind: String, val targetId: String?, val at: Long, val type: Int, val ciphertext: ByteArray)
class ServerEvent(val seq: Long, val type: String, val payload: JsonObject)
class SyncReply(val reset: Boolean, val cursor: Long, val more: Boolean, val events: List<ServerEvent>, val messages: List<IncomingMessage>)
class RemoteChat(val id: String, val peerId: String, val name: String, val lastSeq: Long, val lastReadSeq: Long, val clearedSeq: Long, val pinnedAt: Long?, val archived: Boolean, val mutedUntil: Long?, val lastAt: Long?)
class RemoteReceipt(val id: String, val seq: Long, val delivered: Boolean, val read: Boolean, val deleted: Boolean)

/** Typed client for the MEHAR CHAT server. No Android types, so it runs in plain JVM tests and in other apps. */
class Api(private val http: HttpPort, private val creds: CredentialStore) {
    private val refreshing = Mutex()

    private suspend fun raw(method: String, path: String, bearer: String?, body: JsonObject?): JsonObject {
        val r = http.call(method, path, bearer, body?.toString())
        val o = if (r.body.isBlank()) JsonObject(emptyMap()) else runCatching { Json.parseToJsonElement(r.body).jsonObject }.getOrElse {
            // A captive portal or a broken proxy, not our server. Treat it as no connection so nothing is marked as failed.
            throw IOException("unexpected reply ${r.status}")
        }
        if (r.status in 200..299) return o
        if (r.status >= 500 && r.status != 507) throw IOException("server ${r.status}")
        throw ApiException(r.status, o.str("error") ?: "unknown", o.long("retryAfterMs"))
    }

    private suspend fun call(method: String, path: String, body: JsonObject? = null): JsonObject {
        val c = creds.load() ?: throw SignedOut()
        try { return raw(method, path, c.accessToken, body) } catch (e: ApiException) { if (e.status != 401) throw e }
        return raw(method, path, renew(c.accessToken).accessToken, body)
    }

    /** One refresh at a time. The new pair is saved before use, because the old one stops working. */
    suspend fun renew(stale: String): Credentials = refreshing.withLock {
        val c = creds.load() ?: throw SignedOut()
        if (c.accessToken != stale) return c
        try {
            val o = raw("POST", "/v1/auth/refresh", null, buildJsonObject { put("refreshToken", c.refreshToken) })
            c.with(o.need("accessToken"), o.need("refreshToken")).also { creds.save(it) }
        } catch (e: ApiException) { throw if (e.status == 401) SignedOut() else e }
    }

    suspend fun activate(phone: String, code: String, pin: String, deviceName: String, suite: String, account: NewAccount): Credentials {
        val o = raw("POST", "/v1/auth/activate", null, buildJsonObject {
            put("phone", phone); put("code", code); put("pin", pin)
            putJsonObject("device") { put("name", deviceName); put("suite", suite); put("identity", b64(account.identity)); put("keys", keys(account.keys)) }
        })
        return Credentials(o.need("userId"), o.need("deviceId"), o.need("deviceSecret"), phone, o.need("accessToken"), o.need("refreshToken")).also { creds.save(it) }
    }
    suspend fun login(pin: String): Credentials {
        val c = creds.load() ?: throw SignedOut()
        val o = raw("POST", "/v1/auth/login", null, buildJsonObject { put("phone", c.phone); put("pin", pin); put("deviceId", c.deviceId); put("deviceSecret", c.deviceSecret) })
        return c.with(o.need("accessToken"), o.need("refreshToken")).also { creds.save(it) }
    }
    suspend fun logout() { call("POST", "/v1/auth/logout") }
    suspend fun pushToken(token: String) { call("PUT", "/v1/push-token", buildJsonObject { put("token", token) }) }

    suspend fun lookup(hashes: List<ByteArray>): List<Triple<String, String, String>> =
        call("POST", "/v1/contacts/lookup", buildJsonObject { putJsonArray("hashes") { hashes.forEach { add(b64(it)) } } }).list("users").map { Triple(it.need("hash"), it.need("id"), it.need("displayName")) }

    suspend fun openChat(userId: String) = call("POST", "/v1/conversations", buildJsonObject { put("userId", userId) }).need("id")
    suspend fun chats() = call("GET", "/v1/conversations").list("conversations").map {
        RemoteChat(it.need("id"), it.need("peerId"), it.need("peerName"), it.long("lastSeq") ?: 0, it.long("lastReadSeq") ?: 0, it.long("clearedSeq") ?: 0,
            it.time("pinnedAt"), it.bool("archived"), it.time("mutedUntil"), it.time("lastMessageAt"))
    }
    suspend fun receipts(chatId: String, before: Long, limit: Int = 200) =
        call("GET", "/v1/conversations/$chatId/messages?before=$before&limit=$limit").list("messages").map {
            RemoteReceipt(it.need("id"), it.long("seq") ?: 0, it.time("deliveredAt") != null, it.time("readAt") != null, it.time("deletedAt") != null)
        }
    /** Null values are left unchanged. */
    suspend fun updateChat(chatId: String, pinned: Boolean? = null, archived: Boolean? = null, mutedUntil: Long? = null, unmute: Boolean = false, clear: Boolean = false) {
        call("PATCH", "/v1/conversations/$chatId", buildJsonObject {
            pinned?.let { put("pinned", it) }; archived?.let { put("archived", it) }; if (clear) put("clear", true)
            if (unmute) put("mutedUntil", JsonNull) else mutedUntil?.let { put("mutedUntil", Instant.ofEpochMilli(it).toString()) }
        })
    }

    suspend fun send(id: String, chatId: String, kind: String, targetId: String?, files: List<String>, envelopes: List<Envelope>): SendReply {
        val o = call("POST", "/v1/messages", buildJsonObject {
            put("id", id); put("conversationId", chatId); put("kind", kind); targetId?.let { put("targetId", it) }
            if (files.isNotEmpty()) putJsonArray("attachmentIds") { files.forEach { add(it) } }
            putJsonArray("envelopes") { envelopes.forEach { e -> addJsonObject { put("deviceId", e.deviceId); put("type", e.type); put("ciphertext", b64(e.ciphertext)) } } }
        })
        return SendReply(o.long("seq")!!, o.time("createdAt")!!)
    }
    suspend fun delivered(ids: List<String>) { ids.chunked(200).forEach { part -> call("POST", "/v1/receipts/delivered", buildJsonObject { putJsonArray("messageIds") { part.forEach { add(it) } } }) } }
    suspend fun read(chatId: String, upTo: Long) { call("POST", "/v1/receipts/read", buildJsonObject { put("conversationId", chatId); put("upToSeq", upTo) }) }
    suspend fun deleteForEveryone(id: String) { call("DELETE", "/v1/messages/$id") }
    suspend fun sync(since: Long): SyncReply {
        val o = call("GET", "/v1/sync?since=$since")
        return SyncReply(o.bool("reset"), o.long("cursor") ?: since, o.bool("more"), o.list("events").map { ServerEvent(it.long("seq")!!, it.need("type"), it["payload"]!!.jsonObject) }, o.list("messages").map(::incoming))
    }

    suspend fun devices(userId: String) = call("GET", "/v1/users/$userId/devices").list("devices").map { device(userId, it) }
    suspend fun bundles(userId: String, deviceId: String? = null) = call("GET", "/v1/users/$userId/keys" + (deviceId?.let { "?deviceId=$it" } ?: "")).list("devices").map {
        fun part(k: String) = it.list(k).map { x -> PublicKeyData(x.need("slot"), x.need("keyId"), unb64(x.need("data"))) }
        RemoteBundle(device(userId, it), PublicKeys(part("reusable"), part("oneTime")))
    }
    suspend fun oneTimeKeysLeft(): Int = (call("GET", "/v1/keys")["oneTime"] as? JsonObject).orEmpty().values.minOfOrNull { it.jsonPrimitive.int } ?: 0
    suspend fun uploadKeys(k: PublicKeys) { call("PUT", "/v1/keys", keys(k)) }

    companion object {
        fun incoming(o: JsonObject) = IncomingMessage(o.need("id"), o.need("conversationId"), o.need("senderId"), o.need("senderDeviceId"), o.long("seq")!!, o.need("kind"), o.str("targetId"), o.time("createdAt")!!, o.long("type")!!.toInt(), unb64(o.need("ciphertext")))
        private fun device(userId: String, o: JsonObject) = RemoteDevice(o.need("deviceId"), userId, o.need("suite"), unb64(o.need("identity")))
        private fun keys(k: PublicKeys) = buildJsonObject {
            fun part(name: String, l: List<PublicKeyData>) = putJsonArray(name) { l.forEach { x -> addJsonObject { put("slot", x.slot); put("keyId", x.keyId); put("data", b64(x.data)) } } }
            part("reusable", k.reusable); part("oneTime", k.oneTime)
        }
        internal fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
        internal fun unb64(s: String): ByteArray = Base64.getDecoder().decode(s)
        private fun JsonObject.list(k: String) = (this[k] as? JsonArray).orEmpty().map { it.jsonObject }
        internal fun JsonObject.time(k: String) = str(k)?.let { Instant.parse(it).toEpochMilli() }
    }
}
