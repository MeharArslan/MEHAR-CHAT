package com.mehar.monitor

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/** Runs in the FINANCE (main) process. Only forwards intents to the monitoring process (:mon) — it must not
 *  touch monitoring singletons, which live only in :mon. The Firebase ID token is passed through so :mon can sign in. */
object MonitorBridge {
    const val ADMIN_EMAIL = "mehararslan094@gmail.com"

    /** A non-admin phone: start the monitored agent in :mon (it signs in and asks permissions the first time). */
    fun startAgent(context: Context, idToken: String) {
        try { ContextCompat.startForegroundService(context, Intent(context, com.mehar.monitor.monitor.MonitorService::class.java).setAction("fblogin").putExtra("idToken", idToken)) } catch (_: Exception) {}
    }

    /** The admin opens the dashboard in :mon. */
    fun open(context: Context, idToken: String) {
        try { context.startActivity(Intent(context, MonitorActivity::class.java).putExtra("idToken", idToken).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }
}
