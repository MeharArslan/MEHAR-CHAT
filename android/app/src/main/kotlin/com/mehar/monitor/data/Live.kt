package com.mehar.monitor.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.TimeUnit

fun JsonObject.text(k: String): String = this[k]?.jsonPrimitive?.contentOrNull.orEmpty()
fun JsonObject.flag(k: String): Boolean = text(k) == "true"

/** One WebSocket to the server that keeps itself connected while someone needs it. */
class Live(private val context: Context, private val net: Net, private val store: Store, private val scope: CoroutineScope) {
    private val _connected = MutableStateFlow(false); val connected: StateFlow<Boolean> = _connected
    private val _messages = MutableSharedFlow<JsonObject>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST); val messages: SharedFlow<JsonObject> = _messages
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val holders = HashSet<String>()
    private var job: Job? = null
    @Volatile private var ws: WebSocket? = null

    /** Several parts of the app can need the connection; it closes when the last one lets go. */
    @Synchronized fun hold(who: String) { holders += who; if (job?.isActive != true) job = scope.launch(Dispatchers.IO) { run() } }
    @Synchronized fun release(who: String) { holders -= who; if (holders.isEmpty()) { job?.cancel(); job = null; ws?.close(1000, null); ws = null; _connected.value = false } }

    fun send(type: String, fill: JsonObjectBuilder.() -> Unit = {}): Boolean = ws?.takeIf { _connected.value }?.send(buildJsonObject { put("t", type); fill() }.toString()) ?: false

    private suspend fun run() {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val watch = object : ConnectivityManager.NetworkCallback() {
            private var last: Network? = null
            override fun onAvailable(network: Network) { val moved = last != null && last != network; last = network; if (moved) ws?.cancel(); wake.trySend(Unit) }
        }
        cm.registerDefaultNetworkCallback(watch)
        try {
            var tries = 0
            while (scope.isActive && store.role.value != Role.NONE) {
                val started = System.currentTimeMillis(); val code = connectOnce()
                if (code == 401 || code == 4401) { try { if (!net.renew(store.access)) return } catch (_: IOException) {} }
                tries = if (System.currentTimeMillis() - started > 60_000) 0 else tries + 1
                val pause = minOf(60, 1 shl minOf(tries, 6)) * 1000L + (0..700).random()
                withTimeoutOrNull(pause) { wake.receive() }
            }
        } finally { cm.unregisterNetworkCallback(watch); ws?.cancel(); ws = null; _connected.value = false }
    }

    private suspend fun connectOnce(): Int {
        val url = net.url("/v1/ws") ?: return 0; val done = Channel<Int>(Channel.CONFLATED)
        val socket = net.sockets.newWebSocket(Request.Builder().url(url).header("Authorization", "Bearer ${store.access}").build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { ws = webSocket; _connected.value = true; while (wake.tryReceive().isSuccess) Unit; _messages.tryEmit(buildJsonObject { put("t", "connected") }) }
            override fun onMessage(webSocket: WebSocket, text: String) { try { _messages.tryEmit(json.parseToJsonElement(text).jsonObject) } catch (_: Exception) {} }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { _connected.value = false; done.trySend(code) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { _connected.value = false; done.trySend(response?.code ?: 0) }
        })
        try { return done.receive() } finally { socket.cancel() }
    }
}
