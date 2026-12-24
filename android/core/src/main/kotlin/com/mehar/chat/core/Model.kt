package com.mehar.chat.core

/** PENDING -> SENT -> DELIVERED -> READ. A state never moves backwards. */
enum class MessageState { FAILED, PENDING, SENT, DELIVERED, READ;
    fun advance(to: MessageState) = if (to.ordinal > ordinal) to else this
}

/** [key], [iv] and [sha256] are base64; see [FileCipher]. */
data class FileRef(
    /** The server's ID, or "local-..." until the file has been uploaded. */
    val id: String, val key: String, val iv: String, val sha256: String, val name: String, val mime: String, val size: Long,
    /** Small JPEG, base64. It travels inside the encrypted message, so the server sees no picture at all. */
    val thumb: String? = null, val width: Int = 0, val height: Int = 0, val durationMs: Long = 0,
    /** Loudness 0..31 over time; only for voice notes. */
    val wave: List<Int> = emptyList(), val voice: Boolean = false,
) {
    val local get() = id.startsWith(LOCAL)
    val kind get() = when { voice -> FileKind.VOICE; mime.startsWith("image/") && !mime.contains("svg") -> FileKind.IMAGE; mime.startsWith("video/") -> FileKind.VIDEO; mime.startsWith("audio/") -> FileKind.AUDIO; else -> FileKind.DOCUMENT }
    companion object { const val LOCAL = "local-" }
}
enum class FileKind { IMAGE, VIDEO, AUDIO, VOICE, DOCUMENT }
data class Place(val lat: Double, val lng: Double, val label: String = "", val thumb: String? = null)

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
    val place: Place? = null,
    /** Voice: I listened to it, or the other person listened to mine. */
    val played: Boolean = false,
)

data class Chat(
    val id: String,
    val peerId: String,
    val name: String,
    val lastText: String = "",
    val lastAt: Long = 0,
    val lastMine: Boolean = false,
    val lastState: MessageState? = null,
    /** What the last line shows: a message, or a reaction as "r:who:message". */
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
    /** How far the server knows that I have read. Behind [lastReadSeq] = still to be sent. */
    val readSent: Long = 0,
    val markedUnread: Boolean = false,
    /** Deleted from my list; a new message brings it back. */
    val hidden: Boolean = false,
)

/** How long everybody may delete a message for both sides. The server decides; the owner's account has no limit. */
const val DELETE_WINDOW = 30 * 60_000L
const val PENDING_SORT_BASE = 1L shl 50

fun preview(m: Message) = when {
    m.deleted -> if (m.mine) "You deleted this message" else "This message was deleted"
    m.unreadable -> "Message could not be decrypted"
    m.text.isNotEmpty() && m.files.isEmpty() -> m.text.take(120)
    m.place != null -> "📍 Location"
    m.files.isNotEmpty() -> m.files.first().let { f -> when (f.kind) { FileKind.IMAGE -> if (m.files.size > 1) "📷 ${m.files.size} photos" else "📷 Photo"; FileKind.VIDEO -> "🎥 Video"; FileKind.VOICE -> "🎤 Voice message " + duration(f.durationMs); FileKind.AUDIO -> "🎵 ${f.name}"; FileKind.DOCUMENT -> "📄 ${f.name}" } }
    else -> ""
}

fun duration(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
