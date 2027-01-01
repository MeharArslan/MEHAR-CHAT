package com.mehar.chat.app

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.security.MessageDigest

/**
 * Calculator-disguised lock (like the "calculator vault" apps on the Play Store).
 *  - One-time setup screen after login to set a secret numeric code.
 *  - On every app open, a FULLY WORKING calculator is shown. Typing the secret code and pressing "=" unlocks
 *    Chat/Backup/Vault. Any other input is evaluated as ordinary arithmetic — a wrong code shows NO error, it
 *    simply behaves like a real calculator, so the lock is invisible.
 */
object LockStore {
    private const val PREF = "mehar_lock"
    private const val KEY = "code_sha256"
    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    fun hasCode(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE).contains(KEY)
    fun setCode(c: Context, code: String) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, sha(code)).apply()
    fun check(c: Context, code: String): Boolean {
        val saved = c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null) ?: return false
        return saved == sha(code)
    }
}

/** One-time screen to choose the secret code (digits only, so it can be typed on the calculator later). */
@Composable
internal fun SetCodeScreen(onDone: () -> Unit) {
    val ctx = LocalContext.current
    var code by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val cs = MaterialTheme.colorScheme
    fun onlyDigits(s: String) = s.filter { it.isDigit() }.take(12)

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(26.dp), verticalArrangement = Arrangement.Center) {
        Text("Set your secret code", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("After this, the app opens as a calculator. Type this code and press = to get in. Keep it private.",
            color = cs.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(code, { code = onlyDigits(it); error = null }, Modifier.fillMaxWidth(), label = { Text("Secret code (digits)") },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), shape = RoundedCornerShape(12.dp))
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(confirm, { confirm = onlyDigits(it); error = null }, Modifier.fillMaxWidth(), label = { Text("Confirm code") },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), shape = RoundedCornerShape(12.dp))
        error?.let { Spacer(Modifier.height(10.dp)); Text(it, color = cs.error, style = MaterialTheme.typography.bodySmall) }
        Spacer(Modifier.height(22.dp))
        Button({
            when {
                code.length < 4 -> error = "Use at least 4 digits."
                code != confirm -> error = "The codes do not match."
                else -> { LockStore.setCode(ctx, code); onDone() }
            }
        }, Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(14.dp)) { Text("Save code", fontWeight = FontWeight.SemiBold) }
    }
}

/** The working calculator shown on every open. Typing the secret code + "=" calls [onUnlock]. */
@Composable
internal fun CalculatorLock(onUnlock: () -> Unit) {
    val ctx = LocalContext.current
    var expr by remember { mutableStateOf("") }
    var display by remember { mutableStateOf("0") }
    val cs = MaterialTheme.colorScheme

    fun press(k: String) {
        when (k) {
            "C" -> { expr = ""; display = "0" }
            "⌫" -> { expr = expr.dropLast(1); display = expr.ifEmpty { "0" } }
            "=" -> {
                if (expr.isNotEmpty() && LockStore.check(ctx, expr)) { onUnlock(); return }
                display = evalExpr(expr); expr = display.takeIf { it != "Error" } ?: ""
            }
            else -> { expr += k; display = expr }
        }
    }

    Surface(Modifier.fillMaxSize(), color = cs.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
            Box(Modifier.fillMaxWidth().weight(1f), Alignment.BottomEnd) {
                Text(display, fontSize = 56.sp, fontWeight = FontWeight.Light, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End)
            }
            Spacer(Modifier.height(12.dp))
            val rows = listOf(
                listOf("C", "⌫", "%", "÷"),
                listOf("7", "8", "9", "×"),
                listOf("4", "5", "6", "-"),
                listOf("1", "2", "3", "+"),
                listOf("0", ".", "=")
            )
            rows.forEach { row ->
                Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { k ->
                        val op = k in listOf("÷", "×", "-", "+", "%")
                        val accent = k == "="
                        val wide = k == "0" && row.size == 3
                        val bg = when { accent -> cs.primary; op || k == "C" || k == "⌫" -> cs.secondaryContainer; else -> cs.surfaceVariant }
                        val fg = when { accent -> cs.onPrimary; op || k == "C" || k == "⌫" -> cs.onSecondaryContainer; else -> cs.onSurface }
                        Surface(onClick = { press(k) }, modifier = Modifier.weight(if (wide) 2f else 1f).height(68.dp),
                            shape = RoundedCornerShape(20.dp), color = bg) {
                            Box(Modifier.fillMaxSize(), Alignment.Center) { Text(k, fontSize = 26.sp, fontWeight = FontWeight.Medium, color = fg) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

/** Tiny arithmetic evaluator: + - × ÷ % with correct precedence, left to right. Returns "Error" on bad input. */
private fun evalExpr(raw: String): String {
    val s = raw.replace("×", "*").replace("÷", "/")
    if (s.isBlank()) return "0"
    return try {
        val nums = ArrayList<Double>(); val ops = ArrayList<Char>()
        var i = 0; val num = StringBuilder()
        fun flush() { if (num.isNotEmpty()) { nums.add(num.toString().toDouble()); num.clear() } }
        while (i < s.length) {
            val ch = s[i]
            if (ch.isDigit() || ch == '.') num.append(ch)
            else if (ch in "+-*/%") {
                if (num.isEmpty() && ch == '-' && (nums.isEmpty())) num.append('-') // leading minus
                else { flush(); ops.add(ch) }
            } else return "Error"
            i++
        }
        flush()
        if (nums.isEmpty()) return "Error"
        // first pass: * / %
        val n2 = ArrayList<Double>(); val o2 = ArrayList<Char>(); n2.add(nums[0])
        for (k in ops.indices) {
            val o = ops[k]; val b = nums[k + 1]
            when (o) {
                '*' -> n2[n2.size - 1] = n2.last() * b
                '/' -> n2[n2.size - 1] = n2.last() / b
                '%' -> n2[n2.size - 1] = n2.last() % b
                else -> { o2.add(o); n2.add(b) }
            }
        }
        var acc = n2[0]
        for (k in o2.indices) acc = if (o2[k] == '+') acc + n2[k + 1] else acc - n2[k + 1]
        if (acc.isNaN() || acc.isInfinite()) "Error"
        else if (acc == acc.toLong().toDouble()) acc.toLong().toString()
        else acc.toString().take(12)
    } catch (_: Exception) { "Error" }
}
