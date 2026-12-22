package com.mehar.chat.core

import com.mehar.chat.olm.OlmE2ee
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Base64
import kotlin.test.*

/** Every server test again, now with the encryption that ships: vodozemac through the real native library. */
class OlmTest : RealServerTest() {
    override fun crypto(): E2ee = OlmE2ee()

    @Test fun reportsTheRealVersion() { val v = OlmE2ee().version; println("native: $v"); assertTrue(v.startsWith("0.12.0 sha256:"), v) }

    @Test fun serverDatabaseHoldsNoText() = real {
        val a = person(); val b = person(); val c = a.chatWith(b); a.engine.compose(c, "KHUFIA-BAAT-123"); a.ok() // not delivered yet, so the ciphertext is still there
        val dump = ProcessBuilder("pg_dump", "--inserts", System.getenv("DATABASE_URL")).start().inputStream.bufferedReader().readText()
        assertTrue(dump.contains(a.store.list(c).single().id)); for (x in listOf("KHUFIA", "KHUFIA-BAAT-123".encodeToByteArray().joinToString("") { "%02x".format(it) }, Base64.getEncoder().encodeToString("KHUFIA-BAAT-123".encodeToByteArray()))) assertFalse(dump.contains(x))
        b.engine.sync(); assertEquals("KHUFIA-BAAT-123", b.texts(c).single())
    }
    @Test fun attachmentTravelsEncrypted() = real {
        val a = person(); val b = person(); val c = a.chatWith(b); val plain = kotlin.random.Random(2).nextBytes(400_000).also { "%PDF-1.7 raaz".encodeToByteArray().copyInto(it) }
        val out = ByteArrayOutputStream(); val s = FileCipher.encrypt(plain.inputStream(), out); val blob = out.toByteArray(); val e = Base64.getEncoder()
        fun call(p: Phone, m: String, path: String, body: ByteArray?, vararg h: String) = client.send(HttpRequest.newBuilder(URI(url + path)).method(m, body?.let { HttpRequest.BodyPublishers.ofByteArray(it) } ?: HttpRequest.BodyPublishers.noBody()).headers("authorization", "Bearer " + p.creds.c!!.accessToken, *h).build(), HttpResponse.BodyHandlers.ofByteArray())
        val id = Regex("\"id\":\"([^\"]+)").find(String(call(a, "POST", "/v1/attachments", """{"size":${blob.size},"sha256":"${e.encodeToString(s.sha256)}"}""".toByteArray(), "content-type", "application/json").body()))!!.groupValues[1]
        assertEquals(200, call(a, "PATCH", "/v1/attachments/$id", blob, "upload-offset", "0").statusCode())
        val disk = File(System.getenv("DATA_DIR"), "files/$id").readBytes(); assertContentEquals(blob, disk); assertFalse(String(disk, Charsets.ISO_8859_1).contains("%PDF"))
        a.engine.compose(c, "bill", files = listOf(FileRef(id, e.encodeToString(s.key), e.encodeToString(s.iv), e.encodeToString(s.sha256), "raaz.pdf", "application/pdf", plain.size.toLong()))); a.ok(); b.engine.sync()
        val r = b.store.list(c).single().files.single(); val d = Base64.getDecoder(); val f = File.createTempFile("incoming", null); f.writeBytes(call(b, "GET", "/v1/attachments/${r.id}", null).body())
        val got = ByteArrayOutputStream(); assertTrue(FileCipher.decrypt(f, FileSecret(d.decode(r.key), d.decode(r.iv), d.decode(r.sha256)), got)); assertContentEquals(plain, got.toByteArray()); f.delete()
    }

    /** A server that hands out its own key instead of the friend's. */
    private class Swapping(private val real: E2ee, private val change: (RemoteBundle) -> RemoteBundle) : E2ee by real {
        override fun startSession(account: ByteArray, bundle: RemoteBundle) = real.startSession(account, change(bundle))
    }
    @Test fun swappedKeysAreRefusedAndNothingIsSent() = real {
        val spy = OlmE2ee().createAccount(3); val spyKeys = spy.keys
        val zero = ByteArray(97).also { it[0] = 1 }
        val tricks = listOf<(RemoteBundle) -> RemoteBundle>(
            { RemoteBundle(it.device, spyKeys) },
            { b -> RemoteBundle(b.device, PublicKeys(b.keys.reusable, b.keys.reusable.map { PublicKeyData("one-time", it.keyId, it.data) })) },
            { b -> RemoteBundle(b.device, PublicKeys(oneTime = listOf(PublicKeyData("one-time", "z", zero)))) },
            { b -> RemoteBundle(RemoteDevice(b.device.deviceId, b.device.userId, b.device.suite, b.device.identity.copyOf().also { spy.identity.copyInto(it, 33, 33, 65) }), b.keys) },
            { b -> RemoteBundle(b.device, PublicKeys()) },
        )
        for (t in tricks) {
            val a = person(); val b = person(); a.crypto = Swapping(OlmE2ee(), t); a.boot(); val c = a.chatWith(b); val id = a.engine.compose(c, "raaz"); a.ok()
            assertEquals(MessageState.FAILED, a.store.message(id)!!.state); assertTrue(a.store.chat(c)!!.securityNotice); b.engine.sync(); assertEquals(emptyList(), b.texts(c))
        }
    }
    @Test fun sameDeviceWithAnotherIdentityIsRefused() = real {
        val a = person(); val b = person(); val c = a.chatWith(b); a.engine.compose(c, "1"); a.ok()
        val evil = OlmE2ee().createAccount(1); a.store.saveSessions(b.creds.c!!.deviceId, emptyList())
        a.store.saveDevices(b.creds.c!!.userId, listOf(RemoteDevice(b.creds.c!!.deviceId, b.creds.c!!.userId, "olm-v1", evil.identity))) // what we remembered differs from what the server says now
        val id = a.engine.compose(c, "2"); a.ok(); assertEquals(MessageState.FAILED, a.store.message(id)!!.state)
    }
    @Test fun longChatOnSlowKeys() = real {
        val a = person(); val b = person(); val c = a.chatWith(b); b.engine.refreshChats()
        repeat(60) { i -> val (x, y) = if (i % 7 < 4) a to b else b to a; x.engine.compose(c, "n$i"); x.ok(); if (i % 5 == 0) { x.boot(); y.boot(); y.engine.sync() } }
        a.engine.sync(); b.engine.sync(); assertEquals(List(60) { "n$it" }, a.texts(c)); assertEquals(a.texts(c), b.texts(c)); assertTrue((a.store.list(c) + b.store.list(c)).none { it.unreadable })
    }
    /** Keys whose upload reply was lost must stay usable: this is how a contact would otherwise become unreachable. */
    @Test fun lostKeyUploadKeepsOldKeysWorking() = real {
        val a = person(); val b = person(); val c = a.chatWith(b)
        repeat(3) { b.net.loseNextReplyOf = "PUT /v1/keys"; assertFailsWith<java.io.IOException> { b.engine.topUpKeys(rotateReusable = true) } }
        a.engine.compose(c, "ab bhi khulta hai"); a.ok(); b.engine.sync(); assertEquals("ab bhi khulta hai", b.texts(c).single())
        b.engine.topUpKeys(rotateReusable = true); assertTrue(b.api.oneTimeKeysLeft() > 0)
    }
}
