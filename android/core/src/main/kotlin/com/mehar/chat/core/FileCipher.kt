package com.mehar.chat.core

import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** What the receiver needs. It travels only inside the encrypted message. */
class FileSecret(val key: ByteArray, val iv: ByteArray, val sha256: ByteArray)

/**
 * Attachments, exactly as Matrix specifies them (encrypted attachments, v2): AES-256-CTR with a fresh key and IV per file,
 * plus the SHA-256 of the ciphertext, which is protected by the Olm message that carries it. Android's own cipher code does the work.
 * Streams, so a 100 MB video never sits in memory.
 */
object FileCipher {
    fun encrypt(from: InputStream, to: OutputStream, random: SecureRandom = SecureRandom()): FileSecret {
        val key = ByteArray(32).also(random::nextBytes)
        val iv = ByteArray(16).also { b -> val r = ByteArray(8).also(random::nextBytes); r.copyInto(b) } // low 64 bits are the block counter
        val hash = MessageDigest.getInstance("SHA-256")
        run(Cipher.ENCRYPT_MODE, key, iv, from) { hash.update(it); to.write(it) }
        return FileSecret(key, iv, hash.digest())
    }
    /** Checks the whole file before producing a single readable byte. @return false if it is not the file that was sent. */
    fun decrypt(encrypted: File, s: FileSecret, to: OutputStream): Boolean {
        if (s.key.size != 32 || s.iv.size != 16) return false
        val hash = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(64 * 1024)
        RandomAccessFile(encrypted, "r").use { f ->
            while (true) { val n = f.read(buf); if (n < 0) break; hash.update(buf, 0, n) }
            if (!MessageDigest.isEqual(hash.digest(), s.sha256)) return false
            f.seek(0) // the same open file, so it cannot be swapped between the check and the use
            val c = Cipher.getInstance("AES/CTR/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(s.key, "AES"), IvParameterSpec(s.iv)) }
            while (true) { val n = f.read(buf); if (n < 0) break; c.update(buf, 0, n)?.let(to::write) }
            c.doFinal()?.let(to::write)
        }
        return true
    }
    /** Decrypts [n] bytes in place that start at [position] of the file. The file's hash was checked when it was downloaded. */
    fun openPart(s: FileSecret, position: Long, buf: ByteArray, offset: Int, n: Int) {
        val iv = java.math.BigInteger(1, s.iv).add(java.math.BigInteger.valueOf(position / 16)).toByteArray().let { b -> ByteArray(16).also { o -> val k = minOf(16, b.size); System.arraycopy(b, b.size - k, o, 16 - k, k) } }
        val c = Cipher.getInstance("AES/CTR/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(s.key, "AES"), IvParameterSpec(iv)) }
        val skip = (position % 16).toInt(); if (skip > 0) c.update(ByteArray(skip))
        val out = c.doFinal(buf, offset, n); System.arraycopy(out, out.size - n, buf, offset, n)
    }
    private fun run(mode: Int, key: ByteArray, iv: ByteArray, from: InputStream, out: (ByteArray) -> Unit) {
        val c = Cipher.getInstance("AES/CTR/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }; val buf = ByteArray(64 * 1024)
        while (true) { val n = from.read(buf); if (n < 0) break; c.update(buf, 0, n)?.takeIf { it.isNotEmpty() }?.let(out) }
        c.doFinal()?.takeIf { it.isNotEmpty() }?.let(out)
    }
}
