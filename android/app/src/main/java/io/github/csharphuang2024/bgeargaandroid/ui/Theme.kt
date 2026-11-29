package io.github.csharphuang2024.bgeargaandroid.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF0E7490),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCFF3FF),
    onPrimaryContainer = Color(0xFF002733),
    secondary = Color(0xFF9A5B00),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFEBC8),
    onSecondaryContainer = Color(0xFF2E1B00),
    background = Color(0xFFF6F8FB),
    onBackground = Color(0xFF10161C),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF10161C),
    surfaceVariant = Color(0xFFE6EBF1),
    onSurfaceVariant = Color(0xFF5A6472),
    outline = Color(0xFFB9C3CE),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF6FD3F2),
    onPrimary = Color(0xFF00323F),
    primaryContainer = Color(0xFF0B4E60),
    onPrimaryContainer = Color(0xFFCFF3FF),
    secondary = Color(0xFFFFC46B),
    onSecondary = Color(0xFF402A00),
    secondaryContainer = Color(0xFF5C3D00),
    onSecondaryContainer = Color(0xFFFFEBC8),
    background = Color(0xFF0E1216),
    onBackground = Color(0xFFE6EBF1),
    surface = Color(0xFF161C22),
    onSurface = Color(0xFFE6EBF1),
    surfaceVariant = Color(0xFF232B34),
    onSurfaceVariant = Color(0xFFA5B0BC),
    outline = Color(0xFF3B4652),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
)

@Composable
fun BgeRgaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        content = content,
    )
}
