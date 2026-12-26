package com.mehar.monitor.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import com.mehar.chat.app.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class Role { NONE, PARENT, DEVICE }

/** Small settings. Login tokens are encrypted with a key that never leaves the phone's Keystore. */
class Store(context: Context) {
    private val p = context.getSharedPreferences("monitor", Context.MODE_PRIVATE)
    private val _role = MutableStateFlow(Role.entries.getOrElse(p.getInt("role", 0)) { Role.NONE })
    val role: StateFlow<Role> = _role
    private val _theme = MutableStateFlow(p.getInt("theme", 0))
    /** 0 = same as the phone, 1 = light, 2 = dark. */
    val theme: StateFlow<Int> = _theme

    var server: String
        get() = p.getString("server", null) ?: BuildConfig.SERVER
        set(v) = p.edit { putString("server", v.trim().trimEnd('/')) }
    val installId: String get() = p.getString("install", null) ?: UUID.randomUUID().toString().also { v -> p.edit { putString("install", v) } }
    var name: String get() = p.getString("name", "").orEmpty(); set(v) = p.edit { putString("name", v) }
    var email: String get() = p.getString("email", "").orEmpty(); set(v) = p.edit { putString("email", v) }

    // Monitored phone: what its user lets the parent use, and whether monitoring is switched on.
    fun allowed(what: String) = p.getBoolean("allow_$what", false)
    fun allow(what: String, on: Boolean) = p.edit { putBoolean("allow_$what", on) }
    var monitoringOn: Boolean get() = p.getBoolean("on", false); set(v) = p.edit { putBoolean("on", v) }
    var locationOn: Boolean get() = p.getBoolean("loc_on", true); set(v) = p.edit { putBoolean("loc_on", v) }
    var locationIntervalS: Int get() = p.getInt("loc_s", 300); set(v) = p.edit { putInt("loc_s", v) }
    var lastNotified: Long get() = p.getLong("notified", 0); set(v) = p.edit { putLong("notified", v) }

    fun setTheme(v: Int) { p.edit { putInt("theme", v) }; _theme.value = v }

    val access: String? get() = open("access")
    val refresh: String? get() = open("refresh")
    @Synchronized fun saveTokens(access: String, refresh: String) = p.edit(commit = true) { putString("access", seal(access)); putString("refresh", seal(refresh)) }

    fun signIn(role: Role, access: String, refresh: String, name: String, email: String = "") {
        saveTokens(access, refresh); this.name = name; this.email = email
        p.edit(commit = true) { putInt("role", role.ordinal) }; _role.value = role
    }
    fun signOut() {
        p.edit(commit = true) { listOf("role", "access", "refresh", "name", "email", "on", "allow_camera", "allow_microphone", "allow_location", "notified").forEach { remove(it) } }
        _role.value = Role.NONE
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()); generateKey()
        }
    }
    private fun seal(v: String): String { val c = Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, key()) }; return Base64.encodeToString(c.iv + c.doFinal(v.toByteArray()), Base64.NO_WRAP) }
    private fun open(k: String): String? = try {
        p.getString(k, null)?.let { val b = Base64.decode(it, Base64.NO_WRAP); val c = Cipher.getInstance(MODE).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }; String(c.doFinal(b, 12, b.size - 12)) }
    } catch (_: Exception) { null }

    private companion object { const val ALIAS = "monitor_tokens"; const val MODE = "AES/GCM/NoPadding" }
}
