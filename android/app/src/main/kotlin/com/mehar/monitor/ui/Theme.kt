package com.mehar.monitor.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Immutable data class Signals(val good: Color, val warn: Color, val live: Color, val info: Color)
val LocalSignals = staticCompositionLocalOf { Signals(Color.Unspecified, Color.Unspecified, Color.Unspecified, Color.Unspecified) }

private val dark = darkColorScheme(
    primary = Color(0xFF34D8A8), onPrimary = Color(0xFF00261C), primaryContainer = Color(0xFF123F37), onPrimaryContainer = Color(0xFFB6F5E1), secondary = Color(0xFF6CB6FF), onSecondary = Color(0xFF04213D), secondaryContainer = Color(0xFF1A3450), onSecondaryContainer = Color(0xFFD3E8FF),
    background = Color(0xFF0B1220), onBackground = Color(0xFFE6EDF7), surface = Color(0xFF0B1220), onSurface = Color(0xFFE6EDF7), surfaceVariant = Color(0xFF1B2740), onSurfaceVariant = Color(0xFF9DADC6), surfaceContainerLowest = Color(0xFF080E19),
    surfaceContainerLow = Color(0xFF111A2B), surfaceContainer = Color(0xFF131C2E), surfaceContainerHigh = Color(0xFF1B2740), surfaceContainerHighest = Color(0xFF23314D), outline = Color(0xFF4B5C79), outlineVariant = Color(0xFF25334D), error = Color(0xFFFF8080), onError = Color(0xFF3B0508), errorContainer = Color(0xFF4A1A20), onErrorContainer = Color(0xFFFFDAD8),
)
private val light = lightColorScheme(
    primary = Color(0xFF0B7F62), onPrimary = Color.White, primaryContainer = Color(0xFFCDF1E5), onPrimaryContainer = Color(0xFF00382A), secondary = Color(0xFF1D62A8), onSecondary = Color.White, secondaryContainer = Color(0xFFD8E8FB), onSecondaryContainer = Color(0xFF06294D),
    background = Color(0xFFF4F6FA), onBackground = Color(0xFF121B2B), surface = Color(0xFFF4F6FA), onSurface = Color(0xFF121B2B), surfaceVariant = Color(0xFFE6EBF3), onSurfaceVariant = Color(0xFF52617A), surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White, surfaceContainer = Color.White, surfaceContainerHigh = Color(0xFFEDF1F7), surfaceContainerHighest = Color(0xFFE3E9F2), outline = Color(0xFF8592A8), outlineVariant = Color(0xFFD9E0EA), error = Color(0xFFB3261E), onError = Color.White, errorContainer = Color(0xFFFBE0DE), onErrorContainer = Color(0xFF5F0F0A),
)
private val type = Typography().run { copy(
    headlineMedium = headlineMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp), headlineSmall = headlineSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold), titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold), displaySmall = TextStyle(fontSize = 44.sp, lineHeight = 48.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp),
) }

@Composable fun MonitorTheme(choice: Int, content: @Composable () -> Unit) {
    val isDark = when (choice) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }
    CompositionLocalProvider(LocalSignals provides if (isDark) Signals(Color(0xFF34D8A8), Color(0xFFFFC45C), Color(0xFFFF6B6B), Color(0xFF6CB6FF)) else Signals(Color(0xFF0B7F62), Color(0xFF8A5A00), Color(0xFFC62828), Color(0xFF1D62A8))) {
        MaterialTheme(if (isDark) dark else light, typography = type, shapes = Shapes(small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(22.dp)), content = content)
    }
}
