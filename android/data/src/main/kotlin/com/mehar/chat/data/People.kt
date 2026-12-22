package com.mehar.chat.data

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.core.content.ContextCompat
import com.mehar.chat.core.normalizePhone
import java.io.ByteArrayOutputStream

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

/** Square, at most 640 px, without the original's location and camera data. */
internal fun profilePhoto(c: Context, uri: Uri): ByteArray {
    val full = if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val small = minOf(info.size.width, info.size.height); if (small > 640) d.setTargetSize(info.size.width * 640 / small, info.size.height * 640 / small)
    } else {
        val bytes = checkNotNull(c.contentResolver.openInputStream(uri)).use { it.readBytes() }
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }; android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        o.inSampleSize = maxOf(1, minOf(o.outWidth, o.outHeight) / 640); o.inJustDecodeBounds = false
        checkNotNull(android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o))
    }
    val side = minOf(full.width, full.height)
    val square = Bitmap.createBitmap(full, (full.width - side) / 2, (full.height - side) / 2, side, side)
    return ByteArrayOutputStream().also { Bitmap.createScaledBitmap(square, minOf(side, 640), minOf(side, 640), true).compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
}
