package com.mehar.chat.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.mehar.chat.core.CredentialStore
import com.mehar.chat.core.Credentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Protects key material on the phone with the platform's own AES-GCM.
 * A random data key is wrapped by a key that never leaves the Android Keystore, so message handling stays fast on slow phones.
 */
class SecretBox(context: Context) {
    private val prefs = context.getSharedPreferences("mehar_chat_box", Context.MODE_PRIVATE)
    private val key: SecretKey by lazy {
        synchronized(LOCK) {
            val saved = prefs.getString("k", null)
            if (saved != null) SecretKeySpec(run(Cipher.DECRYPT_MODE, master(), Base64.decode(saved, Base64.NO_WRAP)), "AES")
            else {
                val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
                check(prefs.edit().putString("k", Base64.encodeToString(run(Cipher.ENCRYPT_MODE, master(), raw), Base64.NO_WRAP)).commit())
                SecretKeySpec(raw, "AES")
            }
        }
    }
    fun seal(plain: ByteArray) = run(Cipher.ENCRYPT_MODE, key, plain)
    fun open(sealed: ByteArray) = run(Cipher.DECRYPT_MODE, key, sealed)

    private fun run(mode: Int, k: SecretKey, data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        return if (mode == Cipher.ENCRYPT_MODE) { c.init(mode, k); c.iv + c.doFinal(data) }
        else { c.init(mode, k, GCMParameterSpec(128, data, 0, 12)); c.doFinal(data, 12, data.size - 12) }
    }
    private fun master(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }
    }
    private companion object { const val ALIAS = "mehar_chat_master"; val LOCK = Any() }
}

class SecureCredentials(context: Context, private val box: SecretBox) : CredentialStore {
    private val prefs = context.getSharedPreferences("mehar_chat_login", Context.MODE_PRIVATE)
    private val lock = Mutex(); private var cached: Credentials? = null; private var loaded = false

    override suspend fun load(): Credentials? = lock.withLock {
        if (!loaded) withContext(Dispatchers.IO) {
            cached = prefs.getString("c", null)?.let { s ->
                val o = JSONObject(String(box.open(Base64.decode(s, Base64.NO_WRAP)), Charsets.UTF_8))
                Credentials(o.getString("u"), o.getString("d"), o.getString("s"), o.getString("p"), o.getString("a"), o.getString("r"))
            }
            loaded = true
        }
        cached
    }
    override suspend fun save(c: Credentials?) = lock.withLock {
        withContext(Dispatchers.IO) {
            val text = c?.let { JSONObject().put("u", it.userId).put("d", it.deviceId).put("s", it.deviceSecret).put("p", it.phone).put("a", it.accessToken).put("r", it.refreshToken).toString() }
            // commit, not apply: a rotated token must be on disk before it is used
            check(prefs.edit().putString("c", text?.let { Base64.encodeToString(box.seal(it.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP) }).commit())
        }
        cached = c; loaded = true
    }
}
