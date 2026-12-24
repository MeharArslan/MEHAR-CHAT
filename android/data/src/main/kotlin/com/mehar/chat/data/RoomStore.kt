package com.mehar.chat.data

import androidx.room.withTransaction
import com.mehar.chat.core.*
import java.nio.ByteBuffer

class RoomStore(private val db: ChatDatabase, private val box: SecretBox, private val onFilesGone: suspend (List<FileRef>) -> Unit = {}) : Store {
    private val chats = db.chats(); private val messages = db.messages(); private val state = db.state()

    override suspend fun <T> atomically(block: suspend () -> T): T = db.withTransaction { block() }

    override suspend fun account() = state.secret("account")?.let(box::open)
    override suspend fun saveAccount(state: ByteArray) = this.state.saveSecret(SecretRow("account", box.seal(state)))
    override suspend fun identity() = state.secret("identity")?.let(box::open)
    override suspend fun saveIdentity(identity: ByteArray) = state.saveSecret(SecretRow("identity", box.seal(identity)))
    override suspend fun sessions(deviceId: String) = state.secret("session:$deviceId")?.let { unpack(box.open(it)) }.orEmpty()
    override suspend fun saveSessions(deviceId: String, sessions: List<ByteArray>) = state.saveSecret(SecretRow("session:$deviceId", box.seal(pack(sessions.take(MAX_SESSIONS)))))

    override suspend fun devices(userId: String) = if (state.deviceListFresh(userId)) state.devices(userId).filter { it.active }.map { it.toCore() } else null
    override suspend fun knownDevices(userId: String) = state.devices(userId).map { it.toCore() }
    override suspend fun saveDevices(userId: String, devices: List<RemoteDevice>) = db.withTransaction {
        val marked = state.devices(userId).filter { it.verified }.map { it.deviceId }.toSet()
        state.deactivate(userId)
        state.saveDevices(devices.map { DeviceRow(it.deviceId, userId, it.suite, it.identity, true, it.deviceId in marked) })
        state.markFresh(DeviceListRow(userId))
    }
    override suspend fun markDevicesStale(userId: String) = state.markStale(userId)
    override suspend fun setVerified(deviceId: String, verified: Boolean) = state.verified(deviceId, verified)

    override suspend fun cursor() = state.number("cursor") ?: 0
    override suspend fun saveCursor(value: Long) = state.saveNumber(NumberRow("cursor", value))
    override suspend fun wasSeen(messageId: String) = state.seen(messageId)
    override suspend fun markSeen(messageId: String) = state.markSeen(SeenRow(messageId, System.currentTimeMillis()))

    override suspend fun chat(id: String) = chats.get(id)?.toCore()
    override suspend fun chats() = chats.all().map { it.toCore() }
    override suspend fun saveChat(chat: Chat) = chats.save(chat.toRow())
    override suspend fun message(id: String) = messages.get(id)?.toCore()
    override suspend fun saveMessage(message: Message) {
        if (message.deleted) messages.get(message.id)?.toCore()?.files?.takeIf { it.isNotEmpty() }?.let { gone -> onFilesGone(gone.filter { messages.usesFile(it.id) <= 1 }) }
        val row = messages.rowOf(message.id)
        if (row == null) messages.insert(message.toRow()) else messages.update(message.toRow(row))
    }
    override suspend fun newest(chatId: String) = messages.from(chatId, Long.MAX_VALUE, 1).firstOrNull()?.toCore()
    override suspend fun newestSeq(chatId: String) = messages.newestSeq(chatId) ?: 0
    override suspend fun countAfter(chatId: String, seq: Long) = messages.countAfter(chatId, seq)
    override suspend fun clearMessages(chatId: String, upTo: Long): Message? {
        val files = messages.filesUpTo(chatId, upTo).flatMap(RowJson::files)
        messages.clear(chatId, upTo); onFilesGone(files.filter { messages.usesFile(it.id) == 0 })
        return messages.from(chatId, Long.MAX_VALUE, 1).firstOrNull()?.toCore()
    }

    override suspend fun playedWaiting() = state.played()
    override suspend fun addPlayed(id: String) = state.addPlayed(PlayedRow(id))
    override suspend fun removePlayed(ids: List<String>) = state.removePlayed(ids)

    override suspend fun outbox() = state.outbox().map { OutboxItem(it.id, it.chatId, it.kind, it.targetId, RowJson.content(it.content), it.createdAt, RowJson.envelopes(it.envelopes), it.undo) }
    override suspend fun saveOutbox(item: OutboxItem) = state.saveOutbox(OutboxRow(item.id, item.chatId, item.kind, item.targetId, RowJson.content(item.content), item.createdAt, RowJson.envelopes(item.envelopes), item.undo))
    override suspend fun removeOutbox(id: String) = state.removeOutbox(id)

    private fun pack(l: List<ByteArray>): ByteArray {
        val b = ByteBuffer.allocate(4 + l.sumOf { 4 + it.size }).putInt(l.size)
        l.forEach { b.putInt(it.size).put(it) }
        return b.array()
    }
    private fun unpack(a: ByteArray): List<ByteArray> { val b = ByteBuffer.wrap(a); return List(b.getInt()) { ByteArray(b.getInt()).also { x -> b.get(x) } } }
    private companion object { const val MAX_SESSIONS = 5 }
}

private fun DeviceRow.toCore() = RemoteDevice(deviceId, userId, suite, identity, verified)
private val STATES = MessageState.entries

fun ChatRow.toCore() = Chat(id, peerId, name, lastText, lastAt, lastMine, lastState?.let { STATES[it] }, lastMessageId, unread, lastReadSeq, lastSeq, clearedSeq, pinnedAt, archived, mutedUntil, draft, securityNotice, hold, avatar, blocked, readSent, markedUnread, hidden)
fun Chat.toRow() = ChatRow(id, peerId, name, lastText, lastAt, lastMine, lastState?.ordinal, lastMessageId, unread, lastReadSeq, lastSeq, clearedSeq, pinnedAt, archived, mutedUntil, draft, securityNotice, hold, avatar, blocked, readSent, markedUnread, hidden)
fun MessageRow.toCore() = Message(id, chatId, senderId, mine, seq, sortKey, at, STATES[state], text, replyTo, RowJson.files(files), RowJson.reactions(reactions), edited, deleted, forwarded, unreadable, RowJson.place(place), played)
fun Message.toRow(row: Long = 0) = MessageRow(row, id, chatId, senderId, mine, seq, sortKey, at, state.ordinal, text, replyTo, RowJson.files(files), RowJson.reactions(reactions), edited, deleted, forwarded, unreadable, RowJson.place(place), played)
