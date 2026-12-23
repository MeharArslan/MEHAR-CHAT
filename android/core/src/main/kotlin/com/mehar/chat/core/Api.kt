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
class RemoteChat(val id: String, val peerId: String, val name: String, val lastSeq: Long, val lastReadSeq: Long, val clearedSeq: Long, val pinnedAt: Long?, val archived: Boolean, val mutedUntil: Long?, val lastAt: Long?, val avatar: String? = null, val blocked: Boolean = false, val markedUnread: Boolean = false, val hidden: Boolean = false)
class FoundUser(val hash: String, val id: String, val name: String, val avatar: String?)
data class Me(val id: String, val phone: String, val name: String, val about: String, val avatar: String?, val canInvite: Boolean, val lastSeen: Audience, val online: Audience, val photo: Audience, val aboutVisible: Audience, val readReceipts: Boolean,
    /** Extra switches, given on the server to chosen people only. */
    val special: Boolean = false, val typing: Boolean = true)
/** Who may see something. CHATS = people I have a chat with; the server does not know my phone contacts. */
enum class Audience { EVERYONE, CHATS, NOBODY; val wire get() = name.lowercase() }
/** [online] and [lastSeen] are null when the person hides them. */
data class Profile(val id: String, val name: String, val about: String, val avatar: String?, val online: Boolean?, val lastSeen: Long?)
/** [status]: pending = invited but never joined, active, disabled. */
data class Person(val phone: String, val name: String, val status: String)
/** Someone pressed "Get code". [member] = has an account (forgotten password or new phone). */
data class CodeRequest(val phone: String, val name: String, val member: Boolean)
enum class CodeStatus { VALID, EXPIRED, INVALID }
data class SignedInPhone(val id: String, val name: String, val lastActive: Long, val current: Boolean)
class MessageInfo(val sentAt: Long, val deliveredAt: Long?, val readAt: Long?, val playedAt: Long?)
class Invite(val phone: String, val code: String)
class RemoteReceipt(val id: String, val seq: Long, val delivered: Boolean, val read: Boolean, val deleted: Boolean, val played: Boolean)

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
            put("device", device(deviceName, suite, account))
        })
        return Credentials(o.need("userId"), o.need("deviceId"), o.need("deviceSecret"), phone, o.need("accessToken"), o.need("refreshToken")).also { creds.save(it) }
    }
    /** Existing account on this new phone. */
    suspend fun loginNewPhone(phone: String, password: String, deviceName: String, suite: String, account: NewAccount): Credentials {
        val o = raw("POST", "/v1/auth/login/new-phone", null, buildJsonObject { put("phone", phone); put("password", password); put("device", device(deviceName, suite, account)) })
        return Credentials(o.need("userId"), o.need("deviceId"), o.need("deviceSecret"), phone, o.need("accessToken"), o.need("refreshToken")).also { creds.save(it) }
    }
    suspend fun requestCode(phone: String, name: String) { raw("POST", "/v1/auth/code/request", null, buildJsonObject { put("phone", phone); put("name", name) }) }
    suspend fun checkCode(phone: String, code: String) = raw("POST", "/v1/auth/code/check", null, buildJsonObject { put("phone", phone); put("code", code) }).let { o -> CodeStatus.entries.firstOrNull { it.name.lowercase() == o.str("status") } ?: CodeStatus.INVALID }
    suspend fun changePassword(old: String, new: String) { call("POST", "/v1/auth/pin", buildJsonObject { put("currentPin", old); put("newPin", new) }) }
    suspend fun phones() = call("GET", "/v1/devices").list("devices").map { SignedInPhone(it.need("id"), it.need("name"), it.time("lastActiveAt") ?: 0, it.bool("current")) }
    suspend fun signOutPhone(id: String) { call("DELETE", "/v1/devices/$id") }
    suspend fun crash(app: String, model: String, android: String, trace: String) { raw("POST", "/v1/crash", null, buildJsonObject { put("app", app); put("model", model); put("android", android); put("trace", trace) }) }
    suspend fun login(pin: String): Credentials {
        val c = creds.load() ?: throw SignedOut()
        val o = raw("POST", "/v1/auth/login", null, buildJsonObject { put("phone", c.phone); put("pin", pin); put("deviceId", c.deviceId); put("deviceSecret", c.deviceSecret) })
        return c.with(o.need("accessToken"), o.need("refreshToken")).also { creds.save(it) }
    }
    suspend fun logout() { call("POST", "/v1/auth/logout") }
    suspend fun pushToken(token: String) { call("PUT", "/v1/push-token", buildJsonObject { put("token", token) }) }

    suspend fun me() = call("GET", "/v1/me").let { o ->
        fun who(k: String) = Audience.entries.firstOrNull { it.wire == o.str(k) } ?: Audience.EVERYONE
        Me(o.need("id"), o.need("phone"), o.need("displayName"), o.str("about").orEmpty(), o.str("avatar"), o.bool("canInvite"), who("lastSeenVisible"), who("onlineVisible"), who("profileVisible"), who("aboutVisible"), o.bool("readReceipts"), o.bool("special"), (o["typingVisible"] as? JsonPrimitive)?.booleanOrNull ?: true)
    }
    /** Null values are left unchanged. */
    suspend fun updateMe(name: String? = null, about: String? = null, lastSeen: Audience? = null, online: Audience? = null, photo: Audience? = null, aboutVisible: Audience? = null, readReceipts: Boolean? = null, typing: Boolean? = null) {
        call("PATCH", "/v1/me", buildJsonObject {
            name?.let { put("displayName", it) }; about?.let { put("about", it) }; lastSeen?.let { put("lastSeenVisible", it.wire) }; online?.let { put("onlineVisible", it.wire) }
            photo?.let { put("profileVisible", it.wire) }; aboutVisible?.let { put("aboutVisible", it.wire) }; readReceipts?.let { put("readReceipts", it) }; typing?.let { put("typingVisible", it) }
        })
    }
    suspend fun profile(userId: String) = call("GET", "/v1/users/$userId").let { o ->
        val p = o["presence"] as? JsonObject
        Profile(userId, o.need("displayName"), o.str("about").orEmpty(), o.str("avatar"), (p?.get("online") as? JsonPrimitive)?.booleanOrNull, p?.time("lastSeenAt"))
    }
    suspend fun blocked() = call("GET", "/v1/blocks").list("users").map { it.need("id") to it.need("displayName") }
    suspend fun block(userId: String, on: Boolean) { call(if (on) "PUT" else "DELETE", "/v1/blocks/$userId") }

    /** Only for people the admin allowed to invite. */
    suspend fun people() = call("GET", "/v1/invites").let { o -> o.list("requests").map { CodeRequest(it.need("phone"), it.str("name").orEmpty(), it.bool("member")) } to o.list("people").map { Person(it.need("phone"), it.need("name"), it.need("status")) } }
    suspend fun dismissRequest(phone: String) { call("DELETE", "/v1/invites/requests/" + phone.replace("+", "%2B")) }
    suspend fun invite(phone: String, name: String) = call("POST", "/v1/invites", buildJsonObject { put("phone", phone); put("name", name) }).let { Invite(phone, it.need("code")) }
    suspend fun recoveryInvite(phone: String, myPin: String) = call("POST", "/v1/invites/recovery", buildJsonObject { put("phone", phone); put("pin", myPin) }).let { Invite(phone, it.need("code")) }

    /** For requests that are not JSON (photos). [block] gets the token and returns the status with its result. */
    suspend fun <T> withToken(block: suspend (String) -> Pair<Int, T>): T {
        val c = creds.load() ?: throw SignedOut()
        var r = block(c.accessToken)
        if (r.first == 401) r = block(renew(c.accessToken).accessToken)
        if (r.first >= 500) throw IOException("server ${r.first}")
        if (r.first !in 200..299) throw ApiException(r.first, "refused")
        return r.second
    }

    suspend fun lookup(hashes: List<ByteArray>): List<FoundUser> =
        call("POST", "/v1/contacts/lookup", buildJsonObject { putJsonArray("hashes") { hashes.forEach { add(b64(it)) } } }).list("users").map { FoundUser(it.need("hash"), it.need("id"), it.need("displayName"), it.str("avatar")) }

    suspend fun openChat(userId: String) = call("POST", "/v1/conversations", buildJsonObject { put("userId", userId) }).need("id")
    suspend fun chats() = call("GET", "/v1/conversations").list("conversations").map {
        RemoteChat(it.need("id"), it.need("peerId"), it.need("peerName"), it.long("lastSeq") ?: 0, it.long("lastReadSeq") ?: 0, it.long("clearedSeq") ?: 0,
            it.time("pinnedAt"), it.bool("archived"), it.time("mutedUntil"), it.time("lastMessageAt"), it.str("avatar"), it.bool("blocked"), it.bool("markedUnread"), it.bool("hidden"))
    }
    suspend fun receipts(chatId: String, before: Long, limit: Int = 200) =
        call("GET", "/v1/conversations/$chatId/messages?before=$before&limit=$limit").list("messages").map {
            RemoteReceipt(it.need("id"), it.long("seq") ?: 0, it.time("deliveredAt") != null, it.time("readAt") != null, it.time("deletedAt") != null, it.time("playedAt") != null)
        }
    suspend fun messageInfo(id: String) = call("GET", "/v1/messages/$id/info").let { MessageInfo(it.time("sentAt")!!, it.time("deliveredAt"), it.time("readAt"), it.time("playedAt")) }

    // Files are already encrypted when they get here.
    suspend fun createFile(size: Long, sha256: String) = call("POST", "/v1/attachments", buildJsonObject { put("size", size); put("sha256", sha256) }).need("id")
    /** How much the server already has, and whether the file is finished. */
    suspend fun fileStatus(id: String) = call("GET", "/v1/attachments/$id/status").let { (it.long("offset") ?: 0) to it.bool("complete") }

    /** Null values are left unchanged. */
    suspend fun updateChat(chatId: String, pinned: Boolean? = null, archived: Boolean? = null, mutedUntil: Long? = null, unmute: Boolean = false, clear: Boolean = false, unread: Boolean? = null, remove: Boolean = false) {
        call("PATCH", "/v1/conversations/$chatId", buildJsonObject {
            pinned?.let { put("pinned", it) }; archived?.let { put("archived", it) }; if (clear) put("clear", true); unread?.let { put("unread", it) }; if (remove) put("remove", true)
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
    suspend fun played(ids: List<String>) { ids.chunked(200).forEach { part -> call("POST", "/v1/receipts/played", buildJsonObject { putJsonArray("messageIds") { part.forEach { add(it) } } }) } }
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
        private fun device(name: String, suite: String, a: NewAccount) = buildJsonObject { put("name", name); put("suite", suite); put("identity", b64(a.identity)); put("keys", keys(a.keys)) }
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
