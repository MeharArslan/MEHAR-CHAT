package com.mehar.chat.core

/** A message waiting to be accepted by the server. Envelopes are kept, so a retry sends the same bytes with the same ID. */
class OutboxItem(
    val id: String, val chatId: String, val kind: String, val targetId: String?, val content: Content,
    val createdAt: Long, val envelopes: List<Envelope>? = null,
    /** For an edit or reaction: what to put back if the server refuses it. */
    val undo: String? = null,
) { fun sealed(e: List<Envelope>?) = OutboxItem(id, chatId, kind, targetId, content, createdAt, e, undo) }

/** What the engine needs from the phone's database. Room implements it in the app; tests use memory. */
interface Store {
    /** All writes inside succeed together or not at all. */
    suspend fun <T> atomically(block: suspend () -> T): T

    suspend fun account(): ByteArray?
    suspend fun saveAccount(state: ByteArray)
    /** This phone's own public identity. */
    suspend fun identity(): ByteArray?
    suspend fun saveIdentity(identity: ByteArray)
    suspend fun sessions(deviceId: String): List<ByteArray>
    suspend fun saveSessions(deviceId: String, sessions: List<ByteArray>)
    /** Null = never loaded, or marked as out of date. */
    suspend fun devices(userId: String): List<RemoteDevice>?
    /** Every device ever known, including removed ones: a message they sent earlier may still arrive. */
    suspend fun knownDevices(userId: String): List<RemoteDevice>
    /** Replaces the active list and keeps the verified mark of devices already known. Devices no longer in it, and their sessions, stay available through [knownDevices]. */
    suspend fun saveDevices(userId: String, devices: List<RemoteDevice>)
    suspend fun markDevicesStale(userId: String)
    suspend fun setVerified(deviceId: String, verified: Boolean)

    suspend fun cursor(): Long
    suspend fun saveCursor(value: Long)
    suspend fun wasSeen(messageId: String): Boolean
    suspend fun markSeen(messageId: String)

    suspend fun chat(id: String): Chat?
    suspend fun chats(): List<Chat>
    suspend fun saveChat(chat: Chat)
    suspend fun message(id: String): Message?
    suspend fun saveMessage(message: Message)
    /** Position of the newest message that is really on this phone; 0 if none. */
    suspend fun newestSeq(chatId: String): Long
    suspend fun newest(chatId: String): Message?
    /** Messages from the other person after [seq]. */
    suspend fun countAfter(chatId: String, seq: Long): Int
    /** Removes the text of everything up to [upTo] and returns the newest message left, if any. */
    suspend fun clearMessages(chatId: String, upTo: Long): Message?

    /** Voice messages listened to and not yet reported. */
    suspend fun playedWaiting(): List<String>
    suspend fun addPlayed(id: String)
    suspend fun removePlayed(ids: List<String>)

    suspend fun outbox(): List<OutboxItem>
    suspend fun saveOutbox(item: OutboxItem)
    suspend fun removeOutbox(id: String)
}
