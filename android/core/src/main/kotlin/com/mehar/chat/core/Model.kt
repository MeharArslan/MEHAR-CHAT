package com.mehar.chat.core

/** PENDING -> SENT -> DELIVERED -> READ. A state never moves backwards. */
enum class MessageState { FAILED, PENDING, SENT, DELIVERED, READ;
    fun advance(to: MessageState) = if (to.ordinal > ordinal) to else this
}

/** [key], [iv] and [sha256] are base64; see [FileCipher]. */
data class FileRef(val id: String, val key: String, val iv: String, val sha256: String, val name: String, val mime: String, val size: Long)

data class Message(
    val id: String,
    val chatId: String,
    val senderId: String,
    val mine: Boolean,
    /** Server order. Null until the server has accepted the message. */
    val seq: Long?,
    /** What the screen sorts by: the server order, or a very large number while waiting to be sent. */
    val sortKey: Long,
    val at: Long,
    val state: MessageState,
    val text: String,
    val replyTo: String? = null,
    val files: List<FileRef> = emptyList(),
    val reactions: Map<String, String> = emptyMap(),
    val edited: Boolean = false,
    val deleted: Boolean = false,
    val forwarded: Boolean = false,
    /** The phone could not decrypt it. Shown as such, never hidden. */
    val unreadable: Boolean = false,
)

data class Chat(
    val id: String,
    val peerId: String,
    val name: String,
    val lastText: String = "",
    val lastAt: Long = 0,
    val lastMine: Boolean = false,
    val lastState: MessageState? = null,
    val lastMessageId: String? = null,
    val unread: Int = 0,
    val lastReadSeq: Long = 0,
    val lastSeq: Long = 0,
    val clearedSeq: Long = 0,
    val pinnedAt: Long? = null,
    val archived: Boolean = false,
    val mutedUntil: Long? = null,
    val draft: String = "",
    /** A new phone or key appeared for this person; shown until the user has looked at it. */
    val securityNotice: Boolean = false,
    /** Set when a person you had verified gets a new key. Nothing is sent to them until you accept it. */
    val hold: Boolean = false,
    /** Changes whenever the person changes the photo. Null = none, or not shown to me. */
    val avatar: String? = null,
    /** I blocked this person. */
    val blocked: Boolean = false,
)

const val PENDING_SORT_BASE = 1L shl 50

fun preview(m: Message) = when {
    m.deleted -> "Message deleted"
    m.unreadable -> "Message could not be decrypted"
    m.text.isNotEmpty() -> m.text.take(120)
    m.files.isNotEmpty() -> m.files.first().name
    else -> ""
}
