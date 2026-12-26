package com.mehar.monitor.monitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mehar.monitor.app

/** After a restart only the link and battery come back. Android needs one tap before camera or microphone can. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) if (context.app.store.monitoringOn) MonitorService.start(context, visible = false)
    }
}
