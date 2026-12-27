package com.mehar.chat.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Small REST client for the admin modules. No extra deps — HttpURLConnection + org.json.
 *   - Backup  : meharbackup.duckdns.org  (verifies the Firebase ID token directly; owner = admin email)
 *   - Monitor : meharmonitor.duckdns.org (exchange Firebase ID token -> access token, then read devices/activity)
 * Both backends must trust the mehar-enterprise Firebase project (see deploy notes).
 */
object EnterpriseApi {
    private const val BACKUP = "https://meharbackup.duckdns.org"
    private const val MONITOR = "https://meharmonitor.duckdns.org"
    const val VAULT_URL = "$BACKUP/"

    data class Account(val uid: String, val email: String, val items: Int, val bytes: Long, val last: Long, val enabled: Boolean)
    data class Device(
        val id: String, val name: String, val email: String, val model: String, val android: String,
        val online: Boolean, val lastSeen: String, val battery: Int?, val charging: Boolean,
        val lat: Double?, val lng: Double?, val locationOn: Boolean)
    data class Activity(val device: String, val type: String, val detail: String, val at: String)

    private fun req(method: String, url: String, bearer: String?, body: String?): Pair<Int, String> {
        val c = (URL(url).openConnection() as HttpURLConnection)
        c.requestMethod = method
        c.connectTimeout = 15000; c.readTimeout = 20000
        bearer?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toByteArray()) } }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        c.disconnect()
        return code to text
    }

    // ---- Backup ----
    suspend fun backupAccounts(idToken: String): List<Account> = withContext(Dispatchers.IO) {
        val (code, text) = req("GET", "$BACKUP/api/accounts", idToken, null)
        if (code !in 200..299) throw ApiError(code, text)
        val arr = JSONObject(text).optJSONArray("accounts") ?: JSONArray()
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Account(o.optString("uid"), o.optString("email"), o.optInt("n"), o.optLong("bytes"), o.optLong("last"), o.optBoolean("enabled", true))
        }
    }
    suspend fun backupSetEnabled(idToken: String, uid: String, on: Boolean) = withContext(Dispatchers.IO) {
        val (code, text) = req("POST", "$BACKUP/api/setenabled", idToken, JSONObject().put("uid", uid).put("enabled", on).toString())
        if (code !in 200..299) throw ApiError(code, text)
    }

    // ---- Monitor ----
    suspend fun monitorAccess(idToken: String): String = withContext(Dispatchers.IO) {
        val (code, text) = req("POST", "$MONITOR/v1/auth/firebase", null, JSONObject().put("idToken", idToken).put("model", "admin-app").toString())
        if (code !in 200..299) throw ApiError(code, text)
        val o = JSONObject(text)
        o.optString("access").ifEmpty { o.optString("accessToken") }
    }
    suspend fun monitorDevices(access: String): List<Device> = withContext(Dispatchers.IO) {
        val (code, text) = req("GET", "$MONITOR/v1/devices", access, null)
        if (code !in 200..299) throw ApiError(code, text)
        val arr = JSONArray(text)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Device(o.optString("id"), o.optString("name"), o.optString("email"), o.optString("model"), o.optString("android"),
                o.optBoolean("online", false), o.optString("lastSeen"),
                if (o.isNull("battery")) null else o.optInt("battery"), o.optBoolean("charging", false),
                if (o.isNull("lat")) null else o.optDouble("lat"), if (o.isNull("lng")) null else o.optDouble("lng"),
                o.optBoolean("locationOn", false))
        }
    }
    suspend fun monitorActivity(access: String): List<Activity> = withContext(Dispatchers.IO) {
        val (code, text) = req("GET", "$MONITOR/v1/activity?limit=50", access, null)
        if (code !in 200..299) throw ApiError(code, text)
        val arr = JSONArray(text)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Activity(o.optString("deviceName"), o.optString("type"), o.optString("detail"), o.optString("at"))
        }
    }

    class ApiError(val code: Int, val bodyText: String) : Exception("HTTP $code") {
        fun friendly(): String = when (code) {
            401, 403 -> "Not authorized. Make sure this backend trusts the mehar-enterprise project and you signed in as admin."
            else -> "Server error ($code)."
        }
    }
}
