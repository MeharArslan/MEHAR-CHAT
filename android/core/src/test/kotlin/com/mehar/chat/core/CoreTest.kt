package com.mehar.chat.core

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.util.UUID
import kotlin.test.*

class CoreTest {
    private val b = Binding("m1", "c1", "message", null, "ali", listOf("bilal", "ali"))

    @Test fun contentRoundTrip() {
        val c = Content("سلام \"dost\" 👋\n", "r1", listOf(FileRef("f", "k", "iv", "h", "بل.pdf", "application/pdf", 5_000_000_000)), true)
        assertEquals(c, ContentCodec.decode(ContentCodec.encode(c, b), b.copy(to = emptyList()), "bilal"))
    }
    @Test fun contentMovedByServerIsRejected() {
        val x = ContentCodec.encode(Content("hi"), b)
        for (bad in listOf(b.copy(messageId = "m2"), b.copy(chatId = "c2"), b.copy(kind = "edit"), b.copy(targetId = "t"), b.copy(from = "chor")))
            assertFailsWith<BadContent> { ContentCodec.decode(x, bad, "bilal") }
        assertFailsWith<BadContent> { ContentCodec.decode(x, b, "chor") }
        assertFailsWith<BadContent> { ContentCodec.decode("garbage".encodeToByteArray(), b, "bilal") }
    }
    @Test fun stateNeverMovesBack() {
        assertEquals(MessageState.READ, MessageState.READ.advance(MessageState.DELIVERED))
        assertEquals(MessageState.SENT, MessageState.PENDING.advance(MessageState.SENT))
    }
    @Test fun backoffGrowsAndIsCapped() { for (i in 0..40) assertTrue(backoff(i) in 1_000..300_000); assertTrue(backoff(8) >= 150_000) }
    @Test fun nothingIsSentWithoutAnApprovedLibrary() {
        assertFailsWith<IllegalStateException> { EncryptionNotApproved.createAccount(1) }
        assertFailsWith<IllegalStateException> { EncryptionNotApproved.encrypt(ByteArray(0), ByteArray(0)) }
    }
    @Test fun oneRefreshForManyCallsAndSavedFirst() = runBlocking {
        val creds = MemoryCredentials().apply { c = Credentials("u", "d", "s", "+92", "old", "r1") }; var refreshes = 0
        val api = Api({ _, path, bearer, _ ->
            if (path == "/v1/auth/refresh") { refreshes++; HttpReply(200, """{"accessToken":"new","refreshToken":"r2"}""") }
            else if (bearer == "new") HttpReply(200, """{"conversations":[]}""") else HttpReply(401, """{"error":"unauthorized"}""")
        }, creds)
        List(10) { async { api.chats() } }.awaitAll()
        assertEquals(1, refreshes); assertEquals("r2", creds.c!!.refreshToken)
    }
    @Test fun portalPageAndServerErrorCountAsNoConnection() = runBlocking {
        val creds = MemoryCredentials().apply { c = Credentials("u", "d", "s", "+92", "a", "r") }
        for (r in listOf(HttpReply(200, "<html>Login to WiFi</html>"), HttpReply(502, "Bad gateway"), HttpReply(500, """{"error":"server_error"}""")))
            assertFailsWith<IOException> { Api({ _, _, _, _ -> r }, creds).chats() }
    }
    @Test fun composeWorksOffline() = runBlocking {
        val creds = MemoryCredentials().apply { c = Credentials("me", "d", "s", "+92", "a", "r") }; val store = MemoryStore()
        val e = ChatEngine("me", Api({ _, _, _, _ -> throw IOException("no internet") }, creds), store, CounterDouble())
        store.saveChat(Chat("c", "peer", "Peer", draft = "adhoora")); val ids = List(3) { e.compose("c", "m$it") }
        assertIs<FlushResult.RetryIn>(e.flush())
        assertEquals(listOf("m0", "m1", "m2"), store.list("c").map { it.text }); assertTrue(store.list("c").all { it.state == MessageState.PENDING })
        assertEquals(ids, store.outbox().map { it.id }); assertEquals("m2" to "", store.chat("c")!!.let { it.lastText to it.draft })
        assertTrue(UUID.fromString(ids[0]).version() == 4)
    }
    @Test fun rowValuesRoundTrip() {
        val c = Content("a\"b\n", null, listOf(FileRef("1", "k", "iv", "h", "n", "m", 9)), true)
        assertEquals(c, RowJson.content(RowJson.content(c))); assertEquals(emptyList(), RowJson.files("")); assertEquals(mapOf("u" to "👍"), RowJson.reactions(RowJson.reactions(mapOf("u" to "👍"))))
        val e = RowJson.envelopes(RowJson.envelopes(listOf(Envelope("d", 1, byteArrayOf(-1, 0, 7)))))!!.single(); assertContentEquals(byteArrayOf(-1, 0, 7), e.ciphertext); assertNull(RowJson.envelopes(null as String?))
    }
    @Test fun filesAreUnreadableAndTamperingIsCaught() {
        val plain = kotlin.random.Random(1).nextBytes(300_000).also { "PDF-raaz".encodeToByteArray().copyInto(it) }; val out = java.io.ByteArrayOutputStream()
        val s = FileCipher.encrypt(plain.inputStream(), out); val f = java.io.File.createTempFile("enc", null)
        try {
            assertFalse(String(out.toByteArray(), Charsets.ISO_8859_1).contains("PDF-raaz")); assertEquals(plain.size, out.size())
            f.writeBytes(out.toByteArray()); val back = java.io.ByteArrayOutputStream(); assertTrue(FileCipher.decrypt(f, s, back)); assertContentEquals(plain, back.toByteArray())
            for (at in listOf(0, 150_000, 299_999)) { f.writeBytes(out.toByteArray().also { it[at] = (it[at] + 1).toByte() }); val x = java.io.ByteArrayOutputStream(); assertFalse(FileCipher.decrypt(f, s, x)); assertEquals(0, x.size()) }
            f.writeBytes(out.toByteArray().copyOf(299_999)); assertFalse(FileCipher.decrypt(f, s, java.io.ByteArrayOutputStream()))
            assertFalse(FileCipher.encrypt(plain.inputStream(), java.io.ByteArrayOutputStream()).key.contentEquals(s.key)) // new key every time
        } finally { f.delete() }
    }
    /** Official Matrix test vector for encrypted attachments. */
    @Test fun matchesTheMatrixAttachmentFormat() {
        fun d(s: String) = java.util.Base64.getDecoder().decode(s)
        val f = java.io.File.createTempFile("enc", null)
        try {
            f.writeBytes(d("5xJZTt5cQicm+9f4")); val s = FileSecret(java.util.Base64.getUrlDecoder().decode("__________________________________________8"), d("//////////8AAAAAAAAAAA=="), d("YzF08lARDdOCzJpzuSwsjTNlQc4pHxpdHcXiD/wpK6k="))
            val o = java.io.ByteArrayOutputStream(); assertTrue(FileCipher.decrypt(f, s, o)); assertEquals("Hello, World", o.toString())
        } finally { f.delete() }
    }
    @Test fun phoneNumbers() {
        for (x in listOf("0300 1234567", "+92 300-1234567", "00923001234567")) assertEquals("+923001234567", normalizePhone(x))
        for (x in listOf("", "123", "abc", "+0300123456")) assertNull(normalizePhone(x))
    }

    @Test fun anyPartOfAnEncryptedFileCanBeOpened() {
        val plain = ByteArray(5_000) { (it * 31 + it / 7).toByte() }; val o = java.io.ByteArrayOutputStream(); val s = FileCipher.encrypt(plain.inputStream(), o); val enc = o.toByteArray()
        for (at in listOf(0, 1, 15, 16, 17, 1000, 4096, 4999)) for (n in listOf(1, 15, 16, 33, 900)) { val k = minOf(n, plain.size - at); val b = ByteArray(k + 3); enc.copyInto(b, 3, at, at + k); FileCipher.openPart(s, at.toLong(), b, 3, k); assertContentEquals(plain.copyOfRange(at, at + k), b.copyOfRange(3, 3 + k)) }
        val edge = FileSecret(s.key, ByteArray(16) { -1 }, s.sha256); FileCipher.openPart(edge, 64, ByteArray(16), 0, 16) // counter overflow must not fail
    }
}
