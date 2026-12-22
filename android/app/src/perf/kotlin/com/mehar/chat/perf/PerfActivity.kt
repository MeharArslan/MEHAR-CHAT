package com.mehar.chat.perf

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.room.Room
import androidx.room.withTransaction
import com.mehar.chat.core.*
import com.mehar.chat.olm.OlmE2ee
import com.mehar.chat.data.*
import com.mehar.chat.ui.ChatItem
import com.mehar.chat.ui.MeharTheme
import com.mehar.chat.ui.MessageList
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.util.Collections
import kotlin.random.Random

/** Generated data, own database, own app ID. Measures the same queries, paging and message list that the app ships. */
class PerfActivity : ComponentActivity() {
    private val frames = Collections.synchronizedList(ArrayList<Long>())
    private val db by lazy { Room.databaseBuilder(applicationContext, ChatDatabase::class.java, "perf.db").build() }
    private var step by mutableStateOf("ready"); private var report by mutableStateOf("")
    private var chats by mutableStateOf<List<Chat>>(emptyList()); private var show by mutableStateOf(0)
    private val chatList = LazyListState(); private val messageList = LazyListState()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(); window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val h = Handler(HandlerThread("frames").apply { start() }.looper)
        window.addOnFrameMetricsAvailableListener({ _: Window, m: FrameMetrics, _: Int -> frames += m.getMetric(FrameMetrics.TOTAL_DURATION) }, h)
        if (savedInstanceState == null && intent.getBooleanExtra("auto", false)) lifecycleScope.launch { delay(500); run() }
        setContent {
            MeharTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding()) {
                        when (show) {
                            1 -> LazyColumn(Modifier.fillMaxSize(), chatList) { items(chats, { it.id }) { ChatItem(it, null) {} } }
                            2 -> { val rows = remember { Pager(PagingConfig(40, 30, false, 80, 400)) { MessagePages(db.messages(), "c0") }.flow }.collectAsLazyPagingItems(); MessageList(rows, messageList) {} }
                            else -> Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
                                Text("Performance test", style = MaterialTheme.typography.headlineSmall)
                                Text("200 chats, 200,000 generated messages. Takes a few minutes. Keep the screen on and do not touch it while it scrolls.")
                                Spacer(Modifier.height(16.dp))
                                Button({ lifecycleScope.launch { run() } }, enabled = step == "ready" || step == "done") { Text(if (step == "ready" || step == "done") "Start test" else step) }
                                Spacer(Modifier.height(16.dp)); Text(report, fontFamily = FontFamily.Monospace)
                                if (step == "done") Button({ getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("perf", report)) }) { Text("Copy result") }
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun run() {
        val out = StringBuilder("MEHAR CHAT 0.3.0 perf\n${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n")
        fun line(s: String) { out.append(s).append('\n'); report = out.toString(); android.util.Log.i("MEHAR_PERF", s) }
        step = "checking encryption"; withContext(Dispatchers.Default) { encryption() }.forEach(::line)
        val m = db.messages()
        if (withContext(Dispatchers.IO) { m.get("c199-754") } == null) { step = "creating messages"; line("fill: ${time { fill() }.first} ms") }
        step = "measuring"
        suspend fun median(name: String, n: Int = 15, f: suspend () -> Int) {
            val r = List(n) { time { f() } }; line("$name: first ${r[0].first} ms, median ${r.map { it.first }.sorted()[n / 2]} ms (${r[0].second} rows)")
        }
        median("chat list query") { chats = db.chats().watch(false).first().map { it.toCore() }; chats.size }
        median("newest page") { m.from("c0", Long.MAX_VALUE, 80).size }
        median("oldest page of 50,000") { m.older("c0", 60, 40).size }
        median("search 2 words") { m.search("\"pack*\" \"report*\"", 100).size }
        line("memory before scroll: ${memory()} MB")

        show = 1; delay(1_000); scroll("chat list", chatList, 6, 2_500f, ::line)
        show = 2; delay(1_500); scroll("messages", messageList, 60, 3_000f, ::line)
        line("scrolled to row ${messageList.firstVisibleItemIndex}, memory after: ${memory()} MB")
        show = 0; step = "done"; android.util.Log.i("MEHAR_PERF", "DONE")
    }

    /** Proves that the native library for THIS phone works: two identities, real Olm, tampering and a bad key. */
    private fun encryption(): List<String> = try {
        val e = OlmE2ee(); val a = e.createAccount(5); val b = e.createAccount(5)
        val da = RemoteDevice("a", "a", e.suite, a.identity); val db = RemoteDevice("b", "b", e.suite, b.identity)
        var out = e.startSession(a.state, RemoteBundle(db, b.keys)); var account = b.state; var inn = emptyList<ByteArray>()
        val t = System.nanoTime(); var good = 0
        repeat(500) { i ->
            val s = e.encrypt(out, "paigham $i".encodeToByteArray()); out = s.session
            val o = e.decrypt(account, inn, da, s.type, s.ciphertext); o.account?.let { account = it }; inn = o.sessions
            if (o.plaintext.decodeToString() == "paigham $i") good++
        }
        val ms = (System.nanoTime() - t) / 1e6 / 500
        val s = e.encrypt(out, "x".encodeToByteArray()); s.ciphertext[s.ciphertext.size - 1] = (s.ciphertext.last() + 1).toByte()
        val tamper = try { e.decrypt(account, inn, da, s.type, s.ciphertext); "ACCEPTED (BAD)" } catch (_: CannotDecrypt) { "refused" }
        val forged = b.identity.copyOf().also { for (i in 33 until 65) it[i] = 0 }
        val zero = try { e.startSession(a.state, RemoteBundle(RemoteDevice("b", "b", e.suite, forged), b.keys)); "ACCEPTED (BAD)" } catch (_: UntrustedKey) { "refused" }
        listOf("vodozemac ${e.version.take(30)}, ${Build.SUPPORTED_ABIS.first()}", "encrypt+decrypt: $good/500 ok, ${"%.2f".format(ms)} ms each", "changed message: $tamper, zero key: $zero")
    } catch (x: Throwable) { listOf("ENCRYPTION FAILED: ${x.javaClass.simpleName} ${x.message}") }

    private suspend fun scroll(name: String, s: LazyListState, times: Int, px: Float, line: (String) -> Unit) {
        frames.clear()
        withFrameNanosSafe { repeat(times) { s.animateScrollBy(px, androidx.compose.animation.core.tween(500, easing = androidx.compose.animation.core.LinearEasing)) } }
        delay(300)
        val f = synchronized(frames) { frames.map { it / 1e6 }.sorted() }
        if (f.isEmpty()) return line("$name: no frames recorded")
        @Suppress("DEPRECATION") val budget = 1000.0 / windowManager.defaultDisplay.refreshRate
        fun p(x: Double) = "%.1f".format(f[(f.size * x).toInt().coerceAtMost(f.size - 1)])
        line("$name scroll: ${f.size} frames, median ${p(.5)} ms, 95% ${p(.95)} ms, 99% ${p(.99)} ms, over ${"%.1f".format(budget)} ms: ${"%.1f".format(100.0 * f.count { it > budget } / f.size)}%, over 32 ms: ${"%.1f".format(100.0 * f.count { it > 32 } / f.size)}%")
    }
    /** Scroll animations need the Compose frame clock. */
    private suspend fun withFrameNanosSafe(block: suspend () -> Unit) = withContext(androidx.compose.ui.platform.AndroidUiDispatcher.Main) { block() }

    private suspend fun <T> time(f: suspend () -> T): Pair<Long, T> { val t = System.nanoTime(); val r = withContext(Dispatchers.IO) { f() }; return (System.nanoTime() - t) / 1_000_000 to r }
    private suspend fun memory(): Int = withContext(Dispatchers.Default) { Runtime.getRuntime().gc(); delay(300); val i = Debug.MemoryInfo(); Debug.getMemoryInfo(i); i.totalPss / 1024 }

    private suspend fun fill() {
        val words = "salam kal office mein milte hain order ready hai carton packing report bhej do theek shukriya meeting sham ko".split(" "); val r = Random(1); val now = System.currentTimeMillis()
        for (c in 0 until 200) {
            val size = if (c == 0) 50_000 else 754
            db.chats().save(Chat("c$c", "p$c", "Contact ${c + 1}", "salam kal milte hain", now - c * 3_600_000L, c % 2 == 0, if (c % 2 == 0) MessageState.READ else null, null, if (c % 7 == 0) c else 0, pinnedAt = if (c < 3) now else null).toRow())
            (1..size).chunked(2_000).forEach { part ->
                db.withTransaction { db.messages().insertAll(part.map { s -> MessageRow(0, "c$c-$s", "c$c", if (s % 3 == 0) "me" else "p$c", s % 3 == 0, s.toLong(), s.toLong(), now - (size - s) * 240_000L, MessageState.READ.ordinal, List(r.nextInt(2, 28)) { words[r.nextInt(words.size)] }.joinToString(" "), null, "", "", s % 50 == 0, false, false, false, null) }) }
                withContext(Dispatchers.Main) { step = "creating messages: chat ${c + 1} of 200" }
            }
        }
    }
}
