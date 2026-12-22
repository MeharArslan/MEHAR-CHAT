package com.mehar.chat.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.*
import java.io.File
import kotlin.math.*

/**
 * Map pictures from OpenStreetMap, loaded only while someone chooses a place on the map. OpenStreetMap then sees which area is looked at,
 * but not who, why, or what was sent. The person who receives a place loads nothing: the small map travels inside the encrypted message.
 */
class MapTiles(private val c: Context, version: String) {
    private val http = OkHttpClient.Builder().cache(Cache(File(c.cacheDir, "map"), 30L * 1048576)).build(); private val agent = "MeharChat/$version (private messenger; Android)"
    private val few = Semaphore(4); private val memory = android.util.LruCache<String, Bitmap>(80)

    fun ready(z: Int, x: Int, y: Int): Bitmap? = memory.get("$z/$x/$y")
    suspend fun tile(z: Int, x: Int, y: Int): Bitmap? = ready(z, x, y) ?: few.withPermit {
        withContext(Dispatchers.IO) {
            try { http.newCall(Request.Builder().url("https://tile.openstreetmap.org/$z/$x/$y.png").header("User-Agent", agent).build()).execute().use { r -> if (!r.isSuccessful) null else r.body?.bytes()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }?.also { memory.put("$z/$x/$y", it) } }
            catch (_: java.io.IOException) { null }
        }
    }
    /** The small picture for the message. Null without internet. */
    suspend fun picture(lat: Double, lng: Double, w: Int = 400, h: Int = 220, z: Int = 15): Bitmap? {
        val cx = xOf(lng, z); val cy = yOf(lat, z); val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val canvas = Canvas(out); val left = cx - w / 2; val top = cy - h / 2; var got = 0
        for (tx in floor(left / 256).toInt()..floor((left + w) / 256).toInt()) for (ty in floor(top / 256).toInt()..floor((top + h) / 256).toInt()) tile(z, tx, ty)?.let { canvas.drawBitmap(it, (tx * 256 - left).toFloat(), (ty * 256 - top).toFloat(), null); got++ }
        return out.takeIf { got > 0 }
    }
    companion object {
        fun xOf(lng: Double, z: Int) = (lng + 180) / 360 * 256 * (1 shl z)
        fun yOf(lat: Double, z: Int) = (1 - asinh(tan(Math.toRadians(lat))) / PI) / 2 * 256 * (1 shl z)
        fun lngOf(x: Double, z: Int) = (x / (256.0 * (1 shl z)) * 360 - 180).coerceIn(-180.0, 180.0)
        fun latOf(y: Double, z: Int) = Math.toDegrees(atan(sinh(PI * (1 - 2 * y / (256.0 * (1 shl z)))))).coerceIn(-85.0, 85.0)
    }
}
