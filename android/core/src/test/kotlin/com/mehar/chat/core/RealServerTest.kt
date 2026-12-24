package com.mehar.chat.core

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** Two (or more) app engines against the real MEHAR CHAT server. Skipped unless MEHAR_TEST_URL and MEHAR_TEST_CLI are set. */
open class RealServerTest {
    protected open fun crypto(): E2ee = CounterDouble()
    protected val url: String? = System.getenv("MEHAR_TEST_URL"); private val cli = System.getenv("MEHAR_TEST_CLI")
    protected val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build() // like OkHttp on plain http

    /** How the network misbehaves. */
    class Net { var offline = false; var loseNextReplyOf: String? = null; var calls = 0 }
    protected inner class Phone(val phone: String) {
        val net = Net(); val creds = MemoryCredentials(); val store = MemoryStore(); var crypto = crypto(); val incoming = ArrayList<String>()
        val api = Api({ method, path, bearer, json ->
            if (net.offline) throw IOException("offline"); net.calls++
            val b = HttpRequest.newBuilder(URI(url + path)).method(method, if (json == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(json))
            if (json != null) b.header("content-type", "application/json"); if (bearer != null) b.header("authorization", "Bearer $bearer")
            val r = client.send(b.build(), HttpResponse.BodyHandlers.ofString())
            if (net.loseNextReplyOf?.let { "$method $path".startsWith(it) } == true) { net.loseNextReplyOf = null; throw IOException("reply lost") }
            HttpReply(r.statusCode(), r.body())
        }, creds)
        lateinit var engine: ChatEngine; val files = HashMap<String, ByteArray>(); var uploads = 0
        suspend fun activate(code: String) { val a = crypto.createAccount(20); store.saveAccount(a.state); store.saveIdentity(a.identity); api.activate(phone, code, "739154", "Test", crypto.suite, a); store.saveAccount(crypto.markPublished(store.account()!!)); boot() }
        fun boot() { engine = ChatEngine(creds.c!!.userId, api, store, crypto, uploader = { f -> uploads++; put(api, creds, f.sha256, files.getValue(f.id)) }, onIncoming = { _, m -> incoming += m.text }) }
        suspend fun ok() = assertEquals(FlushResult.Done, engine.flush())
        suspend fun chatWith(p: Phone) = api.openChat(p.creds.c!!.userId).also { engine.refreshChats() }
        fun texts(c: String) = store.list(c).map { it.text }
    }
    /** What the app's uploader does, without Android. */
    protected suspend fun put(api: Api, creds: MemoryCredentials, sha: String, bytes: ByteArray): String {
        val id = api.createFile(bytes.size.toLong(), sha)
        val r = client.send(HttpRequest.newBuilder(URI("$url/v1/attachments/$id")).method("PATCH", HttpRequest.BodyPublishers.ofByteArray(bytes)).header("authorization", "Bearer ${creds.c!!.accessToken}").header("upload-offset", "0").header("content-type", "application/octet-stream").build(), HttpResponse.BodyHandlers.ofString())
        assertEquals(200, r.statusCode(), r.body()); return id
    }
    protected fun cli(vararg a: String): String {
        val p = ProcessBuilder(cli.split(" ") + a).redirectErrorStream(true).start(); val o = p.inputStream.bufferedReader().readText()
        assertTrue(p.waitFor(20, TimeUnit.SECONDS) && p.exitValue() == 0, o); return o
    }
    protected fun code(o: String) = Regex("code: '([^']+)'").find(o)!!.groupValues[1]
    private var n = (System.nanoTime() % 1_000_000).toInt() * 100
    protected suspend fun person(): Phone { val num = "+9231" + (n++).toString().padStart(8, '0').takeLast(8); return Phone(num).apply { activate(code(cli("create-user", num, "Test"))) } }
    protected fun real(block: suspend () -> Unit) { if (url == null) { println("SKIPPED: no server"); return }; runBlocking { block() } }

    @Test fun invitesProfilePrivacyAndBlocking() = real {
        val a = person(); val b = person(); val c = a.chatWith(b); cli("inviter", a.phone, "on")
        assertTrue(a.api.me().canInvite); assertFailsWith<ApiException> { b.api.people() }
        val i = a.api.invite("+9230" + a.phone.takeLast(8), "Naya"); val n = Phone(i.phone); n.activate(i.code.filter(Char::isLetterOrDigit))
        assertEquals("active", a.api.people().second.first { it.phone == n.phone }.status)
        assertEquals("wrong_pin", assertFailsWith<ApiException> { a.api.recoveryInvite(n.phone, "111112") }.code); Phone(n.phone).activate(a.api.recoveryInvite(n.phone, "739154").code)
        b.api.updateMe(name = "Bilal", about = "Lahore", lastSeen = Audience.NOBODY, aboutVisible = Audience.CHATS, readReceipts = false)
        val me = b.api.me(); assertEquals(listOf<Any?>("Bilal", "Lahore", Audience.NOBODY, Audience.CHATS, false, null), listOf(me.name, me.about, me.lastSeen, me.aboutVisible, me.readReceipts, me.avatar))
        a.api.profile(me.id).let { assertEquals("Lahore", it.about); assertNull(it.lastSeen); assertNull(it.online) }; assertEquals("not_available", assertFailsWith<ApiException> { b.api.updateMe(typing = false) }.code); cli("special", b.phone, "on"); b.api.updateMe(typing = false, online = Audience.EVERYONE, lastSeen = Audience.EVERYONE); assertTrue(b.api.me().special && !b.api.me().typing); assertEquals(false, a.api.profile(me.id).online)
        assertEquals(me.id, a.api.lookup(listOf(phoneHash(b.phone))).single().id)
        a.api.block(me.id, true); a.engine.refreshChats(); assertTrue(a.store.chat(c)!!.blocked); assertEquals("Bilal", a.api.blocked().single().second); assertEquals("", b.api.profile(a.creds.c!!.userId).about)
        a.api.block(me.id, false); a.engine.refreshChats(); assertFalse(a.store.chat(c)!!.blocked)
    }

    /** The three ways a blue tick used to be late or wrong. */
    @Test fun readReceiptsAreNeitherLostNorEarly() = real {
        val a = person(); val b = person(); val c = a.chatWith(b)
        val one = a.engine.compose(c, "one"); a.ok()
        // 1. The server knows about the message, this phone does not have it yet: opening the chat must not mark it as read.
        b.engine.refreshChats(); assertEquals(1, b.store.chat(c)!!.lastSeq); b.engine.markRead(c); a.engine.sync(); assertEquals(MessageState.SENT, a.store.message(one)!!.state)
        // 2. Arrived but not opened: delivered only.
        b.engine.sync(); a.engine.sync(); assertEquals(MessageState.DELIVERED, a.store.message(one)!!.state); assertEquals(1, b.store.chat(c)!!.unread)
        // 3. Opened without internet: remembered, and sent by the next round without any new message.
        b.net.offline = true; assertFailsWith<IOException> { b.engine.markRead(c) }; assertEquals(0, b.store.chat(c)!!.unread); b.boot(); b.net.offline = false
        b.engine.sendReads(); a.engine.sync(); assertEquals(MessageState.READ, a.store.message(one)!!.state)
        val calls = b.net.calls; b.engine.sendReads(); b.engine.markRead(c); assertEquals(calls, b.net.calls) // nothing twice
        // A reaction moves the server's counter but is not an unread message.
        val two = a.engine.compose(c, "two"); a.ok(); b.engine.sync(); a.engine.react(one, "👍"); a.ok(); b.engine.sync(); assertEquals(1, b.store.chat(c)!!.unread); b.engine.markRead(c); assertEquals(0, b.store.chat(c)!!.unread)
        a.engine.sync(); assertEquals(MessageState.READ, a.store.message(two)!!.state)
        // Out of order: "delivered" after "read" changes nothing. Turned off: no blue tick for either side.
        b.api.updateMe(readReceipts = false); val three = a.engine.compose(c, "three"); a.ok(); b.engine.sync(); b.engine.markRead(c); a.engine.sync(); assertEquals(MessageState.DELIVERED, a.store.message(three)!!.state)
        assertNull(a.api.messageInfo(three).readAt); assertNotNull(a.api.messageInfo(two).readAt)
    }

    @Test fun mediaPlacesForwardAndDeletedChats() = real {
        val a = person(); val b = person(); val d = person(); val c = a.chatWith(b); val plain = ByteArray(200_000) { (it * 7).toByte() }
        val enc = java.io.ByteArrayOutputStream(); val s = FileCipher.encrypt(plain.inputStream(), enc); fun e(x: ByteArray) = java.util.Base64.getEncoder().encodeToString(x)
        val f = FileRef("local-1", e(s.key), e(s.iv), e(s.sha256), "../../a\u202etxt.exe", "image/jpeg", plain.size.toLong(), thumb = "QUJD", width = 40, height = 30); a.files[f.id] = enc.toByteArray()
        val id = a.engine.compose(c, "caption", files = listOf(f)); val text = a.engine.compose(c, "text goes first"); a.ok(); assertEquals(MessageState.SENT, a.store.message(text)!!.state); assertEquals(MessageState.PENDING, a.store.message(id)!!.state)
        a.engine.uploadPending(); a.ok(); a.boot(); a.engine.uploadPending(); assertEquals(1, a.uploads); b.engine.sync()
        val got = b.store.message(id)!!.files.single(); assertEquals("caption", b.store.message(id)!!.text); assertFalse('/' in got.name || '\u202e' in got.name); assertEquals(listOf<Any?>("QUJD", 40, FileKind.IMAGE), listOf(got.thumb, got.width, got.kind))
        val url2 = "$url/v1/attachments/${got.id}"; fun load(p: Phone) = client.send(HttpRequest.newBuilder(URI(url2)).header("authorization", "Bearer ${p.creds.c!!.accessToken}").build(), HttpResponse.BodyHandlers.ofByteArray())
        assertEquals(404, load(d).statusCode()) // not in this chat
        val file = java.io.File.createTempFile("enc", null).apply { writeBytes(load(b).body()) }; val out = java.io.ByteArrayOutputStream(); fun u(x: String) = java.util.Base64.getDecoder().decode(x)
        assertTrue(FileCipher.decrypt(file, FileSecret(u(got.key), u(got.iv), u(got.sha256)), out)); assertContentEquals(plain, out.toByteArray()); assertFalse(file.readBytes().contentEquals(plain))
        // forwarded without a second upload; the third person can open it only now
        val c2 = b.chatWith(d); val fw = b.engine.forward(id, c2); b.ok(); d.engine.sync(); assertTrue(d.store.message(fw)!!.forwarded); assertEquals(200, load(d).statusCode())
        val p = a.engine.compose(c, "", place = Place(31.5204, 74.3587, "Lahore")); a.ok(); b.engine.sync(); assertEquals(Place(31.5204, 74.3587, "Lahore"), b.store.message(p)!!.place); assertEquals("📍 Location", b.store.chat(c)!!.lastText)
        // delete chat: only mine, and a new message brings it back empty
        b.api.updateChat(c, remove = true); b.engine.sync(); assertTrue(b.store.chat(c)!!.hidden); assertEquals(0, b.texts(c).size); a.engine.sync(); assertEquals(3, a.texts(c).size)
        a.engine.compose(c, "phir se"); a.ok(); b.engine.sync(); assertFalse(b.store.chat(c)!!.hidden); assertEquals(listOf("phir se"), b.texts(c))
        b.api.updateChat(c, unread = true); b.engine.sync(); assertTrue(b.store.chat(c)!!.markedUnread); b.engine.reading = c; b.engine.markRead(c); assertFalse(b.store.chat(c)!!.markedUnread)
        a.engine.deleteForEveryone(id); b.engine.sync(); assertEquals(200, load(b).statusCode()) // b forwarded it, so b may still open it
    }

    @Test fun passwordOnANewPhone() = real {
        val a = person(); val b = person(); val c = a.chatWith(b); a.api.changePassword("739154", "Lahore#2026"); assertEquals("wrong_pin", assertFailsWith<ApiException> { a.api.changePassword("739154", "Other#2026") }.code)
        val n = Phone(a.phone); suspend fun login(pw: String) { val k = n.crypto.createAccount(20); n.store.saveAccount(k.state); n.store.saveIdentity(k.identity); n.api.loginNewPhone(n.phone, pw, "New", n.crypto.suite, k); n.store.saveAccount(n.crypto.markPublished(n.store.account()!!)); n.boot() }
        assertEquals("invalid_login", assertFailsWith<ApiException> { login("wrong-one-1") }.code); login("Lahore#2026"); n.engine.refreshChats()
        b.engine.refreshChats(); b.engine.compose(c, "dono par"); b.ok(); n.engine.sync(); a.engine.sync(); assertEquals(listOf("dono par"), n.texts(c)); assertEquals(listOf("dono par"), a.texts(c))
        n.engine.markRead(c); a.engine.sync(); assertEquals(0, a.store.chat(c)!!.unread) // read on one phone, read on the other
        n.api.requestCode("+923007770001", "Koi"); assertEquals(CodeStatus.INVALID, n.api.checkCode("+923007770001", "123456"))
    }

    @Test fun fullConversationWithTicks() = real {
        val a = person(); val b = person(); val c = a.chatWith(b)
        val id = a.engine.compose(c, "Salam"); a.ok()
        assertEquals(MessageState.SENT, a.store.message(id)!!.state)
        b.engine.sync(); assertEquals(listOf("Salam"), b.texts(c)); assertEquals(1, b.store.chat(c)!!.unread)
        a.engine.sync(); assertEquals(MessageState.DELIVERED, a.store.message(id)!!.state)
        b.engine.markRead(c); a.engine.sync(); assertEquals(MessageState.READ, a.store.chat(c)!!.lastState); assertEquals(0, b.store.chat(c)!!.unread)
        b.engine.compose(c, "Walaikum", replyTo = id); b.ok(); a.engine.sync(); assertEquals(id, a.store.list(c).last().replyTo)
        a.engine.edit(id, "Salam bhai"); b.engine.react(id, "❤️"); a.ok(); b.ok(); a.engine.sync(); b.engine.sync()
        assertEquals("Salam bhai" to true, b.store.message(id)!!.let { it.text to it.edited }); assertEquals(1, a.store.message(id)!!.reactions.size)
        b.engine.react(id, ""); b.ok(); a.engine.sync(); assertEquals(0, a.store.message(id)!!.reactions.size)
        a.engine.deleteForEveryone(id); b.engine.sync(); assertTrue(b.store.message(id)!!.let { it.deleted && it.text == "" })
        assertEquals(listOf("Salam"), b.incoming)
    }
    @Test fun lostReplyDoesNotDuplicate() = real {
        val a = person(); val b = person(); val c = a.chatWith(b)
        a.engine.compose(c, "ek dafa"); a.net.loseNextReplyOf = "POST /v1/messages"
        assertIs<FlushResult.RetryIn>(a.engine.flush()); a.boot() /* app restarted */; a.ok()
        b.net.loseNextReplyOf = "POST /v1/receipts/delivered"; b.engine.sync(); b.boot(); b.engine.sync()
        assertEquals(listOf("ek dafa"), b.texts(c)); assertEquals(listOf("ek dafa"), b.incoming); assertEquals(1, b.store.chat(c)!!.unread)
    }
    @Test fun offlineQueueKeepsOrder() = real {
        val a = person(); val b = person(); val c = a.chatWith(b); a.net.offline = true
        repeat(30) { a.engine.compose(c, "m$it") }; assertIs<FlushResult.RetryIn>(a.engine.flush()); a.boot(); a.net.offline = false; a.ok(); b.engine.sync()
        assertEquals(List(30) { "m$it" }, b.texts(c)); assertEquals(List(30) { it + 1L }, a.store.list(c).map { it.seq })
    }
    @Test fun crashDuringReceiveLosesNothing() = real {
        val a = person(); val b = person(); val c = a.chatWith(b); repeat(3) { a.engine.compose(c, "m$it") }; a.ok()
        b.engine.refreshChats(); b.engine.sync(); a.engine.compose(c, "crash"); a.ok()
        b.store.crashBeforeCommit = true; assertFailsWith<IllegalStateException> { b.engine.sync() }
        b.boot(); b.engine.sync(); assertEquals("crash", b.texts(c).last()); assertTrue(b.store.list(c).none { it.unreadable })
    }
    @Test fun crashDuringSendingNeverReusesAKey() = real {
        val a = person(); val b = person(); val c = a.chatWith(b); a.engine.compose(c, "pehla"); a.ok(); a.engine.compose(c, "dusra")
        a.store.crashBeforeCommit = true; assertFailsWith<IllegalStateException> { a.engine.flush() }
        a.boot(); a.ok(); b.engine.sync(); assertEquals(listOf("pehla", "dusra"), b.texts(c)); assertTrue(b.store.list(c).none { it.unreadable })
    }
    @Test fun newPhoneIsNoticedAndMessageReEncrypted() = real {
        val a = person(); val b = person(); val c = a.chatWith(b); a.engine.compose(c, "purana"); a.ok(); b.engine.sync()
        val b2 = Phone(b.phone); b2.activate(code(cli("code", b.phone, "recovery")))
        val id = a.engine.compose(c, "naya phone"); a.ok(); b2.engine.sync()
        assertEquals(listOf("naya phone"), b2.texts(c)); assertTrue(a.store.chat(c)!!.securityNotice); assertFalse(a.store.chat(c)!!.hold); assertEquals(id, b2.store.list(c).single().id)
        assertFailsWith<SignedOut> { b.engine.sync() }
    }
    @Test fun messageFromAPhoneThatIsGoneStillOpens() = real {
        val a = person(); val b = person(); val c = a.chatWith(b); b.engine.refreshChats(); b.engine.compose(c, "salam"); b.ok(); a.engine.sync()
        b.engine.compose(c, "aakhri"); b.ok(); Phone(b.phone).activate(code(cli("code", b.phone, "recovery")))
        a.engine.compose(c, "jawab"); a.ok(); a.engine.sync(); assertTrue("aakhri" in a.texts(c), a.texts(c).toString())
    }
    @Test fun bothSidesAtOnce() = real {
        val a = person(); val b = person(); val c = a.chatWith(b); b.engine.refreshChats()
        repeat(10) { a.engine.compose(c, "a$it"); b.engine.compose(c, "b$it") }
        kotlinx.coroutines.coroutineScope { listOf(async(kotlinx.coroutines.Dispatchers.IO) { a.ok() }, async(kotlinx.coroutines.Dispatchers.IO) { b.ok() }, async(kotlinx.coroutines.Dispatchers.IO) { a.engine.sync() }).awaitAll() }
        a.engine.sync(); b.engine.sync(); assertEquals(20, a.texts(c).size); assertEquals(a.store.list(c).map { it.id }, b.store.list(c).map { it.id }); assertTrue((a.store.list(c) + b.store.list(c)).none { it.unreadable })
    }
    @Test fun blockedPersonSeesOneTickAndNothingArrives() = real {
        val a = person(); val b = person(); val c = a.chatWith(b); b.engine.refreshChats(); a.engine.compose(c, "1"); a.ok(); b.engine.sync()
        val http = { m: String -> client.send(HttpRequest.newBuilder(URI("$url/v1/blocks/${a.creds.c!!.userId}")).header("authorization", "Bearer ${b.creds.c!!.accessToken}").method(m, HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString()).statusCode() }
        assertEquals(204, http("PUT")); val id = a.engine.compose(c, "2"); a.ok(); b.engine.sync(); a.engine.sync()
        assertEquals(MessageState.SENT, a.store.message(id)!!.state); assertEquals(listOf("1"), b.texts(c))
        val mine = b.engine.compose(c, "khud"); b.ok(); assertEquals(MessageState.FAILED, b.store.message(mine)!!.state)
        assertEquals(204, http("DELETE")); a.engine.compose(c, "3"); a.ok(); b.engine.sync(); a.engine.sync(); assertEquals(listOf("1", "3"), b.texts(c).filter { it != "khud" }) // encryption goes on after the gap
        assertEquals(MessageState.SENT, a.store.message(id)!!.state); b.engine.retry(mine); b.ok(); a.engine.sync(); assertTrue("khud" in a.texts(c))
    }
    @Test fun reactionIsTheLastLineOfTheChat() = real {
        val a = person(); val b = person(); val c = a.chatWith(b); b.engine.refreshChats()
        val id = a.engine.compose(c, "Bhai jan"); a.ok(); b.engine.sync(); val last = b.engine.compose(c, "ji"); b.ok(); a.engine.sync(); b.engine.markRead(c)
        val line = { p: Phone -> kotlinx.coroutines.runBlocking { p.store.chat(c)!! } }
        b.engine.react(id, "👍"); assertEquals("You reacted 👍 to \"Bhai jan\"", line(b).lastText); assertEquals(null, line(b).lastState); b.ok()
        val unread = line(a).unread; a.engine.sync(); assertEquals("Reacted 👍 to \"Bhai jan\"", line(a).lastText); assertEquals(unread, line(a).unread)
        a.engine.markRead(c); b.engine.sync(); assertTrue(line(b).lastText.startsWith("You reacted")) // a read receipt for the older message does not push it away
        b.engine.react(id, "❤️"); assertTrue("❤️" in line(b).lastText); a.engine.edit(id, "Bhai"); assertEquals("Reacted 👍 to \"Bhai\"", line(a).lastText)
        b.engine.react(id, ""); assertEquals("ji", line(b).lastText); assertEquals(MessageState.READ, line(b).lastState); assertEquals(last, line(b).lastMessageId); b.ok(); a.ok(); a.engine.sync(); assertEquals("ji", line(a).lastText)
        a.engine.react(last, "🙏"); a.ok(); b.engine.sync(); assertEquals("Reacted 🙏 to \"ji\"", line(b).lastText)
        b.engine.compose(c, "naya"); b.ok(); a.engine.sync(); assertEquals("naya", line(a).lastText); assertEquals("naya", line(b).lastText)
        a.engine.react(id, "👍"); a.ok(); b.engine.sync(); a.engine.deleteForEveryone(id); b.engine.sync(); a.engine.sync(); assertEquals("naya", line(a).lastText); assertEquals("naya", line(b).lastText)
    }
    @Test fun voiceIsMarkedPlayedOnBothPhones() = real {
        val a = person(); val b = person(); val c = a.chatWith(b); b.engine.refreshChats(); val id = a.engine.compose(c, "voice"); a.ok(); b.engine.sync()
        b.engine.markRead(c); a.engine.sync(); assertEquals(MessageState.READ, a.store.message(id)!!.state); assertEquals(false, a.store.message(id)!!.played) // seen is not heard
        a.engine.markPlayed(id); assertEquals(false, a.store.message(id)!!.played) // my own listening does not count
        b.engine.markPlayed(id); assertTrue(b.store.message(id)!!.played); assertEquals(emptyList(), b.store.playedWaiting()); a.engine.sync(); assertTrue(a.store.message(id)!!.played)
    }
    @Test fun verifiedPersonWithNewKeyIsHeldUntilAccepted() = real {
        val a = person(); val b = person(); val c = a.chatWith(b); b.engine.refreshChats(); a.engine.compose(c, "1"); a.ok(); b.engine.sync()
        val mine = a.engine.fingerprints(c); val his = b.engine.fingerprints(c)
        assertEquals(mine.mine, his.theirs.single().fingerprint); assertEquals(his.mine, mine.theirs.single().fingerprint) // both phones show the same
        val k = mine.theirs.single(); assertFailsWith<IllegalStateException> { a.engine.setVerified(c, k.deviceId, "something else", true) }
        a.engine.setVerified(c, k.deviceId, his.mine, true); assertTrue(a.engine.fingerprints(c).theirs.single().verified)
        val b2 = Phone(b.phone); b2.activate(code(cli("code", b.phone, "recovery")))
        val id = a.engine.compose(c, "raaz"); a.ok(); a.ok()
        assertEquals(MessageState.PENDING, a.store.message(id)!!.state); assertTrue(a.store.chat(c)!!.let { it.hold && it.securityNotice })
        b2.engine.sync(); assertEquals(emptyList(), b2.texts(c)) // nothing reached the new phone
        a.engine.acceptNewKeys(c); a.ok(); b2.engine.sync(); assertEquals(listOf("raaz"), b2.texts(c))
        assertFalse(a.engine.fingerprints(c).theirs.single().verified); a.engine.compose(c, "2"); a.ok(); assertFalse(a.store.chat(c)!!.hold)
    }
    @Test fun chatSettingsClearAndKeyTopUp() = real {
        val a = person(); val b = person(); val c = a.chatWith(b); repeat(3) { a.engine.compose(c, "m$it") }; a.ok(); b.engine.sync()
        b.api.updateChat(c, pinned = true, mutedUntil = 1893456000000, clear = true); b.engine.sync()
        assertEquals(emptyList(), b.texts(c)); b.store.chat(c)!!.let { assertNotNull(it.pinnedAt); assertEquals(1893456000000, it.mutedUntil); assertEquals(0, it.unread); assertEquals("", it.lastText) }
        b.api.updateChat(c, unmute = true); b.engine.sync(); assertNull(b.store.chat(c)!!.mutedUntil)
        b.engine.topUpKeys(); assertEquals(50, b.api.oneTimeKeysLeft())
    }
}
