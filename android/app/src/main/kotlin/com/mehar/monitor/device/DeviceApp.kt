@file:OptIn(ExperimentalMaterial3Api::class)
package com.mehar.monitor.device

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.mehar.monitor.monitor.MonitorService
import com.mehar.monitor.monitor.hasUsageAccess
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mehar.monitor.app
import com.mehar.monitor.data.*
import com.mehar.monitor.ui.*
import kotlinx.coroutines.launch

private class Feature(val key: String, val title: String, val why: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val permissions: Array<String>)
private val features = listOf(
    Feature("camera", "Camera", "Your parent can open the front or back camera. A notification appears each time.", Icons.Rounded.Videocam, arrayOf(Manifest.permission.CAMERA)),
    Feature("microphone", "Microphone", "Your parent can listen live. A notification appears each time.", Icons.Rounded.Mic, arrayOf(Manifest.permission.RECORD_AUDIO)),
    Feature("location", "Location", "Your parent can see where this phone is and where it was.", Icons.Rounded.LocationOn, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)),
)
private fun Context.has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
private fun Context.granted(f: Feature) = f.permissions.any { has(it) }
private fun Context.openSettings() = startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

/** The monitored phone signs in with the account the parent made. No QR, no pairing code. */
@Composable fun Join(back: () -> Unit) {
    val app = LocalContext.current.app; val scope = rememberCoroutineScope()
    var server by rememberSaveable { mutableStateOf(app.store.server.removePrefix("https://")) }
    var email by rememberSaveable { mutableStateOf("") }; var pw by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }
    Form("Link this phone", back) {
        Text("Enter the server address and the account your parent made for this phone.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Field(server, { server = it }, "Server address", KeyboardType.Uri)
        Field(email, { email = it }, "Account email", KeyboardType.Email)
        Field(pw, { pw = it }, "Password", KeyboardType.Password, ime = ImeAction.Done)
        error?.let { ErrorNote(it) }
        BigButton("Link this phone", busy, server.isNotBlank() && email.isNotBlank() && pw.isNotBlank()) {
            val s = cleanServer(server); if (s == null) { error = "The server address is not right."; return@BigButton }
            app.store.server = s; busy = true; error = null
            scope.launch {
                attempt { app.net.api.deviceLogin(DeviceLoginBody(email.trim(), pw, "${Build.MANUFACTURER} ${Build.MODEL}".take(80), "Android ${Build.VERSION.RELEASE}", app.store.installId)) }
                    .onSuccess { app.store.signIn(Role.DEVICE, it.access, it.refresh, it.parentName) }.onFailure { error = it.message }
                busy = false
            }
        }
    }
}

@SuppressLint("BatteryLife")
@Composable fun DeviceApp() {
    val c = LocalContext.current; val app = c.app; val scope = rememberCoroutineScope(); val state by MonitorService.state.collectAsStateWithLifecycle(); val connected by app.live.connected.collectAsStateWithLifecycle(); val signals = LocalSignals.current
    var tick by remember { mutableIntStateOf(0) }; var on by remember { mutableStateOf(app.store.monitoringOn) }; var asking by remember { mutableStateOf<Feature?>(null) }; var unlink by remember { mutableStateOf(false) }; var help by remember { mutableStateOf<Feature?>(null) }; var self by remember { mutableStateOf<SelfInfo?>(null) }; val snack = remember { SnackbarHostState() }
    fun again() { tick++; if (app.store.monitoringOn) MonitorService.start(c, visible = true) }
    LifecycleResumeEffect(Unit) { tick++; on = app.store.monitoringOn; onPauseOrDispose { } }
    LaunchedEffect(state.session, connected, tick) { on = app.store.monitoringOn; attempt { app.net.api.self() }.onSuccess { self = it } }
    // The central permission page (Mehar Enterprise) already grants camera/mic/location before login. So when this screen opens with
    // everything already granted, turn monitoring on automatically and go live — no separate "Finish setup" step, no extra tap.
    LaunchedEffect(Unit) {
        if (!app.store.monitoringOn && features.all { c.granted(it) }) {
            features.forEach { app.store.allow(it.key, true) }
            app.store.monitoringOn = true; on = true; again()
        }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { asked ->
        val f = features.firstOrNull { f -> f.permissions.any { it in asked } }
        if (f != null) { if (c.granted(f)) app.store.allow(f.key, true) else if (!ActivityCompat.shouldShowRequestPermissionRationale(c as Activity, f.permissions[0])) help = f }
        again()
    }
    fun turn(f: Feature, want: Boolean) { if (!want) { app.store.allow(f.key, false); again() } else if (c.granted(f)) { app.store.allow(f.key, true); again() } else asking = f }
    fun setOn(want: Boolean) {
        app.store.monitoringOn = want; on = want
        if (want) { MonitorService.start(c, visible = true); if (Build.VERSION.SDK_INT >= 33 && !c.has(Manifest.permission.POST_NOTIFICATIONS)) ask.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) }
        else c.startService(Intent(c, MonitorService::class.java).setAction(MonitorService.OFF))
    }
    val quiet = remember(tick) { c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName) }
    val setup = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        features.forEach { f -> if (c.granted(f)) app.store.allow(f.key, true) }
        app.store.monitoringOn = true; on = true; again()
        if (features.any { !c.granted(it) }) scope.launch { snack.showSnackbar("Some permissions were not allowed. You can switch them on below.") }
    }
    val untouched = remember(tick) { !app.store.monitoringOn && features.none { app.store.allowed(it.key) } }
    ListPage("This phone", snack = snack) {
        if (untouched) item("setup") { Panel(color = MaterialTheme.colorScheme.primaryContainer) {
            Text("Finish setup", style = MaterialTheme.typography.titleLarge); Spacer(Modifier.height(6.dp))
            Text("Allow camera, microphone and location once. After that ${app.store.name} can open them without asking again. You see a notification and Android's green dot each time, and you can stop it."); Spacer(Modifier.height(14.dp))
            BigButton("Allow all and turn on") { setup.launch((features.flatMap { it.permissions.toList() } + if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()).toTypedArray()) }
        } }
        item("main") { Panel {
            Line(Icons.Rounded.Shield, if (on) "Monitoring is on" else "Monitoring is off", "Linked to ${app.store.name}${self?.parentEmail?.let { "\n$it" } ?: ""}", if (on) signals.good else MaterialTheme.colorScheme.outline) { Switch(on, { setOn(it) }) }
        } }
        item("h1") { Heading("What your parent can use") }
        items(features, { it.key }) { f ->
            val granted = remember(tick) { c.granted(f) }; val allowed = remember(tick) { app.store.allowed(f.key) }
            Panel {
                Line(f.icon, f.title, f.why, if (granted && allowed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline) { Switch(granted && allowed, { turn(f, it) }) }
                if (allowed && !granted) TextButton({ c.openSettings() }) { Text("Android has blocked this. Open settings") }
                if (f.key == "location" && allowed && granted && Build.VERSION.SDK_INT >= 29 && !remember(tick) { c.has(Manifest.permission.ACCESS_BACKGROUND_LOCATION) }) TextButton({ ask.launch(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) }) { Text("Also after a restart: choose \"Allow all the time\"") }
            }
        }
        item("usage") { val usage = remember(tick) { hasUsageAccess(c) }
            Panel { Line(Icons.Rounded.Apps, "App usage (screen time)", "Optional. Lets ${app.store.name} see which apps were used. Android asks for a one-time \"usage access\" permission.", if (usage) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline) { if (usage) Text("On", color = signals.good) else TextButton({ try { c.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } catch (_: Exception) { c.openSettings() } }) { Text("Turn on") } } }
        }
        if (on && !quiet) item("batt") { Panel(onClick = { try { c.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", c.packageName, null))) } catch (_: Exception) { c.openSettings() } }) { Line(Icons.Rounded.BatterySaver, "Keep the link running", "Android may pause the app to save battery. Tap to allow it to stay connected.", signals.warn) } }
        item("diag") {
            var txt by remember { mutableStateOf<String?>(null) }
            val clip = androidx.compose.ui.platform.LocalClipboardManager.current
            Panel {
                Line(Icons.Rounded.Info, "Diagnostics", "Last error and the recent lifecycle trace (for fixing camera/mic).", MaterialTheme.colorScheme.outline) {
                    TextButton({
                        val tr = java.io.File(c.filesDir, "trace.txt").let { if (it.exists()) it.readText() else "(no trace yet)" }
                        val cr = java.io.File(c.filesDir, "last_crash.txt").let { if (it.exists()) it.readText() else "(no crash)" }
                        txt = "— LIFECYCLE TRACE (newest last) —\n$tr\n\n— CRASH —\n$cr"
                    }) { Text("Show") }
                }
                txt?.let { t ->
                    Spacer(Modifier.height(8.dp))
                    Text(t, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Row {
                        TextButton({ clip.setText(androidx.compose.ui.text.AnnotatedString(t)) }) { Text("Copy") }
                        TextButton({ java.io.File(c.filesDir, "trace.txt").delete(); java.io.File(c.filesDir, "last_crash.txt").delete(); txt = null }) { Text("Clear") }
                    }
                }
            }
        }
        item("unlink") { Spacer(Modifier.height(8.dp)); OutlinedButton({ unlink = true }, Modifier.fillMaxWidth().height(50.dp), colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Remove the link") } }
    }
    asking?.let { f -> Ask("Allow ${f.title.lowercase()}?", "${f.why} Android will ask you next.", "Continue", onNo = { asking = null }) { ask.launch(f.permissions) } }
    help?.let { f -> Ask("${f.title} is blocked", "Android does not ask again. Open the app settings, tap Permissions, and allow ${f.title.lowercase()}.", "Open settings", onNo = { help = null }) { c.openSettings() } }
    if (unlink) Ask("Remove the link?", "${app.store.name} will no longer see this phone and is told that the link was removed.", "Remove", true, { unlink = false }) { scope.launch { attempt { app.net.api.unlinkSelf() }.onSuccess { app.scope.launch { app.signedOut() } }.onFailure { if ((it as? Problem)?.code == "unauthorized") app.signedOut() else snack.showSnackbar(it.message ?: "It did not work. Try again.") } } }
}
