package com.mehar.chat.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File

/**
 * Remembers why the app stopped, so that a real cause can be found on a real phone.
 * Only class names, methods and line numbers are kept. The text of an exception is left out, because it could hold a message, number or code.
 */
class CrashLog(private val c: Context, private val version: String) {
    private val file = File(c.filesDir, "last-crash.txt"); private val prefs = c.getSharedPreferences("mehar_chat_crash", Context.MODE_PRIVATE)

    fun install() {
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e -> runCatching { file.writeText("CRASH on ${t.name.take(30)}\n" + frames(e)) }; next?.uncaughtException(t, e) }
        native()
    }
    /** Something went wrong but the app goes on. */
    fun survived(e: Throwable) { android.util.Log.e("MEHAR", "survived: " + e.javaClass.name); runCatching { if (!file.exists()) file.writeText("SURVIVED\n" + frames(e)) } }

    private fun frames(e: Throwable): String = buildString {
        var x: Throwable? = e; var n = 0
        while (x != null && n++ < 4) { appendLine((if (n > 1) "Caused by " else "") + x.javaClass.name); x.stackTrace.take(30).forEach { appendLine("  at ${it.className}.${it.methodName}(${it.fileName}:${it.lineNumber})") }; x = x.cause }
    }.take(12_000)

    /** Crashes inside native code and "not responding" are known only to Android itself (version 11 and newer). */
    private fun native() {
        if (Build.VERSION.SDK_INT < 30 || file.exists()) return
        runCatching {
            val last = c.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 1).firstOrNull() ?: return
            if (last.timestamp <= prefs.getLong("seen", 0)) return
            prefs.edit().putLong("seen", last.timestamp).apply()
            val kind = when (last.reason) { ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE CRASH"; ApplicationExitInfo.REASON_ANR -> "NOT RESPONDING"; else -> return }
            val head = "$kind signal ${last.status}, importance ${last.importance}, memory ${last.rss / 1024} MB"
            // For a native crash / ANR, Android keeps a tombstone (full native backtrace) reachable via the trace stream.
            // It names the exact .so and function that aborted — the only way to pinpoint a SIGABRT without adb/logcat.
            val tomb = runCatching { last.traceInputStream?.bufferedReader()?.use { it.readText() } }.getOrNull()
            file.writeText(head + (tomb?.takeIf { it.isNotBlank() }?.let { "\n\n— NATIVE TOMBSTONE —\n" + it.take(14_000) } ?: ""))
        }
    }

    val waiting: Boolean get() = file.exists()
    fun text(): String = runCatching { file.readText() }.getOrDefault("")
    fun forget() { file.delete() }
    suspend fun send(api: com.mehar.chat.core.Api) { api.crash(version, "${Build.MANUFACTURER} ${Build.MODEL}".take(80), "${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}, ${Build.SUPPORTED_ABIS.firstOrNull()})", text().take(15_000)); forget() }
}
