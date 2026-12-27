package com.mehar.monitor.data

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit

val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

@Serializable data class User(val id: String, val name: String, val email: String, val retentionDays: Int = 30)
@Serializable data class LoginReply(val access: String, val refresh: String, val user: User, val recoveryCode: String? = null)
@Serializable data class Tokens(val access: String, val refresh: String)
@Serializable data class Perm(val granted: Boolean = false, val allowed: Boolean = false) { val on get() = granted && allowed }
@Serializable data class OpenSession(val id: String, val kind: String, val state: String, val since: String)
@Serializable data class Device(
    val id: String, val name: String, val email: String = "", val model: String = "", val android: String = "", val locationOn: Boolean = true, val locationIntervalS: Int = 300, val lowBattery: Int = 20,
    val linkedAt: String = "", val online: Boolean = false, val lastSeen: String? = null, val lastSync: String? = null, val service: String = "off", val network: String = "unknown",
    val battery: Int? = null, val charging: Boolean? = null, val batteryTemp: Float? = null, val batteryHealth: String? = null, val batteryAt: String? = null,
    val lat: Double? = null, val lng: Double? = null, val accuracy: Float? = null, val locationAt: String? = null,
    val permissions: Map<String, Perm> = emptyMap(), val session: OpenSession? = null,
) {
    fun can(what: String) = permissions[what]?.on == true
    /** A place older than three update periods (at least 10 minutes) is never called live. */
    val locationIsFresh get() = online && locationAt != null && System.currentTimeMillis() - millis(locationAt) < maxOf(600_000L, locationIntervalS * 3_000L)
}
@Serializable data class SelfInfo(val id: String, val name: String, val parentName: String, val parentEmail: String = "", val history: List<PastSession> = emptyList())
@Serializable data class PastSession(val id: String = "", val deviceId: String = "", val deviceName: String = "", val kind: String, val state: String, val requestedAt: String, val liveAt: String? = null, val endedAt: String? = null, val endedBy: String? = null, val reason: String? = null) {
    val seconds get() = if (liveAt != null && endedAt != null) (millis(endedAt) - millis(liveAt)) / 1000 else 0
}
@Serializable data class Happening(val id: Long, val deviceId: String? = null, val deviceName: String = "", val type: String, val detail: String = "", val at: String)
@Serializable data class Notice(val id: Long, val deviceId: String? = null, val type: String, val title: String, val body: String = "", val readAt: String? = null, val at: String)
@Serializable data class NoticePage(val unread: Int = 0, val items: List<Notice> = emptyList())
@Serializable data class Place(val lat: Double, val lng: Double, val accuracy: Float? = null, val at: String)
@Serializable data class Charge(val level: Int, val charging: Boolean, val temp: Float? = null, val at: String)
@Serializable data class Geofence(val id: String, val name: String, val lat: Double, val lng: Double, val radiusM: Int, val onEnter: Boolean = true, val onLeave: Boolean = true)
@Serializable data class GeofenceBody(val name: String, val lat: Double, val lng: Double, val radiusM: Int)
@Serializable data class UsageItem(@SerialName("package") val pkg: String = "", val label: String = "", val seconds: Long = 0)
@Serializable data class Usage(val items: List<UsageItem> = emptyList(), val at: String? = null)
@Serializable data class DeviceLoginReply(val access: String, val refresh: String, val deviceId: String, val parentName: String)
@Serializable data class FirebaseBody(val idToken: String, val model: String = "", val android: String = "", val installId: String = "")
@Serializable data class FirebaseReply(val access: String, val refresh: String, val role: String = "", val user: User? = null, val deviceId: String? = null, val parentName: String? = null)
@Serializable data class LoginRow(val id: String, val since: String, val lastUsed: String, val label: String = "", val current: Boolean = false)
@Serializable data class SecurityRow(val type: String, val ip: String? = null, val detail: String = "", val at: String)
@Serializable data class RecoveryReply(val recoveryCode: String)
@Serializable data class IdReply(val id: String)
@Serializable class Ok

@Serializable data class RegisterBody(val name: String, val email: String, val password: String, val label: String)
@Serializable data class LoginBody(val email: String, val password: String, val label: String)
@Serializable data class RecoverBody(val email: String, val recoveryCode: String, val password: String)
@Serializable data class PasswordBody(val password: String)
@Serializable data class ChangePasswordBody(val password: String, val newPassword: String)
@Serializable data class CreateDeviceBody(val name: String, val email: String, val password: String)
@Serializable data class DeviceLoginBody(val email: String, val password: String, val model: String = "", val android: String = "", val installId: String = "")
@Serializable data class DevicePasswordBody(val password: String)
@Serializable data class MePatch(val name: String? = null, val retentionDays: Int? = null)
@Serializable data class DevicePatch(val name: String? = null, val locationOn: Boolean? = null, val locationIntervalS: Int? = null, val lowBattery: Int? = null)
@Serializable data class MediaBody(val deviceId: String, val sessionId: String, val kind: String, val fileName: String, val bytes: Long, val durationMs: Long)
@Serializable data class PlacesBody(val items: JsonArray)

interface Api {
    @POST("v1/auth/register") suspend fun register(@Body b: RegisterBody): LoginReply
    @POST("v1/auth/login") suspend fun login(@Body b: LoginBody): LoginReply
    @POST("v1/auth/recover") suspend fun recover(@Body b: RecoverBody): RecoveryReply
    @POST("v1/auth/logout") suspend fun logout(): Ok
    @POST("v1/auth/password") suspend fun changePassword(@Body b: ChangePasswordBody): Ok
    @POST("v1/me/recovery-code") suspend fun newRecoveryCode(@Body b: PasswordBody): RecoveryReply
    @POST("v1/me/delete") suspend fun deleteAccount(@Body b: PasswordBody): Ok
    @GET("v1/me") suspend fun me(): User
    @PATCH("v1/me") suspend fun patchMe(@Body b: MePatch): User
    @GET("v1/auth/sessions") suspend fun logins(): List<LoginRow>
    @DELETE("v1/auth/sessions/{id}") suspend fun endLogin(@Path("id") id: String): Ok
    @GET("v1/security-events") suspend fun securityEvents(): List<SecurityRow>
    @POST("v1/devices") suspend fun createDevice(@Body b: CreateDeviceBody): Device
    @POST("v1/auth/device-login") suspend fun deviceLogin(@Body b: DeviceLoginBody): DeviceLoginReply
    @POST("v1/auth/firebase") suspend fun firebaseLogin(@Body b: FirebaseBody): FirebaseReply
    @POST("v1/devices/{id}/password") suspend fun setDevicePassword(@Path("id") id: String, @Body b: DevicePasswordBody): Ok
    @GET("v1/devices") suspend fun devices(): List<Device>
    @PATCH("v1/devices/{id}") suspend fun patchDevice(@Path("id") id: String, @Body b: DevicePatch): Device
    @DELETE("v1/devices/{id}") suspend fun unlink(@Path("id") id: String): Ok
    @GET("v1/devices/{id}/locations") suspend fun places(@Path("id") id: String, @Query("limit") limit: Int = 300): List<Place>
    @GET("v1/devices/{id}/battery") suspend fun batteryHistory(@Path("id") id: String): List<Charge>
    @DELETE("v1/devices/{id}/history") suspend fun deleteHistory(@Path("id") id: String): Ok
    @GET("v1/devices/{id}/geofences") suspend fun geofences(@Path("id") id: String): List<Geofence>
    @POST("v1/devices/{id}/geofences") suspend fun addGeofence(@Path("id") id: String, @Body b: GeofenceBody): IdReply
    @DELETE("v1/geofences/{id}") suspend fun deleteGeofence(@Path("id") id: String): Ok
    @GET("v1/devices/{id}/usage") suspend fun usage(@Path("id") id: String): Usage
    @GET("v1/activity") suspend fun activity(@Query("deviceId") deviceId: String?, @Query("type") type: String?, @Query("from") from: String?, @Query("to") to: String?, @Query("before") before: Long?): List<Happening>
    @GET("v1/notifications") suspend fun notices(@Query("after") after: Long? = null): NoticePage
    @POST("v1/notifications/read") suspend fun markRead(): Ok
    @DELETE("v1/notifications") suspend fun clearNotices(): Ok
    @DELETE("v1/activity") suspend fun clearActivity(): Ok
    @GET("v1/sessions") suspend fun sessions(@Query("deviceId") deviceId: String?, @Query("kind") kind: String?): List<PastSession>
    @POST("v1/media") suspend fun addMedia(@Body b: MediaBody): IdReply
    @GET("v1/device/self") suspend fun self(): SelfInfo
    @PUT("v1/device/permissions") suspend fun putPermissions(@Body b: Map<String, Perm>): Ok
    @POST("v1/device/locations") suspend fun putPlaces(@Body b: PlacesBody): JsonObject
    @POST("v1/device/unlink") suspend fun unlinkSelf(): Ok
}

class NoServer : IOException("Set the server address first.")

/** HTTP client that adds the login and renews it when it runs out. */
class Net(private val store: Store, private val onSignedOut: () -> Unit) {
    private val plain = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()
    private val lock = Any()

    fun url(path: String) = (store.server + path).toHttpUrlOrNull()?.takeIf { it.isHttps }

    private val auth = Interceptor { chain ->
        val base = url("/") ?: throw NoServer()
        val from = chain.request()
        val target = from.url.newBuilder().scheme(base.scheme).host(base.host).port(base.port).build()
        fun with(token: String?): Request = from.newBuilder().url(target).apply { if (token != null) header("Authorization", "Bearer $token") }.build()
        val used = store.access; val reply = chain.proceed(with(used))
        if (reply.code != 401 || used == null) return@Interceptor reply
        reply.close(); chain.proceed(with(if (renew(used)) store.access else null))
    }
    val client: OkHttpClient = plain.newBuilder().addInterceptor(auth).build()
    val api: Api = Retrofit.Builder().baseUrl("https://server.invalid/").client(client).addConverterFactory(json.asConverterFactory("application/json".toMediaType())).build().create(Api::class.java)
    val sockets: OkHttpClient = plain.newBuilder().readTimeout(0, TimeUnit.SECONDS).pingInterval(25, TimeUnit.SECONDS).build()

    /** True when a usable login is stored afterwards. Only a clear "no" from the server signs the phone out. */
    fun renew(used: String?): Boolean = synchronized(lock) {
        if (store.access != used && store.access != null) return true
        val old = store.refresh ?: return false
        val target = url("/v1/auth/refresh") ?: return false
        val body = """{"refresh":"$old"}""".toRequestBody("application/json".toMediaType())
        plain.newCall(Request.Builder().url(target).post(body).build()).execute().use { r ->
            when {
                r.isSuccessful -> { val t = json.decodeFromString<Tokens>(r.body!!.string()); store.saveTokens(t.access, t.refresh); true }
                r.code == 401 -> { onSignedOut(); false }
                else -> throw IOException("The server answered ${r.code}.")
            }
        }
    }
}

class Problem(val code: String, message: String) : Exception(message)

/** Runs a call and turns every failure into one clear sentence. */
suspend fun <T> attempt(block: suspend () -> T): Result<T> = try { Result.success(block()) }
catch (e: CancellationException) { throw e }
catch (e: HttpException) {
    val o = try { json.decodeFromString<Map<String, String>>(e.response()?.errorBody()?.string().orEmpty()) } catch (_: Exception) { emptyMap() }
    Result.failure(Problem(o["code"] ?: "http_${e.code()}", o["message"] ?: "The server answered with error ${e.code()}."))
}
catch (e: NoServer) { Result.failure(Problem("no_server", e.message!!)) }
catch (e: IOException) { Result.failure(Problem("network", "Cannot reach the server. Check the internet connection.")) }
catch (e: Exception) { Result.failure(Problem("unknown", "Server answer: ${e.javaClass.simpleName}: ${e.message?.take(300)}")) }

fun millis(iso: String?): Long = try { Instant.parse(iso).toEpochMilli() } catch (_: Exception) { 0 }
