package com.mehar.chat.core

import kotlinx.serialization.json.*

/** Everything readable about a message. It is only ever serialized to be encrypted. */
data class Content(
    val text: String = "",
    val replyTo: String? = null,
    val files: List<FileRef> = emptyList(),
    val forwarded: Boolean = false,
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
        if (c.files.isNotEmpty()) putJsonArray("files") {
            c.files.forEach { f -> addJsonObject { put("id", f.id); put("key", f.key); put("iv", f.iv); put("sha256", f.sha256); put("name", f.name); put("mime", f.mime); put("size", f.size) } }
        }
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
            files = (o["files"] as? JsonArray).orEmpty().map { val f = it.jsonObject; FileRef(f.need("id"), f.need("key"), f.need("iv"), f.need("sha256"), f.need("name"), f.need("mime"), f.long("size") ?: 0) },
        )
    }
}

internal fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.need(k: String) = str(k) ?: throw BadContent("missing $k")
internal fun JsonObject.long(k: String) = (this[k] as? JsonPrimitive)?.longOrNull
internal fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull ?: false
