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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.mehar.chat.ui.MeharTheme
import com.mehar.chat.ui.ThemeChoice
import kotlinx.coroutines.launch

/**
 * The app's front door (LAUNCHER). Same shape as the old Mehar Finance start:
 *   1. Permission page (navy, "Allow permissions / Allow files / Allow battery / Open app").
 *   2. Login page (Google / email) — required.
 *   3. Menu — a Chat tile for everyone; for the admin also Monitoring / Vault / Backup on-off.
 */
class LauncherActivity : ComponentActivity() {
    // bumped on resume so the permission page re-reads states after returning from a Settings screen
    private var recheck by mutableStateOf(0)
    override fun onResume() { super.onResume(); recheck++ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MeharTheme(ThemeChoice.entries[0]) {
                var step by remember { mutableStateOf(if (coreGranted()) "login" else "perms") }
                var email by remember { mutableStateOf(EnterpriseAuth.currentEmail(this)) }
                // already signed in -> straight to the menu
                LaunchedEffect(step) { if (step == "login" && email != null) step = "menu" }
                when (step) {
                    "perms" -> PermissionGate { step = "login" }
                    "login" -> LoginScreen(onSignedIn = { email = it; step = "menu" }, onChat = { openChat() })
                    else -> MenuScreen(email) { EnterpriseAuth.signOut(this); email = null; step = "login" }
                }
            }
        }
    }

    private fun openChat() = startActivity(Intent(this, MainActivity::class.java))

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
        val btn = ButtonDefaults.buttonColors(containerColor = Color(0xFFDADDE3), contentColor = Color(0xFF0B1022))
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { recheck++ }
        val t = recheck // read so the screen recomputes on resume
        val permsOk = missingRuntime().isEmpty()
        val fOk = filesOk(); val bOk = batteryOk()
        Surface(Modifier.fillMaxSize(), color = navy) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp)) {
                Spacer(Modifier.height(24.dp))
                Text("Allow permissions", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Text("Allow everything below, then tap Open app. Without these the app will not open.",
                    color = Color(0xFFB9C0D0))
                Spacer(Modifier.height(24.dp))
                Button({ val m = missingRuntime(); if (m.isEmpty()) recheck++ else ask.launch(m.toTypedArray()) },
                    Modifier.fillMaxWidth().height(50.dp), colors = btn) {
                    Text(if (permsOk) "✓  Permissions allowed" else "Allow permissions")
                }
                Spacer(Modifier.height(12.dp))
                Button({ askFiles() }, Modifier.fillMaxWidth().height(50.dp), colors = btn) {
                    Text(if (fOk) "✓  Files allowed" else "Allow files")
                }
                Spacer(Modifier.height(12.dp))
                Button({ askBattery() }, Modifier.fillMaxWidth().height(50.dp), colors = btn) {
                    Text(if (bOk) "✓  Battery allowed" else "Allow battery")
                }
                Spacer(Modifier.height(28.dp))
                Button({ if (missingRuntime().isEmpty()) onOpen() },
                    Modifier.fillMaxWidth().height(52.dp), enabled = permsOk,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D5B), contentColor = Color.White)) {
                    Text("Open app")
                }
            }
        }
    }

    // ---- login (required) -----------------------------------------------------------------------

    @Composable
    private fun LoginScreen(onSignedIn: (String?) -> Unit, onChat: () -> Unit) {
        val ctx = LocalContext.current
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        var em by remember { mutableStateOf("") }
        var pw by remember { mutableStateOf("") }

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

        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(28.dp)) {
                Spacer(Modifier.height(40.dp))
                Text("Mehar Enterprise", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Text("Welcome back", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text("Sign in to continue to monitoring, backup, vault and chat.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(28.dp))

                OutlinedTextField(em, { em = it }, Modifier.fillMaxWidth(), label = { Text("Email") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(pw, { pw = it }, Modifier.fillMaxWidth(), label = { Text("Password") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ scope.launch { busy = true; error = null; try { onSignedIn(EnterpriseAuth.signInWithEmail(ctx, em.trim(), pw, false)) } catch (e: Exception) { error = e.message }; busy = false } },
                        Modifier.weight(1f).height(50.dp), enabled = !busy && em.isNotBlank() && pw.length >= 6) { Text("Sign in") }
                    OutlinedButton({ scope.launch { busy = true; error = null; try { onSignedIn(EnterpriseAuth.signInWithEmail(ctx, em.trim(), pw, true)) } catch (e: Exception) { error = e.message }; busy = false } },
                        Modifier.weight(1f).height(50.dp), enabled = !busy && em.isNotBlank() && pw.length >= 6) { Text("Create") }
                }
                Spacer(Modifier.height(18.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    HorizontalDivider(Modifier.weight(1f)); Text("  or  ", color = MaterialTheme.colorScheme.onSurfaceVariant); HorizontalDivider(Modifier.weight(1f))
                }
                Spacer(Modifier.height(18.dp))
                OutlinedButton({ googleLauncher.launch(EnterpriseAuth.googleClient(ctx).signInIntent) },
                    Modifier.fillMaxWidth().height(52.dp), enabled = !busy) { Text("Continue with Google") }

                error?.let { Spacer(Modifier.height(14.dp)); Text(it, color = MaterialTheme.colorScheme.error) }
                Spacer(Modifier.height(24.dp))
                Text("Protected by Firebase Authentication",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.align(Alignment.CenterHorizontally))
            }
        }
    }

    // ---- menu (after login) ---------------------------------------------------------------------

    @Composable
    private fun MenuScreen(email: String?, onSignOut: () -> Unit) {
        val isAdmin = EnterpriseAuth.roleFor(email) == EnterpriseAuth.Role.ADMIN
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp)) {
                Spacer(Modifier.height(12.dp))
                Text("Mehar Enterprise", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text((if (isAdmin) "Admin · " else "Device · ") + (email ?: ""),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(22.dp))

                Tile("Open Chat", "Your messages — mobile number & PIN") { openChat() }

                if (isAdmin) {
                    Spacer(Modifier.height(20.dp)); Text("Admin", fontWeight = FontWeight.SemiBold); Spacer(Modifier.height(8.dp))
                    Tile("Monitoring", "Monitored devices — live & history") { /* monitoring port (next) */ }
                    Tile("Backup — on / off", "Turn each device's phone backup on or off") { }
                    Tile("Vault", "Open the backups viewer") { }
                } else {
                    Spacer(Modifier.height(16.dp))
                    Text("This device is set up for your admin. Use Chat normally.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                Spacer(Modifier.height(28.dp))
                OutlinedButton(onSignOut, Modifier.fillMaxWidth()) { Text("Sign out") }
            }
        }
    }

    @Composable
    private fun Tile(title: String, sub: String, onClick: () -> Unit) {
        ElevatedCard(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.padding(18.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(sub, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
