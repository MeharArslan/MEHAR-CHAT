package com.mehar.chat.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp

enum class ThemeChoice { SYSTEM, LIGHT, DARK }

data class ChatColors(val mine: Color, val theirs: Color, val read: Color, val canvas: Color)
val LocalChatColors = staticCompositionLocalOf { lightChat }

private val lightChat = ChatColors(Color(0xFFD6F5E3), Color.White, Color(0xFF1E88E5), Color(0xFFF1F5F2))
private val darkChat = ChatColors(Color(0xFF0E4D3A), Color(0xFF1F2A26), Color(0xFF64B5F6), Color(0xFF0C1411))
private val light = lightColorScheme(
    primary = Color(0xFF0B7A5B), onPrimary = Color.White, primaryContainer = Color(0xFFCDEFE0), onPrimaryContainer = Color(0xFF00382A),
    secondaryContainer = Color(0xFFDCEFE6), onSecondaryContainer = Color(0xFF10352A), background = Color.White, surface = Color.White, surfaceContainer = Color(0xFFF4F8F5), surfaceContainerHigh = Color(0xFFECF2EE),
    surfaceContainerHighest = Color(0xFFE3ECE6), surfaceContainerLow = Color(0xFFF8FBF9), surfaceContainerLowest = Color.White, surfaceVariant = Color(0xFFE3ECE6), surfaceTint = Color(0xFF0B7A5B),
    secondary = Color(0xFF3F6656), tertiary = Color(0xFF1E6F8C), tertiaryContainer = Color(0xFFCFE8F2), outline = Color(0xFF7A8C83),
    onSurface = Color(0xFF14201B), onSurfaceVariant = Color(0xFF55665E), outlineVariant = Color(0xFFDDE6E0),
)
private val dark = darkColorScheme(
    primary = Color(0xFF5FD3A8), onPrimary = Color(0xFF00382A), primaryContainer = Color(0xFF0B5A44), onPrimaryContainer = Color(0xFFCDEFE0),
    secondaryContainer = Color(0xFF20382F), onSecondaryContainer = Color(0xFFCDE6DA), background = Color(0xFF0F1714), surface = Color(0xFF0F1714), surfaceContainer = Color(0xFF16211D), surfaceContainerHigh = Color(0xFF1D2925),
    surfaceContainerHighest = Color(0xFF26342F), surfaceContainerLow = Color(0xFF131D19), surfaceContainerLowest = Color(0xFF0B120F), surfaceVariant = Color(0xFF26342F), surfaceTint = Color(0xFF5FD3A8),
    secondary = Color(0xFFA9CDBD), tertiary = Color(0xFF8CCBE3), tertiaryContainer = Color(0xFF0F4B60), outline = Color(0xFF6F8078),
    onSurface = Color(0xFFE4EBE7), onSurfaceVariant = Color(0xFFA3B3AB), outlineVariant = Color(0xFF26332E),
)

/** Material's wide letter spacing looks loose in a chat. */
private val type = Typography().run {
    fun androidx.compose.ui.text.TextStyle.tight() = copy(letterSpacing = 0.sp)
    copy(titleLarge = titleLarge.tight(), titleMedium = titleMedium.tight(), titleSmall = titleSmall.tight(), bodyLarge = bodyLarge.tight(), bodyMedium = bodyMedium.tight(), bodySmall = bodySmall.tight(), labelLarge = labelLarge.tight(), labelMedium = labelMedium.tight(), labelSmall = labelSmall.tight())
}

@Composable
fun MeharTheme(choice: ThemeChoice = ThemeChoice.SYSTEM, content: @Composable () -> Unit) {
    val isDark = when (choice) { ThemeChoice.SYSTEM -> isSystemInDarkTheme(); ThemeChoice.LIGHT -> false; ThemeChoice.DARK -> true }
    androidx.compose.runtime.CompositionLocalProvider(LocalChatColors provides if (isDark) darkChat else lightChat) { MaterialTheme(if (isDark) dark else light, typography = type, content = content) }
}
