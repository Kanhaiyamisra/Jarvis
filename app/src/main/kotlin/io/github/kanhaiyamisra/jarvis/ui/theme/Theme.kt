package io.github.kanhaiyamisra.jarvis.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark")
}

private val JarvisTealLight = Color(0xFF0D9488)
private val JarvisTealDark = Color(0xFF14B8A6)
private val JarvisIndigo = Color(0xFF6366F1)

private val LightColors = lightColorScheme(
    primary = JarvisTealLight,
    onPrimary = Color.White,
    secondary = JarvisIndigo,
    onSecondary = Color.White,
    background = Color(0xFFF8F9FB),
    onBackground = Color(0xFF111827),
    surface = Color.White,
    onSurface = Color(0xFF111827),
    surfaceVariant = Color(0xFFEEF2F6),
    onSurfaceVariant = Color(0xFF4B5563),
    outline = Color(0xFFD1D5DB),
    outlineVariant = Color(0xFFE5E7EB),
    error = Color(0xFFDC2626)
)

private val DarkColors = darkColorScheme(
    primary = JarvisTealDark,
    onPrimary = Color(0xFF052E2B),
    secondary = JarvisIndigo,
    onSecondary = Color.White,
    background = Color(0xFF121418),
    onBackground = Color(0xFFF3F4F6),
    surface = Color(0xFF1A1D24),
    onSurface = Color(0xFFF3F4F6),
    surfaceVariant = Color(0xFF232833),
    onSurfaceVariant = Color(0xFF9CA3AF),
    outline = Color(0xFF374151),
    outlineVariant = Color(0xFF2A2E38),
    error = Color(0xFFF87171)
)

@Composable
fun JarvisTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val useDark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    MaterialTheme(
        colorScheme = if (useDark) DarkColors else LightColors,
        content = content
    )
}
