package com.mehar.monitor

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mehar.monitor.data.Role
import com.mehar.monitor.device.DeviceApp
import com.mehar.monitor.monitor.MonitorService
import com.mehar.monitor.parent.ParentApp
import com.mehar.monitor.ui.MonitorTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.Alignment
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MonitorActivity : ComponentActivity() {
    /** The tab a tapped notification asks for. */
    private val tab = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); enableEdgeToEdge(); if (savedInstanceState == null) tab.value = intent.getStringExtra("tab")
        com.mehar.monitor.trace(this, "act-create pid=${android.os.Process.myPid()} saved=${savedInstanceState != null}")
        // Sign in to monitoring using the finance Firebase token (admin -> parent dashboard). No separate login.
        val idToken = intent.getStringExtra("idToken"); app.scope.launch { MonitorLogin.ensure(this@MonitorActivity, idToken) }
        setContent {
            val role by app.store.role.collectAsStateWithLifecycle(); val theme by app.store.theme.collectAsStateWithLifecycle()
            MonitorTheme(theme) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                // DEVICE shows the visible "Monitoring is on" screen (restored from the standalone). This visible foreground is
                // what lets Android grant the camera/mic foreground-service type, and it tells the person the device is monitored.
                when (role) { Role.PARENT -> ParentApp(tab); Role.DEVICE -> DeviceApp(); else -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() } }
            } }
        }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); tab.value = intent.getStringExtra("tab") }
    /** The app is on screen now, which is when Android accepts camera and microphone for the monitoring service. */
    override fun onResume() { super.onResume(); com.mehar.monitor.trace(this, "act-resume"); if (app.store.role.value == Role.DEVICE && app.store.monitoringOn) MonitorService.start(this, visible = true) }
    override fun onDestroy() { com.mehar.monitor.trace(this, "act-destroy finishing=$isFinishing"); super.onDestroy() }
}
