package com.mehar.chat.core

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.io.IOException
import java.util.UUID
import kotlin.random.Random

class PeerKey(val deviceId: String, val fingerprint: String, val verified: Boolean)
class Fingerprints(val mine: String, val theirs: List<PeerKey>)
private class OnHold : Exception()

sealed interface FlushResult {
    data object Done : FlushResult
    data class RetryIn(val ms: Long) : FlushResult
    data object NeedsLogin : FlushResult
}

/** 2 s, 4 s, 8 s ... up to 5 minutes, spread out so that phones do not all return at the same moment. */
fun backoff(attempt: Int, random: Random = Random): Long {
    val top = minOf(300_000L, 2_000L shl attempt.coerceIn(0, 8))
    return top / 2 + random.nextLong(top / 2 + 1)
}

/** Puts an encrypted local file on the server and returns the ID it got there. Continues where it stopped. */
fun interface Uploader { suspend fun upload(f: FileRef): String }

/**
 * Sending, receiving and synchronizing. Holds no Android types.
 * The database is the single source of truth: screens observe it and never wait for the network.
 */
class ChatEngine(
    private val me: String,
    private val api: Api,
    private val store: Store,
    private val crypto: E2ee,
    private val now: () -> Long = System::currentTimeMillis,
    private val uploader: Uploader = Uploader { throw IOException("no uploader") },
    /** Somebody asked for a code (only people who may invite get this). */
    private val onNotice: suspend () -> Unit = {},
    /** Called after commit for a new message from the other person. */
    private val onIncoming: suspend (Chat, Message) -> Unit = { _, _ -> },
) {
    private val state = Mutex()   // key material and message rows
    private val sending = Mutex() // one sender, so order is kept
    private val uploading = Mutex() // apart from sending, so that a long video does not hold up text
    private val keys = Mutex()    // one key upload at a time
    private var lastPending = 0L
    private var failures = 0

    // ---------- writing ----------

    /** Saves the message and returns at once. Works without internet. */
    suspend fun compose(chatId: String, text: String, replyTo: String? = null, files: List<FileRef> = emptyList(), forwarded: Boolean = false, place: Place? = null): String = state.withLock {
        require(text.isNotBlank() || files.isNotEmpty() || place != null)
        val id = UUID.randomUUID().toString(); val t = now()
        lastPending = maxOf(lastPending + 1, t)
        val m = Message(id, chatId, me, true, null, PENDING_SORT_BASE + lastPending, t, MessageState.PENDING, text, replyTo, files, forwarded = forwarded, place = place)
        store.atomically {
            store.saveMessage(m)
            store.saveOutbox(OutboxItem(id, chatId, "message", null, Content(text, replyTo, files, forwarded, place), lastPending))
            store.chat(chatId)?.let { store.saveChat(it.showing(m).copy(draft = "", archived = false, hidden = false)) }
        }
        id
    }

    suspend fun edit(messageId: String, text: String) = follow(messageId, "edit", text) { m ->
        require(m.mine && !m.deleted && text.isNotBlank()); m.copy(text = text, edited = true)
    }
    /** An empty emoji removes the reaction. */
    suspend fun react(messageId: String, emoji: String) = follow(messageId, "reaction", emoji) { m -> require(!m.deleted); m.reacted(me, emoji) }

    private suspend fun follow(targetId: String, kind: String, text: String, change: (Message) -> Message) = state.withLock {
        val m = requireNotNull(store.message(targetId)) { "unknown message" }
        check(m.seq != null) { "not sent yet" }
        val changed = change(m); lastPending = maxOf(lastPending + 1, now())
        store.atomically {
            store.saveMessage(changed); if (kind == "reaction" && text.isNotEmpty()) showReaction(changed, me, now()) else refreshPreview(changed)
            store.saveOutbox(OutboxItem(UUID.randomUUID().toString(), m.chatId, kind, targetId, Content(text), lastPending, undo = if (kind == "edit") m.text else m.reactions[me].orEmpty()))
        }
    }

    /** Files are not uploaded again: the other chat gets the same encrypted file and its key. */
    suspend fun forward(messageId: String, chatId: String): String {
        val m = requireNotNull(store.message(messageId)) { "unknown message" }
        require(!m.deleted && !m.unreadable && m.files.none { it.local }) { "cannot be forwarded" }
        return compose(chatId, m.text, null, m.files, forwarded = true, place = m.place)
    }

    suspend fun retry(messageId: String) = state.withLock {
        val m = store.message(messageId) ?: return@withLock
        if (m.state != MessageState.FAILED) return@withLock
        lastPending = maxOf(lastPending + 1, now())
        val again = m.copy(state = MessageState.PENDING, sortKey = PENDING_SORT_BASE + lastPending)
        store.atomically {
            store.saveMessage(again); refreshPreview(again)
            store.saveOutbox(OutboxItem(m.id, m.chatId, "message", null, Content(m.text, m.replyTo, m.files, m.forwarded, m.place), lastPending))
        }
    }

    suspend fun deleteForEveryone(messageId: String) {
        val m = store.message(messageId) ?: return
        if (m.seq == null) return state.withLock { store.atomically { store.removeOutbox(messageId); wipe(messageId) } }
        api.deleteForEveryone(messageId)
        state.withLock { store.atomically { wipe(messageId) } }
    }

    // ---------- sending ----------

    /** Sends everything waiting, oldest first. Safe to call from anywhere, any number of times. */
    suspend fun flush(): FlushResult = sending.withLock {
        val blockedChats = HashSet<String>()
        for (item in store.outbox()) {
            if (item.content.files.any { it.local }) continue // see uploadPending
            if (item.chatId in blockedChats || store.chat(item.chatId)?.hold == true) continue
            try { sendOne(item) }
            catch (e: OnHold) { continue }
            catch (e: SignedOut) { return FlushResult.NeedsLogin }
            catch (e: IOException) { return FlushResult.RetryIn(backoff(failures++)) }
            catch (e: ApiException) {
                if (e.status == 429) return FlushResult.RetryIn(e.retryAfterMs ?: backoff(failures++))
                fail(item)
            }
            // A key that does not check out must never be used. Later messages to that person wait for the user too.
            catch (e: UntrustedKey) { fail(item); state.withLock { store.chat(item.chatId)?.let { store.saveChat(it.copy(securityNotice = true)) } }; blockedChats += item.chatId }
        }
        failures = 0
        FlushResult.Done
    }

    /** Uploads waiting files one by one, then lets [flush] send their messages. */
    suspend fun uploadPending(): FlushResult = uploading.withLock {
        for (item in store.outbox()) for (f in item.content.files.filter { it.local }) {
            if (store.outbox().none { it.id == item.id }) break // deleted while waiting
            val id = try { uploader.upload(f) }
                catch (e: SignedOut) { return FlushResult.NeedsLogin }
                catch (e: IOException) { return FlushResult.RetryIn(backoff(failures++)) }
                catch (e: ApiException) { if (e.status == 429) return FlushResult.RetryIn(e.retryAfterMs ?: backoff(failures++)); fail(item); break }
            fun List<FileRef>.uploaded() = map { if (it.id == f.id) it.copy(id = id) else it }
            state.withLock {
                val o = store.outbox().firstOrNull { it.id == item.id }
                if (o != null) store.atomically {
                    store.message(item.id)?.let { store.saveMessage(it.copy(files = it.files.uploaded())) }
                    store.saveOutbox(OutboxItem(o.id, o.chatId, o.kind, o.targetId, o.content.copy(files = o.content.files.uploaded()), o.createdAt, null, o.undo))
                }
            }
        }
        FlushResult.Done
    }

    private suspend fun sendOne(first: OutboxItem) {
        var item = first
        repeat(4) {
            if (item.envelopes == null) item = seal(item)
            if (store.chat(item.chatId)?.hold == true) throw OnHold()
            try {
                val r = api.send(item.id, item.chatId, item.kind, item.targetId, item.content.files.map { it.id }, item.envelopes!!)
                state.withLock {
                    store.atomically {
                        store.removeOutbox(item.id)
                        if (item.kind == "message") store.message(item.id)?.let { m ->
                            val sent = m.copy(seq = r.seq, sortKey = r.seq, at = r.at, state = m.state.advance(MessageState.SENT))
                            store.saveMessage(sent); refreshPreview(sent)
                        }
                        store.chat(item.chatId)?.let { store.saveChat(it.copy(lastSeq = maxOf(it.lastSeq, r.seq))) }
                    }
                }
                return
            } catch (e: ApiException) {
                if (e.code != "device_mismatch") throw e
                // The other person changed phone. Encrypt again for the phones that exist now; the message ID stays the same.
                val peer = store.chat(item.chatId)!!.peerId
                state.withLock { store.atomically { store.markDevicesStale(peer); store.markDevicesStale(me); item = item.sealed(null); store.saveOutbox(item) } }
            }
        }
        throw IOException("device list keeps changing")
    }

    private suspend fun seal(item: OutboxItem): OutboxItem {
        val peer = requireNotNull(store.chat(item.chatId)) { "unknown chat" }.peerId
        val targets = ready(peer) + ready(me)
        return state.withLock {
            if (store.chat(item.chatId)?.hold == true) throw OnHold()
            val plain = ContentCodec.encode(item.content, Binding(item.id, item.chatId, item.kind, item.targetId, me, listOf(peer, me)))
            store.atomically {
                val out = targets.map { d ->
                    val list = store.sessions(d.deviceId)
                    val s = crypto.encrypt(list.first(), plain)
                    store.saveSessions(d.deviceId, listOf(s.session) + list.drop(1))
                    Envelope(d.deviceId, s.type, s.ciphertext)
                }
                item.sealed(out).also { store.saveOutbox(it) }
            }
        }
    }

    /** Devices of a user, each with a working session. */
    private suspend fun ready(userId: String): List<RemoteDevice> {
        val list = deviceList(userId)
        if (store.chats().any { it.peerId == userId && it.hold }) throw OnHold() // do not even start a session with an unaccepted key
        for (d in list) {
            if (store.sessions(d.deviceId).isNotEmpty()) continue
            val b = api.bundles(userId, d.deviceId).singleOrNull() ?: throw IOException("device list changed")
            if (!b.device.identity.contentEquals(d.identity)) throw UntrustedKey("identity changed for the same device")
            state.withLock {
                if (store.sessions(d.deviceId).isEmpty()) store.saveSessions(d.deviceId, listOf(crypto.startSession(account(), b)))
            }
        }
        return list
    }

    private suspend fun deviceList(userId: String): List<RemoteDevice> {
        store.devices(userId)?.let { return it }
        val fresh = api.devices(userId)
        return state.withLock {
            val old = store.knownDevices(userId).associateBy { it.deviceId }
            for (d in fresh) {
                if (d.suite != crypto.suite) throw UntrustedKey("device uses another encryption protocol")
                old[d.deviceId]?.let { if (!it.identity.contentEquals(d.identity)) throw UntrustedKey("identity changed for the same device") }
            }
            store.atomically {
                store.saveDevices(userId, fresh)
                if (userId != me && old.isNotEmpty() && fresh.any { it.deviceId !in old })
                    {
                    // Someone you had verified now has a key you have not: stop until you say it is fine.
                    val stop = old.values.any { it.verified }
                    store.chats().filter { it.peerId == userId }.forEach { store.saveChat(it.copy(securityNotice = true, hold = it.hold || stop)) }
                }
            }
            fresh
        }
    }

    private suspend fun account() = checkNotNull(store.account()) { "no local identity" }

    private suspend fun fail(item: OutboxItem) = state.withLock {
        store.atomically {
            store.removeOutbox(item.id)
            if (item.kind != "message") store.message(item.targetId!!)?.takeIf { !it.deleted }?.let { t ->
                val back = if (item.kind == "edit") t.copy(text = item.undo.orEmpty()) else t.reacted(me, item.undo.orEmpty())
                store.saveMessage(back); refreshPreview(back)
            }
            store.message(item.id)?.let { m -> val f = m.copy(state = MessageState.FAILED); store.saveMessage(f); refreshPreview(f) }
        }
    }

    // ---------- receiving ----------

    /** Catches up after being offline, after a push, or when a live event was missed. */
    suspend fun sync() {
        while (true) {
            val r = api.sync(store.cursor())
            if (r.reset) { refreshChats(); refreshReceipts() }
            r.events.forEach { apply(it, live = false) }
            receive(r.messages)
            state.withLock { if (r.reset) store.saveCursor(r.cursor) }
            if (!r.more) return
        }
    }

    /** A live socket event. Returns false when something was missed and [sync] must run. */
    suspend fun onEvent(type: String, data: JsonObject): Boolean {
        if (type == "receive_message") { receive(listOf(Api.incoming(data))); return true }
        val seq = data.long("seq") ?: return true
        val cursor = store.cursor()
        if (seq <= cursor) return true
        if (seq != cursor + 1) return false
        apply(ServerEvent(seq, type, data), live = true)
        return true
    }

    private suspend fun apply(e: ServerEvent, live: Boolean) {
        val p = e.payload
        val chatId = p.str("conversationId")
        if (chatId != null && store.chat(chatId) == null) refreshChats()
        state.withLock {
            store.atomically {
                if (e.seq <= store.cursor()) return@atomically
                when (e.type) {
                    "message_delivered", "message_read" -> {
                        val to = if (e.type == "message_read") MessageState.READ else MessageState.DELIVERED
                        (p["messageIds"] as? JsonArray).orEmpty().forEach { x -> store.message(x.jsonPrimitive.content)?.let { m -> advance(m, to) } }
                    }
                    "message_played" -> (p["messageIds"] as? JsonArray).orEmpty().forEach { x -> store.message(x.jsonPrimitive.content)?.let { m -> if (m.mine) heard(m) } }
                    "message_deleted" -> p.str("messageId")?.let { wipe(it) }
                    "devices_changed" -> p.str("userId")?.let { store.markDevicesStale(it) }
                    "conversation_update" -> store.chat(chatId!!)?.let { c ->
                        when (p.str("change")) {
                            "read" -> (p.long("lastReadSeq") ?: 0).let { seq -> store.saveChat(c.readUpTo(seq).copy(readSent = maxOf(c.readSent, seq), markedUnread = false)) }
                            "settings" -> with(Api.Companion) {
                                val cleared = p.long("clearedSeq") ?: 0
                                var n = c.copy(pinnedAt = p.time("pinnedAt"), archived = p.bool("archived"), mutedUntil = p.time("mutedUntil"), markedUnread = p.bool("markedUnread"), hidden = p.bool("hidden"))
                                if (cleared > c.clearedSeq) n = n.copy(clearedSeq = cleared).readUpTo(cleared).showing(store.clearMessages(c.id, cleared))
                                store.saveChat(n)
                            }
                        }
                    }
                }
                store.saveCursor(e.seq)
            }
        }
        if (e.type == "code_requested") onNotice()
    }

    private suspend fun receive(list: List<IncomingMessage>) {
        val done = ArrayList<String>()
        try { for (m in list) { receiveOne(m); done += m.id } }
        finally { if (done.isNotEmpty()) runCatching { api.delivered(done) }.onFailure { if (it !is IOException && it !is ApiException && it !is SignedOut) throw it } }
    }

    private suspend fun receiveOne(m: IncomingMessage) {
        if (store.wasSeen(m.id)) return // the confirmation was lost, not the message
        if (store.chat(m.chatId) == null) refreshChats()
        val device = findDevice(m.senderId, m.senderDeviceId) // may need the network, so outside the lock
        var fresh: Message? = null
        state.withLock {
            if (store.wasSeen(m.id)) return
            val chat = store.chat(m.chatId) ?: throw IOException("chat not known yet")
            var opened: Opened? = null; var content: Content? = null
            try {
                if (device == null || (m.senderId != chat.peerId && m.senderId != me)) throw CannotDecrypt("unknown sender")
                opened = crypto.decrypt(account(), store.sessions(m.senderDeviceId), device, m.type, m.ciphertext)
                content = ContentCodec.decode(opened.plaintext, Binding(m.id, m.chatId, m.kind, m.targetId, m.senderId, emptyList()), me)
            } catch (_: CannotDecrypt) {} catch (_: UntrustedKey) {} catch (_: BadContent) {}

            store.atomically {
                opened?.let { o -> o.account?.let { store.saveAccount(it) }; store.saveSessions(m.senderDeviceId, o.sessions) }
                store.markSeen(m.id)
                val mine = m.senderId == me
                when (m.kind) {
                    "message" -> if (m.seq > chat.clearedSeq) {
                        val row = Message(m.id, m.chatId, m.senderId, mine, m.seq, m.seq, m.at, if (mine) MessageState.SENT else MessageState.DELIVERED,
                            content?.text.orEmpty(), content?.replyTo, content?.files.orEmpty(), forwarded = content?.forwarded ?: false, unreadable = content == null, place = content?.place)
                        store.saveMessage(row)
                        var c = chat.copy(lastSeq = maxOf(chat.lastSeq, m.seq), archived = false, hidden = false)
                        if (!mine && m.seq > c.lastReadSeq) { c = c.copy(unread = c.unread + 1); fresh = row }
                        store.saveChat(if (row.at >= c.lastAt || c.lastMessageId?.startsWith("r:") == true) c.showing(row) else c)
                    }
                    // Checked here as well: the phone does not rely on the server for who may change a message.
                    "edit" -> if (content != null) store.message(m.targetId!!)?.let { t ->
                        if (t.senderId == m.senderId && !t.deleted) { val n = t.copy(text = content.text, edited = true); store.saveMessage(n); refreshPreview(n) }
                    }
                    "reaction" -> if (content != null) store.message(m.targetId!!)?.let { t -> if (!t.deleted) { val n = t.reacted(m.senderId, content.text); store.saveMessage(n); if (content.text.isNotEmpty()) showReaction(n, m.senderId, m.at) else refreshPreview(n) } }
                }
            }
        }
        fresh?.let { onIncoming(store.chat(m.chatId)!!, it) }
    }

    private suspend fun findDevice(userId: String, deviceId: String): RemoteDevice? {
        store.knownDevices(userId).firstOrNull { it.deviceId == deviceId }?.let { return it }
        state.withLock { store.markDevicesStale(userId) }
        return try { deviceList(userId).firstOrNull { it.deviceId == deviceId } } catch (e: ApiException) { null } catch (e: UntrustedKey) { null }
    }

    /**
     * The person is looking at this chat. Only messages that are really on this phone count, never "everything the server has".
     * What was read is saved first, so it is still sent later when there is no internet now.
     */
    suspend fun markRead(chatId: String) {
        val changed = state.withLock {
            val c = store.chat(chatId) ?: return
            val n = c.readUpTo(maxOf(store.newestSeq(chatId), c.lastReadSeq))
            if (n != c) store.saveChat(n)
            n.lastReadSeq > n.readSent || n.markedUnread
        }
        if (changed) sendReads()
    }

    /** Reports what was read and not yet reported. Part of every round, so a lost request is repeated. */
    suspend fun sendReads() {
        for (c in store.chats()) {
            if (c.lastReadSeq <= c.readSent && !(c.markedUnread && c.unread == 0 && c.id == reading)) continue
            api.read(c.id, maxOf(1, c.lastReadSeq))
            state.withLock { store.chat(c.id)?.let { store.saveChat(it.copy(readSent = maxOf(it.readSent, c.lastReadSeq), markedUnread = false)) } }
        }
    }
    /** I started to listen to a voice message. Saved first, reported now or when there is internet again. */
    suspend fun markPlayed(messageId: String) {
        val new = state.withLock {
            val m = store.message(messageId) ?: return
            if (m.mine || m.played || m.deleted) return@withLock false
            store.atomically { store.saveMessage(m.copy(played = true)); store.addPlayed(m.id) }; true
        }
        if (new) sendPlayed()
    }
    suspend fun sendPlayed() {
        val ids = store.playedWaiting(); if (ids.isEmpty()) return
        api.played(ids); store.removePlayed(ids)
    }
    /** The chat on the screen; opening it removes the "unread" mark. */
    @Volatile var reading: String? = null

    // ---------- verification ----------

    /** This phone's own key and the person's keys, as text to compare face to face or on a call. */
    suspend fun fingerprints(chatId: String): Fingerprints {
        val peer = requireNotNull(store.chat(chatId)).peerId
        val list = deviceList(peer)
        return Fingerprints(crypto.fingerprint(identity()), list.map { PeerKey(it.deviceId, crypto.fingerprint(it.identity), it.verified) })
    }
    /** The person confirmed that [fingerprint] is what the other phone shows. Fails if the key changed while comparing. */
    suspend fun setVerified(chatId: String, deviceId: String, fingerprint: String, verified: Boolean) = state.withLock {
        val d = store.knownDevices(requireNotNull(store.chat(chatId)).peerId).first { it.deviceId == deviceId }
        check(crypto.fingerprint(d.identity) == fingerprint) { "key changed" }
        store.setVerified(deviceId, verified)
    }
    /** The person has seen the warning and wants to go on. New keys stay unverified. */
    suspend fun acceptNewKeys(chatId: String) = state.withLock {
        store.atomically {
            val peer = requireNotNull(store.chat(chatId)).peerId
            val now = store.devices(peer).orEmpty().map { it.deviceId }.toSet()
            // Forget marks on phones that are gone, so accepting once is enough.
            store.knownDevices(peer).filter { it.verified && it.deviceId !in now }.forEach { store.setVerified(it.deviceId, false) }
            store.chat(chatId)?.let { store.saveChat(it.copy(securityNotice = false, hold = false)) }
        }
    }
    private suspend fun identity() = checkNotNull(store.identity()) { "no local identity" }

    // ---------- lists and keys ----------

    suspend fun refreshChats() {
        val remote = api.chats()
        state.withLock {
            store.atomically {
                for (r in remote) {
                    val c = store.chat(r.id) ?: Chat(r.id, r.peerId, r.name, lastAt = r.lastAt ?: 0)
                    store.saveChat(c.copy(name = r.name, lastSeq = maxOf(c.lastSeq, r.lastSeq), clearedSeq = r.clearedSeq, pinnedAt = r.pinnedAt, archived = r.archived, mutedUntil = r.mutedUntil, avatar = r.avatar, blocked = r.blocked, readSent = maxOf(c.readSent, r.lastReadSeq), markedUnread = r.markedUnread, hidden = r.hidden).readUpTo(r.lastReadSeq))
                }
            }
        }
    }

    /** After a very long absence the event feed is gone, so ticks are rebuilt from the server's receipts. */
    private suspend fun refreshReceipts() {
        for (c in store.chats()) for (r in api.receipts(c.id, Long.MAX_VALUE shr 11)) state.withLock {
            store.atomically {
                if (r.deleted) wipe(r.id)
                else store.message(r.id)?.let { m -> if (m.mine) if (r.played) heard(m) else advance(m, if (r.read) MessageState.READ else if (r.delivered) MessageState.DELIVERED else MessageState.SENT) }
            }
        }
        for (u in store.chats().map { it.peerId } + me) state.withLock { store.markDevicesStale(u) }
    }

    /** Keeps enough one-time keys on the server. The new private halves are saved before the public halves are uploaded. */
    suspend fun topUpKeys(target: Int = 50, rotateReusable: Boolean = false) {
        keys.withLock {
            val left = api.oneTimeKeysLeft()
            if (left >= target / 2 && !rotateReusable) return
            val u = state.withLock { crypto.moreKeys(account(), (target - left).coerceAtLeast(0), rotateReusable).also { store.saveAccount(it.state) } }
            api.uploadKeys(u.keys)
            // Only now: if the reply was lost, the same keys are offered again next time instead of new ones.
            state.withLock { store.saveAccount(crypto.markPublished(account())) }
        }
    }

    // ---------- helpers, always called inside the lock ----------

    private suspend fun heard(m: Message) {
        val n = m.copy(played = true, state = m.state.advance(MessageState.READ))
        if (n != m) { store.saveMessage(n); refreshPreview(n) }
    }
    private suspend fun advance(m: Message, to: MessageState) {
        val n = m.copy(state = m.state.advance(to))
        if (n.state != m.state) { store.saveMessage(n); refreshPreview(n) }
    }
    private suspend fun wipe(id: String) {
        val m = store.message(id) ?: return
        val n = m.copy(text = "", files = emptyList(), place = null, reactions = emptyMap(), replyTo = null, deleted = true, unreadable = false)
        store.saveMessage(n); refreshPreview(n)
    }
    private suspend fun Chat.readUpTo(seq: Long) = if (seq < lastReadSeq) this else copy(lastReadSeq = seq, unread = store.countAfter(id, seq))
    private suspend fun refreshPreview(m: Message) {
        val c = store.chat(m.chatId) ?: return; val shown = c.lastMessageId ?: return
        if (shown == m.id) store.saveChat(c.showing(m))
        else if (shown.startsWith("r:") && shown.endsWith(":${m.id}")) {
            // The reaction was changed, taken back or refused, or its message was changed or deleted.
            val who = shown.removePrefix("r:").removeSuffix(":${m.id}")
            store.saveChat(if (who in m.reactions) c.showingReaction(m, who, c.lastAt) else c.showing(store.newest(m.chatId)))
        }
    }
    /** A reaction is the last line of the chat until the next message. It is not an unread message. */
    private suspend fun showReaction(m: Message, who: String, at: Long) { store.chat(m.chatId)?.let { if (at >= it.lastAt || who == me) store.saveChat(it.showingReaction(m, who, maxOf(at, it.lastAt))) } }
    private fun Chat.showingReaction(m: Message, who: String, at: Long) =
        copy(lastText = (if (who == me) "You reacted " else "Reacted ") + m.reactions[who] + " to \"" + preview(m) + "\"", lastAt = at, lastMine = who == me, lastState = null, lastMessageId = "r:$who:${m.id}")
}

private fun Chat.showing(m: Message?) = if (m == null) copy(lastText = "", lastMine = false, lastState = null, lastMessageId = null)
    else copy(lastText = preview(m), lastAt = m.at, lastMine = m.mine, lastState = if (m.mine && !m.deleted) m.state else null, lastMessageId = m.id)
private fun Message.reacted(who: String, emoji: String) = copy(reactions = if (emoji.isEmpty()) reactions - who else reactions + (who to emoji))
