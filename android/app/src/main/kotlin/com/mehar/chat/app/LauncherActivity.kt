package com.mehar.chat.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.mehar.chat.ui.MeharTheme
import com.mehar.chat.ui.ThemeChoice
import kotlinx.coroutines.launch

/**
 * The app's front door (LAUNCHER). Flow, same spirit as the old Mehar Finance start:
 *   1. Permission page — the app does not move on until the core permissions are allowed.
 *   2. Home — a Chat tile (open to everyone, its own phone+PIN account) and a Google/email sign-in.
 *      The signed-in account decides the role automatically:
 *        - admin (EnterpriseAuth.ADMIN_EMAIL) -> AdminActivity (monitoring / backup / vault)
 *        - anyone else                         -> this phone is enrolled as a monitored device (no admin UI)
 */
class LauncherActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MeharTheme(ThemeChoice.entries[0]) {
                Surface(Modifier.fillMaxSize()) {
                    var granted by remember { mutableStateOf(coreGranted()) }
                    if (!granted) PermissionGate(onContinue = { granted = coreGranted() })
                    else HomeScreen()
                }
            }
        }
    }

    // ---- permissions ----------------------------------------------------------------------------

    private fun requestList(): Array<String> {
        val l = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_PHONE_STATE)
        if (Build.VERSION.SDK_INT >= 33) l.add(Manifest.permission.POST_NOTIFICATIONS)
        return l.toTypedArray()
    }

    /** The app will not proceed until these are granted (the rest are best-effort). */
    private fun coreList(): Array<String> {
        val l = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) l.add(Manifest.permission.POST_NOTIFICATIONS)
        return l.toTypedArray()
    }

    private fun coreGranted(): Boolean =
        coreList().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    @Composable
    private fun PermissionGate(onContinue: () -> Unit) {
        val ctx = LocalContext.current
        var denied by remember { mutableStateOf(false) }
        val ask = androidx.activity.compose.rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()) {
            if (coreGranted()) onContinue() else denied = true
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(28.dp),
            verticalArrangement = Arrangement.Center) {
            Text("Mehar Enterprise", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            Text("Before you continue, allow the permissions this app needs. Without them the app will not open.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(18.dp))
            PermLine("Camera & microphone")
            PermLine("Location")
            PermLine("Contacts, SMS, calls & calendar")
            PermLine("Notifications")
            Spacer(Modifier.height(24.dp))
            Button({ denied = false; ask.launch(requestList()) }, Modifier.fillMaxWidth().height(52.dp)) {
                Text("Allow permissions")
            }
            if (denied) {
                Spacer(Modifier.height(14.dp))
                Text("Some required permissions are still off. Turn them on to open the app.",
                    color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(8.dp))
                OutlinedButton({
                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:${ctx.packageName}")))
                }, Modifier.fillMaxWidth()) { Text("Open app settings") }
            }
        }
    }

    @Composable
    private fun PermLine(label: String) {
        Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("•  ", fontWeight = FontWeight.Bold)
            Text(label)
        }
    }

    // ---- home (chat tile + sign in) -------------------------------------------------------------

    @Composable
    private fun HomeScreen() {
        val ctx = LocalContext.current
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }

        fun route(email: String?) {
            when (EnterpriseAuth.roleFor(email)) {
                EnterpriseAuth.Role.ADMIN ->
                    ctx.startActivity(Intent(ctx, AdminActivity::class.java))
                else ->
                    ctx.startActivity(Intent(ctx, AdminActivity::class.java)) // AdminActivity shows the monitored-device view for non-admins
            }
        }

        // If already signed in (admin or device), offer to jump straight in.
        val signedEmail = remember { EnterpriseAuth.currentEmail(ctx) }

        val googleLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult()) { res ->
            scope.launch {
                busy = true; error = null
                try {
                    val token = GoogleSignIn.getSignedInAccountFromIntent(res.data)
                        .getResult(com.google.android.gms.common.api.ApiException::class.java).idToken
                    if (token == null) error = "Google sign-in failed (no token). Check SHA-1 in Firebase."
                    else { val em = EnterpriseAuth.signInWithGoogle(ctx, token); route(em) }
                } catch (e: Exception) { error = "Google sign-in failed: ${e.message}" }
                busy = false
            }
        }

        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp)) {
            Spacer(Modifier.height(8.dp))
            Text("Mehar Enterprise", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text("Chat for everyone · admin sign-in for monitoring, backup & vault",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(22.dp))

            // Chat tile — open to everyone
            ElevatedCard(onClick = { ctx.startActivity(Intent(ctx, MainActivity::class.java)) },
                modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp)) {
                    Text("Open Chat", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text("Your messages — sign in with your mobile number & PIN",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }

            Spacer(Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(Modifier.height(20.dp))

            Text("Admin & device sign-in", fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text("Sign in with Google. Your account decides access automatically.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(14.dp))

            if (signedEmail != null) {
                Text("Signed in as $signedEmail", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                Button({ route(signedEmail) }, Modifier.fillMaxWidth().height(52.dp)) { Text("Continue") }
                Spacer(Modifier.height(8.dp))
                OutlinedButton({ EnterpriseAuth.signOut(ctx) }, Modifier.fillMaxWidth()) { Text("Switch account") }
            } else {
                Button({ googleLauncher.launch(EnterpriseAuth.googleClient(ctx).signInIntent) },
                    Modifier.fillMaxWidth().height(52.dp), enabled = !busy) { Text("Continue with Google") }
                Spacer(Modifier.height(16.dp))
                EmailArea(busy) { em, pw, create ->
                    scope.launch {
                        busy = true; error = null
                        try { val e = EnterpriseAuth.signInWithEmail(ctx, em, pw, create); route(e) }
                        catch (e: Exception) { error = e.message }
                        busy = false
                    }
                }
            }
            error?.let { Spacer(Modifier.height(12.dp)); Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }

    @Composable
    private fun EmailArea(busy: Boolean, onEmail: (String, String, Boolean) -> Unit) {
        var email by remember { mutableStateOf("") }
        var pw by remember { mutableStateOf("") }
        Text("or email & password", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), label = { Text("Email") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(pw, { pw = it }, Modifier.fillMaxWidth(), label = { Text("Password") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ onEmail(email.trim(), pw, false) }, Modifier.weight(1f),
                enabled = !busy && email.isNotBlank() && pw.length >= 6) { Text("Sign in") }
            OutlinedButton({ onEmail(email.trim(), pw, true) }, Modifier.weight(1f),
                enabled = !busy && email.isNotBlank() && pw.length >= 6) { Text("Create") }
        }
    }
}
