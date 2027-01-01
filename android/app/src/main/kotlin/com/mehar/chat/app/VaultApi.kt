package com.mehar.chat.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import android.util.Base64

/**
 * Read-only client for the encrypted backup vault (meharbackup.duckdns.org). The admin's Firebase
 * ID token authorizes every call; all blobs are AES-256-GCM and are decrypted ON THE PHONE with the
 * account key — the exact same scheme the web viewer uses (blob = [12-byte IV][ciphertext + tag]).
 * Owner-only endpoints: stats, list, file, key, status, accounts, delete.
 */
object VaultApi {
    private const val BASE = "https://meharbackup.duckdns.org"
    const val WEB_URL = "$BASE/"

    data class Stats(val kinds: Map<String, IntLong>, val total: Long)
    data class IntLong(val n: Int, val bytes: Long)
    data class VFile(val id: Long, val kind: String, val name: String, val size: Long, val mime: String, val date: Long, val device: String)
    data class Status(val phase: String, val done: Int, val total: Int, val pct: Int, val enabled: Boolean, val paused: Boolean, val at: Long)
    data class Account(val uid: String, val email: String, val n: Int, val bytes: Long, val last: Long)

    class ApiError(val code: Int, val bodyText: String) : Exception("HTTP $code") {
        fun friendly(): String = when (code) {
            401, 403 -> "Not authorized — sign in as the admin account."
            404 -> "Not found."
            else -> "Server error ($code)."
        }
    }

    // ---- low-level ----
    private fun open(method: String, url: String, token: String, body: String?): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 15000; c.readTimeout = 30000
        c.setRequestProperty("Authorization", "Bearer $token")
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        return c
    }

    private fun text(method: String, url: String, token: String, body: String? = null): String {
        val c = open(method, url, token, body)
        val code = c.responseCode
        val t = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        c.disconnect()
        if (code !in 200..299) throw ApiError(code, t)
        return t
    }

    private fun uq(path: String, uid: String?): String =
        if (uid.isNullOrEmpty()) "$BASE$path"
        else "$BASE$path" + (if (path.contains("?")) "&" else "?") + "uid=" + java.net.URLEncoder.encode(uid, "UTF-8")

    // ---- endpoints ----
    suspend fun stats(token: String, uid: String? = null): Stats = withContext(Dispatchers.IO) {
        val o = JSONObject(text("GET", uq("/api/stats", uid), token))
        val k = o.optJSONObject("kinds") ?: JSONObject()
        val m = HashMap<String, IntLong>()
        k.keys().forEach { key -> val kk = k.getJSONObject(key); m[key] = IntLong(kk.optInt("n"), kk.optLong("bytes")) }
        Stats(m, o.optLong("totalBytes"))
    }

    suspend fun list(token: String, kind: String, off: Int = 0, uid: String? = null): Pair<List<VFile>, Int> = withContext(Dispatchers.IO) {
        val o = JSONObject(text("GET", uq("/api/list?kind=$kind&off=$off", uid), token))
        val arr = o.optJSONArray("files") ?: JSONArray()
        val list = (0 until arr.length()).map { i ->
            val f = arr.getJSONObject(i)
            val date = if (!f.isNull("taken_at")) f.optLong("taken_at") else f.optLong("created_at")
            VFile(f.optLong("id"), f.optString("kind"), f.optString("name"), f.optLong("size"),
                f.optString("mime"), date, f.optString("device"))
        }
        list to o.optInt("next", 0)
    }

    suspend fun status(token: String): Status? = withContext(Dispatchers.IO) {
        val o = JSONObject(text("GET", "$BASE/api/status", token))
        val s = o.optJSONObject("status") ?: return@withContext null
        Status(s.optString("phase", "idle"), s.optInt("done"), s.optInt("total"), s.optInt("pct"),
            s.optBoolean("enabled", true), s.optBoolean("paused", false), o.optLong("at"))
    }

    suspend fun keyRaw(token: String, uid: String? = null): ByteArray? = withContext(Dispatchers.IO) {
        val b64 = JSONObject(text("GET", uq("/api/key", uid), token)).optString("key", "")
        if (b64.isEmpty()) null else Base64.decode(b64, Base64.DEFAULT)
    }

    /** Raw encrypted blob for one file. */
    suspend fun fileBytes(token: String, id: Long): ByteArray = withContext(Dispatchers.IO) {
        val c = open("GET", "$BASE/api/file/$id", token, null)
        val code = c.responseCode
        if (code !in 200..299) { c.disconnect(); throw ApiError(code, "") }
        val out = ByteArrayOutputStream()
        c.inputStream.use { ins -> val buf = ByteArray(64 * 1024); while (true) { val n = ins.read(buf); if (n < 0) break; out.write(buf, 0, n) } }
        c.disconnect()
        out.toByteArray()
    }

    suspend fun accounts(token: String): List<Account> = withContext(Dispatchers.IO) {
        val arr = JSONObject(text("GET", "$BASE/api/accounts", token)).optJSONArray("accounts") ?: JSONArray()
        (0 until arr.length()).map { i ->
            val a = arr.getJSONObject(i)
            Account(a.optString("uid"), a.optString("email"), a.optInt("n"), a.optLong("bytes"), a.optLong("last"))
        }
    }

    suspend fun delete(token: String, uid: String, kind: String? = null) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("uid", uid).apply { if (kind != null) put("kind", kind) }.toString()
        text("POST", "$BASE/api/delete", token, body); Unit
    }

    /** Fetch + decrypt one file to plaintext bytes. */
    suspend fun open(token: String, key: ByteArray, id: Long): ByteArray = withContext(Dispatchers.IO) {
        decrypt(key, fileBytes(token, id))
    }

    /** Decrypt a vault blob: [12-byte IV][AES-256-GCM ciphertext + 16-byte tag]. */
    fun decrypt(key: ByteArray, blob: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, blob, 0, 12))
        return cipher.doFinal(blob, 12, blob.size - 12)
    }

    /** Decrypt the newest file of a dataset kind (contacts/sms/calllog/…) and parse its JSON array.
     *  Returns an empty array only when the kind genuinely has no file; decryption/parse errors throw. */
    suspend fun dataset(token: String, key: ByteArray, kind: String, uid: String? = null): JSONArray = withContext(Dispatchers.IO) {
        val (files, _) = list(token, kind, 0, uid)
        val id = files.firstOrNull()?.id ?: return@withContext JSONArray()
        JSONArray(String(decrypt(key, fileBytes(token, id))))
    }
}
