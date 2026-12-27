@file:OptIn(ExperimentalMaterial3Api::class)
package com.mehar.monitor.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mehar.monitor.data.millis
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

@Composable fun Page(title: String, back: (() -> Unit)? = null, snack: SnackbarHostState? = null, actions: @Composable RowScope.() -> Unit = {}, content: @Composable (PaddingValues) -> Unit) = Scaffold(
    topBar = { TopAppBar({ Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, navigationIcon = { if (back != null) IconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } }, actions = actions) },
    snackbarHost = { if (snack != null) SnackbarHost(snack) }, content = content,
)
@Composable fun ListPage(title: String, back: (() -> Unit)? = null, snack: SnackbarHostState? = null, actions: @Composable RowScope.() -> Unit = {}, content: LazyListScope.() -> Unit) = Page(title, back, snack, actions) { pad ->
    LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

@Composable fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, color: Color = MaterialTheme.colorScheme.surfaceContainer, content: @Composable ColumnScope.() -> Unit) {
    val colors = CardDefaults.cardColors(containerColor = color); val body: @Composable ColumnScope.() -> Unit = { Column(Modifier.fillMaxWidth().padding(16.dp), content = content) }
    if (onClick != null) Card(onClick, modifier.fillMaxWidth(), colors = colors, content = body) else Card(modifier.fillMaxWidth(), colors = colors, content = body)
}
@Composable fun Heading(text: String, action: String? = null, onAction: () -> Unit = {}) = Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium); if (action != null) TextButton(onAction) { Text(action) }
}
@Composable fun IconTile(icon: ImageVector, tint: Color = MaterialTheme.colorScheme.primary) = Box(Modifier.size(42.dp).clip(MaterialTheme.shapes.small).background(tint.copy(alpha = .14f)), Alignment.Center) { Icon(icon, null, Modifier.size(22.dp), tint = tint) }

/** A row with an icon, a title, a line below and something at the end. */
@Composable fun Line(icon: ImageVector, title: String, sub: String = "", tint: Color = MaterialTheme.colorScheme.primary, end: @Composable () -> Unit = {}) = Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
    IconTile(icon, tint); Spacer(Modifier.width(14.dp))
    Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis); if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    Spacer(Modifier.width(8.dp)); end()
}
@Composable fun Fact(label: String, value: String) = Row(Modifier.fillMaxWidth().padding(vertical = 7.dp).semantics(mergeDescendants = true) {}) { Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant); Text(value, Modifier.weight(1.3f), textAlign = TextAlign.End) }
@Composable fun Pill(text: String, color: Color) = Row(Modifier.clip(CircleShape).background(color.copy(alpha = .15f)).padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) { Box(Modifier.size(7.dp).background(color, CircleShape)); Spacer(Modifier.width(6.dp)); Text(text, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1) }

@Composable fun Empty(icon: ImageVector, title: String, text: String, action: String? = null, onAction: () -> Unit = {}) = Column(Modifier.fillMaxWidth().padding(24.dp, 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Icon(icon, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.outline); Spacer(Modifier.height(14.dp)); Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center); Spacer(Modifier.height(6.dp))
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center); if (action != null) { Spacer(Modifier.height(18.dp)); Button(onAction) { Text(action) } }
}
@Composable fun Loading() = Box(Modifier.fillMaxWidth().padding(48.dp), Alignment.Center) { CircularProgressIndicator() }
@Composable fun ErrorNote(text: String, retry: (() -> Unit)? = null) = Panel(color = MaterialTheme.colorScheme.errorContainer) { Text(text, color = MaterialTheme.colorScheme.onErrorContainer); if (retry != null) TextButton(retry, contentPadding = PaddingValues(0.dp)) { Text("Try again", color = MaterialTheme.colorScheme.onErrorContainer) } }

@Composable fun BigButton(text: String, busy: Boolean = false, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) = Button(onClick, Modifier.fillMaxWidth().height(54.dp), enabled = enabled && !busy, colors = if (danger) ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors()) {
    if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp) else Text(text, style = MaterialTheme.typography.titleMedium)
}
@Composable fun Field(value: String, onChange: (String) -> Unit, label: String, type: KeyboardType = KeyboardType.Text, help: String? = null, ime: ImeAction = ImeAction.Next) {
    val secret = type == KeyboardType.Password; var show by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, supportingText = help?.let { { Text(it) } }, visualTransformation = if (secret && !show) PasswordVisualTransformation() else VisualTransformation.None, keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = ime),
        trailingIcon = if (secret) { { IconButton({ show = !show }) { Icon(if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (show) "Hide password" else "Show password") } } } else null)
}
@Composable fun Ask(title: String, text: String, yes: String, danger: Boolean = false, onNo: () -> Unit, onYes: () -> Unit) = AlertDialog(onNo, { TextButton({ onNo(); onYes() }) { Text(yes, color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) } }, dismissButton = { TextButton(onNo) { Text("Cancel") } }, title = { Text(title) }, text = { Text(text) })
/** Asks for one piece of text, such as a new name or the password. */
@Composable fun AskText(title: String, label: String, yes: String, start: String = "", type: KeyboardType = KeyboardType.Text, text: String = "", onNo: () -> Unit, onYes: (String) -> Unit) {
    var v by rememberSaveable { mutableStateOf(start) }
    AlertDialog(onNo, { TextButton({ onNo(); onYes(v.trim()) }, enabled = v.isNotBlank()) { Text(yes) } }, dismissButton = { TextButton(onNo) { Text("Cancel") } }, title = { Text(title) }, text = { Column { if (text.isNotEmpty()) { Text(text); Spacer(Modifier.height(12.dp)) }; Field(v, { v = it }, label, type, ime = ImeAction.Done) } })
}

/** Current time that ticks, for clocks and "3 min ago". */
@Composable fun now(everyMs: Long = 1_000): Long { var t by remember { mutableLongStateOf(System.currentTimeMillis()) }; LaunchedEffect(everyMs) { while (true) { delay(everyMs); t = System.currentTimeMillis() } }; return t }
fun clock(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
fun ago(iso: String?, now: Long = System.currentTimeMillis()): String { val t = millis(iso); return when { t == 0L -> "never"; now - t < 60_000 -> "just now"; else -> DateUtils.getRelativeTimeSpanString(t, now, DateUtils.MINUTE_IN_MILLIS).toString() } }
fun stamp(iso: String?): String = millis(iso).let { if (it == 0L) "-" else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) }
