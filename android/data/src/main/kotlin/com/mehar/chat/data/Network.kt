package com.mehar.chat.data

import com.mehar.chat.core.*
import io.socket.client.IO
import io.socket.client.Socket
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** No logging interceptor on purpose: requests hold tokens and ciphertext. */
class OkHttpPort(private val baseUrl: String) : HttpPort {
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS).build()
    override suspend fun call(method: String, path: String, bearer: String?, json: String?): HttpReply = suspendCancellableCoroutine { cont ->
        val body = json?.toRequestBody(JSON) ?: if (method == "POST" || method == "PUT" || method == "PATCH") ByteArray(0).toRequestBody() else null
        val call = client.newCall(Request.Builder().url(baseUrl + path).method(method, body).apply { bearer?.let { header("Authorization", "Bearer $it") } }.build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                val r = try { response.use { HttpReply(it.code, it.body?.string().orEmpty()) } } catch (e: IOException) { if (cont.isActive) cont.resumeWithException(e); return }
                if (cont.isActive) cont.resume(r)
            }
        })
    }
    /** Photos. Returns the status and the body. */
    suspend fun bytes(method: String, path: String, bearer: String, mime: String? = null, data: ByteArray? = null): Pair<Int, ByteArray> = withContext(Dispatchers.IO) {
        client.newCall(Request.Builder().url(baseUrl + path).method(method, data?.toRequestBody(mime?.toMediaType())).header("Authorization", "Bearer $bearer").build())
            .execute().use { it.code to (it.body?.bytes() ?: ByteArray(0)) }
    }
    suspend fun send(method: String, path: String, bearer: String, body: RequestBody, headers: Map<String, String>): Pair<Int, Unit> = withContext(Dispatchers.IO) {
        slow.newCall(Request.Builder().url(baseUrl + path).method(method, body).header("Authorization", "Bearer $bearer").apply { headers.forEach { (k, v) -> header(k, v) } }.build()).cancellable { it.code to Unit }
    }
    /** [read] gets the status, the length that follows (or -1) and the bytes. */
    suspend fun download(path: String, bearer: String, from: Long, read: suspend (Int, Long, java.io.InputStream) -> Unit): Pair<Int, Unit> = withContext(Dispatchers.IO) {
        slow.newCall(Request.Builder().url(baseUrl + path).header("Authorization", "Bearer $bearer").apply { if (from > 0) header("Range", "bytes=$from-") }.build()).cancellable { r ->
            if (r.isSuccessful || r.code == 416) read(r.code, r.body?.contentLength() ?: -1, r.body!!.byteStream()); r.code to Unit
        }
    }
    private val slow = client.newBuilder().writeTimeout(60, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private suspend fun <T> Call.cancellable(use: suspend (Response) -> T): T {
        val watch = currentCoroutineContext()[Job]?.invokeOnCompletion { cancel() }
        try { return execute().use { use(it) } } finally { watch?.dispose() }
    }
    private companion object { val JSON = "application/json".toMediaType() }
}

sealed interface Live {
    data class Event(val type: String, val data: JsonObject) : Live
    data object Connected : Live
    data object SignedOutByServer : Live
}

/** The live connection. Runs only while the app is on screen; in the background FCM takes over. */
class LiveSocket(private val baseUrl: String, private val api: Api, private val creds: CredentialStore, private val isFront: () -> Boolean = { true }) {
    @Volatile private var socket: Socket? = null
    val connected get() = socket?.connected() == true

    /** Stays connected until cancelled. */
    suspend fun run(onLive: suspend (Live) -> Unit) {
        var attempt = 0
        while (currentCoroutineContext().isActive) {
            val c = creds.load() ?: return
            val inbox = Channel<Any>(Channel.UNLIMITED); drop = { inbox.trySend(Closed(false)) }
            val s = IO.socket(baseUrl, IO.Options().apply { forceNew = true; reconnection = false; transports = arrayOf("websocket"); auth = mapOf("token" to c.accessToken, "front" to isFront().toString()) })
            s.on("ready") { inbox.trySend(Live.Connected) }
            s.on(Socket.EVENT_CONNECT_ERROR) { a -> inbox.trySend(Closed((a.firstOrNull() as? JSONObject)?.optString("message") == "unauthorized")) }
            s.on(Socket.EVENT_DISCONNECT) { inbox.trySend(Closed(false)) }
            s.on("token_expired") { inbox.trySend(Closed(true)) }
            for (e in EVENTS) s.on(e) { a -> (a.firstOrNull() as? JSONObject)?.let { inbox.trySend(Live.Event(e, Json.parseToJsonElement(it.toString()).jsonObject)) } }
            var renew = false
            try {
                s.connect(); socket = s
                for (x in inbox) { if (x is Closed) { renew = x.renew; break }; if (x is Live.Connected) { attempt = 0; wake.tryReceive(); front(isFront()) }; onLive(x as Live) }
            } finally { socket = null; s.off(); s.disconnect() }
            try {
                if (renew) { api.renew(c.accessToken); if (attempt++ > 2) pause(backoff(attempt)) } else pause(backoff(attempt++))
            } catch (e: SignedOut) { onLive(Live.SignedOutByServer); return } catch (e: IOException) { pause(backoff(attempt++)) } catch (e: ApiException) { pause(backoff(attempt++)) }
        }
    }

    @Volatile private var drop: (() -> Unit)? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private suspend fun pause(ms: Long) { withTimeoutOrNull(ms) { wake.receive() } }
    /** The network changed: the old connection is dead even if nobody has noticed yet. */
    fun reconnect() { drop?.invoke(); wake.trySend(Unit) }
    /** Tells the server whether the app is on the screen, which is what others see as "online". */
    fun front(on: Boolean) { socket?.emit("front", JSONObject().put("on", on)) }

    /** Best effort: a lost typing signal does not matter. */
    fun typing(chatId: String, on: Boolean, audio: Boolean = false) { socket?.emit(if (on) "typing_start" else "typing_stop", JSONObject().put("conversationId", chatId).put("what", if (audio) "audio" else "text")) }

    private class Closed(val renew: Boolean)
    private companion object { val EVENTS = listOf("receive_message", "message_delivered", "message_read", "message_played", "message_deleted", "conversation_update", "devices_changed", "typing_start", "typing_stop", "user_online", "user_offline", "code_requested") }
}
