package com.mehar.chat.data

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.core.content.ContextCompat
import com.mehar.chat.core.normalizePhone

/** The phone's own contact list. It is only read here; the server gets hashes of the numbers and never the names. */
class PhoneBook(private val c: Context) {
    val allowed get() = ContextCompat.checkSelfPermission(c, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** Full international number to the name saved on this phone. */
    fun read(): Map<String, String> {
        if (!allowed) return emptyMap()
        val out = LinkedHashMap<String, String>()
        c.contentResolver.query(Phone.CONTENT_URI, arrayOf(Phone.NUMBER, Phone.DISPLAY_NAME_PRIMARY), null, null, null)?.use { q ->
            while (q.moveToNext()) {
                val number = normalizePhone(q.getString(0) ?: continue) ?: continue
                out.putIfAbsent(number, q.getString(1)?.trim().orEmpty().ifEmpty { number })
            }
        }
        return out
    }
}

/** Asks for the phone's own screen lock when the app is opened. The messages' keys are protected separately. */
class AppLock(private val c: Context) {
    private val prefs = c.getSharedPreferences("mehar_chat_lock", Context.MODE_PRIVATE)
    /** Minutes away before it locks; -1 = off. */
    var after: Int get() = prefs.getInt("after", -1); set(v) = prefs.edit().putInt("after", v).apply()
    val possible get() = c.getSystemService(KeyguardManager::class.java).isDeviceSecure
    val on get() = after >= 0 && possible
    /** Set before the app itself opens another screen (photo picker, share), so that coming back does not lock. */
    @Volatile var expectReturn = false
}
