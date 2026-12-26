package com.mehar.chat.app

import android.os.Bundle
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

/** The Mehar Enterprise admin gate: Google / email sign-in, then role-based modules (monitoring, backup, vault). */
class AdminActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MeharTheme(ThemeChoice.entries[0]) { Surface(Modifier.fillMaxSize()) { AdminScreen() } } }
    }
}

@Composable
private fun AdminScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf(EnterpriseAuth.currentEmail(ctx)) }
    var role by remember { mutableStateOf(EnterpriseAuth.roleFor(email)) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val googleLauncher = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        scope.launch {
            busy = true; error = null
            try {
                val token = GoogleSignIn.getSignedInAccountFromIntent(res.data).getResult(com.google.android.gms.common.api.ApiException::class.java).idToken
                if (token == null) { error = "Google sign-in failed (no token). Check SHA-1 in Firebase." }
                else { email = EnterpriseAuth.signInWithGoogle(ctx, token); role = EnterpriseAuth.roleFor(email) }
            } catch (e: Exception) { error = "Google sign-in failed: ${e.message}" }
            busy = false
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp)) {
        Text("Mehar Enterprise", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text("Admin area — monitoring, backup, vault", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(20.dp))

        if (role == EnterpriseAuth.Role.NONE) {
            SignInArea(busy, error, onGoogle = { googleLauncher.launch(EnterpriseAuth.googleClient(ctx).signInIntent) }) { em, pw, create ->
                scope.launch { busy = true; error = null; try { email = EnterpriseAuth.signInWithEmail(ctx, em, pw, create); role = EnterpriseAuth.roleFor(email) } catch (e: Exception) { error = e.message }; busy = false }
            }
        } else {
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(if (role == EnterpriseAuth.Role.ADMIN) "Signed in as admin" else "This phone is a monitored device", fontWeight = FontWeight.SemiBold)
                    Text(email ?: "", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
            Spacer(Modifier.height(16.dp))
            if (role == EnterpriseAuth.Role.ADMIN) {
                Text("Admin modules", fontWeight = FontWeight.SemiBold); Spacer(Modifier.height(8.dp))
                ModuleRow("Monitoring") { /* wired next */ }
                ModuleRow("Backup — on/off") { }
                ModuleRow("Vault (backups viewer)") { }
            } else {
                Text("Monitoring runs in the background for your parent/admin. You only use Chat normally.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(24.dp))
            OutlinedButton({ EnterpriseAuth.signOut(ctx); email = null; role = EnterpriseAuth.Role.NONE }, Modifier.fillMaxWidth()) { Text("Sign out of admin") }
        }
        error?.let { Spacer(Modifier.height(12.dp)); Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun ModuleRow(title: String, onClick: () -> Unit) {
    ElevatedCard(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(title, Modifier.padding(16.dp), fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun SignInArea(busy: Boolean, error: String?, onGoogle: () -> Unit, onEmail: (String, String, Boolean) -> Unit) {
    var email by remember { mutableStateOf("") }
    var pw by remember { mutableStateOf("") }
    Button(onGoogle, Modifier.fillMaxWidth().height(52.dp), enabled = !busy) { Text("Continue with Google") }
    Spacer(Modifier.height(16.dp))
    Text("or email & password", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), label = { Text("Email") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(pw, { pw = it }, Modifier.fillMaxWidth(), label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ onEmail(email.trim(), pw, false) }, Modifier.weight(1f), enabled = !busy && email.isNotBlank() && pw.length >= 6) { Text("Sign in") }
        OutlinedButton({ onEmail(email.trim(), pw, true) }, Modifier.weight(1f), enabled = !busy && email.isNotBlank() && pw.length >= 6) { Text("Create") }
    }
}
