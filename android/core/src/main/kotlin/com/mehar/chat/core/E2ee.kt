package com.mehar.chat.core

/** Public key material. Opaque to everything except the encryption adapter. */
class PublicKeyData(val slot: String, val keyId: String, val data: ByteArray)
class PublicKeys(val reusable: List<PublicKeyData> = emptyList(), val oneTime: List<PublicKeyData> = emptyList())
/** [verified]: the person compared fingerprints for exactly this key. Local knowledge only; the server never learns it. */
class RemoteDevice(val deviceId: String, val userId: String, val suite: String, val identity: ByteArray, val verified: Boolean = false)
class RemoteBundle(val device: RemoteDevice, val keys: PublicKeys)

class NewAccount(val state: ByteArray, val identity: ByteArray, val keys: PublicKeys)
class AccountUpdate(val state: ByteArray, val keys: PublicKeys)
class Sealed(val session: ByteArray, val type: Int, val ciphertext: ByteArray)
/** [account] is non-null when a one-time key was used up. [sessions] replaces the whole list for that device, newest first. */
class Opened(val plaintext: ByteArray, val sessions: List<ByteArray>, val account: ByteArray?)

class UntrustedKey(message: String) : Exception(message)
class CannotDecrypt(message: String) : Exception(message)

/**
 * The only door to cryptography. MEHAR CHAT contains no cryptographic code of its own: an approved, maintained
 * library is plugged in behind this interface, in its own Gradle module, so it can be replaced without touching the app.
 *
 * Functions take the current state and return the next one. They store nothing: the engine saves the new state and the
 * message in ONE database transaction, so a crash can never leave them out of step.
 */
interface E2ee {
    val suite: String
    fun createAccount(oneTimeKeys: Int): NewAccount
    /** Returns every key not yet confirmed as uploaded, making new ones only if there are too few. */
    fun moreKeys(account: ByteArray, oneTimeKeys: Int, rotateReusable: Boolean): AccountUpdate
    /** The server has confirmed the upload of the keys returned last. */
    fun markPublished(account: ByteArray): ByteArray
    /** Checks every signature in the bundle. @throws UntrustedKey if any is wrong. */
    fun startSession(account: ByteArray, bundle: RemoteBundle): ByteArray
    fun encrypt(session: ByteArray, plaintext: ByteArray): Sealed
    /** @throws CannotDecrypt or [UntrustedKey] */
    fun decrypt(account: ByteArray, sessions: List<ByteArray>, sender: RemoteDevice, type: Int, ciphertext: ByteArray): Opened
    /** Text two people compare in person or on a call. */
    fun fingerprint(identity: ByteArray): String
}

/** For builds without an encryption library. It refuses to work: there is no plaintext fallback. */
object EncryptionNotApproved : E2ee {
    override val suite = "none"
    private fun no(): Nothing = throw IllegalStateException("This build has no encryption library")
    override fun createAccount(oneTimeKeys: Int) = no()
    override fun moreKeys(account: ByteArray, oneTimeKeys: Int, rotateReusable: Boolean) = no()
    override fun markPublished(account: ByteArray) = no()
    override fun startSession(account: ByteArray, bundle: RemoteBundle) = no()
    override fun encrypt(session: ByteArray, plaintext: ByteArray) = no()
    override fun decrypt(account: ByteArray, sessions: List<ByteArray>, sender: RemoteDevice, type: Int, ciphertext: ByteArray) = no()
    override fun fingerprint(identity: ByteArray) = no()
}
