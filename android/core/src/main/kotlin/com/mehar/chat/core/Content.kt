package com.mehar.chat.core

import kotlinx.serialization.json.*

/** Everything readable about a message. It is only ever serialized to be encrypted. */
data class Content(
    val text: String = "",
    val replyTo: String? = null,
    val files: List<FileRef> = emptyList(),
    val forwarded: Boolean = false,
    val place: Place? = null,
)

/** The facts that must match between the encrypted part and what the server says. */
data class Binding(val messageId: String, val chatId: String, val kind: String, val targetId: String?, val from: String, val to: List<String>)

class BadContent(reason: String) : Exception(reason)

object ContentCodec {
    fun encode(c: Content, b: Binding): ByteArray = buildJsonObject {
        put("v", 1)
        put("id", b.messageId); put("chat", b.chatId); put("kind", b.kind); b.targetId?.let { put("target", it) }
        put("from", b.from); putJsonArray("to") { b.to.forEach { add(it) } }
        put("text", c.text); c.replyTo?.let { put("reply", it) }; if (c.forwarded) put("fwd", true)
        if (c.files.isNotEmpty()) put("files", JsonArray(c.files.map(::file)))
        c.place?.let { put("place", place(it)) }
    }.toString().encodeToByteArray()

    /** Rejects a message the server moved to another chat, sender, target or ID. */
    fun decode(bytes: ByteArray, expect: Binding, me: String): Content {
        val o = runCatching { Json.parseToJsonElement(bytes.decodeToString()).jsonObject }.getOrElse { throw BadContent("not json") }
        if (o.long("v") != 1L) throw BadContent("version")
        if (o.str("id") != expect.messageId || o.str("chat") != expect.chatId || o.str("kind") != expect.kind || o.str("target") != expect.targetId || o.str("from") != expect.from)
            throw BadContent("binding")
        if (me !in (o["to"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content }) throw BadContent("recipient")
        return Content(
            text = o.str("text").orEmpty(), replyTo = o.str("reply"), forwarded = o.bool("fwd"),
            files = (o["files"] as? JsonArray).orEmpty().take(30).map { file(it as? JsonObject ?: throw BadContent("file")) }.onEach { if (it.local) throw BadContent("file") },
            place = (o["place"] as? JsonObject)?.let(::place),
        )
    }

    internal fun file(f: FileRef) = buildJsonObject {
        put("id", f.id); put("key", f.key); put("iv", f.iv); put("sha256", f.sha256); put("name", f.name); put("mime", f.mime); put("size", f.size)
        f.thumb?.let { put("thumb", it) }; if (f.width > 0) { put("w", f.width); put("h", f.height) }; if (f.durationMs > 0) put("ms", f.durationMs)
        if (f.voice) { put("voice", true); putJsonArray("wave") { f.wave.forEach { add(it) } } }
    }
    /** The sender may be anyone with a modified app, so everything the screen will use is limited here. */
    internal fun file(f: JsonObject) = FileRef(f.need("id"), f.need("key"), f.need("iv"), f.need("sha256"), f.need("name").replace(Regex("[\\p{Cntrl}/\\\\\u202a-\u202e\u2066-\u2069]"), "_").takeLast(120).ifBlank { "file" }, f.need("mime").take(100).lowercase(), (f.long("size") ?: 0).coerceAtLeast(0),
        f.str("thumb")?.takeIf { it.length <= MAX_THUMB }, (f.long("w") ?: 0).coerceIn(0, 20_000).toInt(), (f.long("h") ?: 0).coerceIn(0, 20_000).toInt(), (f.long("ms") ?: 0).coerceIn(0, 86_400_000),
        (f["wave"] as? JsonArray).orEmpty().take(64).map { ((it as? JsonPrimitive)?.intOrNull ?: 0).coerceIn(0, 31) }, f.bool("voice"))
    internal fun place(p: Place) = buildJsonObject { put("lat", p.lat); put("lng", p.lng); if (p.label.isNotEmpty()) put("label", p.label); p.thumb?.let { put("thumb", it) } }
    internal fun place(o: JsonObject): Place {
        fun n(k: String, max: Double) = (o[k] as? JsonPrimitive)?.doubleOrNull?.takeIf { it in -max..max } ?: throw BadContent("place")
        return Place(n("lat", 90.0), n("lng", 180.0), o.str("label").orEmpty().take(200), o.str("thumb")?.takeIf { it.length <= MAX_THUMB })
    }
    const val MAX_THUMB = 24_000
}

internal fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.need(k: String) = str(k) ?: throw BadContent("missing $k")
internal fun JsonObject.long(k: String) = (this[k] as? JsonPrimitive)?.longOrNull
internal fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull ?: false
