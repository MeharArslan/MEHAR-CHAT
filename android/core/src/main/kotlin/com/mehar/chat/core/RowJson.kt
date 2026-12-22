package com.mehar.chat.core

import kotlinx.serialization.json.*

/** Small values kept as text inside one database row. */
object RowJson {
    fun files(l: List<FileRef>): String = if (l.isEmpty()) "" else JsonArray(l.map { f -> buildJsonObject { put("id", f.id); put("key", f.key); put("iv", f.iv); put("sha256", f.sha256); put("name", f.name); put("mime", f.mime); put("size", f.size) } }).toString()
    fun files(s: String): List<FileRef> = arr(s).map { val f = it.jsonObject; FileRef(f.need("id"), f.need("key"), f.need("iv"), f.need("sha256"), f.need("name"), f.need("mime"), f.long("size") ?: 0) }
    fun reactions(m: Map<String, String>): String = if (m.isEmpty()) "" else JsonObject(m.mapValues { JsonPrimitive(it.value) }).toString()
    fun reactions(s: String): Map<String, String> = if (s.isEmpty()) emptyMap() else Json.parseToJsonElement(s).jsonObject.mapValues { it.value.jsonPrimitive.content }
    fun content(c: Content): String = buildJsonObject { put("text", c.text); c.replyTo?.let { put("reply", it) }; put("files", files(c.files)); put("fwd", c.forwarded) }.toString()
    fun content(s: String): Content = Json.parseToJsonElement(s).jsonObject.let { Content(it.need("text"), it.str("reply"), files(it.need("files")), it.bool("fwd")) }
    fun envelopes(l: List<Envelope>?): String? = l?.let { JsonArray(it.map { e -> buildJsonObject { put("d", e.deviceId); put("t", e.type); put("c", Api.b64(e.ciphertext)) } }).toString() }
    fun envelopes(s: String?): List<Envelope>? = s?.let { arr(it).map { x -> val e = x.jsonObject; Envelope(e.need("d"), e.long("t")!!.toInt(), Api.unb64(e.need("c"))) } }
    private fun arr(s: String) = if (s.isEmpty()) JsonArray(emptyList()) else Json.parseToJsonElement(s).jsonArray
}

/** Accepts +923001234567, 00923001234567 and 03001234567. Null when it is not a usable number. */
fun normalizePhone(input: String, homeCountry: String = "92"): String? {
    var p = input.filter { it.isDigit() || it == '+' }
    p = when { p.startsWith("00") -> "+" + p.drop(2); p.startsWith("0") -> "+" + homeCountry + p.drop(1); else -> p }
    return p.takeIf { Regex("""\+[1-9]\d{7,14}""").matches(it) }
}
fun phoneHash(e164: String): ByteArray = java.security.MessageDigest.getInstance("SHA-256").digest(e164.encodeToByteArray())
