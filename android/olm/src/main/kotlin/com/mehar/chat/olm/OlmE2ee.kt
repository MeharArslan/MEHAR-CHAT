package com.mehar.chat.olm

import com.mehar.chat.core.*
import java.nio.ByteBuffer

/** The native side: official vodozemac behind one function. See android/olm/native. */
internal object OlmNative {
    init { System.loadLibrary("mehar_olm") }
    @JvmStatic external fun call(op: Int, input: ByteArray): ByteArray?

    fun run(op: Int, vararg parts: ByteArray): List<ByteArray> {
        val b = ByteBuffer.allocate(parts.sumOf { it.size + 4 }); parts.forEach { b.putInt(it.size).put(it) }
        val input = b.array()
        val r = try { call(op, input) } finally { input.fill(0) }
        checkNotNull(r) { "native call failed" }
        if (r[0].toInt() != 0) {
            val why = String(r, 1, r.size - 1)
            throw when (r[0].toInt()) { 1 -> UntrustedKey(why); 2 -> CannotDecrypt(why); else -> IllegalStateException("olm: $why") }
        }
        val o = ByteBuffer.wrap(r, 1, r.size - 1); val out = ArrayList<ByteArray>()
        while (o.hasRemaining()) out += ByteArray(o.getInt()).also { o.get(it) }
        r.fill(0)
        return out
    }
}

/**
 * Authenticated one-to-one sessions with **Matrix Olm**, implemented by vodozemac.
 * This is not the Signal Protocol and it is not post-quantum. Megolm (groups) is not used.
 */
class OlmE2ee : E2ee {
    override val suite = "olm-v1"
    /** Version and checksum of the vodozemac source that was really compiled in. */
    val version: String get() = String(OlmNative.run(VERSION).single())

    override fun createAccount(oneTimeKeys: Int): NewAccount { val r = OlmNative.run(NEW, int(oneTimeKeys)); return NewAccount(r[0], r[1], keys(r.drop(2))) }
    override fun moreKeys(account: ByteArray, oneTimeKeys: Int, rotateReusable: Boolean): AccountUpdate { val r = OlmNative.run(MORE, account, int(oneTimeKeys), flag(rotateReusable)); return AccountUpdate(r[0], keys(r.drop(1))) }
    override fun markPublished(account: ByteArray) = OlmNative.run(PUBLISHED, account).single()
    override fun startSession(account: ByteArray, bundle: RemoteBundle): ByteArray {
        val once = bundle.keys.oneTime.firstOrNull { it.slot == ONE_TIME }
        val k = once ?: bundle.keys.reusable.firstOrNull { it.slot == FALLBACK } ?: throw UntrustedKey("no usable key")
        return OlmNative.run(START, account, bundle.device.identity, flag(once == null), k.data).single()
    }
    override fun encrypt(session: ByteArray, plaintext: ByteArray): Sealed { val r = OlmNative.run(ENCRYPT, session, plaintext); return Sealed(r[0], r[1][0].toInt(), r[2]) }
    override fun decrypt(account: ByteArray, sessions: List<ByteArray>, sender: RemoteDevice, type: Int, ciphertext: ByteArray): Opened {
        if (type !in 0..1) throw CannotDecrypt("unknown message type")
        val r = OlmNative.run(DECRYPT, account, sender.identity, byteArrayOf(type.toByte()), ciphertext, *sessions.toTypedArray())
        return Opened(r[1], r.drop(2), r[0].takeIf { it.isNotEmpty() })
    }
    override fun fingerprint(identity: ByteArray) = String(OlmNative.run(FINGERPRINT, identity).single())

    private fun keys(r: List<ByteArray>): PublicKeys {
        val reusable = ByteBuffer.wrap(r[0]).getInt()
        val all = r.drop(1).chunked(2).mapIndexed { i, (id, data) -> PublicKeyData(if (i < reusable) FALLBACK else ONE_TIME, String(id), data) }
        return PublicKeys(all.take(reusable), all.drop(reusable))
    }
    private fun int(n: Int) = ByteBuffer.allocate(4).putInt(n).array()
    private fun flag(b: Boolean) = byteArrayOf(if (b) 1 else 0)
    private companion object {
        const val VERSION = 0; const val NEW = 1; const val MORE = 2; const val PUBLISHED = 3; const val START = 4; const val ENCRYPT = 5; const val DECRYPT = 6; const val FINGERPRINT = 7
        const val ONE_TIME = "one-time"; const val FALLBACK = "fallback"
    }
}
