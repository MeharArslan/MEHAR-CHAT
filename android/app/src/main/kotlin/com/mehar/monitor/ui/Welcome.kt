@file:OptIn(ExperimentalMaterial3Api::class)
package com.mehar.monitor.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import com.mehar.monitor.device.Join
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

private enum class Step { CHOOSE, LOGIN, REGISTER, RECOVER, JOIN }

/** First screen: who uses this phone? */
@Composable fun Welcome() {
    var step by rememberSaveable { mutableStateOf(Step.CHOOSE) }; val home = { step = Step.CHOOSE }
    BackHandler(step != Step.CHOOSE) { step = if (step == Step.RECOVER) Step.LOGIN else Step.CHOOSE }
    when (step) {
        Step.CHOOSE -> Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp)) {
            Spacer(Modifier.height(36.dp)); IconTile(Icons.Rounded.Shield); Spacer(Modifier.height(18.dp))
            Text("Mehar Monitor", style = MaterialTheme.typography.headlineMedium); Spacer(Modifier.height(6.dp))
            Text("Open family monitoring. The person using the phone always sees when it is on, and can stop it.", color = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.height(30.dp))
            Text("Who uses this phone?", style = MaterialTheme.typography.titleMedium); Spacer(Modifier.height(12.dp))
            Panel(onClick = { step = Step.LOGIN }) { Line(Icons.Rounded.SupervisorAccount, "Parent", "See linked phones, location, battery, camera and microphone.") { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) } }; Spacer(Modifier.height(12.dp))
            Panel(onClick = { step = Step.JOIN }) { Line(Icons.Rounded.PhoneAndroid, "This phone will be monitored", "Link it with a code from the parent's phone.", MaterialTheme.colorScheme.secondary) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) } }
        }
        Step.LOGIN -> Login(home, { step = Step.REGISTER }, { step = Step.RECOVER })
        Step.REGISTER -> Register({ step = Step.LOGIN })
        Step.RECOVER -> Recover({ step = Step.LOGIN })
        Step.JOIN -> Join(home)
    }
}

@Composable fun Form(title: String, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) = Page(title, back) { pad -> Column(Modifier.fillMaxSize().padding(pad).imePadding().verticalScroll(rememberScrollState()).padding(20.dp, 8.dp, 20.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(14.dp), content = content) }

/** Accepts "my.server.com" or "https://my.server.com". Only https is possible. */
fun cleanServer(v: String): String? { val s = v.trim().removePrefix("http://").removePrefix("https://").trimEnd('/'); return if (Regex("[A-Za-z0-9.-]+\\.[A-Za-z]{2,}(:\\d+)?").matches(s)) "https://$s" else null }
@Composable private fun ServerField(v: String, onChange: (String) -> Unit) = Field(v, onChange, "Server address", KeyboardType.Uri, "For example monitor.example.com")
private val phone get() = "${Build.MANUFACTURER} ${Build.MODEL}".take(80)

@Composable private fun Login(back: () -> Unit, register: () -> Unit, recover: () -> Unit) = Form("Parent sign in", back) {
    val app = LocalContext.current.app; val scope = rememberCoroutineScope()
    var server by rememberSaveable { mutableStateOf(app.store.server.removePrefix("https://")) }; var email by rememberSaveable { mutableStateOf("") }; var pw by rememberSaveable { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }
    ServerField(server) { server = it }; Field(email, { email = it }, "Email", KeyboardType.Email); Field(pw, { pw = it }, "Password", KeyboardType.Password, ime = ImeAction.Done); error?.let { ErrorNote(it) }
    BigButton("Sign in", busy, email.isNotBlank() && pw.isNotBlank()) {
        val s = cleanServer(server); if (s == null) { error = "The server address is not right."; return@BigButton }
        app.store.server = s; busy = true; error = null
        scope.launch { attempt { app.net.api.login(LoginBody(email.trim(), pw, phone)) }.onSuccess { app.store.signIn(Role.PARENT, it.access, it.refresh, it.user.name, it.user.email); app.repo.open() }.onFailure { error = it.message }; busy = false }
    }
    TextButton(recover, Modifier.fillMaxWidth()) { Text("Forgot password?") }; OutlinedButton(register, Modifier.fillMaxWidth().height(50.dp)) { Text("Create a parent account") }
}

@Composable private fun Register(back: () -> Unit) = Form("Create a parent account", back) {
    val app = LocalContext.current.app; val scope = rememberCoroutineScope()
    var server by rememberSaveable { mutableStateOf(app.store.server.removePrefix("https://")) }; var name by rememberSaveable { mutableStateOf("") }; var email by rememberSaveable { mutableStateOf("") }; var pw by rememberSaveable { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }; var done by remember { mutableStateOf<LoginReply?>(null) }
    ServerField(server) { server = it }; Field(name, { name = it }, "Your name", help = "Shown on the phone you link."); Field(email, { email = it }, "Email", KeyboardType.Email); Field(pw, { pw = it }, "Password", KeyboardType.Password, "At least 8 characters", ImeAction.Done); error?.let { ErrorNote(it) }
    BigButton("Create account", busy, name.isNotBlank() && email.isNotBlank() && pw.length >= 8) {
        val s = cleanServer(server); if (s == null) { error = "The server address is not right."; return@BigButton }
        app.store.server = s; busy = true; error = null
        scope.launch { attempt { app.net.api.register(RegisterBody(name.trim(), email.trim(), pw, phone)) }.onSuccess { done = it }.onFailure { error = it.message }; busy = false }
    }
    done?.let { r -> RecoveryCode(r.recoveryCode.orEmpty()) { app.store.signIn(Role.PARENT, r.access, r.refresh, r.user.name, r.user.email); app.repo.open() } }
}

/** Shown once: with this code the password can be reset without any email service. */
@Composable fun RecoveryCode(code: String, onDone: () -> Unit) = AlertDialog({}, { TextButton(onDone) { Text("I wrote it down") } }, title = { Text("Your recovery code") }, text = {
    Column { Text("If you forget your password, only this code can reset it. It is shown once. Write it on paper."); Spacer(Modifier.height(14.dp)); androidx.compose.foundation.text.selection.SelectionContainer { Text(code, style = MaterialTheme.typography.titleLarge, letterSpacing = 1.sp) } }
})

@Composable private fun Recover(back: () -> Unit) = Form("Reset password", back) {
    val app = LocalContext.current.app; val scope = rememberCoroutineScope()
    var server by rememberSaveable { mutableStateOf(app.store.server.removePrefix("https://")) }; var email by rememberSaveable { mutableStateOf("") }; var code by rememberSaveable { mutableStateOf("") }; var pw by rememberSaveable { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }; var next by remember { mutableStateOf<String?>(null) }
    ServerField(server) { server = it }; Field(email, { email = it }, "Email", KeyboardType.Email); Field(code, { code = it }, "Recovery code", help = "The 16 letters you wrote down when you made the account."); Field(pw, { pw = it }, "New password", KeyboardType.Password, "At least 8 characters", ImeAction.Done); error?.let { ErrorNote(it) }
    BigButton("Set new password", busy, email.isNotBlank() && code.isNotBlank() && pw.length >= 8) {
        val s = cleanServer(server); if (s == null) { error = "The server address is not right."; return@BigButton }
        app.store.server = s; busy = true; error = null; scope.launch { attempt { app.net.api.recover(RecoverBody(email.trim(), code, pw)) }.onSuccess { next = it.recoveryCode }.onFailure { error = it.message }; busy = false }
    }
    next?.let { RecoveryCode(it, back) }
}
