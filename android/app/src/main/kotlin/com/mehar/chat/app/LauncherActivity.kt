package com.mehar.chat.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.mehar.chat.ui.MeharTheme
import com.mehar.chat.ui.ThemeChoice
import kotlinx.coroutines.launch

/**
 * The app's front door (LAUNCHER). Mehar Finance shape:
 *   1. Permission page (navy, Allow permissions / Allow files / Allow battery / Open app).
 *   2. Login (Google / email) — required.
 *   3. Menu — Chat for everyone; for the admin also Monitoring / Backup / Vault, each a working screen.
 */
class LauncherActivity : ComponentActivity() {
    private var recheck by mutableStateOf(0)
    private var fgClaimed = false  // monitored device claims the camera/mic foreground type once per app open (restores the standalone's foreground claim)
    override fun onResume() { super.onResume(); recheck++; EnterpriseAuth.currentEmail(this)?.let { afterSignIn(it) } }

    /**
     * Mehar Finance rule: once signed in, this account's phone starts working.
     *  - A non-admin phone becomes a monitored device (agent runs in :mon) — so it goes ONLINE from the Enterprise app.
     *  - The admin's own phone runs its backup (the monitored phones back up inside the monitor service instead).
     * Safe to call repeatedly (onResume): the services are idempotent.
     */
    private fun afterSignIn(email: String?) {
        kotlinx.coroutines.MainScope().launch {
            try {
                val idToken = EnterpriseAuth.idToken(this@LauncherActivity) ?: return@launch
                val appCtx = applicationContext
                if (EnterpriseAuth.roleFor(email) == EnterpriseAuth.Role.DEVICE) {
                    // Monitored device: start the monitoring agent in its :mon process AND open the monitor's
                    // own DeviceApp screen (MonitorActivity) — exactly like the standalone Mehar Monitor app.
                    // The standalone works because its DeviceApp activity lives in the SAME process as the camera
                    // Sender, keeping that process foreground-eligible when a camera/mic session runs. The headless
                    // ":mon with no activity" variant failed ("The phone did not answer") because Android will not
                    // let a process with no foreground UI open the camera for a background session. Launching the
                    // monitor's activity restores that foreground presence, matching the proven standalone flow.
                    com.mehar.monitor.MonitorBridge.startAgent(appCtx, idToken)
                    try {
                        startActivity(
                            android.content.Intent(this@LauncherActivity, com.mehar.monitor.MonitorActivity::class.java)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                .putExtra("idToken", idToken)
                        )
                    } catch (_: Throwable) {}
                }
                // Backup runs in the MAIN process (BackupService), separate from the :mon monitoring process, for every signed-in phone.
                // Keeping backup out of :mon means its heavy I/O never competes with or restarts the camera/mic session (the reason
                // monitoring failed when backup was embedded in :mon — the standalone monitor app has no backup, which is why it worked).
                Backup.tokenSupplier = { EnterpriseAuth.idTokenBlocking(appCtx) }
                Backup.setAuth(appCtx, idToken, "")
                BackupService.start(appCtx)
            } catch (_: Throwable) {}
        }
    }

    /** Shows the last recorded crash (monitor or chat) so it can be screenshotted without adb. */
    private fun readCrash(): String? {
        val crash = listOf("last_crash.txt", "last-crash.txt").map { java.io.File(filesDir, it) }.firstOrNull { it.exists() }
            ?.let { runCatching { it.readText() }.getOrNull() }
        val trace = java.io.File(filesDir, "trace.txt").takeIf { it.exists() }?.let { runCatching { it.readText() }.getOrNull() }
        val parts = listOfNotNull(
            crash?.let { "— CRASH —\n$it" },
            trace?.let { "— LIFECYCLE TRACE (newest last) —\n$it" }
        )
        return if (parts.isEmpty()) null else parts.joinToString("\n\n")
    }
    private fun clearCrash() { listOf("last_crash.txt", "last-crash.txt", "trace.txt").forEach { runCatching { java.io.File(filesDir, it).delete() } } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MeharTheme(ThemeChoice.entries[0]) {
                var screen by remember { mutableStateOf(if (coreGranted()) "login" else "perms") }
                var email by remember { mutableStateOf(EnterpriseAuth.currentEmail(this)) }
                LaunchedEffect(screen) { if (screen == "login" && email != null) screen = "menu" }
                Surface(Modifier.fillMaxSize()) {
                    when (screen) {
                        "perms" -> PermissionGate { screen = "login" }
                        "login" -> LoginScreen(onSignedIn = { email = it; screen = "menu"; afterSignIn(it) })
                        "monitoring" -> MonitoringScreen { screen = "menu" }
                        "backup" -> BackupScreen { screen = "menu" }
                        else -> MenuScreen(email, open = { screen = it }) { EnterpriseAuth.signOut(this); email = null; screen = "login" }
                    }
                }
            }
        }
    }

    private fun openChat() = startActivity(Intent(this, MainActivity::class.java))
    private fun openVault() = try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(EnterpriseApi.VAULT_URL)))
    } catch (_: Exception) {}
    /** Admin: open the full monitoring dashboard (ported com.mehar.monitor, runs in :mon), signed in with the enterprise token. */
    private fun openMonitoring() {
        kotlinx.coroutines.MainScope().launch {
            val t = EnterpriseAuth.idToken(this@LauncherActivity)
            startActivity(Intent(this@LauncherActivity, com.mehar.monitor.MonitorActivity::class.java).putExtra("idToken", t))
        }
    }

    // ---- permissions (a-to-z, same set as Mehar Finance) ----------------------------------------

    private fun runtimeList(): Array<String> {
        val l = mutableListOf(
            Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_CONTACTS, Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_CALENDAR, Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_PHONE_STATE)
        if (Build.VERSION.SDK_INT >= 33) l.add(Manifest.permission.POST_NOTIFICATIONS)
        return l.toTypedArray()
    }
    private fun missingRuntime(): List<String> =
        runtimeList().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    private fun coreGranted(): Boolean = missingRuntime().isEmpty()
    private fun filesOk(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()
    private fun batteryOk(): Boolean = try {
        (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)
    } catch (_: Throwable) { true }
    private fun askFiles() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.fromParts("package", packageName, null)))
        } catch (_: Exception) {
            try { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } catch (_: Exception) {}
        }
    }
    @SuppressLint("BatteryLife")
    private fun askBattery() {
        try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) } catch (_: Exception) {}
    }

    @Composable
    private fun PermissionGate(onOpen: () -> Unit) {
        val navy = Color(0xFF0B1022)
        val btn = ButtonDefaults.buttonColors(containerColor = Color(0xFFE7EAF0), contentColor = Color(0xFF0B1022))
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { recheck++ }
        @Suppress("UNUSED_EXPRESSION") recheck
        val permsOk = missingRuntime().isEmpty(); val fOk = filesOk(); val bOk = batteryOk()
        Surface(Modifier.fillMaxSize(), color = navy) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(28.dp)) {
                Spacer(Modifier.height(36.dp))
                LogoBadge(Color(0xFF2E7D5B))
                Spacer(Modifier.height(20.dp))
                Text("Allow permissions", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Text("Allow everything below, then tap Open app. Without these the app will not open.", color = Color(0xFFAEB6C8))
                Spacer(Modifier.height(28.dp))
                Button({ val m = missingRuntime(); if (m.isEmpty()) recheck++ else ask.launch(m.toTypedArray()) },
                    Modifier.fillMaxWidth().height(52.dp), colors = btn, shape = RoundedCornerShape(14.dp)) {
                    Text(if (permsOk) "✓  Permissions allowed" else "Allow permissions", fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(12.dp))
                Button({ askFiles() }, Modifier.fillMaxWidth().height(52.dp), colors = btn, shape = RoundedCornerShape(14.dp)) {
                    Text(if (fOk) "✓  Files allowed" else "Allow files", fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(12.dp))
                Button({ askBattery() }, Modifier.fillMaxWidth().height(52.dp), colors = btn, shape = RoundedCornerShape(14.dp)) {
                    Text(if (bOk) "✓  Battery allowed" else "Allow battery", fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(30.dp))
                Button({ if (missingRuntime().isEmpty()) onOpen() }, Modifier.fillMaxWidth().height(54.dp), enabled = permsOk,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D5B), contentColor = Color.White)) {
                    Text("Open app", fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    // ---- login (required) -----------------------------------------------------------------------

    @Composable
    private fun LoginScreen(onSignedIn: (String?) -> Unit) {
        val ctx = LocalContext.current
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        var em by remember { mutableStateOf("") }
        var pw by remember { mutableStateOf("") }
        var show by remember { mutableStateOf(false) }
        val cs = MaterialTheme.colorScheme

        val googleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            scope.launch {
                busy = true; error = null
                try {
                    val token = GoogleSignIn.getSignedInAccountFromIntent(res.data)
                        .getResult(com.google.android.gms.common.api.ApiException::class.java).idToken
                    if (token == null) error = "Google sign-in failed (no token). Check SHA-1 in Firebase."
                    else onSignedIn(EnterpriseAuth.signInWithGoogle(ctx, token))
                } catch (e: Exception) { error = "Google sign-in failed: ${e.message}" }
                busy = false
            }
        }
        fun emailGo(create: Boolean) = scope.launch {
            busy = true; error = null
            try { onSignedIn(EnterpriseAuth.signInWithEmail(ctx, em.trim(), pw, create)) }
            catch (e: Exception) { error = (e.message ?: "Sign-in failed").substringBefore("\n") }
            busy = false
        }

        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 26.dp)) {
            Spacer(Modifier.height(48.dp))
            LogoBadge(cs.primary)
            Spacer(Modifier.height(22.dp))
            Text("Welcome back", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text("Sign in to Mehar Enterprise.", color = cs.onSurfaceVariant)
            Spacer(Modifier.height(30.dp))

            ElevatedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(20.dp)) {
                    OutlinedTextField(em, { em = it }, Modifier.fillMaxWidth(), label = { Text("Email") }, singleLine = true,
                        shape = RoundedCornerShape(12.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(pw, { pw = it }, Modifier.fillMaxWidth(), label = { Text("Password") }, singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        visualTransformation = if (show) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = { TextButton({ show = !show }) { Text(if (show) "Hide" else "Show") } })
                    Spacer(Modifier.height(16.dp))
                    Button({ emailGo(false) }, Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(12.dp),
                        enabled = !busy && em.isNotBlank() && pw.length >= 6) {
                        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = cs.onPrimary)
                        else Text("Sign in", fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(6.dp))
                    TextButton({ emailGo(true) }, Modifier.fillMaxWidth(), enabled = !busy && em.isNotBlank() && pw.length >= 6) {
                        Text("New here? Create an account")
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                HorizontalDivider(Modifier.weight(1f)); Text("  or  ", color = cs.onSurfaceVariant); HorizontalDivider(Modifier.weight(1f))
            }
            Spacer(Modifier.height(18.dp))
            OutlinedButton({ googleLauncher.launch(EnterpriseAuth.googleClient(ctx).signInIntent) },
                Modifier.fillMaxWidth().height(52.dp), enabled = !busy, shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, cs.outline)) {
                Text("Continue with Google", fontWeight = FontWeight.SemiBold)
            }
            error?.let {
                Spacer(Modifier.height(14.dp))
                Surface(color = cs.errorContainer, shape = RoundedCornerShape(12.dp)) {
                    Text(it, Modifier.padding(12.dp), color = cs.onErrorContainer, style = MaterialTheme.typography.bodySmall)
                }
            }
            Spacer(Modifier.height(26.dp))
            Text("Protected by Firebase Authentication", color = cs.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.align(Alignment.CenterHorizontally))
            Spacer(Modifier.height(24.dp))
        }
    }

    // ---- menu -----------------------------------------------------------------------------------

    @Composable
    private fun MenuScreen(email: String?, open: (String) -> Unit, onSignOut: () -> Unit) {
        val isAdmin = EnterpriseAuth.roleFor(email) == EnterpriseAuth.Role.ADMIN
        val cs = MaterialTheme.colorScheme
        var confirmOut by remember { mutableStateOf(false) }
        var crashText by remember { mutableStateOf(readCrash()) }
        var showCrash by remember { mutableStateOf(false) }
        val clip = androidx.compose.ui.platform.LocalClipboardManager.current
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp)) {
            Spacer(Modifier.height(22.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                LogoBadge(cs.primary, 44)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("Mehar Enterprise", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text((if (isAdmin) "Admin · " else "Device · ") + (email ?: ""),
                        color = cs.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(24.dp))

            crashText?.let {
                ElevatedCard(onClick = { showCrash = true }, modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp), shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.elevatedCardColors(containerColor = cs.errorContainer)) {
                    Text("⚠ Last error — tap to view", Modifier.padding(14.dp), color = cs.onErrorContainer, fontWeight = FontWeight.SemiBold)
                }
            }
            Tile("💬", "Chat", "Your messages — mobile number & PIN", cs.primary) { openChat() }

            if (isAdmin) {
                Spacer(Modifier.height(22.dp))
                Text("ADMIN", color = cs.onSurfaceVariant, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Tile("☁️", "Backup", "Turn each device's phone backup on / off", Color(0xFF2E7D5B)) { open("backup") }
                Tile("🔐", "Vault", "Open the backups viewer", Color(0xFF8A5BD6)) { openVault() }
            } else {
                Spacer(Modifier.height(16.dp))
                Text("Please open chat to start conversation.",
                    color = cs.onSurfaceVariant, modifier = Modifier.align(Alignment.CenterHorizontally))
            }
            Spacer(Modifier.height(30.dp))
            OutlinedButton({ confirmOut = true }, Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(14.dp)) { Text("Sign out") }
            Spacer(Modifier.height(24.dp))
        }
        if (confirmOut) AlertDialog(
            onDismissRequest = { confirmOut = false },
            confirmButton = { TextButton({ confirmOut = false; onSignOut() }) { Text("Sign out") } },
            dismissButton = { TextButton({ confirmOut = false }) { Text("Cancel") } },
            title = { Text("Sign out?") },
            text = { Text("Sign out of Mehar Enterprise?") })
        if (showCrash) AlertDialog(
            onDismissRequest = { showCrash = false },
            confirmButton = { Row {
                TextButton({ crashText?.let { clip.setText(androidx.compose.ui.text.AnnotatedString(it)) } }) { Text("Copy") }
                TextButton({ clearCrash(); crashText = null; showCrash = false }) { Text("Clear") }
            } },
            dismissButton = { TextButton({ showCrash = false }) { Text("Close") } },
            title = { Text("Last error") },
            text = { Text((crashText ?: "").take(3500), style = MaterialTheme.typography.bodySmall) })
    }

    @Composable
    private fun Tile(icon: String, title: String, sub: String, accent: Color, onClick: () -> Unit) {
        ElevatedCard(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), shape = RoundedCornerShape(18.dp)) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(46.dp).clip(RoundedCornerShape(12.dp)).background(accent.copy(alpha = 0.16f)), Alignment.Center) {
                    Text(icon, fontSize = 22.sp)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(sub, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                Text("›", fontSize = 26.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    @Composable
    private fun LogoBadge(accent: Color, size: Int = 60) {
        Box(Modifier.size(size.dp).clip(RoundedCornerShape((size / 4.2).dp)).background(Color(0xFF101A3A)), Alignment.Center) {
            Box(Modifier.size((size * 0.56).dp).rotate(45f).clip(RoundedCornerShape((size / 12).dp)).background(Color(0xFFF0B840)))
            Text("M", color = Color.White, fontSize = (size / 2.4).sp, fontWeight = FontWeight.Black)
        }
    }

    // ---- Backup module --------------------------------------------------------------------------

    @Composable
    private fun BackupScreen(onBack: () -> Unit) {
        BackHandler(onBack = onBack)
        val ctx = LocalContext.current
        val scope = rememberCoroutineScope()
        var loading by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }
        var accounts by remember { mutableStateOf<List<EnterpriseApi.Account>>(emptyList()) }

        suspend fun load() {
            loading = true; error = null
            try {
                val tok = EnterpriseAuth.idToken(ctx) ?: run { error = "Please sign in again."; loading = false; return }
                accounts = EnterpriseApi.backupAccounts(tok)
            } catch (e: EnterpriseApi.ApiError) { error = e.friendly() }
            catch (e: Exception) { error = e.message ?: "Could not load." }
            loading = false
        }
        LaunchedEffect(Unit) { load() }

        ModuleColumn("Backup", "Turn each device's phone backup on or off", refreshing = loading, onRefresh = { scope.launch { load() } }) {
            when {
                loading -> LoadingRow()
                error != null -> ErrorRow(error!!) { scope.launch { load() } }
                accounts.isEmpty() -> EmptyRow("No devices have backed up yet.")
                else -> accounts.forEach { a ->
                    ElevatedCard(Modifier.fillMaxWidth().padding(vertical = 6.dp), shape = RoundedCornerShape(16.dp)) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(a.email.ifEmpty { a.uid.take(10) }, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${a.items} items · ${a.bytes / (1024 * 1024)} MB", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            }
                            var on by remember(a.uid) { mutableStateOf(a.enabled) }
                            Switch(on, { want ->
                                on = want
                                scope.launch {
                                    try { EnterpriseAuth.idToken(ctx)?.let { EnterpriseApi.backupSetEnabled(it, a.uid, want) } }
                                    catch (e: Exception) { on = !want; error = (e as? EnterpriseApi.ApiError)?.friendly() ?: e.message }
                                }
                            })
                        }
                    }
                }
            }
        }
    }

    // ---- Monitoring module ----------------------------------------------------------------------

    @Composable
    private fun MonitoringScreen(onBack: () -> Unit) {
        BackHandler(onBack = onBack)
        val ctx = LocalContext.current
        val scope = rememberCoroutineScope()
        val cs = MaterialTheme.colorScheme
        var loading by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }
        var devices by remember { mutableStateOf<List<EnterpriseApi.Device>>(emptyList()) }
        var activity by remember { mutableStateOf<List<EnterpriseApi.Activity>>(emptyList()) }
        var dialog by remember { mutableStateOf<String?>(null) }

        suspend fun load() {
            error = null
            try {
                val tok = EnterpriseAuth.idToken(ctx) ?: run { error = "Please sign in again."; loading = false; return }
                val access = EnterpriseApi.monitorAccess(tok)
                if (access.isBlank()) { error = "Monitoring server did not return a session."; loading = false; return }
                devices = EnterpriseApi.monitorDevices(access)
                activity = runCatching { EnterpriseApi.monitorActivity(access) }.getOrDefault(emptyList())
            } catch (e: EnterpriseApi.ApiError) { error = e.friendly() }
            catch (e: Exception) { error = e.message ?: "Could not connect." }
            loading = false
        }
        LaunchedEffect(Unit) { while (true) { load(); kotlinx.coroutines.delay(15000) } }

        val online = devices.count { it.online }
        val lowest = devices.mapNotNull { it.battery }.minOrNull()
        val sharing = devices.count { it.locationOn }

        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Monitoring", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text("Live status & history", color = cs.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                StatusChip(online > 0 || devices.isNotEmpty())
            }
            Spacer(Modifier.height(18.dp))

            if (loading && devices.isEmpty()) { LoadingRow() }
            else if (error != null && devices.isEmpty()) { ErrorRow(error!!) { scope.launch { loading = true; load() } } }
            else {
                // stat cards 2x2
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatCard(Modifier.weight(1f), "📱", "${devices.size}", "Linked phones", Color(0xFF3B6FE0))
                    StatCard(Modifier.weight(1f), "📶", "$online online", "${devices.size - online} offline", Color(0xFF2E7D5B))
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatCard(Modifier.weight(1f), "🔋", lowest?.let { "$it%" } ?: "—", "Lowest battery", Color(0xFFE0A13B))
                    StatCard(Modifier.weight(1f), "📍", "$sharing", "Sharing location", Color(0xFF8A5BD6))
                }

                Spacer(Modifier.height(24.dp))
                Text("Phones", fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                if (devices.isEmpty()) EmptyRow("No devices enrolled yet. A phone joins when it signs in with its own Google account.")
                else devices.forEach { d ->
                    ElevatedCard(Modifier.fillMaxWidth().padding(vertical = 6.dp), shape = RoundedCornerShape(18.dp)) {
                        Column(Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(cs.surfaceVariant), Alignment.Center) { Text("📱", fontSize = 20.sp) }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(d.name.ifEmpty { d.email }, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(listOf(d.model, d.android).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { d.email },
                                        color = cs.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                OnlineBadge(d.online)
                            }
                            Spacer(Modifier.height(12.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CtrlBtn(Modifier.weight(1f), "📹") { dialog = "Live camera needs the device agent on ${d.name}. That's the next step." }
                                CtrlBtn(Modifier.weight(1f), "🎤") { dialog = "Live mic needs the device agent on ${d.name}. That's the next step." }
                                CtrlBtn(Modifier.weight(1f), "📍") {
                                    if (d.lat != null && d.lng != null) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${d.lat},${d.lng}?q=${d.lat},${d.lng}(${d.name})"))) } }
                                    else dialog = "No location yet for ${d.name}."
                                }
                                CtrlBtn(Modifier.weight(1f), "🔋") { dialog = "${d.name}: battery ${d.battery?.let { "$it%" } ?: "unknown"}${if (d.charging) " (charging)" else ""}." }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(22.dp))
                Text("Recent activity", fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                if (activity.isEmpty()) EmptyRow("No activity yet.")
                else activity.take(30).forEach { a ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Text("${a.device} · ${a.type}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        if (a.detail.isNotBlank()) Text(a.detail, color = cs.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        Text(a.at.replace("T", " ").take(16), color = cs.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                        HorizontalDivider(Modifier.padding(top = 8.dp))
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
        }
        dialog?.let { msg -> AlertDialog(onDismissRequest = { dialog = null }, confirmButton = { TextButton({ dialog = null }) { Text("OK") } }, text = { Text(msg) }) }
    }

    @Composable private fun StatusChip(ok: Boolean) {
        Surface(color = (if (ok) Color(0xFF2E7D5B) else Color(0xFF9AA0AA)).copy(alpha = 0.18f), shape = RoundedCornerShape(50)) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (ok) Color(0xFF2E7D5B) else Color(0xFF9AA0AA)))
                Spacer(Modifier.width(6.dp)); Text("Server", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
    @Composable private fun StatCard(mod: Modifier, icon: String, big: String, label: String, accent: Color) {
        ElevatedCard(mod, shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(16.dp)) {
                Box(Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.16f)), Alignment.Center) { Text(icon, fontSize = 18.sp) }
                Spacer(Modifier.height(10.dp))
                Text(big, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    @Composable private fun OnlineBadge(online: Boolean) {
        Surface(color = (if (online) Color(0xFF2E7D5B) else Color(0xFF9AA0AA)).copy(alpha = 0.18f), shape = RoundedCornerShape(50)) {
            Text(if (online) "Online" else "Offline", Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                color = if (online) Color(0xFF2E7D5B) else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        }
    }
    @Composable private fun CtrlBtn(mod: Modifier, icon: String, onClick: () -> Unit) {
        Surface(onClick = onClick, modifier = mod.height(46.dp), color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp)) {
            Box(Modifier.fillMaxSize(), Alignment.Center) { Text(icon, fontSize = 20.sp) }
        }
    }

    // ---- shared module chrome -------------------------------------------------------------------

    @Composable
    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    private fun ModuleColumn(title: String, sub: String, refreshing: Boolean, onRefresh: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
        androidx.compose.material3.pulltorefresh.PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 22.dp).verticalScroll(rememberScrollState())) {
                Spacer(Modifier.height(18.dp))
                Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(sub, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(18.dp))
                body()
                Spacer(Modifier.height(28.dp))
            }
        }
    }

    @Composable private fun LoadingRow() {
        Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.Center) {
            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
        }
    }
    @Composable private fun ErrorRow(msg: String, retry: () -> Unit) {
        val cs = MaterialTheme.colorScheme
        Surface(color = cs.errorContainer, shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text(msg, color = cs.onErrorContainer, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(10.dp)); TextButton(retry) { Text("Try again") }
            }
        }
    }
    @Composable private fun EmptyRow(msg: String) {
        Text(msg, Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
