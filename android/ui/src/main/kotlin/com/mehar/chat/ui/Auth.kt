package com.mehar.chat.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.mehar.chat.core.*
import com.mehar.chat.data.*
import kotlinx.coroutines.launch
import java.io.IOException

@Composable
internal fun Page(title: String, text: String, content: @Composable ColumnScope.() -> Unit = {}) = Surface(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(28.dp), Arrangement.Center) {
        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold); Spacer(Modifier.height(8.dp))
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.height(24.dp)); content()
    }
}

@Composable
internal fun Field(label: String, value: String, type: KeyboardType, next: ImeAction = ImeAction.Next, go: (() -> Unit)? = null, set: (String) -> Unit) {
    OutlinedTextField(value, set, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = next), keyboardActions = if (go == null) KeyboardActions.Default else KeyboardActions { go() })
    Spacer(Modifier.height(12.dp))
}
@Composable
internal fun PasswordField(label: String, value: String, next: ImeAction = ImeAction.Next, go: (() -> Unit)? = null, set: (String) -> Unit) {
    var show by remember { mutableStateOf(false) }
    OutlinedTextField(value, set, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(), trailingIcon = { TextButton({ show = !show }) { Text(if (show) "Hide" else "Show") } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = next), keyboardActions = if (go == null) KeyboardActions.Default else KeyboardActions { go() })
    Spacer(Modifier.height(12.dp))
}
@Composable internal fun Problem(text: String?) { if (text != null) { Text(text, color = MaterialTheme.colorScheme.error); Spacer(Modifier.height(12.dp)) } }
@Composable internal fun Wide(text: String, enabled: Boolean, go: () -> Unit) = Button(go, Modifier.fillMaxWidth().height(52.dp), enabled = enabled) { Text(text) }
/** The server decides; this only saves a round trip. */
internal fun passwordProblem(p: String, again: String): String? = when {
    p.length < 8 -> "Use at least 8 characters."
    p.none { it.isLetter() } || p.all { it.isLetter() } -> "Use letters together with numbers or signs."
    p.toSet().size < 5 -> "This password is too easy to guess."
    p != again -> "The two passwords are different."
    else -> null
}

/** Everything before the chat list. [fixed] is the account whose messages are already on this phone. */
@Composable
internal fun AuthScreens(rt: ChatRuntime, fixed: String?, invite: Invite?, used: () -> Unit) {
    var page by rememberSaveable { mutableStateOf("login") }; var phone by rememberSaveable { mutableStateOf(fixed.orEmpty()) }
    val mine = invite?.takeIf { fixed == null || it.phone == fixed }
    when {
        mine != null -> NewPassword(rt, mine.phone, mine.code, "Welcome to MEHAR CHAT", used)
        page == "login" -> SignIn(rt, fixed, phone, { phone = it }, if (invite != null) "The invitation you opened is for another number. This phone belongs to $fixed." else null) { page = it }
        else -> { androidx.activity.compose.BackHandler { page = "login" }; WithCode(rt, page == "forgot", fixed, phone, { phone = it }) { page = "login" } }
    }
}

@Composable
private fun SignIn(rt: ChatRuntime, fixed: String?, phone: String, setPhone: (String) -> Unit, note: String?, go: (String) -> Unit) {
    var password by remember { mutableStateOf("") }; var error by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }; val scope = rememberSafeScope(rt)
    fun login() {
        val e164 = normalizePhone(phone); if (e164 == null) { error = "Enter a complete mobile number."; return }
        if (busy || password.length < 6) return
        busy = true; error = null; scope.launch { error = attempt { rt.signIn(e164, password) }; busy = false }
    }
    Page(if (fixed != null) "Welcome back" else "Sign in", if (fixed != null) "Enter your password for $fixed. If you have a PIN, enter it here." else "Use your mobile number and password.") {
        Problem(note)
        if (fixed == null) Field("Mobile number", phone, KeyboardType.Phone, set = setPhone)
        PasswordField("Password", password, ImeAction.Done, ::login) { password = it }; Problem(error)
        Wide(if (busy) "Signing in…" else "Sign in", !busy && phone.isNotBlank() && password.length >= 6, ::login)
        TextButton({ go("forgot") }, Modifier.fillMaxWidth()) { Text("Forgot password?") }
        if (fixed == null) OutlinedButton({ go("new") }, Modifier.fillMaxWidth().height(52.dp)) { Text("Create new account") }
    }
}

/** Number, then a code made and checked by the server, then a password. */
@Composable
private fun WithCode(rt: ChatRuntime, forgot: Boolean, fixed: String?, phone: String, setPhone: (String) -> Unit, back: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }; var code by rememberSaveable { mutableStateOf("") }; var asked by rememberSaveable { mutableStateOf(false) }; var good by rememberSaveable { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }; var bad by remember { mutableStateOf(false) }; var busy by remember { mutableStateOf(false) }; val scope = rememberSafeScope(rt); val e164 = normalizePhone(phone)
    if (good && e164 != null) { NewPassword(rt, e164, code, if (forgot) "New password" else "Create your account", back); return }
    fun ask() { if (e164 == null) { bad = true; status = "Enter a complete mobile number."; return }; busy = true; status = null; scope.launch { val p = attempt { rt.api.requestCode(e164, name.trim()) }; bad = p != null; status = p ?: "Request sent. The person who invited you will send you a link or a code, for example on WhatsApp. It does not come by SMS."; if (p == null) asked = true; busy = false } }
    fun check() {
        if (e164 == null || busy) return
        busy = true; bad = false; status = "Verifying…"
        scope.launch {
            try { when (rt.api.checkCode(e164, code)) { CodeStatus.VALID -> { status = "Verified"; good = true }; CodeStatus.EXPIRED -> { bad = true; status = "This code has expired. Ask for a new one." }; CodeStatus.INVALID -> { bad = true; status = "Invalid code. Check the number and the code." } } }
            catch (_: IOException) { bad = true; status = "Network error. Check your internet and try again." } catch (e: ApiException) { bad = true; status = explain(e) }
            busy = false
        }
    }
    Page(if (forgot) "Forgot password" else "Create new account", if (forgot) "Ask for a code, then choose a new password. Other phones on this account are signed out." else "New accounts are approved by the person who invites you.") {
        if (fixed == null) Field("Mobile number", phone, KeyboardType.Phone, set = setPhone)
        if (!forgot) Field("Your name", name, KeyboardType.Text) { name = it.take(60) }
        OutlinedButton(::ask, Modifier.fillMaxWidth().height(52.dp), enabled = !busy && phone.isNotBlank()) { Text(if (asked) "Ask again" else "Get code") }; Spacer(Modifier.height(16.dp))
        OutlinedTextField(code, { v -> code = v.filter(Char::isDigit).take(6); status = null; if (code.length == 6) check() }, Modifier.fillMaxWidth(), label = { Text("Code") }, placeholder = { Text("6 digits") }, singleLine = true, readOnly = busy,
            textStyle = MaterialTheme.typography.headlineSmall.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center, letterSpacing = androidx.compose.ui.unit.TextUnit(8f, androidx.compose.ui.unit.TextUnitType.Sp)), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done), keyboardActions = KeyboardActions { check() }); Spacer(Modifier.height(12.dp))
        status?.let { Row(verticalAlignment = Alignment.CenterVertically) { if (good) Icon(Icons.Filled.CheckCircle, null, tint = MaterialTheme.colorScheme.primary); Text(it, color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) }; Spacer(Modifier.height(12.dp)) }
        Wide("Verify code", !busy && phone.isNotBlank() && code.length == 6, ::check)
        TextButton(back, Modifier.fillMaxWidth()) { Text("Back to sign in") }
    }
}

@Composable
private fun NewPassword(rt: ChatRuntime, phone: String, code: String, title: String, back: () -> Unit) {
    var p by remember { mutableStateOf("") }; var again by remember { mutableStateOf("") }; var error by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }; val scope = rememberSafeScope(rt)
    fun create() { error = passwordProblem(p, again); if (error == null && !busy) { busy = true; scope.launch { error = attempt { rt.activate(phone, code, p) }; busy = false; if (error == null) back() } } }
    Page(title, "Your number is $phone. Choose a password. You need it to sign in on another phone.") {
        PasswordField("New password", p) { p = it }; PasswordField("Password again", again, ImeAction.Done, ::create) { again = it }
        Text("At least 8 characters, with letters and numbers.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.height(12.dp)); Problem(error)
        Wide(if (busy) "Please wait…" else "Continue", !busy && p.isNotEmpty() && again.isNotEmpty(), ::create)
        TextButton(back, Modifier.fillMaxWidth(), enabled = !busy) { Text("Cancel") }
    }
}
