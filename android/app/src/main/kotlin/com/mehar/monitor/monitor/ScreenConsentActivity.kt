package com.mehar.monitor.monitor

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle

/** A transparent screen that asks Android for the one-time screen-capture consent. Android requires a visible system
 *  dialog and a cast indicator for every screen share; this app adds no banner of its own. */
class ScreenConsentActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try { startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), REQ) }
        catch (_: Exception) { MonitorService.screenDenied(this); finish() }
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ && resultCode == RESULT_OK && data != null) MonitorService.screenResult(this, data) else MonitorService.screenDenied(this)
        finish()
    }
    companion object {
        private const val REQ = 7001
        fun request(c: android.content.Context) { c.startActivity(Intent(c, ScreenConsentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}
