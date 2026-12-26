package com.mehar.monitor.rtc

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Saved(val uri: Uri, val name: String, val bytes: Long)

/** Puts photos and recordings in the parent's own gallery (folder "Mehar Monitor"). Nothing is uploaded. */
object MediaSaver {
    fun name(device: String, ext: String) = device.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').ifEmpty { "device" } + "_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + "." + ext

    fun photo(c: Context, b: Bitmap, name: String): Saved { val f = File(c.cacheDir, name); f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }; return try { file(c, f, name, "image/jpeg") } finally { f.delete() } }

    fun file(c: Context, from: File, name: String, mime: String): Saved {
        val size = from.length()
        if (Build.VERSION.SDK_INT < 29) {
            val to = File(c.getExternalFilesDir(null) ?: c.filesDir, name); from.copyTo(to, overwrite = true)
            return Saved(FileProvider.getUriForFile(c, c.packageName + ".files", to), name, size)
        }
        val (table, folder) = when { mime.startsWith("image") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_PICTURES; mime.startsWith("video") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MOVIES; else -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MUSIC }
        val v = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, mime); put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/Mehar Monitor"); put(MediaStore.MediaColumns.IS_PENDING, 1) }
        val r = c.contentResolver; val uri = r.insert(table, v) ?: error("The gallery is not available.")
        try { from.inputStream().use { i: InputStream -> r.openOutputStream(uri)!!.use { i.copyTo(it) } }; r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) } catch (e: Exception) { r.delete(uri, null, null); throw e }
        return Saved(uri, name, size)
    }
    fun delete(c: Context, uri: Uri) = try { c.contentResolver.delete(uri, null, null) } catch (_: Exception) { 0 }
}
